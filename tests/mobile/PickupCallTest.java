package dev.pixelprobe.mobile;

import java.util.ArrayDeque;

public final class PickupCallTest {
    private static final ArrivalRoute ROUTE = new ArrivalRoute("test", "Test", "+81100000001", "テスト駅前");

    public static void main(String[] args) throws Exception {
        simulation();
        shuffledCarrierEvents();
        cancelledBeforeConnection();
        unobservedDialCannotStartAgent();
        startupTimeoutWithoutPcm();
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
        var playback = new LivePlayback();
        playback.start(0);
        playback.queue(new byte[320]);
        for (boolean ready : new boolean[]{false, true}) {
            try {
                playback.tick(12_000_000_000L, ready);
                throw new AssertionError("Session survived its startup deadline");
            } catch (java.io.IOException expected) { }
        }
        check(playback.next() == null, "Timed out session played audio");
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

}
