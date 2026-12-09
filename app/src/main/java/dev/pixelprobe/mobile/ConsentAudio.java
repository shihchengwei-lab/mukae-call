package dev.pixelprobe.mobile;

import dev.pixelprobe.ProbeSession;

import java.io.IOException;
import java.util.Arrays;
import java.util.function.LongSupplier;

/** Remote keypad consent is detected locally before any call audio reaches the model. */
final class ConsentAudio implements ProbeSession.LiveAudio {
    static final String NOTICE = "こちらは宿泊者のAIアシスタントです。この通話の音声をOpenAIで処理してもよろしければ、1番を押してください。";
    static final int MAX_BYTES = 192000;
    private static final int FRAME_BYTES = 320;
    private final byte[] notice;
    private final ProbeSession.LiveAudio agent;
    private final LongSupplier clock;
    private final KeypadAudio keypad = new KeypadAudio();
    private int offset;
    private boolean released;
    private long deadline;
    private volatile boolean granted;

    ConsentAudio(byte[] notice, ProbeSession.LiveAudio agent) {
        this(notice, agent, System::nanoTime);
    }

    ConsentAudio(byte[] notice, ProbeSession.LiveAudio agent, LongSupplier clock) {
        this.notice = notice;
        this.agent = agent;
        this.clock = clock;
    }

    @Override public void open() {
        // The microphone socket opens only after the callee opts in.
    }

    boolean granted() { return granted; }
    boolean noticePlayed() { return deadline != 0; }

    @Override public void tick() throws Exception {
        if (granted) agent.tick();
        else if (deadline != 0 && clock.getAsLong() - deadline >= 0) {
            throw new IOException("Remote audio consent was not received");
        }
    }

    @Override public void playbackDrained() {
        if (granted) agent.playbackDrained();
        else if (offset == notice.length && deadline == 0) {
            resetDetector();
            deadline = clock.getAsLong() + 20_000_000_000L;
        }
    }

    @Override public void uncertainCapture(byte[] pcm, int length) {
        if (granted && released) agent.uncertainCapture(pcm, length);
        else discardedCapture(pcm, length);
    }

    @Override public void discardedCapture(byte[] pcm, int length) {
        if (granted) {
            // The bridge drops this from the model's input. It may still show that the keypad was released.
            if (!released) observeRelease(pcm, length);
            agent.discardedCapture(pcm, length);
        } else {
            resetDetector();
        }
    }

    private void resetDetector() {
        keypad.reset();
        released = false;
    }

    private void observeRelease(byte[] pcm, int length) {
        released = keypad.observeRelease(pcm, length);
    }

    @Override public void capture(byte[] pcm, int length) throws Exception {
        if (granted) {
            if (released) agent.capture(pcm, length);
            else observeRelease(pcm, length);
            return;
        }
        if (deadline == 0) return;
        tick();
        if (keypad.capture(pcm, length, KeypadAudio.Frame.ONE, (frame, audio) -> {})) {
            agent.open();
            resetDetector();
            granted = true;
        }
    }

    @Override public boolean complete() {
        return granted && agent.complete();
    }

    @Override public byte[] playback() throws Exception {
        if (granted) return agent.playback();
        if (offset == notice.length) return null;
        int next = Math.min(offset + FRAME_BYTES, notice.length);
        byte[] frame = Arrays.copyOfRange(notice, offset, next);
        offset = next;
        return frame;
    }

}
