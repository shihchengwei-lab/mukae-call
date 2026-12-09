package dev.pixelprobe.mobile;

final class ArrivalSimulation {
    interface Clock { void after(long millis, Runnable action); }

    static void simulateDial(PickupCallFlow flow, String run, Clock clock) {
        clock.after(300, () -> flow.ringing(run));
        clock.after(2000, () -> flow.connected(run));
    }

    static String report(ArrivalRoute route) {
        var conversation = new PickupConversation("", route.place());
        var dispatch = new PickupConversation.Arrangement(
                new PickupConversation.Place("", "", null, null, "", ""), PickupConversation.Kind.PICKUP,
                PickupConversation.UnspecifiedTime.UNKNOWN, "", "");
        conversation.advance(new PickupConversation.Details(dispatch));
        int version = conversation.readbackVersion();
        conversation.readbackPlayed(version);
        conversation.pressTwo(version);
        return conversation.result();
    }
}
