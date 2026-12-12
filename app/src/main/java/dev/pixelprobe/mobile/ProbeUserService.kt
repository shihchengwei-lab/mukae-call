package dev.pixelprobe.mobile

import android.content.Context
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.Process
import android.os.RemoteException
import dev.pixelprobe.ProbeOptions
import dev.pixelprobe.ProbeSession
import dev.pixelprobe.mobile.PickupConversation.PendingReason
import java.io.IOException
import java.util.function.Consumer

class ProbeUserService(private val context: Context) : IProbe.Stub() {
    companion object {
        private const val SHELL_UID = 2000
        const val SHIZUKU_PERMISSION = "moe.shizuku.manager.permission.API_V23"
    }

    private val appUid: Int
    private val events = StringBuilder()

    /** Changed under this object's lock. The running task reads [ProbeWorker.cancelled] without it. */
    @Volatile private var worker: ProbeWorker = ProbeWorker.Idle.READY

    /** Written by the live worker thread, read by the app's polls. */
    @Volatile private var stage: LiveStage = LiveStage.Idle

    init {
        if (Process.myUid() != SHELL_UID) throw SecurityException("Shell mode is required")
        appUid = context.applicationInfo.uid
        if (appUid < Process.FIRST_APPLICATION_UID) throw SecurityException("Invalid app identity")
    }

    @Synchronized
    override fun start(mode: String?, consent: Boolean, owner: IBinder?): Boolean {
        val options = ProbeOptions.forDiagnostic(mode, consent)
        return begin(owner) { ProbeSession.execute(options, context, { worker.cancelled }, this::recordEvent) }
    }

    @Synchronized
    override fun startLive(apiKey: String?, arrivalNotice: String?, owner: IBinder?, result: ILiveResult?): Boolean {
        requireApp()
        if (result == null || !PickupForm.validKey(apiKey) || arrivalNotice == null
                || arrivalNotice.codePoints().allMatch { Character.isWhitespace(it) }
                || arrivalNotice.length > 1800) return false
        return begin(owner) { runLive(apiKey, arrivalNotice, result) }
    }

    private fun begin(owner: IBinder?, task: () -> Int): Boolean {
        requireApp()
        if (context.checkPermission(SHIZUKU_PERMISSION, Binder.getCallingPid(), appUid)
                != PackageManager.PERMISSION_GRANTED) throw SecurityException("Android permission revoked")
        val idle = worker as? ProbeWorker.Idle
        if (idle == null || owner == null) return false
        val onDeath = IBinder.DeathRecipient { cancel() }
        owner.linkToDeath(onDeath, 0)
        events.setLength(0)
        worker = idle.begin()
        Thread({ run(task, owner, onDeath) }, "probe-session").start()
        return true
    }

    private fun runLive(apiKey: String?, arrivalNotice: String, delivery: ILiveResult): Int {
        val agent = LiveStage.Agent(stage)
        stage = agent
        val report = PickupReportDelivery { text ->
            try {
                delivery.deliver(text)
            } catch (failure: RemoteException) {
                throw IOException("Could not save the pickup report", failure)
            }
        }
        var result: String? = PendingReason.AUDIO_INTERRUPTED.report()
        var audio: LiveStage = agent
        var exit = 1
        try {
            LiveDialogue(OpenAiApi(context), apiKey, arrivalNotice) { keys, done ->
                delivery.pressKeys(keys, KeysAnswer(done))
            }.use { voice ->
                val end = ProbeSession.executeLive(context, { worker.cancelled }, this::recordEvent, voice)
                exit = if (end == ProbeSession.LiveEnd.CANCELLED || end == ProbeSession.LiveEnd.CALL_MODE_LOST) 0 else 1
                audio = if (exit == 0) agent.release() else agent.fail()
                stage = audio
                result = voice.report(end)
            }
        } catch (failure: Exception) {
            exit = 1
        }
        try {
            saveReport(report, result)
        } catch (failure: IOException) {
            exit = 1
        }
        stage = when (val last = audio) {
            is LiveStage.Released -> if (exit == 0) last.finish() else last.fail()
            is LiveStage.Agent -> last.fail()
            is LiveStage.Failed, is LiveStage.Idle, is LiveStage.Finished -> last
        }
        return exit
    }

    /** The phone's answer to one key request. Only the app may give it. */
    private inner class KeysAnswer(private val done: Consumer<String>) : IKeysPressed.Stub() {
        override fun pressed(outcome: String?) {
            if (Binder.getCallingUid() != appUid) throw SecurityException("Invalid caller")
            done.accept(outcome ?: KeyOutcome.NO_PHONE)
        }
    }

    @Throws(IOException::class)
    private fun saveReport(report: PickupReportDelivery, text: String?) {
        if (report.save(text)) recordEvent("live_result_saved", "", 0)
    }

    private fun run(task: () -> Int, owner: IBinder, onDeath: IBinder.DeathRecipient) {
        var exit = 1
        try {
            exit = task()
        } finally {
            owner.unlinkToDeath(onDeath, 0)
            synchronized(this) {
                when (val current = worker) {
                    is ProbeWorker.Open -> worker = current.finish(exit)
                    is ProbeWorker.Closing -> System.exit(0)
                    // Only this worker's begin() left Idle, so it cannot be Idle until this point.
                    is ProbeWorker.Idle -> {}
                }
            }
        }
    }

    @Synchronized
    private fun recordEvent(name: String?, detail: String?, elapsedMs: Long) {
        if (events.length < 6000 && name!! != "probe_pid") {
            events.append(elapsedMs).append(" ms  ").append(name).append("  ")
                    .append(detail).append('\n')
        }
    }

    override fun stop() {
        requireApp()
        cancel()
    }

    @Synchronized
    private fun cancel() {
        when (val current = worker) {
            is ProbeWorker.Running -> worker = current.cancel()
            is ProbeWorker.Stopping, is ProbeWorker.Closing, is ProbeWorker.Idle -> {}
        }
    }

    override fun liveProgress(): Int {
        requireApp()
        return stage.code
    }

    @Synchronized
    override fun snapshot(): String {
        requireApp()
        return worker.label + "\n" + events
    }

    @Synchronized
    override fun destroy() {
        val caller = Binder.getCallingUid()
        if (caller != appUid && caller != SHELL_UID) throw SecurityException("Invalid caller")
        when (val current = worker) {
            is ProbeWorker.Open -> worker = current.close()
            is ProbeWorker.Closing -> {}
            is ProbeWorker.Idle -> System.exit(0)
        }
    }

    private fun requireApp() {
        if (Binder.getCallingUid() != appUid) throw SecurityException("Invalid caller")
    }
}
