package dev.pixelprobe;

import java.lang.reflect.*;
import java.util.Arrays;

/** Android app_process shell probe. Reflection preserves a dependency-free Java build.
 * GPL-2.0-only. See NOTICE for the inspected GPL reference implementation.
 * No recorder files, network sockets, auto-dial, permission grants, or settings writes.
 */
public final class Main {
    private static final String PERMISSION = "android.permission.CALL_AUDIO_INTERCEPTION";
    private static Object record, track;
    private static volatile boolean complete;
    private static final int RATE = 8000;

    public static void main(String[] args) {
        final ProbeOptions options;
        try { options = ProbeOptions.parse(args); }
        catch (RuntimeException e) { event("invalid_arguments", e.getMessage()); System.exit(2); return; }
        // Hard cap covers vendor Binder calls too; all audio handles die with this process.
        Thread watchdog = new Thread(() -> {
            try { Thread.sleep((options.seconds + 12L) * 1000); }
            catch (InterruptedException ignored) { return; }
            if (!complete) { event("watchdog_timeout", "Probe process terminated; verify normal call audio"); Runtime.getRuntime().halt(3); }
        }, "probe-deadline");
        watchdog.setDaemon(true); watchdog.start();
        Runtime.getRuntime().addShutdownHook(new Thread(Main::closeAudio, "probe-cleanup"));
        int exit = 0;
        try { run(options); }
        catch (Throwable e) {
            Throwable cause = e;
            while (cause instanceof InvocationTargetException && cause.getCause() != null) cause = cause.getCause();
            event("blocked", cause.getClass().getSimpleName() + ": " + String.valueOf(cause.getMessage())); exit = 1;
        } finally { closeAudio(); complete = true; watchdog.interrupt(); }
        System.exit(exit);
    }

    private static void run(ProbeOptions options) throws Exception {
        Class<?> process = cls("android.os.Process");
        int uid = (Integer) process.getMethod("myUid").invoke(null);
        if (uid != 2000) throw new IllegalStateException("Expected ADB/Shizuku shell UID 2000, got " + uid + "; do not use root");
        event("identity", "shell uid=2000");
        Class<?> version = cls("android.os.Build$VERSION");
        event("android", "sdk=" + version.getField("SDK_INT").getInt(null) + "; release=" + version.getField("RELEASE").get(null));
        Class<?> at = cls("android.app.ActivityThread");
        Class<?> looper = cls("android.os.Looper");
        if (looper.getMethod("myLooper").invoke(null) == null) looper.getMethod("prepareMainLooper").invoke(null);
        Object thread = at.getMethod("systemMain").invoke(null);
        Object system = at.getMethod("getSystemContext").invoke(thread);
        Class<?> contextClass = cls("android.content.Context");
        Object context = contextClass.getMethod("createPackageContext", String.class, int.class).invoke(system, "com.android.shell", 0);
        int pid = (Integer) process.getMethod("myPid").invoke(null);
        int permission = (Integer) contextClass.getMethod("checkPermission", String.class, int.class, int.class).invoke(context, PERMISSION, pid, uid);
        event("call_audio_permission", permission == 0 ? "granted" : "denied");
        Class<?> amClass = cls("android.media.AudioManager");
        Constructor<?> constructor = amClass.getDeclaredConstructor(contextClass); constructor.setAccessible(true);
        Object am = constructor.newInstance(context);
        int mode = (Integer) amClass.getMethod("getMode").invoke(am);
        event("audio_mode", Integer.toString(mode));
        Object binder = cls("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "audio");
        Object service = cls("android.media.IAudioService$Stub").getMethod("asInterface", cls("android.os.IBinder")).invoke(null, binder);
        Boolean capable = null;
        try {
            capable = (Boolean) cls("android.media.IAudioService").getMethod("isPstnCallAudioInterceptable").invoke(service);
            event("interceptable", capable.toString());
        } catch (ReflectiveOperationException e) { event("interceptable", "unknown: interface absent or denied"); }
        for (String method : new String[]{"getCallDownlinkExtractionAudioRecord", "getCallUplinkInjectionAudioTrack"}) {
            boolean exists = Arrays.stream(amClass.getMethods()).anyMatch(m -> m.getName().equals(method));
            event(method, exists ? "present" : "absent");
        }
        if (options.mode.equals("diagnose")) {
            event("result", "diagnostic_only; not proof of actual audio routing"); return;
        }
        if (permission != 0) throw new SecurityException("No CALL_AUDIO_INTERCEPTION; no escalation attempted");
        if (!Boolean.TRUE.equals(capable)) throw new IllegalStateException("Interception capability not confirmed; fail closed");
        ensureCall(am);
        // Construct attributed builders explicitly; do not use process-default attribution.
        if (options.captures()) record = createRecord(context);
        if (options.injects()) track = createTrack(context);
        if (record != null) {
            cls("android.media.AudioRecord").getMethod("startRecording").invoke(record);
            if ((Integer) cls("android.media.AudioRecord").getMethod("getRecordingState").invoke(record) != 3) throw new IllegalStateException("Capture not recording");
        }
        if (track != null) cls("android.media.AudioTrack").getMethod("play").invoke(track);
        event("test_started", options.mode + "; 8kHz PCM16; no audio files; no microphone/volume changes");
        long deadline = System.nanoTime() + options.seconds * 1_000_000_000L;
        byte[] capture = new byte[320];
        int maxPeak = 0, received = 0, written = 0;
        // At most one second of low-level tone; no speech or confidential information injected.
        byte[] tone = Pcm.tone(0, RATE, RATE);
        while (System.nanoTime() < deadline) {
            ensureCall(am);
            if (record != null) {
                int n = (Integer) cls("android.media.AudioRecord").getMethod("read", byte[].class, int.class, int.class, int.class)
                    .invoke(record, capture, 0, capture.length, 1); // READ_NON_BLOCKING
                if (n < 0) throw new IllegalStateException("Capture error " + n);
                if (n > 0) { maxPeak = Math.max(maxPeak, Pcm.peak(capture, n)); received += n; Arrays.fill(capture, (byte)0); }
            }
            if (track != null && written < tone.length) {
                int n = (Integer) cls("android.media.AudioTrack").getMethod("write", byte[].class, int.class, int.class, int.class)
                    .invoke(track, tone, written, Math.min(320, tone.length-written), 1); // WRITE_NON_BLOCKING
                if (n < 0) throw new IllegalStateException("Playback error " + n);
                written += n;
            }
            Thread.sleep(20);
        }
        Arrays.fill(capture, (byte)0); Arrays.fill(tone, (byte)0);
        int played = track == null ? 0 : (Integer) cls("android.media.AudioTrack").getMethod("getPlaybackHeadPosition").invoke(track);
        event("playback_frames", Integer.toString(played));
        event("metrics", "capture_bytes=" + received + "; peak=" + maxPeak + "; inject_bytes=" + written);
        if (record != null && received == 0) throw new IllegalStateException("No capture bytes; route not demonstrated");
        if (track != null && played < RATE) throw new IllegalStateException("Tone did not fully drain; not a completed injection test");
        if (track != null && written != RATE*2) throw new IllegalStateException("Incomplete tone write");
        event("result", "mechanical_run_finished; HUMAN_REMOTE_VERIFICATION_REQUIRED; not audio-route success");
    }

    private static Object format(int mask) throws Exception {
        Class<?> b = cls("android.media.AudioFormat$Builder"); Object builder = b.getConstructor().newInstance();
        b.getMethod("setSampleRate", int.class).invoke(builder, RATE);
        b.getMethod("setEncoding", int.class).invoke(builder, 2); // ENCODING_PCM_16BIT
        b.getMethod("setChannelMask", int.class).invoke(builder, mask);
        return b.getMethod("build").invoke(builder);
    }
    private static Object createRecord(Object context) throws Exception {
        Class<?> ab = cls("android.media.AudioAttributes$Builder"); Object attrs = ab.getConstructor().newInstance();
        ab.getMethod("setInternalCapturePreset", int.class).invoke(attrs, 3); // VOICE_DOWNLINK
        Object attributes = ab.getMethod("build").invoke(attrs);
        Class<?> rb = cls("android.media.AudioRecord$Builder"); Object builder = rb.getConstructor().newInstance();
        rb.getMethod("setContext", cls("android.content.Context")).invoke(builder, context);
        rb.getMethod("setAudioAttributes", cls("android.media.AudioAttributes")).invoke(builder, attributes);
        rb.getMethod("setAudioFormat", cls("android.media.AudioFormat")).invoke(builder, format(16)); // CHANNEL_IN_MONO
        rb.getMethod("setCallRedirectionMode", int.class).invoke(builder, 1); // CALL_REDIRECT_PSTN
        Object result = rb.getMethod("build").invoke(builder);
        if ((Integer) cls("android.media.AudioRecord").getMethod("getState").invoke(result) != 1) {
            cls("android.media.AudioRecord").getMethod("release").invoke(result); throw new IllegalStateException("Record uninitialized");
        }
        return result;
    }
    private static Object createTrack(Object context) throws Exception {
        Class<?> ab = cls("android.media.AudioAttributes$Builder"); Object attrs = ab.getConstructor().newInstance();
        ab.getMethod("setSystemUsage", int.class).invoke(attrs, 17); // USAGE_CALL_ASSISTANT
        ab.getMethod("setContentType", int.class).invoke(attrs, 1); // CONTENT_TYPE_SPEECH
        Object attributes = ab.getMethod("build").invoke(attrs);
        Class<?> tb = cls("android.media.AudioTrack$Builder"); Object builder = tb.getConstructor().newInstance();
        tb.getMethod("setContext", cls("android.content.Context")).invoke(builder, context);
        tb.getMethod("setAudioAttributes", cls("android.media.AudioAttributes")).invoke(builder, attributes);
        tb.getMethod("setAudioFormat", cls("android.media.AudioFormat")).invoke(builder, format(4)); // CHANNEL_OUT_MONO
        tb.getMethod("setCallRedirectionMode", int.class).invoke(builder, 1);
        Object result = tb.getMethod("build").invoke(builder);
        if ((Integer) cls("android.media.AudioTrack").getMethod("getState").invoke(result) != 1) {
            cls("android.media.AudioTrack").getMethod("release").invoke(result); throw new IllegalStateException("Track uninitialized");
        }
        return result;
    }
    private static void ensureCall(Object am) throws Exception {
        int mode = (Integer) cls("android.media.AudioManager").getMethod("getMode").invoke(am);
        if (mode != 2 && mode != 5) throw new IllegalStateException("No cellular call audio mode; mode=" + mode);
    }
    private static synchronized void closeAudio() {
        if (record != null) { cleanup(record, "android.media.AudioRecord", new String[]{"stop", "release"}); record = null; }
        if (track != null) { cleanup(track, "android.media.AudioTrack", new String[]{"pause", "flush", "stop", "release"}); track = null; }
    }
    private static void cleanup(Object object, String type, String[] methods) {
        for (String name : methods) try { cls(type).getMethod(name).invoke(object); } catch (Throwable ignored) {}
    }
    private static Class<?> cls(String name) throws ClassNotFoundException { return Class.forName(name); }
    private static void event(String name, String detail) {
        System.out.println("{\"event\":\"" + escape(name) + "\",\"detail\":\"" + escape(detail) + "\"}");
    }
    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }
}
