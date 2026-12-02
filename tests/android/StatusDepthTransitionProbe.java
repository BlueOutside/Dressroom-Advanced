package dev.denver.dressroomadvanced;

import android.content.Context;
import android.graphics.*;
import android.os.Bundle;
import android.view.View;
import android.widget.FrameLayout;
import java.util.Map;

public final class StatusDepthTransitionProbe {
    private static void check(boolean value,String reason){if(!value)throw new AssertionError(reason);}
    static final class Fill extends DepthTransitionBlur.Surface {
        Object info;
        Fill(Context context){super(context);}
        @Override void submit(Object info){this.info=info;}
    }
    static void run(Context context) throws Exception {
        Bundle observation=new Bundle();observation.putString("role","editor");
        observation.putString("module","/private/wallpaper/image.jpg");observation.putString("detector","/private/file");
        observation.putString("wallpaperPath","/private/wallpaper/image.jpg");observation.putBoolean("arcLibrary",true);
        RuntimeDiagnostics.store(context,observation);
        Bundle recorded=RuntimeDiagnostics.read(context).getBundle("editor");
        check(recorded.getBoolean("arcLibrary"),"Library observation lost");
        check(recorded.getString("module").equals("Unknown"),"Raw path entered report");
        check(!recorded.containsKey("wallpaperPath"),"Unexpected snapshot field retained");
        check(recorded.getString("detector").equals("Not initialized in this session"),"Unrecognized backend entered report");

        var entriesField=DepthEffects.class.getDeclaredField("entries");entriesField.setAccessible(true);
        var activeField=DepthEffects.class.getDeclaredField("hasEntries");activeField.setAccessible(true);
        Map entries=(Map)entriesField.get(null);boolean previousActive=activeField.getBoolean(null);
        Class<?> entryType=Class.forName("dev.denver.dressroomadvanced.DepthEffects$Entry");
        var constructor=entryType.getDeclaredConstructor(byte[].class,Bitmap.class);constructor.setAccessible(true);
        Bitmap mask=Bitmap.createBitmap(2,2,Bitmap.Config.ARGB_8888);mask.eraseColor(Color.WHITE);
        Object entry=constructor.newInstance(new byte[]{1,2,3},mask);
        for(String flag:new String[]{"enabled","hideOnAod","runtimeMotion"}){var field=entryType.getDeclaredField(flag);field.setAccessible(true);field.setBoolean(entry,true);}
        View clock=new View(context);clock.layout(0,0,2,2);
        var erase=DepthEffects.class.getDeclaredMethod("eraseSubject",Canvas.class,View.class,entryType,Matrix.class);erase.setAccessible(true);
        try {
            entries.put(clock,entry);activeField.setBoolean(null,true);
            for(float amount:new float[]{0,.25f,.5f,.75f,1}) {
                DepthAodBlend.update(clock,amount);
                Bitmap result=Bitmap.createBitmap(2,2,Bitmap.Config.ARGB_8888);result.eraseColor(Color.WHITE);
                erase.invoke(null,new Canvas(result),clock,entry,new Matrix());
                int expected=Math.round(255*(1-DepthAodBlend.strength(amount)));
                check(Math.abs(Color.alpha(result.getPixel(0,0))-expected)<=1,"Depth alpha did not follow native doze");
                result.recycle();
            }
            check(!DepthEffects.hasVisibleSubject(clock),"AOD endpoint retained depth cut");
            DepthAodBlend.update(clock,0);check(DepthEffects.hasVisibleSubject(clock),"Wake did not restore cut");
            WidgetContentClip.apply(clock,true);check(clock.getClipToOutline(),"Full cut lost native outline");
            DepthAodBlend.update(clock,.5f);WidgetContentClip.apply(clock,true);
            check(!clock.getClipToOutline(),"Binary outline bypassed partial-alpha cut");
        } finally {WidgetContentClip.apply(clock,false);entries.remove(clock);activeField.setBoolean(null,previousActive);mask.recycle();}

        Path glyph=new Path();glyph.addRect(0,0,20,20,Path.Direction.CW);
        Path subject=new Path();subject.addRect(10,0,30,20,Path.Direction.CW);
        Path cover=DepthTransitionBlur.covered(glyph,subject),outside=DepthGeometry.subtractFast(glyph,subject);
        Region insideRegion=new Region(),outsideRegion=new Region();
        insideRegion.setPath(cover,new Region(0,0,30,30));outsideRegion.setPath(outside,new Region(0,0,30,30));
        for(int y=0;y<20;y++)for(int x=0;x<20;x++)
            check(insideRegion.contains(x,y)!=outsideRegion.contains(x,y),"Blur regions overlap or leave a hole");
        FrameLayout parent=new FrameLayout(context);parent.layout(0,0,200,200);parent.setTranslationX(30);
        View host=new View(context);parent.addView(host);host.layout(10,20,30,40);host.setScaleX(.8f);host.setAlpha(.8f);
        Fill fill=new Fill(context);parent.addView(fill,0);
        var info=new VideoDepthRenderProbe.TestBlurInfo(0,null,0,0,0,0,0,0,0);info.mClipPath=glyph;
        var copies=new WidgetBlurInfo(info.getClass());
        check(DepthTransitionBlur.present(host,fill,parent,info,cover,.5f,copies),"Blur fill could not be positioned");
        check(Math.abs(fill.getAlpha()-.4f)<.001f&&host.getAlpha()==.8f,"Transition faded the native host");
        Matrix hostGlobal=new Matrix(),fillGlobal=new Matrix();host.transformMatrixToGlobal(hostGlobal);fill.transformMatrixToGlobal(fillGlobal);
        float[] h={0,0},f={0,0};hostGlobal.mapPoints(h);fillGlobal.mapPoints(f);
        check(Math.abs(h[0]-f[0])<.01f&&Math.abs(h[1]-f[1])<.01f,"Blur fill is displaced");
        var statesField=DepthTransitionBlur.class.getDeclaredField("states");statesField.setAccessible(true);
        Class<?> stateType=Class.forName("dev.denver.dressroomadvanced.DepthTransitionBlur$State");
        var stateCtor=stateType.getDeclaredConstructors()[0];stateCtor.setAccessible(true);
        ((Map)statesField.get(null)).put(host,stateCtor.newInstance(new java.lang.ref.WeakReference<>(parent),new java.lang.ref.WeakReference<>(fill)));
        VideoDepthBlur.submitted(new View(context),host,info,0,0,glyph);
        check(fill.info==null&&fill.getParent()==null,"Transition blur fill survived cleanup");
        android.util.Log.i("StatusDepthProbe","PASS: private observations, native cut alpha, split blur geometry and cleanup");
    }
}
