package dev.pixelprobe.mobile;

/** Detects a fresh in-band key from 8 kHz downlink PCM after a capture boundary. */
final class KeypadAudio {
    enum Frame { QUIET, ONE, TWO, MIXED_TWO, OTHER }

    @FunctionalInterface
    interface AudioSink {
        void receive(Frame frame, byte[] pcm) throws Exception;
    }

    private static final int SAMPLES = 160;
    private static final double LOW = coefficient(697);
    private static final double ONE = coefficient(1209);
    private static final double TWO = coefficient(1336);
    private final byte[] audio = new byte[SAMPLES * 2];
    private int filled;
    private int matching;
    private boolean quietBeforeKey;

    void reset() {
        filled = 0;
        matching = 0;
        quietBeforeKey = false;
    }

    boolean observeRelease(byte[] pcm, int length) {
        for (int from = 0; from < length && !quietBeforeKey;) {
            from += buffer(pcm, from, length);
            if (filled == audio.length) {
                quietBeforeKey = classify(false) == Frame.QUIET;
                filled = 0;
            }
        }
        return quietBeforeKey;
    }

    boolean capture(byte[] pcm, int length, Frame key, AudioSink sink) throws Exception {
        for (int from = 0; from < length;) {
            from += buffer(pcm, from, length);
            if (filled != audio.length) continue;
            filled = 0;
            Frame frame = classify(key == Frame.TWO);
            if (frame == Frame.QUIET) quietBeforeKey = true;
            matching = frame == key && quietBeforeKey ? matching + 1 : 0;
            if (matching == 4) return true;
            sink.receive(frame, audio);
        }
        return false;
    }

    private int buffer(byte[] pcm, int from, int length) {
        int count = Math.min(audio.length - filled, length - from);
        System.arraycopy(pcm, from, audio, filled, count);
        filled += count;
        return count;
    }

    private Frame classify(boolean confirmKey) {
        double energy = 0;
        for (int i = 0; i < audio.length; i += 2) {
            double sample = sample(i);
            energy += sample * sample;
        }
        if (energy < SAMPLES * 250.0 * 250.0) return Frame.QUIET;
        double low = power(LOW), one = power(ONE), two = power(TWO);
        double scale = energy * SAMPLES;
        if (one > two && matches(low, one, scale)) return Frame.ONE;
        if (two > one && matches(low, two, scale)) {
            // A confirmation key should account for almost all of the frame's energy.
            if (confirmKey && 2 * (low + two) < 0.96 * scale) return Frame.MIXED_TWO;
            return Frame.TWO;
        }
        return Frame.OTHER;
    }

    static boolean active(byte[] pcm, int length) {
        long energy = 0;
        for (int i = 0; i + 1 < length; i += 2) {
            int value = (short) ((pcm[i] & 255) | (pcm[i + 1] << 8));
            energy += (long) value * value;
        }
        return length >= 2 && energy >= (length / 2L) * 250 * 250;
    }

    private static boolean matches(double low, double high, double scale) {
        return low > 0.15 * scale && high > 0.15 * scale
                && low + high > 0.36 * scale && low < high * 4 && high < low * 4;
    }

    private static double coefficient(double frequency) {
        return 2 * Math.cos(2 * Math.PI * frequency / 8000);
    }

    private short sample(int i) { return (short) ((audio[i] & 0xff) | (audio[i + 1] << 8)); }

    private double power(double coefficient) {
        double a = 0, b = 0;
        for (int i = 0; i < audio.length; i += 2) {
            double next = sample(i) + coefficient * a - b;
            b = a;
            a = next;
        }
        return a * a + b * b - coefficient * a * b;
    }
}
