package dev.denver.dressroomadvanced;

import android.graphics.Path;
import android.graphics.Matrix;
import android.view.View;
import java.lang.ref.WeakReference;
import java.util.WeakHashMap;

/** Reclips Samsung's original glyph blur; moving subjects must not rerasterise the entire clock. */
final class VideoDepthBlur {
    private static final class Host {
        final WeakReference<View> view;
        final Object original;
        final float x,y;
        final Matrix clockAtSubmit=new Matrix();
        final Matrix inverse=new Matrix(),current=new Matrix(),delta=new Matrix();
        final float[] hostOrigin=new float[2],point=new float[2];
        boolean covered;
        Host(View clock,View view,Object original,float x,float y) {
            this.view=new WeakReference<>(view);this.original=original;this.x=x;this.y=y;
            clock.transformMatrixToGlobal(clockAtSubmit);
            view.transformMatrixToGlobal(current);current.mapPoints(hostOrigin);
        }
    }
    private static final WeakHashMap<View, Host> hosts = new WeakHashMap<>();
    private static WidgetBlurInfo copies;
    static boolean ready(View clock) {
        Host state=hosts.get(clock);
        View host=state==null?null:state.view.get();
        return host!=null && host.isAttachedToWindow() && (state.covered || host.isShown());
    }

    static void submitted(View clock, View host, Object info, float x, float y, Path glyph) {
        if (!DepthEffects.dynamicSubject(clock)) { hosts.remove(clock); return; }
        if (info == null) { hosts.remove(clock); return; }
        try {
            if (copies == null) copies = new WidgetBlurInfo(info.getClass());
            if (!copies.supportsPathClip()) return;
            Object template=glyph==null?copies.copy(info):copies.clipped(info,glyph);
            hosts.put(clock, new Host(clock,host, template, x, y));
            refresh(clock);
        } catch (ReflectiveOperationException | RuntimeException error) {
            hosts.remove(clock);
        }
    }

    static boolean refresh(View clock) {
        Host state = hosts.get(clock);
        View host = state == null ? null : state.view.get();
        if (host == null) { hosts.remove(clock); return false; }
        if (!host.isAttachedToWindow() || (!host.isShown() && !state.covered)) return true;
        if (state.covered && host.getParent() instanceof View parent && !parent.isShown()) return true;
        try {
            state.current.reset();host.transformMatrixToGlobal(state.current);
            state.point[0]=state.point[1]=0;state.current.mapPoints(state.point);
            float originX=state.x+state.point[0]-state.hostOrigin[0],originY=state.y+state.point[1]-state.hostOrigin[1];
            Object template=state.original;
            state.current.reset();clock.transformMatrixToGlobal(state.current);
            if((!state.current.equals(state.clockAtSubmit) || originX!=state.x || originY!=state.y)
                    && state.clockAtSubmit.invert(state.inverse)) {
                Path glyph=copies.path(state.original);
                if(glyph!=null) {
                    state.delta.setConcat(state.current,state.inverse);
                    state.delta.preTranslate(state.x,state.y);state.delta.postTranslate(-originX,-originY);
                    Path moved=new Path();glyph.transform(state.delta,moved);template=copies.clipped(state.original,moved);
                }
            }
            Path subject = DepthEffects.nativeSubjectPath(clock,originX,originY);
            Path visible = copies.visible(template, host.getWidth(), host.getHeight(), subject);
            // Samsung treats an empty clip as unrestricted blur. Keep the uncut template,
            // hide only our fully occluded host, and restore it when the subject moves away.
            if (visible.isEmpty()) {
                state.covered=true;
                host.setVisibility(View.INVISIBLE);
                return true;
            }
            Object info = copies.clipped(template, visible);
            refreshing = true;
            try { Reflect.call(host, "semSetBlurInfo", info); }
            finally { refreshing = false; }
            if (state.covered) { state.covered=false; host.setVisibility(View.VISIBLE); }
            host.invalidate();
            return true;
        } catch (ReflectiveOperationException | RuntimeException error) {
            hosts.remove(clock);
            return false;
        }
    }
    // Samsung submission hooks run synchronously on the main thread, including reentrant calls.
    private static boolean refreshing;
    static boolean refreshing() { return refreshing; }
    static void clear() { hosts.clear(); }
}
