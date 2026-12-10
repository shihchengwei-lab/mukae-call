package dev.pixelprobe.mobile;

import dev.pixelprobe.ProbeSession;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.function.BiConsumer;
import org.json.JSONObject;

import static dev.pixelprobe.mobile.PickupConversation.PendingReason;

/** One duplex socket for the lifetime of the connected SIM call. */
final class LiveDialogue implements ProbeSession.LiveAudio, AutoCloseable {
    private final OpenAiLive.LiveSocket socket;
    private final LivePlayback output = new LivePlayback();
    private final ByteArrayOutputStream beforeReady = new ByteArrayOutputStream();
    private final OpenAiApi api;
    private final String key;
    private final HotelReplyNotes notes = new HotelReplyNotes();
    private final BiConsumer<String, String> observer;

    LiveDialogue(OpenAiApi api, String key, String notice) throws Exception {
        this(api, key, notice, (type, delta) -> {});
    }

    LiveDialogue(OpenAiApi api, String key, String notice, BiConsumer<String, String> observer) throws Exception {
        this.api = api;
        this.key = key;
        this.observer = observer;
        JSONObject request = api.speechClip();
        request.getJSONObject("session").put("instructions",
                "日本のホテルのフロントへ宿泊者に代わって電話しています。まず挨拶を最後まで聞き、自然な日本語で話してください。"
                + "挨拶の後、まず宿泊者の代理のAIであることと送迎の用件を一文で伝え、音声をOpenAIで処理することを簡潔に告げ、次の到着連絡の内容を正確に伝えてください。"
                + "相手の話を聞き、自然な間で応対してください。"
                + "挨拶、相づちや聞き返しを送迎の承諾にしない。迎えが可能か聞き、必要なら不明点を一度だけ尋ねます。"
                + "待ち時間を言わなければ質問不要。具体的な手配は復唱し、お礼の後は黙る。本人との通話を希望されたらお礼を述べる。"
                + "\n到着連絡の資料：" + JSONObject.quote(notice));
        socket = new OpenAiLive.LiveSocket(api.model(), key, request) {
            @Override void onEvent(String type, JSONObject event) throws Exception {
                receive(type, event);
            }
        };
    }

    @Override public synchronized void open() {
        output.start(System.nanoTime());
        socket.connect();
    }

    private synchronized void receive(String type, JSONObject event) throws Exception {
        if (type.equals("session.input_transcript.delta")) {
            String delta = event.getString("delta");
            observer.accept(type, delta);
            notes.caption(delta);
        } else if (type.equals("session.output_transcript.delta")) {
            observer.accept(type, event.getString("delta"));
        } else if (type.equals("session.output_audio.delta")) {
            output.queue(OpenAiLive.audio(event));
        }
    }

    @Override public synchronized boolean takeDownlink(byte[] pcm, int length) throws Exception {
        if (OpenAiLive.speechEnergy(pcm, length)) notes.hotelVoice();
        if (!socket.ready()) {
            if (beforeReady.size() + length > 192000) throw new IOException("Greeting buffer full");
            beforeReady.write(pcm, 0, length);
            return true;
        }
        if (beforeReady.size() > 0) {
            byte[] greeting = beforeReady.toByteArray();
            beforeReady.reset();
            for (int offset = 0; offset < greeting.length; offset += 6400) {
                byte[] block = java.util.Arrays.copyOfRange(greeting, offset, Math.min(greeting.length, offset + 6400));
                socket.append(block, block.length);
            }
        }
        socket.append(pcm, length);
        return true;
    }

    @Override public void capture(byte[] pcm, int length) throws Exception { takeDownlink(pcm, length); }
    @Override public synchronized byte[] playback() {
        byte[] frame = output.next();
        if (frame != null && OpenAiLive.speechEnergy(frame, frame.length)) notes.agentVoice();
        return frame;
    }

    @Override public synchronized void playbackDrained() {
        output.playedOut();
        if (output.drained()) notes.agentDrained();
    }

    @Override public synchronized void tick() throws IOException {
        if (socket.failure() != null) throw new IOException(socket.failure());
        output.tick(System.nanoTime(), socket.ready());
    }

    // Only the carrier, cancellation or the hardware watchdog ends the audio loop.
    // Captions cannot prove that a complete readback reached the hotel.
    String finish() throws Exception {
        HotelReplyNotes.Snapshot captured;
        synchronized (this) { captured = notes.snapshot(); }
        if (captured.localOnly()) return captured.pendingReport();
        if (!captured.text().isEmpty() && !captured.text().matches("[はいハイ\\s、。！？?!.,]+")) {
            var reply = ReplyWindow.observedDialogue(captured.text());
            var result = api.assess(key, reply);
            if (result instanceof PickupConversation.Handoff handoff) return handoff.reason.report();
            if (result instanceof PickupConversation.Details || result instanceof PickupConversation.Correction)
                return PendingReason.READBACK_UNVERIFIED.report();
        }
        return PendingReason.ARRANGEMENT_UNCONFIRMED.report();
    }

    @Override public void close() throws IOException { socket.shutdown(); }
}
