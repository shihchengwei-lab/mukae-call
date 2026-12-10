package dev.pixelprobe.mobile;

import android.util.Base64;
import dev.pixelprobe.MuLaw;
import dev.pixelprobe.ProbeSession;

import org.java_websocket.WebSocketImpl;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.drafts.Draft_6455;
import org.java_websocket.handshake.ServerHandshake;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.net.URI;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import static dev.pixelprobe.mobile.PickupConversation.PendingReason;

import dev.pixelprobe.mobile.ReplyWindow.InputCompletion;

/** The live microphone session supplies captions. Only app-approved audio reaches the call. */
final class OpenAiLive implements ProbeSession.LiveAudio, AutoCloseable {
    private static final URI ENDPOINT = URI.create("wss://api.openai.com/v1/live/sessions");
    private static final long CLIP_GAP = TimeUnit.MILLISECONDS.toNanos(800);
    private static final long SPEECH_TAIL = TimeUnit.MILLISECONDS.toNanos(240);
    private static final byte[] SILENCE = new byte[320];

    @FunctionalInterface
    interface ResultSink {
        void save(String report) throws IOException;
    }

    interface InputSession {
        void connect();
        boolean ready();
        void append(byte[] pcm, int length) throws Exception;
        InputCompletion finish(long timeoutNanos) throws IOException, InterruptedException;
        void shutdown() throws IOException;
    }

    @FunctionalInterface
    interface Captions {
        void receive(InputSession source, String fragment) throws IOException;
    }

    interface Turns {
        InputSession microphone(Captions captions) throws Exception;
        PickupConversation.Assessment assess(ReplyWindow.Reply reply) throws Exception;
        byte[] fixed(FixedPrompt prompt) throws Exception;
        byte[] readback(String line) throws Exception;
        // Only a renderer with a known complete clip may authorize keyed confirmation.
        default boolean providesCompleteReadback() { return false; }
        default boolean permitsAdditionalActionReadback() { return false; }
    }

    @FunctionalInterface
    interface Metrics {
        void phase(String name, long elapsedMs);
    }

    private final Turns turns;
    private final ResultSink resultSink;
    private final LongSupplier clock;
    private final Metrics metrics;
    private long origin;
    private final PickupConversation conversation;
    private final LivePlayback playback = new LivePlayback();
    private final ReplyWindow replyWindow = new ReplyWindow();
    private final KeypadAudio confirmationKeypad = new KeypadAudio();
    private final ExecutorService turnWorker = Executors.newSingleThreadExecutor();
    private InputSession microphone;
    private Reception reception;
    private boolean cancelBufferedPlayback;
    private ReplyWindow.Turn interruptedQuestion;
    private boolean playingSpeech;
    private boolean measureOpeningStart;
    private byte[] interruptionOnset;

    private int playedVersion;
    private byte[] arrangementAudio;
    private boolean disputedPress;
    private long localReplayDeadline;
    private long readyBy;
    private long finishBy;
    private boolean sealed;
    private String savedReport;
    private PendingReason pendingReason;
    private PendingReply pendingReply;
    private PlayedQuestion queuedQuestion = new PlayedQuestion(PickupConversation.Question.opening(), 0);

    private record PlayedQuestion(PickupConversation.Question question, int readbackVersion) {}
    private record PendingReply(ReplyWindow.Turn turn, long deadline,
                                CompletableFuture<PickupConversation.Assessment> outcome) {}
    static final int MAX_OPENING_BYTES = 320000;
    private boolean busy;
    private boolean finishing;
    private IOException turnFailure;

    OpenAiLive(OpenAiApi api, String key, byte[] opening, String bookingNumber, PickupConversation.Place stop, ResultSink resultSink, Metrics metrics) throws Exception {
        this(new Turns() {
            @Override public InputSession microphone(Captions captions) throws Exception {
                return new LiveSocket(api.model(), key, api.listenOnly()) {
                    @Override void onEvent(String type, JSONObject event) throws Exception {
                        if (type.equals("session.input_transcript.delta")) captions.receive(this, event.getString("delta"));
                    }
                };
            }

            @Override public PickupConversation.Assessment assess(ReplyWindow.Reply reply) throws Exception {
                return api.assess(key, reply);
            }

            @Override public byte[] fixed(FixedPrompt prompt) throws IOException {
                return api.fixedPrompt(prompt);
            }

            @Override public byte[] readback(String line) throws Exception {
                return renderSpeech(api, key, line);
            }
        }, opening, bookingNumber, resultSink, System::nanoTime, metrics, stop);
        reception = new Reception(api, key);
    }

    /** The greeting session decides when the remote speaker has yielded the floor. */
    private final class Reception {
        private final LiveSocket listener;
        private final ByteArrayOutputStream startupAudio = new ByteArrayOutputStream();
        private static final long QUIET_NANOS = TimeUnit.MILLISECONDS.toNanos(950);
        private volatile boolean modelTookTurn;
        private long lastVoice;
        private boolean reportedListener;
        private boolean reportedMic;


        Reception(OpenAiApi api, String key) throws Exception {
            JSONObject request = api.speechClip();
            request.getJSONObject("session").put("instructions",
                    "電話の相手は日本のホテルのフロントです。挨拶が終わるまで黙って聞いてください。"
                    + "挨拶の途中の間に割り込まず、話し終わったら短く「はい」と一度だけ声で応じてください。");
            listener = new LiveSocket(api.model(), key, request) {
                @Override void onEvent(String type, JSONObject event) throws Exception {
                    if (modelTookTurn) return;
                    // This is the model's reply, not a partial transcript of the hotel's speech.
                    if (type.equals("session.output_transcript.delta")
                            && event.optString("delta").codePoints().anyMatch(Character::isLetter)) {
                        phase("greeting_model_text");
                        modelTookTurn = true;
                    } else if (type.equals("session.output_audio.delta")) {
                        byte[] samples = audio(event);
                        if (audible(samples, samples.length)) {
                            phase("greeting_model_audio");
                            modelTookTurn = true;
                        }
                    }
                }
            };
        }

        void receive(byte[] pcm, int length) throws Exception {
            boolean voice = speechEnergy(pcm, length);
            if (voice) lastVoice = clock.getAsLong();
            if (!listener.ready()) {
                if (startupAudio.size() + length > 192000) throw new IOException("Greeting connection timed out");
                startupAudio.write(pcm, 0, length);
                return;
            }
            if (!reportedListener) {
                reportedListener = true;
                phase("greeting_socket_ready");
            }
            if (startupAudio.size() != 0) {
                byte[] backlog = startupAudio.toByteArray();
                startupAudio.reset();
                for (int i = 0; i < backlog.length; i += 6400) {
                    byte[] block = java.util.Arrays.copyOfRange(backlog, i, Math.min(i + 6400, backlog.length));
                    listener.append(block, block.length);
                }
            }
            listener.append(pcm, length);
        }

        boolean readyToSpeak(long now) throws IOException {
            if (!reportedMic && microphone.ready()) {
                reportedMic = true;
                phase("reply_socket_ready");
            }
            if (now - origin > TimeUnit.SECONDS.toNanos(25)) throw new IOException("No completed hotel greeting");
            // Both the model's turn and a quiet line are required. Previously queued audio
            // is the verified opening for this stay; the model's timing cue is never played.
            if (!modelTookTurn || lastVoice == 0 || now - lastVoice < QUIET_NANOS
                    || !microphone.ready()) return false;
            metrics.phase("greeting_quiet_eligible", TimeUnit.NANOSECONDS.toMillis(lastVoice + QUIET_NANOS - origin));
            phase("greeting_playback_authorized");
            listener.shutdown();
            reception = null;
            measureOpeningStart = true;
            phase("hotel_greeting_finished");
            return true;
        }
    }

    static boolean speechEnergy(byte[] pcm, int length) {
        long energy = 0;
        for (int i = 0; i + 1 < length; i += 2) {
            int sample = (short)((pcm[i] & 255) | pcm[i+1] << 8);
            energy += (long)sample * sample;
        }
        return length >= 2 && energy >= (long)(length / 2) * 180 * 180;
    }

    @Override public synchronized boolean takeDownlink(byte[] pcm, int length) throws Exception {
        if (reception != null) {
            reception.receive(pcm, length);
            return true;
        }
        if (playingSpeech) {
            if (!speechEnergy(pcm, length)) {
                interruptionOnset = null;
            } else if (interruptionOnset == null) {
                interruptionOnset = java.util.Arrays.copyOf(pcm, length);
            } else {
                byte[] first = interruptionOnset;
                interruptionOnset = null;
                playingSpeech = false;
                playback.clear();
                cancelBufferedPlayback = true;
                phase("agent_playback_interrupted");
                if (queuedQuestion != null) {
                    if (queuedQuestion.question().purpose() == PickupConversation.QuestionPurpose.ARRANGEMENT) {
                        // An interrupted readback cannot authorize a confirmation key.
                        queuedQuestion = null;
                        replyWindow.close();
                        pendingReason = PendingReason.READBACK_UNVERIFIED;
                        conversation.endPending(pendingReason);
                        saveFinalReport();
                    } else {
                        openReplyWindow(queuedQuestion);
                        interruptedQuestion = replyWindow.turn();
                        captureReplyAudio(first, first.length);
                        captureReplyAudio(pcm, length);
                    }
                }
            }
            return true;
        }
        if (interruptedQuestion != null && interruptedQuestion == replyWindow.turn()
                && replyWindow.receivingAudio()) {
            captureReplyAudio(pcm, length);
            return true;
        }
        return false;
    }

    @Override public synchronized boolean takePlaybackInterruption() {
        boolean pending = cancelBufferedPlayback;
        cancelBufferedPlayback = false;
        return pending;
    }

    OpenAiLive(Turns turns, byte[] opening, String bookingNumber, ResultSink resultSink, LongSupplier clock) throws Exception {
        this(turns, opening, bookingNumber, resultSink, clock, (name, elapsedMs) -> {}, null);
    }

    private OpenAiLive(Turns turns, byte[] opening, String bookingNumber, ResultSink resultSink, LongSupplier clock, Metrics metrics, PickupConversation.Place arrivalStop) throws Exception {
        this.turns = turns;
        this.conversation = new PickupConversation(bookingNumber, arrivalStop);
        this.resultSink = resultSink;
        this.clock = clock;
        this.metrics = metrics;
        playback.queue(opening);
        microphone = turns.microphone(this::receive);
    }

    static byte[] arrivalOpening(OpenAiApi api, String key, JSONObject trip, String line) throws Exception {
        Spoken clip = render(new Clip(api, key, line, MAX_OPENING_BYTES), 28,
                caption -> JapaneseSpeech.normalize(caption).endsWith("か"));
        if (!JapaneseSpeech.normalize(line).equals(JapaneseSpeech.normalize(clip.caption()))
                && !api.verifyOpening(key, trip, clip.caption())) throw new IOException("Arrival notice incomplete");
        return clip.pcm();
    }

    @Override public synchronized void open() {
        origin = clock.getAsLong();
        playback.start(origin);
        if (reception != null) reception.listener.connect();
        microphone.connect();
    }

    @Override public synchronized void tick() throws IOException {
        if (turnFailure != null) throw turnFailure;
        long now = clock.getAsLong();
        if (!finishing && localReplayDeadline != 0 && now >= localReplayDeadline && savedReport == null) {
            rejectReply();
            throw turnFailure;
        }
        playback.tick(now, microphone.ready());
        if (!finishing && !busy && conversation.stage() != PickupConversation.Stage.CLOSED
                && readyBy != 0 && now - readyBy >= 0 && !microphone.ready()) {
            throw new IOException("GPT-Live reply session timed out");
        }
        if (finishing || sealed) return;
        // ProbeSession has delivered the currently available capture frame before this tick.
        if (replyWindow.awaitingDecision() && replyWindow.invalidated()) {
            rejectReply();
            return;
        }
        settleReply();
        if (!busy && replyWindow.receivingAudio()) {
            if (replyWindow.expired(now)) {
                if (replyWindow.turn().askingForAgreement()) pendingReason = PendingReason.CONFIRMATION_INCOMPLETE;
                throw new IOException("Hotel reply timed out");
            }
            if (localReplayDeadline == 0 && replyWindow.ready(now)) submitReply();
        }
    }

    @Override public synchronized void playbackDrained() {
        if (reception != null) return;
        boolean wasDrained = playback.drained();
        playback.playedOut();
        if (playback.drained()) {
            playingSpeech = false;
            interruptionOnset = null;
        }
        if (!wasDrained && playback.drained() && !busy && !finishing && (localReplayDeadline != 0 || microphone.ready())
                && queuedQuestion != null && conversation.stage() != PickupConversation.Stage.CLOSED) {
            phase("agent_playback_drained");
            if (queuedQuestion.question().purpose() == PickupConversation.QuestionPurpose.ARRANGEMENT)
                conversation.readbackPlayed(queuedQuestion.readbackVersion());
            openReplyWindow(queuedQuestion);
        }
    }

    private void openReplyWindow(PlayedQuestion question) {
        queuedQuestion = null;
        playedVersion = question.readbackVersion();
        disputedPress = false;
        var turn = new ReplyWindow.Turn(question.question(), conversation.stage(), conversation.candidate());
        replyWindow.open(microphone, turn, clock.getAsLong());
        confirmationKeypad.reset();
    }

    @Override public synchronized void capture(byte[] pcm, int length) throws Exception {
        if (finishing || sealed || !replyWindow.active()) return;
        if (replyWindow.turn().askingForAgreement()) {
            if (replyWindow.expired(clock.getAsLong())) return;
            if (confirmationKeypad.capture(pcm, length, KeypadAudio.Frame.TWO, this::captureConfirmationAudio)) {
                if (!beforeDeadline(replyWindow.deadline()) || (localReplayDeadline != 0 && !beforeDeadline(localReplayDeadline))) return;
                if (busy || !replyWindow.receivingAudio()) {
                    disputedPress = true;
                    return;
                }
                var speech = conversation.pressTwo(playedVersion);
                if (speech != PickupConversation.Silence.INSTANCE) {
                    replyWindow.close();
                    busy = true;
                    deliverDecision(speech);
                } else {
                    disputedPress = true;
                    if (!replyWindow.heardSpeech() || localReplayDeadline != 0) replayOrStop();
                }
            }
            return;
        }
        captureReplyAudio(pcm, length);
    }

    private void captureConfirmationAudio(KeypadAudio.Frame frame, byte[] pcm) throws Exception {
        if (frame == KeypadAudio.Frame.ONE || frame == KeypadAudio.Frame.TWO) return;
        if (frame == KeypadAudio.Frame.MIXED_TWO) {
            // The old detector kept these keypad frames local. Retain that boundary.
            conversation.disputePlayback(playedVersion);
            replyWindow.captureGap();
            return;
        }
        if (frame == KeypadAudio.Frame.OTHER) {
            conversation.disputePlayback(playedVersion);
            replyWindow.speech(clock.getAsLong());
        }
        if (localReplayDeadline == 0 && !busy && replyWindow.receivingAudio()) microphone.append(pcm, pcm.length);
    }

    @Override public synchronized void uncertainCapture(byte[] pcm, int length) {
        if (KeypadAudio.active(pcm, length)) conversation.disputePlayback(playedVersion);
        discardedCapture(pcm, length);
    }

    private void captureReplyAudio(byte[] pcm, int length) throws Exception {
        if (audible(pcm, length)) replyWindow.speech(clock.getAsLong());
        if (!busy && replyWindow.receivingAudio()) microphone.append(pcm, length);
    }

    @Override public synchronized void discardedCapture(byte[] pcm, int length) {
        confirmationKeypad.reset();
        replyWindow.captureGap();
    }

    @Override public synchronized byte[] playback() throws IOException {
        if (reception != null && !reception.readyToSpeak(clock.getAsLong())) return null;
        if (finishing || busy || turnFailure != null
                || (conversation.stage() != PickupConversation.Stage.CLOSED && localReplayDeadline == 0 && !microphone.ready())) return null;
        if (replyWindow.awaitingDecision() && replyWindow.invalidated()) {
            rejectReply();
            return null;
        }
        byte[] frame = playback.next();
        if (frame != null) {
            playingSpeech = true;
            if (measureOpeningStart && speechEnergy(frame, frame.length)) {
                measureOpeningStart = false;
                phase("greeting_first_voiced_frame");
            }
            if (replyWindow.awaitingDecision()) replyWindow.close();
        }
        return frame;
    }

    @Override public synchronized boolean complete() {
        return conversation.stage() == PickupConversation.Stage.CLOSED
                && !busy && playback.drained();
    }

    private synchronized void receive(InputSession source, String fragment) throws IOException {
        if (!sealed && !replyWindow.caption(source, fragment, clock.getAsLong())) {
            throw new IOException("Hotel reply too long");
        }
    }

    private void submitReply() {
        var source = microphone;
        var turn = replyWindow.turn();
        replyWindow.endInput();
        busy = true;
        long deadline = finishing ? Math.min(finishBy, replyWindow.deadline()) : replyWindow.deadline();
        var pending = new PendingReply(turn, deadline, new CompletableFuture<>());
        pendingReply = pending;
        // Initial and supplemental replies keep the same submitted text as before.
        var observed = turn.confirming() ? null : replyWindow.observed(source);
        if (observed != null) replyWindow.submitted();
        turnWorker.execute(() -> assessReply(source, observed, pending));
    }

    private void assessReply(InputSession source, ReplyWindow.Reply observed, PendingReply pending) {
        PickupConversation.Assessment assessment = null;
        try {
            if (pending.turn().confirming()) {
                long remaining = pending.deadline() - clock.getAsLong();
                if (remaining <= 0) return;
                var proof = source.finish(remaining);
                synchronized (this) {
                    if (sealed || pendingReply != pending || !beforeDeadline(pending.deadline())) return;
                    observed = replyWindow.completed(source, proof);
                    replyWindow.submitted();
                    if (observed == null) {
                        // Keep incomplete captions on-device. They can only propose a fresh readback.
                        var candidate = replyWindow.observed(source);
                        if (candidate != null) {
                            assessment = PickupFacts.localCorrection(candidate);
                            if (assessment == PickupConversation.Unclear.INSTANCE
                                    && !ReplyWindow.standaloneYes(candidate.transcript())) assessment = null;
                        }
                        return;
                    }
                }
            } else {
                try { source.shutdown(); } catch (IOException ignored) { /* This turn is retired. */ }
            }
            if (observed == null) return;
            phase("hotel_reply_submitted");
            if (!observed.turn().confirming() || !ReplyWindow.standaloneYes(observed.transcript()))
                assessment = turns.assess(observed);
            phase("hotel_reply_assessed");
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (Exception incomplete) {
            // A failed transport or classifier leaves the reply without an assessment.
        } finally {
            pending.outcome().complete(assessment);
        }
    }

    /** Only the audio loop, or finish after capture stops, can apply a worker result. */
    private void settleReply() throws IOException {
        var pending = pendingReply;
        if (pending == null) return;
        if (pending.turn() != replyWindow.turn() || replyWindow.invalidated() || !beforeDeadline(pending.deadline())) {
            rejectReply();
            return;
        }
        if (!pending.outcome().isDone()) return;
        var assessment = pending.outcome().getNow(null);
        if (disputedPress && !finishing && pending.turn().askingForAgreement()
                && assessment == PickupConversation.Unclear.INSTANCE) {
            replayOrStop();
            return;
        }
        if (assessment == null) {
            rejectReply();
            return;
        }

        pendingReply = null;
        if (finishing && !pending.turn().confirming() && !(assessment instanceof PickupConversation.Handoff)) return;
        applyAssessment(assessment);
    }

    private void applyAssessment(PickupConversation.Assessment assessment) throws IOException {
        deliverDecision(conversation.advance(assessment));
    }

    private void replayOrStop() throws IOException {
        long deadline = replyWindow.deadline();
        long duration = arrangementAudio == null ? Long.MAX_VALUE : arrangementAudio.length * 62500L;
        if (duration >= deadline - clock.getAsLong() || !conversation.replayDisputed(playedVersion)) {
            rejectReply();
            return;
        }
        var question = replyWindow.turn().question();
        pendingReply = null;
        replyWindow.close();
        localReplayDeadline = deadline;
        readyBy = 0;
        busy = false;
        playback.queue(arrangementAudio);
        queuedQuestion = new PlayedQuestion(question, conversation.readbackVersion());
    }

    private void deliverDecision(PickupConversation.Speech speech) throws IOException {
        if (speech instanceof PickupConversation.Readback readback
                && readback.purpose() == PickupConversation.QuestionPurpose.ARRANGEMENT
                && conversation.candidate().addsActionToPickupReadback()
                && !turns.permitsAdditionalActionReadback()) {
            // A complete pickup readback would add hotel instructions to the voice service request.
            conversation.endPending(PendingReason.ACTION_NOT_READ_BACK);
            speech = PickupConversation.Silence.INSTANCE;
        }
        if (speech instanceof PickupConversation.Readback arrangement
                && arrangement.purpose() == PickupConversation.QuestionPurpose.ARRANGEMENT
                && !turns.providesCompleteReadback()) {
            conversation.endPending(PendingReason.READBACK_UNVERIFIED);
            speech = FixedPrompt.THANKS;
        }
        saveFinalReport();
        if (savedReport != null || finishing) replyWindow.close();
        if (finishing || speech == PickupConversation.Silence.INSTANCE) {
            busy = false;
            return;
        }
        var question = speech.question();
        var nextQuestion = question == null ? null : new PlayedQuestion(question, conversation.readbackVersion());
        var approvedSpeech = speech;
        turnWorker.execute(() -> deliverSpeech(approvedSpeech, nextQuestion));
    }

    private void rejectReply() {
        var turn = replyWindow.turn();
        pendingReply = null;
        pendingReason = turn != null && turn.confirming() ? PendingReason.CONFIRMATION_INCOMPLETE : PendingReason.AUDIO_INTERRUPTED;
        replyWindow.close();
        playback.clear();
        queuedQuestion = null;
        if (!finishing) turnFailure = new IOException("Hotel reply incomplete");
    }

    private void saveFinalReport() throws IOException {
        String finalReport = conversation.finalReport();
        if (finalReport != null) {
            try {
                resultSink.save(finalReport);
            } catch (IOException failedSave) {
                pendingReason = PendingReason.SAVE_UNCERTAIN;
                throw failedSave;
            }
            savedReport = finalReport;
            phase("hotel_report_saved");
        }
    }

    private boolean beforeDeadline(long deadline) {
        long now = clock.getAsLong();
        return now - deadline < 0 && (!finishing || now - finishBy < 0);
    }

    private void deliverSpeech(PickupConversation.Speech speech, PlayedQuestion nextQuestion) {
        InputSession next = null;
        long nextReadyBy = 0;
        try {
            if (nextQuestion != null) {
                // Captions have no reliable input-frame identifier. Isolate input by connection.
                next = turns.microphone(this::receive);
                nextReadyBy = clock.getAsLong() + TimeUnit.SECONDS.toNanos(12);
                next.connect();
            }
            byte[] pcm = speech instanceof FixedPrompt prompt
                    ? turns.fixed(prompt)
                    : turns.readback(((PickupConversation.Readback) speech).line());
            phase("agent_speech_ready");
            synchronized (this) {
                if (finishing || sealed || turnFailure != null) return;
                if (nextQuestion != null && nextQuestion.question().purpose() == PickupConversation.QuestionPurpose.ARRANGEMENT)
                    arrangementAudio = pcm;
                playback.queue(pcm);
                queuedQuestion = nextQuestion;
                if (next != null) {
                    microphone = next;
                    next = null;
                    readyBy = nextReadyBy;
                }
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (Exception error) {
            recordTurnFailure(error);
        } finally {
            if (next != null) {
                try { next.shutdown(); } catch (IOException ignored) { /* Unused turn. */ }
            }
            releaseWorker();
        }
    }

    private synchronized void recordTurnFailure(Exception error) {
        if (!sealed && turnFailure == null) turnFailure = new IOException("Pickup response could not be completed", error);
    }

    private synchronized void releaseWorker() { busy = false; }

    synchronized String reportOr(PendingReason fallback) {
        if (savedReport != null) return savedReport;
        return (pendingReason == null ? fallback : pendingReason).report();
    }

    String finish() throws InterruptedException {
        CompletableFuture<?> pending;
        long waitUntil;
        synchronized (this) {
            if (!finishing) {
                finishing = true;
                finishBy = clock.getAsLong() + TimeUnit.SECONDS.toNanos(8);
                playback.clear();
                phase("agent_finishing");
            }
            var turn = replyWindow.turn();
            if (localReplayDeadline == 0 && !sealed && !busy && turn != null && turn.confirming() && replyWindow.heardSpeech()
                    && microphone.ready() && beforeDeadline(finishBy)) submitReply();
            pending = pendingReply == null ? null : pendingReply.outcome();
            waitUntil = pendingReply == null ? finishBy : Math.min(finishBy, pendingReply.deadline());
        }
        try {
            if (pending != null) pending.get(Math.max(0L, waitUntil - clock.getAsLong()), TimeUnit.NANOSECONDS);
        } catch (java.util.concurrent.TimeoutException | java.util.concurrent.ExecutionException incomplete) {
            // Freeze the result at the local deadline.
        } finally {
            synchronized (this) {
                try {
                    settleReply();
                } catch (IOException failedSave) {
                    pendingReason = PendingReason.SAVE_UNCERTAIN;
                } finally {
                    sealed = true;
                    pendingReply = null;
                    replyWindow.close();
                }
            }
        }
        return reportOr(PendingReason.ARRANGEMENT_UNCONFIRMED);
    }

    private void phase(String name) {
        metrics.phase(name, TimeUnit.NANOSECONDS.toMillis(clock.getAsLong() - origin));
    }

    static byte[] renderSpeech(OpenAiApi api, String key, String line) throws Exception {
        String expected = JapaneseSpeech.normalize(line);
        IOException rejected = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                Spoken speech = render(new Clip(api, key, line, 240000), 14,
                        caption -> sameEnding(expected, JapaneseSpeech.normalize(caption)));
                String actual = JapaneseSpeech.normalize(speech.caption());
                String keyInstruction = PickupConversation.CONFIRMATION_KEY_INSTRUCTION;
                if ((!expected.contains(keyInstruction) || actual.contains(keyInstruction))
                        && (expected.equals(actual) || (numberSequence(expected).equals(numberSequence(actual))
                        && api.verifySpeech(key, line, speech.caption())))) return speech.pcm();
                rejected = new IOException("Generated speech changed the pickup instructions");
            } catch (IOException failed) {
                rejected = failed;
            }
        }
        throw rejected;
    }

    private static boolean sameEnding(String expected, String actual) {
        if (expected.equals(actual)) return true;
        if (expected.endsWith("か")) return actual.endsWith("か");
        if (expected.endsWith("ください")) return actual.endsWith("ください");
        if (expected.endsWith("です")) return actual.endsWith("です");
        return actual.endsWith("ございます") || actual.endsWith("ございました") || actual.endsWith("ありがとう");
    }

    private static String numberSequence(String sentence) {
        return sentence.replaceAll("[^0-9]+", " ").trim();
    }

    record Spoken(byte[] pcm, String caption) {}

    private static Spoken render(Clip clip, int seconds, java.util.function.Predicate<String> acceptable)
            throws Exception {
        try {
            clip.start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
            while (System.nanoTime() < deadline) {
                Spoken speech = clip.complete(acceptable);
                if (speech != null) return speech;
                clip.append(SILENCE, SILENCE.length);
                Thread.sleep(20);
            }
            throw new IOException("Japanese speech could not be verified");
        } finally {
            clip.shutdown();
        }
    }

    @Override public void close() throws IOException {
        synchronized (this) {
            finishing = true;
            sealed = true;
            pendingReply = null;
            queuedQuestion = null;
            playback.clear();
            replyWindow.close();
        }
        turnWorker.shutdownNow();
        try { if (reception != null) reception.listener.shutdown(); }
        finally { microphone.shutdown(); }
    }

    private static boolean audible(byte[] pcm, int length) {
        for (int i = 0; i + 1 < length; i += 2) {
            int sample = (short) ((pcm[i] & 0xff) | (pcm[i + 1] << 8));
            if (Math.abs(sample) >= 250) return true;
        }
        return false;
    }

    static byte[] audio(JSONObject event) throws Exception {
        byte[] waveform = Base64.decode(event.getString("delta"), Base64.DEFAULT);
        if (waveform.length > 48000) throw new IOException("Voice frame too large");
        return MuLaw.decode(waveform);
    }

    private static final class Clip extends LiveSocket {
        private final int byteLimit;
        private final StringBuilder said = new StringBuilder();
        private final ByteArrayOutputStream pcm = new ByteArrayOutputStream();
        private long lastOutput;
        private long lastSpeech;

        private final String speak;

        Clip(OpenAiApi api, String key, String line, int byteLimit) throws org.json.JSONException {
            super(api.model(), key, api.speechClip());
            speak = new JSONObject().put("type", "session.commentary.append")
                    .put("delegation_id", JSONObject.NULL).put("content", line).toString();
            this.byteLimit = byteLimit;
        }

        @Override void start() throws Exception {
            super.start();
            send(speak);
        }

        @Override synchronized void onEvent(String type, JSONObject event) throws Exception {
            if (type.equals("session.output_audio.delta")) {
                byte[] chunk = audio(event);
                long now = System.nanoTime();
                if (audible(chunk, chunk.length)) {
                    lastSpeech = now;
                    lastOutput = now;
                }
                if (lastSpeech != 0 && now - lastSpeech <= SPEECH_TAIL) pcm.write(chunk);
                if (pcm.size() > byteLimit) throw new IOException("Scripted reply too long");
            } else if (type.equals("session.output_transcript.delta")) {
                said.append(event.getString("delta"));
                if (said.length() > 1000) throw new IOException("Scripted transcript too long");
                lastOutput = System.nanoTime();
            }
        }

        synchronized Spoken complete(java.util.function.Predicate<String> acceptable) {
            if (pcm.size() == 0 || System.nanoTime() - lastOutput <= CLIP_GAP) return null;
            String caption = said.toString();
            return acceptable.test(caption) ? new Spoken(pcm.toByteArray(), caption) : null;
        }
    }

    abstract static class LiveSocket extends WebSocketClient implements InputSession {
        private final CountDownLatch opened = new CountDownLatch(1);
        private final CountDownLatch completed = new CountDownLatch(1);
        private final JSONObject startup;
        private final String model;
        private volatile String failure;
        private volatile boolean started;
        private volatile boolean requestedClose;
        private volatile boolean finalized;

        LiveSocket(String model, String key, JSONObject startup) {
            super(ENDPOINT, new Draft_6455(Collections.emptyList(), 131072),
                    Collections.singletonMap("Authorization", "Bearer " + key), 8000);
            this.startup = startup;
            this.model = model;
        }

        void start() throws Exception {
            connect();
            if (!opened.await(12, TimeUnit.SECONDS)) throw new IOException("GPT-Live startup timed out");
            requireReady();
        }

        @Override public void onOpen(ServerHandshake handshake) {
            if (requestedClose) close();
            else send(startup.toString());
        }

        @Override public void onMessage(String message) {
            try {
                JSONObject event = new JSONObject(message);
                String type = event.getString("type");
                switch (type) {
                    case "session.started":
                        if (!model.equals(event.getJSONObject("session").getString("model"))) {
                            fail("Unexpected GPT-Live model");
                            return;
                        }
                        started = true;
                        opened.countDown();
                        break;
                    case "session.closed":
                        finalized = requestedClose;
                        if (!finalized) fail("GPT-Live ended before the call finished");
                        completed.countDown();
                        break;
                    case "error":
                        fail("GPT-Live reported an error");
                        break;
                    default:
                        onEvent(type, event);
                }
            } catch (Exception error) {
                fail(error instanceof IOException ? error.getMessage() : "Invalid GPT-Live response");
            }
        }

        abstract void onEvent(String type, JSONObject event) throws Exception;

        @Override public void append(byte[] pcm, int length) throws Exception {
            requireReady();
            WebSocketImpl connection = (WebSocketImpl) getConnection();
            if (connection.outQueue.size() >= 50) throw new IOException("Audio upload is delayed");
            String encoded = Base64.encodeToString(MuLaw.encode(pcm, length), Base64.NO_WRAP);
            send(new JSONObject().put("type", "session.input_audio.append").put("audio", encoded).toString());
        }

        @Override public InputCompletion finish(long timeoutNanos) throws IOException, InterruptedException {
            requestedClose = true;
            try { send("{\"type\":\"session.close\"}"); }
            catch (RuntimeException failure) { throw new IOException("Unable to close voice turn", failure); }
            if (!completed.await(timeoutNanos, TimeUnit.NANOSECONDS) || !finalized) throw new IOException("GPT-Live did not finalize");
            // session.closed acknowledges the connection only. This protocol has no verified
            // final input transcript signal tied to all audio sent for this question.
            return InputCompletion.CONNECTION_CLOSED;
        }

        @Override public boolean ready() {
            return failure == null && started && isOpen();
        }

        String failure() { return failure; }

        private void requireReady() throws IOException {
            if (!ready()) {
                throw new IOException(failure == null ? "GPT-Live is not ready" : failure);
            }
        }

        @Override public void onClose(int code, String reason, boolean remote) {
            if (!requestedClose) fail("GPT-Live connection ended");
        }

        @Override public void onError(Exception error) {
            fail("GPT-Live connection failed");
        }

        private void fail(String reason) {
            if (failure == null) failure = reason;
            opened.countDown();
            completed.countDown();
        }

        @Override public void shutdown() throws IOException {
            requestedClose = true;
            close();
            Socket transport = getSocket();
            if (transport != null) transport.close();
        }
    }
}
