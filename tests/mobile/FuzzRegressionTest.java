package dev.pixelprobe.mobile;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;
import org.json.JSONObject;

/** Bugs that fuzzing found, kept as regression checks, plus a short seeded fuzz of the socket. Only a loopback socket is opened. */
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

    /** A loopback stand-in for GPT-Live that sends one text message as soon as a client connects. */
    private static final class OneMessage extends WebSocketServer {
        final String message;
        final CountDownLatch started = new CountDownLatch(1);

        OneMessage(String message) {
            super(new InetSocketAddress("127.0.0.1", 0), 1);
            this.message = message;
            setReuseAddr(true);
        }

        @Override public void onOpen(WebSocket conn, ClientHandshake handshake) { conn.send(message); }
        @Override public void onClose(WebSocket conn, int code, String reason, boolean remote) {}
        @Override public void onMessage(WebSocket conn, String text) {}
        @Override public void onMessage(WebSocket conn, ByteBuffer bytes) {}
        @Override public void onError(WebSocket conn, Exception error) {}
        @Override public void onStart() { started.countDown(); }
    }

    /**
     * Something is thrown out of the real read thread, which the library does not catch.
     * The session must end as failed, nothing may escape the thread, and no socket thread may stay.
     */
    private static void readThreadThrows(Error error) throws Exception {
        var server = new OneMessage("{\"type\":\"session.output_audio.delta\"}");
        server.start();
        if (!server.started.await(5, TimeUnit.SECONDS)) throw new AssertionError("Loopback server did not start");
        var socket = new Socket();
        socket.thrown = error;
        var uri = org.java_websocket.client.WebSocketClient.class.getDeclaredField("uri");
        uri.setAccessible(true);
        uri.set(socket, URI.create("ws://127.0.0.1:" + server.getPort() + "/v1/live/sessions"));
        List<Throwable> escaped = new ArrayList<>();
        Thread.setDefaultUncaughtExceptionHandler((thread, thrown) -> { synchronized (escaped) { escaped.add(thrown); } });
        try {
            socket.connect();
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (socket.failure() == null && System.nanoTime() < until) Thread.sleep(10);
            if (!"GPT-Live connection failed".equals(socket.failure()))
                throw new AssertionError(error.getClass().getSimpleName() + " on the read thread was not reported: " + socket.failure());
            while (socketThreads() > 0 && System.nanoTime() < until) Thread.sleep(10);
            if (socketThreads() > 0) throw new AssertionError("Socket threads still running after the read thread stopped");
            synchronized (escaped) {
                if (!escaped.isEmpty()) throw new AssertionError("A throwable left the read thread: " + escaped.get(0));
            }
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(null);
            server.stop(500);
        }
    }

    private static long socketThreads() {
        return Thread.getAllStackTraces().keySet().stream().filter(thread -> thread.isAlive()
                && (thread.getName().startsWith("WebSocketConnectReadThread") || thread.getName().startsWith("WebSocketWriteThread"))).count();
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
        // 1. Android's org.json overflows the stack on deeply nested JSON, and the Error used to end
        //    the read thread with the call still running. Deep nesting is now refused before parsing,
        //    and anything thrown out of the read thread ends the session.
        var nested = new Socket();
        nested.onMessage("{\"type\":\"x\",\"a\":" + "[".repeat(65_000) + "]".repeat(65_000) + "}");
        if (!"Invalid GPT-Live response".equals(nested.failure())) throw new AssertionError("Deeply nested message was accepted");
        var shallow = new Socket();
        shallow.onMessage("{\"type\":\"x\",\"text\":\"" + "[{".repeat(100) + "\",\"a\":[[[{}]]]}");
        if (shallow.failure() != null) throw new AssertionError("Brackets inside a string were counted as nesting");
        readThreadThrows(new StackOverflowError());
        readThreadThrows(new OutOfMemoryError("test"));

        // 2. The 4000-character caption limit must not keep half of an emoji.
        var notes = new HotelReplyNotes();
        notes.caption("a".repeat(3999));
        notes.caption("😀 next");
        if (brokenText(notes.pendingReport())) throw new AssertionError("Caption limit split a character");
        var exact = new HotelReplyNotes();
        exact.caption("a".repeat(3998));
        exact.caption("😀");
        if (!exact.pendingReport().contains("😀")) throw new AssertionError("A character that fits was dropped");
        var split = new WholeCharacters(10);
        split.append("a\uD83D");
        split.append("\uDE00b");
        if (!split.toString().equals("a😀b")) throw new AssertionError("An emoji split across two pieces was not joined");
        var lone = new WholeCharacters(10);
        lone.append("\uDE00x\uD83Dy\uD83D");
        if (!lone.toString().equals("\uFFFDx\uFFFDy")) throw new AssertionError("A lone half was stored: " + lone);
        var pieces = new Random(7);
        for (int round = 0; round < 2000; round++) {
            var text = new WholeCharacters(1 + pieces.nextInt(60));
            for (int piece = pieces.nextInt(8); piece > 0; piece--) {
                var chars = new StringBuilder();
                for (int i = pieces.nextInt(12); i > 0; i--)
                    chars.append(pieces.nextInt(4) == 0 ? (char) (0xD800 + pieces.nextInt(0x800)) : (char) pieces.nextInt(0x100));
                text.append(chars);
            }
            if (brokenText(text.toString())) throw new AssertionError("Round " + round + " stored half a character");
        }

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
