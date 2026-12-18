package dev.pixelprobe.mobile;

import android.app.Activity;
import android.widget.CheckBox;
import android.widget.Button;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import java.util.function.Consumer;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;


import java.util.ArrayList;
import java.util.List;

final class PickupForm {
    sealed interface Ready permits Simulation, Live {
        Stay stay();
        default boolean simulated() { return this instanceof Simulation; }
    }

    record Simulation(Stay stay) implements Ready {
        Simulation { java.util.Objects.requireNonNull(stay); }
    }

    static final class Live implements Ready {
        private final Stay stay;
        final String key;

        Live(Stay stay, String key) {
            this.stay = java.util.Objects.requireNonNull(stay);
            if (!validKey(key))
                throw new IllegalArgumentException("Invalid live call key");
            this.key = key;
        }
        public Stay stay() { return stay; }
    }

    private final Activity activity;
    private final Runnable changed;

    private final EditText key;
    private final RememberedKey rememberedKey;
    private final Button remember, forget;
    private final TextView keyStatus;
    private String loadedKey = "";
    // The saved choice configures the next request. An existing call owns its own booking and mode.
    private final android.content.SharedPreferences callSettings;
    private final CheckBox simulation;
    private final EditText bookingName, romaji, bookingNumber;
    private final TextView callHeading;
    private final LinearLayout editor;
    private final java.util.Map<View, TextView> fieldErrors = new java.util.LinkedHashMap<>();
    private boolean showFieldErrors;
    private final Spinner partySize, luggage, routePicker, managerPicker;
    private final TextView routeDetails;
    private final EditText hotel, phone, stop;
    private final Button add, edit, example, save, cancel;
    private StayBook book;
    private Stay selected;
    private SavedStay managed;
    private String editingId;
    private boolean binding;
    private final TextView status;
    private OpenAiApi api;
    private boolean enabled = true;
    private boolean preparing;
    private int revision;

    PickupForm(Activity activity, LinearLayout home, LinearLayout panel, LinearLayout advanced, Runnable changed) {
        this.activity = activity;
        this.changed = changed;

        routePicker = new Spinner(activity);
        home.addView(routePicker);
        managerPicker = new Spinner(activity);
        panel.addView(managerPicker);
        routeDetails = new TextView(activity);
        panel.addView(routeDetails);
        add = button(panel, "新增行程", this::addStay);
        edit = button(panel, "編輯行程", () -> beginEdit(managed));
        editor = new LinearLayout(activity);
        editor.setOrientation(LinearLayout.VERTICAL);
        panel.addView(editor);
        section("旅館與站牌");
        hotel = entry("旅館名稱", 100, InputType.TYPE_CLASS_TEXT);
        phone = entry(BuildConfig.DEBUG ? "電話（台灣請填 +886）" : "日本電話", 32, InputType.TYPE_CLASS_PHONE);
        stop = entry("站牌（日文）", 160, InputType.TYPE_CLASS_TEXT);
        example = button(editor, "帶入 Hotel Mt. Fuji 範例", this::fillExample);
        section("訂房資料");
        bookingName = entry("訂房姓名", 80, InputType.TYPE_CLASS_TEXT);
        // The agent says the booking name in Latin letters, as the hotel has it on file.
        romaji = entry("姓名拼音", GuestRomaji.LIMIT, InputType.TYPE_CLASS_TEXT);
        romaji.setHint("護照上的英文拼法，例：WEI SHIHCHENG");
        bookingNumber = entry("訂房編號", 80, InputType.TYPE_CLASS_TEXT);
        partySize = quantity("人數", 1, " 人");
        luggage = quantity("行李件數", 0, " 件");
        save = button(editor, "儲存行程", this::saveStay);
        cancel = button(editor, "取消編輯", this::cancelEdit);
        status = new TextView(activity);
        panel.addView(status);
        callHeading = new TextView(activity);
        callHeading.setText("通話設定");
        advanced.addView(callHeading);
        simulation = new CheckBox(activity);
        simulation.setText("模擬模式（不撥電話）");
        callSettings = activity.getSharedPreferences("pickup_call_settings", Activity.MODE_PRIVATE);
        simulation.setChecked(simulated());
        advanced.addView(simulation);
        key = input(advanced, "OpenAI API 金鑰", 300, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        key.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        rememberedKey = new RememberedKey(activity);
        remember = button(advanced, "記住金鑰", this::rememberKey);
        forget = button(advanced, "移除已記住的金鑰", this::forgetKey);
        keyStatus = new TextView(activity);
        advanced.addView(keyStatus);
        try { api = new OpenAiApi(activity); }
        catch (Exception unavailable) { status.setText("無法讀取語音設定，仍可使用模擬。"); }
        try { book = StayBook.open(activity); }
        catch (org.json.JSONException | IllegalArgumentException damaged) { status.setText("無法讀取已儲存的行程。"); }
        routePicker.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (!binding && editingId == null && position == routePicker.getSelectedItemPosition()) {
                    Stay item = (Stay) routePicker.getSelectedItem();
                    if (item != null && !item.equals(selected)) {
                        selected = item;
                        book.select(item);
                        status.setText("");
                        invalidate();
                    }
                }
            }
            public void onNothingSelected(AdapterView<?> parent) {}
        });
        managerPicker.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (binding || editing() || position != managerPicker.getSelectedItemPosition()) return;
                managed = (SavedStay) managerPicker.getSelectedItem();
                refresh();
            }
            public void onNothingSelected(AdapterView<?> parent) {}
        });
        loadSelection();
        if (book != null && book.missingRomaji() > 0)
            status.setText("有 " + book.missingRomaji() + " 筆行程缺姓名拼音，請到設定編輯補上後才能撥號。");
        simulation.setOnCheckedChangeListener((view, checked) -> {
            callSettings.edit().putBoolean("simulation", checked).apply();
            status.setText("");
            invalidate();
        });
        watch(key, this::invalidate);
        refresh();
        readDebugKey();
    }

    private void fillExample() {
        try {
            var sample = ArrivalRoutes.load(activity).get(0);
            hotel.setText(sample.hotel());
            phone.setText(sample.phone());
            stop.setText(sample.stop());
        } catch (Exception unavailable) { status.setText("範例無法讀取，仍可自行填寫。"); }
    }

    private Button button(LinearLayout panel, String label, Runnable action) {
        Button b = new Button(activity);
        b.setText(label);
        b.setOnClickListener(v -> action.run());
        panel.addView(b);
        return b;
    }

    PickupContact.Booking booking() {
        return selected == null ? null : new PickupContact.Booking(selected, simulated());
    }
    ArrivalRoute route() { return selected != null ? selected.route() : null; }

    String message() { return status.getText().toString(); }
    void clearMessage() { status.setText(""); }
    boolean preparing() { return preparing; }
    boolean editing() { return editingId != null; }
    ArrivalRoute managedRoute() { return managed == null || editing() ? null : managed.route(); }
    void leaveSettings() { if (editing()) cancelEdit(); clearMessage(); }
    String managedLabel() { return managed == null ? "" : managed.toString(); }

    boolean deleteManaged(String expectedId) {
        if (managedRoute() == null || !managed.route().id().equals(expectedId) || !enabled || preparing) return false;
        try {
            if (!book.delete(managed)) { status.setText("刪除未完成。"); return false; }
            loadSelection();
            status.setText("已刪除住宿資料與通話紀錄。");
            invalidate();
            return true;
        } catch (org.json.JSONException failure) { status.setText("刪除未完成。"); return false; }
    }

    private void loadSelection() { loadSelection(null); }
    private void loadSelection(SavedStay focus) {
        if (book == null) return;
        binding = true;
        var entries = book.entries();
        var saved = book.all();
        routePicker.setAdapter(new ArrayAdapter<>(activity, android.R.layout.simple_spinner_dropdown_item, entries));
        selected = null;
        if (!entries.isEmpty()) {
            int index = book.selected();
            routePicker.setSelection(index);
            selected = entries.get(index);
        }
        int index = saved.indexOf(focus);
        if (index < 0) index = selected == null ? 0 : saved.indexOf(selected);
        managerPicker.setAdapter(new ArrayAdapter<>(activity, android.R.layout.simple_spinner_dropdown_item, saved));
        managed = saved.isEmpty() ? null : saved.get(index);
        if (managed != null) managerPicker.setSelection(index);
        binding = false;
    }

    void addStay() {
        if (enabled && !preparing && book != null && !editing()) beginEdit(null);
    }

    private void beginEdit(SavedStay stay) {
        showFieldErrors = false;
        for (TextView note : fieldErrors.values()) note.setVisibility(View.GONE);
        editingId = stay == null ? java.util.UUID.randomUUID().toString() : stay.route().id();
        hotel.setText(stay == null ? "" : stay.route().hotel());
        phone.setText(stay == null ? "" : stay.route().phone());
        stop.setText(stay == null ? "" : stay.route().stop());
        bookingName.setText(stay == null ? "" : stay.guest());
        romaji.setText(stay instanceof Stay ready ? ready.romaji().text() : "");
        bookingNumber.setText(stay == null ? "" : stay.number());
        partySize.setSelection(stay == null ? 0 : stay.people());
        luggage.setSelection(stay == null ? 0 : stay.bags()+1);
        status.setText("");
        invalidate();
    }

    private void cancelEdit() {
        editingId = null;
        status.setText("");
        invalidate();
    }

    private void saveStay() {
        if (editingId == null || book == null) return;
        showFieldErrors = true;
        View first = validateFields();
        if (first != null) {
            first.requestFocusFromTouch();
            return;
        }
        String destination = normalizedPhone();
        try {
            var route = new ArrivalRoute(editingId, value(hotel), destination, value(stop));
            var stay = new Stay(route, value(bookingName), GuestRomaji.parse(value(romaji)), value(bookingNumber),
                    partySize.getSelectedItemPosition(), luggage.getSelectedItemPosition()-1);
            if (!book.save(stay)) { status.setText("行程未儲存，請重試。"); return; }
            editingId = null;
            loadSelection(stay);
            status.setText("行程已儲存。");
            invalidate();
        } catch (org.json.JSONException failure) { status.setText("行程未儲存，請重試。"); }
    }

    private void section(String title) {
        TextView heading = new TextView(activity);
        heading.setText(title);
        heading.setTextSize(19);
        heading.setPadding(0, (int) heading.getTextSize(), 0, 0);
        editor.addView(heading);
    }

    private LinearLayout fieldRow(String label) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        editor.addView(row);
        TextView caption = new TextView(activity);
        caption.setText(label);
        caption.setEms(6);
        row.addView(caption);
        return row;
    }

    private EditText entry(String label, int limit, int type) {
        LinearLayout row = fieldRow(label);
        EditText field = input(row, "", limit, type);
        attachError(row, field, label);
        watch(field, () -> { if (showFieldErrors) validateFields(); });
        return field;
    }

    private Spinner quantity(String label, int first, String unit) {
        LinearLayout row = fieldRow(label);
        Spinner field = count(row, "請選擇", first, unit);
        attachError(row, field, label);
        return field;
    }

    private void attachError(LinearLayout row, View field, String label) {
        field.setId(View.generateViewId());
        row.getChildAt(0).setLabelFor(field.getId());
        field.setTag(label);
        field.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        TextView note = new TextView(activity);
        note.setTextColor(0xffa92e23);
        note.setVisibility(View.GONE);
        editor.addView(note);
        fieldErrors.put(field, note);
    }

    private String normalizedPhone() {
        String digits = value(phone).replaceAll("[ ()-]", "");
        if (BuildConfig.DEBUG && digits.matches("09[0-9]{8}")) return digits;
        return digits.startsWith("0") ? "+81" + digits.substring(1) : digits;
    }

    private String errorFor(View field) {
        if (field == hotel && value(hotel).isBlank()) return "請填旅館名稱";
        if (field == phone && !PickupCallFlow.supportedNumber(normalizedPhone()))
            return BuildConfig.DEBUG ? "請填日本電話或 +8869 開頭的台灣手機"
                    : value(phone).isBlank() ? "請填日本電話" : "請核對日本電話格式";
        if (field == stop && value(stop).isBlank()) return "請填日文站牌";
        if (field == bookingName && value(bookingName).isBlank()) return "請填訂房姓名";
        if (field == romaji && GuestRomaji.parse(value(romaji)) == null)
            return value(romaji).isBlank() ? "請填姓名拼音（護照上的英文拼法）" : "拼音只能用英文字母，字和字之間可用空格、連字號或撇號";
        if (field == bookingNumber && PickupConversation.bookingNumberLine(value(bookingNumber)).isEmpty())
            return value(bookingNumber).isBlank() ? "請填訂房編號" : "請核對訂房編號格式";
        if (field == partySize && partySize.getSelectedItemPosition() <= 0) return "請選人數";
        if (field == luggage && luggage.getSelectedItemPosition() <= 0) return "請選件數，沒有就選 0 件";
        return "";
    }

    private View validateFields() {
        View first = null;
        for (var entry : fieldErrors.entrySet()) {
            String error = errorFor(entry.getKey());
            TextView note = entry.getValue();
            note.setText(error);
            note.setVisibility(error.isEmpty() ? View.GONE : View.VISIBLE);
            if (!error.isEmpty() && first == null) first = entry.getKey();
        }
        return first;
    }

    private Spinner count(LinearLayout panel, String label, int first, String unit) {
        List<String> choices = new ArrayList<>();
        choices.add(label);
        for (int n = first; n <= 99; n++) choices.add(n + unit);
        Spinner spinner = new Spinner(activity);
        var adapter = new ArrayAdapter<>(activity, android.R.layout.simple_spinner_dropdown_item, choices);
        spinner.setAdapter(adapter);
        panel.addView(spinner);
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) { if (showFieldErrors) validateFields(); invalidate(); }
            public void onNothingSelected(AdapterView<?> parent) { invalidate(); }
        });
        return spinner;
    }

    private void readDebugKey() {
        java.io.File pipe = DebugKeyInput.pendingPipe(activity);
        if (pipe == null) return;
        status.setText("正在接收一次性測試金鑰…");
        new Thread(() -> {
            String loaded;
            try { loaded = DebugKeyInput.receive(pipe); }
            catch (Exception missing) { loaded = null; }
            String secret = loaded;
            activity.runOnUiThread(() -> {
                if (activity.isDestroyed()) return;
                if (secret != null) {
                    key.setText(secret);
                    status.setText("測試金鑰已放入 App 記憶體。");
                } else {
                    status.setText("一次性設定未完成，可直接在欄位貼上金鑰。");
                }
            });
        }, "debug-key-setup").start();
    }

    boolean simulated() { return callSettings.getBoolean("simulation", true); }
    String apiKey() { return value(key); }

    void restoreRememberedKey() {
        try {
            String saved = rememberedKey.load();
            if (!saved.isEmpty() && !validKey(saved)) throw new IllegalArgumentException("Invalid saved key");
            if (!saved.equals(loadedKey)) {
                boolean showSaved = apiKey().isEmpty() || apiKey().equals(loadedKey);
                loadedKey = saved;
                if (showSaved) key.setText(saved);
            }
        } catch (java.io.IOException | java.security.GeneralSecurityException | RuntimeException failure) {
            if (!loadedKey.isEmpty() && apiKey().equals(loadedKey)) key.setText("");
            loadedKey = "";
            keyStatus.setText("無法讀取已記住的金鑰，請重新貼上。");
        }
        refresh();
    }

    private void rememberKey() {
        String secret = apiKey();
        if (!validKey(secret)) return;
        try {
            rememberedKey.save(secret);
            loadedKey = secret;
            keyStatus.setText("金鑰已加密儲存在手機。");
        } catch (java.io.IOException | java.security.GeneralSecurityException | RuntimeException failure) {
            keyStatus.setText("無法儲存金鑰。");
        }
        refresh();
    }

    private void forgetKey() {
        try {
            rememberedKey.forget();
            loadedKey = "";
            key.setText("");
            keyStatus.setText("已移除儲存的金鑰。");
        } catch (java.io.IOException | RuntimeException failure) {
            keyStatus.setText("無法移除儲存的金鑰。");
        }
        refresh();
    }

    boolean canStart() {
        return editingId == null && route() != null && enabled && !preparing && (simulated() || (api != null && validKey(apiKey())));
    }

    private void invalidate() {
        revision++;
        if (status != null) { refresh(); changed.run(); }
    }

    void setEnabled(boolean enable) {
        enabled = enable;
        refresh();
    }

    private void refresh() {
        boolean edit = enabled && !preparing;
        boolean editing = editingId != null;
        editor.setVisibility(editing ? View.VISIBLE : View.GONE);
        for (View field : new View[]{example, hotel, phone, stop, bookingName, romaji, bookingNumber, partySize, luggage, save, cancel}) {
            field.setVisibility(editing ? View.VISIBLE : View.GONE);
            field.setEnabled(edit);
        }
        add.setVisibility(editing ? View.GONE : View.VISIBLE);
        add.setEnabled(edit && book != null);
        this.edit.setVisibility(!editing && managed != null ? View.VISIBLE : View.GONE);
        this.edit.setEnabled(edit);
        routePicker.setVisibility(!editing && routePicker.getCount() > 0 ? View.VISIBLE : View.GONE);
        routePicker.setEnabled(edit);
        managerPicker.setVisibility(!editing && managed != null ? View.VISIBLE : View.GONE);
        managerPicker.setEnabled(edit);
        routeDetails.setVisibility(editing || managed == null ? View.GONE : View.VISIBLE);
        if (!editing && managed != null) routeDetails.setText(managed.route().hotel() + "  " + managed.route().phone()
                + "\n指定接送點：" + managed.route().stop() + "\n" + managed.guest()
                + (managed instanceof Stay ready ? "（" + ready.romaji() + "）" : "（缺姓名拼音，請編輯補上）") + " · " + managed.number()
                + " · " + managed.people() + " 人 · 行李 " + managed.bags() + " 件");
        callHeading.setVisibility(editing ? View.GONE : View.VISIBLE);
        simulation.setVisibility(editing ? View.GONE : View.VISIBLE);
        simulation.setEnabled(edit && !editing);
        key.setEnabled(edit);
        boolean showKey = !editing && !simulated();
        key.setVisibility(showKey ? View.VISIBLE : View.GONE);
        remember.setVisibility(showKey ? View.VISIBLE : View.GONE);
        remember.setEnabled(edit && validKey(apiKey()) && !apiKey().equals(loadedKey));
        forget.setVisibility(showKey && rememberedKey.exists() ? View.VISIBLE : View.GONE);
        forget.setEnabled(edit);
        keyStatus.setVisibility(showKey ? View.VISIBLE : View.GONE);
    }

    void prepareArrival(Consumer<Ready> send) {
        if (!canStart()) return;
        Stay stay = selected;
        String line = stay.opening();
        if (simulated()) {
            status.setText("模擬開場：" + line);
            send.accept(new Simulation(stay));
            return;
        }
        String secret = apiKey();
        int version = revision;
        preparing = true;
        status.setText("正在準備到站通知…");
        refresh();
        changed.run();
        activity.runOnUiThread(() -> {
            preparing = false;
            if (activity.isDestroyed()) return;
            refresh();
            if (version == revision && enabled && stay == selected) send.accept(new Live(stay, secret));
            changed.run();
        });
    }

    private EditText input(LinearLayout panel, String label, int limit, int inputType) {
        EditText field = new EditText(activity);
        field.setSingleLine(true);
        field.setSaveEnabled(false);
        field.setInputType(inputType);
        field.setHint(label);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(limit)});
        panel.addView(field);
        return field;
    }

    private static String value(EditText field) {
        return field.getText().toString().trim();
    }

    static boolean validKey(String value) {
        return value != null && value.matches("sk-[A-Za-z0-9_-]{20,297}");
    }

    private static void watch(EditText field, Runnable onChange) {
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { onChange.run(); }
            @Override public void afterTextChanged(Editable s) {}
        });
    }
}
