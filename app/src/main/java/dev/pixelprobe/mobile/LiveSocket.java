package dev.pixelprobe.mobile;

import android.util.Base64;
import dev.pixelprobe.MuLaw;
import org.java_websocket.WebSocketImpl;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.drafts.Draft_6455;
import org.java_websocket.handshake.ServerHandshake;
import org.json.JSONObject;

import java.io.IOException;
import java.net.Socket;
import java.net.URI;
import java.util.Collections;

/** GPT-Live wire protocol and its 8 kHz call audio format. */
abstract class LiveSocket extends WebSocketClient {
    private static final URI ENDPOINT = URI.create("wss://api.openai.com/v1/live/sessions");
    private final JSONObject startup;
    private final String model;
    private volatile String failure;
    private volatile boolean started;
    private volatile boolean requestedClose;

    LiveSocket(String model, String key, JSONObject startup) {
        super(ENDPOINT, new Draft_6455(Collections.emptyList(), 131072),
                Collections.singletonMap("Authorization", "Bearer " + key), 8000);
        this.startup = startup;
        this.model = model;
    }

    @Override public void onOpen(ServerHandshake handshake) {
        if (requestedClose) close();
        else send(startup.toString());
    }

    @Override public void onMessage(String message) {
        try {
            JSONObject event = new JSONObject(message);
            String type = event.getString("type");
            switch (type) {
                case "session.started":
                    if (!model.equals(event.getJSONObject("session").getString("model"))) {
                        fail("Unexpected GPT-Live model");
                        return;
                    }
                    onSessionStarted();
                    started = true;
                    break;
                case "session.closed":
                    if (!requestedClose) fail("GPT-Live ended before the call finished");
                    break;
                case "error":
                    fail("GPT-Live reported an error");
                    break;
                default:
                    onEvent(type, event);
            }
        } catch (Exception error) {
            fail(error instanceof IOException ? error.getMessage() : "Invalid GPT-Live response");
        }
    }

    void onSessionStarted() throws Exception {}
    void onSessionFailure() {}

    abstract void onEvent(String type, JSONObject event) throws Exception;

    public void append(byte[] pcm, int length) throws Exception {
        requireReady();
        WebSocketImpl connection = (WebSocketImpl) getConnection();
        if (connection.outQueue.size() >= 50) throw new IOException("Audio upload is delayed");
        String encoded = Base64.encodeToString(MuLaw.encode(pcm, length), Base64.NO_WRAP);
        send(new JSONObject().put("type", "session.input_audio.append").put("audio", encoded).toString());
    }

    public boolean ready() {
        return failure == null && started && isOpen();
    }

    String failure() { return failure; }

    private void requireReady() throws IOException {
        if (!ready()) {
            throw new IOException(failure == null ? "GPT-Live is not ready" : failure);
        }
    }

    @Override public void onClose(int code, String reason, boolean remote) {
        if (!requestedClose) fail("GPT-Live connection ended");
    }

    @Override public void onError(Exception error) {
        fail("GPT-Live connection failed");
    }

    private void fail(String reason) {
        onSessionFailure();
        if (failure == null) failure = reason;
    }

    public void shutdown() throws IOException {
        requestedClose = true;
        close();
        Socket transport = getSocket();
        if (transport != null) transport.close();
    }

    static boolean speechEnergy(byte[] pcm, int length) {
        long energy = 0;
        for (int i = 0; i + 1 < length; i += 2) {
            int sample = (short)((pcm[i] & 255) | pcm[i+1] << 8);
            energy += (long)sample * sample;
        }
        return length >= 2 && energy >= (long)(length / 2) * 180 * 180;
    }

    static byte[] audio(JSONObject event) throws Exception {
        byte[] waveform = Base64.decode(event.getString("delta"), Base64.DEFAULT);
        if (waveform.length > 48000) throw new IOException("Voice frame too large");
        return MuLaw.decode(waveform);
    }
}
