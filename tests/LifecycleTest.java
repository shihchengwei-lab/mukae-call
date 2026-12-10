package dev.pixelprobe;
import java.util.*;
import java.util.concurrent.*;

public final class LifecycleTest {
    private static int count;
    private static void check(boolean value) { count++; if (!value) throw new AssertionError("lifecycle " + count); }
    public static final class Handle implements AudioResources.RecordHandle, AudioResources.TrackHandle {
        final List<String> calls = new ArrayList<>();
        String failing;
        int state = 1;
        boolean hang;
        RuntimeException stateQueryFailure;
        private void call(String name) {
            calls.add(name);
            if (name.equals(failing)) throw new IllegalStateException("simulated " + name);
        }
        public void stop() { call("stop"); }
        public void pause() { call("pause"); }
        public void flush() { call("flush"); }
        public void release() {
            call("release");
            if (hang) for (;;) java.util.concurrent.locks.LockSupport.parkNanos(1_000_000);
            state = 0;
        }
        public int getState() {
            call("getState");
            if (stateQueryFailure != null) {
                RuntimeException failure = stateQueryFailure; stateQueryFailure = null; throw failure;
            }
            return state;
        }
    }
    private static AudioResources resources() { return new AudioResources((name, detail) -> {}); }
    public static void main(String[] args) throws Throwable {
        if (args.length > 0 && args[0].equals("blocked-output")) {
            DeadlineWatchdog.forProcess(100);
            System.setOut(new java.io.PrintStream(new java.io.OutputStream() {
                public void write(int value) { for (;;) java.util.concurrent.locks.LockSupport.parkNanos(1000000); }
            }));
            System.out.println("blocked diagnostic");
            throw new AssertionError("blocked output returned");
        }
        if (args.length > 0 && args[0].equals("stuck-cleanup")) {
            try (DeadlineWatchdog watchdog = DeadlineWatchdog.forProcess(100)) {
                Handle stuck = new Handle(); stuck.hang = true;
                AudioResources r = resources(); r.ownRecord(stuck); r.run(() -> {});
            }
            throw new AssertionError("stuck cleanup returned");
        }
        for (String outcome : new String[]{"normal", "read failure", "write failure", "cancel", "call ended"}) {
            AudioResources r = resources(); Handle rec = new Handle(), track = new Handle();
            r.ownRecord(rec); r.ownTrack(track);
            Exception original = outcome.equals("cancel") ? new InterruptedException("cancel") : new Exception(outcome);
            try {
                r.run(() -> { if (!outcome.equals("normal")) throw original; });
                check(outcome.equals("normal"));
            } catch (Throwable actual) { check(actual == original); }
            check(rec.state == 0 && track.state == 0);
            check(rec.calls.equals(Arrays.asList("stop", "release", "getState")));
            check(track.calls.equals(Arrays.asList("pause", "flush", "stop", "release", "getState")));
            check(r.close());
            check(Collections.frequency(track.calls, "release") == 1);
        }
        // Failure after only the first resource was created must still release it.
        AudioResources partial = resources(); Handle rec = new Handle(); partial.ownRecord(rec);
        try { partial.run(() -> { throw new IllegalStateException("track creation failed"); }); }
        catch (IllegalStateException expected) { check(rec.state == 0); }
        // The exact production adoption path owns handles before getState can fail.
        for (boolean recording : new boolean[]{true, false}) {
            for (boolean queryThrows : new boolean[]{true, false}) {
                AudioResources owner = resources(); Handle handle = new Handle();
                RuntimeException original = new IllegalStateException("state query failed");
                if (queryThrows) handle.stateQueryFailure = original; else handle.state = 0;
                try {
                    owner.run(() -> {
                        if (recording) owner.adoptRecord(handle); else owner.adoptTrack(handle);
                    });
                    throw new AssertionError("invalid initial state accepted");
                } catch (IllegalStateException actual) {
                    check(queryThrows ? actual == original : actual.getMessage().contains("uninitialized"));
                    check(actual.getSuppressed().length == 0);
                }
                check(handle.state == 0 && owner.state() == AudioResources.State.CLOSED);
                List<String> expected = recording ? Arrays.asList("getState", "stop", "release", "getState")
                        : Arrays.asList("getState", "pause", "flush", "stop", "release", "getState");
                check(handle.calls.equals(expected));
                check(owner.close() && Collections.frequency(handle.calls, "release") == 1);
            }
        }
        AudioResources duplexInit = resources(); Handle initialized = new Handle(), broken = new Handle();
        RuntimeException initializationFailure = new IllegalStateException("track query failed");
        broken.stateQueryFailure = initializationFailure;
        try {
            duplexInit.run(() -> { duplexInit.adoptRecord(initialized); duplexInit.adoptTrack(broken); });
            throw new AssertionError("track validation should fail");
        } catch (Throwable actual) { check(actual == initializationFailure); }
        check(initialized.state == 0 && broken.state == 0 && duplexInit.state() == AudioResources.State.CLOSED);
        check(Collections.frequency(initialized.calls, "release") == 1 && Collections.frequency(broken.calls, "release") == 1);
        // Real thread interruption, not only a synthetically thrown exception.
        AudioResources cancelled = resources(); Handle cancelledTrack = new Handle(); cancelled.ownTrack(cancelledTrack);
        CountDownLatch started = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<Throwable> observed = new java.util.concurrent.atomic.AtomicReference<>();
        Thread worker = new Thread(() -> {
            try { cancelled.run(() -> { started.countDown(); Thread.sleep(10000); }); }
            catch (Throwable failure) { observed.set(failure); }
        });
        worker.setDaemon(true); worker.start();
        check(started.await(2, TimeUnit.SECONDS)); worker.interrupt(); worker.join(2000);
        check(!worker.isAlive() && observed.get() instanceof InterruptedException && cancelledTrack.state == 0);
        // Each session has a new owner; terminal owners cannot be reopened.
        for (int i = 0; i < 5; i++) {
            AudioResources repeated = resources();
            Handle a = new Handle(), b = new Handle(); repeated.ownRecord(a); repeated.ownTrack(b); repeated.run(() -> {});
            check(a.state == 0 && b.state == 0 && Collections.frequency(b.calls, "release") == 1);
            check(repeated.state() == AudioResources.State.CLOSED);
            try { repeated.ownTrack(new Handle()); throw new AssertionError("reopened terminal owner"); }
            catch (IllegalStateException expected) { check(true); }
            try { repeated.run(() -> {}); throw new AssertionError("reran terminal session"); }
            catch (IllegalStateException expected) { check(true); }
        }
        // One failed cleanup operation must not skip release or the other resource.
        for (String failure : new String[]{"stop", "release", "getState"}) {
            AudioResources r = resources(); Handle bad = new Handle(), good = new Handle();
            bad.failing = failure; r.ownRecord(bad); r.ownTrack(good);
            boolean ok = r.close();
            check(good.state == 0 && bad.calls.contains("release"));
            check(ok == failure.equals("stop"));
            check(r.close() == ok);
            check(Collections.frequency(bad.calls, "release") == 1);
            check(r.state() == (ok ? AudioResources.State.CLOSED : AudioResources.State.FAILED));
        }
        AudioResources failing = resources(); Handle bad = new Handle(); bad.failing = "release"; failing.ownTrack(bad);
        Exception primary = new Exception("original read error");
        try { failing.run(() -> { throw primary; }); }
        catch (Throwable actual) { check(actual == primary && actual.getSuppressed().length == 1); }
        failing = resources(); bad = new Handle(); bad.failing = "release"; failing.ownTrack(bad);
        try { failing.run(() -> {}); throw new AssertionError("cleanup failure accepted"); }
        catch (IllegalStateException expected) { check(expected.getMessage().contains("cleanup")); }
        AudioResources invalid = resources();
        try { invalid.ownRecord(null); throw new AssertionError("accepted null"); }
        catch (NullPointerException expected) { check(true); }
        Handle shared = new Handle(); invalid.ownRecord(shared);
        try { invalid.ownTrack(shared); throw new AssertionError("two owners for one handle"); }
        catch (IllegalStateException expected) { check(true); }
        invalid.close();
        // Reentrant logging cannot register resources or wash away an in-flight result.
        AudioResources[] reentrant = new AudioResources[1];
        java.util.concurrent.atomic.AtomicBoolean closingRejected = new java.util.concurrent.atomic.AtomicBoolean();
        reentrant[0] = new AudioResources((n,d) -> {
            if (reentrant[0].state() == AudioResources.State.CLOSING) {
                closingRejected.set(!reentrant[0].close());
                reentrant[0].ownRecord(new Handle());
            }
        });
        Handle logged = new Handle(); reentrant[0].ownTrack(logged);
        check(reentrant[0].close() && logged.state == 0 && closingRejected.get());
        CountDownLatch expired = new CountDownLatch(1);
        DeadlineWatchdog deadline = new DeadlineWatchdog(20, expired::countDown);
        check(expired.await(2, TimeUnit.SECONDS)); deadline.close();
        check(deadline.state() == DeadlineWatchdog.State.EXPIRED && !deadline.complete());
        // Progress extends the same deadline; when the next operation stalls it must still expire.
        CountDownLatch stalled = new CountDownLatch(1);
        try (DeadlineWatchdog active = new DeadlineWatchdog(250, stalled::countDown)) {
            for (int i = 0; i < 10; i++) {
                Thread.sleep(40);
                active.progress();
            }
            check(active.state() == DeadlineWatchdog.State.ACTIVE);
            check(stalled.await(2, TimeUnit.SECONDS) && !active.complete());
        }
        CountDownLatch unexpected = new CountDownLatch(1);
        DeadlineWatchdog completed = new DeadlineWatchdog(100, unexpected::countDown);
        check(completed.complete() && completed.complete());
        check(completed.state() == DeadlineWatchdog.State.COMPLETED);
        completed.close();
        check(!unexpected.await(150, TimeUnit.MILLISECONDS));
        // A separate JVM proves halt works even when cleanup never returns.
        String java = new java.io.File(System.getProperty("java.home"), "bin/java").getPath();
        for (String scenario : new String[]{"stuck-cleanup", "blocked-output"}) {
            Process child = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), "dev.pixelprobe.LifecycleTest", scenario).start();
            try { check(child.waitFor(5, TimeUnit.SECONDS)); check(child.exitValue() == 3); }
            finally { child.destroyForcibly(); }
        }
        System.out.println("PASS " + count + " offline lifecycle checks; no Android/device validation.");
    }
}
