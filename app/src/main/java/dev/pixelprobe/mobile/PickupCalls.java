package dev.pixelprobe.mobile;

import android.Manifest;
import android.app.role.RoleManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import android.telecom.Call;
import android.telecom.PhoneAccount;
import android.telecom.PhoneAccountHandle;
import android.telecom.TelecomManager;
import android.telephony.PhoneNumberUtils;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import rikka.shizuku.Shizuku;

import static dev.pixelprobe.mobile.PickupConversation.PendingReason;

/** Process-wide owner of a requested pickup call, independent of either activity. */
final class PickupCalls {
    static final String ATTEMPT = "dev.pixelprobe.mobile.PICKUP_ATTEMPT";
    private static PickupCalls instance;

    static PickupCalls get(Context context) {
        if (instance == null) instance = new PickupCalls(context.getApplicationContext(),
                new java.util.concurrent.ThreadPoolExecutor(1, 1, 0, java.util.concurrent.TimeUnit.SECONDS,
                        new java.util.concurrent.ArrayBlockingQueue<>(1)),
                Executors.newSingleThreadExecutor(), Executors.newSingleThreadExecutor());
        return instance;
    }

    static boolean audioAuthorized() {
        return Shizuku.pingBinder() && Shizuku.getUid() == 2000 && Shizuku.getVersion() >= 13
                && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
    }

    private final Context context;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final SharedPreferences results;
    private CallReports reports;
    private final Set<Runnable> observers = new LinkedHashSet<>();
    private String callStatus;
    private final TelecomManager telecom;
    private final IBinder owner = new Binder();
    private final Shizuku.UserServiceArgs serviceArgs = new Shizuku.UserServiceArgs(
            new ComponentName("dev.pixelprobe.mobile", ProbeUserService.class.getName()))
            .tag("pickup-call").processNameSuffix("pickup_call").daemon(false).version(17);
    private Attempt current;

    private PickupContact contact;
    PickupContact activeContact() {
        return current == null ? null : current.contact;
    }

    // One live attempt, one outstanding start/poll, and one terminal write per attempt.
    private final Executor audioRequests, audioCleanup, reportWrites;

    PickupCalls(Context context, Executor audioRequests, Executor audioCleanup, Executor reportWrites) {
        this.audioRequests = audioRequests;
        this.audioCleanup = audioCleanup;
        this.reportWrites = reportWrites;
        this.context = context;
        telecom = context.getSystemService(TelecomManager.class);
        results = context.getSharedPreferences("live_result", Context.MODE_PRIVATE);
        callStatus = "";
        reports = new CallReports(results);
    }

    String report() { return reports.currentReport(); }
    String history(String scope) { return reports.history(scope); }
    void stayDeleted(ArrivalRoute route) {
        if (busy()) throw new IllegalStateException("Cannot remove an active call");
        String simulation = CallReports.scope(route, true), real = CallReports.scope(route, false);
        if (contact != null && contact.belongsTo(route.id())) contact = null;
        if (reports.selected(simulation) || reports.selected(real)) reports = new CallReports(results);
    }
    String callStatus() { return contact == null ? callStatus : contact.phoneStatus(); }
    void observe(Runnable listener) { observers.add(listener); }
    void removeObserver(Runnable listener) { observers.remove(listener); }

    private void notifyObservers() { handler.post(() -> observers.forEach(Runnable::run)); }

    boolean busy() { return current != null; }

    boolean owns(Call call) { return call != null && current != null && current.call == call; }

    PickupContact start(PickupForm.Ready request) {
        if (busy()) return null;
        contact = new PickupContact(new PickupContact.Booking(request.stay(), request.simulated()));
        if (!request.simulated() && !readyToDial()) {
            status("請先完成 SIM 撥號及 Shizuku 設定。");
            return contact;
        }
        PhoneAccountHandle sim = null;
        if (!request.simulated()) {
            try {
                sim = chooseSim();
                if (sim == null || telecom.isInCall()) {
                    status("請設定用於撥號的預設 SIM，並先結束其他通話。");
                    return contact;
                }
            } catch (RuntimeException failure) {
                status("無法取得 SIM 的撥號權限。");
                return contact;
            }
        }
        Attempt attempt = new Attempt(request, sim, contact);
        if (!reports.begin(attempt.id, request.stay().route(), request.simulated())) {
            contact.savedReport(reports.currentReport());
            notifyObservers();
            return contact;
        }
        current = attempt;
        if (request.simulated()) attempt.flow.start(request.stay().route().phone());
        else attempt.prepare();
        return contact;
    }

    boolean readyToDial() {
        try {
            return telecom != null && context.getSystemService(RoleManager.class).isRoleHeld(RoleManager.ROLE_DIALER)
                    && context.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
                    && context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
                    && context.checkSelfPermission(ProbeUserService.SHIZUKU_PERMISSION) == PackageManager.PERMISSION_GRANTED
                    && audioAuthorized();
        } catch (RuntimeException failure) {
            return false;
        }
    }

    @SuppressWarnings("MissingPermission")
    private PhoneAccountHandle chooseSim() {
        PhoneAccountHandle preferred = telecom.getDefaultOutgoingPhoneAccount(PhoneAccount.SCHEME_TEL);
        PhoneAccountHandle only = null;
        int count = 0;
        for (PhoneAccountHandle handle : telecom.getCallCapablePhoneAccounts()) {
            PhoneAccount account = telecom.getPhoneAccount(handle);
            if (account == null || !account.hasCapabilities(PhoneAccount.CAPABILITY_SIM_SUBSCRIPTION)) continue;
            if (handle.equals(preferred)) return handle;
            only = handle;
            count++;
        }
        return count == 1 ? only : null;
    }

    private void status(String text) {
        callStatus = text;
        if (contact != null) contact.progress(text);
        notifyObservers();
    }

    void telecomEvent(Call call, boolean removed, boolean competing) {
        Attempt attempt = current;
        if (attempt == null || attempt.request.simulated()) return;
        if (attempt.call != null && call != attempt.call) return;
        if (removed && attempt.call == call) {
            attempt.disconnected();
            return;
        }
        Call.Details details = call.getDetails();
        if (details == null) return;
        Bundle extras = details.getIntentExtras();
        if (attempt.call == null) {
            Uri address = details.getHandle();
            if (extras == null || !attempt.id.equals(extras.getString(ATTEMPT))
                    || details.getCallDirection() != Call.Details.DIRECTION_OUTGOING
                    || !attempt.sim.equals(details.getAccountHandle()) || address == null
                    || !"tel".equals(address.getScheme())) return;
            String number = address.getSchemeSpecificPart();
            if (!attempt.request.stay().route().phone().equals(number)
                    && !attempt.request.stay().route().phone().equals(PhoneNumberUtils.formatNumberToE164(number,
                            attempt.request.stay().route().phone().startsWith("+886") ? "TW" : "JP"))) return;
            attempt.call = call;
        }
        int state = details.getState();
        if (removed || state == Call.STATE_DISCONNECTED) {
            attempt.disconnected();
        } else if (attempt.contact.end() == PickupContact.End.AWAITING_CONTROL || state == Call.STATE_DISCONNECTING) {
            attempt.requestHangup();
        } else if (competing || (state == Call.STATE_HOLDING
                   && attempt.flow.state() instanceof PickupCallFlow.State.Connected)) {
            attempt.requestHangup();
        } else if (state == Call.STATE_ACTIVE && attempt.contact.end() == PickupContact.End.OPEN && !attempt.agentFinished) {
            attempt.flow.connected(attempt.id);
        } else if (state == Call.STATE_DIALING && attempt.contact.end() == PickupContact.End.OPEN) {
            attempt.flow.ringing(attempt.id);
        }
    }

    private final class Attempt implements PickupCallFlow.Port, ServiceConnection {
        private final String id = UUID.randomUUID().toString();
        private final PickupForm.Ready request;
        private final PhoneAccountHandle sim;
        private final PickupCallFlow flow = new PickupCallFlow(id, this);
        private Call call;
        private IProbe service;
        private boolean bound;
        private final PickupContact contact;
        private volatile boolean agentFinished;
        private volatile boolean stopping;
        private boolean reportSettled;
        private boolean unbinding;
        private int progress = LiveProgress.IDLE;

        Attempt(PickupForm.Ready request, PhoneAccountHandle sim, PickupContact contact) {
            this.contact = contact;
            this.request = request;
            this.sim = sim;
        }

        void prepare() {
            status("正在連接通話音訊…");
            try {
                bound = true;
                Shizuku.bindUserService(serviceArgs, this);
                handler.postDelayed(() -> {
                    if (current == this && service == null) result(PendingReason.AUDIO_NOT_STARTED.report());
                }, 10000);
            } catch (RuntimeException failure) {
                result(PendingReason.AUDIO_NOT_STARTED.report());
            }
        }

        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (current != this || agentFinished) return;
            service = IProbe.Stub.asInterface(binder);
            flow.start(request.stay().route().phone());
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            if (current != this) return;
            agentEnded(PendingReason.AUDIO_INTERRUPTED.report());
        }

        @SuppressWarnings("MissingPermission")
        @Override public void dial(String run, String number) {
            if (request.simulated()) {
                status("模擬撥號：" + number);
                ArrivalSimulation.simulateDial(flow, run, (ms, action) -> handler.postDelayed(action, ms));
                return;
            }
            if (!PickupCallFlow.supportedNumber(number) || !readyToDial()) {
                flow.unobserved(id, PendingReason.DIAL_NOT_READY.report());
                return;
            }
            try {
                if (telecom.isInCall() || !sim.equals(chooseSim())) {
                    flow.unobserved(id, PendingReason.DIAL_NOT_READY.report());
                    return;
                }
            } catch (RuntimeException unavailable) {
                flow.unobserved(id, PendingReason.DIAL_NOT_READY.report());
                return;
            }
            Bundle marker = new Bundle();
            marker.putString(ATTEMPT, id);
            Bundle extras = new Bundle();
            extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, sim);
            extras.putBundle(TelecomManager.EXTRA_OUTGOING_CALL_EXTRAS, marker);
            handler.postDelayed(() -> {
                if (current == this && flow.expireConnectionWait()) agentEnded(PendingReason.CONNECTION_TIMEOUT.report());
            }, 45000);
            try {
                telecom.placeCall(Uri.fromParts("tel", number, null), extras);
            } catch (RuntimeException failure) {
                agentEnded(PendingReason.DIAL_UNOBSERVED.report());
            }
        }

        @Override public void startAgent(String run) {
            if (!(request instanceof PickupForm.Live live)) {
                handler.postDelayed(() -> {
                    if (current != this || !(flow.state() instanceof PickupCallFlow.State.Connected)) return;
                    save(ArrivalSimulation.report(request.stay().route()));
                    flow.ended(id);
                }, 1600);
                return;
            }
            IProbe peer = service;
            audioRequest(() -> !stopping && !agentFinished
                    && peer.startLive(live.key, live.stay().opening(), owner, new ResultDelivery()) ? 1 : 0,
                    started -> {
                        if (started == 0) agentEnded(PendingReason.AGENT_NOT_STARTED.report());
                        else handler.postDelayed(this::pollAgent, 300);
                    });
        }

        @FunctionalInterface
        private interface AudioRequest { int execute() throws RemoteException; }

        private void audioRequest(AudioRequest request, java.util.function.IntConsumer receive) {
            var pending = new java.util.concurrent.atomic.AtomicBoolean(true);
            Runnable timeout = () -> {
                if (pending.compareAndSet(true, false) && current == this && !agentFinished)
                    agentEnded(PendingReason.AUDIO_INTERRUPTED.report());
            };
            handler.postDelayed(timeout, 10_000);
            try {
                audioRequests.execute(() -> {
                    if (!pending.get()) return;
                    int result;
                    try { result = request.execute(); }
                    catch (RemoteException | RuntimeException failure) { result = -1; }
                    if (!pending.compareAndSet(true, false)) return;
                    handler.removeCallbacks(timeout);
                    int reply = result;
                    handler.post(() -> {
                        if (current != this || agentFinished) return;
                        if (reply < 0) agentEnded(PendingReason.AUDIO_INTERRUPTED.report());
                        else receive.accept(reply);
                    });
                });
            } catch (java.util.concurrent.RejectedExecutionException occupied) {
                handler.removeCallbacks(timeout);
                timeout.run();
            }
        }

        private void pollAgent() {
            if (current != this || agentFinished) return;
            IProbe peer = service;
            audioRequest(peer::liveProgress, this::progressReceived);
        }

        private void progressReceived(int latest) {
            if (current != this || agentFinished) return;
            if (latest == LiveProgress.FINISHED) {
                agentEnded(PendingReason.NO_REPORT.report(), false);
                return;
            }
            if (latest != progress) {
                progress = latest;
                if (latest == LiveProgress.AUDIO_RELEASED || latest == LiveProgress.AUDIO_FAILED) {
                    // Audio is no longer available. Bound final delivery, not the conversation.
                    if (latest == LiveProgress.AUDIO_FAILED) requestHangup();
                    handler.postDelayed(() -> {
                        if (current == this && !agentFinished && progress == latest)
                            agentEnded(latest == LiveProgress.AUDIO_FAILED
                                    ? PendingReason.AUDIO_INTERRUPTED.report() : PendingReason.NO_REPORT.report(), latest == LiveProgress.AUDIO_FAILED);
                    }, 10_000);
                }
                else if (latest == LiveProgress.AGENT && contact.end() == PickupContact.End.OPEN)
                    status("正在聆聽櫃檯並聯絡接送。");
            }
            handler.postDelayed(this::pollAgent, 300);
        }

        void requestHangup() {
            if (call == null || !contact.requestHangup()) return;
            notifyObservers();
            handler.postDelayed(() -> {
                if (current == this && contact.missingDisconnect()) notifyObservers();
            }, 8_000);
            try {
                if (call.getDetails().getState() != Call.STATE_DISCONNECTING) call.disconnect();
            } catch (RuntimeException failure) {
                if (contact.missingDisconnect()) notifyObservers();
                if (!agentFinished) stopAgent(id);
                return;
            }
            if (!agentFinished && (progress == LiveProgress.IDLE || progress == LiveProgress.AGENT)
                    && flow.state() instanceof PickupCallFlow.State.Connected) stopAgent(id);
        }

        void disconnected() {
            if (!contact.disconnected()) return;
            flow.ended(id);
            finishWhenSettled();
        }

        private void agentEnded(String pending) { agentEnded(pending, true); }

        private void agentEnded(String pending, boolean terminateCall) {
            if (agentFinished) return;
            agentFinished = true;
            stopping = true;
            if (terminateCall && contact.end() != PickupContact.End.DISCONNECTED && !(flow.state() instanceof PickupCallFlow.State.Ready)
                    && !(flow.state() instanceof PickupCallFlow.State.Unobserved)) {
                if (call != null) requestHangup();
                else {
                    contact.awaitHangupControl();
                    notifyObservers();
                }
            }
            unbindAudio();
            reportWrites.execute(() -> {
                save(pending);
                handler.post(() -> {
                    reportSettled = true;
                    finishWhenSettled();
                });
            });
        }

        private void finishWhenSettled() {
            if (!reportSettled || unbinding) return;
            if (contact.end() == PickupContact.End.DISCONNECTED) release("電話已斷線");
            else if (flow.state() instanceof PickupCallFlow.State.Ready || flow.state() instanceof PickupCallFlow.State.Unobserved) release("尚未撥號");
        }

        @Override public void stopAgent(String run) {
            if (request.simulated()) {
                result(PendingReason.SIMULATION_STOPPED.report());
                return;
            }
            stopping = true;
            IProbe peer = service;
            if (peer != null && !agentFinished) audioCleanup.execute(() -> {
                try { peer.stop(); }
                catch (RemoteException | RuntimeException failure) { handler.post(() -> onServiceDisconnected(null)); }
            });
        }

        @Override public void status(String text) { PickupCalls.this.status(text); }

        private PickupResultStore.Save save(String text) {
            var outcome = reports.save(id, text);
            if (outcome == PickupResultStore.Save.STORED || outcome == PickupResultStore.Save.UNCERTAIN) {
                contact.savedReport(outcome == PickupResultStore.Save.STORED ? text : PendingReason.SAVE_UNCERTAIN.report());
                notifyObservers();
            }
            return outcome;
        }

        private final class ResultDelivery extends ILiveResult.Stub {

            @Override public void deliver(String text) throws RemoteException {
                if (Binder.getCallingUid() != 2000) throw new SecurityException("Invalid result sender");
                switch (save(text)) {
                    case STORED, SAME -> { }
                    case STALE -> throw new RemoteException("Stale pickup result");
                    case REJECTED, UNCERTAIN -> throw new RemoteException("Could not write the pickup result");
                }
            }
        }

        @Override public void result(String text) {
            if (current != this || agentFinished) return;
            if (request.simulated()) {
                save(text);
                release("模擬通話已結束");
            } else agentEnded(text);
        }

        private void release(String finalStatus) {
            if (current != this) return;
            current = null;
            unbindAudio();
            status(finalStatus);
        }

        private void unbindAudio() {
            if (bound) {
                bound = false;
                unbinding = true;
                audioCleanup.execute(() -> {
                    try { Shizuku.unbindUserService(serviceArgs, this, true); }
                    catch (RuntimeException ignored) { /* Already disconnected. */ }
                    finally { handler.post(() -> { unbinding = false; finishWhenSettled(); }); }
                });
            }
        }
    }
}
