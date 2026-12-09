package dev.pixelprobe.mobile;

import dev.pixelprobe.ProbeSession;
import dev.pixelprobe.PostPlaybackHarness;
import java.util.ArrayDeque;

public final class PickupCallTest {
    private static final ArrivalRoute ROUTE = new ArrivalRoute("test", "Test", "+81100000001", "テスト駅前");

    public static void main(String[] args) throws Exception {
        simulation();
        cancelledBeforeConnection();
        unobservedDialCannotStartAgent();
        consentBeforeCloudAudio();
        delayedAndCrossingKeyCannotGrant();
        unknownCaptureTimeCannotGrant();
        slowModelQueueAndFirstReply();
        startupTimeoutWithoutPcm();
        answersInParts();
        fixedPromptSelection();
        System.out.println("Pickup simulation, call order, and remote consent passed.");
    }

    private static void simulation() {
        var phone = new FakePhone();
        phone.flow.start(ROUTE.phone());
        phone.flow.start(ROUTE.phone());
        check(phone.dials == 1, "one tap must not dial twice");
        phone.flow.connected("unrelated call");
        check(phone.agentStarts == 0, "a different call must not start the Agent");
        phone.clock.remove().run();
        check(phone.flow.state() == PickupCallFlow.State.RINGING && phone.agentStarts == 0,
                "the Agent must remain silent while ringing");
        // The next event comes from the phone, with no Activity or UI action.
        phone.clock.remove().run();
        phone.flow.connected("haneda");
        check(phone.agentStarts == 1, "the matching connection must start the Agent exactly once");
        phone.clock.remove().run();
        check(phone.flow.state() == PickupCallFlow.State.ENDED && phone.stops == 1, "call did not finish");
        check(phone.summary.contains(ROUTE.stop())
                && phone.summary.contains("未告知等候時間"), "wrong Chinese report");
    }

    private static void cancelledBeforeConnection() {
        var phone = new FakePhone();
        phone.flow.start(ROUTE.phone());
        phone.clock.remove().run();
        phone.flow.ended("haneda");
        phone.clock.remove().run();
        check(phone.agentStarts == 0 && phone.summary.equals(PickupConversation.PendingReason.NO_CONNECTION.report()),
                "a late connection must not revive a finished attempt");
    }

    private static void unobservedDialCannotStartAgent() {
        var phone = new FakePhone();
        phone.flow.start(ROUTE.phone());
        phone.flow.connected("different call with the same number");
        String unknown = "待確認：無法確認撥號結果，請查看電話畫面。";
        phone.flow.unobserved("haneda", unknown);
        phone.flow.connected("haneda");
        phone.flow.ended("haneda");
        check(phone.dials == 1 && phone.agentStarts == 0 && phone.stops == 0,
                "An unobserved or late call gained authority");
        check(phone.flow.state() == PickupCallFlow.State.UNOBSERVED && phone.summary.equals(unknown),
                "An unknown call was treated as disconnected");
    }

    private static void consentBeforeCloudAudio() throws Exception {
        var agent = new FakeAudio();
        var consent = new ConsentAudio(new byte[320], agent);
        consent.open();
        byte[] one = tone(697, 1209);
        byte[] two = tone(697, 1336);
        for (int frame = 0; frame < 5; frame++) consent.capture(one, one.length);
        check(agent.opens == 0, "audio before the disclosure must not open a cloud connection");
        check(consent.playback().length == 320 && consent.playback() == null, "disclosure missing");
        for (int frame = 0; frame < 4; frame++) consent.capture(one, one.length);
        check(agent.opens == 0, "queued notice is not the same as played notice");
        consent.playbackDrained();
        for (int frame = 0; frame < 5; frame++) consent.capture(two, two.length);
        check(agent.opens == 0 && agent.captures == 0, "another keypad tone must not authorize audio");
        consent.capture(new byte[320], 320);
        consent.capture(one, 160);
        consent.capture(java.util.Arrays.copyOfRange(one, 160, 320), 160);
        for (int frame = 0; frame < 3; frame++) consent.capture(one, one.length);
        check(consent.granted() && agent.opens == 1 && agent.captures == 0,
                "the opt-in tone must authorize once and stay local");
        consent.capture(one, one.length);
        check(agent.captures == 0, "consent key tail must stay local");
        consent.discardedCapture(new byte[320], 320);
        consent.capture(two, two.length);
        check(agent.captures == 1 && consent.playback() == agent.opening, "Agent did not receive the accepted call");
    }

    private static void delayedAndCrossingKeyCannotGrant() throws Exception {
        var agent = new FakeAudio();
        var consent = new ConsentAudio(new byte[320], agent);
        var bridge = new PostPlaybackHarness();
        byte[] tone = tone(697, 1209);
        byte[] quiet = new byte[320];
        consent.open();
        check(consent.playback() != null, "Missing notice");
        // Recorder positions advance in samples. The loop reads several frames that existed at drain time.
        bridge.drained(100_000_000L);
        consent.playbackDrained();
        bridge.timestamp(880, 110_000_000L, 140_000_000L);
        for (int i = 0; i < 5; i++) bridge.deliver(consent, tone);
        check(agent.opens == 0, "Old DTMF read after drain authorized audio");
        bridge.deliver(consent, tone); // crosses the first safe position
        for (int i = 0; i < 4; i++) bridge.deliver(consent, tone);
        check(agent.opens == 0, "Key held across the boundary became a new press");
        bridge.deliver(consent, quiet);
        for (int i = 0; i < 4; i++) bridge.deliver(consent, tone);
        check(consent.granted() && agent.opens == 1 && agent.captures == 0, "New backed-by-timestamp key failed");
        bridge.deliver(consent, tone);
        check(agent.captures == 0, "Key tail was forwarded");
        // The same capture boundary is also applied to the opening and each readback.
        bridge.playing();
        bridge.drained(400_000_000L);
        bridge.deliver(consent, quiet);
        int cursor = 17 * 160; // includes all 17 previous read frames
        bridge.timestamp(cursor, 410_000_000L, 440_000_000L);
        check(agent.captures == 0, "Overlapping audio escaped the playback boundary");
        bridge.deliver(consent, new byte[]{42, 0});
        check(agent.captures == 1, "The first eligible post-playback reply was lost");
    }

    private static void unknownCaptureTimeCannotGrant() throws Exception {
        var agent = new FakeAudio();
        var consent = new ConsentAudio(new byte[320], agent);
        var bridge = new PostPlaybackHarness();
        consent.open();
        consent.playback();
        bridge.drained(100_000_000L);
        consent.playbackDrained();
        bridge.deliver(consent, new byte[320]);
        byte[] key = tone(697, 1209);
        for (int frame = 0; frame < 4; frame++) bridge.deliver(consent, key);
        check(agent.opens == 0 && agent.captures == 0, "Missing recorder proof permitted a key");
    }

    private static void slowModelQueueAndFirstReply() throws Exception {
        var model = new SimulatedVoice();
        var consent = new ConsentAudio(new byte[320], model, () -> model.now);
        consent.open();
        check(consent.playback() != null && consent.playback() == null, "notice not queued");
        consent.playbackDrained();
        byte[] one = tone(697, 1209);
        consent.capture(new byte[320], 320);
        for (int frame = 0; frame < 4; frame++) consent.capture(one, one.length);
        check(consent.granted() && model.connections == 1, "consent did not connect exactly once");
        model.now = 1_400_000_000L;
        consent.tick();
        check(consent.playback() == null, "spoke before the delayed model was ready");
        consent.capture(one, one.length);
        check(model.playback.capture(false) == LivePlayback.Capture.NONE && model.uploads == 0,
                "uploaded while waiting for readiness");
        model.now = 1_500_000_000L;
        model.ready = true;
        consent.tick();
        check(consent.playback() != null && consent.playback() == null, "opening did not become available");
        consent.capture(one, one.length);
        check(model.uploads == 0, "captured before Android finished playing the opening");
        consent.discardedCapture(new byte[320], 320);
        consent.playbackDrained();
        model.now += 40_000_000L;
        byte[] firstReply = new byte[]{42, 0};
        consent.capture(firstReply, firstReply.length);
        check(model.uploads == 1 && model.lastFirstByte == 42, "missed the first reply after playback");
    }

    private static void startupTimeoutWithoutPcm() throws Exception {
        var voice = new SimulatedVoice();
        voice.open();
        voice.now = 12_000_000_000L;
        try {
            voice.tick();
            throw new AssertionError("A quiet line skipped the startup deadline");
        } catch (java.io.IOException expected) { }
        voice.ready = true;
        try {
            voice.tick();
            throw new AssertionError("Late readiness revived a timed out session");
        } catch (java.io.IOException expected) { }
        check(voice.playback() == null && voice.uploads == 0, "timed out session spoke or uploaded");
    }

    private static void answersInParts() {
        var place = new PickupConversation.Place("長野駅", "長野站", null, null, "西口", "西口");
        var nowhere = new PickupConversation.Place("", "", null, null, "", "");
        var pickup = PickupConversation.Kind.PICKUP;
        var callback = PickupConversation.Kind.CALLBACK;
        var unknown = PickupConversation.UnspecifiedTime.UNKNOWN;
        var eta = new PickupConversation.ArrivalDelay(10);
        var available = stated(new PickupConversation.Arrangement(nowhere, pickup, unknown, "", ""));
        var westOnly = stated(new PickupConversation.Arrangement(place, pickup, unknown, "", ""));
        var complete = stated(new PickupConversation.Arrangement(place, pickup, eta, "", ""));

        var conversation = new PickupConversation();
        check(conversation.advance(available) == FixedPrompt.PLACE_AND_TIME, "missing facts must be asked together");
        check(conversation.advance(complete) instanceof PickupConversation.Readback readback
                && readback.line().contains("10分後"), "did not read back combined facts");
        conversation.readbackPlayed(conversation.readbackVersion());
        conversation.pressTwo(conversation.readbackVersion());
        check(conversation.result().contains("西口") && conversation.result().contains("10 分鐘後抵達"), "wrong confirmed report");

        var incomplete = new PickupConversation();
        incomplete.advance(available);
        check(incomplete.advance(westOnly) == FixedPrompt.THANKS
                && incomplete.pressTwo(incomplete.readbackVersion()) == PickupConversation.Silence.INSTANCE && incomplete.result().startsWith("待確認"),
                "issued a second supplement or confirmed incomplete facts");

        var callAgain = new PickupConversation();
        var unspecifiedTime = stated(new PickupConversation.Arrangement(nowhere, callback, unknown, "", ""));
        check(callAgain.advance(unspecifiedTime) == FixedPrompt.CALLBACK, "asked for ETA instead of callback condition");
        callAgain.advance(stated(new PickupConversation.Arrangement(nowhere, callback, unknown,
                "駅に着いたら、もう一度電話してください", "到站後再來電")));
        callAgain.readbackPlayed(callAgain.readbackVersion());
        callAgain.pressTwo(callAgain.readbackVersion());
        check(callAgain.result().contains("到站後再來電") && !callAgain.result().contains("抵達。"), "wrong callback report");

        var timetable = new PickupConversation();
        timetable.advance(stated(new PickupConversation.Arrangement(place, pickup, new PickupConversation.Interval(10), "", "")));
        timetable.readbackPlayed(timetable.readbackVersion());
        timetable.pressTwo(timetable.readbackVersion());
        check(timetable.result().contains("每 10 分鐘一班"), "interval rendered as ETA");

        var unavailable = new PickupConversation();
        unavailable.advance(stated(new PickupConversation.Arrangement(nowhere, PickupConversation.Kind.NO_PICKUP,
                unknown, "", "")));
        unavailable.readbackPlayed(unavailable.readbackVersion());
        unavailable.pressTwo(unavailable.readbackVersion());
        check(unavailable.result().contains("無法提供接送"), "no pickup was lost");
    }

    private static void fixedPromptSelection() {
        var place = new PickupConversation.Place("長野駅", "長野站", null, null, "西口", "西口");
        var none = new PickupConversation.Place("", "", null, null, "", "");
        var pickup = PickupConversation.Kind.PICKUP;
        var unknown = PickupConversation.UnspecifiedTime.UNKNOWN;
        var eta = new PickupConversation.ArrivalDelay(10);
        record MissingFacts(PickupConversation.Arrangement facts, FixedPrompt expected) {}
        for (var row : new MissingFacts[]{
                new MissingFacts(new PickupConversation.Arrangement(none, pickup, unknown, "", ""), FixedPrompt.PLACE_AND_TIME),
                new MissingFacts(new PickupConversation.Arrangement(none, pickup, eta, "", ""), FixedPrompt.PLACE),
                new MissingFacts(new PickupConversation.Arrangement(place, pickup, unknown, "", ""), FixedPrompt.TIME),
                new MissingFacts(new PickupConversation.Arrangement(none, PickupConversation.Kind.CALLBACK,
                        unknown, "", ""), FixedPrompt.CALLBACK),
                new MissingFacts(new PickupConversation.Arrangement(none, PickupConversation.Kind.UNKNOWN,
                        unknown, "", ""), FixedPrompt.PICKUP_DETAILS)
        }) {
            check(row.facts().question() == row.expected(), "wrong question selected for " + row.facts());
        }
    }

    private static PickupConversation.Assessment stated(PickupConversation.Arrangement plan) {
        return new PickupConversation.Details(plan);
    }

    private static byte[] tone(int low, int high) {
        byte[] bytes = new byte[320];
        for (int i = 0; i < 160; i++) {
            int pcm = (int) (3000 * (Math.sin(2 * Math.PI * i * low / 8000)
                    + Math.sin(2 * Math.PI * i * high / 8000)));
            bytes[2 * i] = (byte) pcm;
            bytes[2 * i + 1] = (byte) (pcm >> 8);
        }
        return bytes;
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    private static final class FakePhone implements PickupCallFlow.Port {
        final ArrayDeque<Runnable> clock = new ArrayDeque<>();
        final PickupCallFlow flow = new PickupCallFlow("haneda", this);
        int dials, agentStarts, stops;
        String summary;

        @Override public void dial(String id, String number) {
            check(number.equals(ROUTE.phone()), "wrong prefilling");
            dials++;
            ArrivalSimulation.simulateDial(flow, id, (millis, action) -> clock.add(action));
        }
        @Override public void startAgent(String id) {
            agentStarts++;
            clock.add(() -> {
                result(ArrivalSimulation.report(ROUTE));
                flow.ended(id);
            });
        }
        @Override public void stopAgent(String id) { stops++; }
        @Override public void status(String text) {}
        @Override public void result(String text) { summary = text; }
    }

    private static final class SimulatedVoice implements ProbeSession.LiveAudio {
        private final LivePlayback playback = new LivePlayback();
        long now;
        boolean ready;
        int connections, uploads, lastFirstByte;

        SimulatedVoice() throws Exception { playback.queue(new byte[320]); }
        @Override public void open() { playback.start(now); connections++; }
        @Override public void tick() throws Exception { playback.tick(now, ready); }
        @Override public byte[] playback() { return playback.next(); }
        @Override public void playbackDrained() { playback.playedOut(); }
        @Override public void capture(byte[] pcm, int length) {
            if (playback.capture(false) == LivePlayback.Capture.REPLY) {
                uploads++;
                lastFirstByte = pcm[0];
            }
        }
    }

    private static final class FakeAudio implements ProbeSession.LiveAudio {
        int opens, captures;
        final byte[] opening = new byte[320];
        @Override public void open() { opens++; }
        @Override public void capture(byte[] pcm, int length) { captures++; }
        @Override public byte[] playback() { return opening; }
    }
}
