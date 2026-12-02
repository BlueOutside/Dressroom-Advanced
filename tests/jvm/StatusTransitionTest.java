package dev.denver.dressroomadvanced;

import java.util.Set;

public final class StatusTransitionTest {
    private static void check(boolean value,String reason){if(!value)throw new AssertionError(reason);}
    public static void main(String[] args) {
        check(RuntimeDiagnostics.allowed("editor",Set.of("com.samsung.android.app.dressroom")),"Editor reporter rejected");
        check(!RuntimeDiagnostics.allowed("editor",Set.of("com.android.systemui")),"Runtime impersonated editor");
        check(RuntimeDiagnostics.allowed("runtime",Set.of("com.android.systemui")),"Runtime reporter rejected");
        check(RuntimeDiagnostics.allowed("wallpaper",Set.of("com.samsung.android.wallpaper.live")),"Wallpaper reporter rejected");
        check(!RuntimeDiagnostics.allowed("runtime",Set.of("untrusted.app")),"Unknown reporter accepted");
        check(!RuntimeDiagnostics.allowed("untrusted",Set.of("com.samsung.android.app.dressroom")),"Unknown role accepted");
        check(RuntimeDiagnostics.detectorLabel("impl.SribObjectCaptureImpl").equals("SRIB"),"SRIB mislabeled");
        check(RuntimeDiagnostics.detectorLabel("impl.ArcSoftObjectCaptureImpl").equals("ArcSoft"),"ArcSoft mislabeled");
        check(RuntimeDiagnostics.detectorLabel("/private/file").equals("Samsung Object Capture"),"Unrecognized implementation leaked into report");
        check(DepthAodBlend.strength(0)==1 && DepthAodBlend.strength(1)==0,"Transition endpoints incorrect");
        check(DepthAodBlend.strength(.5f)==.5f,"Half transition incorrect");
        check(DepthAodBlend.strength(-1)==1 && DepthAodBlend.strength(2)==0,"Transition not clamped");
        check(DepthAodBlend.strength(Float.NaN)==0,"Invalid transition value exposed cut");
        float previous=1;
        for(int i=0;i<=100;i++){float next=DepthAodBlend.strength(i/100f);check(next<=previous,"Transition reverses");previous=next;}
        System.out.println("Status reporter allowlist/labels and native AOD blend endpoints/monotonicity: passed");
    }
}
