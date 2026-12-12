package dev.pixelprobe.mobile;

/** Unattributed caption deltas can only contribute to the local pending report. */
final class HotelReplyNotes {
    private static final int LIMIT = 4000;
    private final StringBuilder text = new StringBuilder();

    void caption(String delta) {
        int end = Math.min(LIMIT - text.length(), delta.length());
        // Do not keep half of a character that needs two UTF-16 units, such as an emoji.
        if (end > 0 && end < delta.length() && Character.isHighSurrogate(delta.charAt(end - 1))) end--;
        text.append(delta, 0, end);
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
