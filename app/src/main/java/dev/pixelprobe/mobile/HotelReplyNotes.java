package dev.pixelprobe.mobile;

/** Local report evidence. This class has no access to the player, socket or call controls. */
final class HotelReplyNotes {
    private enum Playback { BEFORE_OPENING, SPEAKING, DRAINED }
    private Playback playback = Playback.BEFORE_OPENING;
    private final StringBuilder text = new StringBuilder();
    private boolean heardReply;
    private boolean overlap;
    private boolean truncated;

    void agentVoice() { playback = Playback.SPEAKING; }
    void agentDrained() {
        if (playback == Playback.SPEAKING) playback = Playback.DRAINED;
    }
    void hotelVoice() {
        if (playback == Playback.BEFORE_OPENING) return;
        heardReply = true;
        // Captions have no frame IDs. Never export a mixed transcript as a clean hotel reply.
        if (playback == Playback.SPEAKING) overlap = true;
    }
    void caption(String delta) {
        if (!heardReply || truncated) return;
        int room = 4000 - text.length();
        text.append(delta, 0, Math.min(room, delta.length()));
        if (delta.length() > room) truncated = true;
    }
    Snapshot snapshot() { return new Snapshot(text.toString().strip(), overlap || truncated); }

    record Snapshot(String text, boolean localOnly) {
        String pendingReport() {
            String pending = PickupConversation.PendingReason.ARRANGEMENT_UNCONFIRMED.report();
            return text.isEmpty() ? pending : "旅館字幕片段（未核實）：" + text + "\n" + pending;
        }
    }
}
