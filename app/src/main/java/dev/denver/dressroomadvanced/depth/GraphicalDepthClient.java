package dev.denver.dressroomadvanced;

import android.app.WallpaperManager;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcel;
import android.os.ResultReceiver;
import android.os.SharedMemory;
import android.os.SystemClock;
import android.view.View;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** A leased, source-bound native mesh matte; one shared-memory frame, no bitmap Binder stream. */
final class GraphicalDepthClient {
    static final String COMMAND = "dev.denver.dressroomadvanced.GRAPHICAL_DEPTH";
    private static final Map<View, Client> clients = new WeakHashMap<>();
    private static final Client[] runtime = new Client[2];
    private static final ExecutorService decoder = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "Dressroom-native-depth-reader");
        thread.setDaemon(true); return thread;
    });
    private static final class Main { static final Handler HANDLER = new Handler(Looper.getMainLooper()); }
    private GraphicalDepthClient() {}

    static boolean active(int screen, int wallpaper) {
        Client client = runtime[screen == ScreenIdentity.SUB ? 1 : 0];
        return client != null && client.ready && !client.closed && client.wallpaper == wallpaper;
    }
    static Bitmap decode(GraphicalDepthPacket.Frame frame) {
        if (!frame.supported()) return null;
        int[] pixels = new int[frame.alpha().length];
        boolean any = false;
        for (int i = 0; i < pixels.length; i++) {
            int alpha = frame.alpha()[i] & 255;
            if (alpha != 0) { pixels[i] = alpha << 24 | 0xffffff; any = true; }
        }
        // Native alpha is coverage/opacity, including 1/255 fades. It is not a binary NPU mask.
        return any ? Bitmap.createBitmap(pixels, frame.width(), frame.height(), Bitmap.Config.ARGB_8888) : null;
    }
    static void watch(View view, int screen, int wallpaper, boolean editor) {
        if (view == null || !view.isAttachedToWindow() || wallpaper < 0) return;
        View root = view.getRootView();
        String source = editor ? DepthEffects.currentSourceKey() : "";
        Client old = clients.get(root);
        if (old != null && old.wallpaper == wallpaper && old.screen == screen
                && old.editor == editor && old.source.equals(source)) return;
        if (old != null) old.close();
        try {
            Client client = new Client(root, screen, wallpaper, editor, source);
            clients.put(root, client);
            if (!editor) runtime[screen == ScreenIdentity.SUB ? 1 : 0] = client;
            client.pulse.run();
        } catch (Exception | LinkageError error) {
            android.util.Log.w(DressroomModule.TAG, "Optional native graphical depth channel unavailable", error);
        }
    }

    private static final class Client implements AutoCloseable {
        final WeakReference<View> root;
        final int screen, wallpaper, which;
        final boolean editor;
        final String source, key = UUID.randomUUID().toString();
        final SharedMemory memory;
        final ByteBuffer buffer;
        final ResultReceiver receiver;
        volatile boolean ready, closed;
        boolean reading, rerun;
        int revision;
        long lastSend;
        final Runnable pulse = new Runnable() {
            @Override public void run() {
                View view = root.get();
                if (closed) return;
                if (view == null || !view.isAttachedToWindow()
                        || (editor && !source.equals(DepthEffects.currentSourceKey()))) { close(); return; }
                boolean enabled = view.isShown() && (editor ? DepthEffects.hasActiveEditorView()
                        : WallpaperMotion.visible(screen) && DepthEffects.hasActiveRuntimeView(screen)
                                && !DepthEffects.isScreenMediaSuspended(screen));
                long now = SystemClock.uptimeMillis();
                synchronized (Client.this) {
                    if (closed) return;
                    GraphicalDepthPacket.lease(buffer, enabled ? now + 1500L : 0L);
                }
                if (enabled && view.getWindowToken() != null && now - lastSend >= 2000L) {
                    lastSend = now;
                    try {
                        Bundle data = new Bundle();
                        data.putParcelable("memory", memory); data.putParcelable("receiver", receiver);
                        data.putString("key", key); data.putInt("which", which);
                        data.putInt("wallpaper", wallpaper); data.putBoolean("editor", editor);
                        WallpaperManager.getInstance(view.getContext()).sendWallpaperCommand(
                                view.getWindowToken(), COMMAND, 0, 0, 0, data);
                    } catch (RuntimeException ignored) { /* Unsupported engine keeps its existing mask. */ }
                }
                Main.HANDLER.postDelayed(this, 250L);
            }
        };

        Client(View root, int screen, int wallpaper, boolean editor, String source) throws Exception {
            this.root = new WeakReference<>(root); this.screen = screen;
            this.wallpaper = wallpaper; this.editor = editor; this.source = source;
            which = ScreenIdentity.wallpaperWhich(screen == ScreenIdentity.SUB ? ScreenIdentity.SUB : ScreenIdentity.MAIN, true);
            memory = SharedMemory.create("Dressroom-native-depth", GraphicalDepthPacket.SIZE);
            buffer = memory.mapReadWrite().order(ByteOrder.nativeOrder());
            ResultReceiver callback = new ResultReceiver(Main.HANDLER) {
                @Override protected void onReceiveResult(int code, Bundle data) { read(); }
            };
            Parcel parcel = Parcel.obtain();
            try {
                callback.writeToParcel(parcel, 0); parcel.setDataPosition(0);
                receiver = ResultReceiver.CREATOR.createFromParcel(parcel);
            } finally { parcel.recycle(); }
        }
        synchronized void read() {
            if (closed) return;
            if (reading) { rerun = true; return; }
            reading = true;
            decoder.execute(() -> {
                Bitmap mask = null;
                try {
                    GraphicalDepthPacket.Frame frame;
                    synchronized (Client.this) {
                        frame = closed ? null : GraphicalDepthPacket.read(buffer, revision);
                        if (frame != null) revision = frame.revision();
                    }
                    if (frame == null || frame.wallpaper() != wallpaper || frame.which() != which) return;
                    mask = decode(frame);
                    Rect bounds = mask == null ? new Rect() : MaskAlpha.bounds(mask);
                    Path contour = mask == null ? null : DepthEffects.buildContour(mask);
                    Bitmap result = mask; mask = null;
                    Main.HANDLER.post(() -> {
                        View view = root.get();
                        if (closed || view == null || clients.get(view) != Client.this
                                || (editor && !source.equals(DepthEffects.currentSourceKey()))) {
                            if (result != null) result.recycle(); return;
                        }
                        boolean first = !ready;
                        ready = frame.supported();
                        if (ready) {
                            if (editor) {
                                if (result == null) DepthEffects.updateEditorDynamicEmptyMask();
                                else DepthEffects.updateEditorDynamicMask(result, contour, bounds);
                            } else {
                                if (result == null) DepthEffects.updateDynamicEmptyMask(screen, wallpaper);
                                else DepthEffects.updateDynamicMask(screen, wallpaper, result, contour, bounds);
                            }
                            if (first) android.util.Log.i(DressroomModule.TAG, "Native graphical depth connected: editor=" + editor);
                        } else if (result != null) result.recycle();
                        LiveNpuDepth.notifyStateChanged();
                    });
                } catch (RuntimeException | LinkageError error) {
                    android.util.Log.w(DressroomModule.TAG, "Native graphical matte read failed", error);
                } finally {
                    if (mask != null) mask.recycle();
                    Main.HANDLER.post(() -> {
                        synchronized (Client.this) {
                            reading = false;
                            if (rerun && !closed) { rerun = false; read(); }
                        }
                    });
                }
            });
        }
        @Override public synchronized void close() {
            if (closed) return;
            closed = true; ready = false;
            Main.HANDLER.removeCallbacks(pulse);
            View view = root.get();
            if (view != null && clients.get(view) == this) clients.remove(view);
            int slot = screen == ScreenIdentity.SUB ? 1 : 0;
            if (!editor && runtime[slot] == this) runtime[slot] = null;
            GraphicalDepthPacket.lease(buffer, 0L);
            SharedMemory.unmap(buffer); memory.close();
            LiveNpuDepth.notifyStateChanged();
        }
    }
}
