package dev.pixelprobe.acceptance;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/** Device acceptance through the installed Activity's controls. Only operates in offline simulation. */
public final class StayAcceptance extends Instrumentation {
    private Activity activity;
    private boolean inspectRestart;
    private boolean noAnswer;
    private boolean recreatedDuringCall;
    private static final String A = "富士山山中湖（ホテルマウント富士入口）";
    private static final String B = "架空青葉駅北口";
    @Override public void onCreate(Bundle args) { super.onCreate(args); noAnswer = "true".equals(args.getString("noAnswer")); inspectRestart = "true".equals(args.getString("inspectRestart")); start(); }
    @Override public void onStart() {
        Bundle output = new Bundle();
        try {
            Intent open = new Intent().setClassName(getTargetContext(), "dev.pixelprobe.mobile.ProbeActivity")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity = startActivitySync(open);
            waitForIdleSync();
            if (inspectRestart) {
                ui(() -> {
                    // Read the Activity content independently of whether the system lock screen covers its window.
                    List<View> content = new ArrayList<>();
                    collect(activity.findViewById(android.R.id.content), content);
                    TextView station = activity.findViewById(dev.pixelprobe.mobile.R.id.sign_stop);
                    TextView message = activity.findViewById(dev.pixelprobe.mobile.R.id.home_message);
                    if (station.getText().length() == 0 || message.getText().toString().contains("最後確認安排"))
                        throw new AssertionError("Restart did not initialize the station sign");
                    if ("尚無行程".contentEquals(station.getText())) {
                        View primary = activity.findViewById(dev.pixelprobe.mobile.R.id.add_first_stay);
                        if (primary.getVisibility() != View.VISIBLE ||
                                activity.findViewById(dev.pixelprobe.mobile.R.id.home_arrived).getVisibility() != View.GONE)
                            throw new AssertionError("Empty home must direct the traveler to settings");
                        View screen = activity.findViewById(android.R.id.content);
                        android.graphics.Bitmap image = android.graphics.Bitmap.createBitmap(screen.getWidth(), screen.getHeight(),
                                android.graphics.Bitmap.Config.ARGB_8888);
                        screen.draw(new android.graphics.Canvas(image));
                        try (var file = new java.io.FileOutputStream(new java.io.File(activity.getCacheDir(), "empty-home-preview.png"))) {
                            image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, file);
                        } catch (java.io.IOException e) { throw new AssertionError(e); }
                        primary.performClick();
                        field("旅館名稱");
                        click("儲存行程");
                        if (!lineStarting("請填旅館名稱").equals("請填旅館名稱")) throw new AssertionError("Missing field prompt");
                        for (String error : new String[]{"請填日本電話","請填日文站牌","請填訂房姓名","請填姓名拼音（護照上的英文拼法）","請填訂房編號","請選人數","請選件數，沒有就選 0 件"})
                            if (!error.equals(lineStarting(error))) throw new AssertionError("Missing " + error);
                        if (!field("旅館名稱").hasFocus()) throw new AssertionError("First missing field not focused");
                        click("返回首頁");
                        if (!primary.isShown()) throw new AssertionError("Draft was saved");
                    }

                });
                output.putString("result", "PASS: restart shows idle prompt only");
                finish(Activity.RESULT_OK, output);
                return;
            }
            ui(() -> {
                homeOnly();
                click("設定"); offline();
                click("新增行程"); click("帶入 Hotel Mt. Fuji 範例");
                booking("Sato", "5284", 2, 0); click("儲存行程"); click("返回首頁");
            });
            settle();
            // Adding or updating a stay in settings must not select it for the traveler.
            ui(() -> selectFromEnd(1));
            settle();
            String first = arrival("Hotel Mt. Fuji", "+81555622111", A, "Sato", "5、2、8、4", "2名", "荷物はありません");
            if (noAnswer) {
                verifyUnansweredAfterSuccess(first, output);
                finish(Activity.RESULT_OK, output);
                return;
            }
            String repeated = arrival("Hotel Mt. Fuji", "+81555622111", A, "Sato", "5、2、8、4", "2名", "荷物はありません");
            if (!first.equals(repeated)) throw new AssertionError("Repeated call included prior results");
            checkHistory(A, B);
            ui(() -> {
                if (!conversation().equals(first)) throw new AssertionError("Viewing history dismissed the current result");
                click("設定"); click("編輯行程"); input("站牌（日文）", "架空南口"); click("儲存行程"); click("返回首頁");
                if (!conversation().isBlank()) throw new AssertionError("Edited stop kept old pickup on home");
            });
            checkHistory(A, "架空南口");
            ui(() -> { click("設定"); click("編輯行程"); input("站牌（日文）", A); click("儲存行程"); click("返回首頁"); });

            ui(() -> {
                click("設定"); offline();
                click("新增行程");
                input("旅館名稱", "青葉旅館（架空）"); input("日本電話", "0100000001");
                input("站牌（日文）", "架空青葉駅前");
                booking("Tanaka", "7319", 3, 1); click("儲存行程");
            });
            settle();
            ui(() -> { click("編輯行程"); input("站牌（日文）", B); click("儲存行程"); click("返回首頁"); });
            settle();
            ui(() -> selectFromEnd(1));
            settle();
            String second = arrival("青葉旅館（架空）", "+81100000001", B, "Tanaka", "7、3、1、9", "3名", "荷物は1個");
            ui(() -> {
                Spinner selector = visibleSpinners().get(0);
                int index = selector.getSelectedItemPosition();
                if (index < 1) throw new AssertionError("Missing first itinerary");
                selector.setSelection(index-1);
            });
            settle();
            ui(() -> {
                homeOnly();
                String summary = conversation();
                if (!A.contentEquals(((TextView) activity.findViewById(dev.pixelprobe.mobile.R.id.sign_stop)).getText()) || summary.contains(B) || summary.contains("最後確認安排")
                        || summary.contains("上一次") || second.contains(A))
                    throw new AssertionError("Switch restored a previous result on home");
                click("設定"); offline();
                selectFromEnd(2);
            });
            settle();
            ui(() -> {
                click("編輯行程");
                checkValue("訂房姓名", "Sato"); checkValue("訂房編號", "5284");
                checkValue("站牌（日文）", A); click("取消編輯");
                selectFromEnd(1);
            });
            settle();
            ui(() -> {
                if (!lineStarting("青葉旅館（架空）  ").contains("+81100000001")) throw new AssertionError("Wrong management target");
                click("刪除行程");
            });
            settle();
            ui(() -> deletionDialog(false));
            settle();
            ui(() -> click("刪除行程"));
            settle();
            ui(() -> deletionDialog(true));
            settle();
            ui(() -> {
                click("返回首頁");
                if (!A.contentEquals(((TextView) activity.findViewById(dev.pixelprobe.mobile.R.id.sign_stop)).getText()) || conversation().contains(B)) throw new AssertionError("Home switched during management");
                Spinner home = visibleSpinners().get(0);
                if (home.getSelectedItemPosition()!=home.getCount()-1) throw new AssertionError("Wrong surviving test itinerary");
            });
            output.putString("result", "PASS: two saved stays, edit, three simulated dials, live progress only, current result only, separate management selection, cancelled and confirmed deletion");
            finish(Activity.RESULT_OK, output);
        } catch (Throwable failure) {
            output.putString("error", android.util.Log.getStackTraceString(failure));
            finish(Activity.RESULT_CANCELED, output);
        }
    }
    private void selectFromEnd(int offset) {
        Spinner selector = visibleSpinners().get(0);
        selector.setSelection(selector.getCount()-offset);
    }
    private void deletionDialog(boolean confirm) {
        for (View window : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
            List<View> content = new ArrayList<>(); collect(window, content);
            boolean correct = content.stream().anyMatch(v -> v instanceof TextView t
                    && t.getText().toString().startsWith("刪除「青葉旅館（架空）")
                    && t.getText().toString().contains("7319"));
            Button action = window.findViewById(confirm ? android.R.id.button1 : android.R.id.button2);
            if (correct && action!=null) { action.performClick(); return; }
        }
        throw new AssertionError("No confirmation for the test stay");
    }
    private String arrival(String hotel, String phone, String stop, String guest, String number, String count, String bags) {
        ui(() -> {
            homeOnly();
            click("我已到站（模擬）");
            if (activity.findViewById(dev.pixelprobe.mobile.R.id.contact_signal).isShown()
                    != android.animation.ValueAnimator.areAnimatorsEnabled()) throw new AssertionError("Wrong dialing indicator");
            if (!conversation().equals("模擬撥號：" + phone))
                throw new AssertionError("Dialing must show only the live progress");
        });
        if (!recreatedDuringCall) {
            recreatedDuringCall = true;
            var monitor = addMonitor(activity.getClass().getName(), null, false);
            try {
                ui(() -> activity.recreate());
                Activity next = waitForMonitorWithTimeout(monitor, 5000);
                if (next == null || next == activity) throw new AssertionError("Activity was not recreated");
                activity = next;
                waitForIdleSync();
                ui(() -> {
                    TextView boundHotel = activity.findViewById(dev.pixelprobe.mobile.R.id.active_hotel);
                    if (!boundHotel.isShown() || !hotel.contentEquals(boundHotel.getText()) || conversation().isBlank()
                            || activity.findViewById(dev.pixelprobe.mobile.R.id.home_arrived).isEnabled())
                        throw new AssertionError("Recreated home lost its active contact");
                });
            } finally { removeMonitor(monitor); }
        }
        AtomicReference<String> report = new AtomicReference<>("");
        long until = SystemClock.elapsedRealtime()+10000;
        while (report.get().isEmpty() && SystemClock.elapsedRealtime()<until) {
            SystemClock.sleep(100);
            ui(() -> {
                String text = conversation();
                if (text.startsWith("最後確認安排") && !activity.findViewById(dev.pixelprobe.mobile.R.id.contact_signal).isShown() && text.contains(stop) && text.contains("未告知等候時間")
                        && !text.contains("上一次") && !text.contains("最近一次")
                        && views().stream().anyMatch(v -> v instanceof Button btn && btn.isEnabled()
                                && "我已到站（模擬）".contentEquals(btn.getText()))) report.set(text);
            });
        }
        if (report.get().isEmpty()) throw new AssertionError("Missing completed report");
        return report.get();
    }
    private void verifyUnansweredAfterSuccess(String success, Bundle output) {
        ui(() -> {
            homeOnly();
            click("我已到站（模擬）");
            if (!conversation().equals("模擬撥號：+81555622111")) throw new AssertionError("Wrong second dial");
        });
        AtomicReference<Boolean> rang = new AtomicReference<>(false);
        long deadline = SystemClock.elapsedRealtime() + 1900;
        while (!rang.get() && SystemClock.elapsedRealtime() < deadline) {
            ui(() -> {
                String progress = conversation();
                if (progress.equals("我在等旅館接電話。")) {
                    endUnansweredSimulation();
                    rang.set(true);
                } else if (!progress.equals("模擬撥號：+81555622111")) throw new AssertionError("Unexpected progress: "+progress);
            });
            SystemClock.sleep(30);
        }
        if (!rang.get()) throw new AssertionError("Second attempt never rang");
        // Wait beyond the simulator's originally scheduled connection and report.
        SystemClock.sleep(4000);
        AtomicReference<String> failure = new AtomicReference<>();
        ui(() -> {
            String home = conversation();
            if (activity.findViewById(dev.pixelprobe.mobile.R.id.contact_signal).isShown() || !home.startsWith("待確認：旅館電話未接通。") || !home.contains("旅客下一步：請本人聯絡旅館。")
                    || home.contains("答應接送") || home.contains("等候接送車") || home.contains("上一次"))
                throw new AssertionError("Incorrect no-answer result: "+home);
            failure.set(home);
            click("設定"); click("這筆行程的通話紀錄");
        });
        settle();
        ui(() -> {
            for (View window : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                List<View> content = new ArrayList<>(); collect(window, content);
                for (View v : content) {
                    if (!(v instanceof TextView label)) continue;
                    String text = label.getText().toString();
                    int prior = text.indexOf("上一次 · 模擬");
                    if (!text.startsWith("最近一次 · 模擬") || prior < 0) continue;
                    if (!text.substring(0,prior).contains(failure.get()) || text.substring(0,prior).contains(success)
                            || !text.substring(prior).contains(success) || text.substring(prior).contains(failure.get()))
                        throw new AssertionError("History associated the wrong call with a result");
                    Button ok = window.findViewById(android.R.id.button1);
                    ok.performClick(); return;
                }
            }
            throw new AssertionError("No matching two-call history");
        });
        settle();
        ui(() -> { click("返回首頁"); if (!conversation().equals(failure.get())) throw new AssertionError("Returned to stale report"); });
        output.putString("home", failure.get());
        output.putString("result","PASS: same stay, accepted then rang unanswered; previous success only in settings");
    }

    // Inject just the carrier event into the simulated attempt. Never synthesize a report or edit storage.
    private void endUnansweredSimulation() {
        try {
            Object attempt = member(member(activity, "calls"), "current");
            if (!Class.forName("dev.pixelprobe.mobile.PickupForm$Simulation").isInstance(member(attempt, "request")))
                throw new AssertionError("Refusing to affect a real call");
            var disconnect = attempt.getClass().getDeclaredMethod("disconnected");
            disconnect.setAccessible(true);
            disconnect.invoke(attempt);
        } catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
    }

    private static Object member(Object owner, String name) throws ReflectiveOperationException {
        var f = owner.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(owner);
    }
    private void checkHistory(String station, String unrelated) {
        ui(() -> { click("設定"); click("這筆行程的通話紀錄"); });
        settle();
        ui(() -> {
            for (View window : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                List<View> content = new ArrayList<>();
                collect(window, content);
                boolean found = content.stream().anyMatch(v -> v instanceof TextView t
                        && t.getText().toString().contains("上一次") && t.getText().toString().contains("最近一次")
                        && t.getText().toString().contains(station) && !t.getText().toString().contains(unrelated));
                Button ok = window.findViewById(android.R.id.button1);
                if (found && ok != null) { ok.performClick(); return; }
            }
            throw new AssertionError("Missing separate current and prior reports in settings");
        });
        settle();
        ui(() -> click("返回首頁"));
    }
    private String conversation() {
        for (View view : views()) if (view instanceof TextView text && text.isTextSelectable())
            return text.getText().toString();
        return "";
    }
    private void homeOnly() {
        if (activity.findViewById(dev.pixelprobe.mobile.R.id.add_first_stay).isShown()) {
            if (activity.findViewById(dev.pixelprobe.mobile.R.id.home_arrived).isShown())
                throw new AssertionError("Empty home offered arrival");
            return;
        }
        int buttons=0;
        for (View view : views()) if (view instanceof Button btn) {
            buttons++;
            String label = btn.getText().toString();
            if (!label.equals("設定") && !label.equals("我已到站（模擬）")) throw new AssertionError("Unexpected home control: "+label);
        }
        if (buttons!=2) throw new AssertionError("Missing home entry");
    }
    private void settle() { waitForIdleSync(); SystemClock.sleep(150); waitForIdleSync(); }
    private void ui(Runnable action) {
        AtomicReference<Throwable> error = new AtomicReference<>();
        runOnMainSync(() -> { try { action.run(); } catch (Throwable ex) { error.set(ex); } });
        if (error.get()!=null) throw new AssertionError(error.get());
    }
    private List<View> views() {
        List<View> list = new ArrayList<>();
        collect(activity.getWindow().getDecorView(), list);
        return list;
    }
    private void collect(View view, List<View> list) {
        if (view.getVisibility() != View.VISIBLE) return;
        list.add(view);
        if (view instanceof ViewGroup group) for (int i=0;i<group.getChildCount();i++) collect(group.getChildAt(i),list);
    }
    private void offline() {
        click("進階設定");
        for (View view : views()) if (view instanceof CheckBox box && box.getText().toString().contains("模擬模式") && box.isChecked()) { click("進階設定"); return; }
        throw new AssertionError("Offline mode required");
    }
    private String lineStarting(String prefix) {
        for (View view : views()) if (view instanceof TextView text && text.getText().toString().startsWith(prefix)) return text.getText().toString();
        return "";
    }
    private void click(String label) {
        for (View view : views()) if (view instanceof Button button && button.isEnabled() && label.contentEquals(button.getText())) {
            button.performClick(); return;
        }
        throw new AssertionError("Button unavailable: " + label);
    }
    private EditText field(String label) {
        for (View view : views()) if (view instanceof EditText input && label.equals(input.getTag())) return input;
        throw new AssertionError("Missing field: "+label);
    }
    private void input(String label, String value) { field(label).setText(value); }
    private void checkValue(String label, String value) {
        if (!value.contentEquals(field(label).getText())) throw new AssertionError("Wrong saved "+label);
    }
    private List<Spinner> visibleSpinners() {
        List<Spinner> result = new ArrayList<>();
        for (View v : views()) if (v instanceof Spinner spinner) result.add(spinner);
        return result;
    }
    private void booking(String guest, String number, int people, int bags) {
        input("訂房姓名", guest); input("姓名拼音", "TEST GUEST"); input("訂房編號", number);
        var counts = visibleSpinners();
        counts.get(0).setSelection(people); counts.get(1).setSelection(bags+1);
    }
}
