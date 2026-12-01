package dev.denver.dressroomadvanced;

import android.os.Bundle;
import android.os.IBinder;
import android.os.SharedMemory;
import java.util.LinkedHashMap;

/** Provider-side descriptor exchange only; no pixels, inference, or wallpaper mutations over Binder. */
final class GraphicalDepthBroker {
    static final String REGISTER = "registerGraphicalDepth", READ = "readGraphicalDepth", REMOVE = "removeGraphicalDepth";
    private final LinkedHashMap<IBinder, Slot> slots = new LinkedHashMap<>();
    private record Slot(SharedMemory memory, String source, String channel, boolean preview, int which,
                        int wallpaper, IBinder.DeathRecipient death) {}

    synchronized Bundle call(String method, Bundle data) {
        if (data == null) return Bundle.EMPTY;
        if (REGISTER.equals(method)) {
            IBinder owner = data.getBinder("owner");
            SharedMemory memory = data.getParcelable("memory", SharedMemory.class);
            String source = GraphicalDepthScene.canonicalPackage(data.getString("source", ""));
            int width = data.getInt("width"), height = data.getInt("height");
            try {
                if (owner == null || memory == null || !owner.isBinderAlive() || source.isEmpty()
                        || source.length() > 240 || memory.getSize() != GraphicalDepthPacket.bytes(width, height))
                    throw new IllegalArgumentException("Invalid graphical channel");
                Slot previous = slots.get(owner);
                if (previous != null && previous.channel.equals(data.getString("channel", ""))) {
                    // A renewed registration keeps the same descriptor alive while readers marshal it.
                    if (memory != previous.memory) memory.close();
                    slots.remove(owner); slots.put(owner, previous);
                    Bundle ok = new Bundle(); ok.putBoolean("ready", true); return ok;
                }
                remove(owner);
                IBinder.DeathRecipient death = () -> { synchronized (this) { remove(owner); } };
                owner.linkToDeath(death, 0);
                while (slots.size() >= 4) remove(slots.keySet().iterator().next());
                slots.put(owner, new Slot(memory, source, data.getString("channel", ""), data.getBoolean("preview"),
                        data.getInt("which"), data.getInt("wallpaper", -1), death));
                android.util.Log.i(DressroomModule.TAG, "Graphical depth channel ready: " + source
                        + " preview=" + data.getBoolean("preview") + " which=" + data.getInt("which"));
                Bundle ok = new Bundle(); ok.putBoolean("ready", true); return ok;
            } catch (Exception failure) {
                if (memory != null) memory.close();
                return Bundle.EMPTY;
            }
        }
        if (REMOVE.equals(method)) { remove(data.getBinder("owner")); return Bundle.EMPTY; }
        String source = data.getString("source", "");
        boolean preview = data.getBoolean("preview");
        int which = data.getInt("which"), wallpaper = data.getInt("wallpaper", -1);
        Slot selected = null;
        for (Slot slot : slots.values()) {
            if (slot.preview != preview || !slot.source.equals(source)) continue;
            if (slot.which != which || (!preview && slot.wallpaper != wallpaper)) continue;
            selected = slot;
        }
        if (selected == null) return Bundle.EMPTY;
        Bundle result = new Bundle(); result.putParcelable("memory", selected.memory);
        result.putString("source", selected.source);
        result.putString("channel", selected.channel);
        return result;
    }
    private void remove(IBinder owner) {
        Slot old = slots.remove(owner);
        if (old != null) { owner.unlinkToDeath(old.death, 0); old.memory.close(); }
    }
}
