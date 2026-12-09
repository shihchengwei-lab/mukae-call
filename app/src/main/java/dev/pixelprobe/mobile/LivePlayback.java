package dev.pixelprobe.mobile;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

/** Holds prepared speech until the model is ready, then tracks the local play boundary. */
final class LivePlayback {
    private static final long STARTUP_LIMIT = TimeUnit.SECONDS.toNanos(12);
    private final ArrayDeque<byte[]> frames = new ArrayDeque<>();
    enum Capture { NONE, SILENCE, REPLY }
    private enum State { IDLE, WAITING, READY, TIMED_OUT }
    private State state = State.IDLE;
    private long deadline;
    private boolean drained;

    void start(long now) {
        if (state != State.IDLE) throw new IllegalStateException("Voice already started");
        state = State.WAITING;
        deadline = now + STARTUP_LIMIT;
    }

    void tick(long now, boolean modelReady) throws IOException {
        if (state == State.WAITING) {
            if (now - deadline >= 0) state = State.TIMED_OUT;
            else if (modelReady) state = State.READY;
        }
        if (state == State.TIMED_OUT) throw new IOException("GPT-Live startup timed out");
    }

    void queue(byte[] pcm) throws IOException {
        if (frames.size() + (pcm.length + 319) / 320 > 1000) throw new IOException("Voice playback buffer full");
        drained = false;
        for (int from = 0; from < pcm.length; from += 320) {
            frames.add(Arrays.copyOfRange(pcm, from, Math.min(from + 320, pcm.length)));
        }
    }

    byte[] next() {
        return state == State.READY ? frames.poll() : null;
    }

    void playedOut() {
        if (state == State.READY && frames.isEmpty()) drained = true;
    }

    Capture capture(boolean busy) {
        if (state != State.READY) return Capture.NONE;
        return !busy && drained ? Capture.REPLY : Capture.SILENCE;
    }

    boolean drained() { return drained; }
    void clear() { frames.clear(); }
}
