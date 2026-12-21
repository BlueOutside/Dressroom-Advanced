package dev.denver.dressroomadvanced;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.view.View;
import android.widget.FrameLayout;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

/** Isolated test window. Never included in the production manifest or APK. */
public final class AndroidProbeActivity extends Activity {
    static final class Scene {
        final FrameLayout root;
        Scene(Context context){root=new FrameLayout(context);}
        void attach(View view,int width,int height) {
            root.addView(view,new FrameLayout.LayoutParams(width,height));
            view.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));
            view.layout(0,0,width,height);
            if(!view.isAttachedToWindow() || !view.isShown() || view.getDisplay()==null)
                throw new AssertionError("Fixture needs an attached, visible display window");
        }
        static android.graphics.Bitmap outlinePixels(android.graphics.Outline outline,int width,int height) {
            var root=new android.graphics.RenderNode("probe output");root.setPosition(0,0,200,200);
            var shape=new android.graphics.RenderNode("native outline");shape.setPosition(0,0,width,height);
            shape.setOutline(outline);shape.setClipToOutline(true);
            var canvas=shape.beginRecording(width,height);canvas.drawColor(android.graphics.Color.RED);shape.endRecording();
            canvas=root.beginRecording(200,200);canvas.drawColor(android.graphics.Color.BLUE);
            canvas.scale(200f/width,200f/height);canvas.drawRenderNode(shape);root.endRecording();
            var renderer=new android.graphics.HardwareRenderer();
            try(var reader=android.media.ImageReader.newInstance(200,200,android.graphics.PixelFormat.RGBA_8888,2,
                    android.hardware.HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE|android.hardware.HardwareBuffer.USAGE_GPU_COLOR_OUTPUT)) {
                renderer.setSurface(reader.getSurface());renderer.setContentRoot(root);
                renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw();
                try(var image=reader.acquireLatestImage()) {
                    if(image==null)throw new AssertionError("Outline renderer produced no image");
                    try(var buffer=image.getHardwareBuffer()) {
                        var gpu=android.graphics.Bitmap.wrapHardwareBuffer(buffer,android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB));
                        if(gpu==null)throw new AssertionError("No outline GPU buffer");
                        try{return gpu.copy(android.graphics.Bitmap.Config.ARGB_8888,false);}finally{gpu.recycle();}
                    }
                }
            }finally{renderer.destroy();root.discardDisplayList();shape.discardDisplayList();}
        }
    }
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);setShowWhenLocked(true);setTurnScreenOn(true);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
        Scene scene=new Scene(this);setContentView(scene.root);
        scene.root.post(new Runnable(){
            public void run(){
                // First layout can precede wake/focus, with no second draw scheduled.
                // Wait outside traversal; never fake attachment or visibility.
                if(!scene.root.isAttachedToWindow() || !scene.root.isShown()
                        || !scene.root.hasWindowFocus() || scene.root.getWidth()==0) {
                    scene.root.postDelayed(this,16);return;
                }
                runProbe(scene);
            }
        });
    }
    private void runProbe(Scene scene) {
        String name=getIntent().getStringExtra("probe"),token=getIntent().getStringExtra("token");
        if(token==null || !token.matches("[a-f0-9]{32}")){finish();return;}
        var result=new org.json.JSONObject();var bytes=new ByteArrayOutputStream();
        PrintStream previous=System.out;
        var output=new PrintStream(bytes,true,StandardCharsets.UTF_8);
        var completed=new java.util.concurrent.atomic.AtomicBoolean();
        java.util.function.Consumer<Throwable> complete=failure->{
            if(!completed.compareAndSet(false,true))return;
            System.setOut(previous);output.close();
            try {
                result.put("passed",failure==null);
                if(failure!=null)result.put("error",android.util.Log.getStackTraceString(failure));
                result.put("probe",name);result.put("token",token);
                result.put("output",bytes.toString(StandardCharsets.UTF_8));
                File temp=new File(getFilesDir(),token+".tmp"),done=new File(getFilesDir(),token+".json");
                java.nio.file.Files.writeString(temp.toPath(),result.toString());
                java.nio.file.Files.move(temp.toPath(),done.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }catch(Exception error){android.util.Log.e("AndroidWindowProbe","Cannot write probe result",error);}
            finish();
        };
        System.setOut(output);
        try {
            if(!scene.root.isShown() || !scene.root.isAttachedToWindow())throw new AssertionError("Test window is not shown");
            if("DiyNotificationPanelProbe".equals(name)) {
                DiyNotificationPanelProbe.run(this,scene,complete);return;
            }
            if("AodCoordinatorProbe".equals(name)) {
                AodCoordinatorProbe.run(this,scene,complete);return;
            }
            if("AodPositionProbe".equals(name)) {
                AodPositionProbe.run(this,scene,complete);return;
            }
            if("LyricsPresentationProbe".equals(name)) {
                LyricsPresentationProbe.run(this,scene,complete);return;
            }
            if("LyricsInterludeProbe".equals(name)) {
                LyricsInterludeProbe.run(this,scene,complete);return;
            }
            if("MediaStatusBarToneProbe".equals(name)) {
                MediaStatusBarToneProbe.run(this,scene,complete);return;
            }
            if("LyricsVocalProbe".equals(name)) {
                LyricsVocalProbe.run(this,scene,complete);return;
            }
            if("GraphicalDepthVisibilityProbe".equals(name)) {
                GraphicalDepthVisibilityProbe.run(this,scene,complete);return;
            }
            if("EditorAdvancedFallbackProbe".equals(name)) {
                EditorAdvancedFallbackProbe.run(this,scene,complete);return;
            }
            switch(name==null?"":name) {
                case "EditorLiveBlurProbe" -> EditorLiveBlurProbe.run(this);
                case "NowBarBlurPreviewProbe" -> NowBarBlurPreviewProbe.run(this,scene);
                case "MediaAuxiliaryPageProbe" -> MediaAuxiliaryPageProbe.run(this,scene);
                case "EditorScrollProbe" -> EditorScrollProbe.run(this,scene);
                case "DiyNotificationPrivacyProbe" -> DiyNotificationPrivacyProbe.run(this,scene);
                case "DiyColorInputProbe" -> DiyColorInputProbe.run(this,scene);
                case "LocalizationResourcesProbe" -> LocalizationResourcesProbe.run(this,scene);
                case "MediaCompactArtworkProbe" -> MediaCompactArtworkProbe.run(this,scene);
                case "ClockContentClipProbe" -> ClockContentClipProbe.run(this,scene);
                case "WidgetPlacementOrderProbe" -> WidgetPlacementOrderProbe.run(this,scene);
                case "WidgetMovementOwnershipProbe" -> WidgetMovementOwnershipProbe.run(this,scene);
                case "DepthViewMotionProbe" -> DepthViewMotionProbe.run(this,scene);
                case "ClockLabelLayoutProbe" -> ClockLabelLayoutProbe.run(this,scene);
                case "ClockNestedProfileProbe" -> ClockNestedProfileProbe.run(this,scene);
                default -> throw new IllegalArgumentException("Unknown window probe");
            }
            complete.accept(null);
        }catch(Throwable failure) {
            complete.accept(failure);
        }
    }
}
