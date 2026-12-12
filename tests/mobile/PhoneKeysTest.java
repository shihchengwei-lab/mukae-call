package dev.pixelprobe.mobile;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;
import org.json.JSONObject;

/** The agent's request to press keys, from GPT-Live's function call to its answer. Only a loopback socket is opened. */
public final class PhoneKeysTest {
    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    static JSONObject call(String id, String name, String arguments) throws Exception {
        return new JSONObject().put("type", "response.event").put("delegation_id", "item_delegation_1")
                .put("event", new JSONObject().put("type", "response.output_item.done").put("item", new JSONObject()
                        .put("type", "function_call").put("call_id", id).put("name", name).put("arguments", arguments)));
    }

    /** A loopback stand-in for GPT-Live: it starts the session, asks for two function calls and records the rest. */
    private static final class Menu extends WebSocketServer {
        final CountDownLatch started = new CountDownLatch(1), answered = new CountDownLatch(4);
        final List<JSONObject> received = new ArrayList<>();
        JSONObject startup;

        Menu() {
            super(new InetSocketAddress("127.0.0.1", 0), 1);
            setReuseAddr(true);
        }

        @Override public void onMessage(WebSocket conn, String text) {
            var event = new JSONObject(text);
            if (event.getString("type").equals("session.start")) {
                startup = event;
                conn.send("{\"type\":\"session.started\",\"session\":{\"model\":\"gpt-live-1.1\"}}");
                try {
                    conn.send(call("call_1", KeyCall.TOOL, "{\"keys\":\"２\"}").toString());
                    conn.send(call("call_2", "pay_deposit", "{\"amount\":1}").toString());
                } catch (Exception e) { throw new AssertionError(e); }
            } else if (!event.getString("type").equals("session.input_audio.append")) {
                synchronized (received) { received.add(event); }
                answered.countDown();
            }
        }

        @Override public void onOpen(WebSocket conn, ClientHandshake handshake) {}
        @Override public void onClose(WebSocket conn, int code, String reason, boolean remote) {}
        @Override public void onMessage(WebSocket conn, ByteBuffer bytes) {}
        @Override public void onError(WebSocket conn, Exception error) {}
        @Override public void onStart() { started.countDown(); }
    }

    public static void main(String[] args) throws Exception {
        var ok = KeyCall.parse(call("c", KeyCall.TOOL, "{\"keys\":\" 1 # \"}"));
        check(ok != null && ok.getKeys() != null && ok.getKeys().getText().equals("1#"), "Valid request not read");
        for (String arguments : new String[]{"{\"keys\":\"12345\"}", "{\"keys\":\"1a\"}", "{\"keys\":\"\"}", "{}", "not json",
                "{\"keys\":[1]}", "{\"keys\":" + "[".repeat(5000) + "]".repeat(5000) + "}"}) {
            var refused = KeyCall.parse(call("c", KeyCall.TOOL, arguments));
            check(refused != null && refused.getKeys() == null, "Accepted keys from " + arguments.substring(0, Math.min(40, arguments.length())));
        }
        check(KeyCall.parse(call("c", "transfer", "{\"keys\":\"1\"}")).getKeys() == null, "Another tool's call pressed keys");
        check(KeyCall.parse(call("", KeyCall.TOOL, "{\"keys\":\"1\"}")) == null, "A call without an id was read");
        check(KeyCall.parse(new JSONObject().put("type", "response.event").put("event", new JSONObject()
                .put("type", "response.output_text.delta"))) == null, "A text event was read as a call");
        var first = ok.answer("Pressed 1#.");
        check(first != null && first.getJSONObject("item").getString("call_id").equals("c")
                && first.getJSONObject("item").getString("type").equals("function_call_output")
                && ok.answer("again") == null, "A call was answered twice");

        var server = new Menu();
        server.start();
        check(server.started.await(5, TimeUnit.SECONDS), "Loopback server did not start");
        var pressed = new ArrayList<String>();
        var live = new LiveDialogue(new OpenAiApi(new android.content.Context()), "offline", "架空旅館", (keys, done) -> {
            synchronized (pressed) { pressed.add(keys); }
            done.accept("Pressed " + keys + ".");
            done.accept("A late second answer.");
        });
        var field = LiveDialogue.class.getDeclaredField("socket");
        field.setAccessible(true);
        var socket = (LiveSocket) field.get(live);
        var uri = org.java_websocket.client.WebSocketClient.class.getDeclaredField("uri");
        uri.setAccessible(true);
        uri.set(socket, URI.create("ws://127.0.0.1:" + server.getPort() + "/v1/live/sessions"));
        try {
            live.open();
            check(server.answered.await(5, TimeUnit.SECONDS), "The function calls were not answered: " + server.received);
            Thread.sleep(200);
            var tools = server.startup.getJSONObject("session").getJSONObject("delegation").getJSONObject("responses").getJSONArray("tools");
            check(tools.length() == 1 && tools.getJSONObject(0).getString("name").equals(KeyCall.TOOL), "Wrong tools offered");
            synchronized (server.received) {
                check(server.received.size() == 4, "Expected two outputs and two continues: " + server.received);
                var one = server.received.get(0).getJSONObject("item");
                var two = server.received.get(2).getJSONObject("item");
                check(one.getString("call_id").equals("call_1") && one.getString("output").equals("Pressed 2.")
                        && server.received.get(1).getString("type").equals("response.create"), "Key press was not answered once");
                check(two.getString("call_id").equals("call_2") && two.getString("output").equals(KeyOutcome.REFUSED)
                        && server.received.get(3).getString("type").equals("response.create"), "Another tool was not refused");
            }
            synchronized (pressed) { check(pressed.equals(List.of("2")), "Phone got the wrong keys: " + pressed); }
        } finally {
            live.close();
            server.stop(500);
        }
        System.out.println("Phone keys passed.");
    }
}
