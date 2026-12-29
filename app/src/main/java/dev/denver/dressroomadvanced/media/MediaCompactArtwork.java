package dev.denver.dressroomadvanced;

import dev.denver.dressroomadvanced.AnimatedCoverProvider.MediaTextNormalize;

import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/** Native compact image ownership. Native shape, alpha, shader and touch handling stay in place. */
final class MediaCompactArtwork {
    private static final Map<View, State> states = new WeakHashMap<>(); // main thread
    private static final Set<Class<?>> installed = java.util.Collections.newSetFromMap(new WeakHashMap<>());
    private static final class State {
        final WeakReference<ImageView> image;
        final String identity;
        Drawable original, submitted;
        Bitmap frame, artwork;
        long frameGeneration;
        State(ImageView image, String identity) { this.image = new WeakReference<>(image); this.identity = identity; }
    }
    record Ticket(WeakReference<View> card, Object state, long generation) {}

    static void install(DressroomModule module, ClassLoader loader) {
        if (android.os.Build.VERSION.SDK_INT < 37) return;
        try {
            var bind = OneUi9MediaBinding.compactArtworkBind(loader);
            if (installed.contains(bind.getDeclaringClass())) return;
            module.hook(bind).setId("dressroom-advanced.compact-artwork").intercept(chain -> {
                Object result = chain.proceed();
                try { bind((View) chain.getThisObject(), chain.getArg(0), null); }
                catch (ReflectiveOperationException | RuntimeException error) { DressroomModule.note("Compact artwork refresh", error); }
                return result;
            });
            module.deoptimize(bind);
            for (var caller : DexSignatures.callers(bind)) module.deoptimize(caller.method(loader));
            installed.add(bind.getDeclaringClass());
            android.util.Log.i(DressroomModule.TAG, "Compact artwork binding installed");
        } catch (Exception | LinkageError error) { module.report("Optional compact artwork unavailable", error); }
    }

    private static AnimatedCoverProvider.TrackQuery query(View card, Object item) throws ReflectiveOperationException {
        if (item == null) return null;
        Object data = Reflect.call(item, "getFaceWidgetMediaData");
        if (data == null) return null;
        Object title = Reflect.call(data, "getSong"), performer = Reflect.call(data, "getArtist"), source = Reflect.call(data, "getPackageName");
        if (!(title instanceof CharSequence) || !(performer instanceof CharSequence) || !(source instanceof String pkg)) return null;
        String song = title.toString(), artist = performer.toString();
        var current = LiveMediaTracker.latestTrack(1440);
        if (current == null) current = LiveMediaTracker.currentTrack(card.getContext(), 1440);
        return matches(current, pkg, artist, song) ? current : null;
    }

    static boolean matches(AnimatedCoverProvider.TrackQuery track, String pkg, String artist, String song) {
        return track != null && track.isValid() && track.packageName().equals(pkg)
                && MediaTextNormalize.normalize(track.artist()).equals(MediaTextNormalize.normalize(artist))
                && MediaTextNormalize.normalize(track.song()).equals(MediaTextNormalize.normalize(song));
    }

    private static State bind(View card, Object item, Bitmap expanded) throws ReflectiveOperationException {
        State state = states.get(card);
        ImageView image = find(card);
        if (image == null && state != null) {
            ImageView moving = state.image.get();
            if (moving != null && moving.isAttachedToWindow() && moving.getWindowToken() == card.getWindowToken()) image = moving;
        }
        if (image == null) { clear(card); return null; }
        var query = query(card, item);
        if (query == null) { clear(card); return null; }
        boolean online = MediaArtworkUncap.online(card.getContext());
        String identity = query.playbackKey() + "|" + query.mediaId() + "|" + online;
        if (state == null || state.image.get() != image || !identity.equals(state.identity)) {
            clear(card); state = new State(image, identity); states.put(card, state);
        }
        if (image.getDrawable() != state.submitted) state.original = image.getDrawable();
        Bitmap nativeBitmap = state.original instanceof BitmapDrawable drawable ? drawable.getBitmap() : null;
        Bitmap cached = online ? MediaArtworkUncap.cachedArtwork(query) : null;
        Bitmap best = larger(state.artwork, larger(nativeBitmap,
                larger(expanded, larger(cached, LiveMediaTracker.artworkFor(query)))));
        state.artwork = best;
        apply(state, valid(state.frame) ? state.frame : best);
        return state;
    }

    static void retainStatic(View card, Bitmap expanded) {
        try { bind(card, Reflect.call(card, "getItem"), expanded); }
        catch (ReflectiveOperationException | RuntimeException error) { DressroomModule.note("Compact artwork handoff", error); }
    }

    static Ticket beginFrame(View card, Bitmap expanded, Bitmap fallback) {
        try {
            if (!MediaArtworkUncap.online(card.getContext())) return null;
            State state = bind(card, Reflect.call(card, "getItem"), expanded);
            if (state == null) return null;
            // The blur sampler reuses its buffers. The compact pill must own an immutable copy.
            if (valid(fallback)) state.frame = fallback.copy(Bitmap.Config.ARGB_8888, false);
            apply(state, state.frame);
            return new Ticket(new WeakReference<>(card), state, ++state.frameGeneration);
        } catch (ReflectiveOperationException | RuntimeException error) {
            DressroomModule.note("Compact live-frame handoff", error); return null;
        }
    }

    static void finishFrame(Ticket ticket, Bitmap decoded) {
        if (ticket == null || !valid(decoded)) return;
        View card = ticket.card.get(); State state = card == null ? null : states.get(card);
        if (state != ticket.state || state.frameGeneration != ticket.generation || !card.isAttachedToWindow()) {
            decoded.recycle(); return;
        }
        try {
            // Metadata can change before Samsung rebinds its image.
            var current = query(card, Reflect.call(card, "getItem"));
            if (current == null || !MediaArtworkUncap.online(card.getContext())
                    || !(current.playbackKey() + "|" + current.mediaId() + "|true").equals(state.identity)) {
                decoded.recycle(); return;
            }
        } catch (ReflectiveOperationException | RuntimeException error) { decoded.recycle(); return; }
        state.frame = decoded; apply(state, decoded);
    }

    private static void apply(State state, Bitmap bitmap) {
        ImageView image = state.image.get();
        if (image == null || !valid(bitmap)) return;
        if (image.getDrawable() instanceof BitmapDrawable drawable && drawable.getBitmap() == bitmap) return;
        image.setImageBitmap(bitmap); state.submitted = image.getDrawable();
    }

    static void clear(View card) {
        State state = states.remove(card);
        ImageView image = state == null ? null : state.image.get();
        if (image != null && image.getDrawable() == state.submitted) image.setImageDrawable(state.original);
    }

    static Bitmap larger(Bitmap first, Bitmap second) {
        if (!valid(first)) return valid(second) ? second : null;
        if (!valid(second)) return first;
        return Math.min(second.getWidth(), second.getHeight()) > Math.min(first.getWidth(), first.getHeight()) ? second : first;
    }
    private static boolean valid(Bitmap bitmap) { return bitmap != null && !bitmap.isRecycled(); }
    private static ImageView find(View view) {
        try {
            if (view instanceof ImageView image && view.getId() != View.NO_ID
                    && view.getResources().getResourceEntryName(view.getId()).equals("album_art")) return image;
        } catch (android.content.res.Resources.NotFoundException ignored) {}
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            ImageView image = find(group.getChildAt(i)); if (image != null) return image;
        }
        return null;
    }
}
