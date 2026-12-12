package dev.pixelprobe.mobile;

/** Private, immutable form snapshot taken when the traveler taps the arrival button. */
record Stay(ArrivalRoute route, String guest, GuestRomaji romaji, String number, int people, int bags) implements SavedStay {
    Stay {
        if (route == null || guest.isBlank() || romaji == null || PickupConversation.bookingNumberLine(number).isEmpty()
                || people < 1 || people > 99 || bags < 0 || bags > 99)
            throw new IllegalArgumentException("Incomplete stay");
    }
    @Override public String toString() { return route.hotel() + " · " + number.substring(Math.max(0, number.length()-4)) + " · " + route.stop(); }
    String opening() {
        return "宿泊者に代わって送迎のお願いでお電話しているAIアシスタントです。予約名はローマ字で" + romaji.text() + "です。"
                + PickupConversation.bookingNumberLine(number) + people + "名で、"
                + (bags == 0 ? "荷物はありません。" : "荷物は" + bags + "個です。")
                + route.stop() + "に到着しました。お迎えをお願いできますか。";
    }

}
