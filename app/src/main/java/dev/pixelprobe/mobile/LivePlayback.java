package dev.pixelprobe.mobile;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

/** Bounded model audio queue with a startup deadline. */
final class LivePlayback {
    private static final long STARTUP_LIMIT = TimeUnit.SECONDS.toNanos(12);
    private final ArrayDeque<byte[]> frames = new ArrayDeque<>();
    private enum State { IDLE, WAITING, READY, TIMED_OUT }
    private State state = State.IDLE;
    private long deadline;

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
        for (int from = 0; from < pcm.length; from += 320) {
            frames.add(Arrays.copyOfRange(pcm, from, Math.min(from + 320, pcm.length)));
        }
    }

    byte[] next() {
        return state == State.READY ? frames.poll() : null;
    }

}
