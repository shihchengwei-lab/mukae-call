package dev.pixelprobe.mobile;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.telecom.Call;
import android.telecom.TelecomManager;
import android.telecom.VideoProfile;
import android.text.InputType;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Basic Telecom controls for the optional phone role. Ordinary calls never enter the Agent. */
public final class PickupPhoneActivity extends Activity {
    private boolean showPickup;
    private TextView summary;
    private Button copyJapanese;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView state;
    private EditText number;
    private Button dial;
    private Button answer;
    private Button end;
    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            Call call = PickupInCallService.primaryCall();
            dial.setEnabled(call == null);
            answer.setEnabled(call != null && call.getDetails().getState() == Call.STATE_RINGING);
            end.setEnabled(call != null);
            var calls = PickupCalls.get(PickupPhoneActivity.this);
            if (calls.owns(call)) showPickup = true;
            boolean pickupScreen = showPickup && (call == null || calls.owns(call));
            state.setText(pickupScreen ? calls.callStatus()
                    : call == null ? "電話" : "通話控制");
            String report = pickupScreen ? calls.report() : "";
            if (!report.contentEquals(summary.getText())) summary.setText(report);
            PickupReportCopy.update(copyJapanese, report);
            handler.postDelayed(this, 350);
        }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(32, 56, 32, 20);
        state = new TextView(this);
        layout.addView(state);
        number = new EditText(this);
        number.setInputType(InputType.TYPE_CLASS_PHONE);
        number.setHint("電話號碼");
        if (getIntent().getData() != null && "tel".equals(getIntent().getData().getScheme()))
            number.setText(getIntent().getData().getSchemeSpecificPart());
        layout.addView(number);
        dial = button(layout, "撥號", this::dial);
        answer = button(layout, "接聽", () -> {
            Call call = PickupInCallService.primaryCall();
            if (call != null && call.getDetails().getState() == Call.STATE_RINGING) call.answer(VideoProfile.STATE_AUDIO_ONLY);
        });
        end = button(layout, "掛斷", () -> {
            Call call = PickupInCallService.primaryCall();
            if (call != null) call.disconnect();
        });
        summary = new TextView(this);
        summary.setTextIsSelectable(true);
        layout.addView(summary);
        copyJapanese = PickupReportCopy.button(this);
        layout.addView(copyJapanese);
        setContentView(layout);
    }

    private void dial() {
        String value = number.getText().toString().trim();
        if (!value.matches("\\+?[0-9]{2,18}") || PickupInCallService.primaryCall() != null
                || checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) return;
        getSystemService(TelecomManager.class).placeCall(Uri.fromParts("tel", value, null), new Bundle());
    }

    private Button button(LinearLayout layout, String label, Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setOnClickListener(view -> action.run());
        layout.addView(button);
        return button;
    }

    @Override protected void onStart() { super.onStart(); handler.post(refresh); }
    @Override protected void onStop() { handler.removeCallbacks(refresh); super.onStop(); }
}
