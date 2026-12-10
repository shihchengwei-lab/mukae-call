package dev.pixelprobe.mobile;

import java.util.concurrent.TimeUnit;

/** One question's input. Identity follows the transport, not the caption arrival time. */
final class ReplyWindow {
    private static final long CAPTION_GAP = TimeUnit.MILLISECONDS.toNanos(1400);
    private static final long AUDIO_GAP = TimeUnit.MILLISECONDS.toNanos(1900);
    private static final long AGREEMENT_GAP = TimeUnit.SECONDS.toNanos(6);
    private static final long LIMIT = TimeUnit.SECONDS.toNanos(15);

    enum InputCompletion {
        // Only when all transcript callbacks for the submitted input have been delivered.
        TRANSCRIPT_COMPLETE,
        CONNECTION_CLOSED
    }

    record Turn(PickupConversation.Question question, PickupConversation.Stage stage,
                PickupConversation.Arrangement arrangement) {
        boolean confirming() { return stage == PickupConversation.Stage.CONFIRMATION; }

        boolean askingForAgreement() {
            return confirming() && question.purpose() == PickupConversation.QuestionPurpose.ARRANGEMENT;
        }
    }

    static final class Reply {
        private final Turn turn;
        private final String transcript;
        private final boolean complete;

        private Reply(Turn turn, String transcript, boolean complete) {
            this.turn = turn;
            this.transcript = transcript;
            this.complete = complete;
        }

        Turn turn() { return turn; }
        String transcript() { return transcript; }
        boolean complete() { return complete; }

    }

    static Reply observedDialogue(String hotel) {
        return new Reply(new Turn(PickupConversation.Question.opening(), PickupConversation.Stage.ANSWER, null),
                hotel, false);
    }

    private Object source;
    private Turn turn;
    private long opened;
    private long lastSpeech;
    private long lastCaption;
    private boolean heardSpeech;
    private boolean inputEnded;
    private boolean interrupted;
    private final StringBuilder text = new StringBuilder();

    void open(Object transport, Turn played, long now) {
        source = transport;
        turn = played;
        opened = now;
        lastSpeech = now;
        lastCaption = now;
        heardSpeech = false;
        inputEnded = false;
        submitted = false;
        interrupted = false;
        text.setLength(0);
    }

    void close() {
        source = null;
        turn = null;
        text.setLength(0);
    }

    Turn turn() { return turn; }
    boolean active() { return turn != null; }
    boolean heardSpeech() { return active() && heardSpeech; }
    boolean receivingAudio() { return active() && !inputEnded; }

    private boolean submitted;
    void endInput() { inputEnded = true; }
    void submitted() { submitted = true; }
    boolean awaitingDecision() { return active() && inputEnded; }

    void captureGap() {
        if (heardSpeech()) interrupted = true;
    }

    boolean invalidated() { return active() && interrupted; }

    void speech(long now) {
        if (!active()) return;
        if (inputEnded) {
            interrupted = true;
            return;
        }
        heardSpeech = true;
        lastSpeech = now;
    }

    boolean caption(Object transport, String fragment, long now) {
        if (!active() || source != transport || !heardSpeech) return true;
        if (fragment.length() > 4000 - text.length()) return false;
        if (fragment.isEmpty()) return true;
        if (submitted) interrupted = true;
        text.append(fragment);
        lastCaption = now;
        return true;
    }

    boolean ready(long now) {
        if (!receivingAudio()) return false;
        long quiet = turn.confirming() && standaloneYes(text.toString()) ? AGREEMENT_GAP : AUDIO_GAP;
        return hasReply() && now - lastCaption >= CAPTION_GAP && now - lastSpeech >= quiet;
    }

    static boolean standaloneYes(String reply) {
        String clean = reply.strip();
        return clean.equals("はい") || clean.equals("はい。") || clean.equals("はい.");
    }

    boolean expired(long now) { return active() && now - opened >= LIMIT; }
    long deadline() { return opened + LIMIT; }
    private boolean hasReply() { return active() && !text.toString().isBlank(); }

    Reply observed(Object transport) {
        return snapshot(transport, false);
    }

    Reply completed(Object transport, InputCompletion proof) {
        return proof == InputCompletion.TRANSCRIPT_COMPLETE ? snapshot(transport, true) : null;
    }

    private Reply snapshot(Object transport, boolean complete) {
        if (!inputEnded || source != transport || interrupted || !heardSpeech()) return null;
        String raw = text.toString();
        return raw.isBlank() ? null : new Reply(turn, raw, complete);
    }
}
