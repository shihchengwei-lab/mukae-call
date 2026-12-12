package dev.pixelprobe.mobile;

import dev.pixelprobe.MuLaw;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Base64;
import org.java_websocket.WebSocketImpl;
import org.java_websocket.drafts.Draft_6455;
import org.java_websocket.enums.ReadyState;
import org.java_websocket.enums.Role;
import org.json.JSONObject;

/** Replay the saved front desk and incoming packet schedule on one virtual 20 ms clock. */
public final class DialogueTimingReplay {
    private record Packet(int time, String levels) {}

    public static void main(String[] args) throws Exception {
        Path prefix = Path.of(args[0]);
        byte[] clerk = Files.readAllBytes(Path.of(prefix + "-in.pcm"));
        byte[] priorOutput = Files.readAllBytes(Path.of(prefix + "-out.pcm"));
        var packets = new ArrayDeque<Packet>();
        var voiced = new ArrayDeque<byte[]>();
        int cue = -1;
        for (String line : Files.readAllLines(Path.of(prefix + ".txt"))) {
            String[] fields = line.split(" ", 3);
            if (fields.length != 3) continue;
            switch (fields[1]) {
                case "interrupt" -> cue = Integer.parseInt(fields[0]);
                case "wire" -> packets.add(new Packet(Integer.parseInt(fields[0]), fields[2]));
                case "played" -> {
                    int pos = Integer.parseInt(fields[2]) * 16;
                    voiced.add(Arrays.copyOfRange(priorOutput, pos, pos + 320));
                }
            }
        }
        if (cue < 0 || packets.isEmpty() || voiced.isEmpty()) throw new AssertionError("Missing replay evidence");

        // No connect(), DNS, external host or key. Consume the library's real outgoing frame queue.
        var live = new LiveDialogue(new OpenAiApi(new android.content.Context()), "offline", "架空旅館",
                (keys, done) -> done.accept(KeyOutcome.NOT_CONNECTED));
        var sf = LiveDialogue.class.getDeclaredField("socket");
        sf.setAccessible(true);
        var socket = (LiveSocket) sf.get(live);
        var engine = (WebSocketImpl) socket.getConnection();
        var ready = WebSocketImpl.class.getDeclaredField("readyState");
        ready.setAccessible(true);
        ready.set(engine, ReadyState.OPEN);
        var pf = LiveDialogue.class.getDeclaredField("output");
        pf.setAccessible(true);
        ((LivePlayback) pf.get(live)).start(System.nanoTime());
        socket.onMessage(new JSONObject().put("type", "session.started")
                .put("session", new JSONObject().put("model", "gpt-live-1.1")).toString());
        var receiver = new Draft_6455();
        receiver.setParseMode(Role.SERVER);

        int firstClerk = -1, firstUpload = -1, lastPacket = -1, lastPlayEnd = -1, overlap = 0;
        for (int pos = 0; pos + 320 <= clerk.length; pos += 320) {
            int ms = pos / 16;
            byte[] input = Arrays.copyOfRange(clerk, pos, pos + 320);
            boolean interrupt = ms >= cue - 20 && LiveSocket.speechEnergy(input, input.length);
            if (interrupt && firstClerk < 0) firstClerk = ms;
            live.capture(input, input.length);
            ByteBuffer wire = engine.outQueue.remove();
            var frames = receiver.translateFrame(wire);
            if (frames.size() != 1 || !engine.outQueue.isEmpty()) throw new AssertionError("Wrong upload count");
            var message = new JSONObject(StandardCharsets.UTF_8.decode(frames.get(0).getPayloadData()).toString());
            if (!message.getString("type").equals("session.input_audio.append")
                    || !Arrays.equals(MuLaw.encode(input, input.length), Base64.getDecoder().decode(message.getString("audio"))))
                throw new AssertionError("Changed input at " + ms);
            if (interrupt && firstUpload < 0) firstUpload = ms;

            while (!packets.isEmpty() && packets.peek().time <= ms) {
                Packet packet = packets.remove();
                byte[] pcm = new byte[320 * packet.levels.length()];
                for (int i = 0; i < packet.levels.length(); i++) {
                    if (packet.levels.charAt(i) == '1') {
                        System.arraycopy(voiced.remove(), 0, pcm, i * 320, 320);
                        lastPacket = packet.time;
                    }
                }
                socket.onMessage(new JSONObject().put("type","session.output_audio.delta")
                        .put("delta",Base64.getEncoder().encodeToString(MuLaw.encode(pcm,pcm.length))).toString());
            }
            live.tick();
            byte[] play = live.playback();
            if (play != null && LiveSocket.speechEnergy(play,play.length)) {
                lastPlayEnd = ms + 20;
                if (interrupt) overlap += 20;
            }
        }
        // Zero padding in the historical tail may be logged after the last capture tick.
        if (!voiced.isEmpty() || packets.stream().anyMatch(p -> p.levels.contains("1"))
                || firstClerk < 0 || lastPacket < firstClerk || lastPlayEnd < lastPacket)
            throw new AssertionError("Incomplete replay");
        System.out.printf("Virtual clock ms: first clerk voice=%d, outbound frame queued=%d, last voiced packet=%d, "
                + "last voiced frame played through=%d, overlap=%d%n",firstClerk,firstUpload,lastPacket,lastPlayEnd,overlap);
    }
}
