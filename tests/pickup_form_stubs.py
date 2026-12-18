"""Small JVM stand-ins for the Android widgets used by PickupForm, never packaged."""
from pathlib import Path


def form_stubs(directory):
    sources = {
        "app.Activity": """
            public class Activity extends android.content.Context {
                public final java.util.List<Runnable> ui = new java.util.ArrayList<>();
                public boolean isDestroyed() { return false; }
                public void runOnUiThread(Runnable action) { ui.add(action); }
            }
        """,
        "content.Context": """
            public class Context {
                public static final int MODE_PRIVATE = 0;
                public Context getApplicationContext() { return this; }
                public int checkSelfPermission(String permission) { return 0; }
                public <T> T getSystemService(Class<T> type) { throw new UnsupportedOperationException(); }
                public android.content.res.AssetManager getAssets() { return new android.content.res.AssetManager(); }
                public android.content.pm.ApplicationInfo getApplicationInfo() { return new android.content.pm.ApplicationInfo(); }
                public java.io.File getFilesDir() { throw new AssertionError(); }
                private final java.io.File noBackup = new java.io.File(System.getProperty("java.io.tmpdir"), java.util.UUID.randomUUID().toString());
                public java.io.File getNoBackupFilesDir() { return noBackup; }
                private final java.util.Map<String,SharedPreferences> disks=new java.util.HashMap<>();
                public SharedPreferences getSharedPreferences(String name, int mode) { return disks.computeIfAbsent(name,k->new SharedPreferences()); }
            }
        """,
        "content.SharedPreferences": """
            public class SharedPreferences {
                private final java.util.Map<String,String> values = new java.util.HashMap<>();
                public String getString(String key, String fallback) { return values.getOrDefault(key, fallback); }
                public boolean getBoolean(String key, boolean fallback) { return Boolean.parseBoolean(getString(key, Boolean.toString(fallback))); }
                public java.util.Map<String,?> getAll() { return new java.util.HashMap<>(values); }
                public Editor edit() { return new Editor(); }
                public class Editor {
                    private final java.util.Map<String,String> updates = new java.util.HashMap<>();
                    public Editor putString(String key,String value) { updates.put(key, value); return this; }
                    public Editor putBoolean(String key, boolean value) { return putString(key, Boolean.toString(value)); }
                    public Editor remove(String key) { updates.put(key,null); return this; }
                    public boolean commit() { updates.forEach((k,v)->{ if(v==null) values.remove(k); else values.put(k,v); }); return true; }
                    public void apply() { commit(); }
                }
            }
        """,
        "content.pm.ApplicationInfo": """
            public class ApplicationInfo { public static final int FLAG_DEBUGGABLE=2; public int flags; }
        """,
        "content.res.AssetManager": r"""
            public class AssetManager {
                public java.io.InputStream open(String name) throws java.io.IOException {
                    if (name.equals("arrival-routes.json")) {
                        String rows = java.nio.file.Files.readString(java.nio.file.Path.of("app/src/main/assets", name)).trim();
                        if (Boolean.getBoolean("test.extra.route")) {
                            String extra = java.nio.file.Files.readString(java.nio.file.Path.of("tests/fixtures/fictional-arrival-route.json"));
                            rows = rows.substring(0,rows.length()-1) + "," + extra + "]";
                        }
                        return new java.io.ByteArrayInputStream(rows.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    }
                    return java.nio.file.Files.newInputStream(java.nio.file.Path.of("app/src/main/assets", name));
                }
            }
        """,
        "text.Editable": "public interface Editable extends CharSequence {}",
        "text.TextWatcher": """public interface TextWatcher {
            void beforeTextChanged(CharSequence s,int start,int count,int after);
            void onTextChanged(CharSequence s,int start,int before,int count);
            void afterTextChanged(Editable s);
        }""",
        "text.InputFilter": """public interface InputFilter { class LengthFilter implements InputFilter {
            public LengthFilter(int n) {}
        }}""",
        "view.Gravity": "public class Gravity { public static final int CENTER_VERTICAL=16; }",
        "view.View": """
            public class View {
                public static final int VISIBLE=0, GONE=8, IMPORTANT_FOR_AUTOFILL_NO=2;
                private boolean enabled=true;
                private int visibility;
                public void setEnabled(boolean enabled) { this.enabled=enabled; }
                public boolean isEnabled() { return enabled; }
                public void setVisibility(int visibility) { this.visibility=visibility; }
                public int getVisibility() { return visibility; }
                public static int generateViewId(){return 1;} public void setId(int v){} public int getId(){return 1;} public void setLabelFor(int i){} public void setLayoutParams(Object p){} public void setTag(Object t){} public boolean requestFocusFromTouch(){return true;}
                public void setImportantForAutofill(int i) {}
            }
        """,
        "widget.LinearLayout": """public class LinearLayout extends android.view.View {
            public static final int VERTICAL=1;
            public LinearLayout(){} public LinearLayout(android.content.Context c){}
            public void setOrientation(int o){} public void setGravity(int i){}
            public static class LayoutParams {public LayoutParams(int w,int h,float weight){}}
            private final java.util.List<android.view.View> children=new java.util.ArrayList<>();
            public android.view.View getChildAt(int i){return children.get(i);}
            public void addView(android.view.View view) {children.add(view);}
        }""",
        "widget.TextView": """public class TextView extends android.view.View {
            public void setTextSize(float s){} public float getTextSize(){return 20;} public void setTextColor(int c){} public void setPadding(int a,int b,int c,int d){} public void setEms(int n){}
            private String text="";
            public TextView(android.content.Context context) {}
            public void setText(CharSequence s) { text=s.toString(); }
            public CharSequence getText() { return text; }
            public int length() { return text.length(); }
        }""",
        "widget.EditText": """public class EditText extends TextView {
            private final java.util.List<android.text.TextWatcher> watchers=new java.util.ArrayList<>();
            public EditText(android.content.Context c) { super(c); }
            public void setSingleLine(boolean b) {}
            public void setSaveEnabled(boolean b) {}
            public void setInputType(int i) {}
            public void setHint(CharSequence s) {}
            public void setFilters(android.text.InputFilter[] filters) {}
            public void addTextChangedListener(android.text.TextWatcher watcher) { watchers.add(watcher); }
            @Override public void setText(CharSequence s) {
                if (getText().toString().contentEquals(s)) return;
                super.setText(s);
                watchers.forEach(w -> w.onTextChanged(s,0,0,s.length()));
            }
        }""",
        "widget.Button": """public class Button extends TextView {
            public interface Listener { void onClick(android.view.View view); }
            private Listener listener;
            public Button(android.content.Context c) { super(c); }
            public void setOnClickListener(Listener value) { listener=value; }
            public void performClick() {
                if (!isEnabled() || getVisibility()!=VISIBLE) throw new AssertionError("Button unavailable");
                listener.onClick(this);
            }
        }""",
        "widget.CheckBox": """public class CheckBox extends Button {
            public interface Listener { void changed(CheckBox box,boolean checked); }
            private Listener listener;
            private boolean checked;
            public CheckBox(android.content.Context c) { super(c); }
            public boolean isChecked() { return checked; }
            public void setChecked(boolean value) { checked=value; if (listener!=null) listener.changed(this,value); }
            public void setOnCheckedChangeListener(Listener value) { listener=value; }
        }""",
        "widget.AdapterView": """public class AdapterView<T> extends android.view.View {
            public interface OnItemSelectedListener {
                void onItemSelected(AdapterView<?> view, android.view.View row,int position,long id);
                void onNothingSelected(AdapterView<?> view);
            }
        }""",
        "widget.ArrayAdapter": """public class ArrayAdapter<T> {
            final java.util.List<T> items;
            public ArrayAdapter(android.content.Context context,int resource,java.util.List<T> values) { items=values; }
            public void setDropDownViewResource(int resource) {}
        }""",
        "widget.Spinner": """public class Spinner extends AdapterView<Object> {
            private ArrayAdapter<?> adapter;
            private OnItemSelectedListener listener;
            private int position;
            public Spinner(android.content.Context context) {}
            public void setAdapter(ArrayAdapter<?> value) { adapter=value; }
            public int getCount() { return adapter.items.size(); }
            public Object getItemAtPosition(int index) { return adapter.items.get(index); }
            public Object getSelectedItem() { return getItemAtPosition(position); }
            public int getSelectedItemPosition() { return position; }
            public void setOnItemSelectedListener(OnItemSelectedListener value) { listener=value; }
            public void setSelection(int index) {
                if (position==index) return;
                position=index;
                if (listener!=null) listener.onItemSelected(this,null,index,index);
            }
        }""",
    }
    paths = []
    for name, source in sources.items():
        qualified = "android." + name
        path = Path(directory) / (qualified.replace(".", "/") + ".java")
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text("package " + qualified.rsplit(".", 1)[0] + ";\n" + source, encoding="utf-8")
        paths.append(path)
    return paths
