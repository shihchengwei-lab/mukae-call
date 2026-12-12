package dev.pixelprobe.mobile;

import java.text.Normalizer;
import java.util.Locale;

/**
 * The booking name in Latin letters, as the hotel has it on file (usually the passport spelling).
 * Only a name the agent can read out and spell letter by letter fits: A to Z, with single spaces,
 * hyphens or apostrophes between letters. The only way to get one is {@link #parse}.
 */
final class GuestRomaji {
    static final int LIMIT = 60;
    private final String text;

    private GuestRomaji(String text) { this.text = text; }

    /** The name in capitals with single spaces, or null when it holds anything else. Full-width letters count. */
    static GuestRomaji parse(String typed) {
        if (typed == null) return null;
        String name = Normalizer.normalize(typed, Normalizer.Form.NFKC).replace('’', '\'')
                .trim().replaceAll("\\s+", " ").toUpperCase(Locale.ROOT);
        if (name.length() > LIMIT || !name.matches("[A-Z]+(?:[ '-][A-Z]+)*")) return null;
        return new GuestRomaji(name);
    }

    String text() { return text; }

    @Override public boolean equals(Object other) { return other instanceof GuestRomaji name && name.text.equals(text); }
    @Override public int hashCode() { return text.hashCode(); }
    @Override public String toString() { return text; }
}
