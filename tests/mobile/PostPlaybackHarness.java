package dev.pixelprobe;

/** Supplies controlled playback and recorder coordinates to the real capture gate. */
public final class PostPlaybackHarness {
    private final PostPlaybackCapture boundary = new PostPlaybackCapture();
    public void drained(long now) { boundary.drained(now); }
    public void playing() { boundary.playing(); }
    public void timestamp(long position, long capturedAt, long observedAt) {
        boundary.timestamp(position, capturedAt, observedAt);
    }
    public void deliver(ProbeSession.LiveAudio audio, byte[] pcm) throws Exception {
        boundary.deliver(audio, pcm, pcm.length);
    }
}
