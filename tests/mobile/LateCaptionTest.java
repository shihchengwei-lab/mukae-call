package dev.pixelprobe.mobile;

import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;

/** Replay the callback order in a dedicated JVM. No socket is opened. */
public final class LateCaptionTest {
    private static Object field(LiveDialogue live, String name) throws Exception {
        var field = LiveDialogue.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(live);
    }

    private static void caption(LiveSocket socket, String text) throws Exception {
        socket.onMessage(new JSONObject().put("type", "session.input_transcript.delta")
                .put("delta", text).toString());
    }

    public static void main(String[] args) throws Exception {
        var requests = new AtomicInteger();
        URL.setURLStreamHandlerFactory(protocol -> protocol.equals("https") ? new URLStreamHandler() {
            @Override protected URLConnection openConnection(URL url) {
                requests.incrementAndGet();
                throw new AssertionError("Unexpected outbound request " + requests.get() + " to " + url.getPath());
            }
        } : null);
        var live = new LiveDialogue(new OpenAiApi(new android.content.Context()), "offline", "架空旅館",
                (keys, done) -> done.accept(KeyOutcome.NOT_CONNECTED));
        var socket = (LiveSocket) field(live, "socket");
        var output = (LivePlayback) field(live, "output");
        byte[] voice = new byte[320];
        java.util.Arrays.fill(voice, (byte) 16);
        live.capture(voice, voice.length); // Hotel greeting; caption delayed.
        output.start(System.nanoTime());
        socket.onMessage("{\"type\":\"session.started\",\"session\":{\"model\":\"gpt-live-1.1\"}}");
        output.queue(voice);
        if (live.playback() == null) throw new AssertionError("Opening did not play");
        live.capture(voice, voice.length); // Next hotel answer, after playback.
        caption(socket, "青葉ホテルでございます。");
        caption(socket, "二階でお待ちください。");
        String report = live.report(dev.pixelprobe.ProbeSession.LiveEnd.CALL_MODE_LOST);
        if (requests.get() != 0 || !report.startsWith("待確認") || !report.contains("未核實")
                || !report.contains("青葉ホテルでございます。二階でお待ちください。")
                || !PickupConversation.hasCopyableJapanese(report))
            throw new AssertionError("Late captions escaped or local evidence was lost: " + report);
        String interrupted = live.report(dev.pixelprobe.ProbeSession.LiveEnd.AUDIO_FAILED);
        if (requests.get() != 0 || !interrupted.contains("連線未完整")
                || !interrupted.contains("二階でお待ちください。"))
            throw new AssertionError("Audio failure lost the local captions: " + interrupted);
        socket.onMessage("{\"type\":\"session.output_audio.delta\",\"delta\":\"AAAA\"}");
        if (live.playback() == null) throw new AssertionError("Missing model farewell audio");
        caption(socket, "すみません、三階です。");
        socket.onMessage("{\"type\":\"session.output_audio.delta\",\"delta\":\"AAAA\"}");
        if (live.playback() == null || !live.report(dev.pixelprobe.ProbeSession.LiveEnd.CALL_MODE_LOST).contains("三階です"))
            throw new AssertionError("Correction lost after farewell");
    }
}
