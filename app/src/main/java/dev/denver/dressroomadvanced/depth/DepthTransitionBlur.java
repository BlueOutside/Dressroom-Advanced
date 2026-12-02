package dev.denver.dressroomadvanced;

import android.graphics.Path;
import android.view.View;
import android.view.ViewGroup;
import java.lang.ref.WeakReference;
import java.util.WeakHashMap;

/** Temporary covered blur region: outside and covered regions never overlap. No copied clock. */
final class DepthTransitionBlur {
    static class Surface extends View {
        Surface(android.content.Context context){super(context);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);}
        void submit(Object info) throws ReflectiveOperationException {Reflect.call(this,"semSetBlurInfo",info);}
    }
    private record State(WeakReference<ViewGroup> parent,WeakReference<Surface> surface) {}
    private static final WeakHashMap<View,State> states=new WeakHashMap<>();
    private static final View.OnAttachStateChangeListener attached=new View.OnAttachStateChangeListener(){
        public void onViewAttachedToWindow(View view){}
        public void onViewDetachedFromWindow(View view){clear(view);}
    };
    static boolean surface(View view){return view instanceof Surface;}
    static Path covered(Path glyph,Path subject) {
        Path result=new Path(glyph);
        if(subject==null || !result.op(subject,Path.Op.INTERSECT))result.reset();
        return result;
    }
    static void update(View host,Object uncut,Path subject,float strength,WidgetBlurInfo copies) {
        if(!(strength>0 && strength<1) || uncut==null || subject==null
                || !(host.getParent() instanceof android.widget.FrameLayout parent) || !host.isAttachedToWindow()
                || !parent.isShown() || host.getVisibility()==View.GONE
                || host.getWidth()<=0 || host.getHeight()<=0) {clear(host);return;}
        try {
            Path covered=covered(copies.baseShape(uncut,host.getWidth(),host.getHeight()),subject);
            if(covered.isEmpty()){clear(host);return;}
            State state=states.get(host);Surface fill=state==null?null:state.surface.get();
            if(state!=null && state.parent.get()!=parent){clear(host);fill=null;}
            if(fill==null) {
                fill=new Surface(host.getContext());parent.addView(fill,parent.indexOfChild(host));
                states.put(host,new State(new WeakReference<>(parent),new WeakReference<>(fill)));
                host.addOnAttachStateChangeListener(attached);
            }
            if(!present(host,fill,parent,uncut,covered,strength,copies))clear(host);
        }catch(ReflectiveOperationException | RuntimeException | LinkageError unavailable){clear(host);}
    }
    static boolean present(View host,Surface fill,ViewGroup parent,Object uncut,Path covered,
            float strength,WidgetBlurInfo copies) throws ReflectiveOperationException {
        if(!(parent instanceof android.widget.FrameLayout))return false;
        android.widget.FrameLayout.LayoutParams lp=fill.getLayoutParams() instanceof android.widget.FrameLayout.LayoutParams p
                ?p:new android.widget.FrameLayout.LayoutParams(host.getWidth(),host.getHeight());
        int left=host.getLeft()-parent.getPaddingLeft(),top=host.getTop()-parent.getPaddingTop();
        int gravity=android.view.Gravity.TOP|android.view.Gravity.LEFT;
        if(lp.width!=host.getWidth() || lp.height!=host.getHeight() || lp.leftMargin!=left || lp.topMargin!=top || lp.gravity!=gravity) {
            lp.width=host.getWidth();lp.height=host.getHeight();lp.leftMargin=left;lp.topMargin=top;lp.gravity=gravity;
            fill.setLayoutParams(lp);
        }
        fill.layout(host.getLeft(),host.getTop(),host.getRight(),host.getBottom());
        fill.setPivotX(host.getPivotX());fill.setPivotY(host.getPivotY());
        fill.setScaleX(host.getScaleX());fill.setScaleY(host.getScaleY());
        fill.setTranslationX(host.getTranslationX());fill.setTranslationY(host.getTranslationY());
        fill.setTranslationZ(host.getTranslationZ());fill.setElevation(host.getElevation());
        fill.setRotation(host.getRotation());fill.setRotationX(host.getRotationX());fill.setRotationY(host.getRotationY());
        fill.setCameraDistance(host.getCameraDistance());
        fill.setAlpha((1-strength)*host.getAlpha());
        fill.submit(copies.clipped(uncut,covered));
        if(host.getBackground()!=null && fill.getBackground()!=null)
            fill.getBackground().setAlpha(host.getBackground().getAlpha());
        fill.invalidate();return true;
    }
    static void clear(View host) {
        State state=states.remove(host);if(state==null)return;
        host.removeOnAttachStateChangeListener(attached);
        Surface fill=state.surface.get();ViewGroup parent=state.parent.get();
        if(fill!=null) {
            try {fill.submit(null);}catch(ReflectiveOperationException | RuntimeException ignored){}
            if(parent!=null && fill.getParent()==parent)parent.removeView(fill);
        }
    }
}
