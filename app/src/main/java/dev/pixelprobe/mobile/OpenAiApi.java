package dev.pixelprobe.mobile;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;


/** Builds the single duplex session request. */
final class OpenAiApi {
    private final JSONObject config;

    OpenAiApi(Context context) throws IOException, JSONException {
        try (InputStream asset = context.getAssets().open("config/openai-session.json")) {
            config = new JSONObject(read(asset));
        }
    }

    String model() throws JSONException {
        return config.getString("model");
    }

    JSONObject sessionStart(String instructions) throws JSONException {
        var session = new JSONObject().put("model", model()).put("store", false)
                .put("instructions", instructions)
                .put("audio", new JSONObject()
                        .put("format", new JSONObject().put("type", "audio/pcmu").put("rate", 8000))
                        .put("output", new JSONObject().put("voice", "marin")))
                .put("delegation", keyDelegation());
        return new JSONObject().put("type", "session.start").put("session", session);
    }

    /**
     * GPT-Live hands tool work to a Responses backend. Its only tool presses keys on the phone,
     * for a hotel's automated menu. The function call and its answer are read in {@link KeyCall}.
     */
    private JSONObject keyDelegation() throws JSONException {
        var keys = new JSONObject().put("type", "string").put("description",
                "Only the keys the voice menu asked for: 0-9, * or #, at most " + DialKeys.MAX_KEYS + ".");
        var tool = new JSONObject().put("type", "function").put("name", KeyCall.TOOL)
                .put("description", "Press keys on the phone during the call, when the hotel's automated voice menu asks for them.")
                .put("parameters", new JSONObject().put("type", "object")
                        .put("properties", new JSONObject().put("keys", keys))
                        .put("required", new JSONArray().put("keys")).put("additionalProperties", false));
        var backend = new JSONObject().put("model", config.getString("delegation_model"))
                .put("instructions", "Press only the keys the hotel's voice menu asked for. Never enter booking, card or other numbers.")
                .put("tools", new JSONArray().put(tool)).put("tool_choice", "auto").put("parallel_tool_calls", false);
        return new JSONObject().put("type", "responses").put("responses", backend);
    }

    private static String read(InputStream in) throws IOException {
        return new String(readBounded(in, 131072), StandardCharsets.UTF_8);
    }

    private static byte[] readBounded(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        for (int n; (n = in.read(buffer)) != -1;) {
            if (bytes.size() + n > limit) throw new IOException("Response too large");
            bytes.write(buffer, 0, n);
        }
        return bytes.toByteArray();
    }
}
