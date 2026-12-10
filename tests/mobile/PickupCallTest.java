package dev.pixelprobe.mobile;

import dev.pixelprobe.ProbeSession;
import java.util.ArrayDeque;

public final class PickupCallTest {
    private static final ArrivalRoute ROUTE = new ArrivalRoute("test", "Test", "+81100000001", "テスト駅前");

    public static void main(String[] args) throws Exception {
        simulation();
        shuffledCarrierEvents();
        cancelledBeforeConnection();
        unobservedDialCannotStartAgent();
        startupTimeoutWithoutPcm();
        answersInParts();
        fixedPromptSelection();
        System.out.println("Pickup simulation, call order, and playback passed.");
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

    private static void shuffledCarrierEvents() {
        for (int seed = 0; seed < 512; seed++) {
            var random = new java.util.Random(seed);
            var phone = new FakePhone();
            phone.flow.start(ROUTE.phone());
            boolean terminal = false, connected = false;
            for (int step = 0; step < 24; step++) {
                boolean matching = random.nextBoolean();
                String id = matching ? "haneda" : "old-call";
                switch (random.nextInt(6)) {
                    case 0 -> phone.flow.start(ROUTE.phone());
                    case 1 -> phone.flow.ringing(id);
                    case 2 -> {
                        phone.flow.connected(id);
                        if (matching && !terminal) connected = true;
                    }
                    case 3 -> {
                        phone.flow.ended(id);
                        if (matching) terminal = true;
                    }
                    case 4 -> {
                        phone.flow.expireConnectionWait();
                        if (!connected) terminal = true;
                    }
                    default -> {
                        phone.flow.unobserved(id, "pending");
                        if (matching && !connected) terminal = true;
                    }
                }
                check(phone.dials == 1 && phone.agentStarts == (connected ? 1 : 0)
                                && phone.stops == (connected && terminal ? 1 : 0),
                        "Carrier event ordering seed=" + seed + " step=" + step);
            }
        }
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
        var place = new PickupConversation.Place("長野駅", null, null, "西口", "");
        var nowhere = new PickupConversation.Place("", null, null, "", "");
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
        var place = new PickupConversation.Place("長野駅", null, null, "西口", "");
        var none = new PickupConversation.Place("", null, null, "", "");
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

}
