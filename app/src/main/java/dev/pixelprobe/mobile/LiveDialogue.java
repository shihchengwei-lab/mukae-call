package dev.pixelprobe.mobile;

import dev.pixelprobe.ProbeSession;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.function.Consumer;
import org.json.JSONObject;

/** One duplex socket for the lifetime of the connected SIM call. */
final class LiveDialogue implements ProbeSession.LiveAudio, AutoCloseable {
    /** The phone that owns the call. It answers each request once, on any thread. */
    interface PhoneKeys {
        void press(String keys, Consumer<String> done) throws Exception;
    }

    private final LiveSocket socket;
    private final PhoneKeys phone;
    private final LivePlayback output = new LivePlayback();
    private final ByteArrayOutputStream beforeReady = new ByteArrayOutputStream();
    private final HotelReplyNotes notes = new HotelReplyNotes();
    private enum Phase { STARTING, TALKING, FAILED }
    private Phase phase = Phase.STARTING;
    LiveDialogue(OpenAiApi api, String key, String notice, PhoneKeys phone) throws Exception {
        this.phone = phone;
        JSONObject request = api.sessionStart(
                "宿泊者に代わってホテルへ電話するAIです。フロントの挨拶を聞いてから、代理のAIであることと送迎の用件、音声をOpenAIで処理することを簡潔に伝えてください。"
                + "到着連絡の資料にあるホテル指定の乗り場、予約者名、予約番号、人数、荷物を伝え、お迎えをお願いします。"
                + "予約者名は資料のローマ字のとおりに読み、綴りを聞かれたらアルファベットを一文字ずつ伝えてください。"
                + "自動音声に番号を押すよう案内されたら、案内された番号だけを押す作業を依頼してください。案内されていない番号や、予約番号・カード番号などを押してはいけません。"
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
        else if (type.equals("response.event")) keysRequested(event);
    }

    /** A request to press keys goes to the phone. Anything else the backend calls is refused. */
    private void keysRequested(JSONObject envelope) {
        KeyCall call = KeyCall.parse(envelope);
        if (call == null) return;
        DialKeys keys = call.getKeys();
        if (keys == null) {
            answer(call, KeyOutcome.REFUSED);
            return;
        }
        try {
            phone.press(keys.getText(), outcome -> answer(call, outcome));
        } catch (Exception unreachable) {
            answer(call, KeyOutcome.NO_PHONE);
        }
    }

    private void answer(KeyCall call, String outcome) {
        JSONObject output = call.answer(outcome == null || outcome.length() > 200 ? KeyOutcome.NO_PHONE : outcome);
        if (output == null) return;
        try {
            socket.sendEvent(output);
            socket.sendEvent(KeyCall.carryOn());
        } catch (Exception lost) {
            // A lost connection fails the session through the socket's own callbacks.
        }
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
