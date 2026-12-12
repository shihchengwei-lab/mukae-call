package dev.pixelprobe.mobile;

import dev.pixelprobe.ProbeSession;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import org.json.JSONObject;

/** One duplex socket for the lifetime of the connected SIM call. */
final class LiveDialogue implements ProbeSession.LiveAudio, AutoCloseable {
    private final LiveSocket socket;
    private final LivePlayback output = new LivePlayback();
    private final ByteArrayOutputStream beforeReady = new ByteArrayOutputStream();
    private final HotelReplyNotes notes = new HotelReplyNotes();
    private enum Phase { STARTING, TALKING, FAILED }
    private Phase phase = Phase.STARTING;
    LiveDialogue(OpenAiApi api, String key, String notice) throws Exception {
        JSONObject request = api.sessionStart(
                "宿泊者に代わってホテルへ電話するAIです。フロントの挨拶を聞いてから、代理のAIであることと送迎の用件、音声をOpenAIで処理することを簡潔に伝えてください。"
                + "到着連絡の資料にあるホテル指定の乗り場、予約者名、予約番号、人数、荷物を伝え、お迎えをお願いします。"
                + "乗り場を提案せず、待ち時間は先方が言わなければ尋ねません。相手が話し始めたら聞いてください。"
                + "挨拶や相づちを承諾と扱わず、先方の手配や変更は復唱してください。"
                + "用件が済んだら「ありがとうございます。内容に訂正がなければ、お電話をお切りいただけますか」と伝えて待ってください。"
                + "沈黙や相づちに催促は不要です。訂正や質問があれば応じてください。"
                + "\n到着連絡の資料：" + JSONObject.quote(notice));
        socket = new LiveSocket(api.model(), key, request) {
            @Override public void onSessionStarted() throws IOException { sessionStarted(); }
            @Override public void onSessionFailure() { transportFailed(); }
            @Override public void onEvent(String type, JSONObject event) throws Exception {
                receive(type, event);
            }
        };
    }

    @Override public synchronized void open() {
        output.start(System.nanoTime());
        socket.connect();
    }

    private synchronized void sessionStarted() throws IOException {
        if (phase != Phase.STARTING) return;
        output.tick(System.nanoTime(), true);
        phase = Phase.TALKING;
    }

    private synchronized void transportFailed() {
        phase = Phase.FAILED;
    }

    private synchronized void receive(String type, JSONObject event) throws Exception {
        if (type.equals("session.input_transcript.delta")) notes.caption(event.getString("delta"));
        else if (phase == Phase.TALKING && type.equals("session.output_audio.delta"))
            output.queue(LiveSocket.audio(event));
    }

    @Override public void capture(byte[] pcm, int length) throws Exception {
        byte[] greeting;
        synchronized (this) {
            if (phase == Phase.FAILED) return;
            if (phase == Phase.STARTING || !socket.ready()) {
                if (beforeReady.size() + length > 192000) throw new IOException("Greeting buffer full");
                beforeReady.write(pcm, 0, length);
                return;
            }
            greeting = beforeReady.size() == 0 ? null : beforeReady.toByteArray();
            beforeReady.reset();
        }
        try {
            if (greeting != null) {
                for (int offset = 0; offset < greeting.length; offset += 6400) {
                    byte[] block = java.util.Arrays.copyOfRange(greeting, offset, Math.min(greeting.length, offset + 6400));
                    socket.append(block, block.length);
                }
            }
            if (length > 0) socket.append(pcm, length);
        } catch (Exception failure) {
            transportFailed();
            throw failure;
        }
    }

    @Override public synchronized byte[] playback() {
        return output.next();
    }

    @Override public void tick() throws IOException {
        synchronized (this) {
            if (phase == Phase.FAILED || (phase == Phase.TALKING && socket.failure() != null)) throw new IOException("GPT-Live connection failed");
            if (phase == Phase.STARTING) output.tick(System.nanoTime(), false);
            if (phase != Phase.TALKING || beforeReady.size() == 0) return;
        }
        try { capture(new byte[0], 0); }
        catch (Exception failure) { throw new IOException("Greeting upload failed", failure); }
    }


    // Captions cannot prove that a complete readback reached the hotel.
    synchronized String report(ProbeSession.LiveEnd end) {
        return notes.pendingReport(switch (end) {
            case AUDIO_FAILED -> PickupConversation.PendingReason.AUDIO_INTERRUPTED;
            case CANCELLED -> PickupConversation.PendingReason.CALL_AUDIO_CANCELLED;
            case CALL_MODE_LOST -> PickupConversation.PendingReason.CALL_MODE_LOST;
        });
    }

    @Override public void close() throws IOException { socket.shutdown(); }
}
