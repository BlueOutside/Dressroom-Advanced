package dev.denver.dressroomadvanced;

import android.graphics.*;
import java.util.*;

/** Isolated graphics probe: does not hook processes, apply wallpaper or write module settings. */
public final class VideoDepthRenderProbe {
    public static void main(String[] args) {
        try { run(); System.exit(0); }
        catch (Throwable error) { error.printStackTrace(System.out); System.exit(1); }
    }
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
    private static void run() throws Exception {
        run(true);
    }
    private static void run(boolean platformExempt) throws Exception {
        Bitmap source = Bitmap.createBitmap(20, 24, Bitmap.Config.ARGB_8888);
        source.setPixel(7, 11, 0x80ffffff);
        source.setPixel(8, 11, 0xffffffff);
        source.setPixel(10, 12, 0xffffffff); // odd tile width exercises ALPHA_8 padding
        var tile = VideoDepthBaker.packFrame(0, source);
        var timeline = new VideoDepthTimeline(20, 24, 100, List.of(tile));
        VideoDepthTrack track = VideoDepthTrack.decode(timeline.encode());
        var decode = VideoDepthTrack.class.getDeclaredMethod("decodeFrame", int.class);
        decode.setAccessible(true);
        var frame = (VideoDepthTrack.DecodedFrame) decode.invoke(track, 0);
        Bitmap clock = Bitmap.createBitmap(20, 24, Bitmap.Config.ARGB_8888);
        clock.eraseColor(Color.WHITE);
        Matrix matrix = new Matrix(); matrix.setTranslate(frame.bounds().left, frame.bounds().top);
        Paint erase = new Paint(Paint.FILTER_BITMAP_FLAG);
        erase.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_OUT));
        new Canvas(clock).drawBitmap(frame.mask(), matrix, erase);
        check((clock.getPixel(7, 11) >>> 24) == 127, "Lost 8-bit feathering on a real Canvas");
        check((clock.getPixel(8, 11) >>> 24) == 0, "Opaque subject did not cut the clock");
        check((clock.getPixel(9, 11) >>> 24) == 255, "Subject hole was filled");
        check((clock.getPixel(0, 0) >>> 24) == 255, "Cropped matte shifted the cut");
        Region region = new Region(); region.setPath(frame.path(), new Region(0, 0, 20, 24));
        check(region.contains(8, 11) && !region.contains(9, 11), "Native blur path loses holes");
        Path drawn=new Path();drawn.addRect(7,11,9,12,Path.Direction.CW);drawn.addRect(10,12,11,13,Path.Direction.CW);
        var vector=new VideoDepthTrack.DecodedFrame(drawn,128,new Rect(7,11,11,13),drawn,20,24);
        clock.eraseColor(Color.WHITE);
        vector.draw(new Canvas(clock),new Matrix(),erase,new Matrix());
        check(vector.mask()==null&&vector.drawable(),"Uniform graphical mask still allocates a bitmap");
        check((clock.getPixel(7,11)>>>24)==127&&(clock.getPixel(10,12)>>>24)==127,"Vector mask lost uniform soft alpha");
        check((clock.getPixel(9,11)>>>24)==255&&(clock.getPixel(0,0)>>>24)==255,"Vector mask filled a hole or shifted its origin");
        check(erase.getAlpha()==255,"Frame draw leaked paint opacity");
        if(platformExempt) {
        Class<?> builderType = Class.forName("android.view.SemBlurInfo$Builder");
        Object builder = builderType.getConstructor(int.class).newInstance(0);
        Path glyph = new Path(); glyph.addRect(0, 0, 20, 24, Path.Direction.CW);
        builderType.getMethod("setBackgroundClipPath", Path.class).invoke(builder, glyph);
        Object info = builderType.getMethod("build").invoke(builder);
        WidgetBlurInfo copies = new WidgetBlurInfo(info.getClass());
        Object clipped = copies.clipped(info, copies.visible(info, 20, 24, frame.path()));
        Region visible = new Region(); visible.setPath(copies.path(clipped), new Region(0, 0, 20, 24));
        check(!visible.contains(8, 11) && visible.contains(0, 0), "Sem blur clipping is inverted");
        Region original = new Region(); original.setPath(copies.path(info), new Region(0, 0, 20, 24));
        check(original.contains(8, 11), "Reclipping mutated Samsung's original blur");
        }
        track.close(); source.recycle(); clock.recycle();
        System.out.println("Real Canvas soft alpha, cropped padding and holes: passed; platform Sem copies="+platformExempt);
    }

    public static void run(android.content.Context context) throws Exception {
        // The temporary unprivileged Activity cannot reflect Samsung's hidden constructor.
        // Keep real SemBlurInfo checks in the platform-exempt standalone entry point.
        run(false);
        var entriesField=DepthEffects.class.getDeclaredField("entries");entriesField.setAccessible(true);
        var activeField=DepthEffects.class.getDeclaredField("hasEntries");activeField.setAccessible(true);
        var copiesField=VideoDepthBlur.class.getDeclaredField("copies");copiesField.setAccessible(true);
        Map entries=(Map)entriesField.get(null);boolean previousActive=activeField.getBoolean(null);
        Object previousCopies=copiesField.get(null);
        Bitmap mask=Bitmap.createBitmap(2,2,Bitmap.Config.ARGB_8888);mask.eraseColor(Color.WHITE);
        Class<?> entryType=Class.forName("dev.denver.dressroomadvanced.DepthEffects$Entry");
        var ctor=entryType.getDeclaredConstructor(byte[].class,Bitmap.class);ctor.setAccessible(true);
        Object entry=ctor.newInstance(new byte[]{1,2,3},mask);
        for(String name:new String[]{"enabled","editor"}) { var f=entryType.getDeclaredField(name);f.setAccessible(true);f.setBoolean(entry,true); }
        var setFrame=entryType.getDeclaredMethod("setDynamicFrame",VideoDepthTrack.DecodedFrame.class);setFrame.setAccessible(true);
        var clearFrame=entryType.getDeclaredMethod("setDynamicEmpty");clearFrame.setAccessible(true);
        Path all=new Path();all.addRect(0,0,2,2,Path.Direction.CW);
        setFrame.invoke(entry,new VideoDepthTrack.DecodedFrame(mask,new Rect(0,0,2,2),all,2,2));
        TestHost clock=new TestHost(context),host=new TestHost(context);clock.layout(0,0,20,24);host.layout(0,0,20,24);
        TestHost cadence=new TestHost(context);float previousRate=cadence.getRequestedFrameRate();
        GraphicalDepthCadence.moving(cadence,1000);
        check(cadence.getRequestedFrameRate()==android.view.View.REQUESTED_FRAME_RATE_CATEGORY_HIGH,"Moving depth did not request high cadence");
        GraphicalDepthCadence.maintain(java.util.List.of(cadence),1100);
        check(cadence.getRequestedFrameRate()==android.view.View.REQUESTED_FRAME_RATE_CATEGORY_HIGH,"Active frame-rate lease expired early");
        GraphicalDepthCadence.maintain(java.util.List.of(cadence),1400);
        check(Float.compare(cadence.getRequestedFrameRate(),previousRate)==0,"Idle frame-rate lease was not restored");
        GraphicalDepthCadence.moving(cadence,1500);cadence.setRequestedFrameRate(android.view.View.REQUESTED_FRAME_RATE_CATEGORY_NORMAL);
        GraphicalDepthCadence.clear();
        check(cadence.getRequestedFrameRate()==android.view.View.REQUESTED_FRAME_RATE_CATEGORY_NORMAL,"Cleanup overwrote native frame-rate request");
        Path glyph=new Path();glyph.addRect(0,0,20,24,Path.Direction.CW);
        TestBlurInfo info=new TestBlurInfo(0,null,0,0,0,0,0,0,0);info.mClipPath=glyph;
        try {
            copiesField.set(null,new WidgetBlurInfo(TestBlurInfo.class));entries.put(clock,entry);activeField.setBoolean(null,true);
            VideoDepthBlur.submitted(clock,host,info,0,0,glyph);
            check(host.getVisibility()==android.view.View.INVISIBLE,"Fully covered glyph exposed full-host blur");
            check(host.submitted==null,"Empty clip was sent to Samsung");
            clearFrame.invoke(entry);
            check(VideoDepthBlur.refresh(clock),"Covered blur host could not refresh");
            check(host.getVisibility()==android.view.View.VISIBLE,"Occlusion left the host permanently hidden");
            check(host.submitted!=null&&!host.submitted.mClipPath.isEmpty(),"Uncovered glyph lost its blur");
            Region restored=new Region();restored.setPath(host.submitted.mClipPath,new Region(0,0,20,24));
            check(restored.contains(10,12),"Uncut glyph template was lost");
            android.graphics.Rect window=context.getSystemService(android.view.WindowManager.class).getCurrentWindowMetrics().getBounds();
            Path small=new Path();small.addRect(0,0,20,24,Path.Direction.CW);
            setFrame.invoke(entry,new VideoDepthTrack.DecodedFrame(small,255,new Rect(0,0,20,24),small,window.width(),window.height()));
            host.layout(0,0,500,500);host.setVisibility(android.view.View.VISIBLE);
            VideoDepthBlur.submitted(clock,host,info,0,0,glyph);
            check(host.getVisibility()==android.view.View.INVISIBLE,"Small subject did not cover initial glyph");
            clock.setTranslationX(50);clock.setTranslationY(50);
            check(VideoDepthBlur.refresh(clock)&&host.getVisibility()==android.view.View.VISIBLE,"Moving glyph out of coverage left blur hidden");
            Region shifted=new Region();shifted.setPath(host.submitted.mClipPath,new Region(0,0,500,500));
            check(shifted.contains(60,60)&&!shifted.contains(10,10),"Native blur glyph stayed at its previous position");
            clock.setTranslationX(0);clock.setTranslationY(0);
            VideoDepthBlur.submitted(clock,host,info,0,0,glyph);
            check(host.getVisibility()==android.view.View.INVISIBLE,"Lifecycle fixture was not covered");
            DepthBlurHooks.clockBlurSubmitted(host,null);
            check(host.getVisibility()==android.view.View.VISIBLE,"Native clear stranded a depth-hidden host");
            VideoDepthBlur.submitted(clock,host,info,0,0,glyph);
            host.setVisibility(android.view.View.GONE);
            VideoDepthBlur.release(clock);
            check(host.getVisibility()==android.view.View.GONE,"Depth cleanup overrode native GONE");
            host.setVisibility(android.view.View.VISIBLE);
            VideoDepthBlur.submitted(clock,host,info,0,0,glyph);
            VideoDepthBlur.clear();
            check(host.getVisibility()==android.view.View.VISIBLE,"Full cleanup stranded a covered blur host");

            TestHost outgoing=new TestHost(context);outgoing.layout(0,0,20,24);
            entries.put(outgoing,entry);
            try {
                VideoDepthBlur.submitted(outgoing,host,info,0,0,glyph);
                VideoDepthBlur.submitted(clock,host,info,0,0,glyph);
                check(!VideoDepthBlur.ready(outgoing)&&VideoDepthBlur.ready(clock),"Shared host retained two owners");
                outgoing.setTranslationX(50);
                check(VideoDepthBlur.refresh(outgoing)&&host.getVisibility()==android.view.View.INVISIBLE,
                        "Outgoing clone rewrote the current owner's clip");
                VideoDepthBlur.release(outgoing);
                check(host.getVisibility()==android.view.View.INVISIBLE,"Outgoing clone exposed current owner's covered host");
                VideoDepthBlur.release(clock);
                check(host.getVisibility()==android.view.View.VISIBLE,"Current owner could not release its host");
                VideoDepthBlur.submitted(clock,host,info,0,0,glyph);
                TestHost nativeClock=new TestHost(context);nativeClock.layout(0,0,20,24);
                VideoDepthBlur.submitted(nativeClock,host,info,0,0,glyph);
                check(!VideoDepthBlur.ready(clock)&&host.getVisibility()==android.view.View.VISIBLE,
                        "Clock without depth could not take over a shared native host");
            } finally { entries.remove(outgoing); VideoDepthBlur.release(outgoing); }

            Class<?> keyType=Class.forName("dev.denver.dressroomadvanced.GraphicalDepthClient$Key");
            var keyConstructor=keyType.getDeclaredConstructors()[0];keyConstructor.setAccessible(true);
            Object key=keyConstructor.newInstance("com.samsung.android.wallpaper.content.gate85",true,2,-1,0);
            var drawable=GraphicalDepthClient.class.getDeclaredMethod("drawable",android.view.View.class,keyType);drawable.setAccessible(true);
            check(Boolean.TRUE.equals(drawable.invoke(null,clock,key)),"Visible editor rejected graphical frames");
            clock.windowVisibility=android.view.View.GONE;
            check(clock.isShown()&&!Boolean.TRUE.equals(drawable.invoke(null,clock,key)),"Hidden editor window kept sampling");
            clock.windowVisibility=android.view.View.VISIBLE;
            check(Boolean.TRUE.equals(drawable.invoke(null,clock,key)),"Reopened editor could not resume sampling");

            // A new widget/clock can join a paused native scene, with no changed pixels
            // for the worker to publish. It must receive even an empty cached frame.
            TestHost replacement=new TestHost(new android.content.ContextWrapper(context) {
                @Override public String getPackageName() { return "com.samsung.android.app.dressroom"; }
            });
            replacement.layout(0,0,20,24);
            Object replacementEntry=ctor.newInstance(new byte[]{1,2,3},mask);
            for(String name:new String[]{"enabled","editor"}) {
                var f=entryType.getDeclaredField(name);f.setAccessible(true);f.setBoolean(replacementEntry,true);
            }
            var presentedField=GraphicalDepthClient.class.getDeclaredField("presented");presentedField.setAccessible(true);
            Map presented=(Map)presentedField.get(null);
            Object mainKey=keyConstructor.newInstance("com.samsung.android.wallpaper.content.gate85",true,2,-1,ScreenIdentity.MAIN);
            android.os.Bundle profile=new android.os.Bundle();profile.putString(DepthMetadata.GRAPHICAL,"com.samsung.android.wallpaper.content.gate85");
            profile.putInt(ScreenIdentity.FIELD,ScreenIdentity.MAIN);
            var dynamicEmpty=entryType.getDeclaredField("dynamicEmpty");dynamicEmpty.setAccessible(true);
            var replaySource=DepthEffects.class.getDeclaredField("activeGraphicalSource");replaySource.setAccessible(true);
            Object priorReplaySource=replaySource.get(null);
            try {
                replaySource.set(null,"com.samsung.android.wallpaper.content.gate85");
                entries.put(replacement,replacementEntry);presented.put(mainKey,null);
                GraphicalDepthClient.bind(replacement,profile,true);
                check(dynamicEmpty.getBoolean(replacementEntry),"Paused empty scene retained a new owner's seed mask");
                var frame=new VideoDepthTrack.DecodedFrame(small,255,new Rect(0,0,20,24),small,window.width(),window.height());
                presented.put(mainKey,frame);
                GraphicalDepthClient.bind(replacement,profile,true);
                var dynamic=entryType.getDeclaredField("dynamicFrame");dynamic.setAccessible(true);
                check(dynamic.get(replacementEntry)==frame,"Stationary scene was not replayed on rebind");
            } finally {
                GraphicalDepthClient.bind(replacement,profile,false);entries.remove(replacement);presented.remove(mainKey);
                replaySource.set(null,priorReplaySource);
            }
            var source=DepthEffects.class.getDeclaredField("activeGraphicalSource");source.setAccessible(true);
            Object previousSource=source.get(null);
            try {
                source.set(null,"com.samsung.android.wallpaper.content.gate85");
                setFrame.invoke(entry,new VideoDepthTrack.DecodedFrame(mask,new Rect(0,0,2,2),all,2,2));
                var viewportField=entryType.getDeclaredField("editorViewport");viewportField.setAccessible(true);
                TestHost viewport=new TestHost(context);viewport.layout(0,0,200,400);
                viewport.setPivotX(0);viewport.setPivotY(0);viewport.setScaleX(.8f);viewport.setScaleY(.8f);
                viewport.setTranslationX(50);viewport.setTranslationY(20);
                viewportField.set(entry,new java.lang.ref.WeakReference<>(viewport));
                var transform=DepthEffects.class.getDeclaredMethod("subjectTransform",android.view.View.class,entryType,float.class,float.class);
                transform.setAccessible(true);
                Matrix first=new Matrix((Matrix)transform.invoke(null,clock,entry,0f,0f));
                clock.setTranslationX(110);clock.setTranslationY(210);
                Matrix moved=new Matrix((Matrix)transform.invoke(null,clock,entry,0f,0f));
                check(first.equals(moved),"Dragging clock moved the native scene mask");
                float[] point={1,1};moved.mapPoints(point);
                check(Math.abs(point[0]-130)<.01f&&Math.abs(point[1]-180)<.01f,"Graphical viewport scale/origin incorrect");
            } finally {source.set(null,previousSource);}
        } finally {
            entries.remove(clock);activeField.setBoolean(null,previousActive);copiesField.set(null,previousCopies);VideoDepthBlur.clear();mask.recycle();
        }
        System.out.println("Dynamic blur fully covered/uncovered host and original glyph restoration: passed");
    }
    public static final class TestBlurInfo {
        public Path mClipPath;
        public float mCornerRadiusTL,mCornerRadiusTR,mCornerRadiusBR,mCornerRadiusBL;
        public TestBlurInfo(int mode,Bitmap bitmap,int radius,int color,float tl,float tr,float br,float bl,int scale) {}
    }
    public static final class TestHost extends android.view.View {
        TestBlurInfo submitted;
        int windowVisibility=VISIBLE;
        TestHost(android.content.Context context) { super(context); }
        @Override public boolean isAttachedToWindow() { return true; }
        @Override public boolean isShown() { return getVisibility()==VISIBLE; }
        @Override public int getWindowVisibility() { return windowVisibility; }
        public void semSetBlurInfo(TestBlurInfo info) { submitted=info; }
    }
}
