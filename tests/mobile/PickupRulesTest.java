package dev.pixelprobe.mobile;

import org.json.JSONArray;
import org.json.JSONObject;
import static dev.pixelprobe.mobile.PickupConversation.*;

public final class PickupRulesTest {
    public static void main(String[] args) throws Exception {
        var reply = new ReplyWindow();
        var transport = new Object();
        var prior = new Arrangement(new Place("京都駅",null,1,"","八条口"),
                Kind.PICKUP, new ArrivalDelay(10),"","");
        reply.open(transport, new ReplyWindow.Turn(new Question(QuestionPurpose.ARRANGEMENT,""),
                   Stage.CONFIRMATION, prior), 0);
        reply.speech(0);
        reply.caption(transport,"でも、二階です。",0);
        reply.endInput();
        var fields = new JSONObject().put("field","floor").put("evidence","二階").put("op","set").put("number",2);
        var response = new JSONObject().put("reply","correction").put("changes",new JSONArray().put(fields));
        if (reply.completed(transport,ReplyWindow.InputCompletion.CONNECTION_CLOSED) != null)
            throw new AssertionError("Connection close became completion evidence");
        var answer = PickupFacts.assess(response, reply.completed(transport,ReplyWindow.InputCompletion.TRANSCRIPT_COMPLETE),
                                       text -> text);
        if (!(answer instanceof Correction correction) || correction.arrangement().place().floor()!=2
                || !correction.arrangement().timing().equals(new ArrivalDelay(10)))
            throw new AssertionError("Japanese floor evidence changed: " + answer);
        fuzzNumericEvidence(transport, reply.turn());
        System.out.println("Japanese evidence and reply completion passed without Android or WebSocket classes.");
    }

    private static void fuzzNumericEvidence(Object transport, ReplyWindow.Turn turn) throws Exception {
        var random = new java.util.Random(5284);
        for (int trial = 0; trial < 128; trial++) {
            int digit = 1 + random.nextInt(9);
            int number = 10 * (1 + random.nextInt(9)) + digit;
            String floor = "地下" + number + "階";
            String terminal = "第" + number + "ターミナル";
            String clock = "午後" + digit + "時半";
            String interval = number + "分くらいの間隔";
            numericCase(transport, turn, floor, digit + "階", "floor", digit, "", "", false);
            numericCase(transport, turn, floor, number + "階", "floor", number, "", "", false);
            numericCase(transport, turn, floor, floor, "floor", -number, "", "", true);
            numericCase(transport, turn, terminal, digit + "ターミナル", "terminal", digit, "", "", false);
            numericCase(transport, turn, terminal, terminal, "terminal", number, "", "", true);
            numericCase(transport, turn, clock, digit + "時", "timing", 0, "clock", "0" + digit + ":00", false);
            numericCase(transport, turn, clock, clock, "timing", 0, "clock", (digit + 12) + ":30", true);
            numericCase(transport, turn, interval, number + "分くらい", "timing", number, "arrival_delay", "", false);
            numericCase(transport, turn, interval, interval, "timing", number, "interval", "", true);
        }
        var window = new ReplyWindow();
        window.open(transport, turn, 0);
        window.speech(1);
        window.caption(transport,"2。1階です",2);
        window.endInput();
        if (PickupFacts.localCorrection(window.observed(transport)) != Unclear.INSTANCE)
            throw new AssertionError("Joined numbers across a sentence boundary");
    }

    private static void numericCase(Object transport, ReplyWindow.Turn turn, String source, String evidence,
                                    String field, int value, String kind, String clock, boolean accept) throws Exception {
        var window = new ReplyWindow();
        window.open(transport, turn, 0);
        window.speech(1);
        window.caption(transport, source + "です。", 2);
        window.endInput();
        var change = new JSONObject().put("field", field).put("op", "set")
                .put("evidence", evidence).put("number", value).put("value", kind).put("ja", clock);
        var response = new JSONObject().put("reply","correction").put("changes",new JSONArray().put(change));
        var decision = PickupFacts.assess(response, window.completed(transport,
                ReplyWindow.InputCompletion.TRANSCRIPT_COMPLETE), text -> text);
        if ((decision instanceof Correction) != accept)
            throw new AssertionError("Seed 5284: " + source + " → " + evidence + " " + decision);
    }
}
