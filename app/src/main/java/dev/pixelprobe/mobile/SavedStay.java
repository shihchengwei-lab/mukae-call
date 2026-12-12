package dev.pixelprobe.mobile;

/** A stay as saved on the phone. Only a complete {@link Stay} can be used for a call. */
sealed interface SavedStay permits Stay, StayWithoutRomaji {
    ArrivalRoute route();
    String guest();
    String number();
    int people();
    int bags();
}

/**
 * A stay saved before the app asked for the booking name in Latin letters.
 * It can be edited into a {@link Stay} or deleted. It cannot be called.
 */
record StayWithoutRomaji(ArrivalRoute route, String guest, String number, int people, int bags) implements SavedStay {
    @Override public String toString() { return route.hotel() + " · 缺姓名拼音"; }
}
