package dev.denver.dressroomadvanced;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Bundle;
import java.util.*;

/** Small capability observations, never a scan, native detector initialization or log upload. */
final class RuntimeDiagnostics {
    static final String WRITE = "reportCapabilities", READ = "readCapabilities";
    static final String[] FLAGS = {"arcLibrary", "sribLibrary", "arcClass", "sribClass",
            "detectorAvailable", "clockBlur", "widgetBlur", "nowBarBlur", "clockBinding", "nativeClockGlass", "graphical"};
    private static final java.util.concurrent.ExecutorService worker =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> { Thread t=new Thread(r,"module-capabilities");t.setDaemon(true);return t; });
    private static final Map<String,Long> last = new HashMap<>();
    private static volatile String moduleApk, moduleVersion;
    private static volatile String lastDetector = "Not initialized in this session";
    private static volatile String editorAbi="Not observed",clockAbi="Not observed";
    private static volatile boolean nativeClockGlass, clockObserved;
    private static final ClassValue<Boolean> glassApi=new ClassValue<>() {
        protected Boolean computeValue(Class<?> type) {
            try {type.getMethod("setClockTextBlur");return true;}
            catch(NoSuchMethodException absent){return false;}
        }
    };

    static void clock(android.view.View view) {
        nativeClockGlass=glassApi.get(view.getClass());
        ClockBinding binding=ClockBinding.of(view);
        clockAbi=(binding.clockStyle?"Clock Style / ":"AOD / ")+binding.abi.label;
        if (!clockObserved) {
            clockObserved = true;
            synchronized (last) { last.remove("runtime"); }
        }
        observe(view.getContext(),"runtime",true);
    }

    static void editor(EditorAbi abi) {editorAbi=abi.label;}

    static String abiLabel(String value) {
        for(EditorAbi abi:EditorAbi.values())if(abi.label.equals(value))return value;
        for(ClockAbi abi:ClockAbi.values())for(String provider:new String[]{"AOD / ","Clock Style / "})
            if((provider+abi.label).equals(value))return value;
        return "Not observed";
    }

    static void module(ApplicationInfo info) { moduleApk=info.sourceDir; }
    static boolean allowed(String role, Set<String> packages) {
        return switch(role) {
            case "editor" -> packages.contains("com.samsung.android.app.dressroom");
            case "runtime" -> packages.contains("com.android.systemui")
                    || packages.contains("com.samsung.android.app.aodservice") || packages.contains("com.samsung.android.app.clockpack");
            case "wallpaper" -> packages.contains("com.samsung.android.wallpaper.live");
            case "nowbar" -> packages.contains("com.android.systemui");
            default -> false;
        };
    }
    static String detectorLabel(String name) {
        String lower=name.toLowerCase(Locale.ROOT);
        return lower.contains("arcsoft") ? "ArcSoft" : lower.contains("srib") ? "SRIB" : "Samsung Object Capture";
    }
    static void used(Context context, Object detector) {
        if(context==null)return;
        lastDetector=detectorLabel(detector.getClass().getName());
        synchronized(last){last.remove("editor");}
        new android.os.Handler(android.os.Looper.getMainLooper()).post(()->observe(context,"editor",false));
    }
    static Bundle store(Context context,Bundle value) {
        try {
            org.json.JSONObject json=new org.json.JSONObject();
            for(String flag:FLAGS)json.put(flag,value.getBoolean(flag));
            if ("nowbar".equals(value.getString("role"))) {
                for (String flag : NativeNowBarCapabilities.FLAGS) json.put(flag, value.getBoolean(flag));
                json.put("aodCode", value.getLong("aodCode"));
                json.put("clockCode", value.getLong("clockCode"));
                json.put("systemUiCode", value.getLong("systemUiCode"));
            }
            for (String key : HookHealth.KEYS)
                if (value.containsKey(key)) json.put(key, value.getInt(key));
            String build=value.getString("module","");
            json.put("module",build.matches("[A-Za-z0-9 ._()+=-]{1,120}")?build:"Unknown");
            json.put("abi",abiLabel(value.getString("abi","")));
            String detector=value.getString("detector","");
            json.put("detector",Set.of("ArcSoft","SRIB","Samsung Object Capture").contains(detector)?detector:"Not initialized in this session");
            json.put("at",System.currentTimeMillis());
            context.getSharedPreferences("capability_observations",0).edit().putString(value.getString("role"),json.toString()).apply();
            return Bundle.EMPTY;
        } catch(org.json.JSONException error){throw new IllegalArgumentException(error);}
    }
    static Bundle read(Context context) {
        Bundle result=new Bundle();
        for(String role:new String[]{"editor","runtime","wallpaper","nowbar"})try {
            String saved=context.getSharedPreferences("capability_observations",0).getString(role,null);
            if(saved==null)continue;
            org.json.JSONObject json=new org.json.JSONObject(saved);Bundle value=new Bundle();
            for(String flag:FLAGS)value.putBoolean(flag,json.optBoolean(flag));
            if (role.equals("nowbar")) {
                for (String flag : NativeNowBarCapabilities.FLAGS) value.putBoolean(flag, json.optBoolean(flag));
                value.putLong("aodCode", json.optLong("aodCode"));
                value.putLong("clockCode", json.optLong("clockCode"));
                value.putLong("systemUiCode", json.optLong("systemUiCode"));
            }
            for (String key : HookHealth.KEYS)
                if (json.has(key)) value.putInt(key, json.optInt(key));
            value.putString("module",json.optString("module","Unknown"));
            value.putString("abi",abiLabel(json.optString("abi","")));
            value.putString("detector",json.optString("detector","Not observed"));
            value.putLong("at",json.optLong("at"));result.putBundle(role,value);
        }catch(org.json.JSONException ignored){}
        return result;
    }
    static void nowBar(Context context, Bundle capabilities) {
        Context application = context.getApplicationContext();
        Context owner = application == null ? context : application;
        Bundle snapshot = new Bundle(capabilities);
        worker.execute(() -> {
            try {
                if (moduleVersion == null && moduleApk != null) {
                    var info = owner.getPackageManager().getPackageArchiveInfo(moduleApk, 0);
                    if (info != null) moduleVersion = info.versionName + " (" + info.getLongVersionCode() + ")";
                }
                snapshot.putString("role", "nowbar");
                snapshot.putString("module", moduleVersion == null ? "Unknown" : moduleVersion);
                snapshot.putLong("aodCode", NativeNowBarCapabilities.packageCode(owner,
                        "com.samsung.android.app.aodservice"));
                snapshot.putLong("clockCode", NativeNowBarCapabilities.packageCode(owner,
                        "com.samsung.android.app.clockpack"));
                snapshot.putLong("systemUiCode", NativeNowBarCapabilities.packageCode(owner,
                        "com.android.systemui"));
                owner.getContentResolver().call(SettingsProvider.URI, WRITE, null, snapshot);
            } catch (Exception | LinkageError unavailable) { /* Retry from a later live stack observation. */ }
        });
    }
    static void observe(Context context, String role, boolean clockBinding) {
        if(context==null)return;
        if(android.os.Looper.myLooper()!=android.os.Looper.getMainLooper()) {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(()->observe(context,role,clockBinding));
            return;
        }
        synchronized(last){
            long now=android.os.SystemClock.uptimeMillis();
            Long previous=last.get(role);
            if(previous!=null && now-previous<10_000)return;
            last.put(role,now);
        }
        // View/submission state is read on the caller's main thread, not on the IPC worker.
        Bundle snapshot=new Bundle();snapshot.putString("role",role);
        snapshot.putString("abi",role.equals("editor")?editorAbi:role.equals("runtime")?clockAbi:"Not observed");
        int[] metrics = HookHealth.values();
        for (int i = 0; i < metrics.length; i++) snapshot.putInt(HookHealth.KEYS[i], metrics[i]);
        snapshot.putBoolean("clockBinding",clockBinding);
        snapshot.putBoolean("nativeClockGlass",nativeClockGlass);
        snapshot.putBoolean("graphical",role.equals("wallpaper"));
        snapshot.putBoolean("clockBlur",BlurAppearance.available(context,"clockBlur"));
        snapshot.putBoolean("widgetBlur",BlurAppearance.available(context,"widgetBlur"));
        snapshot.putBoolean("nowBarBlur",BlurAppearance.available(context,"nowBarBlur"));
        Context app=context.getApplicationContext();if(app==null)app=context;
        Context owner=app;
        worker.execute(()->{
            try {
                if(moduleVersion==null && moduleApk!=null) {
                    try {
                        var info=owner.getPackageManager().getPackageArchiveInfo(moduleApk,0);
                        if(info!=null)moduleVersion=info.versionName+" ("+info.getLongVersionCode()+")";
                    } catch(RuntimeException unreadable){}
                }
                snapshot.putString("module",moduleVersion==null?"Unknown":moduleVersion);
                snapshot.putString("detector",lastDetector);
                if(role.equals("editor")) {
                    ClassLoader loader=owner.getClassLoader();
                    snapshot.putBoolean("arcLibrary",ObjectCaptureBackend.library(loader,"objectcapture_jni.arcsoft"));
                    snapshot.putBoolean("sribLibrary",ObjectCaptureBackend.library(loader,"dvs.camera.samsung"));
                    snapshot.putBoolean("arcClass",has(loader,"com.samsung.android.app.sdk.deepsky.objectcapture.impl.ArcSoftObjectCaptureImpl"));
                    snapshot.putBoolean("sribClass",has(loader,"com.samsung.android.app.sdk.deepsky.objectcapture.impl.SribObjectCaptureImpl"));
                    snapshot.putBoolean("detectorAvailable",ObjectCaptureBackend.available(loader));
                }
                owner.getContentResolver().call(SettingsProvider.URI,WRITE,null,snapshot);
            } catch(Exception | LinkageError ignored) { /* Diagnostics never gate a feature. */ }
        });
    }
    private static boolean has(ClassLoader loader,String name) {
        try {Class.forName(name,false,loader);return true;}
        catch(ClassNotFoundException | LinkageError ignored){return false;}
    }
}
