package dev.pixelprobe;

/** Audio modes supported by the Shizuku service on the phone. */
public enum ProbeOptions {
    DIAGNOSE, CAPTURE, INJECT, DUPLEX;

    public static ProbeOptions forDiagnostic(String mode, boolean consent) {
        ProbeOptions selected = switch (mode) {
            case "diagnose" -> DIAGNOSE;
            case "capture" -> CAPTURE;
            case "inject" -> INJECT;
            case "duplex" -> DUPLEX;
            default -> throw new IllegalArgumentException("Unknown diagnostic mode");
        };
        if (consent != (selected != DIAGNOSE))
            throw new IllegalArgumentException("Call audio requires a consenting test call");
        return selected;
    }

    public boolean captures() { return this == CAPTURE || this == DUPLEX; }
    public boolean injects() { return this == INJECT || this == DUPLEX; }
}
