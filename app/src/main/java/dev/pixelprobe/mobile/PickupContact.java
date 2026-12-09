package dev.pixelprobe.mobile;

/** The booking at dial time, the hotel's answer and the independently observed phone state. */
final class PickupContact {
    record Booking(Stay stay, boolean simulated) {
        Booking { java.util.Objects.requireNonNull(stay); }
    }
    /** An ongoing call owns its screen; only an idle screen can be selected from the form. */
    sealed interface Home {
        Booking booking();
        record Idle(Booking booking) implements Home {}
        record OnCall(PickupContact contact) implements Home {
            public Booking booking() { return contact.booking; }
        }
        static Home resolve(PickupContact active, Booking selected) {
            return active == null ? new Idle(selected) : new OnCall(active);
        }
    }
    Booking booking() { return booking; }
    enum End {
        OPEN(""), AWAITING_CONTROL("待確認：請查看電話畫面；若電話仍在進行，請手動掛斷。"),
        REQUESTED("正在結束電話，等待系統確認…"),
        UNCONFIRMED("待確認：請查看電話畫面確認是否掛斷。"), DISCONNECTED("");
        final String notice;
        End(String notice) { this.notice = notice; }
    }

    private final Booking booking;
    private End end = End.OPEN;
    private String progress = "";
    private volatile String report = "";

    PickupContact(Booking booking) { this.booking = booking; }
    boolean matches(Booking selected) { return booking.equals(selected); }
    boolean belongsTo(String stayId) { return booking.stay().route().id().equals(stayId); }
    End end() { return end; }
    void awaitHangupControl() {
        if (end == End.OPEN) end = End.AWAITING_CONTROL;
    }
    boolean requestHangup() {
        if (end != End.OPEN && end != End.AWAITING_CONTROL) return false;
        end = End.REQUESTED;
        return true;
    }
    boolean missingDisconnect() {
        if (end != End.REQUESTED) return false;
        end = End.UNCONFIRMED;
        return true;
    }
    boolean disconnected() {
        if (end == End.DISCONNECTED) return false;
        end = End.DISCONNECTED;
        return true;
    }
    void progress(String text) { progress = text; }
    void savedReport(String text) { report = text; }
    String report() { return report; }
    String phoneStatus() { return end.notice.isEmpty() ? progress : end.notice; }
    String message() {
        String saved = report;
        if (saved.isEmpty()) return phoneStatus();
        return end.notice.isEmpty() ? saved : saved + "\n\n" + end.notice;
    }
}
