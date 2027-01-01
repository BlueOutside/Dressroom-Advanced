package dev.denver.dressroomadvanced;

import android.content.Context;
import android.os.Bundle;
import java.util.*;

final class CompatibilityStatus {
    record Row(String section,String title,String detail) {}
    record Report(List<Row> rows,String text) {}
    static Report collect(Context context) {
        List<Row> rows=new ArrayList<>();
        rows.add(new Row("Device","Phone",android.os.Build.MODEL));
        int oneUi=PlatformGate.oneUiVersion();
        rows.add(new Row("Device","Android / One UI",android.os.Build.VERSION.RELEASE+" (SDK "+android.os.Build.VERSION.SDK_INT+") / "+(oneUi>0?oneUi/10000+"."+(oneUi%10000)/100:"Unknown")));
        rows.add(new Row("Device","Version gate",PlatformGate.supported()?"Within the supported version range; individual features may differ":"Outside the module's supported version range"));
        String[] packages={context.getPackageName(),"com.samsung.android.app.dressroom","com.samsung.android.app.aodservice","com.samsung.android.app.clockpack","com.android.systemui","com.samsung.android.wallpaper.live"};
        String[] names={"Dressroom Advanced","Dressroom","AOD","Clock Style","SystemUI","Samsung live wallpaper"};
        String module="Unknown";
        String[] versions = new String[packages.length];
        for(int i=0;i<packages.length;i++) {
            String version;
            try {var info=context.getPackageManager().getPackageInfo(packages[i],0);version=info.versionName+" ("+info.getLongVersionCode()+")";}
            catch(Exception unavailable){version="Not installed / not visible";}
            versions[i] = version;
            if(i==0)module=version;
            rows.add(new Row("App versions",names[i],version));
        }
        rows.add(new Row("Blur","Disable window blurs",setting(context,true,"disable_window_blurs")?"On - system window blur is disabled":"Off"));
        rows.add(new Row("Blur","Reduce transparency",setting(context,false,"accessibility_reduce_transparency")?"On - blur customization is restricted":"Off"));
        android.view.WindowManager wm=context.getSystemService(android.view.WindowManager.class);
        rows.add(new Row("Blur","Platform window-blur flag",wm!=null && wm.isCrossWindowBlurEnabled()?"Enabled":"Not enabled (captured/vendor blur may still work)"));
        Bundle observations=null;
        try {observations=context.getContentResolver().call(SettingsProvider.URI,RuntimeDiagnostics.READ,null,null);}
        catch(Exception unavailable){ /* Display unknown, never infer disabled hooks. */ }
        for(String role:new String[]{"editor","runtime","wallpaper"}) {
            Bundle value=observations==null?null:observations.getBundle(role);
            if(value==null) {rows.add(new Row("Hook observations",role,"Not observed yet - open the editor/lockscreen with this build loaded"));continue;}
            String loaded=value.getString("module","Unknown");
            String age=android.text.format.DateFormat.format("yyyy-MM-dd HH:mm:ss",value.getLong("at")).toString();
            rows.add(new Row("Hook observations",role,"Last observed "+age+"; loaded "+loaded+(loaded.equals("Unknown")?" - loaded build could not be read":loaded.equals(module)?"":" - differs from installed build; reload this process")));
            if(!role.equals("wallpaper"))rows.add(new Row("Hook observations",role+" / selected shim",value.getString("abi","Not observed")));
            if (!role.equals("wallpaper") && value.containsKey("hookIssues")) {
                String abi = value.getString("abi", "");
                int provider = role.equals("editor") ? 1 : abi.startsWith("Clock Style / ") ? 3
                        : abi.startsWith("AOD / ") ? 2 : 4;
                int issues = value.getInt("hookIssues");
                for (HookHealth.Failure issue : HookHealth.Failure.values()) {
                    if ((issues & issue.bit) == 0) continue;
                    rows.add(new Row("Installation failures seen", role + " / " + issue.title,
                            names[provider] + " " + versions[provider] + " (installed now). "
                                    + issue.fallback + ". A later retry may have succeeded."));
                }
                int ms = value.getInt("providerMs", -1);
                if (ms >= 0) rows.add(new Row("Hook observations", role + " / first provider install",
                        ms + " ms, DEX session queries " + value.getInt("queryMs")
                                + " ms, scans " + value.getInt("dexScans") + ", cache hits "
                                + value.getInt("dexHits") + ", warm sources " + value.getInt("warmSources")));
                rows.add(new Row("Hook observations", role + " / shared draw hooks",
                        value.getInt("drawInstalls") + " installs, " + value.getInt("drawRemovals")
                                + " removals in this process"));
                int samples = value.getInt("parentSamples");
                if (samples > 0) rows.add(new Row("Hook observations", role + " / text depth",
                        samples + " sampled walks, " + value.getInt("parentSteps") + " parent steps, "
                                + value.getInt("parentMisses") + " misses"));
            }
            if(role.equals("editor")) {
                rows.add(new Row("Depth","ArcSoft",found(value,"arcLibrary","arcClass")));
                rows.add(new Row("Depth","SRIB",found(value,"sribLibrary","sribClass")));
                rows.add(new Row("Depth","Detector availability",value.getBoolean("detectorAvailable")?"Available to the editor; initialization is a separate check":"Unavailable in this observed editor session"));
                rows.add(new Row("Depth","Last initialized detector",value.getString("detector","Not observed")));
            }
            if(role.equals("runtime")) {
                rows.add(new Row("Hook observations","Clock binding",value.getBoolean("clockBinding")?"Observed successfully":"Not observed"));
                rows.add(new Row("Blur","Clock glass support",value.getBoolean("nativeClockGlass")?"Present in the observed renderer":"Absent in the observed renderer (expected on stock One UI 8.0)"));
            }
            if(role.equals("wallpaper"))rows.add(new Row("Depth","Native Graphic engine",value.getBoolean("graphical")?"Observed - does not require SRIB/ArcSoft":"Not observed"));
            if(!role.equals("wallpaper"))for(String surface:new String[]{"clockBlur","widgetBlur","nowBarBlur"})
                rows.add(new Row("Blur",role+" / "+switch(surface){case "clockBlur"->"Clock blur";case "widgetBlur"->"Widget blur";default->"Now Bar blur";},value.getBoolean(surface)?"Backend available when observed":"Backend unavailable when observed; check system restrictions and provider support"));
        }
        StringBuilder text=new StringBuilder("Dressroom Advanced compatibility report\n");
        for(Row row:rows)text.append(row.section).append(" / ").append(row.title).append(": ").append(row.detail).append('\n');
        text.append("Observations are historical, not proof that every feature works. No wallpaper paths, images, serials or logs are included.\n");
        return new Report(List.copyOf(rows),text.toString());
    }
    private static String found(Bundle value,String library,String sdk) {
        return "Library "+(value.getBoolean(library)?"found":"not found")+"; SDK class "+(value.getBoolean(sdk)?"found":"not found")+". This does not test initialization.";
    }
    private static boolean setting(Context context,boolean global,String key) {
        return global?android.provider.Settings.Global.getInt(context.getContentResolver(),key,0)!=0
                :android.provider.Settings.System.getInt(context.getContentResolver(),key,0)!=0;
    }
}
