package dev.denver.dressroomadvanced;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.Region;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SharedMemory;
import android.os.SystemClock;
import android.view.View;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Latest-frame consumer. Pixel copying and contour extraction never run on the display thread. */
final class GraphicalDepthClient {
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> { Thread t = new Thread(r, "graphical-depth-mattes"); t.setDaemon(true); return t; });
    private static final Map<View, Key> targets = new WeakHashMap<>(); // main thread
    private static final Map<Key, Reader> readers = new HashMap<>(); // worker only
    private static final Map<Key,VideoDepthTrack.DecodedFrame> presented=new HashMap<>(); // main only
    private static boolean scheduled, tickPosted;
    private static final AtomicBoolean polling=new AtomicBoolean();
    private static final AtomicReference<Delivery> ready=new AtomicReference<>();
    private static volatile Work work=new Work(java.util.List.of(),null,250);
    private static Scan encodedScan; // worker only
    private static byte[] encodedSeed;
    private static final android.view.Choreographer.FrameCallback vsync = frameTime -> tick();
    private static final Runnable deferredTick = GraphicalDepthClient::tick;
    private static final GraphicalDepthTiming timing = new GraphicalDepthTiming();
    private static final GraphicalDepthVisibility visibility = new GraphicalDepthVisibility(
            GraphicalDepthClient::drawableTarget, GraphicalDepthClient::visibilityChanged);
    private static final AtomicBoolean deliveryPosted = new AtomicBoolean();
    private static final Runnable deliveryAvailable = () -> {
        deliveryPosted.set(false);
        if (!scheduled && ready.get() != null) requestTick();
    };
    private static Scan scan;
    private static boolean scanPaused;
    private static boolean visibilityDirty;
    private static AodCoordinator.Subscription ambientSubscription;
    private static void observeAmbient(Context context) {
        if (ambientSubscription == null)
            ambientSubscription = AodCoordinator.watch(context, GraphicalDepthClient::visibilityChanged);
    }
    private record Key(String source, boolean editor, int which, int wallpaper, int screen) {}
    private record Scan(WeakReference<View> clock, Key key, long until, DepthEffects.Result callback, Runnable finished) {}
    private record Request(Key key, Context context) {}
    private record Work(java.util.List<Request> requests,Scan scan,int delayMs) {}
    private record Delivery(Map<Key,VideoDepthTrack.DecodedFrame> frames,Scan scan,Map<Key,byte[]> masks) {}
    private static final class Reader implements AutoCloseable {
        SharedMemory memory;
        ByteBuffer data;
        String channel = "";
        long queryAt;
        int lastSequence;
        String reportedFailure = "";
        int previousLeft, previousTop, previousWidth = -1, previousHeight = -1;
        byte[] alpha, tile, rgba,previousRgba;
        final GraphicalDepthRuns runs=new GraphicalDepthRuns();
        VideoDepthTrack.DecodedFrame frame;
        VideoDepthTrack.DecodedFrame published;
        boolean delivered;
        public void close() {
            if (data != null) SharedMemory.unmap(data);
            if (memory != null) memory.close();
            memory = null; data = null; frame = published = null; delivered = false;
            channel = ""; lastSequence = 0;
            alpha = tile = rgba = previousRgba = null;
            previousWidth = previousHeight = -1;
        }
    }
    static void bind(View view, Bundle profile, boolean enabled) {
        String source = profile == null ? "" : profile.getString(DepthMetadata.GRAPHICAL, "");
        DepthEffects.graphicalBinding(view, enabled ? source : "");
        if (!enabled || source.isEmpty()) {
            if (targets.remove(view) != null) { visibilityDirty = true; requestTick(); }
            GraphicalDepthCadence.maintain(targets.keySet(), SystemClock.uptimeMillis());
            return;
        }
        boolean editor = DepthEffects.isEditorClock(view) || "com.samsung.android.app.dressroom".equals(view.getContext().getPackageName());
        int screen = profile == null ? ScreenIdentity.MAIN : ScreenIdentity.value(profile);
        int which = screen == ScreenIdentity.SUB ? 18 : 2;
        int wallpaper = editor ? -1 : profile.getInt("wallpaperId", -1);
        Key key = new Key(source, editor, which, wallpaper, screen);
        observeAmbient(view.getContext());
        Key previous = targets.put(view, key);
        if (!key.equals(previous)) visibilityDirty = true;
        // A newly created owner also needs a stationary/empty last frame. Waiting for
        // pixels to change can otherwise leave the initial seed on a paused scene.
        if (presented.containsKey(key) && drawable(view, key))
            DepthEffects.applyGraphicalFrame(key.source, key.editor, key.screen, presented.get(key));
        if (!key.equals(previous)) requestTick();
        else if (!scheduled) requestTick();
    }
    static void scan(View clock, DepthEffects.Result callback, Runnable finished) {
        cancelScan();
        String source = GraphicalDepthScene.source(DepthEffects.currentEditorData());
        if (source.isEmpty()) { callback.done(null, "This graphical wallpaper has no readable content identity"); finished.run(); return; }
        int screen = ScreenIdentity.current();
        observeAmbient(clock.getContext());
        Key key = new Key(source, true, screen == ScreenIdentity.SUB ? 18 : 2, -1, screen);
        scan = new Scan(new WeakReference<>(clock), key, SystemClock.uptimeMillis() + 15_000, callback, finished);
        visibilityDirty = true;
        requestTick();
    }
    static void cancelScan() {
        Scan old = scan; scan = null; scanPaused = false;
        if (old != null) {
            visibilityDirty = true;
            requestTick();
            old.finished.run();
        }
    }
    static void clearEditor() {
        visibilityDirty = true;
        cancelScan(); targets.entrySet().removeIf(item -> {
            if (!item.getValue().editor) return false;
            DepthEffects.graphicalBinding(item.getKey(), ""); return true;
        });
        GraphicalDepthCadence.maintain(targets.keySet(),SystemClock.uptimeMillis());
        requestTick();
    }

    /** A view can be shown inside a stopped Activity's invisible window. */
    private static boolean drawable(View view, Key key) {
        return view.isAttachedToWindow() && view.isShown()
                && view.getWindowVisibility() == View.VISIBLE
                && !AodCoordinator.snapshot(view, key.screen).displayOff()
                && (key.editor || (!DepthEffects.wallpaperHidden(view) && !DepthEffects.mediaActive(view)));
    }

    private static boolean drawableTarget(View view) {
        Key key = targets.get(view);
        if (key == null && scan != null && scan.clock.get() == view) key = scan.key;
        return key != null && drawable(view, key);
    }

    static void visibilityChanged() {
        visibilityDirty = true;
        if (!targets.isEmpty() || scan != null) requestTick();
    }

    private static void requestTick() {
        if (tickPosted) return;
        if (scheduled) android.view.Choreographer.getInstance().removeFrameCallback(vsync);
        tickPosted = scheduled = main.post(deferredTick);
    }

    private static void schedule() {
        if (scheduled || work.requests.isEmpty()) return;
        if (timing.followsVsync()) {
            scheduled = true;
            android.view.Choreographer.getInstance().postFrameCallback(vsync);
        } else if (ready.get() != null) {
            // Close the handoff race: a worker may publish just before we stop following VSYNC.
            requestTick();
        }
    }
    private static boolean containsRequest(java.util.List<Request> requests, Key key) {
        for (int i = 0; i < requests.size(); i++)
            if (requests.get(i).key.equals(key)) return true;
        return false;
    }

    private static void tick() {
        scheduled = tickPosted = false;
        // Presentation never waits for a new decode. As with prepared video mattes,
        // use the newest complete snapshot already available before this draw.
        Delivery latest=ready.getAndSet(null);
        if(latest!=null)deliver(latest.frames,latest.scan,latest.masks);
        ArrayList<Request> requests = new ArrayList<>();
        if (targets.entrySet().removeIf(item -> !item.getKey().isAttachedToWindow() || !DepthEffects.graphicalTarget(item.getKey()))) visibilityDirty = true;
        presented.keySet().removeIf(key->!targets.containsValue(key));
        if(targets.values().stream().anyMatch(key->key.editor) || WallpaperMotion.interactive())
            GraphicalDepthCadence.maintain(targets.keySet(),SystemClock.uptimeMillis());
        else GraphicalDepthCadence.clear();
        for (var item : targets.entrySet()) {
            View view = item.getKey(); Key key = item.getValue();
            if (drawable(view, key) && !containsRequest(requests, key))
                requests.add(new Request(key, view.getContext().getApplicationContext()));
        }
        Scan pending = scan;
        if (pending != null) {
            View clock = pending.clock.get();
            if (clock == null || !clock.isAttachedToWindow() || !pending.key.source.equals(GraphicalDepthScene.source(DepthEffects.currentEditorData()))) cancelScan();
            else if (!drawable(clock, pending.key)) {
                scanPaused = true;
            } else {
                // Hidden windows have no timer now. Restart the timeout only when actually visible.
                if (scanPaused) {
                    scan = new Scan(pending.clock, pending.key, SystemClock.uptimeMillis() + 15_000,
                            pending.callback, pending.finished);
                    scanPaused = false;
                }
                if (SystemClock.uptimeMillis() >= scan.until) {
                    scan = null; visibilityDirty = true; pending.callback.done(null, "Native graphical frame is not ready. Reopen this wallpaper's preview and retry."); pending.finished.run();
                } else if (!containsRequest(requests, pending.key)) requests.add(new Request(pending.key, clock.getContext().getApplicationContext()));
            }
        }
        timing.update(SystemClock.uptimeMillis(), !requests.isEmpty(),
                requests.stream().anyMatch(r -> r.key.editor), WallpaperMotion.interactive());
        Work previous = work;
        if (previous.scan != scan || previous.delayMs != timing.readDelayMs()
                || !previous.requests.equals(requests))
            work = new Work(java.util.List.copyOf(requests), scan, timing.readDelayMs());
        if (visibilityDirty) {
            visibilityDirty = false;
            ArrayList<View> watched = new ArrayList<>(targets.keySet());
            if (scan != null && scan.clock.get() != null) watched.add(scan.clock.get());
            visibility.sync(watched);
        }
        if (requests.isEmpty()) GraphicalDepthCadence.clear();
        startPolling();
        if(!targets.isEmpty() || scan!=null)schedule();
        else if (ambientSubscription != null) {
            ambientSubscription.close(); ambientSubscription = null;
        }
    }
    private static void startPolling() {
        if(!work.requests.isEmpty() && polling.compareAndSet(false,true))worker.execute(GraphicalDepthClient::poll);
    }
    private static Work previousPoll;
    private static void poll() {
        Work snapshot=work;
        if(snapshot.requests.isEmpty()) {
            previousPoll = null;
            for(Reader reader:readers.values())reader.close();readers.clear();
            encodedScan=null;encodedSeed=null;ready.set(null);polling.set(false);
            // A new main-thread request may have raced the stop boundary.
            if(!work.requests.isEmpty())startPolling();
            return;
        }
        try {
            // The producer polls faster than VSYNC. Reconcile only on a new request set.
            if (snapshot != previousPoll) {
                readers.entrySet().removeIf(item -> {
                    if (containsRequest(snapshot.requests, item.getKey())) return false;
                    item.getValue().close();
                    return true;
                });
                previousPoll = snapshot;
            }
            boolean changed=false;
            for(Request request:snapshot.requests) {
                Reader reader=readers.computeIfAbsent(request.key,ignored->new Reader());
                try {reader.frame=read(reader,request);}
                catch(Exception | LinkageError error) {
                    String failure=error.getClass().getSimpleName()+": "+error.getMessage();
                    if(!failure.equals(reader.reportedFailure)) {
                        reader.reportedFailure=failure;
                        android.util.Log.w(DressroomModule.TAG,"Graphical frame read failed: "+request.key.source+" - "+failure,error);
                    }
                    reader.close();
                }
                changed|=!reader.delivered || reader.published!=reader.frame;
                reader.delivered=true;reader.published=reader.frame;
            }
            if(encodedScan!=snapshot.scan){encodedScan=snapshot.scan;encodedSeed=null;}
            if(encodedScan!=null && encodedSeed==null) {
                Reader reader=readers.get(encodedScan.key);
                if(reader!=null && reader.frame!=null && reader.frame.drawable()) {
                    encodedSeed=encode(reader.frame);changed=true;
                }
            }
            if(changed) {
                Map<Key,VideoDepthTrack.DecodedFrame> frames=new HashMap<>();
                for(Request request:snapshot.requests)frames.put(request.key,readers.get(request.key).frame);
                Map<Key,byte[]> masks=encodedScan!=null&&encodedSeed!=null?Map.of(encodedScan.key,encodedSeed):Map.of();
                // One replaceable slot: a slow UI cannot accumulate a backlog of masks.
                ready.set(new Delivery(frames,snapshot.scan,masks));
                // Settled AOD has no main-thread sweep. Wake it only for a newly decoded frame.
                if (work.delayMs == 250 && deliveryPosted.compareAndSet(false, true)) main.post(deliveryAvailable);
            }
        } finally {
            worker.schedule(GraphicalDepthClient::poll,work.delayMs,TimeUnit.MILLISECONDS);
        }
    }
    private static VideoDepthTrack.DecodedFrame read(Reader reader, Request request) throws Exception {
        long now = SystemClock.uptimeMillis(); Key key = request.key;
        if (now >= reader.queryAt) {
            reader.queryAt = now + 2000;
            Bundle query = new Bundle(); query.putString("source", key.source); query.putBoolean("preview", key.editor);
            query.putInt("which", key.which); query.putInt("wallpaper", key.wallpaper);
            Bundle result = request.context.getContentResolver().call(SettingsProvider.URI, GraphicalDepthBroker.READ, null, query);
            SharedMemory memory = result == null ? null : result.getParcelable("memory", SharedMemory.class);
            String channel = result == null ? "" : result.getString("channel", "");
            if (memory == null) {
                reader.close();
                // Editor registration can trail the first request. Avoid a two-second blank cut.
                if (key.editor) reader.queryAt = now + 250;
                return null;
            }
            if (!channel.equals(reader.channel) || reader.memory == null) {
                reader.close(); reader.memory = memory; reader.data = memory.mapReadWrite().order(ByteOrder.nativeOrder()); reader.channel = channel;
            } else memory.close();
        }
        if (reader.data == null) return null;
        GraphicalDepthPacket.heartbeat(reader.data, (int) now);
        int format=reader.data.getInt(12);
        if (!GraphicalDepthPacket.readable(format))
            throw new IllegalStateException("Graphical publisher protocol differs: "+Integer.toHexString(reader.data.getInt(12)));
        int sequence = GraphicalDepthPacket.sequence(reader.data);
        if (sequence == 0 && reader.data.getInt(20) != 0) { reader.queryAt = Math.min(reader.queryAt, now + 100); return null; }
        if (sequence == 0 || (sequence & 1) != 0 || sequence == reader.lastSequence) return reader.frame;
        int w = reader.data.getInt(4), h = reader.data.getInt(8);
        if (GraphicalDepthPacket.bytes(w, h) != reader.data.capacity()) throw new IllegalArgumentException("Graphical frame size changed");
        int pinNow = (int) now;
        if (pinNow == 0) pinNow = 1;
        int pinned = GraphicalDepthPacket.pin(reader.data, pinNow);
        if (pinned == 0) return reader.frame;
        boolean complete;
        int roiLeft,roiTop,rw,rh;
        try {
            boolean cropped=format==GraphicalDepthPacket.MAGIC;
            roiLeft=cropped?reader.data.getInt(32):0;roiTop=cropped?reader.data.getInt(36):0;
            rw=cropped?reader.data.getInt(40):w;rh=cropped?reader.data.getInt(44):h;
            if (roiLeft<0 || roiTop<0 || rw<0 || rh<0 || (long)roiLeft+rw>w || (long)roiTop+rh>h
                    || (rw==0)!=(rh==0)) throw new IllegalArgumentException("Graphical region outside viewport");
            int count=rw*rh*4;
            if(reader.rgba==null || reader.rgba.length<count) reader.rgba=new byte[capacity(reader.rgba,count,w*h*4)];
            ByteBuffer snapshot = reader.data.duplicate(); snapshot.position(GraphicalDepthPacket.HEADER);
            snapshot.get(reader.rgba,0,count);
            complete = GraphicalDepthPacket.complete(reader.data, pinned);
        } finally { GraphicalDepthPacket.unpin(reader.data); }
        if (!complete) return reader.frame;
        sequence = pinned;
        byte[] pixels=reader.rgba;
        boolean same = reader.frame != null && reader.previousLeft==roiLeft && reader.previousTop==roiTop
                && reader.previousWidth==rw && reader.previousHeight==rh && reader.previousRgba!=null
                && java.util.Arrays.equals(pixels,0,rw*rh*4,reader.previousRgba,0,rw*rh*4);
        reader.rgba=reader.previousRgba;reader.previousRgba=pixels;
        reader.previousLeft=roiLeft;reader.previousTop=roiTop;reader.previousWidth=rw;reader.previousHeight=rh;
        if (same) { reader.lastSequence = sequence; return reader.frame; }
        // Scan each pixel once, while coalescing nonzero coverage. Uniform native actors
        // need neither a full alpha-plane copy nor another scan to build the draw outline.
        Region region=new Region();
        var coverage=reader.runs.rgba(pixels,rw,rh,
                (x1,y1,x2,y2)->region.op(roiLeft+x1,roiTop+y1,roiLeft+x2,roiTop+y2,Region.Op.UNION));
        int left=coverage.left(),top=coverage.top(),right=coverage.right(),bottom=coverage.bottom();
        Rect bounds = right <= left ? new Rect() : new Rect(roiLeft+left, roiTop+top, roiLeft+right, roiTop+bottom);
        Bitmap mask = null; Path path = null;
        if (!bounds.isEmpty()) {
            if(coverage.alpha()>=0) {
                Path draw=region.getBoundaryPath();
                path=coverage.alpha()>=128?draw:new Path();
                reader.frame=new VideoDepthTrack.DecodedFrame(draw,coverage.alpha(),bounds,path,w,h);
                reader.lastSequence=sequence;
                return reader.frame;
            }
            if(reader.alpha==null || reader.alpha.length<rw*rh)reader.alpha=new byte[capacity(reader.alpha,rw*rh,w*h)];
            byte[] alpha=reader.alpha;
            for(int y=0;y<rh;y++) {
                int row=(rh-1-y)*rw*4+3;
                for(int x=0;x<rw;x++)alpha[y*rw+x]=pixels[row+x*4];
            }
            mask = Bitmap.createBitmap(bounds.width(), bounds.height(), Bitmap.Config.ALPHA_8);
            int stride = mask.getRowBytes();
            int needed = stride * bounds.height();
            int maxTile = Math.max(needed, Math.max(w, stride) * h);
            if (reader.tile == null || reader.tile.length < needed)
                reader.tile = new byte[capacity(reader.tile, needed, maxTile)];
            byte[] tile = reader.tile;region.setEmpty();
            for (int y = top; y < bottom; y++) {
                System.arraycopy(alpha, y * rw + left, tile, (y - top) * stride, bounds.width());
            }
            reader.runs.trace(alpha,rw,left,top,right,bottom,
                    (x1,y1,x2,y2)->region.op(roiLeft+x1,roiTop+y1,roiLeft+x2,roiTop+y2,Region.Op.UNION));
            mask.copyPixelsFromBuffer(ByteBuffer.wrap(tile)); path = region.getBoundaryPath();
        }
        reader.frame = new VideoDepthTrack.DecodedFrame(mask, bounds, path, w, h); reader.lastSequence = sequence;
        return reader.frame;
    }
    private static int capacity(byte[] previous, int required, int maximum) {
        return Math.min(maximum,Math.max(required,previous==null?required:previous.length*2));
    }
    private static byte[] encode(VideoDepthTrack.DecodedFrame frame) {
        Bitmap full = Bitmap.createBitmap(frame.coordWidth(), frame.coordHeight(), Bitmap.Config.ARGB_8888);
        try {
            frame.draw(new Canvas(full),new android.graphics.Matrix(),new Paint(),new android.graphics.Matrix());
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            full.compress(Bitmap.CompressFormat.PNG, 100, bytes); return bytes.toByteArray();
        } finally { full.recycle(); }
    }
    private static void deliver(Map<Key, VideoDepthTrack.DecodedFrame> results, Scan requestedScan, Map<Key, byte[]> initialMasks) {
        Scan pending = scan;
        if (pending != null && pending == requestedScan && pending.key.source.equals(GraphicalDepthScene.source(DepthEffects.currentEditorData()))) {
            VideoDepthTrack.DecodedFrame frame = results.get(pending.key);
            byte[] png = initialMasks.get(pending.key);
            View clock = pending.clock.get();
            if (frame != null && png != null && clock != null && drawable(clock, pending.key)) {
                scan = null; visibilityDirty = true;
                if (clock.isAttachedToWindow()) {
                    DepthEffects.graphicalReady(pending.key.source, png);
                    pending.callback.done(png, "Native graphical subject ready · follows the scene");
                    Bundle profile = new Bundle(); profile.putString(DepthMetadata.GRAPHICAL, pending.key.source);
                    profile.putInt(ScreenIdentity.FIELD, pending.key.screen);
                    bind(clock, profile, true);
                }
                pending.finished.run();
            }
        }
        java.util.HashSet<Key> applied = new java.util.HashSet<>();
        for (var item : new ArrayList<>(targets.entrySet())) {
            Key key = item.getValue();
            if (!drawable(item.getKey(), key) || !applied.add(key) || !results.containsKey(key)) continue;
            VideoDepthTrack.DecodedFrame frame=results.get(key);
            VideoDepthTrack.DecodedFrame previous = presented.put(key, frame);
            if(frame!=null && frame.drawable() && previous!=frame
                    && (key.editor || WallpaperMotion.interactive()))
                for(var target:targets.entrySet())if(target.getValue().equals(key))
                    GraphicalDepthCadence.moving(target.getKey(),SystemClock.uptimeMillis());
            DepthEffects.applyGraphicalFrame(key.source, key.editor, key.screen, frame);
        }
    }
}
