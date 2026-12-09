package dev.pixelprobe.mobile;

/** Only the phone's conversation state can authorize another spoken turn. */
final class PickupConversation {
    enum Stage { ANSWER, SUPPLEMENT, READBACK, CONFIRMATION, CLOSED }
    enum Kind { PICKUP, CALLBACK, NO_PICKUP, UNKNOWN }
    enum TimingKind { ARRIVAL_DELAY, INTERVAL, CLOCK, OTHER, UNKNOWN }

    sealed interface Timing permits ArrivalDelay, Interval, ClockTime, UnspecifiedTime {
        TimingKind kind();
        String japanese();
        String chinese();
    }

    record ArrivalDelay(int minutes) implements Timing {
        ArrivalDelay {
            if (minutes < 0) throw new IllegalArgumentException("Negative arrival delay");
        }
        public TimingKind kind() { return TimingKind.ARRIVAL_DELAY; }
        public String japanese() { return "送迎車は" + minutes + "分後に到着します。"; }
        public String chinese() { return "接送車 " + minutes + " 分鐘後抵達。"; }
    }

    record Interval(int minutes) implements Timing {
        Interval {
            if (minutes <= 0) throw new IllegalArgumentException("Nonpositive shuttle interval");
        }
        public TimingKind kind() { return TimingKind.INTERVAL; }
        public String japanese() { return "送迎車は" + minutes + "分間隔です。"; }
        public String chinese() { return "接送車每 " + minutes + " 分鐘一班。"; }
    }

    record ClockTime(String time) implements Timing {
        ClockTime {
            if (!time.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]")) throw new IllegalArgumentException("Invalid clock time");
        }
        public TimingKind kind() { return TimingKind.CLOCK; }
        public String japanese() { return "送迎車は" + time + "です。"; }
        public String chinese() { return "接送車時間為 " + time + "。"; }
    }

    enum UnspecifiedTime implements Timing {
        OTHER, UNKNOWN, NOT_STATED;
        public TimingKind kind() { return this == OTHER ? TimingKind.OTHER : TimingKind.UNKNOWN; }
        public String japanese() { return ""; }
        public String chinese() { return this == NOT_STATED ? "旅館已答應接送，未告知等候時間。" : ""; }
    }

    enum QuestionPurpose { PICKUP, ARRANGEMENT, BOOKING_NUMBER, PLACE, TIME, PLACE_AND_TIME, FLOOR, REPETITION_COUNT, CALLBACK, REPEAT_ANSWER }
    record Question(QuestionPurpose purpose, String line) {
        static Question opening() { return new Question(QuestionPurpose.PICKUP, ""); }
    }
    sealed interface Speech permits FixedPrompt, Readback, Silence {
        default Question question() { return null; }
    }
    record Readback(String line, QuestionPurpose purpose) implements Speech {
        Readback { java.util.Objects.requireNonNull(line); }

        @Override public Question question() {
            // The booking number is not needed to interpret the hotel's answer.
            return new Question(purpose, purpose == QuestionPurpose.BOOKING_NUMBER ? "" : line);
        }
    }
    enum Silence implements Speech { INSTANCE }

    record Place(String siteJa, String siteZh, Integer terminal, Integer floor,
                 String landmarkJa, String landmarkZh, String exitJa, String exitZh) {
        Place(String siteJa, String siteZh, Integer terminal, Integer floor, String landmarkJa, String landmarkZh) {
            this(siteJa, siteZh, terminal, floor, landmarkJa, landmarkZh, "", "");
        }
        private static final String NUMBER = "[0-9０-９〇零一二三四五六七八九十百]+";
        private static final String TERMINAL = "(?:第[ \\u3000]*)?" + NUMBER
                + "[ \\u3000]*(?:旅客)?(?:ターミナル|航[廈厦站])";
        private static final String FLOOR = "(?:地下[ \\u3000]*)?" + NUMBER + "[ \\u3000]*(?:階|樓|楼)";

        Place {
            siteJa = withoutNumberedParts(siteJa, terminal, floor);
            siteZh = withoutNumberedParts(siteZh, terminal, floor);
            landmarkJa = withoutNumberedParts(landmarkJa, terminal, floor);
            landmarkZh = withoutNumberedParts(landmarkZh, terminal, floor);
        }

        private static String withoutNumberedParts(String label, Integer terminal, Integer floor) {
            String clean = terminal == null ? label : label.replaceAll(TERMINAL + "(?:の|的)?", "");
            if (floor != null) clean = clean.replaceAll(FLOOR + "(?:の|的)?", "");
            return clean.replaceAll("^[、，,\\s\\u3000]+|[、，,\\s\\u3000]+$", "");
        }

        String japanese() {
            return join("", siteJa, terminal == null ? "" : "第" + terminal + "ターミナル",
                    floor == null ? "" : floorLabel("階"), exitJa.isEmpty() ? "" : "、" + exitJa, landmarkJa.trim().isEmpty() ? "" : "、" + landmarkJa)
                    .replaceFirst("^、", "");
        }

        String chinese() {
            return join("、", siteZh, terminal == null ? "" : "第 " + terminal + " 航廈",
                    floor == null ? "" : floorLabel(" 樓"), exitZh, landmarkZh);
        }

        private String floorLabel(String unit) {
            return (floor < 0 ? "地下" : "") + Math.abs(floor) + unit;
        }

        private static String join(String separator, String... parts) {
            return String.join(separator, java.util.Arrays.stream(parts).filter(p -> !p.trim().isEmpty()).collect(java.util.stream.Collectors.toList()));
        }
    }

    record Arrangement(Place place, Kind kind, Timing timing, String japaneseAction, String chineseAction) {
        Arrangement {
            java.util.Objects.requireNonNull(timing);
        }

        boolean hasPlace() {
            return !place.japanese().trim().isEmpty() && !place.chinese().trim().isEmpty();
        }

        boolean hasAction() {
            return !japaneseAction.trim().isEmpty() && !chineseAction.trim().isEmpty();
        }

        private boolean hasTiming() {
            if (timing == UnspecifiedTime.OTHER) return hasAction();
            return timing != UnspecifiedTime.UNKNOWN;
        }

        boolean complete() {
            return switch (kind) {
                case PICKUP -> hasPlace() && hasTiming();
                case CALLBACK -> hasAction();
                case NO_PICKUP -> true;
                case UNKNOWN -> false;
            };
        }

        FixedPrompt question() {
            return switch (kind) {
                case CALLBACK -> FixedPrompt.CALLBACK;
                case PICKUP -> {
                    if (!hasPlace() && !hasTiming()) yield FixedPrompt.PLACE_AND_TIME;
                    if (!hasPlace()) yield FixedPrompt.PLACE;
                    yield FixedPrompt.TIME;
                }
                default -> FixedPrompt.PICKUP_DETAILS;
            };
        }

        boolean addsActionToPickupReadback() {
            return kind == Kind.PICKUP && timing != UnspecifiedTime.OTHER && hasAction();
        }

        String japanese() {
            String location = place.japanese();
            String meeting = location.trim().isEmpty() ? "" : "集合場所は" + location + "です。";
            if (kind == Kind.NO_PICKUP) return "今は送迎を利用できないのですね。"
                    + (hasAction() ? japaneseAction + "。" : "");
            if (kind == Kind.CALLBACK) return japaneseAction + "。";
            return (timing == UnspecifiedTime.NOT_STATED ? "お迎えに来てくださるのですね。" : "") + meeting + (timing == UnspecifiedTime.OTHER ? sentence(japaneseAction) : timing.japanese())
                    + (addsActionToPickupReadback() ? sentence(japaneseAction) : "");
        }

        String chinese() {
            if (kind == Kind.NO_PICKUP)
                return "最後確認安排：旅館表示目前無法提供接送。"
                        + (hasAction() ? "\n旅客下一步：" + chineseAction : "");
            if (kind == Kind.CALLBACK)
                return "最後確認安排：" + chineseAction + "\n旅客下一步：" + chineseAction;
            String plan = timing == UnspecifiedTime.OTHER ? chineseAction : timing.chinese();
            String location = place.chinese();
            String meeting = location.trim().isEmpty() ? "未指定" : location;
            String next = hasAction() ? chineseAction : "請在" + location + "等候接送車。";
            String report = "最後確認安排：" + plan + "\n集合地點：" + meeting;
            return timing == UnspecifiedTime.OTHER ? report : report + "\n旅客下一步：" + next;
        }

        private static String sentence(String line) {
            return line.endsWith("。") ? line : line + "。";
        }
    }

    sealed interface Assessment permits Details, Correction, Unclear, Repair, Handoff {}
    enum Repair implements Assessment { REPEAT_BOOKING_NUMBER, REPEAT_PICKUP_QUESTION, ASK_HOTEL_TO_REPEAT, CLARIFY_FLOOR }

    static final String HANDOFF_JAPANESE = "宿泊者本人です。送迎について確認したいのですが、お願いできますか。";
    private static final String HANDOFF_SUFFIX = "\n可複製日文：\n" + HANDOFF_JAPANESE;

    enum PendingReason {
        NO_CONNECTION("旅館電話未接通。"),
        AUDIO_NOT_STARTED("無法啟動通話音訊。"),
        AUDIO_INTERRUPTED("通話音訊或模型連線未完整。"),
        DIAL_NOT_READY("未具備這通電話所需的撥號條件。"),
        CONNECTION_TIMEOUT("等候接通逾時，無法確認是否接通。"),
        DIAL_UNOBSERVED("無法確認撥號結果，請查看電話畫面。"),
        AGENT_NOT_STARTED("未能啟動 AI 通話。"),
        NO_REPORT("未取得完整的通話回報。"),
        SIMULATION_STOPPED("模擬通話已停止。"),
        NOTICE_INTERRUPTED("電話在同意告知播完前結束，或通話音訊未能啟動。"),
        NO_CONSENT("未收到對方按 1 同意將音訊交給 AI。"),
        CONFIRMATION_INCOMPLETE("未取得完整的旅館確認答覆。"),
        ARRANGEMENT_UNCONFIRMED("旅館尚未清楚確認接送安排。"),
        ACTION_NOT_READ_BACK("接送安排包含尚未覆誦確認的旅客指示。"),
        BOOKING_STILL_NEEDED("旅館仍需要確認訂房編號。"),
        FOLLOW_UP_EXHAUSTED("補問一次後仍未能釐清通話內容。"),
        SAVE_UNCERTAIN("無法確認通話回報已儲存。"),
        AI_DECLINED("旅館表示無法與 AI 對話。"),
        HUMAN_REQUESTED("旅館請訂房本人聯絡。"),
        BOOKING_NUMBER_UNAVAILABLE("旅館要求重念訂房編號，請本人提供。");

        private final String reason;
        PendingReason(String reason) { this.reason = reason; }

        String report() {
            return "待確認：" + reason + "\n旅客下一步：請本人聯絡旅館。" + HANDOFF_SUFFIX;
        }
    }

    static boolean hasCopyableJapanese(String report) { return report.endsWith(HANDOFF_SUFFIX); }

    enum Handoff implements Assessment {
        AI_DECLINED(PendingReason.AI_DECLINED),
        HUMAN_REQUESTED(PendingReason.HUMAN_REQUESTED),
        BOOKING_NUMBER_UNAVAILABLE(PendingReason.BOOKING_NUMBER_UNAVAILABLE);

        final PendingReason reason;
        Handoff(PendingReason reason) { this.reason = reason; }
    }
    record Details(Arrangement arrangement) implements Assessment {
        Details { java.util.Objects.requireNonNull(arrangement); }
    }
    record Correction(Arrangement arrangement) implements Assessment {
        Correction { java.util.Objects.requireNonNull(arrangement); }
    }
    private sealed interface Turn {
        Stage stage();
        default Arrangement candidate() { return null; }
    }
    private enum Answer implements Turn {
        INSTANCE;
        public Stage stage() { return Stage.ANSWER; }
    }
    private record Supplement(Arrangement candidate) implements Turn {
        public Stage stage() { return Stage.SUPPLEMENT; }
    }
    private record Proposal(int version, Arrangement arrangement) {}
    private sealed interface ReadbackTurn extends Turn {
        Proposal proposal();
        default Arrangement candidate() { return proposal().arrangement(); }
    }
    private record Reading(Proposal proposal) implements ReadbackTurn {
        public Stage stage() { return Stage.READBACK; }
    }
    private record Played(Proposal proposal) implements ReadbackTurn {
        public Stage stage() { return Stage.CONFIRMATION; }
    }
    private record Disputed(Proposal proposal) implements ReadbackTurn {
        public Stage stage() { return Stage.CONFIRMATION; }
    }
    private record Confirmed(Played evidence) implements Turn {
        public Stage stage() { return Stage.CLOSED; }
        public Arrangement candidate() { return evidence.candidate(); }
    }
    private record Pending(PendingReason reason) implements Turn {
        public Stage stage() { return Stage.CLOSED; }
    }

    void disputePlayback(int version) {
        if (turn instanceof Played played && played.proposal().version() == version)
            turn = new Disputed(played.proposal());
    }

    Speech pressTwo(int version) {
        if (!(turn instanceof Played played) || played.proposal().version() != version) return Silence.INSTANCE;
        turn = new Confirmed(played);
        return FixedPrompt.THANKS;
    }

    boolean replayDisputed(int version) {
        if (!(turn instanceof Disputed disputed) || disputed.proposal().version() != version
                || followUpUsed || version != 1) return false;
        followUpUsed = true;
        readback(disputed.candidate());
        return true;
    }
    enum Unclear implements Assessment { INSTANCE }
    private static final Arrangement UNKNOWN = new Arrangement(
            new Place("", "", null, null, "", ""), Kind.UNKNOWN, UnspecifiedTime.UNKNOWN, "", "");
    private final String bookingNumber;
    private final Place arrivalStop;
    private Turn turn = Answer.INSTANCE;
    private int readbackVersion;
    static final String CONFIRMATION_KEY_INSTRUCTION = "2番を押してください";
    private static final String CONFIRMATION_QUESTION = "合っていれば、電話の" + CONFIRMATION_KEY_INSTRUCTION
            + "。違う場合は、正しい内容をお話しください。";
    private boolean followUpUsed;
    private boolean bookingRepeatUsed;

    PickupConversation() { this(""); }

    PickupConversation(String bookingNumber) {
        this(bookingNumber, null);
    }

    PickupConversation(String bookingNumber, Place arrivalStop) {
        this.arrivalStop = arrivalStop;
        this.bookingNumber = java.util.Objects.requireNonNull(bookingNumber);
    }

    Stage stage() { return turn.stage(); }
    Arrangement candidate() { return turn.candidate(); }
    int readbackVersion() { return readbackVersion; }

    void readbackPlayed(int version) {
        if (turn instanceof Reading reading && reading.proposal().version() == version)
            turn = new Played(reading.proposal());
    }

    private Readback readback(Arrangement arrangement) {
        turn = new Reading(new Proposal(++readbackVersion, arrangement));
        return new Readback(arrangement.japanese() + CONFIRMATION_QUESTION, QuestionPurpose.ARRANGEMENT);
    }

    private Arrangement atStop(Arrangement reply) {
        if (arrivalStop == null || reply.kind() != Kind.PICKUP) return reply;
        return new Arrangement(reply.hasPlace() ? reply.place() : arrivalStop, reply.kind(),
                reply.timing() == UnspecifiedTime.UNKNOWN ? UnspecifiedTime.NOT_STATED : reply.timing(),
                reply.japaneseAction(), reply.chineseAction());
    }

    Speech advance(Assessment answer) {
        if (stage() == Stage.READBACK || stage() == Stage.CLOSED) return Silence.INSTANCE;
        if (answer instanceof Handoff next) return endForHandoff(next);
        if (answer instanceof Repair requested) return repair(requested);
        return switch (stage()) {
            case ANSWER, SUPPLEMENT -> {
                var arrangement = answer instanceof Details details
                        ? atStop(details.arrangement()) : candidate() == null ? UNKNOWN : candidate();
                if (answer instanceof Details && arrangement.complete() && readbackVersion < 2) yield readback(arrangement);
                if (!followUpUsed) {
                    followUpUsed = true;
                    turn = new Supplement(arrangement);
                    yield followUp(arrangement);
                }
                turn = new Pending(null);
                yield FixedPrompt.THANKS;
            }
            case CONFIRMATION -> {
                if (answer instanceof Correction correction && readbackVersion == 1 && atStop(correction.arrangement()).complete()) {
                    yield readback(atStop(correction.arrangement()));
                }
                turn = new Pending(null);
                yield FixedPrompt.THANKS;
            }
            case READBACK, CLOSED -> Silence.INSTANCE;
        };
    }

    private Speech followUp(Arrangement reply) {
        if (arrivalStop != null && reply.kind() != Kind.CALLBACK)
            return new Readback("こちらのバス停までお迎えをお願いできますか。", QuestionPurpose.PICKUP);
        return reply.question();
    }

    private Speech repair(Repair requested) {
        if (requested == Repair.REPEAT_BOOKING_NUMBER) {
            if (bookingRepeatUsed) {
                endPending(PendingReason.BOOKING_STILL_NEEDED);
                return FixedPrompt.THANKS;
            }
            bookingRepeatUsed = true;
            String number = bookingNumberLine(bookingNumber);
            if (number.isEmpty()) return endForHandoff(Handoff.BOOKING_NUMBER_UNAVAILABLE);
            // An acknowledgment of the number cannot confirm the shuttle arrangement.
            turn = new Supplement(candidate());
            return new Readback(number, QuestionPurpose.BOOKING_NUMBER);
        }
        if (followUpUsed) {
            endPending(PendingReason.FOLLOW_UP_EXHAUSTED);
            return FixedPrompt.THANKS;
        }
        followUpUsed = true;
        if (requested == Repair.CLARIFY_FLOOR)
            return new Readback("集合場所は何階ですか。", QuestionPurpose.FLOOR);
        if (requested == Repair.REPEAT_PICKUP_QUESTION) {
            if (stage() == Stage.CONFIRMATION) {
                return readback(candidate());
            }
            turn = new Supplement(candidate());
            if (candidate() == null && arrivalStop != null) return followUp(UNKNOWN);
            if (candidate() == null) return new Readback("今、送迎車は利用できますか？", QuestionPurpose.PICKUP);
            return followUp(candidate());
        }
        if (stage() == Stage.ANSWER) turn = new Supplement(candidate());
        return new Readback("すみません、今のお返事をもう一度お聞かせいただけますか。", QuestionPurpose.REPEAT_ANSWER);
    }

    private Speech endForHandoff(Handoff reason) {
        endPending(reason.reason);
        return FixedPrompt.THANKS;
    }

    void endPending(PendingReason reason) {
        if (!(turn instanceof Confirmed)) turn = new Pending(java.util.Objects.requireNonNull(reason));
    }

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

    String finalReport() {
        if (turn instanceof Confirmed confirmed) return confirmed.candidate().chinese();
        return turn instanceof Pending pending && pending.reason() != null ? pending.reason().report() : null;
    }

    String result() {
        String report = finalReport();
        return report == null ? PendingReason.ARRANGEMENT_UNCONFIRMED.report() : report;
    }
}
