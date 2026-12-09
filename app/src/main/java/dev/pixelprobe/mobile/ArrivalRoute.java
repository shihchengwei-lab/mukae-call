package dev.pixelprobe.mobile;

record ArrivalRoute(String id, String hotel, String phone, String stop) {
    ArrivalRoute {
        if (!id.matches("[a-z0-9]+(?:-[a-z0-9]+)*") || hotel.isBlank() || stop.isBlank()
                || stop.length() > 160 || !PickupCallFlow.japaneseNumber(phone))
            throw new IllegalArgumentException("Invalid arrival route");
    }
    PickupConversation.Place place() { return new PickupConversation.Place(stop, stop, null, null, "", ""); }
    @Override public String toString() { return hotel + " · " + stop; }
}
