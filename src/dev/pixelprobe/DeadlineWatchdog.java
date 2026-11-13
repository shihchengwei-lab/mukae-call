package dev.pixelprobe;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/** Independent deadline remains active while work or resource cleanup is stuck. */
public final class DeadlineWatchdog implements AutoCloseable {
    public enum State { ACTIVE, COMPLETED, EXPIRED }
    private final AtomicReference<State> state = new AtomicReference<>(State.ACTIVE);
    private final Thread thread;
    // Test injection stays package-local; production callers only get forProcess().
    DeadlineWatchdog(long timeoutMs, Runnable onTimeout) {
        if (timeoutMs <= 0) throw new IllegalArgumentException("Positive deadline required");
        Objects.requireNonNull(onTimeout);
        thread = new Thread(() -> {
            try { Thread.sleep(timeoutMs); }
            catch (InterruptedException ignored) { return; }
            if (state.compareAndSet(State.ACTIVE, State.EXPIRED)) onTimeout.run();
        }, "probe-deadline");
        thread.setDaemon(true);
        thread.start();
    }
    /** Production termination has no logging, locks, or cleanup before halt. */
    public static DeadlineWatchdog forProcess(long timeoutMs) {
        return new DeadlineWatchdog(timeoutMs, () -> Runtime.getRuntime().halt(3));
    }
    public State state() { return state.get(); }
    public boolean complete() {
        boolean won = state.compareAndSet(State.ACTIVE, State.COMPLETED);
        if (won) thread.interrupt();
        return won || state.get() == State.COMPLETED;
    }
    @Override public void close() { complete(); }
}
