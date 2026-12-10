package dev.pixelprobe;

import java.lang.reflect.*;
import java.util.Arrays;

/** Android app_process shell probe. Reflection preserves a dependency-free Java build.
 * GPL-2.0-only. See NOTICE for the inspected GPL reference implementation.
 * No recorder files, network sockets, auto-dial, permission grants, or settings writes.
 */
public final class ProbeSession {
    private static final String PERMISSION = "android.permission.CALL_AUDIO_INTERCEPTION";
    private final AudioResources audio;
    private final Events events;
    private static final int RATE = 8000;
    private final long startNanos = System.nanoTime();

    public interface LiveAudio {
        void open() throws Exception;
        // Only PCM wholly after the current playback boundary reaches this method.
        void capture(byte[] pcm, int length) throws Exception;
        default void uncertainCapture(byte[] pcm, int length) { discardedCapture(pcm, length); }
        default void discardedCapture(byte[] pcm, int length) {}
        byte[] playback() throws Exception;
        // A duplex opening consumes the remote downlink even while the uplink is playing.
        default boolean takeDownlink(byte[] pcm, int length) throws Exception { return false; }
        default boolean takePlaybackInterruption() { return false; }
        default void tick() throws Exception {}
        default void playbackDrained() {}
        default boolean complete() { return false; }
    }

    private final LiveAudio live;
    private final Object serviceContext;
    private final java.util.function.BooleanSupplier cancelled;

    private ProbeSession(Object serviceContext, java.util.function.BooleanSupplier cancelled, Events events, LiveAudio live) {
        this.live = live;
        this.serviceContext = java.util.Objects.requireNonNull(serviceContext);
        this.cancelled = cancelled;
        this.events = events;
        this.audio = new AudioResources(this::event);
    }

    public static int execute(ProbeOptions options, Object serviceContext,
            java.util.function.BooleanSupplier cancelled, Events events) {
        return new ProbeSession(serviceContext, cancelled, events, null).execute(options);
    }

    public static int executeLive(Object serviceContext, java.util.function.BooleanSupplier cancelled,
            Events events, LiveAudio live) {
        ProbeOptions options = ProbeOptions.DUPLEX;
        return new ProbeSession(serviceContext, cancelled, events, java.util.Objects.requireNonNull(live))
                .execute(options);
    }

    private int execute(ProbeOptions options) {
        DeadlineWatchdog watchdog = DeadlineWatchdog.forProcess(live == null ? 17_000 : 142_000);
        Thread hook = new Thread(audio::close, "probe-cleanup");
        Runtime.getRuntime().addShutdownHook(hook);
        int exit = 0;
        try { audio.run(() -> run(options)); }
        catch (Throwable failure) {
            Throwable cause = failure;
            while (cause instanceof InvocationTargetException && cause.getCause() != null) cause = cause.getCause();
            event("blocked", cause.getClass().getSimpleName() + ": " + cause.getMessage());
            exit = 1;
        } finally {
            Runtime.getRuntime().removeShutdownHook(hook);
        }
        event("probe_finished", "exit=" + exit);
        if (!watchdog.complete()) Runtime.getRuntime().halt(3);
        return exit;
    }

    @FunctionalInterface
    public interface Events {
        void emit(String name, String detail, long elapsedMs);
    }

    private void run(ProbeOptions options) throws Exception {
        Class<?> process = cls("android.os.Process");
        int uid = (Integer) process.getMethod("myUid").invoke(null);
        if (uid != 2000) throw new IllegalStateException("Expected ADB/Shizuku shell UID 2000, got " + uid + "; do not use root");
        event("identity", "shell uid=2000");
        Class<?> version = cls("android.os.Build$VERSION");
        event("android", "sdk=" + version.getField("SDK_INT").getInt(null) + "; release=" + version.getField("RELEASE").get(null));
        Class<?> at = cls("android.app.ActivityThread");
        Object thread = at.getMethod("currentActivityThread").invoke(null);
        if (thread == null) throw new IllegalStateException("Android runtime context unavailable");
        Class<?> contextClass = cls("android.content.Context");
        Object context = contextClass.getMethod("createPackageContext", String.class, int.class).invoke(serviceContext, "com.android.shell", 0);
        // createPackageContext inherits the system context's operation package.
        // Create a fresh context from the shell LoadedApk instead; no UID,
        // permissions, system settings, or framework fields are changed.
        Class<?> contextImpl = cls("android.app.ContextImpl");
        Field packageInfo = contextImpl.getDeclaredField("mPackageInfo");
        packageInfo.setAccessible(true);
        Method createAppContext = contextImpl.getDeclaredMethod("createAppContext", at, cls("android.app.LoadedApk"));
        createAppContext.setAccessible(true);
        context = createAppContext.invoke(null, thread, packageInfo.get(context));
        int pid = (Integer) process.getMethod("myPid").invoke(null);
        event("probe_pid", Integer.toString(pid));
        // Read-only identity checks: a permission check alone does not verify the
        // AttributionSource that the native audio constructor will receive.
        Object attribution = contextClass.getMethod("getAttributionSource").invoke(context);
        Class<?> attributionClass = cls("android.content.AttributionSource");
        int attributionUid = (Integer) attributionClass.getMethod("getUid").invoke(attribution);
        Object attributionPackage = attributionClass.getMethod("getPackageName").invoke(attribution);
        event("audio_context_attribution", "uid=" + attributionUid + "; package=" + attributionPackage
                + "; matches_shell=" + (attributionUid == uid && "com.android.shell".equals(attributionPackage)));
        for (String audioPermission : new String[]{"android.permission.RECORD_AUDIO", "android.permission.CAPTURE_AUDIO_OUTPUT"}) {
            int grant = (Integer) contextClass.getMethod("checkPermission", String.class, int.class, int.class)
                    .invoke(context, audioPermission, pid, uid);
            event(audioPermission, grant == 0 ? "granted" : "denied");
        }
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
        if (options == ProbeOptions.DIAGNOSE) {
            event("result", "diagnostic_only; not proof of actual audio routing"); return;
        }
        if (attributionUid != uid || !"com.android.shell".equals(attributionPackage))
            throw new IllegalStateException("Audio context attribution does not match shell; no audio opened");
        if (permission != 0) throw new SecurityException("No CALL_AUDIO_INTERCEPTION; no escalation attempted");
        if (!Boolean.TRUE.equals(capable)) throw new IllegalStateException("Interception capability not confirmed; fail closed");
        if (cancelled.getAsBoolean()) { event("cancelled", "before audio opened"); return; }
        ensureCall(am);
        if (live != null) {
            live.open();
            if (cancelled.getAsBoolean()) { event("cancelled", "before audio opened"); return; }
            ensureCall(am);
        }
        // Construct attributed builders explicitly; do not use process-default attribution.
        Object record = null, track = null;
        if (options.captures()) { record = createRecord(context); audio.adoptRecord(recordHandle(record)); }
        if (options.injects()) { track = createTrack(context); audio.adoptTrack(trackHandle(track)); }
        if (record != null) {
            cls("android.media.AudioRecord").getMethod("startRecording").invoke(record);
            if ((Integer) cls("android.media.AudioRecord").getMethod("getRecordingState").invoke(record) != 3) throw new IllegalStateException("Capture not recording");
        }
        if (track != null) cls("android.media.AudioTrack").getMethod("play").invoke(track);
        event("test_started", options.name().toLowerCase(java.util.Locale.ROOT) + "; 8kHz PCM16; no audio files; no microphone/volume changes");
        if (live != null) {
            streamCall(am, record, track);
            return;
        }
        long deadline = System.nanoTime() + 5_000_000_000L;
        byte[] capture = new byte[320];
        int maxPeak = 0, received = 0, written = 0;
        byte[] tone = Pcm.tone(0, 8000, 8000);
        while (System.nanoTime() < deadline) {
            if (cancelled.getAsBoolean()) { event("cancelled", "audio stopped"); return; }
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
        if (track != null && played < tone.length / 2) throw new IllegalStateException("Tone did not fully drain; not a completed injection test");
        if (track != null && written != tone.length) throw new IllegalStateException("Incomplete tone write");
        event("result", "mechanical_run_finished; HUMAN_REMOTE_VERIFICATION_REQUIRED; not audio-route success");
    }

    private void streamCall(Object manager, Object record, Object track) throws Exception {
        Method read = cls("android.media.AudioRecord")
                .getMethod("read", byte[].class, int.class, int.class, int.class);
        Method write = cls("android.media.AudioTrack")
                .getMethod("write", byte[].class, int.class, int.class, int.class);
        Method playbackHead = cls("android.media.AudioTrack").getMethod("getPlaybackHeadPosition");
        Class<?> timestampClass = cls("android.media.AudioTimestamp");
        Object timestamp = timestampClass.getConstructor().newInstance();
        Method captureTimestamp = cls("android.media.AudioRecord").getMethod("getTimestamp", timestampClass, int.class);
        Field framePosition = timestampClass.getField("framePosition");
        Field nanoTime = timestampClass.getField("nanoTime");
        int monotonic = timestampClass.getField("TIMEBASE_MONOTONIC").getInt(null);
        Method readRoute = cls("android.media.AudioRecord").getMethod("getRoutedDevice");
        Method writeRoute = cls("android.media.AudioTrack").getMethod("getRoutedDevice");
        Method routeId = cls("android.media.AudioDeviceInfo").getMethod("getId");
        Integer captureRoute = null;
        Integer playbackRoute = null;
        PostPlaybackCapture boundary = new PostPlaybackCapture();
        long writtenBytes = 0;
        long lastPlaybackHead = 0;
        long deadline = System.nanoTime() + 120_000_000_000L;
        byte[] input = new byte[320];
        byte[] output = null;
        int offset = 0;
        while (!cancelled.getAsBoolean() && System.nanoTime() < deadline) {
            int mode = (Integer) manager.getClass().getMethod("getMode").invoke(manager);
            if (mode != 2 && mode != 5) {
                event("call_mode_lost", "mode=" + mode);
                return;
            }
            Integer readId = audioRoute(readRoute, record, routeId);
            Integer writeId = audioRoute(writeRoute, track, routeId);
            if ((captureRoute != null && !captureRoute.equals(readId))
                    || (playbackRoute != null && !playbackRoute.equals(writeId))) {
                throw new IllegalStateException("Call audio route changed");
            }
            captureRoute = readId;
            playbackRoute = writeId;
            int readCount = (Integer) read.invoke(record, input, 0, input.length, 1);
            if (readCount < 0 || readCount > input.length || readCount % 2 != 0)
                throw new IllegalStateException("Invalid call audio frame");
            if ((Integer) captureTimestamp.invoke(record, timestamp, monotonic) == 0) {
                boundary.timestamp(framePosition.getLong(timestamp), nanoTime.getLong(timestamp), System.nanoTime());
            }
            if (readCount > 0) {
                try {
                    boundary.deliver(live, input, readCount, live.takeDownlink(input, readCount));
                } finally {
                    Arrays.fill(input, (byte) 0);
                }
            }
            if (live.takePlaybackInterruption()) {
                Class<?> trackClass = cls("android.media.AudioTrack");
                trackClass.getMethod("pause").invoke(track);
                trackClass.getMethod("flush").invoke(track);
                output = null;
                offset = 0;
                writtenBytes = 0;
                lastPlaybackHead = 0;
                trackClass.getMethod("play").invoke(track);
                boundary.drained(System.nanoTime());
                live.playbackDrained();
            }
            live.tick();
            // AudioTrack decides when its buffer has room. Drain queued frames until it is full.
            boolean noQueuedFrame = false;
            for (int frame = 0; frame < 4; frame++) {
                if (output == null) {
                    output = live.playback();
                    offset = 0;
                    if (output != null) boundary.playing();
                }
                if (output == null) {
                    noQueuedFrame = true;
                    break;
                }
                int sent = (Integer) write.invoke(track, output, offset, output.length - offset, 1);
                if (sent < 0 || sent > output.length - offset || sent % 2 != 0)
                    throw new IllegalStateException("Invalid call playback write");
                offset += sent;
                writtenBytes += sent;
                if (offset < output.length) break;
                output = null;
            }
            long played = Integer.toUnsignedLong((Integer) playbackHead.invoke(track));
            if (played < lastPlaybackHead) throw new IllegalStateException("Call playback position reset");
            lastPlaybackHead = played;
            if (noQueuedFrame && writtenBytes > 0 && played >= writtenBytes / 2) {
                boundary.drained(System.nanoTime());
                live.playbackDrained();
                if (live.complete()) return;
            }
            Thread.sleep(19);
        }
        event("cancelled", cancelled.getAsBoolean() ? "audio stopped" : "live test duration reached");
    }

    private static Integer audioRoute(Method getDevice, Object stream, Method getId) throws Exception {
        Object device = getDevice.invoke(stream);
        return device == null ? null : (Integer) getId.invoke(device);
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
        return rb.getMethod("build").invoke(builder);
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
        return tb.getMethod("build").invoke(builder);
    }
    private void ensureCall(Object am) throws Exception {
        int mode = (Integer) cls("android.media.AudioManager").getMethod("getMode").invoke(am);
        if (mode != 2 && mode != 5) {
            event("call_mode_lost", "mode=" + mode);
            throw new IllegalStateException("No cellular call audio mode; mode=" + mode);
        }
    }
    // Reflection belongs to the Android boundary, not the ownership state machine.
    private static Object audioCall(Object object, String method) throws Exception {
        try { return object.getClass().getMethod(method).invoke(object); }
        catch (InvocationTargetException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw failure;
        }
    }
    private static AudioResources.RecordHandle recordHandle(final Object object) {
        return new AudioResources.RecordHandle() {
            public void stop() throws Exception { audioCall(object, "stop"); }
            public void release() throws Exception { audioCall(object, "release"); }
            public int getState() throws Exception { return (Integer) audioCall(object, "getState"); }
        };
    }
    private static AudioResources.TrackHandle trackHandle(final Object object) {
        return new AudioResources.TrackHandle() {
            public void pause() throws Exception { audioCall(object, "pause"); }
            public void flush() throws Exception { audioCall(object, "flush"); }
            public void stop() throws Exception { audioCall(object, "stop"); }
            public void release() throws Exception { audioCall(object, "release"); }
            public int getState() throws Exception { return (Integer) audioCall(object, "getState"); }
        };
    }
    private static Class<?> cls(String name) throws ClassNotFoundException { return Class.forName(name); }
    private void event(String name, String detail) {
        events.emit(name, detail, (System.nanoTime() - startNanos) / 1_000_000L);
    }
}
