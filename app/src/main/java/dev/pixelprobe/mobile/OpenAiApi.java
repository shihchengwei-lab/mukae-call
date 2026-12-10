package dev.pixelprobe.mobile;

import android.content.Context;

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
                        .put("output", new JSONObject().put("voice", "marin")));
        return new JSONObject().put("type", "session.start").put("session", session);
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
