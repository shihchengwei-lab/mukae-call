package dev.pixelprobe.mobile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static dev.pixelprobe.mobile.PickupConversation.*;

public final class PickupLiveTest {
    private static final byte[] SPEECH = new byte[320];
    private static final byte[] QUIET = new byte[320];
    private static final byte[] TWO = keypadTone(1336);

    static { java.util.Arrays.fill(SPEECH, (byte) 32); }

    private static byte[] keypadTone(int high) {
        byte[] audio = new byte[320];
        for (int i = 0; i < 160; i++) {
            int sample = (int) (3000 * (Math.sin(2 * Math.PI * i * 697 / 8000)
                    + Math.sin(2 * Math.PI * i * high / 8000)));
            audio[i * 2] = (byte) sample;
            audio[i * 2 + 1] = (byte) (sample >> 8);
        }
        return audio;
    }
    private static final String FIRST = "京都駅の八条口の1階です。10分後に着きます。";
    private static final String FRONT_DESK = "先にフロントで受付してください";
    private static final String ARRANGEMENT_WITH_ACTION =
            "京都駅2階、八条口です。送迎車は10分後に到着します。" + FRONT_DESK + "。";
    private static final String CORRECT = "2階です";
    private static final String YES = "はい";
    private static final String AVAILABLE = "送迎車はあります";
    private static final String ONLY_TIME = "送迎車は10分後です";
    private static final String ONLY_PLACE = "西口です";

    private static void reportDuringPlayback() {
        var notes = new HotelReplyNotes();
        notes.hotelVoice();
        notes.caption("もしもし。");
        notes.agentVoice();
        notes.hotelVoice();
        notes.caption("いいえ、");
        notes.agentDrained();
        notes.caption("二階です。");
        var mixed = notes.snapshot();
        check(mixed.localOnly() && mixed.text().equals("いいえ、二階です。")
                && mixed.pendingReport().contains("待確認") && mixed.pendingReport().contains(mixed.text()),
                "Overlapping correction must survive locally without extending text-model input");
        var clear = new HotelReplyNotes();
        clear.agentVoice();
        clear.agentDrained();
        clear.hotelVoice();
        clear.caption("本人に代わってください。");
        check(!clear.snapshot().localOnly() && clear.snapshot().text().equals("本人に代わってください。"),
                "An unobstructed hotel reply must remain eligible for the existing assessment");
    }

    public static void main(String[] args) throws Exception {
        reportDuringPlayback();
        if (args.length == 1) {
            System.out.println("Loaded voice sources from " + ReplyWindow.class.getProtectionDomain().getCodeSource().getLocation());
            if (args[0].equals("original")) correctionBeforePlayback();
            else if (args[0].equals("distinguishing")) staleCaptionAndNoAgreement();
            else if (args[0].equals("fixed-identity")) routesFixedPromptsByAsset();
            else if (args[0].equals("combined")) oneCombinedSupplementThenStop();
            else if (args[0].equals("action-observation")) System.out.println(observeHotelAction());
            else throw new IllegalArgumentException(args[0]);
            return;
        }
        interruptionRetainsFirstSyllable();
        correctionBeforePlayback();
        staleCaptionAndNoAgreement();
        confirmationSurvivesSpeechFailure();
        oralAgreementDuringHangupStaysPending();
        keyedConfirmationRequiresFreshPostPlaybackPress();
        lateSuffixIsPartOfTheSameReply();
        unprovenClosingDoesNotConfirm();
        completionAfterDeadlineCannotConfirm();
        speechDuringAssessmentInvalidatesConfirmation();
        speechBeforeFirstFrameInvalidatesReadback();
        String fixtures = System.getenv("PIXEL_REPLY_PCM_FIXTURES");
        if (fixtures != null) replayReplyAudio(Path.of(fixtures));
        readsOnlyOneCorrection();
        noisyReplyTimesOutWithoutUploadingOnPlayback();
        oneCombinedSupplementThenStop();
        routesFixedPromptsByAsset();
        try (var j = new Journey()) {
            j.completeReadback = false;
            j.live.open(); j.live.tick(); j.drain(); j.reply(FIRST); j.drain(); j.pressTwo();
            check(j.live.finish().contains("無法核實") && j.prompts.isEmpty(), "Unproven readback authorized a pickup");
        }
        for (String words : new String[]{"ご本人からかけ直してください", "ご本人からかけ直してくださいとは言っていません"}) {
            try (var j = new Journey()) {
                j.initialReadback(); j.current().proven = false;
                j.live.capture(SPEECH, SPEECH.length); j.current().caption(words); j.pressTwo();
                try { j.step(3000); j.drain(); } catch (IOException pending) { }
                String report = j.live.finish();
                check(report.startsWith("待確認") && j.prompts.size() == 1
                        && report.contains("旅館請訂房本人聯絡") == words.endsWith("ください"), "Unsealed handoff: " + report);
            }
        }
        factsKeepUnmentionedFields();
        phoneticFloorFollowsPlayedQuestion();
        sameSoundCannotRewriteAnUnrelatedField();
        lateInputInvalidatesInitialAndSupplementalAnswers();
        recoveryAndHandoff();
        earlierHotelScenarios();
        hotelActionRespectsReadbackAndTransmissionScope();
        reportAuthorityAcceptsOneDurableResult();
        keepsOriginalAfterFailedDelivery();
        repeatUsesExistingFixedAudio();
        evidenceFreeFallbackOffersManualContact();
        System.out.println("Pickup repair acceptance passed.");
    }

    private static void interruptionRetainsFirstSyllable() throws Exception {
        try (var j = new Journey()) {
            j.live.open();
            j.live.tick();
            check(j.live.playback() != null, "Opening never began");
            j.live.takeDownlink(SPEECH, SPEECH.length);
            j.live.takeDownlink(QUIET, QUIET.length);
            check(!j.live.takePlaybackInterruption(), "An isolated pulse stopped the opening");
            j.live.takeDownlink(SPEECH, SPEECH.length);
            j.live.takeDownlink(SPEECH, SPEECH.length);
            check(j.live.takePlaybackInterruption() && !j.live.takePlaybackInterruption(),
                    "Expected one hardware flush");
            j.live.playbackDrained();
            check(j.live.playback() == null && j.current().uploads == 2,
                    "Interrupted opening continued or dropped the start of the reply");
            j.live.takeDownlink(SPEECH, SPEECH.length);
            check(j.current().uploads == 3, "Lost the remainder of the interruption");
        }
    }

    private static void correctionBeforePlayback() throws Exception {
        try (var journey = new Journey()) {
            journey.initialReadback();
            journey.reply(CORRECT);
            journey.waitPrompt(2);
            check(journey.live.finish().startsWith("待確認") && journey.saved.isEmpty(),
                    "A correction was stored before the new readback played");
        }
    }

    private static void staleCaptionAndNoAgreement() throws Exception {
        try (var journey = new Journey()) {
            journey.initialReadback();
            var old = journey.current();
            journey.reply(CORRECT);
            journey.waitPrompt(2);
            journey.drain();
            journey.live.capture(SPEECH, SPEECH.length);
            old.caption(YES);
            journey.step(2500);
            check(journey.live.finish().startsWith("待確認") && journey.saved.isEmpty(),
                    "Late caption from a previous input session confirmed the new readback");
        }
        try (var journey = new Journey()) {
            journey.initialReadback();
            journey.reply(CORRECT);
            journey.waitPrompt(2);
            journey.drain();
            check(journey.live.finish().startsWith("待確認"), "Playback alone confirmed the correction");
        }
    }

    private static void confirmationSurvivesSpeechFailure() throws Exception {
        try (var journey = new Journey()) {
            journey.initialReadback();
            journey.reply(CORRECT);
            journey.waitPrompt(2);
            check(journey.prompts.get(1).contains("2階") && journey.prompts.get(1).contains("10分後"),
                    "Correction lost the unchanged pickup time");
            journey.drain();
            journey.failThanks = true;
            journey.pressTwo();
            check(journey.waitThanks(), "Closing speech path was not reached");
            String stored = journey.live.finish();
            check(journey.saved.size() == 1 && stored.contains("2 樓") && stored.contains("10 分鐘後抵達"),
                    "Failed thanks erased a valid report");
        }
    }

    private static void oralAgreementDuringHangupStaysPending() throws Exception {
        try (var journey = new Journey()) {
            journey.initialReadback();
            journey.live.capture(SPEECH, SPEECH.length);
            journey.current().flush = YES;
            String stored = journey.live.finish();
            check(stored.startsWith("待確認") && hasCopyableJapanese(stored)
                            && journey.saved.isEmpty() && journey.live.playback() == null,
                    "A verbal reply at hangup was mistaken for keypad confirmation");
        }
    }

    private static void lateSuffixIsPartOfTheSameReply() throws Exception {
        try (var journey = new Journey()) {
            journey.initialReadback();
            Session input = journey.current();
            input.releaseFinish = new CountDownLatch(1);
            journey.reply(YES);
            check(input.sealing.await(2, TimeUnit.SECONDS), "Input was not sealed");
            journey.step(4_100);
            check(journey.saved.isEmpty() && journey.prompts.size() == 1, "The partial answer was treated as agreement");
            input.caption("、でも二階です");
            input.releaseFinish.countDown();
            journey.waitPrompt(2);
            check(journey.prompts.get(1).contains("2階") && journey.prompts.get(1).contains("10分後"),
                    "The late correction did not reach the same turn");
            check(journey.saved.isEmpty(), "A correction was stored without agreement");
            journey.drain();
            journey.pressTwo();
            check(journey.waitThanks(), "Complete current-turn agreement was not accepted");
            check(journey.live.finish().contains("2 樓") && journey.saved.size() == 1,
                    "The independently confirmed arrangement was not saved");
        }
    }

    private static void unprovenClosingDoesNotConfirm() throws Exception {
        for (boolean closeError : new boolean[]{false, true}) {
            try (var journey = new Journey()) {
                journey.initialReadback();
                journey.live.capture(SPEECH, SPEECH.length);
                journey.current().caption(YES);
                journey.current().proven = false;
                journey.current().failFinish = closeError;
                check(journey.live.finish().startsWith("待確認") && journey.saved.isEmpty(),
                        "A closed or failed transport allowed a caption prefix to confirm");
            }
        }
    }

    private static void completionAfterDeadlineCannotConfirm() throws Exception {
        try (var journey = new Journey()) {
            journey.initialReadback();
            Session input = journey.current();
            input.releaseFinish = new CountDownLatch(1);
            journey.reply(YES);
            check(input.sealing.await(2, TimeUnit.SECONDS), "Input was not sealed");
            journey.step(15_000);
            input.releaseFinish.countDown();
            check(journey.live.finish().startsWith("待確認") && journey.saved.isEmpty(),
                    "A late complete caption revived an expired turn");
        }
    }

    private static void speechDuringAssessmentInvalidatesConfirmation() throws Exception {
        try (var journey = new Journey()) {
            journey.initialReadback();
            journey.releaseAssessment = new CountDownLatch(1);
            journey.reply("はい、その通りです。");
            check(journey.assessing.await(2, TimeUnit.SECONDS), "The offline classifier did not start");
            journey.live.capture(SPEECH, SPEECH.length);
            journey.releaseAssessment.countDown();
            journey.step(0); // The audio loop receives the new frame before considering the old result.
            check(journey.live.finish().startsWith("待確認") && journey.saved.isEmpty()
                            && journey.live.playback() == null && journey.fixedPrompts.isEmpty(),
                    "New speech during classification allowed an obsolete confirmation");
        }
    }

    private static void speechBeforeFirstFrameInvalidatesReadback() throws Exception {
        try (var journey = new Journey()) {
            journey.initialReadback();
            journey.reply(CORRECT);
            journey.waitPrompt(2);
            // The readback is ready to render, but no frame has crossed the playback boundary.
            journey.live.capture(SPEECH, SPEECH.length);
            check(journey.live.playback() == null, "A stale corrected readback escaped after new speech");
            check(journey.live.finish().startsWith("待確認") && journey.saved.isEmpty(),
                    "New speech before the first playback frame left a confirmed result");
        }
    }

    private static void replayReplyAudio(Path fixtures) throws Exception {
        byte[] yes = Files.readAllBytes(fixtures.resolve("yes.pcm"));
        byte[] tail = Files.readAllBytes(fixtures.resolve("tail.pcm"));
        confirmationBoundaryCases(yes, tail);
        check(yes.length == 950 * 16 && tail.length == 1850 * 16, "Original 8 kHz fixture sizes have changed");
        try (var journey = new Journey()) {
            journey.initialReadback();
            replayFrames(journey, yes, 0, 950, false);
            journey.current().flush = "はい。";
            journey.current().proven = false;
            journey.checkPendingWithJapanese();
            System.out.println("Original PCM, standalone yes on close: pending with copyable Japanese");
        }
        try (var journey = new Journey()) {
            journey.initialReadback();
            byte[] audio = delayedReply(yes, tail, 4_200);
            journey.current().proven = false;
            replayFrames(journey, audio, 0, 960, false);
            journey.current().caption("はい。");
            replayFrames(journey, audio, 960, audio.length / 16, false);
            check(journey.current().sealing.getCount() == 1, "The 4.8 s suffix missed the open input");
            journey.current().caption("でも、2階です。");
            journey.step(1_900);
            journey.waitPrompt(2);
            check(journey.prompts.get(1).contains("2階") && journey.prompts.get(1).contains("10分後")
                            && journey.saved.isEmpty() && journey.confirmationAssessments == 0,
                    "The locally read correction must only propose a new readback");
            journey.takePlayback();
            for (int frame = 0; frame < 4; frame++) journey.live.discardedCapture(TWO, TWO.length);
            check(journey.saved.isEmpty(), "Accepted key before corrected playback");
            journey.live.playbackDrained();
            for (int frame = 0; frame < 4; frame++) journey.live.capture(TWO, TWO.length);
            check(journey.saved.isEmpty(), "Held key confirmed the corrected version");
            journey.pressTwo();
            check(journey.waitThanks() && journey.live.finish().contains("2 樓") && journey.saved.size() == 1,
                    "The corrected arrangement was not saved after fresh keypad confirmation");
            System.out.println("Original PCM, 4.8 s pause: correction stays local; fresh 2 confirms 2F / 10 min");
        }
        try (var journey = new Journey()) {
            journey.initialReadback();
            byte[] audio = delayedReply(yes, tail, 6_000);
            Session session = journey.current();
            session.proven = false;
            session.releaseFinish = new CountDownLatch(1);
            replayFrames(journey, audio, 0, 960, false);
            session.caption("はい。");
            replayFrames(journey, audio, 960, 6_400, false);
            check(session.sealing.await(2, TimeUnit.SECONDS), "The acknowledgment never triggered analysis");
            int sent = session.uploads;
            replayFrames(journey, audio, 6_400, audio.length / 16, true);
            check(sent == session.uploads, "The closed transport should not upload the late correction");
            session.releaseFinish.countDown();
            journey.checkPendingWithJapanese();
            check(journey.live.playback() == null && journey.fixedPrompts.isEmpty(),
                    "6.6 s correction allowed stale audio or thanks");
            System.out.println("Original PCM, 6.6 s pause: unsent correction leaves pending with copyable Japanese");
        }
    }

    private static void confirmationBoundaryCases(byte[] yes, byte[] tail) throws Exception {
        try (var j = new Journey()) {
            j.initialReadback();
            j.current().proven = false;
            replayFrames(j, java.util.Arrays.copyOf(yes, 960 * 16), 0, 960, false);
            j.current().caption("はい。");
            j.pressTwo();
            check(j.saved.isEmpty(), "First press confirmed despite unresolved speech");
            int sessions = j.sessions.size();
            j.step(7000);
            j.drain();
            int uploaded = j.current().uploads;
            j.pressTwo();
            check(j.saved.size() == 1 && j.saved.get(0).contains("1 樓") && j.saved.get(0).contains("10 分鐘後")
                    && j.sessions.size() == sessions && j.prompts.size() == 1 && j.current().uploads == uploaded,
                    "Local replay needed cloud work or failed to confirm");
        }
        for (boolean lostSpeech : new boolean[]{true, false}) {
            try (var j = new Journey()) {
                j.initialReadback();
                var bridge = new dev.pixelprobe.PostPlaybackHarness();
                bridge.drained(100_000_000L);
                bridge.timestamp(880, 110_000_000L, 140_000_000L);
                for (int i = 0; i < 5; i++) bridge.deliver(j.live, QUIET);
                byte[] crossing = QUIET.clone();
                if (lostSpeech) System.arraycopy(SPEECH, 160, crossing, 160, 160);
                bridge.deliver(j.live, crossing);
                j.failThanks = true;
                bridge.deliver(j.live, QUIET);
                int before = j.current().uploads;
                for (int i = 0; i < 4; i++) {
                    bridge.deliver(j.live, java.util.Arrays.copyOfRange(TWO, 0, 160));
                    bridge.deliver(j.live, java.util.Arrays.copyOfRange(TWO, 160, 320));
                }
                check(j.current().uploads == before, "Uploaded confirmation key");
                if (lostSpeech) j.checkPendingWithJapanese();
                else check(j.saved.size() == 1 && j.live.finish().contains("1 樓"), "Quiet boundary lost key");
            }
        }
        try (var j = new Journey()) {
            j.initialReadback();
            byte[] impulse = QUIET.clone();
            impulse[160] = (byte) 0xe8;
            impulse[161] = 3;
            j.live.capture(impulse, impulse.length);
            j.pressTwo();
            check(j.saved.size() == 1 && j.prompts.size() == 1, "Isolated impulse blocked clean key");
        }
        try (var j = new Journey()) {
            j.initialReadback();
            j.live.capture(QUIET, QUIET.length);
            // Select the highest-energy 80 ms of the same synthetic correction.
            int start = 0;
            double best = 0;
            for (int offset = 0; offset + 1280 <= tail.length; offset += 320) {
                double energy = 0;
                for (int i = offset; i < offset + 1280; i += 2) {
                    int v = sample(tail, i);
                    energy += v * v;
                }
                if (energy > best) { best = energy; start = offset; }
            }
            for (int n = 0; n < 4; n++) {
                byte[] mix = TWO.clone();
                for (int i = 0; i < 320; i += 2) {
                    int v = sample(TWO,i) + (int)(sample(tail,start+n*320+i) * 1600 / Math.sqrt(best/640));
                    mix[i] = (byte)v;
                    mix[i+1] = (byte)(v >> 8);
                }
                j.live.capture(mix, mix.length);
            }
            j.checkPendingWithJapanese();
        }
    }

    private static short sample(byte[] pcm, int index) {
        return (short)((pcm[index] & 255) | (pcm[index+1] << 8));
    }

    private static void keyedConfirmationRequiresFreshPostPlaybackPress() throws Exception {
        try (var journey = new Journey()) {
            journey.live.open();
            journey.live.tick();
            journey.drain();
            journey.reply(FIRST);
            journey.waitPrompt(1);
            journey.takePlayback();
            for (int frame = 0; frame < 4; frame++) journey.live.discardedCapture(TWO, TWO.length);
            check(journey.saved.isEmpty(), "Key accepted before the readback played");
            journey.live.playbackDrained();
            byte[] one = keypadTone(1209);
            journey.live.capture(QUIET, QUIET.length);
            for (int frame = 0; frame < 4; frame++) journey.live.capture(one, one.length);
            check(journey.saved.isEmpty(), "Wrong key was accepted");
            journey.live.capture(QUIET, QUIET.length);
            int uploaded = journey.current().uploads;
            for (int frame = 0; frame < 4; frame++) {
                journey.live.capture(TWO, 160);
                journey.live.capture(java.util.Arrays.copyOfRange(TWO, 160, 320), 160);
            }
            check(journey.current().uploads == uploaded, "Confirming keypad frames left the device");
            check(journey.saved.size() == 1 && journey.saved.get(0).contains("1 樓"), "Fresh 2 did not save the readback");
        }
        try (var journey = new Journey()) {
            journey.initialReadback();
            journey.checkPendingWithJapanese();
        }
    }

    private static byte[] delayedReply(byte[] yes, byte[] tail, int gapMs) {
        byte[] audio = new byte[yes.length + gapMs * 16 + tail.length];
        System.arraycopy(yes, 0, audio, 0, yes.length);
        System.arraycopy(tail, 0, audio, audio.length - tail.length, tail.length);
        return audio;
    }

    private static void replayFrames(Journey journey, byte[] pcm, int fromMs, int toMs, boolean pendingExpected) throws Exception {
        for (int at = fromMs; at < toMs; at += 20) {
            int end = Math.min(toMs, at + 20);
            byte[] frame = java.util.Arrays.copyOfRange(pcm, at * 16, end * 16);
            journey.now.addAndGet(TimeUnit.MILLISECONDS.toNanos(end - at));
            journey.live.capture(frame, frame.length);
            try {
                journey.live.tick();
            } catch (IOException rejected) {
                if (!pendingExpected || !journey.live.reportOr(PendingReason.AUDIO_INTERRUPTED).startsWith("待確認")) throw rejected;
                return;
            }
        }
        check(!pendingExpected, "New speech after sealing did not invalidate the turn");
    }

    private static void phoneticFloorFollowsPlayedQuestion() throws Exception {
        try (var journey = new Journey()) {
            journey.initialReadback();
            journey.reply("はい、でもにかいです");
            journey.waitPrompt(2);
            check(journey.prompts.get(1).equals("集合場所は何階ですか。") && journey.saved.isEmpty(),
                    "Ambiguous correction was saved or guessed before narrowing the question");
            journey.drain();
            journey.reply("にかいです");
            journey.waitPrompt(3);
            check(journey.prompts.get(2).contains("2階") && journey.prompts.get(2).contains("10分後")
                            && journey.saved.isEmpty(),
                    "A quoted phonetic answer to the floor question must lead to a fresh readback");
            journey.drain();
            journey.pressTwo();
            check(journey.waitThanks() && journey.live.finish().contains("2 樓") && journey.saved.size() == 1,
                    "Only the subsequent agreement may save the interpreted floor");
            System.out.println("Kana floor: one narrow question, corrected readback, then save on fresh agreement");
        }
    }

    private static void sameSoundCannotRewriteAnUnrelatedField() throws Exception {
        var prior = arrangement(details(Stage.ANSWER, null, FIRST, "details",
                change("kind", FIRST, "pickup", null, null, null),
                change("floor", "1階", null, 1, null, null)));
        var payload = new JSONObject().put("reply", "correction")
                .put("changes", new JSONArray().put(change("floor", "にかい", null, 2, null, null)));
        for (var purpose : List.of(QuestionPurpose.REPETITION_COUNT, QuestionPurpose.PLACE_AND_TIME, QuestionPurpose.TIME)) {
            var turn = new ReplyWindow.Turn(new Question(purpose, ""), Stage.CONFIRMATION, prior);
            var reply = observedReply(turn, "にかいです", true);
            check(PickupFacts.assess(payload, reply, text -> text) == Unclear.INSTANCE, "Unrelated kana changed a floor");
        }
        var repetition = new ReplyWindow.Turn(new Question(QuestionPurpose.REPETITION_COUNT, "何回ですか。"),
                Stage.CONFIRMATION, prior);
        var kanji = new JSONObject().put("reply", "correction")
                .put("changes", new JSONArray().put(change("floor", "2階", null, 2, null, null)));
        check(PickupFacts.assess(kanji, observedReply(repetition, "2階です", true), text -> text)
                == Unclear.INSTANCE, "Contradictory kanji overruled a repetitions-only question");

        var floor = new ReplyWindow.Turn(new Question(QuestionPurpose.FLOOR, "集合場所は何階ですか。"),
                Stage.CONFIRMATION, prior);
        check(PickupFacts.assess(payload, observedReply(floor, "にかいです", false), text -> text)
                == Unclear.INSTANCE, "Unproven transcript qualified as floor evidence");
        var wrong = new JSONObject().put("reply", "correction")
                .put("changes", new JSONArray().put(change("floor", "にかい", null, 3, null, null)));
        check(PickupFacts.assess(wrong, observedReply(floor, "にかいです", true), text -> text)
                == Unclear.INSTANCE, "A number absent from the source was proposed as the floor");
        var another = new JSONObject().put("reply", "correction")
                .put("changes", new JSONArray().put(change("floor", "じゅういっかい", null, 11, null, null)));
        check(PickupFacts.assess(another, observedReply(floor, "じゅういっかいです", true), text -> text)
                instanceof Correction correction && correction.arrangement().place().floor() == 11,
                "Phonetic verification only recognized the test fixture's floor");
        var yes = new JSONObject().put("reply", "confirmed").put("reply_evidence", "はい").put("changes", new JSONArray());
        check(PickupFacts.assess(yes, observedReply(floor, "はい", true), text -> text)
                == Unclear.INSTANCE, "Acknowledging a narrow question confirmed the whole arrangement");
    }

    private static void lateInputInvalidatesInitialAndSupplementalAnswers() throws Exception {
        for (boolean supplemental : new boolean[]{false, true}) for (boolean captionOnly : new boolean[]{false, true}) {
            try (var journey = new Journey()) {
                journey.live.open();
                journey.live.tick();
                journey.drain();
                if (supplemental) {
                    journey.reply(AVAILABLE);
                    journey.drain();
                }
                journey.releaseAssessment = new CountDownLatch(1);
                journey.reply(FIRST);
                check(journey.assessing.await(2, TimeUnit.SECONDS), "The offline classifier did not start");
                if (captionOnly) journey.current().caption("、訂正します");
                else journey.live.capture(SPEECH, SPEECH.length);
                journey.releaseAssessment.countDown();
                journey.step(0);
                check(journey.live.playback() == null && journey.saved.isEmpty() && journey.prompts.isEmpty(),
                        "Late speech left a stale readback on the initial or supplemental route");
            }
        }
    }

    private static JSONObject observeHotelAction() throws Exception {
        try (var journey = new Journey()) {
            journey.allowActionReadback = true;
            journey.live.open();
            journey.live.tick();
            journey.drain();
            journey.reply(ARRANGEMENT_WITH_ACTION);
            journey.waitPrompt(1);
            String readback = journey.prompts.get(0);
            journey.drain();
            journey.pressTwo();
            check(journey.waitThanks(), "Consent to the full readback did not finish");
            String report = journey.live.finish();
            return new JSONObject()
                    .put("readbackHasFrontDeskCheckIn", readback.contains(FRONT_DESK))
                    .put("readbackArrivalDelayMinutes", readback.contains("10分後") ? 10 : 0)
                    .put("savedHasFrontDeskCheckIn", report.contains("請先到櫃台報到"))
                    .put("savedHasKyoto2FAndHachijoExit", report.contains("京都駅、2 樓、八条口"))
                    .put("savedArrivalDelayMinutes", report.contains("10 分鐘後抵達") ? 10 : 0)
                    .put("savedDirectsWaitingInsteadOfCheckIn", report.contains("等候接送車"))
                    .put("confirmedWrites", journey.saved.size());
        }
    }

    private static void hotelActionRespectsReadbackAndTransmissionScope() throws Exception {
        var observed = observeHotelAction();
        check(observed.getBoolean("readbackHasFrontDeskCheckIn") && observed.getInt("readbackArrivalDelayMinutes") == 10
                        && observed.getBoolean("savedHasFrontDeskCheckIn")
                        && observed.getBoolean("savedHasKyoto2FAndHachijoExit")
                        && observed.getInt("savedArrivalDelayMinutes") == 10
                        && !observed.getBoolean("savedDirectsWaitingInsteadOfCheckIn")
                        && observed.getInt("confirmedWrites") == 1,
                "The two outputs did not preserve the same action and arrival time: " + observed);
        try (var journey = new Journey()) {
            journey.live.open();
            journey.live.tick();
            journey.drain();
            journey.reply(ARRANGEMENT_WITH_ACTION);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (!journey.live.complete() && System.nanoTime() < deadline) {
                journey.live.tick();
                Thread.sleep(1);
            }
            check(journey.live.complete(), "The production boundary did not close the call");
            String report = journey.live.finish();
            check(journey.sessions.size() == 1 && journey.prompts.isEmpty() && journey.fixedPrompts.isEmpty()
                            && journey.saved.size() == 1 && report.equals(PendingReason.ACTION_NOT_READ_BACK.report())
                            && !report.contains("櫃台") && !report.contains("2 樓"),
                    "The App sent the new action to a renderer or exposed unsafe pickup instructions");
        }
        System.out.println("Front desk action: preserved in both offline outputs, production egress stopped before rendering");
    }

    private static void reportAuthorityAcceptsOneDurableResult() {
        class Disk implements PickupResultStore.Disk {
            String run;
            String text;
            int writes;
            boolean fail;
            @Override public boolean begin(String value) { run = value; text = null; return !fail; }
            @Override public boolean write(String value) {
                text = value; // SharedPreferences can update its memory even on a failed commit.
                writes++;
                return !fail;
            }
        }
        var disk = new Disk();
        var store = new PickupResultStore(disk, "", null);
        String report = "旅館已確認，請在指定站牌等候。";
        check(store.begin("new"), "Run was not opened");
        check(store.save("new", report) == PickupResultStore.Save.STORED
                        && store.save("new", report) == PickupResultStore.Save.SAME
                        && store.save("old", "stale") == PickupResultStore.Save.STALE
                        && store.save("new", PendingReason.NO_REPORT.report()) == PickupResultStore.Save.REJECTED
                        && new PickupResultStore(disk, disk.run, disk.text).report().equals(report)
                        && disk.writes == 1,
                "Identical retry, stale delivery, or fallback changed a durable report");
        check(store.begin("second"), "Replacement run was not opened");
        disk.fail = true;
        check(store.save("second", report) == PickupResultStore.Save.UNCERTAIN
                        && disk.text.equals(report) && store.report().equals(PendingReason.SAVE_UNCERTAIN.report())
                        && store.save("second", report) == PickupResultStore.Save.UNCERTAIN
                        && disk.writes == 2,
                "A memory-only update was acknowledged as durable or retried");
        check(!store.begin("third") && store.save("third", report) == PickupResultStore.Save.UNCERTAIN,
                "A run with an uncertain durable identity accepted a result");
        System.out.println("Report slot: one durable write, idempotent repeat, stale/fallback rejection and failed-commit handling");
    }

    private static void keepsOriginalAfterFailedDelivery() throws Exception {
        for (var failure : List.of("dropped", "ack-lost", "uncertain", "unreachable")) {
            int[] writes = {0};
            var store = new PickupResultStore(new PickupResultStore.Disk() {
                @Override public boolean begin(String run) { return true; }
                @Override public boolean write(String report) {
                    writes[0]++;
                    return !failure.equals("uncertain");
                }
            }, "call", null);
            var deliveries = new ArrayList<String>();
            var report = new PickupReportDelivery(text -> {
                deliveries.add(text);
                boolean first = deliveries.size() == 1;
                if ((first && failure.equals("dropped")) || failure.equals("unreachable"))
                    throw new IOException("Before receiving Binder call");
                var result = store.save("call", text);
                if ((first && failure.equals("ack-lost"))
                        || (result != PickupResultStore.Save.STORED && result != PickupResultStore.Save.SAME))
                    throw new IOException("Delivery is not acknowledged");
            });
            try (var journey = new Journey(text -> report.save(text))) {
                journey.live.open();
                journey.live.tick();
                journey.drain();
                journey.reply("ご本人からかけ直してください。");
                try {
                    journey.waitThanks();
                    throw new AssertionError("A failed delivery allowed thanks");
                } catch (IOException expected) {
                    check(journey.live.reportOr(PendingReason.AUDIO_INTERRUPTED).equals(PendingReason.SAVE_UNCERTAIN.report()),
                            "The call thought an unacknowledged result had been stored");
                }
                try {
                    report.save(journey.live.reportOr(PendingReason.AUDIO_INTERRUPTED));
                    check(failure.equals("dropped") || failure.equals("ack-lost"), "Unexpected Binder acknowledgement");
                } catch (IOException expected) {
                    check(failure.equals("uncertain") || failure.equals("unreachable"), "Recoverable delivery failed");
                }
                String original = PendingReason.HUMAN_REQUESTED.report();
                check(deliveries.equals(List.of(original,original)), "Fallback replaced the original report");
                if (failure.equals("uncertain")) {
                    check(store.report().equals(PendingReason.SAVE_UNCERTAIN.report()) && writes[0]==1,
                            "Uncertain storage retried or appeared committed");
                } else if (failure.equals("unreachable")) {
                    check(store.report().isEmpty() && writes[0]==0, "No reachable channel should mean no durable result");
                } else {
                    check(store.report().equals(original) && writes[0]==1, "Original report missing or double-written");
                }
            }
        }
        System.out.println("Existing report delivery: dropped call, lost acknowledgement, uncertain disk and unavailable channel passed.");
    }

    private static void repeatUsesExistingFixedAudio() throws Exception {
        try (var journey = new Journey()) {
            journey.initialReadback();
            journey.reply("予約番号をもう一度お願いします。");
            journey.waitPrompt(2);
            journey.drain();
            journey.reply("もしもし、音が途切れて聞こえません。もう一度お願いします。");
            var played = journey.drainFirstFrame();
            check(java.util.Arrays.equals(played, new byte[]{0,48})
                            && journey.fixedPrompts.equals(List.of(FixedPrompt.TIME))
                            && journey.prompts.size()==2,
                    "Repeating an existing supplement synthesized the fixed line");
            journey.reply("すみません、まだ聞こえません。");
            check(journey.waitThanks(), "Repeat exceeded the existing follow-up allowance");
        }
    }

    private static void evidenceFreeFallbackOffersManualContact() {
        for (var reason : List.of(PendingReason.NO_CONNECTION, PendingReason.AGENT_NOT_STARTED,
                PendingReason.CONFIRMATION_INCOMPLETE, PendingReason.AUDIO_INTERRUPTED)) {
            String report = reason.report();
            check(hasCopyableJapanese(report) && report.contains("請本人聯絡旅館") && !report.contains("拒絕")
                            && !report.contains("5284") && !report.contains("集合地點"),
                    "Unverified results should offer only evidence-free manual handoff");
        }
    }

    private static void readsOnlyOneCorrection() throws Exception {
        try (var journey = new Journey()) {
            journey.initialReadback();
            journey.reply(CORRECT);
            journey.waitPrompt(2);
            journey.drain();
            journey.reply(CORRECT);
            check(journey.waitThanks(), "A second correction started another readback");
            check(journey.saved.isEmpty() && journey.live.finish().startsWith("待確認"),
                    "A second correction was treated as confirmation");
        }
    }

    private static void noisyReplyTimesOutWithoutUploadingOnPlayback() throws Exception {
        try (var journey = new Journey()) {
            check(journey.current().uploads == 0, "Uploaded before consent");
            journey.live.open();
            journey.live.tick();
            journey.live.capture(SPEECH, SPEECH.length);
            check(journey.current().uploads == 0, "Uploaded before opening played");
            journey.drain();
            for (int i = 0; i < 15; i++) {
                journey.live.capture(SPEECH, SPEECH.length);
                journey.step(950);
            }
            try {
                journey.step(1000);
                throw new AssertionError("Persistent noise kept the turn open");
            } catch (IOException expected) {
                check(journey.saved.isEmpty(), "Noise became a confirmed result");
            }
        }
    }

    private static void oneCombinedSupplementThenStop() throws Exception {
        try (var journey = new Journey()) {
            journey.live.open();
            journey.live.tick();
            journey.drain();
            journey.reply(AVAILABLE);
            journey.drain();
            journey.reply(ONLY_PLACE);
            journey.drain();
            journey.live.capture(SPEECH, SPEECH.length);
            journey.current().caption(YES);
            journey.step(2500);
            check(journey.fixedPrompts.equals(List.of(FixedPrompt.PLACE_AND_TIME, FixedPrompt.THANKS))
                            && journey.prompts.isEmpty() && journey.live.complete()
                            && journey.live.finish().startsWith("待確認") && journey.saved.isEmpty(),
                    "Expected one packaged combined question, then thanks and a pending report");
        }
    }

    private static void routesFixedPromptsByAsset() throws Exception {
        record Example(String reply, FixedPrompt prompt, byte[] pcm) {}
        for (var example : new Example[]{
                new Example(ONLY_TIME, FixedPrompt.PLACE, new byte[]{0, 32}),
                new Example(ONLY_PLACE, FixedPrompt.TIME, new byte[]{0, 48})
        }) {
            try (var journey = new Journey()) {
                journey.live.open();
                journey.live.tick();
                journey.drain();
                journey.reply(example.reply());
                check(java.util.Arrays.equals(journey.drainFirstFrame(), example.pcm()),
                        "Wrong PCM for " + example.prompt());
                check(journey.fixedPrompts.equals(List.of(example.prompt())) && journey.prompts.isEmpty(),
                        "Fixed audio was not dispatched by its identity");
            }
        }
    }

    private static void recoveryAndHandoff() throws Exception {
        String pickupQuestion = "今、送迎車は利用できますか？";
        String bookingLine = "予約番号は、5、2、8、4です。";
        retryThenClose("もしもし、音が途切れて聞こえません。もう一度お願いします。",
                "すみません、まだ聞こえません。", pickupQuestion, "釐清通話內容");
        retryThenClose("予約番号をもう一度お願いします。", "番号が聞き取れません。",
                bookingLine, "仍需要確認訂房編號");
        check(bookingNumberLine("HND-５２８４").equals("予約番号は、H、N、D、ハイフン、5、2、8、4です。"),
                "Booking ID symbols changed order");

        try (var journey = new Journey()) {
            journey.initialReadback();
            journey.reply("予約番号をもう一度お願いします。");
            journey.waitPrompt(2);
            check(journey.prompts.get(1).equals(bookingLine), "Number request included other trip data");
            journey.drain();
            journey.reply(YES);
            journey.drain();
            check(journey.saved.stream().noneMatch(r -> r.startsWith("最後確認安排"))
                    && journey.live.finish().startsWith("待確認"), "Acknowledging the booking ID confirmed pickup");
        }

        try (var journey = new Journey()) {
            journey.live.open();
            journey.live.tick();
            journey.drain();
            journey.reply("…ちょっと…");
            journey.waitPrompt(1);
            check(journey.prompts.get(0).equals("すみません、今のお返事をもう一度お聞かせいただけますか。"),
                    "Unclear reply caused an unrelated question");
            journey.drain();
            journey.reply(FIRST);
            journey.waitPrompt(2);
            journey.drain();
            journey.pressTwo();
            journey.drain();
            check(journey.live.finish().contains("10 分鐘後抵達") && journey.saved.size() == 1,
                    "A clear retry could not recover");
        }

        record Request(String hotel, String reason) {}
        for (var request : List.of(new Request("AIとはお話しできません。", "旅館表示無法與 AI 對話。"),
                new Request("AIには対応できません。", "旅館表示無法與 AI 對話。"),
                new Request("ご本人に代わっていただけますか。", "旅館請訂房本人聯絡。"),
                new Request("ご本人からかけ直してください。", "旅館請訂房本人聯絡。"))) {
            try (var journey = new Journey()) {
                journey.live.open();
                journey.live.tick();
                journey.drain();
                journey.reply(request.hotel());
                journey.drain();
                String report = journey.live.finish();
                check(journey.fixedPrompts.equals(List.of(FixedPrompt.THANKS)) && journey.prompts.isEmpty(),
                        "A request for human contact triggered another question");
                check(journey.saved.size() == 1 && journey.saved.get(0).equals(report)
                        && report.startsWith("待確認：" + request.reason()) && PickupConversation.hasCopyableJapanese(report)
                        && report.endsWith(HANDOFF_JAPANESE) && journey.sessions.size() == 1,
                        "The reported reason and copyable Japanese were not saved");
                System.out.println("Handoff passed: " + request.hotel() + " -> " + request.reason());
            }
        }

        try (var journey = new Journey()) {
            journey.live.open();
            journey.live.tick();
            journey.drain();
            journey.failThanks = true;
            journey.reply("ご本人からかけ直してください。");
            check(journey.waitThanks(), "Closing audio was not attempted");
            check(PickupConversation.hasCopyableJapanese(journey.live.finish()) && journey.saved.size() == 1,
                    "A failed goodbye lost the human-contact instructions");
        }

        try (var journey = new Journey()) {
            journey.initialReadback();
            journey.reply("AIとはお話しできません。");
            journey.drain();
            check(journey.fixedPrompts.equals(List.of(FixedPrompt.THANKS))
                    && journey.live.finish().startsWith("待確認：旅館表示無法與 AI 對話。"),
                    "A refusal during confirmation was treated as agreement or a follow-up");
        }
        var forged = new JSONObject().put("reply", "human_requested").put("reply_evidence", "本人")
                .put("changes", new JSONArray());
        check(PickupFacts.assess(forged, testReply(Stage.ANSWER, null, "送迎車はあります"), s -> s) == Unclear.INSTANCE,
                "A refusal without matching evidence was accepted");
    }

    private static void retryThenClose(String first, String second, String prompt, String pendingReason) throws Exception {
        try (var journey = new Journey()) {
            journey.live.open();
            journey.live.tick();
            journey.drain();
            journey.reply(first);
            journey.waitPrompt(1);
            journey.drain();
            journey.reply(second);
            journey.drain();
            String result = journey.live.finish();
            check(journey.prompts.equals(List.of(prompt)) && journey.fixedPrompts.equals(List.of(FixedPrompt.THANKS))
                    && result.startsWith("待確認") && result.contains(pendingReason),
                    "Expected exactly one targeted repair, then a clear pending result");
            System.out.println("Targeted retry passed: " + first + " -> " + prompt);
        }
    }

    private static void earlierHotelScenarios() throws Exception {
        record Partial(String initial, FixedPrompt missing, String supplement) {}
        for (var call : List.of(new Partial(ONLY_TIME, FixedPrompt.PLACE, ONLY_PLACE),
                new Partial(ONLY_PLACE, FixedPrompt.TIME, ONLY_TIME))) {
            try (var journey = new Journey()) {
                journey.live.open();
                journey.live.tick();
                journey.drain();
                journey.reply(call.initial());
                journey.drain();
                journey.reply(call.supplement());
                journey.drain();
                journey.pressTwo();
                journey.drain();
                String report = journey.live.finish();
                check(journey.fixedPrompts.equals(List.of(call.missing(), FixedPrompt.THANKS))
                        && report.contains("西口") && report.contains("10 分鐘後抵達"),
                        "Partial reply did not recover through the targeted question");
            }
        }

        try (var journey = new Journey()) {
            journey.live.open();
            journey.live.tick();
            journey.drain();
            journey.reply(ONLY_TIME);
            journey.drain();
            journey.reply("予約番号をもう一度お願いします。");
            journey.drain();
            journey.reply(ONLY_PLACE);
            journey.drain();
            journey.pressTwo();
            journey.drain();
            check(journey.prompts.get(0).equals("予約番号は、5、2、8、4です。")
                    && journey.live.finish().contains("10 分鐘後抵達") && journey.fixedPrompts.size() == 2,
                    "An earlier clarification prevented repeating the booking number or erased the known time");
        }

        try (var journey = new Journey()) {
            journey.live.open();
            journey.live.tick();
            journey.drain();
            journey.reply("今は送迎できません");
            journey.drain();
            journey.pressTwo();
            journey.drain();
            String report = journey.live.finish();
            check(report.contains("無法提供接送") && !PickupConversation.hasCopyableJapanese(report)
                    && journey.fixedPrompts.equals(List.of(FixedPrompt.THANKS)),
                    "Shuttle unavailability was mistaken for an AI refusal");
        }

        try (var journey = new Journey()) {
            journey.initialReadback();
            journey.reply("はい、たぶん……");
            journey.drain();
            check(journey.saved.isEmpty() && journey.live.finish().startsWith("待確認"),
                    "A hesitant answer was saved as agreement");
        }

        for (boolean noise : new boolean[]{false, true}) {
            try (var journey = new Journey()) {
                journey.live.open();
                journey.live.tick();
                journey.drain();
                for (int i = 0; i < 15; i++) {
                    if (noise) journey.live.capture(SPEECH, SPEECH.length);
                    journey.step(950);
                }
                try {
                    journey.step(750);
                    throw new AssertionError("Silence or noise escaped the reply deadline");
                } catch (IOException expected) {
                    check(journey.saved.isEmpty() && journey.prompts.isEmpty(), "No audio produced a pickup plan");
                }
            }
        }
    }

    private static void factsKeepUnmentionedFields() throws Exception {
        String site = "京都駅の八条口の1階です";
        Arrangement first = arrangement(details(Stage.ANSWER, null, site, "details",
                change("kind", site, "pickup", null, null, null),
                change("site", "京都駅", null, null, "京都駅", "京都站"),
                change("exit", "八条口", null, null, "八条口", "八條口"),
                change("floor", "1階", null, 1, null, null)));
        var conflicting = arrangement(details(Stage.ANSWER, null, "西口", "details",
                change("exit", "西口", null, null, "西口", "東口")));
        check(conflicting.place().japanese().equals("西口") && conflicting.place().chinese().equals("西口"),
                "The display contradicted the readback");
        String next = "10分後です";
        Arrangement combined = arrangement(details(Stage.SUPPLEMENT, first, next, "details",
                change("timing", next, "arrival_delay", 10, null, null)));
        check(combined.place().floor() == 1 && combined.place().exitJa().equals("八条口")
                        && combined.timing().equals(new ArrivalDelay(10)),
                "Timing supplement rewrote already stated place");
        record Rejection(String name, Stage stage, String hotel, String reply, JSONObject[] edits) {}
        for (var example : new Rejection[]{
                new Rejection("wrong unit as floor", Stage.SUPPLEMENT, next, "details", new JSONObject[]{
                        change("timing", next, "arrival_delay", 10, null, null),
                        change("floor", next, null, 2, null, null)}),
                new Rejection("arrival delay treated as interval", Stage.SUPPLEMENT, next, "details", new JSONObject[]{
                        change("timing", next, "interval", 10, null, null)}),
                new Rejection("agreement carries override", Stage.CONFIRMATION, "はい、2階です", "confirmed", new JSONObject[]{
                        change("floor", "2階", null, 2, null, null)}),
                new Rejection("invented evidence", Stage.SUPPLEMENT, next, "details", new JSONObject[]{
                        change("floor", "2階", null, 2, null, null)}),
                new Rejection("duplicate field", Stage.SUPPLEMENT, next, "details", new JSONObject[]{
                        change("timing", next, "arrival_delay", 10, null, null),
                        change("timing", next, "arrival_delay", 10, null, null)})
        }) {
            check(details(example.stage(), combined, example.hotel(), example.reply(), example.edits()) == Unclear.INSTANCE,
                    "Accepted " + example.name());
        }

        record Schedule(String utterance, String kind, Integer minutes, String ja, Timing expected, String summary) {}
        for (var example : new Schedule[]{
                new Schedule("20分おきです", "interval", 20, null, new Interval(20), "每 20 分鐘"),
                new Schedule("18時10分です", "clock", null, "18:10", new ClockTime("18:10"), "18:10")
        }) {
            Arrangement result = arrangement(details(Stage.SUPPLEMENT, first, example.utterance(), "details",
                    change("timing", example.utterance(), example.kind(), example.minutes(), example.ja(), null)));
            check(result.timing().equals(example.expected()) && result.chinese().contains(example.summary()), example.kind());
            var wire = OpenAiApi.facts(result);
            check(wire.getString("timing").equals(example.kind()), "Existing facts changed the timing label");
            if (example.expected() instanceof Interval interval) {
                check(wire.getInt("minutes") == interval.minutes() && wire.getString("clock").isEmpty(), "Changed interval format");
            } else {
                check(wire.isNull("minutes") && wire.getString("clock").equals(example.ja()), "Changed clock format");
            }
        }
        var arrival = OpenAiApi.facts(combined);
        check(arrival.getString("timing").equals("arrival_delay") && arrival.getInt("minutes") == 10
                && arrival.getString("clock").isEmpty() && arrival.getInt("floor") == 1, "Changed arrival format");

        String other = "準備ができ次第です";
        Arrangement waiting = arrangement(details(Stage.SUPPLEMENT, first, other, "details",
                change("timing", other, "other", null, null, null)));
        check(!waiting.complete(), "Other timing should wait for its separate action");
        check(arrangement(details(Stage.SUPPLEMENT, waiting, other, "details",
                change("action", other, null, null, "準備ができ次第", "準備好就出發"))).chinese().contains("準備好就出發"),
                "Other timing lost its action");

        String clear = "1階は取り消しです";
        Arrangement cleared = arrangement(details(Stage.SUPPLEMENT, combined, clear, "details",
                change("floor", clear, null, null, null, null).put("op", "clear")));
        check(cleared.place().floor() == null && cleared.place().exitJa().equals("八条口"), "Clearing the floor changed the exit");

        String callback = "駅に着いたら電話してください";
        Arrangement changed = arrangement(details(Stage.SUPPLEMENT, combined, callback, "details",
                change("kind", callback, "callback", null, null, null),
                change("action", callback, null, null, "駅に着いたら電話してください", "到站後再來電")));
        check(changed.timing() == UnspecifiedTime.UNKNOWN && changed.chinese().contains("到站後再來電"),
                "Kind change retained the obsolete pickup time");
    }

    private static Arrangement arrangement(Assessment assessment) {
        if (assessment instanceof Details details) return details.arrangement();
        throw new AssertionError("Expected stated facts, got " + assessment);
    }

    private static JSONObject change(String field, String evidence, String value, Integer number, String ja, String zh) throws Exception {
        return new JSONObject().put("field", field).put("op", "set").put("evidence", evidence)
                .put("value", value == null ? JSONObject.NULL : value).put("number", number == null ? JSONObject.NULL : number)
                .put("ja", ja == null ? JSONObject.NULL : ja).put("zh", zh == null ? JSONObject.NULL : zh);
    }

    private static Assessment details(Stage stage, Arrangement prior, String hotel, String reply, JSONObject... edits)
            throws Exception {
        return PickupFacts.assess(new JSONObject().put("reply", reply).put("changes", new JSONArray(List.of(edits))),
                testReply(stage, prior, hotel), s -> s);
    }

    private static ReplyWindow.Reply testReply(Stage stage, Arrangement prior, String words) {
        var purpose = stage == Stage.CONFIRMATION ? QuestionPurpose.ARRANGEMENT : QuestionPurpose.PICKUP;
        return observedReply(new ReplyWindow.Turn(new Question(purpose, ""), stage, prior), words, stage == Stage.CONFIRMATION);
    }
    private static ReplyWindow.Reply observedReply(ReplyWindow.Turn turn, String words, boolean complete) {
        var window = new ReplyWindow();
        Object transport = new Object();
        window.open(transport, turn, 0);
        window.speech(0);
        window.caption(transport, words, 0);
        window.endInput();
        return complete ? window.completed(transport, ReplyWindow.InputCompletion.TRANSCRIPT_COMPLETE)
                : window.observed(transport);
    }


    private static final class Journey implements OpenAiLive.Turns, AutoCloseable {
        final AtomicLong now = new AtomicLong();
        final List<String> saved = new ArrayList<>();
        final List<String> prompts = new ArrayList<>();
        final List<FixedPrompt> fixedPrompts = new ArrayList<>();
        final List<Session> sessions = new ArrayList<>();
        final CountDownLatch thanks = new CountDownLatch(1);
        final OpenAiLive live;
        boolean failThanks;
        boolean allowActionReadback;
        int confirmationAssessments;
        final CountDownLatch assessing = new CountDownLatch(1);
        CountDownLatch releaseAssessment;

        Journey() throws Exception { this(null); }

        Journey(OpenAiLive.ResultSink sink) throws Exception {
            live = new OpenAiLive(this, SPEECH, "5284", sink == null ? saved::add : sink, now::get);
        }

        void initialReadback() throws Exception {
            live.open();
            live.tick();
            drain();
            reply(FIRST);
            waitPrompt(1);
            drain();
        }

        void pressTwo() throws Exception {
            live.capture(QUIET, QUIET.length);
            for (int frame = 0; frame < 4; frame++) live.capture(TWO, TWO.length);
        }

        void checkPendingWithJapanese() throws Exception {
            String result = live.finish();
            check(saved.isEmpty() && result.startsWith("待確認") && hasCopyableJapanese(result), result);
        }

        synchronized Session current() { return sessions.get(sessions.size() - 1); }

        void reply(String words) throws Exception {
            live.capture(SPEECH, SPEECH.length);
            current().caption(words);
            step(words.equals(YES) ? 6_100 : 2_500);
        }

        void step(long ms) throws Exception {
            now.addAndGet(TimeUnit.MILLISECONDS.toNanos(ms));
            live.tick();
        }

        void waitPrompt(int count) throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (System.nanoTime() < deadline) {
                live.tick();
                synchronized (prompts) {
                    if (prompts.size() >= count) return;
                    prompts.wait(10);
                }
            }
            throw new AssertionError("No prompt was rendered");
        }

        boolean waitThanks() throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (thanks.getCount() > 0 && System.nanoTime() < deadline) {
                live.tick();
                thanks.await(10, TimeUnit.MILLISECONDS);
            }
            return thanks.getCount() == 0;
        }

        void drain() throws Exception { drainFirstFrame(); }

        byte[] drainFirstFrame() throws Exception {
            byte[] first = takePlayback();
            live.playbackDrained();
            return first;
        }

        byte[] takePlayback() throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            byte[] first;
            while ((first = live.playback()) == null && System.nanoTime() < deadline) {
                live.tick();
                Thread.sleep(1);
            }
            check(first != null, "Prompt never entered local playback");
            while (live.playback() != null) { }
            return first;
        }

        @Override public synchronized Session microphone(OpenAiLive.Captions captions) {
            Session session = new Session(captions);
            sessions.add(session);
            return session;
        }

        @Override public Assessment assess(ReplyWindow.Reply observed) throws Exception {
            var stage = observed.turn().stage();
            var candidate = observed.turn().arrangement();
            String words = observed.transcript().strip();
            if (stage == Stage.CONFIRMATION) confirmationAssessments++;
            if (releaseAssessment != null) {
                assessing.countDown();
                if (!releaseAssessment.await(2, TimeUnit.SECONDS)) throw new IOException("Offline classifier timed out");
            }
            if (words.contains("にかい")) {
                var payload = new JSONObject().put("reply", "correction")
                        .put("changes", new JSONArray().put(change("floor", "にかい", null, 2, null, null)));
                return PickupFacts.assess(payload, observed, s -> s);
            }
            if (words.equals("はい、その通りです。")) {
                JSONObject assent = new JSONObject().put("reply", "confirmed")
                        .put("changes", new JSONArray()).put("reply_evidence", words);
                return PickupFacts.assess(assent, observed, s -> s);
            }
            String intent = switch (words) {
                case "もしもし、音が途切れて聞こえません。もう一度お願いします。", "すみません、まだ聞こえません。"
                        -> "repeat_pickup_question";
                case "予約番号をもう一度お願いします。", "番号が聞き取れません。" -> "repeat_booking_number";
                case "…ちょっと…" -> "ask_hotel_to_repeat";
                case "AIとはお話しできません。", "AIには対応できません。" -> "ai_declined";
                case "ご本人に代わっていただけますか。", "ご本人からかけ直してください。" -> "human_requested";
                default -> null;
            };
            if (intent != null) return PickupFacts.assess(new JSONObject().put("reply", intent)
                    .put("reply_evidence", words).put("changes", new JSONArray()), observed, s -> s);
            if (words.equals("今は送迎できません")) return details(stage, candidate, words, "details",
                    change("kind", words, "no_pickup", null, null, null));
            if (words.equals(ARRANGEMENT_WITH_ACTION)) return details(stage, candidate, words, "details",
                    change("kind", "送迎車", "pickup", null, null, null),
                    change("site", "京都駅", null, null, "京都駅", "京都站"),
                    change("exit", "八条口", null, null, "八条口", "八條口"),
                    change("floor", "2階", null, 2, null, null),
                    change("timing", "10分後", "arrival_delay", 10, null, null),
                    change("action", FRONT_DESK, null, null, FRONT_DESK, "請先到櫃台報到"));
            if (words.equals(FIRST)) return details(stage, candidate, words, "details",
                    change("kind", words, "pickup", null, null, null),
                    change("site", "京都駅", null, null, "京都駅", "京都站"),
                    change("exit", "八条口", null, null, "八条口", "八條口"),
                    change("floor", "1階", null, 1, null, null),
                    change("timing", "10分後", "arrival_delay", 10, null, null));
            if (words.equals(AVAILABLE)) return details(stage, candidate, words, "details",
                    change("kind", words, "pickup", null, null, null));
            if (words.equals(ONLY_TIME)) return details(stage, candidate, words, "details",
                    change("kind", words, "pickup", null, null, null),
                    change("timing", "10分後", "arrival_delay", 10, null, null));
            if (words.equals(ONLY_PLACE)) return details(stage, candidate, words, "details",
                    change("kind", words, "pickup", null, null, null),
                    change("exit", words, null, null, "西口", "西口"));
            if (words.equals(CORRECT) || words.equals("はい、でも二階です")
                    || words.equals("はい。でも、2階です。"))
                return details(stage, candidate, words, "correction",
                        change("floor", words, null, 2, null, null));
            return details(stage, candidate, words, words.equals(YES) ? "confirmed" : "unclear");
        }

        @Override public boolean permitsAdditionalActionReadback() { return allowActionReadback; }

        boolean completeReadback = true;
        @Override public boolean providesCompleteReadback() { return completeReadback; }
        @Override public byte[] readback(String line) {
            synchronized (prompts) {
                prompts.add(line);
                prompts.notifyAll();
            }
            return SPEECH;
        }

        @Override public byte[] fixed(FixedPrompt prompt) throws IOException {
            fixedPrompts.add(prompt);
            if (prompt == FixedPrompt.THANKS) {
                thanks.countDown();
                if (failThanks) throw new IOException("Simulated playback failure");
            }
            return prompt == FixedPrompt.TIME ? new byte[]{0, 48} : new byte[]{0, 32};
        }

        @Override public void close() throws IOException { live.close(); }
    }

    private static final class Session implements OpenAiLive.InputSession {
        final OpenAiLive.Captions captions;
        boolean open;
        int uploads;
        String flush;
        boolean proven = true;
        boolean failFinish;
        final CountDownLatch sealing = new CountDownLatch(1);
        CountDownLatch releaseFinish;

        Session(OpenAiLive.Captions captions) { this.captions = captions; }
        void caption(String text) throws IOException { captions.receive(this, text); }
        @Override public void connect() { open = true; }
        @Override public boolean ready() { return open; }
        @Override public void append(byte[] pcm, int length) { uploads++; }
        @Override public ReplyWindow.InputCompletion finish(long timeoutNanos) throws IOException, InterruptedException {
            sealing.countDown();
            if (releaseFinish != null && !releaseFinish.await(timeoutNanos, TimeUnit.NANOSECONDS))
                throw new IOException("Offline transport timed out");
            if (failFinish) throw new IOException("Offline transport failed before the tail arrived");
            if (flush != null) caption(flush);
            return proven ? ReplyWindow.InputCompletion.TRANSCRIPT_COMPLETE : ReplyWindow.InputCompletion.CONNECTION_CLOSED;
        }
        @Override public void shutdown() { open = false; }
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }
}
