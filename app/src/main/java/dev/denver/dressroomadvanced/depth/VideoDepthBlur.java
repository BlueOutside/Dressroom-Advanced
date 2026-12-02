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
    private static final WeakHashMap<View, WeakReference<Host>> owners = new WeakHashMap<>();
    private static WidgetBlurInfo copies;
    private static Host owner(View host) {
        WeakReference<Host> reference = owners.get(host);
        return reference == null ? null : reference.get();
    }
    static boolean ready(View clock) {
        Host state=hosts.get(clock);
        View host=state==null?null:state.view.get();
        return host!=null && owner(host)==state && host.isAttachedToWindow()
                && (state.covered || host.isShown());
    }

    static void submitted(View clock, View host, Object info, float x, float y, Path glyph) {
        Host old=hosts.get(clock);
        boolean keep=info!=null && old!=null && old.view.get()==host && DepthEffects.transitioning(clock);
        release(clock,keep);
        // A native submission is authoritative even when the incoming clock has no depth.
        Host previous = owner(host);
        owners.remove(host);
        if (previous != null && previous.covered && host.getVisibility() == View.INVISIBLE)
            host.setVisibility(View.VISIBLE);
        if (!DepthEffects.hasSubject(clock) || info == null) {DepthTransitionBlur.clear(host);return;}
        try {
            if (copies == null) copies = new WidgetBlurInfo(info.getClass());
            if (!copies.supportsPathClip()) {DepthTransitionBlur.clear(host);return;}
            Object template=glyph==null?copies.copy(info):copies.clipped(info,glyph);
            Host state = new Host(clock,host, template, x, y);
            hosts.put(clock, state);
            owners.put(host, new WeakReference<>(state));
            refresh(clock);
        } catch (ReflectiveOperationException | RuntimeException error) {
            release(clock);
            DepthTransitionBlur.clear(host);
        }
    }

    static boolean refresh(View clock) {
        Host state = hosts.get(clock);
        View host = state == null ? null : state.view.get();
        if (host == null) { hosts.remove(clock); return false; }
        // Native transitions reuse one surface for multiple clock instances. Only the
        // latest actual submission may reclip it; an outgoing clone keeps no ownership.
        if (owner(host) != state) return true;
        if (!host.isAttachedToWindow() || (!host.isShown() && !state.covered)
                || (state.covered && host.getVisibility() == View.GONE)) {
            DepthTransitionBlur.clear(host);
            return true;
        }
        if (state.covered && host.getParent() instanceof View parent && !parent.isShown()) {
            DepthTransitionBlur.clear(host);
            return true;
        }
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
            DepthTransitionBlur.update(host,template,subject,DepthEffects.cutStrength(clock),copies);
            Path visible = copies.visible(template, host.getWidth(), host.getHeight(), subject);
            // Samsung treats an empty clip as unrestricted blur. Keep the uncut template,
            // hide only our fully occluded host, and restore it when the subject moves away.
            if (visible.isEmpty()) {
                if (host.getVisibility() == View.VISIBLE) {
                    state.covered=true;
                    host.setVisibility(View.INVISIBLE);
                }
                return true;
            }
            Object info = copies.clipped(template, visible);
            refreshing = true;
            try { Reflect.call(host, "semSetBlurInfo", info); }
            finally { refreshing = false; }
            if (state.covered) {
                state.covered=false;
                if (host.getVisibility() == View.INVISIBLE) host.setVisibility(View.VISIBLE);
            }
            host.invalidate();
            return true;
        } catch (ReflectiveOperationException | RuntimeException error) {
            release(clock);
            return false;
        }
    }
    // Samsung submission hooks run synchronously on the main thread, including reentrant calls.
    private static boolean refreshing;
    static boolean refreshing() { return refreshing; }
    static void cleared(View host) {
        DepthTransitionBlur.clear(host);
        Host state = owner(host);
        if (state == null) return;
        for (var entry : hosts.entrySet()) {
            if (entry.getValue() != state) continue;
            release(entry.getKey());
            return;
        }
    }

    static void release(View clock) {
        release(clock,false);
    }
    private static void release(View clock,boolean keepTransition) {
        Host state = hosts.remove(clock);
        View host = state == null ? null : state.view.get();
        if (host == null || owner(host) != state) return;
        if(!keepTransition)DepthTransitionBlur.clear(host);
        owners.remove(host);
        // Only undo the INVISIBLE state we own. A native GONE/hidden parent still wins.
        if (state.covered && host.getVisibility() == View.INVISIBLE)
            host.setVisibility(View.VISIBLE);
    }

    static void clear() {
        for (View clock : new java.util.ArrayList<>(hosts.keySet())) release(clock);
        owners.clear();
    }
}
