package dev.pixelprobe.mobile;

final class ArrivalSimulation {
    interface Clock { void after(long millis, Runnable action); }

    static void simulateDial(PickupCallFlow flow, String run, Clock clock) {
        clock.after(300, () -> flow.ringing(run));
        clock.after(2000, () -> flow.connected(run));
    }

    static String report(ArrivalRoute route) {
        return "最後確認安排：旅館已答應接送，未告知等候時間。\n集合地點：" + route.stop()
                + "\n旅客下一步：請在" + route.stop() + "等候接送車。";
    }
}
