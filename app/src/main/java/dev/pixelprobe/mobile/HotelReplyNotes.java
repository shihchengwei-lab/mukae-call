package dev.pixelprobe.mobile;

/** Unattributed caption deltas can only contribute to the local pending report. */
final class HotelReplyNotes {
    private static final int LIMIT = 4000;
    private final WholeCharacters text = new WholeCharacters(LIMIT);

    void caption(String delta) {
        text.append(delta);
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
