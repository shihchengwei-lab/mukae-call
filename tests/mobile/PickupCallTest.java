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
        transitionTable();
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
        check(phone.flow.state() instanceof PickupCallFlow.State.Ringing && phone.agentStarts == 0,
                "the Agent must remain silent while ringing");
        // The next event comes from the phone, with no Activity or UI action.
        phone.clock.remove().run();
        phone.flow.connected("haneda");
        check(phone.agentStarts == 1, "the matching connection must start the Agent exactly once");
        phone.clock.remove().run();
        check(phone.flow.state() instanceof PickupCallFlow.State.Ended.AfterAgent && phone.stops == 1, "call did not finish");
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
        check(phone.flow.state() instanceof PickupCallFlow.State.Unobserved && phone.summary.equals(unknown),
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

    // Every reachable state against every event, for the matching attempt and for another attempt.
    private static final String[] PATHS = {"", "s", "sr", "sc", "srx", "su", "sre", "sce", "sxe"};
    private static final String[] REACHED = {"Ready", "Dialing", "Ringing", "Connected", "ConnectionTimeout",
            "Unobserved", "NoConnection", "AfterAgent", "TimedOut"};
    private static final String EVENTS = "srcuxe";

    private static void transitionTable() {
        String[][] expected = {
                // start, ringing, connected, unobserved, expire, ended
                {"Dialing:status,dial", "Ready", "Ready", "Ready", "Ready", "Ready"},
                {"Dialing", "Ringing:status", "Connected:status,startAgent", "Unobserved:status,result",
                        "ConnectionTimeout", "NoConnection:status,result"},
                {"Ringing", "Ringing", "Connected:status,startAgent", "Unobserved:status,result",
                        "ConnectionTimeout", "NoConnection:status,result"},
                {"Connected", "Connected", "Connected", "Connected", "Connected", "AfterAgent:status,stopAgent"},
                {"ConnectionTimeout", "ConnectionTimeout", "ConnectionTimeout", "ConnectionTimeout",
                        "ConnectionTimeout", "TimedOut:status,result"},
                {"Unobserved", "Unobserved", "Unobserved", "Unobserved", "Unobserved", "Unobserved"},
                {"NoConnection", "NoConnection", "NoConnection", "NoConnection", "NoConnection", "NoConnection"},
                {"AfterAgent", "AfterAgent", "AfterAgent", "AfterAgent", "AfterAgent", "AfterAgent"},
                {"TimedOut", "TimedOut", "TimedOut", "TimedOut", "TimedOut", "TimedOut"},
        };
        for (int row = 0; row < PATHS.length; row++) {
            for (int column = 0; column < EVENTS.length(); column++) {
                char event = EVENTS.charAt(column);
                for (boolean matching : new boolean[]{true, false}) {
                    var port = new RecordingPort();
                    for (char step : PATHS[row].toCharArray()) port.apply(step, "haneda");
                    String before = port.name();
                    check(before.equals(REACHED[row]), "path " + PATHS[row] + " reached " + before);
                    port.effects.clear();
                    boolean expired = port.apply(event, matching ? "haneda" : "old-call");
                    // expireConnectionWait carries no attempt id, so it applies either way.
                    String want = matching || event == 'x' || event == 's' ? expected[row][column] : before;
                    String got = port.name() + (port.effects.isEmpty() ? "" : ":" + String.join(",", port.effects));
                    check(got.equals(want), "state " + before + " event " + event + " matching=" + matching
                            + " gave " + got + ", expected " + want);
                    if (event == 'x') check(expired == !port.name().equals(before),
                            "expireConnectionWait reported the wrong result from " + before);
                }
            }
        }
        var timedOut = new RecordingPort();
        for (char step : "sxe".toCharArray()) timedOut.apply(step, "haneda");
        check(timedOut.summary.equals(PickupConversation.PendingReason.CONNECTION_TIMEOUT.report()),
                "A timed-out call reported the wrong reason");
        var dropped = new RecordingPort();
        for (char step : "sre".toCharArray()) dropped.apply(step, "haneda");
        check(dropped.summary.equals(PickupConversation.PendingReason.NO_CONNECTION.report()),
                "An unanswered call reported the wrong reason");
        var unobserved = new RecordingPort();
        for (char step : "su".toCharArray()) unobserved.apply(step, "haneda");
        check(((PickupCallFlow.State.Unobserved) unobserved.flow.state()).getPending().equals("pending"),
                "An unobserved call lost its pending report");
    }

    private static final class RecordingPort implements PickupCallFlow.Port {
        final PickupCallFlow flow = new PickupCallFlow("haneda", this);
        final java.util.List<String> effects = new java.util.ArrayList<>();
        String summary = "";

        boolean apply(char event, String attempt) {
            switch (event) {
                case 's' -> flow.start(ROUTE.phone());
                case 'r' -> flow.ringing(attempt);
                case 'c' -> flow.connected(attempt);
                case 'u' -> flow.unobserved(attempt, "pending");
                case 'x' -> { return flow.expireConnectionWait(); }
                case 'e' -> flow.ended(attempt);
                default -> throw new IllegalArgumentException(String.valueOf(event));
            }
            return false;
        }

        String name() { return flow.state().getClass().getSimpleName(); }

        @Override public void dial(String id, String number) { effects.add("dial"); }
        @Override public void startAgent(String id) { effects.add("startAgent"); }
        @Override public void stopAgent(String id) { effects.add("stopAgent"); }
        @Override public void status(String text) { effects.add("status"); }
        @Override public void result(String text) { effects.add("result"); summary = text; }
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
