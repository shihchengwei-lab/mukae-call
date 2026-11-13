package dev.pixelprobe;

/** Strict, fail-closed CLI. No telephone number or network endpoint is accepted. */
public final class ProbeOptions {
    public final String mode;
    public final int seconds;
    public final boolean repeatTone;
    private ProbeOptions(String mode, int seconds, boolean repeatTone) { this.mode = mode; this.seconds = seconds; this.repeatTone = repeatTone; }
    public static ProbeOptions parse(String[] args) {
        if (args.length < 1) throw new IllegalArgumentException("Expected diagnose, capture, inject, or duplex");
        String mode = args[0];
        if (!mode.equals("diagnose") && !mode.equals("capture") && !mode.equals("inject") && !mode.equals("duplex"))
            throw new IllegalArgumentException("Unknown mode");
        int seconds = 5;
        boolean consent = false, durationSeen = false, repeatTone = false;
        for (int i = 1; i < args.length; i++) {
            if (args[i].equals("--consenting-test-call") && !consent) consent = true;
            else if (args[i].equals("--repeat-tone") && !repeatTone) repeatTone = true;
            else if (args[i].equals("--seconds") && !durationSeen && ++i < args.length) {
                seconds = Integer.parseInt(args[i]); durationSeen = true;
            } else throw new IllegalArgumentException("Unknown, repeated, or incomplete option");
        }
        if (seconds < 1 || seconds > 10) throw new IllegalArgumentException("Duration must be 1..10 seconds");
        if ((mode.equals("inject") || mode.equals("duplex")) && seconds < 3) throw new IllegalArgumentException("Injection requires at least 3 seconds including playback drain");
        if (!mode.equals("diagnose") && !consent) throw new IllegalArgumentException("A consenting test call must be confirmed");
        if (mode.equals("diagnose") && (consent || durationSeen)) throw new IllegalArgumentException("Diagnose accepts no options");
        if (repeatTone && (!(mode.equals("inject") || mode.equals("duplex")) || seconds < 7))
            throw new IllegalArgumentException("Repeated tone requires inject/duplex and 7..10 seconds");
        return new ProbeOptions(mode, seconds, repeatTone);
    }
    public boolean captures() { return mode.equals("capture") || mode.equals("duplex"); }
    public boolean injects() { return mode.equals("inject") || mode.equals("duplex"); }
}
