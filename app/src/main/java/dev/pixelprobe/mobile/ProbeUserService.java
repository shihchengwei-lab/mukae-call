package dev.pixelprobe.mobile;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.IBinder;
import android.os.Process;
import android.os.RemoteException;

import java.io.IOException;
import java.util.function.IntSupplier;

import dev.pixelprobe.ProbeOptions;
import dev.pixelprobe.ProbeSession;

import static dev.pixelprobe.mobile.PickupConversation.PendingReason;

public final class ProbeUserService extends IProbe.Stub {
    private static final int SHELL_UID = 2000;
    static final String SHIZUKU_PERMISSION = "moe.shizuku.manager.permission.API_V23";
    private final Context context;
    private final int appUid;
    private final StringBuilder events = new StringBuilder();
    private Thread worker;
    private volatile boolean cancelled;
    private boolean closing;
    private String state = "READY";
    private volatile int liveProgress = LiveProgress.IDLE;
    private volatile ConsentAudio consentAudio;

    public ProbeUserService(Context context) {
        if (Process.myUid() != SHELL_UID) throw new SecurityException("Shell mode is required");
        this.context = context;
        appUid = context.getApplicationInfo().uid;
        if (appUid < Process.FIRST_APPLICATION_UID) throw new SecurityException("Invalid app identity");
    }

    @Override public synchronized boolean start(String mode, boolean consent, IBinder owner)
            throws RemoteException {
        ProbeOptions options = consent
                ? ProbeOptions.parse(new String[]{mode, "--consenting-test-call"})
                : ProbeOptions.parse(new String[]{mode});
        return begin(owner, () -> ProbeSession.execute(options, context, () -> cancelled, this::recordEvent));
    }

    @Override public synchronized boolean startLive(String apiKey, byte[] opening, byte[] notice,
                                                     String bookingNumber, String stop, IBinder owner, ILiveResult result) throws RemoteException {
        requireApp();
        if (result == null || !PickupForm.validKey(apiKey) || bookingNumber == null
                || stop == null || stop.isBlank() || stop.length() > 160
                || bookingNumber.isBlank() || bookingNumber.length() > 80
                || !PickupForm.Live.validClip(opening, OpenAiLive.MAX_OPENING_BYTES)
                || !PickupForm.Live.validClip(notice, ConsentAudio.MAX_BYTES)) return false;
        return begin(owner, () -> {
            try { return runLive(apiKey, opening, notice, bookingNumber, stop, result); }
            finally { liveProgress = LiveProgress.FINISHED; consentAudio = null; }
        });
    }

    private boolean begin(IBinder owner, IntSupplier task) throws RemoteException {
        requireApp();
        if (context.checkPermission(SHIZUKU_PERMISSION, Binder.getCallingPid(), appUid)
                != PackageManager.PERMISSION_GRANTED) throw new SecurityException("Android permission revoked");
        if (closing || worker != null || owner == null) return false;
        IBinder.DeathRecipient onDeath = this::cancel;
        owner.linkToDeath(onDeath, 0);
        events.setLength(0);
        cancelled = false;
        state = "RUNNING";
        worker = new Thread(() -> run(task, owner, onDeath), "probe-session");
        worker.start();
        return true;
    }

    private int runLive(String apiKey, byte[] opening, byte[] notice, String bookingNumber, String stop, ILiveResult delivery) {
        liveProgress = LiveProgress.WAITING_CONSENT;
        var report = new PickupReportDelivery(text -> {
            try { delivery.deliver(text); }
            catch (RemoteException failure) { throw new IOException("Could not save the pickup report", failure); }
        });
        String result = PendingReason.NO_REPORT.report();
        int exit;
        try (OpenAiLive voice = new OpenAiLive(new OpenAiApi(context), apiKey, opening, bookingNumber,
                new PickupConversation.Place(stop, stop, null, null, "", ""),
                text -> saveReport(report, text), (name, elapsed) -> recordEvent(name, "", elapsed))) {
            ConsentAudio consent = new ConsentAudio(notice, voice);
            consentAudio = consent;
            try {
                exit = ProbeSession.executeLive(context, () -> cancelled, this::recordEvent, consent);
            } finally {
                liveProgress = LiveProgress.AUDIO_RELEASED;
            }
            if (consent.granted()) {
                result = exit == 0 ? voice.finish() : voice.reportOr(PendingReason.AUDIO_INTERRUPTED);
            } else {
                result = (consent.noticePlayed() ? PendingReason.NO_CONSENT : PendingReason.NOTICE_INTERRUPTED).report();
            }
        } catch (Exception failure) {
            exit = 1;
        }
        try { saveReport(report, result); }
        catch (IOException failure) { return 1; }
        return exit;
    }

    private void saveReport(PickupReportDelivery report, String text) throws IOException {
        if (report.save(text)) recordEvent("live_result_saved", "", 0);
    }

    private void run(IntSupplier task, IBinder owner, IBinder.DeathRecipient onDeath) {
        int exit = 1;
        try {
            exit = task.getAsInt();
        } finally {
            owner.unlinkToDeath(onDeath, 0);
            synchronized (this) {
                state = exit == 0 ? (cancelled ? "STOPPED" : "DONE") : "ERROR";
                worker = null;
                if (closing) System.exit(0);
            }
        }
    }

    private synchronized void recordEvent(String name, String detail, long elapsedMs) {
        if (events.length() < 6000 && !name.equals("probe_pid")) {
            events.append(elapsedMs).append(" ms  ").append(name).append("  ")
                    .append(detail).append('\n');
        }
    }

    @Override public void stop() {
        requireApp();
        cancel();
    }

    private synchronized void cancel() {
        if (worker != null) {
            cancelled = true;
            state = "STOPPING";
        }
    }

    @Override public int liveProgress() {
        requireApp();
        int progress = liveProgress;
        ConsentAudio consent = consentAudio;
        return progress == LiveProgress.WAITING_CONSENT && consent != null && consent.granted()
                ? LiveProgress.AGENT : progress;
    }

    @Override public synchronized String snapshot() {
        requireApp();
        return state + "\n" + events;
    }

    @Override public synchronized void destroy() {
        int caller = Binder.getCallingUid();
        if (caller != appUid && caller != SHELL_UID) throw new SecurityException("Invalid caller");
        closing = true;
        cancel();
        if (worker == null) System.exit(0);
    }

    private void requireApp() {
        if (Binder.getCallingUid() != appUid) throw new SecurityException("Invalid caller");
    }
}
