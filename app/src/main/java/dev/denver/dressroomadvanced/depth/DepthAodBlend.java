package dev.denver.dressroomadvanced;

import android.view.View;
import java.lang.ref.WeakReference;
import java.util.WeakHashMap;

/** Native doze progress is the clock; no independent timer or second clock model. */
final class DepthAodBlend {
    private record Observation(WeakReference<View> clock, float amount) {}
    private static final WeakHashMap<View,Observation> amounts=new WeakHashMap<>();
    private static final java.util.Set<View> watched=java.util.Collections.newSetFromMap(new WeakHashMap<>());
    private static final View.OnAttachStateChangeListener attachment=new View.OnAttachStateChangeListener() {
        @Override public void onViewAttachedToWindow(View view) {}
        @Override public void onViewDetachedFromWindow(View view) {
            java.util.ArrayList<View> changed=new java.util.ArrayList<>();
            var iterator=amounts.entrySet().iterator();
            while(iterator.hasNext()) {
                var entry=iterator.next();
                if(entry.getValue().clock.get()==view) {
                    changed.add(entry.getKey());
                    iterator.remove();
                }
            }
            for(View root:changed)DepthEffects.aodBlendChanged(root);
        }
    };
    static float strength(float doze) {
        float t=Float.isFinite(doze)?Math.max(0,Math.min(1,doze)):1;
        return 1-t*t*(3-2*t);
    }
    static void update(View clock,float amount) {
        if(!Float.isFinite(amount))return;
        if(watched.add(clock))clock.addOnAttachStateChangeListener(attachment);
        View root=clock.getRootView();
        float value=Math.max(0,Math.min(1,amount));
        Observation previous=amounts.get(root);
        boolean sameAmount=previous!=null && previous.amount==value;
        if(sameAmount && previous.clock.get()==clock)return;
        amounts.put(root,new Observation(new WeakReference<>(clock),value));
        // A second renderer can emit the same progress for this window. Transfer
        // ownership for detach cleanup without rebuilding the same cut twice.
        if(!sameAmount)DepthEffects.aodBlendChanged(root);
    }
    static Float amount(View view) {
        View root=view.getRootView();
        Observation observation=amounts.get(root);
        if(observation==null)return null;
        View clock=observation.clock.get();
        if(clock==null || clock.getRootView()!=root) {
            amounts.remove(root);
            return null;
        }
        return observation.amount;
    }
}
