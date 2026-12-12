package dev.pixelprobe.mobile;

/**
 * Text that only ever holds whole characters, up to a fixed number of UTF-16 units.
 * Text arrives in pieces, so a character that needs two UTF-16 units, such as an emoji,
 * can be split across two pieces: its first half waits outside the text until the second
 * arrives. A half that never finds its partner is replaced by U+FFFD, never stored as it is.
 * Nothing else writes the stored text, so half a character cannot be in it.
 */
final class WholeCharacters {
    private final int limit;
    private final StringBuilder text = new StringBuilder();
    /** A first half whose second half has not arrived yet, or 0 for none. */
    private char waiting;
    private boolean full;

    WholeCharacters(int limit) {
        this.limit = limit;
    }

    void append(CharSequence piece) {
        for (int i = 0; i < piece.length() && !full; i++) {
            char c = piece.charAt(i);
            if (waiting != 0) {
                char first = waiting;
                waiting = 0;
                if (Character.isLowSurrogate(c)) {
                    add(Character.toCodePoint(first, c));
                    continue;
                }
                add(0xFFFD);
                if (full) return;
            }
            if (Character.isHighSurrogate(c)) waiting = c;
            else add(Character.isLowSurrogate(c) ? 0xFFFD : c);
        }
    }

    /** Stores one whole character, or stops for good at the first one that does not fit. */
    private void add(int codePoint) {
        if (text.length() + Character.charCount(codePoint) > limit) full = true;
        else text.appendCodePoint(codePoint);
    }

    @Override public String toString() {
        return text.toString();
    }
}
