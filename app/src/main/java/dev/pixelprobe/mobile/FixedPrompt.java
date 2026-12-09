package dev.pixelprobe.mobile;

/** Each fixed question has one script and a verified 8 kHz PCM16 mono clip. */
enum FixedPrompt implements PickupConversation.Speech {
    THANKS("ありがとうございます。"),
    PLACE_AND_TIME("集合場所と、送迎車が来る時間を教えていただけますか。"),
    PLACE("集合場所を教えていただけますか。"),
    TIME("送迎車はいつごろ来ますか。"),
    CALLBACK("いつ、またはどの時点でお電話すればよろしいですか。"),
    PICKUP_DETAILS("送迎の利用方法を教えていただけますか。"
            + "お迎えが可能でしたら集合場所と時間を、再度お電話が必要でしたらその時点を教えていただけますか。");

    static final int MAX_BYTES = 240000;
    final String line;

    FixedPrompt(String line) { this.line = line; }

    @Override public PickupConversation.Question question() {
        var purpose = switch (this) {
            case PLACE_AND_TIME -> PickupConversation.QuestionPurpose.PLACE_AND_TIME;
            case PLACE -> PickupConversation.QuestionPurpose.PLACE;
            case TIME -> PickupConversation.QuestionPurpose.TIME;
            case CALLBACK -> PickupConversation.QuestionPurpose.CALLBACK;
            case PICKUP_DETAILS -> PickupConversation.QuestionPurpose.PICKUP;
            case THANKS -> null;
        };
        return purpose == null ? null : new PickupConversation.Question(purpose, line);
    }

    String asset() {
        return "pickup-prompts/" + name().toLowerCase(java.util.Locale.ROOT) + ".pcm";
    }

}
