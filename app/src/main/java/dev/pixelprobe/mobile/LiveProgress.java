package dev.pixelprobe.mobile;

/** Internal Binder status. Existing logs stay separate from decisions. */
final class LiveProgress {
    static final int IDLE = 0;
    static final int AGENT = 2;
    static final int AUDIO_RELEASED = 3;
    static final int FINISHED = 4;
    static final int AUDIO_FAILED = 5;

    private LiveProgress() {}
}
