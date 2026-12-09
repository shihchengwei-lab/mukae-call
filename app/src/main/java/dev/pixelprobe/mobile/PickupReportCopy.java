package dev.pixelprobe.mobile;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.view.View;
import android.widget.Button;

/** Copies the app-provided Japanese handoff phrase, without the rest of the call report. */
final class PickupReportCopy {
    private PickupReportCopy() {}

    static Button button(Context context) {
        Button button = new Button(context);
        button.setText("複製日文");
        button.setVisibility(View.GONE);
        button.setOnClickListener(view -> context.getSystemService(ClipboardManager.class).setPrimaryClip(
                ClipData.newPlainText("旅館聯絡日文", PickupConversation.HANDOFF_JAPANESE)));
        return button;
    }

    static void update(Button button, String report) {
        button.setVisibility(PickupConversation.hasCopyableJapanese(report) ? View.VISIBLE : View.GONE);
    }
}
