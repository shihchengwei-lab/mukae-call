package dev.pixelprobe;

import java.util.Objects;
import java.util.concurrent.TimeUnit;

/** Independent deadline remains active while work or resource cleanup is stuck. */
public final class DeadlineWatchdog implements AutoCloseable {
    public enum State { ACTIVE, COMPLETED, EXPIRED }
    private State state = State.ACTIVE;
    private final long timeoutNanos;
    private long deadline;
    private final Thread thread;

    DeadlineWatchdog(long timeoutMs, Runnable onTimeout) {
        if (timeoutMs <= 0) throw new IllegalArgumentException("Positive deadline required");
        Objects.requireNonNull(onTimeout);
        timeoutNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        deadline = System.nanoTime() + timeoutNanos;
        thread = new Thread(() -> {
            synchronized (this) {
                while (state == State.ACTIVE) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) break;
                    try { TimeUnit.NANOSECONDS.timedWait(this, remaining); }
                    catch (InterruptedException ignored) { /* Recheck the deadline. */ }
                }
                if (state != State.ACTIVE) return;
                state = State.EXPIRED;
            }
            onTimeout.run();
        }, "probe-deadline");
        thread.setDaemon(true);
        thread.start();
    }
    /** Production termination has no logging, locks, or cleanup before halt. */
    public static DeadlineWatchdog forProcess(long timeoutMs) {
        return new DeadlineWatchdog(timeoutMs, () -> Runtime.getRuntime().halt(3));
    }
    public synchronized State state() { return state; }

    // The waiting thread rechecks the extended deadline when its current wait ends.
    synchronized void progress() {
        long now = System.nanoTime();
        if (state == State.ACTIVE && deadline - now > 0) deadline = now + timeoutNanos;
    }

    public synchronized boolean complete() {
        if (state == State.ACTIVE && deadline - System.nanoTime() > 0) {
            state = State.COMPLETED;
            notifyAll();
        }
        return state == State.COMPLETED;
    }
    @Override public void close() { complete(); }
}
