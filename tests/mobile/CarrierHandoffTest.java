package dev.pixelprobe.mobile;

import android.app.role.RoleManager;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.telecom.Call;
import android.telecom.TelecomManager;
import rikka.shizuku.Shizuku;

public final class CarrierHandoffTest {
    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        var telecom = new TelecomManager();
        var calls = PickupCalls.get(new Context() {
            @Override public <T> T getSystemService(Class<T> type) {
                return type.cast(type == TelecomManager.class ? telecom : new RoleManager());
            }
        });
        var stay = new Stay(new ArrivalRoute("demo", "Demo", "+81555622111", "テスト駅"), "Sample", "5284", 2, 0);
        var request = new PickupForm.Live(stay, "sk-" + "x".repeat(24), new byte[2], new byte[2]);
        var contact = calls.start(request);
        var audio = Shizuku.connection;
        audio.onServiceConnected(null, null);
        check(telecom.dials == 1, "Expected one SIM dial");
        audio.onServiceDisconnected(null);
        check(calls.activeContact() == contact, "Submitted SIM call lost before Telecom delivered control");
        check(calls.start(request) == null, "Second attempt accepted");
        audio.onServiceConnected(null, null);
        Handler.fire(45000);
        check(calls.busy() && contact.message().contains("電話畫面"), "Lost late call or missing phone-screen warning");

        Call call = new Call();
        call.details.address = telecom.address;
        call.details.sim = telecom.sim;
        call.details.state = Call.STATE_ACTIVE;
        call.details.marker = new Bundle();
        calls.telecomEvent(call, false, false);
        check(call.hangups == 0 && !calls.owns(call), "Unrelated call was touched");
        call.details.marker = telecom.marker;
        calls.telecomEvent(call, false, false);
        calls.telecomEvent(call, false, false);
        Handler.fire(8000);
        check(call.hangups == 1 && calls.busy() && contact.message().contains("電話畫面"), "Hangup not tracked");
        check(telecom.dials == 1 && IProbe.audio.starts == 0, "Redialed or started agent after audio loss");
        calls.telecomEvent(call, true, false);
        check(!calls.busy() && !contact.message().contains("電話畫面"), "Confirmed end still pending");

        // Receiving a Call handle says nothing about whether the hotel answered.
        for (boolean earlyControl : new boolean[]{true, false}) {
            var timedOut = calls.start(request);
            Shizuku.connection.onServiceConnected(null, null);
            call.details.marker = telecom.marker;
            call.details.state = Call.STATE_DIALING;
            if (earlyControl) calls.telecomEvent(call, false, false);
            int dials = telecom.dials, hangups = call.hangups;
            Handler.fire(45000);
            String unknown = PickupConversation.PendingReason.CONNECTION_TIMEOUT.report();
            check(calls.busy() && timedOut.report().equals(unknown) && calls.report().equals(unknown),
                    "Timer recorded a carrier verdict");
            call.details.state = Call.STATE_ACTIVE;
            calls.telecomEvent(call, false, false);
            Handler.fire(8000);
            check(call.hangups == hangups + 1 && IProbe.audio.starts == 0 && telecom.dials == dials
                    && timedOut.message().contains("電話畫面"), "Late active event restarted handoff or lost hangup");
            calls.telecomEvent(call, true, false);
            check(!calls.busy() && calls.report().equals(unknown), "Disconnect rewrote the timeout result");
        }

        int priorDials = telecom.dials, priorHangups = call.hangups;
        calls.start(request);
        Shizuku.connection.onServiceConnected(null, null);
        call.details.marker = telecom.marker;
        call.details.state = Call.STATE_DIALING;
        calls.telecomEvent(call, false, false);
        check(IProbe.audio.starts == 0, "Agent started during ringing");
        call.details.state = Call.STATE_ACTIVE;
        calls.telecomEvent(call, false, false);
        calls.telecomEvent(call, false, false);
        Handler.fire(45000);
        check(telecom.dials == priorDials + 1 && IProbe.audio.starts == 1 && call.hangups == priorHangups, "Normal handoff failed");
        System.out.println("Offline SIM handoff passed");
    }
}
