package dev.pixelprobe;

/** A capture timestamp proves a lower time bound for later samples in this recorder generation. */
final class PostPlaybackCapture {
    private long nextSample;
    private long lastPosition = -1;
    private long lastTime = Long.MIN_VALUE;
    private long drainedAt = Long.MAX_VALUE;
    private long firstEligibleSample = Long.MAX_VALUE;

    private long lastBeforeDrain;

    void playing() {
        drainedAt = Long.MAX_VALUE;
        firstEligibleSample = Long.MAX_VALUE;
    }

    void drained(long now) {
        if (drainedAt == Long.MAX_VALUE) {
            drainedAt = now;
            lastBeforeDrain = lastPosition;
        }
    }

    void timestamp(long position, long capturedAt, long observedAt) {
        if (position < 0 || position < lastPosition || capturedAt < lastTime || capturedAt > observedAt
                || (position == lastPosition && capturedAt != lastTime)) {
            throw new IllegalStateException("Capture timestamp discontinuity");
        }
        lastPosition = position;
        lastTime = capturedAt;
        // Use a position known to be after playback, without extrapolating the capture clock.
        if (capturedAt <= drainedAt) lastBeforeDrain = position;
        if (firstEligibleSample == Long.MAX_VALUE && capturedAt > drainedAt) firstEligibleSample = position;
    }

    void deliver(ProbeSession.LiveAudio live, byte[] pcm, int bytes) throws Exception {
        deliver(live, pcm, bytes, false);
    }

    void deliver(ProbeSession.LiveAudio live, byte[] pcm, int bytes, boolean alreadyConsumed) throws Exception {
        boolean eligible = read(bytes);
        if (alreadyConsumed) return;
        if (eligible) live.capture(pcm, bytes);
        else if (drainedAt != Long.MAX_VALUE && nextSample > lastBeforeDrain) live.uncertainCapture(pcm, bytes);
        else live.discardedCapture(pcm, bytes);
    }

    private boolean read(int bytes) {
        if (bytes <= 0 || bytes % 2 != 0) throw new IllegalArgumentException("Invalid PCM size");
        long firstSample = nextSample;
        nextSample += bytes / 2;
        return firstSample >= firstEligibleSample;
    }
}
