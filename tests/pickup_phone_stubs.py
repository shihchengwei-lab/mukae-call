"""Offline Android Telecom and Shizuku ports for exercising the production call owner."""
from pathlib import Path


def phone_stubs(directory):
    sources = {
        "android.util.Base64": """
            public static final int DEFAULT=0, NO_WRAP=2;
            public static byte[] decode(String data,int flags){return java.util.Base64.getDecoder().decode(data);}
            public static String encodeToString(byte[] data,int flags){return java.util.Base64.getEncoder().encodeToString(data);}
        """,
        "android.app.role.RoleManager": 'public static final String ROLE_DIALER="dialer"; public boolean isRoleHeld(String role){return true;}',
        "android.content.ComponentName": "public ComponentName(String pkg,String name){}",
        "android.os.Looper": "public static Looper getMainLooper(){return new Looper();}",
        "android.os.Handler": """
            public Handler(Looper l){}
            public static final java.util.Map<Long,java.util.List<Runnable>> timers=new java.util.HashMap<>();
            public void removeCallbacks(Runnable r){timers.values().forEach(jobs->jobs.remove(r));}
            public static java.util.Queue<Runnable> posted;
            public void post(Runnable r){if(posted==null)r.run();else posted.add(r);}
            public void postDelayed(Runnable r,long delay){timers.computeIfAbsent(delay,k->new java.util.ArrayList<>()).add(r);}
            public static void fire(long delay){var jobs=timers.remove(delay);if(jobs!=null) jobs.forEach(Runnable::run);}
        """,
        "android.os.IBinder": None,
        "android.os.Binder": "public static int getCallingUid(){return 2000;}",
        "android.os.Bundle": """
            private final java.util.Map<String,Object> values=new java.util.HashMap<>();
            public void putString(String key,String value){values.put(key,value);}
            public String getString(String key){return (String)values.get(key);}
            public void putParcelable(String key,Object value){values.put(key,value);}
            public void putBundle(String key,Bundle value){values.put(key,value);}
            public Bundle getBundle(String key){return (Bundle)values.get(key);}
        """,
        "android.net.Uri": """private String scheme,number;
            public static Uri fromParts(String scheme,String number,String fragment){
                Uri uri=new Uri();uri.scheme=scheme;uri.number=number;return uri;}
            public String getScheme(){return scheme;} public String getSchemeSpecificPart(){return number;}""",
        "android.telecom.PhoneAccountHandle": "",
        "android.telecom.PhoneAccount": """public static final int CAPABILITY_SIM_SUBSCRIPTION=1;
            public static final String SCHEME_TEL="tel"; public boolean hasCapabilities(int value){return true;}""",
        "android.telecom.TelecomManager": """
            public static final String EXTRA_PHONE_ACCOUNT_HANDLE="sim", EXTRA_OUTGOING_CALL_EXTRAS="marker";
            public final PhoneAccountHandle sim=new PhoneAccountHandle(); public int dials;
            public android.os.Bundle marker; public android.net.Uri address;
            public boolean occupied; public boolean throwAfterSubmit; public boolean isInCall(){return occupied;}
            public PhoneAccountHandle getDefaultOutgoingPhoneAccount(String scheme){return sim;}
            public java.util.List<PhoneAccountHandle> getCallCapablePhoneAccounts(){return java.util.List.of(sim);}
            public PhoneAccount getPhoneAccount(PhoneAccountHandle handle){return new PhoneAccount();}
            public void placeCall(android.net.Uri number,android.os.Bundle extras){
                dials++;address=number;marker=extras.getBundle(EXTRA_OUTGOING_CALL_EXTRAS);if(throwAfterSubmit)throw new IllegalStateException("lost reply");}
        """,
        "android.telecom.Call": """
            public static final int STATE_DIALING=1,STATE_ACTIVE=4,STATE_HOLDING=3,STATE_DISCONNECTED=7,STATE_DISCONNECTING=10;
            public int hangups; public final Details details=new Details();
            public final StringBuilder tones=new StringBuilder(); public Character sounding;
            public void disconnect(){hangups++;} public Details getDetails(){return details;}
            public void playDtmfTone(char key){if(sounding!=null)throw new IllegalStateException("two tones");sounding=key;tones.append(key);}
            public void stopDtmfTone(){sounding=null;}
            public static class Details {
                public static final int DIRECTION_OUTGOING=2;
                public android.os.Bundle marker;public android.net.Uri address;public PhoneAccountHandle sim;public int state;
                public android.os.Bundle getIntentExtras(){return marker;} public android.net.Uri getHandle(){return address;}
                public PhoneAccountHandle getAccountHandle(){return sim;} public int getState(){return state;}
                public int getCallDirection(){return DIRECTION_OUTGOING;}
            }
        """,
        "rikka.shizuku.Shizuku": """
            public static android.content.ServiceConnection connection;
            public static void bindUserService(UserServiceArgs args,android.content.ServiceConnection c){connection=c;}
            public static void unbindUserService(UserServiceArgs args,android.content.ServiceConnection c,boolean remove){}
            public static boolean pingBinder(){return true;} public static int getUid(){return 2000;}
            public static int getVersion(){return 13;} public static int checkSelfPermission(){return 0;}
            public static class UserServiceArgs {
                public UserServiceArgs(android.content.ComponentName name){}
                public UserServiceArgs tag(String t){return this;} public UserServiceArgs processNameSuffix(String s){return this;}
                public UserServiceArgs daemon(boolean d){return this;} public UserServiceArgs version(int v){return this;}
            }
        """,
        "dev.pixelprobe.mobile.ProbeUserService": 'static final String SHIZUKU_PERMISSION="fake";',
        "dev.pixelprobe.mobile.IProbe": """
            public static final IProbe audio=new IProbe(); public ILiveResult result; public int starts; public int progress; public Runnable onStart=()->{}, onPoll=()->{};
            static class Stub {static IProbe asInterface(android.os.IBinder b){return audio;}}
            boolean startLive(String key,String arrivalNotice,android.os.IBinder owner,ILiveResult result)
                throws android.os.RemoteException {this.result=result;starts++;onStart.run();return true;}
            int liveProgress() throws android.os.RemoteException {onPoll.run();return progress;}
            void stop() throws android.os.RemoteException {}
        """,
        "dev.pixelprobe.mobile.ILiveResult": 'public abstract void deliver(String text) throws android.os.RemoteException; public abstract void pressKeys(String keys, IKeysPressed done) throws android.os.RemoteException; public abstract static class Stub extends ILiveResult {}',
        "dev.pixelprobe.mobile.IKeysPressed": 'public abstract void pressed(String outcome) throws android.os.RemoteException; public abstract static class Stub extends IKeysPressed {}',
    }
    paths = []
    for name, body in sources.items():
        package, simple = name.rsplit(".", 1)
        declaration = "public class " + simple
        if simple == "IBinder": declaration = "public interface IBinder"
        if simple == "Binder": declaration += " implements IBinder"
        if simple in ("ILiveResult", "IKeysPressed"): declaration = "public abstract class " + simple
        path = Path(directory, *package.split("."), simple + ".java")
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(f"package {package};\n{declaration} {{\n{body or ''}\n}}", encoding="utf-8")
        paths.append(path)
    return paths
