package dev.pixelprobe.mobile;

import android.Manifest;
import android.app.Activity;
import android.app.role.RoleManager;
import android.os.Build;
import android.content.ComponentName;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;


import rikka.shizuku.Shizuku;

public final class ProbeActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final IBinder owner = new Binder();
    private final List<Button> tests = new ArrayList<>();
    private IProbe service;
    private boolean bound;
    private boolean visible;
    private boolean running;
    private boolean liveRunning;
    private Button connect;
    private Button diagnose;
    private Button stop;
    private Button live;
    private Button setup;
    private LinearLayout home, settings, advancedGroup, advanced, diagnostics;
    private Button advancedToggle, history;
    private Button settingsButton, remove;
    private PickupContact contact;
    private PickupContact.Booking preparingBooking;
    private boolean openingSettings;
    private PickupCalls calls;
    private PickupForm pickup;
    private CheckBox consent;
    private TextView status;
    private TextView report;
    private TextView summary, station;
    private LinearLayout dialog;
    private Button copyJapanese;
    private final Runnable resultChanged = () -> {
        showSummary();
        controls();
    };

    private final Shizuku.UserServiceArgs serviceArgs = new Shizuku.UserServiceArgs(
            new ComponentName("dev.pixelprobe.mobile", ProbeUserService.class.getName()))
            .processNameSuffix("audio_probe").daemon(false).version(4);
    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (!visible || !bound) return;
            service = IProbe.Stub.asInterface(binder);
            status.setText("Shizuku audio service connected");
            controls();
            handler.removeCallbacks(poll);
            handler.post(poll);
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            disconnect("Audio service disconnected. Check the phone call before reconnecting.");
        }
    };
    private final Shizuku.OnRequestPermissionResultListener permission = (request, result) -> {
        if (request == 12) { controls(); return; }
        if (request != 1 || !visible) return;
        if (result == PackageManager.PERMISSION_GRANTED) connect();
        else status.setText("Shizuku permission was denied.");
    };
    private final Shizuku.OnBinderDeadListener binderDead = () ->
            disconnect("Shizuku stopped. Check the phone call before reconnecting.");
    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (service == null || !visible) return;
            try {
                if (!hasAudioAuthorization()) {
                    stop();
                    disconnect("Audio permission revoked. Check Shizuku authorization.");
                    return;
                }
                String[] result = service.snapshot().split("\n", 2);
                running = result[0].equals("RUNNING") || result[0].equals("STOPPING");
                if (!running) keepScreenOn(false);
                status.setText(result[0]);
                report.setText(result.length > 1 ? result[1] : "");
                controls();
                handler.postDelayed(this, 300);
            } catch (RemoteException | RuntimeException failure) {
                disconnect("Audio service ended. Check the phone call before reconnecting.");
            }
        }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(20 * getResources().getDisplayMetrics().density);
        panel.setPadding(padding, padding * 2, padding, padding);
        diagnostics = new LinearLayout(this);
        diagnostics.setOrientation(LinearLayout.VERTICAL);
        diagnostics.setVisibility(View.GONE);
        status = new TextView(this);
        status.setText("Start Shizuku in wireless debugging mode, then connect.");
        diagnostics.addView(status);
        connect = button(diagnostics, "Connect to Shizuku", this::connect);
        diagnose = button(diagnostics, "Diagnose audio access", () -> start("diagnose"));
        consent = new CheckBox(this);
        consent.setText("A manually dialed test call is active and both sides agree.");
        consent.setOnCheckedChangeListener((button, checked) -> controls());
        diagnostics.addView(consent);
        tests.add(button(diagnostics, "Capture level", () -> start("capture")));
        tests.add(button(diagnostics, "Send a short test tone", () -> start("inject")));
        tests.add(button(diagnostics, "Test two-way audio", () -> start("duplex")));
        stop = button(diagnostics, "Stop audio test", this::stop);
        home = (LinearLayout) getLayoutInflater().inflate(R.layout.station_home, panel, false);
        panel.addView(home);
        home.findViewById(R.id.poster).setClipToOutline(true);
        home.findViewById(R.id.add_first_stay).setOnClickListener(v -> {
            page(true);
            pickup.addStay();
        });
        station = home.findViewById(R.id.sign_stop);
        settings = (LinearLayout) getLayoutInflater().inflate(R.layout.pickup_settings, panel, false);
        panel.addView(settings);
        settings.setVisibility(View.GONE);
        settings.findViewById(R.id.back_home).setOnClickListener(v -> page(false));
        LinearLayout management = settings.findViewById(R.id.stay_management);
        advancedGroup = settings.findViewById(R.id.advanced_group);
        advanced = settings.findViewById(R.id.advanced_content);
        advancedToggle = settings.findViewById(R.id.advanced_toggle);
        advancedToggle.setOnClickListener(v -> expandAdvanced(advanced.getVisibility() != View.VISIBLE));
        expandAdvanced(false);
        calls = PickupCalls.get(this);
        contact = calls.activeContact();
        if (contact == null && getLastNonConfigurationInstance() instanceof PickupContact previous) contact = previous;
        pickup = new PickupForm(this, home.findViewById(R.id.home_hotel), management, advanced, () -> {
            controls();
            if (copyJapanese != null) showSummary();
        });
        remove = button(management, "刪除行程", this::confirmDelete);
        setup = button(advanced, "設定 SIM 撥號", this::setupCall);
        live = home.findViewById(R.id.home_arrived);
        live.setOnClickListener(v -> startLive());
        int[][] buttonStates = {{-android.R.attr.state_enabled}, {}};
        live.setBackgroundTintList(new android.content.res.ColorStateList(buttonStates,
                new int[]{0xffdae0e3, 0xff173657}));
        live.setTextColor(new android.content.res.ColorStateList(buttonStates,
                new int[]{0xff485969, 0xffffffff}));
        settingsButton = home.findViewById(R.id.home_settings);
        settingsButton.setOnClickListener(v -> page(true));
        dialog = home.findViewById(R.id.home_dialog);
        summary = home.findViewById(R.id.home_message);
        copyJapanese = PickupReportCopy.button(this);
        dialog.addView(copyJapanese);
        history = button(management, "這筆行程的通話紀錄", () -> {
            ArrivalRoute route = pickup.managedRoute();
            String text = route == null ? "" : calls.history(CallReports.scope(route, pickup.simulated()));
            displayRecords("這筆行程的通話紀錄", text);
        });
        report = new TextView(this);
        report.setTextIsSelectable(true);
        diagnostics.addView(report);
        button(advanced, "音訊診斷", () -> diagnostics.setVisibility(
                diagnostics.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        advanced.addView(diagnostics);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xfff7f2e6);
        scroll.addView(panel);
        setContentView(scroll);
        controls();
        Shizuku.addRequestPermissionResultListener(permission);
        Shizuku.addBinderDeadListener(binderDead);
    }

    private void expandAdvanced(boolean expanded) {
        advanced.setVisibility(expanded ? View.VISIBLE : View.GONE);
        advancedToggle.setStateDescription(expanded ? "已展開" : "已收合");
        advancedToggle.setCompoundDrawablesWithIntrinsicBounds(0, 0,
                expanded ? android.R.drawable.arrow_up_float : android.R.drawable.arrow_down_float, 0);
        advancedToggle.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(0xff18374a));
        if (!expanded) diagnostics.setVisibility(View.GONE);
    }

    private void displayRecords(String title, String text) {
        TextView contents = new TextView(this);
        contents.setTextIsSelectable(true);
        int padding = Math.round(20 * getResources().getDisplayMetrics().density);
        contents.setPadding(padding, padding, padding, padding);
        contents.setText(text.isBlank() ? "沒有通話紀錄。" : text);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(contents);
        new android.app.AlertDialog.Builder(this).setTitle(title).setView(scroll)
                .setPositiveButton(android.R.string.ok, null).show();
    }

    private void page(boolean showSettings) {
        openingSettings = showSettings;
        expandAdvanced(false);
        if (!showSettings) pickup.leaveSettings();
        home.setVisibility(showSettings ? View.GONE : View.VISIBLE);
        settings.setVisibility(showSettings ? View.VISIBLE : View.GONE);
        controls();
        showSummary();
    }

    @Override public Object onRetainNonConfigurationInstance() { return contact; }

    @Override public void onBackPressed() {
        if (openingSettings) page(false); else super.onBackPressed();
    }

    private void confirmDelete() {
        ArrivalRoute route = pickup.managedRoute();
        if (route == null) return;
        new android.app.AlertDialog.Builder(this).setTitle("刪除「" + pickup.managedLabel() + "」？")
                .setMessage("這筆住宿、訂房資料與全部模擬及實撥通話紀錄將一併刪除，無法復原。")
                .setNegativeButton("取消", null)
                .setPositiveButton("刪除", (dialog, which) -> {
                    if (!calls.busy() && pickup.deleteManaged(route.id())) calls.stayDeleted(route);
                }).show();
    }

    private Button button(LinearLayout panel, String label, Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setOnClickListener((View ignored) -> action.run());
        panel.addView(button);
        return button;
    }

    private void controls() {
        connect.setEnabled(!bound);
        diagnose.setEnabled(service != null && !running);
        for (Button test : tests) test.setEnabled(service != null && !running && consent.isChecked());
        stop.setEnabled(service != null && running);
        if (pickup != null) pickup.setEnabled(!running && !calls.busy());
        if (advancedGroup != null && pickup != null) {
            advancedGroup.setVisibility(pickup.editing() ? View.GONE : View.VISIBLE);
            if (pickup.editing() && advanced.getVisibility() == View.VISIBLE) expandAdvanced(false);
        }
        if (history != null) history.setVisibility(!pickup.editing() && pickup.managedRoute() != null ? View.VISIBLE : View.GONE);
        if (setup != null) setup.setVisibility(pickup.simulated() ? View.GONE : View.VISIBLE);
        if (settingsButton != null) settingsButton.setEnabled(!running && !calls.busy() && !pickup.preparing());
        if (remove != null) {
            remove.setVisibility(!pickup.editing() && pickup.managedRoute() != null ? View.VISIBLE : View.GONE);
            remove.setEnabled(!running && !calls.busy());
        }
        if (live != null) live.setEnabled(!running && !calls.busy() && pickup.canStart()
                && (pickup.simulated() || calls.readyToDial()));
    }

    private void connect() {
        if (bound) return;
        try {
            if (!Shizuku.pingBinder()) {
                status.setText("Shizuku is not running.");
                return;
            }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Shizuku.requestPermission(1);
                return;
            }
            if (!hasAudioAuthorization()) {
                status.setText("Android permission revoked. Check Shizuku authorization.");
                return;
            }
            if (Shizuku.getUid() != 2000 || Shizuku.getVersion() < 13) {
                status.setText("Shizuku 13+ in shell mode is required.");
                return;
            }
            bound = true;
            controls();
            status.setText("Connecting to audio service...");
            Shizuku.bindUserService(serviceArgs, connection);
        } catch (RuntimeException failure) {
            disconnect("Could not connect to Shizuku.");
        }
    }

    private boolean hasAudioAuthorization() {
        return checkSelfPermission(ProbeUserService.SHIZUKU_PERMISSION) == PackageManager.PERMISSION_GRANTED
                && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
    }

    private void start(String mode) {
        if (service == null || running) return;
        try {
            if (!hasAudioAuthorization()) {
                disconnect("Audio permission revoked. Check Shizuku authorization.");
                return;
            }
            if (service.start(mode, !mode.equals("diagnose") && consent.isChecked(), owner)) {
                running = true;
                controls();
            }
        } catch (RemoteException | RuntimeException failure) {
            disconnect("Could not start the audio test.");
        }
    }

    private void setupCall() {
        RoleManager role = getSystemService(RoleManager.class);
        if (!role.isRoleAvailable(RoleManager.ROLE_DIALER)) return;
        if (!role.isRoleHeld(RoleManager.ROLE_DIALER)) {
            startActivityForResult(role.createRequestRoleIntent(RoleManager.ROLE_DIALER), 10);
            return;
        }
        continueSetup();
    }

    private void continueSetup() {
        List<String> missing = new ArrayList<>();
        for (String permission : new String[]{Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE}) {
            if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) missing.add(permission);
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!missing.isEmpty()) {
            requestPermissions(missing.toArray(new String[0]), 11);
        } else if (Shizuku.pingBinder() && !PickupCalls.audioAuthorized()) {
            Shizuku.requestPermission(12);
        }
        controls();
    }

    @Override protected void onActivityResult(int request, int result, android.content.Intent data) {
        super.onActivityResult(request, result, data);
        if (request == 10 && result == RESULT_OK) continueSetup();
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request == 11 && Shizuku.pingBinder() && !PickupCalls.audioAuthorized()) Shizuku.requestPermission(12);
        controls();
    }

    private void startLive() {
        if (running || !visible || calls.busy()) return;
        preparingBooking = pickup.booking();
        contact = null;
        pickup.prepareArrival(request -> {
            if (!visible || running || calls.busy()) return;
            preparingBooking = null;
            contact = calls.start(request);
            showSummary();
            controls();
        });
    }

    private void showSummary() {
        PickupContact.Home state = PickupContact.Home.resolve(calls.activeContact(), pickup.booking());
        var booking = state.booking();
        ArrivalRoute route = booking == null ? null : booking.stay().route();
        boolean empty = route == null;
        boolean onCall = state instanceof PickupContact.Home.OnCall;
        if (state instanceof PickupContact.Home.OnCall call) contact = call.contact();
        else if (contact != null && !contact.matches(booking)) contact = null;
        TextView hotel = home.findViewById(R.id.active_hotel);
        hotel.setVisibility(onCall ? View.VISIBLE : View.GONE);
        if (onCall) hotel.setText(route.hotel());
        live.setText(booking == null || booking.simulated() ? "我已到站（模擬）" : "我已到站，聯絡旅館");
        station.setText(empty ? "尚無行程" : route.stop());
        home.findViewById(R.id.add_first_stay).setVisibility(empty ? View.VISIBLE : View.GONE);
        home.findViewById(R.id.home_hotel).setVisibility(empty || onCall ? View.GONE : View.VISIBLE);
        settingsButton.setVisibility(View.VISIBLE);
        live.setVisibility(empty ? View.GONE : View.VISIBLE);
        home.findViewById(R.id.sign_label).setVisibility(route == null ? View.GONE : View.VISIBLE);
        if (!java.util.Objects.equals(booking, preparingBooking)) preparingBooking = null;
        String result = contact == null ? "" : contact.report();
        String message;
        if (contact != null) message = contact.message();
        else if (route == null) message = "";
        else if (preparingBooking != null && !pickup.message().isBlank()) message = pickup.message();
        else if (!pickup.simulated() && !PickupForm.validKey(pickup.apiKey())) message = "請到設定填入 OpenAI 金鑰。";
        else if (!pickup.simulated() && !calls.readyToDial()) message = "請到設定完成 SIM 撥號與 Shizuku 授權。";
        else message = "";
        boolean assisting = onCall && result.isBlank();
        home.findViewById(R.id.assistant_name).setVisibility(assisting ? View.VISIBLE : View.GONE);
        boolean contacting = assisting
                && android.animation.ValueAnimator.areAnimatorsEnabled();
        home.findViewById(R.id.contact_signal).setVisibility(contacting ? View.VISIBLE : View.GONE);
        dialog.setVisibility(message.isBlank() ? View.GONE : View.VISIBLE);
        summary.setText(message);
        PickupReportCopy.update(copyJapanese, result);
    }

    private void keepScreenOn(boolean active) {
        if (liveRunning == active) return;
        liveRunning = active;
        if (active) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void stop() {
        if (service == null) return;
        try { service.stop(); }
        catch (RemoteException | RuntimeException failure) { disconnect("Audio service ended."); }
    }

    private void disconnect(String message) {
        handler.removeCallbacks(poll);
        if (bound) {
            bound = false;
            try { Shizuku.unbindUserService(serviceArgs, connection, true); }
            catch (RuntimeException ignored) { /* The service may already be gone. */ }
        }
        service = null;
        running = false;
        keepScreenOn(false);
        consent.setChecked(false);
        status.setText(message);
        controls();
    }

    @Override protected void onStart() {
        super.onStart();
        visible = true;
        calls.observe(resultChanged);
        showSummary();
        controls();
    }

    @Override protected void onStop() {
        visible = false;
        calls.removeObserver(resultChanged);
        stop();
        disconnect("Connect to Shizuku to start a new test.");
        super.onStop();
    }

    @Override protected void onDestroy() {
        Shizuku.removeRequestPermissionResultListener(permission);
        Shizuku.removeBinderDeadListener(binderDead);
        super.onDestroy();
    }
}
