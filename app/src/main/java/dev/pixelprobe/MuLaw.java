package dev.pixelprobe;

/** Converts the 8 kHz PCM16 used by the probe to and from G.711 mu-law. */
public final class MuLaw {
    private MuLaw() {}

    public static byte[] encode(byte[] input, int length) {
        if (length < 0 || length > input.length || length % 2 != 0) {
            throw new IllegalArgumentException("Invalid PCM16 byte count");
        }
        byte[] output = new byte[length / 2];
        for (int i = 0; i < output.length; i++) {
            int value = ((short) ((input[2 * i] & 255) | (input[2 * i + 1] << 8))) >> 2;
            int mask = value < 0 ? 0x7f : 0xff;
            int biased = Math.min(Math.abs(value), 8159) + 33;
            int segment = 26 - Integer.numberOfLeadingZeros(biased);
            int encoded = segment >= 8 ? 0x7f : (segment << 4) | ((biased >> (segment + 1)) & 15);
            output[i] = (byte) (encoded ^ mask);
        }
        return output;
    }

    public static byte[] decode(byte[] input) {
        byte[] output = new byte[input.length * 2];
        for (int i = 0; i < input.length; i++) {
            int code = ~input[i] & 255;
            int biased = (((code & 15) << 3) + 132) << ((code & 112) >> 4);
            int pcm = (code & 128) == 0 ? biased - 132 : 132 - biased;
            output[2 * i] = (byte) pcm;
            output[2 * i + 1] = (byte) (pcm >> 8);
        }
        return output;
    }
}
