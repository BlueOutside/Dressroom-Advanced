package dev.denver.dressroomadvanced;

import android.view.View;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/** A temporary platform frame-rate request, owned only while graphical coverage is moving. */
final class GraphicalDepthCadence {
    private static final Map<View,Lease> leases=new WeakHashMap<>(); // main thread only
    private static boolean unavailable;
    private static final class Lease {
        final float previous;
        long until;
        Lease(float previous) {this.previous=previous;}
    }
    static void moving(View target,long now) {
        if(unavailable)return;
        View root=target.getRootView();
        if(root==null || !root.isAttachedToWindow()) return;
        try {
            Lease lease=leases.get(root);
            if(lease==null) {
                lease=new Lease(root.getRequestedFrameRate());
                root.setRequestedFrameRate(View.REQUESTED_FRAME_RATE_CATEGORY_HIGH);leases.put(root,lease);
            }
            lease.until=now+300;
        } catch(RuntimeException | LinkageError error) {
            unavailable=true;clear();DressroomModule.note("Optional graphical display cadence",error);
        }
    }
    static void maintain(Iterable<View> targets,long now) {
        Set<View> roots=Collections.newSetFromMap(new IdentityHashMap<>());
        for(View target:targets)roots.add(target.getRootView());
        leases.entrySet().removeIf(item->{
            if(item.getKey().isAttachedToWindow() && roots.contains(item.getKey()) && now<item.getValue().until)return false;
            restore(item.getKey(),item.getValue());return true;
        });
    }
    static void clear() {
        for(var item:leases.entrySet())restore(item.getKey(),item.getValue());
        leases.clear();
    }
    private static void restore(View root,Lease lease) {
        // A later native writer owns its new request; do not overwrite it on cleanup.
        try {
            if(Float.compare(root.getRequestedFrameRate(),View.REQUESTED_FRAME_RATE_CATEGORY_HIGH)==0)
                root.setRequestedFrameRate(lease.previous);
        } catch(RuntimeException | LinkageError ignored) {}
    }
}
