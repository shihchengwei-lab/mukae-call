package dev.pixelprobe.mobile;

/** Fake phone and hotel. Its only output is lifecycle events and a synthetic report. */
final class HanedaSimulation {
    static final String HOTEL = "空港そよ風ホテル（虛構）";
    static final String PHONE = "+810000000000";
    static final String LOCATION = "羽田空港第3ターミナル";

    interface Clock { void after(long millis, Runnable action); }

    static boolean usesFixture(String hotel, String phone, String location) {
        return HOTEL.equals(hotel) && PHONE.equals(phone) && LOCATION.equals(location);
    }

    static void dial(PickupCallFlow flow, String id, Clock clock) {
        clock.after(300, () -> flow.ringing(id));
        clock.after(2000, () -> flow.connected(id));
    }

    static String report() {
        var place = new PickupConversation.Place("羽田空港", "羽田機場", 3, 1,
                "団体バス乗り場", "團體巴士乘車處");
        var plan = new PickupConversation.Arrangement(place, PickupConversation.Kind.PICKUP, new PickupConversation.ArrivalDelay(10), "", "");
        var conversation = new PickupConversation();
        conversation.advance(new PickupConversation.Details(plan));
        conversation.readbackPlayed(conversation.readbackVersion());
        conversation.pressTwo(conversation.readbackVersion());
        return conversation.result();
    }
}
