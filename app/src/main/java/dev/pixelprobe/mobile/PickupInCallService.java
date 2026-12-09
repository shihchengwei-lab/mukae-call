package dev.pixelprobe.mobile;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.telecom.Call;
import android.telecom.InCallService;

import java.util.LinkedHashMap;
import java.util.Map;

/** Receives per-call Android Telecom events only after the user selects the phone role. */
public final class PickupInCallService extends InCallService {
    private static final String CHANNEL = "phone_calls";
    private static final int NOTIFICATION = 91;
    private static final Map<Call, Call.Callback> calls = new LinkedHashMap<>();

    static Call primaryCall() {
        for (Call call : calls.keySet()) {
            if (call.getDetails().getState() == Call.STATE_RINGING) return call;
        }
        return calls.isEmpty() ? null : calls.keySet().iterator().next();
    }

    @Override public void onCallAdded(Call call) {
        Call.Callback callback = new Call.Callback() {
            @Override public void onStateChanged(Call changed, int state) { dispatch(); }
            @Override public void onDetailsChanged(Call changed, Call.Details details) { dispatch(); }
        };
        calls.put(call, callback);
        call.registerCallback(callback);
        dispatch();
    }

    @Override public void onCallRemoved(Call call) {
        Call.Callback callback = calls.remove(call);
        if (callback != null) call.unregisterCallback(callback);
        PickupCalls.get(this).telecomEvent(call, true, false);
        dispatch();
    }

    @Override public void onBringToForeground(boolean showDialpad) {
        startActivity(screen());
    }

    private Intent screen() {
        return new Intent(this, PickupPhoneActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    private void dispatch() {
        for (Call call : calls.keySet()) PickupCalls.get(this).telecomEvent(call, false, calls.size() > 1);
        NotificationManager notifications = getSystemService(NotificationManager.class);
        Call call = primaryCall();
        if (call == null) {
            notifications.cancel(NOTIFICATION);
            return;
        }
        notifications.createNotificationChannel(
                new NotificationChannel(CHANNEL, "電話通話", NotificationManager.IMPORTANCE_HIGH));
        boolean incoming = call.getDetails().getState() == Call.STATE_RINGING;
        PendingIntent open = PendingIntent.getActivity(this, 0, screen(), PendingIntent.FLAG_IMMUTABLE);
        var builder = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.sym_action_call)
                .setContentTitle(incoming ? "來電" : "電話通話")
                .setContentText("開啟通話控制")
                .setContentIntent(open)
                .setCategory(Notification.CATEGORY_CALL)
                .setOngoing(true);
        if (incoming) builder.setFullScreenIntent(open, true);
        notifications.notify(NOTIFICATION, builder.build());
    }
}
