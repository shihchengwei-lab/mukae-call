package dev.pixelprobe.mobile;

/** All events belong to one authorized attempt. Confirms dialing and connection separately. */
final class PickupCallFlow {
    enum State { READY, DIALING, RINGING, CONNECTED, CONNECTION_TIMEOUT, UNOBSERVED, ENDED }

    interface Port {
        void dial(String id, String number);
        void startAgent(String id);
        void stopAgent(String id);
        void status(String text);
        void result(String text);
    }

    private final String id;
    private final Port port;
    private State state = State.READY;

    PickupCallFlow(String id, Port port) {
        this.id = id;
        this.port = port;
    }

    static boolean supportedNumber(String number) {
        return number.matches("\\+81[1-9][0-9]{8,9}")
                || (BuildConfig.DEBUG && number.matches("\\+8869[0-9]{8}"));
    }

    State state() { return state; }

    void start(String number) {
        if (state != State.READY) return;
        state = State.DIALING;
        port.status("我正在打給旅館。");
        port.dial(id, number);
    }

    void ringing(String attempt) {
        if (!id.equals(attempt) || state != State.DIALING) return;
        state = State.RINGING;
        port.status("我在等旅館接電話。");
    }

    void connected(String attempt) {
        if (!id.equals(attempt) || (state != State.DIALING && state != State.RINGING)) return;
        state = State.CONNECTED;
        port.status("接通了，正在聽櫃檯問候。");
        port.startAgent(id);
    }

    void unobserved(String attempt, String pending) {
        if (!id.equals(attempt) || (state != State.DIALING && state != State.RINGING)) return;
        state = State.UNOBSERVED;
        port.status(pending);
        port.result(pending);
    }

    // Expiring the wait stops the handoff. Only Telecom can establish that the call ended.
    boolean expireConnectionWait() {
        if (state != State.DIALING && state != State.RINGING) return false;
        state = State.CONNECTION_TIMEOUT;
        return true;
    }

    void ended(String attempt) {
        if (!id.equals(attempt) || state == State.ENDED || state == State.READY || state == State.UNOBSERVED) return;
        boolean expired = state == State.CONNECTION_TIMEOUT;
        boolean agentStarted = state == State.CONNECTED;
        state = State.ENDED;
        port.status(agentStarted ? "通話結束了，我正在整理回報。" : "電話已斷線");
        if (agentStarted) port.stopAgent(id);
        else port.result((expired ? PickupConversation.PendingReason.CONNECTION_TIMEOUT
                : PickupConversation.PendingReason.NO_CONNECTION).report());
    }
}
