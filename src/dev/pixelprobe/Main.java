package dev.pixelprobe;

/** Command-line entry point for the standalone ADB probe. */
public final class Main {
    public static void main(String[] args) {
        final ProbeOptions options;
        try { options = ProbeOptions.parse(args); }
        catch (RuntimeException failure) {
            emit("invalid_arguments", failure.getMessage(), 0);
            System.exit(2);
            return;
        }
        System.exit(ProbeSession.execute(options, null, () -> false, Main::emit));
    }

    private static void emit(String name, String detail, long elapsedMs) {
        System.out.println("{\"event\":\"" + escape(name) + "\",\"detail\":\"" + escape(detail) + "\",\"elapsed_ms\":" + elapsedMs + "}");
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }
}
