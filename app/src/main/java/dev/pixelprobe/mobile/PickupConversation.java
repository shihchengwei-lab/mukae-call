package dev.pixelprobe.mobile;

final class PickupConversation {
    static final String HANDOFF_JAPANESE = "宿泊者本人です。送迎について確認したいのですが、お願いできますか。";
    private static final String HANDOFF_SUFFIX = "\n可複製日文：\n" + HANDOFF_JAPANESE;

    enum PendingReason {
        NO_CONNECTION("旅館電話未接通。"),
        AUDIO_NOT_STARTED("無法啟動通話音訊。"),
        CALL_AUDIO_CANCELLED("通話音訊已停止，接送安排尚未核實。"),
        CALL_MODE_LOST("手機已離開通話模式，接送安排尚未核實。"),
        AUDIO_INTERRUPTED("通話音訊或模型連線未完整。"),
        DIAL_NOT_READY("未具備這通電話所需的撥號條件。"),
        CONNECTION_TIMEOUT("等候接通逾時，無法確認是否接通。"),
        DIAL_UNOBSERVED("無法確認撥號結果，請查看電話畫面。"),
        AGENT_NOT_STARTED("未能啟動 AI 通話。"),
        NO_REPORT("未取得完整的通話回報。"),
        SIMULATION_STOPPED("模擬通話已停止。"),
        ARRANGEMENT_UNCONFIRMED("旅館尚未清楚確認接送安排。"),
        SAVE_UNCERTAIN("無法確認通話回報已儲存。");

        private final String reason;
        PendingReason(String reason) { this.reason = reason; }

        String report() {
            return report("");
        }

        String report(String note) {
            return "待確認：" + reason + (note.isEmpty() ? "" : "\n" + note)
                    + "\n旅客下一步：請本人聯絡旅館。" + HANDOFF_SUFFIX;
        }
    }

    static boolean hasCopyableJapanese(String report) { return report.endsWith(HANDOFF_SUFFIX); }

    static String bookingNumberLine(String input) {
        String canonical = java.text.Normalizer.normalize(input, java.text.Normalizer.Form.NFKC).strip();
        if (!canonical.matches("[A-Za-z0-9][A-Za-z0-9 ./_-]{0,79}")) return "";
        var spoken = new java.util.StringJoiner("、", "予約番号は、", "です。");
        for (int i = 0; i < canonical.length(); i++) {
            char symbol = canonical.charAt(i);
            spoken.add(switch (symbol) {
                case '-' -> "ハイフン";
                case '/' -> "スラッシュ";
                case '_' -> "アンダースコア";
                case '.' -> "ドット";
                case ' ' -> "スペース";
                default -> String.valueOf(Character.toUpperCase(symbol));
            });
        }
        return spoken.toString();
    }

}
