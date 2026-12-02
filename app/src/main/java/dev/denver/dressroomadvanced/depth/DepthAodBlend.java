package dev.denver.dressroomadvanced;

import android.view.View;
import java.util.WeakHashMap;

/** Native doze progress is the clock; no independent timer or second clock model. */
final class DepthAodBlend {
    private static final WeakHashMap<View,Float> amounts=new WeakHashMap<>();
    static float strength(float doze) {
        float t=Float.isFinite(doze)?Math.max(0,Math.min(1,doze)):1;
        return 1-t*t*(3-2*t);
    }
    static void update(View clock,float amount) {
        if(!Float.isFinite(amount))return;
        View root=clock.getRootView();
        float value=Math.max(0,Math.min(1,amount));
        Float previous=amounts.put(root,value);
        if(previous==null || Float.compare(previous,value)!=0)DepthEffects.aodBlendChanged(root);
    }
    static Float amount(View view) {return amounts.get(view.getRootView());}
}
