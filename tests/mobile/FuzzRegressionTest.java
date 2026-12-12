package dev.pixelprobe.mobile;

import java.util.Random;
import org.json.JSONObject;

/** Bugs that fuzzing found, kept as regression checks, plus a short seeded fuzz of the socket. No socket is opened. */
public final class FuzzRegressionTest {
    private static final class Socket extends LiveSocket {
        Error thrown;

        Socket() {
            super("gpt-live-1.1", "offline", new JSONObject());
        }

        @Override public void onEvent(String type, JSONObject event) {
            if (thrown != null) throw thrown;
        }
    }

    private static boolean brokenText(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c) && (i + 1 == text.length() || !Character.isLowSurrogate(text.charAt(++i)))) return true;
            if (Character.isLowSurrogate(c)) return true;
        }
        return false;
    }

    public static void main(String[] args) throws Exception {
        // 1. Android's org.json overflows the stack on deeply nested JSON. The read thread must not die silently.
        var socket = new Socket();
        socket.thrown = new StackOverflowError();
        socket.onMessage("{\"type\":\"session.output_audio.delta\"}");
        if (!"Invalid GPT-Live response".equals(socket.failure()))
            throw new AssertionError("A stack overflow while parsing was not reported: " + socket.failure());
        var nested = new Socket();
        nested.onMessage("{\"type\":\"x\",\"a\":" + "[".repeat(65_000) + "]".repeat(65_000) + "}");
        if (nested.failure() == null) throw new AssertionError("Deeply nested message was accepted");

        // 2. The 4000-character caption limit must not keep half of an emoji.
        var notes = new HotelReplyNotes();
        notes.caption("a".repeat(3999));
        notes.caption("😀 next");
        if (brokenText(notes.pendingReport())) throw new AssertionError("Caption limit split a character");
        var exact = new HotelReplyNotes();
        exact.caption("a".repeat(3998));
        exact.caption("😀");
        if (!exact.pendingReport().contains("😀")) throw new AssertionError("A character that fits was dropped");

        // 3. Seeded fuzz: no input escapes onMessage, and the first failure reason never changes.
        String[] types = {"session.started", "session.closed", "error", "session.output_audio.delta",
                "session.input_transcript.delta", "", "x"};
        for (int seed = 0; seed < 2000; seed++) {
            var random = new Random(seed);
            var fuzzed = new Socket();
            String first = null;
            for (int step = 0; step < 20; step++) {
                String message = switch (random.nextInt(6)) {
                    case 0 -> null;
                    case 1 -> "{\"type\":";
                    case 2 -> "[" + random.nextInt() + "]";
                    case 3 -> new JSONObject().put("type", types[random.nextInt(types.length)]).toString();
                    case 4 -> "{\"type\":\"session.started\",\"session\":{\"model\":" + (random.nextBoolean() ? "\"gpt-live-1.1\"" : "7") + "}}";
                    default -> {
                        var chars = new StringBuilder();
                        for (int i = random.nextInt(40); i > 0; i--) chars.append((char) random.nextInt(0x3000));
                        yield chars.toString();
                    }
                };
                fuzzed.onMessage(message);
                if (first == null) first = fuzzed.failure();
                else if (!first.equals(fuzzed.failure())) throw new AssertionError("Seed " + seed + ": failure reason changed");
            }
        }
        System.out.println("Fuzz regressions passed");
    }
}
