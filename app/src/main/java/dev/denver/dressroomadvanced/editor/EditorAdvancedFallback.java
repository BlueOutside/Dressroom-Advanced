package dev.denver.dressroomadvanced;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.RelativeLayout;

/** Module entry point when Samsung omits its menu on a wallpaper type. */
final class EditorAdvancedFallback {
    private static final String TAG="dressroom.advanced.hidden-toolbar";
    static void install(Activity activity,EditorWidgets editor) {
        int rootId=id(activity,"editor_root"),previewId=id(activity,"lock_preview"),scrimId=id(activity,"panel_scrim");
        if(rootId==0||previewId==0||!(activity.findViewById(rootId) instanceof RelativeLayout root)
                ||root.findViewWithTag(TAG)!=null)return;
        Button advanced=new Button(activity);advanced.setTag(TAG);
        advanced.setText(ModuleStrings.getOrFallback(activity,R.string.common_advanced,"Advanced"));
        advanced.setAllCaps(false);advanced.setVisibility(View.GONE);
        advanced.setOnClickListener(view->editor.openFromClock(activity));
        RelativeLayout.LayoutParams placement=new RelativeLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,ViewGroup.LayoutParams.WRAP_CONTENT);
        placement.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);placement.addRule(RelativeLayout.CENTER_HORIZONTAL);
        root.addView(advanced,placement);
        android.view.ViewTreeObserver.OnGlobalLayoutListener update=()->{
            View preview=root.findViewById(previewId),scrim=scrimId==0?null:root.findViewById(scrimId);
            WindowInsets insets=root.getRootWindowInsets();
            boolean typing=insets!=null&&insets.isVisible(WindowInsets.Type.ime());
            boolean visible=preview!=null&&preview.isShown()&&!typing
                    &&(scrim==null||!scrim.isShown()||scrim.getAlpha()==0f)&&!editor.nativeToolbarVisible(root);
            int visibility=visible?View.VISIBLE:View.GONE;
            if(advanced.getVisibility()!=visibility)advanced.setVisibility(visibility);
            if(!visible)return;
            int bottom=Math.round(8*root.getResources().getDisplayMetrics().density);
            if(insets!=null)bottom+=insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
            if(placement.bottomMargin!=bottom){placement.bottomMargin=bottom;advanced.setLayoutParams(placement);}
        };
        root.getViewTreeObserver().addOnGlobalLayoutListener(update);
        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
            public void onViewAttachedToWindow(View view){}
            public void onViewDetachedFromWindow(View view){
                if(root.getViewTreeObserver().isAlive())root.getViewTreeObserver().removeOnGlobalLayoutListener(update);
                root.removeOnAttachStateChangeListener(this);
            }
        });
        update.onGlobalLayout();
    }
    private static int id(Activity activity,String name){return activity.getResources().getIdentifier(name,"id",activity.getPackageName());}
}
