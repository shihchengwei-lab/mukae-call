package dev.pixelprobe.mobile;

/** Unattributed caption deltas can only contribute to the local pending report. */
final class HotelReplyNotes {
    private static final int LIMIT = 4000;
    private final StringBuilder text = new StringBuilder();

    void caption(String delta) {
        int room = LIMIT - text.length();
        text.append(delta, 0, Math.min(room, delta.length()));
    }

    String pendingReport() {
        return pendingReport(PickupConversation.PendingReason.ARRANGEMENT_UNCONFIRMED);
    }

    String pendingReport(PickupConversation.PendingReason reason) {
        String excerpt = text.toString().strip();
        String note = excerpt.isEmpty() ? "" : "旅館字幕片段（未核實）：" + excerpt;
        return reason.report(note);
    }
}
