package dev.pixelprobe;

public final class Pcm {
    private Pcm() {}
    /** Three one-second tones separated by one second of digital silence. */
    public static byte[] testTone(boolean repeat) {
        byte[] tone = tone(0, 8000, 8000);
        if (!repeat) return tone;
        byte[] sequence = new byte[80000];
        for (int i = 0; i < 3; i++) System.arraycopy(tone, 0, sequence, i * 32000, tone.length);
        return sequence;
    }
    /** 440 Hz, -24 dBFS peak, short ramp. 8 kHz mono signed PCM16 little-endian. */
    public static byte[] tone(int sampleOffset, int count, int totalSamples) {
        byte[] data = new byte[count * 2];
        for (int i = 0; i < count; i++) {
            int sample = sampleOffset + i;
            double ramp = Math.min(1.0, Math.min(sample / 80.0, (totalSamples - sample - 1) / 80.0));
            int value = (int) Math.round(2000 * Math.max(0, ramp) * Math.sin(2 * Math.PI * 440 * sample / 8000));
            data[2*i] = (byte) value; data[2*i+1] = (byte) (value >> 8);
        }
        return data;
    }
    public static int peak(byte[] data, int length) {
        if (length < 0 || length > data.length || (length & 1) != 0) throw new IllegalArgumentException("Invalid PCM length");
        int peak = 0;
        for (int i = 0; i < length; i += 2) {
            int value = (short)((data[i] & 255) | (data[i+1] << 8));
            peak = Math.max(peak, Math.abs(value));
        }
        return peak;
    }
}
