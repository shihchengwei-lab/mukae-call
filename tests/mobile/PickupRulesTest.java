package dev.pixelprobe.mobile;

import org.json.JSONArray;
import org.json.JSONObject;
import static dev.pixelprobe.mobile.PickupConversation.*;

public final class PickupRulesTest {
    public static void main(String[] args) throws Exception {
        var reply = new ReplyWindow();
        var transport = new Object();
        var prior = new Arrangement(new Place("京都駅","京都站",null,1,"","","八条口","八條口"),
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
        System.out.println("Japanese evidence and reply completion passed without Android or WebSocket classes.");
    }
}
