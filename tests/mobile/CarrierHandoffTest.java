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

    public static void main(String[] args) throws Exception {
        var telecom = new TelecomManager();
        var calls = new PickupCalls(new Context() {
            @Override public <T> T getSystemService(Class<T> type) {
                return type.cast(type == TelecomManager.class ? telecom : new RoleManager());
            }
        }, Runnable::run, Runnable::run, Runnable::run);
        var stay = new Stay(new ArrivalRoute("demo", "Demo", "+886900000001", "テスト駅"), "Sample", "5284", 2, 0);
        var request = new PickupForm.Live(stay, "sk-" + "x".repeat(24));
        calls.start(request);
        telecom.occupied = true;
        Shizuku.connection.onServiceConnected(null, null);
        check(!calls.busy() && telecom.dials == 0 && IProbe.audio.starts == 0,
                "A competing call arrived during bind but a SIM dial was issued");
        telecom.occupied = false;
        var contact = calls.start(request);
        var audio = Shizuku.connection;
        audio.onServiceConnected(null, null);
        check(telecom.dials == 1 && "+886900000001".equals(telecom.address.getSchemeSpecificPart()), "Incorrect SIM destination");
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

        telecom.throwAfterSubmit = true;
        var lostAck = calls.start(request);
        Shizuku.connection.onServiceConnected(null, null);
        int acceptedDials = telecom.dials, beforeHangups = call.hangups;
        check(calls.busy() && calls.start(request) == null && lostAck.message().contains("電話畫面"),
                "Lost carrier acknowledgement released dial authority");
        call.details.marker = telecom.marker;
        calls.telecomEvent(call, false, false);
        calls.telecomEvent(call, true, false);
        check(!calls.busy() && telecom.dials == acceptedDials && call.hangups == beforeHangups + 1
                && IProbe.audio.starts == 0, "Late carrier handle was lost or redialed");
        telecom.throwAfterSubmit = false;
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
        // Advance the fake service by 150 seconds of healthy silence on the same Call.
        for (int elapsed = 300; elapsed <= 150000; elapsed += 300) {
            Handler.fire(300);
            if (elapsed == 120000) Handler.fire(120000);
        }
        check(call.hangups == priorHangups && calls.owns(call) && IProbe.audio.starts == 1,
                "A healthy hotel hold lost its original call before the 150-second reply");
        IProbe.audio.progress = LiveProgress.AUDIO_RELEASED;
        Handler.fire(300);
        IProbe.audio.progress = LiveProgress.FINISHED;
        Handler.fire(300);
        calls.telecomEvent(call, false, false);
        check(call.hangups == priorHangups && calls.busy() && calls.owns(call),
                "Audio completion disconnected or released an active carrier call");
        calls.telecomEvent(call, true, false);
        check(!calls.busy() && telecom.dials == priorDials + 1, "Remote hangup did not settle the original call");
        IProbe.audio.progress = LiveProgress.AGENT;
        for (boolean blockPoll : new boolean[]{false, true}) {
            Handler.timers.clear();
            var writes = new java.util.ArrayDeque<Runnable>();
            var ipc = new java.util.ArrayDeque<Runnable>();
            var isolated = new PickupCalls(new Context() {
                @Override public <T> T getSystemService(Class<T> type) {
                    return type.cast(type == TelecomManager.class ? telecom : new RoleManager());
                }
            }, ipc::add, Runnable::run, writes::add);
            var held = isolated.start(request);
            Shizuku.connection.onServiceConnected(null, null);
            call.details.marker = telecom.marker;
            call.details.state = Call.STATE_ACTIVE;
            int hangups = call.hangups;
            isolated.telecomEvent(call, false, false);
            var entered = new java.util.concurrent.CountDownLatch(1);
            var resume = new java.util.concurrent.CountDownLatch(1);
            Runnable block = () -> {
                entered.countDown();
                try { resume.await(); } catch (InterruptedException e) { throw new AssertionError(e); }
            };
            if (blockPoll) {
                ipc.remove().run();
                Handler.fire(300);
                IProbe.audio.onPoll = block;
            } else IProbe.audio.onStart = block;
            Thread worker = new Thread(ipc.remove());
            worker.setDaemon(true);
            worker.start();
            try {
                check(entered.await(2, java.util.concurrent.TimeUnit.SECONDS), "No blocked Binder transaction");
                Handler.fire(10000);
                check(call.hangups == hangups + 1 && writes.size() == 1,
                        "Hangup waited for Binder or the pending report write");
                Handler.fire(8000);
                check(held.message().contains("電話畫面"), "Disk delay hid the unconfirmed hangup");
                isolated.telecomEvent(call, true, false);
                writes.remove().run();
                check(!isolated.busy() && held.report().startsWith("待確認"), "Missing terminal result");
            } finally {
                resume.countDown();
                worker.join(2000);
                IProbe.audio.onPoll = IProbe.audio.onStart = () -> {};
            }
            Handler.fire(300);
            check(ipc.isEmpty() && call.hangups == hangups + 1, "Late reply restarted a retired attempt");
        }
        // The audio service is told to stop but keeps answering that the agent is still running.
        // The stop deadline must end the attempt so the app leaves the call.
        Handler.timers.clear();
        var stuck = new PickupCalls(new Context() {
            @Override public <T> T getSystemService(Class<T> type) {
                return type.cast(type == TelecomManager.class ? telecom : new RoleManager());
            }
        }, Runnable::run, Runnable::run, Runnable::run);
        var hung = stuck.start(request);
        Shizuku.connection.onServiceConnected(null, null);
        call.details.marker = telecom.marker;
        call.details.state = Call.STATE_ACTIVE;
        stuck.telecomEvent(call, false, false);
        IProbe.audio.progress = LiveProgress.AGENT;
        Handler.fire(300);
        call.details.state = Call.STATE_DISCONNECTING;
        stuck.telecomEvent(call, false, false);
        call.details.state = Call.STATE_DISCONNECTED;
        stuck.telecomEvent(call, true, false);
        for (int poll = 0; poll < 20; poll++) Handler.fire(300);
        check(stuck.busy(), "Attempt ended while the service was still finishing");
        Handler.fire(StopDeadline.STOP_LIMIT_MS);
        check(!stuck.busy() && hung.report().startsWith("待確認"), "A service that never finished kept the app in the call");
        System.out.println("Offline SIM handoff passed");
    }
}
