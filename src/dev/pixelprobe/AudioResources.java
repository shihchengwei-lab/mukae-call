package dev.pixelprobe;

import java.util.Objects;

/** One session owns its handles and one immutable terminal cleanup outcome. */
public final class AudioResources {
    public interface Events { void emit(String name, String detail); }
    public interface Work { void run() throws Throwable; }
    public interface Handle { void release() throws Exception; int getState() throws Exception; }
    public interface RecordHandle extends Handle { void stop() throws Exception; }
    public interface TrackHandle extends Handle {
        void pause() throws Exception; void flush() throws Exception; void stop() throws Exception;
    }
    public enum State { OPEN, RUNNING, CLOSING, CLOSED, FAILED }
    private final Events events;
    private RecordHandle record;
    private TrackHandle track;
    private State state = State.OPEN;

    public AudioResources(Events events) { this.events = Objects.requireNonNull(events); }
    public synchronized State state() { return state; }
    private void requireAccepting() {
        if (state != State.OPEN && state != State.RUNNING) throw new IllegalStateException("Session no longer accepts handles");
    }
    public synchronized void ownRecord(RecordHandle value) {
        requireAccepting(); Objects.requireNonNull(value);
        if (record != null || value == track) throw new IllegalStateException("Handle already owned");
        record = value;
    }
    public synchronized void ownTrack(TrackHandle value) {
        requireAccepting(); Objects.requireNonNull(value);
        if (track != null || value == record) throw new IllegalStateException("Handle already owned");
        track = value;
    }
    /** Adopt before inspecting state: a failed query must still reach session cleanup. */
    public void adoptRecord(RecordHandle value) throws Exception {
        ownRecord(value);
        requireInitialized(value, "Record");
    }
    public void adoptTrack(TrackHandle value) throws Exception {
        ownTrack(value);
        requireInitialized(value, "Track");
    }
    private static void requireInitialized(Handle value, String kind) throws Exception {
        if (value.getState() != 1) throw new IllegalStateException(kind + " uninitialized");
    }
    public void run(Work work) throws Throwable {
        Objects.requireNonNull(work);
        synchronized (this) {
            if (state != State.OPEN) throw new IllegalStateException("Session is single-use");
            state = State.RUNNING;
        }
        Throwable primary = null;
        try { work.run(); }
        catch (Throwable failure) { primary = failure; throw failure; }
        finally {
            if (!close()) {
                IllegalStateException failure = new IllegalStateException("Audio cleanup not confirmed");
                if (primary != null) primary.addSuppressed(failure);
                else throw failure;
            }
        }
    }
    public synchronized boolean close() {
        if (state == State.CLOSED) return true;
        if (state == State.FAILED || state == State.CLOSING) return false;
        state = State.CLOSING;
        boolean ok = true;
        try {
            if (record != null) {
                attempt("AudioRecord", "stop", record::stop);
                boolean released = release(record, "AudioRecord");
                if (released) record = null;
                ok &= released;
            }
            if (track != null) {
                attempt("AudioTrack", "pause", track::pause);
                attempt("AudioTrack", "flush", track::flush);
                attempt("AudioTrack", "stop", track::stop);
                boolean released = release(track, "AudioTrack");
                if (released) track = null;
                ok &= released;
            }
            return ok;
        } finally {
            state = ok && record == null && track == null ? State.CLOSED : State.FAILED;
        }
    }
    private boolean release(Handle handle, String kind) {
        boolean released = attempt(kind, "release", handle::release);
        try {
            int value = handle.getState();
            emit("audio_released_state", "android.media." + kind + "; state=" + value);
            return released && value == 0;
        } catch (Throwable failure) { emit("audio_released_state", "android.media." + kind + "; state=unknown"); }
        return false;
    }
    private boolean attempt(String kind, String operation, Work action) {
        try {
            action.run();
            emit("audio_cleanup", "android.media." + kind + "." + operation + ": ok");
            return true;
        } catch (Throwable failure) {
            emit("audio_cleanup", "android.media." + kind + "." + operation + ": " + failure.getClass().getSimpleName());
            return false;
        }
    }
    private void emit(String name, String detail) {
        try { events.emit(name, detail); }
        catch (Throwable ignored) { /* Diagnostics cannot prevent the next release attempt. */ }
    }
}
