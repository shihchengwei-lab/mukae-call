package dev.pixelprobe.mobile

import android.Manifest
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.RemoteException
import android.telecom.Call
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.PhoneNumberUtils
import dev.pixelprobe.mobile.PickupConversation.PendingReason
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.IntConsumer
import rikka.shizuku.Shizuku

/** Process-wide owner of a requested pickup call, independent of either activity. */
internal class PickupCalls(
    private val context: Context,
    // One live attempt, one outstanding start/poll, and one terminal write per attempt.
    private val audioRequests: Executor,
    private val audioCleanup: Executor,
    private val reportWrites: Executor,
) {
    companion object {
        const val ATTEMPT = "dev.pixelprobe.mobile.PICKUP_ATTEMPT"
        private var instance: PickupCalls? = null

        @JvmStatic fun get(context: Context): PickupCalls {
            if (instance == null) instance = PickupCalls(context.applicationContext,
                    ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, ArrayBlockingQueue(1)),
                    Executors.newSingleThreadExecutor(), Executors.newSingleThreadExecutor())
            return instance!!
        }

        @JvmStatic fun audioAuthorized(): Boolean =
            Shizuku.pingBinder() && Shizuku.getUid() == 2000 && Shizuku.getVersion() >= 13
                    && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }

    private val handler = Handler(Looper.getMainLooper())
    private val results: SharedPreferences = context.getSharedPreferences("live_result", Context.MODE_PRIVATE)
    private var reports = CallReports(results)
    private val observers = LinkedHashSet<Runnable>()
    private var callStatus = ""
    private val telecom: TelecomManager? = context.getSystemService(TelecomManager::class.java)
    private val owner: IBinder = Binder()
    private val serviceArgs = Shizuku.UserServiceArgs(
            ComponentName("dev.pixelprobe.mobile", ProbeUserService::class.java.name))
            .tag("pickup-call").processNameSuffix("pickup_call").daemon(false).version(18)
    private var current: Attempt? = null

    private var contact: PickupContact? = null
    fun activeContact(): PickupContact? = current?.contact

    fun report(): String? = reports.currentReport()
    fun history(scope: String?): String? = reports.history(scope)
    fun stayDeleted(route: ArrivalRoute) {
        check(!busy()) { "Cannot remove an active call" }
        val simulation = CallReports.scope(route, true)
        val real = CallReports.scope(route, false)
        if (contact?.belongsTo(route.id()) == true) contact = null
        if (reports.selected(simulation) || reports.selected(real)) reports = CallReports(results)
    }
    fun callStatus(): String? {
        val contact = contact
        return if (contact == null) callStatus else contact.phoneStatus()
    }
    fun observe(listener: Runnable) { observers.add(listener) }
    fun removeObserver(listener: Runnable) { observers.remove(listener) }

    private fun notifyObservers() { handler.post { observers.forEach(Runnable::run) } }

    fun busy(): Boolean = current != null

    fun owns(call: Call?): Boolean = call != null && current != null && current!!.call === call

    fun start(request: PickupForm.Ready): PickupContact? {
        if (busy()) return null
        val contact = PickupContact(PickupContact.Booking(request.stay(), request.simulated()))
        this.contact = contact
        if (!request.simulated() && !readyToDial()) {
            status("請先完成 SIM 撥號及 Shizuku 設定。")
            return contact
        }
        var sim: PhoneAccountHandle? = null
        if (!request.simulated()) {
            try {
                sim = chooseSim()
                if (sim == null || telecom!!.isInCall()) {
                    status("請設定用於撥號的預設 SIM，並先結束其他通話。")
                    return contact
                }
            } catch (failure: RuntimeException) {
                status("無法取得 SIM 的撥號權限。")
                return contact
            }
        }
        val attempt = Attempt(request, sim, contact)
        if (!reports.begin(attempt.id, request.stay().route(), request.simulated())) {
            contact.savedReport(reports.currentReport())
            notifyObservers()
            return contact
        }
        current = attempt
        if (request.simulated()) attempt.flow.start(request.stay().route().phone())
        else attempt.prepare()
        return contact
    }

    fun readyToDial(): Boolean = try {
        telecom != null && context.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_DIALER)
                && context.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
                && context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
                && context.checkSelfPermission(ProbeUserService.SHIZUKU_PERMISSION) == PackageManager.PERMISSION_GRANTED
                && audioAuthorized()
    } catch (failure: RuntimeException) {
        false
    }

    @Suppress("MissingPermission")
    private fun chooseSim(): PhoneAccountHandle? {
        val telecom = telecom!!
        val preferred = telecom.getDefaultOutgoingPhoneAccount(PhoneAccount.SCHEME_TEL)
        var only: PhoneAccountHandle? = null
        var count = 0
        for (handle in telecom.callCapablePhoneAccounts) {
            val account = telecom.getPhoneAccount(handle)
            if (account == null || !account.hasCapabilities(PhoneAccount.CAPABILITY_SIM_SUBSCRIPTION)) continue
            if (handle == preferred) return handle
            only = handle
            count++
        }
        return if (count == 1) only else null
    }

    private fun status(text: String) {
        callStatus = text
        contact?.progress(text)
        notifyObservers()
    }

    fun telecomEvent(call: Call, removed: Boolean, competing: Boolean) {
        val attempt = current ?: return
        if (attempt.request.simulated()) return
        if (attempt.call != null && call !== attempt.call) return
        if (removed && attempt.call === call) {
            attempt.disconnected()
            return
        }
        val details = call.details ?: return
        val extras = details.intentExtras
        if (attempt.call == null) {
            val address = details.handle
            val phone = attempt.request.stay().route().phone()
            if (extras == null || attempt.id != extras.getString(ATTEMPT)
                    || details.callDirection != Call.Details.DIRECTION_OUTGOING
                    || attempt.sim != details.accountHandle || address == null
                    || "tel" != address.scheme) return
            val number = address.schemeSpecificPart
            if (phone != number && phone != PhoneNumberUtils.formatNumberToE164(number,
                            if (phone.startsWith("+886")) "TW" else "JP")) return
            attempt.call = call
        }
        val state = details.state
        if (removed || state == Call.STATE_DISCONNECTED) {
            attempt.disconnected()
        } else if (attempt.contact.end() == PickupContact.End.AWAITING_CONTROL || state == Call.STATE_DISCONNECTING) {
            attempt.requestHangup()
        } else if (competing || (state == Call.STATE_HOLDING
                        && attempt.flow.state() is PickupCallFlow.State.Connected)) {
            attempt.requestHangup()
        } else if (state == Call.STATE_ACTIVE && attempt.contact.end() == PickupContact.End.OPEN
                && attempt.agent is AgentState.Running) {
            attempt.flow.connected(attempt.id)
        } else if (state == Call.STATE_DIALING && attempt.contact.end() == PickupContact.End.OPEN) {
            attempt.flow.ringing(attempt.id)
        }
    }

    private inner class Attempt(
        val request: PickupForm.Ready,
        val sim: PhoneAccountHandle?,
        val contact: PickupContact,
    ) : PickupCallFlow.Port, ServiceConnection {
        val id: String = UUID.randomUUID().toString()
        val flow = PickupCallFlow(id, this)
        var call: Call? = null
        private var service: IProbe? = null
        private var binding: AudioBinding = AudioBinding.Unbound

        /** Read by the audio request thread before it starts the agent. */
        @Volatile var agent: AgentState = AgentState.Active
            private set
        private var progress = LiveProgress.IDLE

        /** The keys the agent asked for. Only a connected call opens it; the end of the call closes it. */
        private var keypad: KeyPad = KeyPad.Idle

        fun prepare() {
            status("正在連接通話音訊…")
            try {
                binding = AudioBinding.Unbound.bind()
                Shizuku.bindUserService(serviceArgs, this)
                handler.postDelayed({
                    if (current === this && service == null) result(PendingReason.AUDIO_NOT_STARTED.report())
                }, 10000)
            } catch (failure: RuntimeException) {
                result(PendingReason.AUDIO_NOT_STARTED.report())
            }
        }

        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (current !== this || agent !is AgentState.Running) return
            service = IProbe.Stub.asInterface(binder)
            flow.start(request.stay().route().phone())
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            if (current !== this) return
            agentEnded(PendingReason.AUDIO_INTERRUPTED.report())
        }

        @Suppress("MissingPermission")
        override fun dial(run: String, number: String) {
            if (request.simulated()) {
                status("模擬撥號：$number")
                ArrivalSimulation.simulateDial(flow, run) { ms, action -> handler.postDelayed(action, ms) }
                return
            }
            if (!PickupCallFlow.supportedNumber(number) || !readyToDial()) {
                flow.unobserved(id, PendingReason.DIAL_NOT_READY.report())
                return
            }
            try {
                if (telecom!!.isInCall() || sim != chooseSim()) {
                    flow.unobserved(id, PendingReason.DIAL_NOT_READY.report())
                    return
                }
            } catch (unavailable: RuntimeException) {
                flow.unobserved(id, PendingReason.DIAL_NOT_READY.report())
                return
            }
            val marker = Bundle()
            marker.putString(ATTEMPT, id)
            val extras = Bundle()
            extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, sim)
            extras.putBundle(TelecomManager.EXTRA_OUTGOING_CALL_EXTRAS, marker)
            handler.postDelayed({
                if (current === this && flow.expireConnectionWait()) agentEnded(PendingReason.CONNECTION_TIMEOUT.report())
            }, 45000)
            try {
                telecom!!.placeCall(Uri.fromParts("tel", number, null), extras)
            } catch (failure: RuntimeException) {
                agentEnded(PendingReason.DIAL_UNOBSERVED.report())
            }
        }

        override fun startAgent(run: String) {
            val live = request as? PickupForm.Live
            if (live == null) {
                handler.postDelayed({
                    if (current !== this || flow.state() !is PickupCallFlow.State.Connected) return@postDelayed
                    save(ArrivalSimulation.report(request.stay().route()))
                    flow.ended(id)
                }, 1600)
                return
            }
            val peer = service
            audioRequest({
                if (agent is AgentState.Active
                        && peer!!.startLive(live.key, live.stay().opening(), owner, ResultDelivery())) 1 else 0
            }, { started ->
                if (started == 0) agentEnded(PendingReason.AGENT_NOT_STARTED.report())
                else handler.postDelayed(this::pollAgent, 300)
            })
        }

        private fun audioRequest(request: () -> Int, receive: IntConsumer) {
            val pending = AtomicBoolean(true)
            val timeout = Runnable {
                if (pending.compareAndSet(true, false) && current === this && agent is AgentState.Running)
                    agentEnded(PendingReason.AUDIO_INTERRUPTED.report())
            }
            handler.postDelayed(timeout, 10_000)
            try {
                audioRequests.execute {
                    if (!pending.get()) return@execute
                    val result = try {
                        request()
                    } catch (failure: RemoteException) {
                        -1
                    } catch (failure: RuntimeException) {
                        -1
                    }
                    if (!pending.compareAndSet(true, false)) return@execute
                    handler.removeCallbacks(timeout)
                    handler.post {
                        if (current !== this || agent !is AgentState.Running) return@post
                        if (result < 0) agentEnded(PendingReason.AUDIO_INTERRUPTED.report())
                        else receive.accept(result)
                    }
                }
            } catch (occupied: RejectedExecutionException) {
                handler.removeCallbacks(timeout)
                timeout.run()
            }
        }

        private fun pollAgent() {
            if (current !== this || agent !is AgentState.Running) return
            val peer = service
            audioRequest({ peer!!.liveProgress() }, this::progressReceived)
        }

        private fun progressReceived(latest: Int) {
            if (current !== this || agent !is AgentState.Running) return
            if (latest == LiveProgress.FINISHED) {
                agentEnded(PendingReason.NO_REPORT.report(), false)
                return
            }
            if (latest != progress) {
                progress = latest
                if (latest == LiveProgress.AUDIO_RELEASED || latest == LiveProgress.AUDIO_FAILED) {
                    // Audio is no longer available. Bound final delivery, not the conversation.
                    if (latest == LiveProgress.AUDIO_FAILED) requestHangup()
                    handler.postDelayed({
                        if (current === this && agent is AgentState.Running && progress == latest)
                            agentEnded(if (latest == LiveProgress.AUDIO_FAILED)
                                PendingReason.AUDIO_INTERRUPTED.report() else PendingReason.NO_REPORT.report(),
                                    latest == LiveProgress.AUDIO_FAILED)
                    }, 10_000)
                } else if (latest == LiveProgress.AGENT && contact.end() == PickupContact.End.OPEN) {
                    status("正在聆聽櫃檯並聯絡接送。")
                }
            }
            handler.postDelayed(this::pollAgent, 300)
        }

        fun requestHangup() {
            closeKeypad()
            val call = call
            if (call == null || !contact.requestHangup()) return
            notifyObservers()
            handler.postDelayed({
                if (current === this && contact.missingDisconnect()) notifyObservers()
            }, 8_000)
            try {
                if (call.details.state != Call.STATE_DISCONNECTING) call.disconnect()
            } catch (failure: RuntimeException) {
                if (contact.missingDisconnect()) notifyObservers()
                if (agent is AgentState.Running) stopAgent(id)
                return
            }
            if (agent is AgentState.Running && (progress == LiveProgress.IDLE || progress == LiveProgress.AGENT)
                    && flow.state() is PickupCallFlow.State.Connected) stopAgent(id)
        }

        fun disconnected() {
            closeKeypad()
            if (!contact.disconnected()) return
            flow.ended(id)
            finishWhenSettled()
        }

        private fun agentEnded(pending: String, terminateCall: Boolean = true) {
            val running = agent as? AgentState.Running ?: return
            closeKeypad()
            val ending = running.end()
            agent = ending
            if (terminateCall && contact.end() != PickupContact.End.DISCONNECTED
                    && flow.state() !is PickupCallFlow.State.Ready
                    && flow.state() !is PickupCallFlow.State.Unobserved) {
                if (call != null) requestHangup()
                else {
                    contact.awaitHangupControl()
                    notifyObservers()
                }
            }
            unbindAudio()
            reportWrites.execute {
                save(pending)
                handler.post {
                    agent = ending.settle()
                    finishWhenSettled()
                }
            }
        }

        private fun finishWhenSettled() {
            if (agent !is AgentState.Settled || binding is AudioBinding.Unbinding) return
            if (contact.end() == PickupContact.End.DISCONNECTED) release("電話已斷線")
            else if (flow.state() is PickupCallFlow.State.Ready || flow.state() is PickupCallFlow.State.Unobserved)
                release("尚未撥號")
        }

        override fun stopAgent(run: String) {
            if (request.simulated()) {
                result(PendingReason.SIMULATION_STOPPED.report())
                return
            }
            when (val state = agent) {
                is AgentState.Active -> agent = state.stop(StopDeadline.arm({ ms, action -> handler.postDelayed(action, ms) }) {
                    // The service did not finish in time. End the agent so the app leaves the call.
                    if (current === this && agent is AgentState.Stopping) agentEnded(PendingReason.AUDIO_INTERRUPTED.report())
                })
                is AgentState.Stopping, is AgentState.Ending, is AgentState.Settled -> {}
            }
            val peer = service
            if (peer != null && agent is AgentState.Running) audioCleanup.execute {
                try {
                    peer.stop()
                } catch (failure: RemoteException) {
                    handler.post { onServiceDisconnected(null) }
                } catch (failure: RuntimeException) {
                    handler.post { onServiceDisconnected(null) }
                }
            }
        }

        override fun status(text: String) { this@PickupCalls.status(text) }

        private fun save(text: String?): PickupResultStore.Save {
            val outcome = reports.save(id, text)
            if (outcome == PickupResultStore.Save.STORED || outcome == PickupResultStore.Save.UNCERTAIN) {
                contact.savedReport(if (outcome == PickupResultStore.Save.STORED) text else PendingReason.SAVE_UNCERTAIN.report())
                notifyObservers()
            }
            return outcome
        }

        /** Starts pressing [keys] when the hotel has answered, the call is live and nothing else is being pressed. */
        fun pressKeys(keys: DialKeys, reply: (String) -> Unit) {
            when (val pad = keypad) {
                is KeyPad.Idle -> {
                    val line = flow.state() as? PickupCallFlow.State.Connected
                    val call = call
                    if (current !== this || line == null || call == null || !live(call) || agent !is AgentState.Active
                            || contact.end() != PickupContact.End.OPEN) reply(KeyOutcome.NOT_CONNECTED)
                    else {
                        keypad = pad.press(line, keys, reply)
                        tone()
                    }
                }
                is KeyPad.Pressing -> reply(KeyOutcome.BUSY)
                is KeyPad.Closed -> reply(KeyOutcome.NOT_CONNECTED)
            }
        }

        /** Sounds the current key, then after a gap moves to the next one, while the same connection lasts. */
        private fun tone() {
            val pressing = keypad as? KeyPad.Pressing ?: return
            val call = call
            if (current !== this || flow.state() !== pressing.line || call == null || !live(call)) {
                closeKeypad()
                return
            }
            try {
                call.playDtmfTone(pressing.key)
            } catch (failure: RuntimeException) {
                closeKeypad()
                return
            }
            handler.postDelayed({
                if (keypad !== pressing) return@postDelayed
                try {
                    call.stopDtmfTone()
                } catch (failure: RuntimeException) {
                    closeKeypad()
                    return@postDelayed
                }
                handler.postDelayed({
                    if (keypad !== pressing) return@postDelayed
                    keypad = pressing.next()
                    tone()
                }, KeyPad.GAP_MS)
            }, KeyPad.TONE_MS)
        }

        private fun live(call: Call): Boolean = try {
            call.details.state == Call.STATE_ACTIVE
        } catch (failure: RuntimeException) {
            false
        }

        private fun closeKeypad() {
            val pad = keypad as? KeyPad.Open ?: return
            if (pad is KeyPad.Pressing) try {
                call?.stopDtmfTone()
            } catch (ignored: RuntimeException) {
                // The call is going away; the tone goes with it.
            }
            keypad = pad.close()
        }

        private inner class ResultDelivery : ILiveResult.Stub() {
            override fun pressKeys(keys: String?, done: IKeysPressed?) {
                if (Binder.getCallingUid() != 2000) throw SecurityException("Invalid key sender")
                if (done == null) return
                val reply: (String) -> Unit = { outcome ->
                    try {
                        done.pressed(outcome)
                    } catch (lost: RemoteException) {
                        // The audio service is gone, and its call with it.
                    } catch (lost: RuntimeException) {
                        // Same.
                    }
                }
                val parsed = DialKeys.parse(keys)
                if (parsed == null) reply(KeyOutcome.REFUSED)
                else handler.post { pressKeys(parsed, reply) }
            }

            override fun deliver(text: String?) {
                if (Binder.getCallingUid() != 2000) throw SecurityException("Invalid result sender")
                when (save(text)) {
                    PickupResultStore.Save.STORED, PickupResultStore.Save.SAME -> {}
                    PickupResultStore.Save.STALE -> throw RemoteException("Stale pickup result")
                    PickupResultStore.Save.REJECTED, PickupResultStore.Save.UNCERTAIN ->
                        throw RemoteException("Could not write the pickup result")
                }
            }
        }

        override fun result(text: String) {
            if (current !== this || agent !is AgentState.Running) return
            if (request.simulated()) {
                save(text)
                release("模擬通話已結束")
            } else agentEnded(text)
        }

        private fun release(finalStatus: String) {
            if (current !== this) return
            closeKeypad()
            current = null
            unbindAudio()
            status(finalStatus)
        }

        private fun unbindAudio() {
            val held = binding as? AudioBinding.Bound ?: return
            val unbinding = held.unbind()
            binding = unbinding
            audioCleanup.execute {
                try {
                    Shizuku.unbindUserService(serviceArgs, this, true)
                } catch (ignored: RuntimeException) {
                    // Already disconnected.
                } finally {
                    handler.post {
                        binding = unbinding.done()
                        finishWhenSettled()
                    }
                }
            }
        }
    }
}
