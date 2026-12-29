package dev.denver.dressroomadvanced;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.media.MediaMetadata;
import android.graphics.drawable.BitmapDrawable;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.view.View;
import android.view.ViewGroup;

/** Image/frame ownership in an attached isolated window; native metadata getters are fixtures. */
public final class MediaCompactArtworkProbe {
    private static int checks;
    public static final class Data {
        String song = "First";
        public CharSequence getSong() { return song; }
        public CharSequence getArtist() { return "Artist"; }
        public String getPackageName() { return "test.player"; }
    }
    public static final class Item {
        final Data data = new Data();
        public Data getFaceWidgetMediaData() { return data; }
    }
    public static final class Card extends FrameLayout {
        final Item item = new Item();
        Card(Context context) { super(context); }
        public Item getItem() { return item; }
    }
    static void run(Context context, AndroidProbeActivity.Scene scene) throws Exception {
        var latest = LiveMediaTracker.class.getDeclaredField("latestQuery"); latest.setAccessible(true);
        Object previous = latest.get(null);
        Card card = new Card(context); scene.attach(card, 100, 100);
        Resources base = context.getResources();
        @SuppressWarnings("deprecation")
        Resources names = new Resources(base.getAssets(), base.getDisplayMetrics(), base.getConfiguration()) {
            @Override public String getResourceEntryName(int id) { return id == 123 ? "album_art" : super.getResourceEntryName(id); }
        };
        ImageView image = new ImageView(context) { @Override public Resources getResources() { return names; } };
        image.setId(123); card.addView(image, new FrameLayout.LayoutParams(80, 80));
        Bitmap low = bitmap(8, Color.BLUE), high = bitmap(64, Color.RED), live = bitmap(32, Color.GREEN);
        try {
            MediaMetadata metadata = new MediaMetadata.Builder()
                    .putBitmap(MediaMetadata.METADATA_KEY_ART, low)
                    .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, high)
                    .putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, live).build();
            check(LiveMediaTracker.bestLocalArtwork(metadata) == high, "Local album artwork was downgraded");
            check(LiveMediaTracker.bestLocalArtwork(null) == null, "Missing local metadata supplied art");
            var first = query("First", "id1"); latest.set(null, first);
            image.setImageBitmap(low); MediaCompactArtwork.retainStatic(card, high);
            check(shown(image) == high, "High resolution artwork did not reach compact native image");
            image.setImageBitmap(low); MediaCompactArtwork.retainStatic(card, null);
            check(shown(image) == high, "Same-track native rebind discarded expanded artwork upgrade");
            check(!MediaCompactArtwork.matches(first, "other.player", "Artist", "First"), "Cross-app artwork accepted");
            check(!MediaCompactArtwork.matches(first, "test.player", "Artist", "Second"), "Different song accepted");
            check(MediaCompactArtwork.larger(high, low) == high, "Low resolution image replaced upgrade");
            check(LiveCoverController.selectCompactFrame(live, high, low, null, null) == live,
                    "Fresh closing capture lost to an older high-resolution frame");
            check(LiveCoverController.selectCompactFrame(null, live, null, high, null) == live,
                    "GPU blur path ignored its closing frame without a CPU sampler");
            Bitmap expired = bitmap(8, Color.BLACK); expired.recycle();
            check(LiveCoverController.selectCompactFrame(expired, expired, live, null, null) == live,
                    "Recycled closing capture blocks a valid sampled frame");
            check(LiveCoverController.selectCompactFrame(null, null, null, high, live) == high,
                    "Unavailable surface loses its ambient still");
            check(LiveCoverController.selectCompactFrame(null, null, null, null, null) == null,
                    "No-frame case does not permit asynchronous recovery");
            var ticket = MediaCompactArtwork.beginFrame(card, high, live);
            check(ticket != null && shown(image) != live, "Mutable sampler buffer was retained");
            live.eraseColor(Color.BLACK);
            check(shown(image).getPixel(0, 0) == Color.GREEN, "Next sampler frame mutated compact thumbnail");
            live.recycle();
            check(!shown(image).isRecycled() && shown(image).getPixel(0, 0) == Color.GREEN,
                    "Releasing the one-shot capture invalidated the compact image");
            live = bitmap(32, Color.BLACK);
            Bitmap decoded = bitmap(96, Color.MAGENTA);
            MediaCompactArtwork.finishFrame(ticket, decoded);
            check(shown(image) == decoded, "Full resolution closing frame was not adopted");
            image.setImageBitmap(low); MediaCompactArtwork.retainStatic(card, high);
            check(shown(image) == decoded, "Same-track native rebind discarded paused video frame");
            card.item.data.song = "Second"; latest.set(null, query("Second", "id2"));
            image.setImageBitmap(low); MediaCompactArtwork.retainStatic(card, high);
            check(shown(image) == high, "Song change kept the previous video frame");
            Bitmap late = bitmap(96, Color.YELLOW); MediaCompactArtwork.finishFrame(ticket, late);
            check(late.isRecycled() && shown(image) == high, "Late previous-track decode replaced current art");
            var next = MediaCompactArtwork.beginFrame(card, high, live);
            card.item.data.song = "Third"; latest.set(null, query("Third", "id3"));
            Bitmap metadataRace = bitmap(96, Color.CYAN); MediaCompactArtwork.finishFrame(next, metadataRace);
            check(metadataRace.isRecycled(), "Metadata changed before native rebind but stale result survived");
            image.setImageBitmap(low); MediaCompactArtwork.clear(card);
            check(shown(image) == low, "Cleanup overwrote a later native image writer");
            MediaCompactArtwork.retainStatic(card, high); MediaCompactArtwork.clear(card);
            check(shown(image) == low, "Cleanup did not restore its owned native image");
            verifyFullscreenWake(context, scene);
            verifyAmbientArtworkRestart(context, scene);
            System.out.println("Compact artwork identity, resolution and frame ownership: " + checks + " checks passed");
        } finally {
            MediaCompactArtwork.clear(card); latest.set(null, previous); scene.root.removeView(card);
        }
    }

    public static final class Holder {
        public Bitmap artwork;
        public View controls, controlHost, optional;
    }

    private static void verifyAmbientArtworkRestart(Context context, AndroidProbeActivity.Scene scene) throws Exception {
        Resources base = context.getResources();
        @SuppressWarnings("deprecation")
        Resources names = new Resources(base.getAssets(), base.getDisplayMetrics(), base.getConfiguration()) {
            @Override public String getResourceEntryName(int id) {
                return switch (id) {
                    case 10001 -> "now_bar_media_album_art_circle_reveal";
                    case 10002 -> "now_bar_media_album_art_circle_ripple_parent";
                    case 10003 -> "facewidget_album_art_background";
                    case 10004 -> "now_bar_media_expand_album_art_aod_mask";
                    default -> super.getResourceEntryName(id);
                };
            }
        };
        Context nativeContext = new android.content.ContextWrapper(context) {
            @Override public Resources getResources() { return names; }
        };
        FrameLayout page = new FrameLayout(nativeContext), carrier = new FrameLayout(nativeContext);
        FrameLayout reveal = new FrameLayout(nativeContext), ripple = new FrameLayout(nativeContext);
        reveal.setId(10001); ripple.setId(10002);
        // The native shader paints independently of its ImageView child.
        reveal.setBackgroundColor(Color.BLACK); ripple.setBackgroundColor(Color.BLACK);
        reveal.setAlpha(.8f); ripple.setAlpha(.6f);
        ImageView image = new ImageView(nativeContext), mask = new ImageView(nativeContext);
        image.setId(10003); mask.setId(10004);
        image.setImageDrawable(new android.graphics.drawable.ColorDrawable(Color.RED));
        mask.setImageDrawable(new android.graphics.drawable.ColorDrawable(Color.BLACK));
        image.setBackgroundColor(Color.BLACK); image.setImageAlpha(173); mask.setImageAlpha(211);
        reveal.addView(image, new FrameLayout.LayoutParams(100, 100));
        carrier.addView(reveal, new FrameLayout.LayoutParams(100, 100));
        carrier.addView(ripple, new FrameLayout.LayoutParams(100, 100));
        carrier.addView(mask, new FrameLayout.LayoutParams(100, 100));
        page.addView(carrier, new FrameLayout.LayoutParams(120, 120));
        View controls = new View(nativeContext); controls.setBackgroundColor(Color.WHITE);
        FrameLayout.LayoutParams controlsLayout = new FrameLayout.LayoutParams(80, 30);
        controlsLayout.topMargin = 200; page.addView(controls, controlsLayout);
        scene.attach(page, 180, 260);
        Class<?> type = Class.forName(MediaFullscreenExtras.class.getName() + "$Backdrop");
        var constructor = type.getDeclaredConstructor(ViewGroup.class); constructor.setAccessible(true);
        Object host = constructor.newInstance(scene.root); // Detached: no player or media session.
        var ambient = type.getDeclaredMethod("collectAmbientArtwork", View.class); ambient.setAccessible(true);
        var restore = type.getDeclaredMethod("restore"); restore.setAccessible(true);
        Bitmap pixels = Bitmap.createBitmap(180, 260, Bitmap.Config.ARGB_8888);
        try {
            for (int cycle = 0; cycle < 3; cycle++) {
                ambient.invoke(host, carrier);
                check(reveal.getAlpha() == 0f && ripple.getAlpha() == 0f,
                        "Ambient restart left native artwork shader containers visible");
                check(image.getImageAlpha() == 0 && mask.getImageAlpha() == 0,
                        "Ambient restart left native artwork pixels/mask visible");
                check(image.getBackground() instanceof MediaViewSuppression.EmptyBackground,
                        "Native artwork background can leave a black frame");
                pixels.eraseColor(Color.TRANSPARENT); page.draw(new android.graphics.Canvas(pixels));
                check(Color.alpha(pixels.getPixel(40, 40)) == 0, "Black native artwork frame was painted");
                check(pixels.getPixel(40, 210) == Color.WHITE, "Artwork suppression hid media controls");
                // Native rebinds and song changes can rewrite these while the player stays in AOD.
                reveal.setAlpha(MediaBlurHost.nativeAlpha(reveal, .8f));
                ripple.setAlpha(MediaBlurHost.nativeAlpha(ripple, .6f));
                mask.setImageAlpha(255); image.setBackgroundColor(Color.BLACK);
                ambient.invoke(host, carrier);
                check(reveal.getAlpha() == 0f && mask.getImageAlpha() == 0,
                        "Native rebind/song change exposed the AOD artwork again");
                restore.invoke(host); // OFF cleanup or normal player return.
                check(Math.abs(reveal.getAlpha() - .8f) < .001f
                                && Math.abs(ripple.getAlpha() - .6f) < .001f,
                        "Native shader alpha did not restore after fullscreen ownership ended");
                check(image.getImageAlpha() == 173 && mask.getImageAlpha() == 211,
                        "Native image alpha did not restore after ambient cleanup");
                check(!(image.getBackground() instanceof MediaViewSuppression.EmptyBackground),
                        "Native artwork background stayed suppressed after cleanup");
            }
        } finally {
            restore.invoke(host); pixels.recycle(); scene.root.removeView(page);
        }
    }

    private static void verifyFullscreenWake(Context context, AndroidProbeActivity.Scene scene) throws Exception {
        FrameLayout page=new FrameLayout(context), target=new FrameLayout(context), host=new FrameLayout(context);
        ImageView image=new ImageView(context);
        View controls=new View(context);
        target.addView(image,new FrameLayout.LayoutParams(120,120));
        host.addView(controls,new FrameLayout.LayoutParams(180,100));
        page.addView(target,new FrameLayout.LayoutParams(120,120));
        page.addView(host,new FrameLayout.LayoutParams(180,100));
        scene.attach(page,200,300);
        Holder holder=new Holder();holder.controls=controls;holder.controlHost=host;
        Bitmap first=bitmap(32,Color.CYAN), next=bitmap(48,Color.MAGENTA), recycled=bitmap(8,Color.BLACK);
        var type=Class.forName(MediaFullscreenExtras.class.getName()+"$Art");
        var constructor=type.getDeclaredConstructor(View.class,ImageView.class,Object.class,OneUi9MediaBinding.HolderContract.class);
        constructor.setAccessible(true);
        var optional=Holder.class.getField("optional");
        var contract=new OneUi9MediaBinding.HolderContract(Holder.class,Holder.class.getField("artwork"),
                Holder.class.getField("controls"),Holder.class.getField("controlHost"),optional,optional,optional,
                optional,optional,optional,optional,optional,null);
        Object state=constructor.newInstance(target,image,holder,contract);
        var source=type.getDeclaredMethod("bitmap");source.setAccessible(true);
        var backdrop=Class.forName(MediaFullscreenExtras.class.getName()+"$Backdrop");
        var usable=backdrop.getDeclaredMethod("isUsable",type,ViewGroup.class);usable.setAccessible(true);
        var recover=backdrop.getDeclaredMethod("hasAwakeExpandedArtwork",ViewGroup.class);recover.setAccessible(true);
        var progress=backdrop.getDeclaredMethod("artworkProgress",type,ViewGroup.class);progress.setAccessible(true);
        var registry=MediaFullscreenExtras.class.getDeclaredField("art");registry.setAccessible(true);
        @SuppressWarnings("unchecked") var states=(java.util.Map<View,Object>)registry.get(null);
        Object previousState=states.put(target,state);
        var closing=type.getDeclaredField("closing");closing.setAccessible(true);
        try {
            holder.artwork=first;image.setImageBitmap(first);
            check(source.invoke(state)==first,"Initial expanded artwork source");
            image.setImageDrawable(null);
            check(source.invoke(state)==first,"Screen-off drawable clear lost the holder-owned bitmap");
            verifyScreenOffWake(scene, type, state, backdrop, target, usable, progress, constructor, contract, holder);
            target.setVisibility(View.INVISIBLE);
            target.setScaleX(.2f);target.setScaleY(.2f);
            check(!(Boolean)usable.invoke(null,state,scene.root),"Ordinary opening was mistaken for a wake recovery");
            check((Float)progress.invoke(null,state,scene.root)<1f,"Ordinary opening jumped straight to fullscreen");
            var doze=type.getDeclaredMethod("sleepChanged",boolean.class,boolean.class);doze.setAccessible(true);
            doze.invoke(state,false,true);
            check(!(Boolean)usable.invoke(null,state,scene.root),"Awake appearance refresh enabled sleep recovery");
            doze.invoke(state,true,false);
            check(!(Boolean)usable.invoke(null,state,scene.root),"Collapsed player acquired wake artwork ownership");
            doze.invoke(state,true,true);
            doze.invoke(state,false,true);
            check((Boolean)usable.invoke(null,state,scene.root),"Wake lost artwork despite attached, visible expanded controls");
            check((Boolean)recover.invoke(null,scene.root),"Wake did not recover an ambient-suppressed expanded holder");
            var overlay=type.getDeclaredField("overlayActive");overlay.setAccessible(true);overlay.setBoolean(state,true);
            check(!(Boolean)recover.invoke(null,scene.root),"Animation overlay was mistaken for a settled wake player");
            check((Float)progress.invoke(null,state,scene.root)<1f,"Wake recovery overrode the native opening spring");
            overlay.setBoolean(state,false);
            target.setScaleX(0);target.setScaleY(0);
            check((Float)progress.invoke(null,state,scene.root)==1f,"Hidden sleep-time carrier scale collapsed the recovered cover");
            int display=scene.root.getDisplay().getDisplayId();
            AodCoordinator.panelDozing(display,true);
            check(!(Boolean)usable.invoke(null,state,scene.root),"Awake fallback leaked artwork onto dozing controls");
            AodCoordinator.panelDozing(display,false);
            holder.artwork=next;
            check(source.invoke(state)==next,"Same drawable identity hid a new native bitmap");
            image.setImageBitmap(first);
            check(source.invoke(state)==next,"Drawable replaced the authoritative native bitmap");
            holder.artwork=first;
            check(source.invoke(state)==first,"Native bitmap change was cached behind the same drawable");
            closing.setBoolean(state,true);
            check(!(Boolean)usable.invoke(null,state,scene.root),"Wake recovery revived a closing player");
            check(!(Boolean)recover.invoke(null,scene.root),"Ambient recovery reopened a deliberately closing player");
            closing.setBoolean(state,false);controls.setVisibility(View.GONE);
            check(!(Boolean)usable.invoke(null,state,scene.root),"Hidden controls revived fullscreen artwork");
            controls.setVisibility(View.VISIBLE);host.setAlpha(0);
            check((Boolean)usable.invoke(null,state,scene.root),"Native control fade discarded the retained wake cover");
            host.setAlpha(1);page.removeView(host);
            check(!(Boolean)usable.invoke(null,state,scene.root),"Detached controls supplied wake ownership");
            page.addView(host,new FrameLayout.LayoutParams(180,100));
            holder.artwork=null;
            check(source.invoke(state)==first,"Drawable fallback was unavailable without a native bitmap");
            recycled.recycle();holder.artwork=recycled;
            check(source.invoke(state)==first,"Recycled native bitmap masked a valid drawable");
            holder.artwork=null;image.setImageDrawable(null);
            check(source.invoke(state)==null,"Missing native and drawable sources retained stale artwork");
            check(!(Boolean)recover.invoke(null,scene.root),"Ambient recovery selected a missing artwork source");
        } finally {
            if(previousState==null)states.remove(target);else states.put(target,previousState);
            AodCoordinator.panelDozing(scene.root.getDisplay().getDisplayId(),false);
            image.setImageDrawable(null);scene.root.removeView(page);
            first.recycle();next.recycle();if(!recycled.isRecycled())recycled.recycle();
        }
    }

    private static void verifyScreenOffWake(AndroidProbeActivity.Scene scene, Class<?> artType,
            Object state, Class<?> backdropType, View target,
            java.lang.reflect.Method usable, java.lang.reflect.Method progress,
            java.lang.reflect.Constructor<?> artConstructor, OneUi9MediaBinding.HolderContract contract,
            Holder holder) throws Exception {
        var constructor=backdropType.getDeclaredConstructor(ViewGroup.class);constructor.setAccessible(true);
        // Keep the backdrop detached: no media session, surface or playback is started.
        Object host=constructor.newInstance(scene.root);
        var current=backdropType.getDeclaredField("current");current.setAccessible(true);
        var showing=backdropType.getDeclaredField("showing");showing.setAccessible(true);
        var candidates=backdropType.getDeclaredField("candidatesDirty");candidates.setAccessible(true);
        var hidden=backdropType.getDeclaredField("hiddenDirty");hidden.setAccessible(true);
        var remembered=artType.getDeclaredField("expandedBeforeSleep");remembered.setAccessible(true);
        var overlay=artType.getDeclaredField("overlayActive");overlay.setAccessible(true);
        var nativeExpansion=backdropType.getDeclaredMethod("nativeExpansionChanged",boolean.class);nativeExpansion.setAccessible(true);
        var rescan=backdropType.getDeclaredMethod("shouldRescanArtwork",ViewGroup.class);rescan.setAccessible(true);
        var last=backdropType.getDeclaredField("lastArt");last.setAccessible(true);
        var hostsField=MediaFullscreenExtras.class.getDeclaredField("hosts");hostsField.setAccessible(true);
        @SuppressWarnings("unchecked") var hosts=(java.util.Map<ViewGroup,java.lang.ref.WeakReference<?>>)hostsField.get(null);
        var oldHost=hosts.put(scene.root,new java.lang.ref.WeakReference<>(host));
        var modelField=AodCoordinator.class.getDeclaredField("state");modelField.setAccessible(true);
        AodState model=(AodState)modelField.get(null);
        int display=scene.root.getDisplay().getDisplayId();
        var before=AodCoordinator.snapshot(scene.root,ScreenIdentity.MAIN);var coverBefore=model.snapshot(display,true);
        try {
            model.policy(before.wallpaper(),coverBefore.wallpaper(),0);
            nativeExpansion.invoke(host,true);
            current.set(host,state);showing.setBoolean(host,true);
            MediaFullscreenExtras.wakefulnessChanged(true);
            check(remembered.getBoolean(state),"AOD-disabled sleep did not remember expanded artwork");
            target.setVisibility(View.INVISIBLE);target.setScaleX(0);target.setScaleY(0);
            model.power(false,true);model.display(display,1);
            current.set(host,null);showing.setBoolean(host,false);
            MediaFullscreenExtras.wakefulnessChanged(true);
            check(remembered.getBoolean(state),"Later sleep observation erased the pre-sleep owner");
            check(!(Boolean)usable.invoke(null,state,scene.root),"Recovery rendered artwork while the screen was off");
            candidates.setBoolean(host,false);hidden.setBoolean(host,false);
            model.power(true,false);model.display(display,2);
            MediaFullscreenExtras.wakefulnessChanged(false);
            check((Boolean)usable.invoke(null,state,scene.root),"AOD-disabled wake lost the expanded cover without a doze callback");
            check((Float)progress.invoke(null,state,scene.root)==1f,"AOD-disabled wake retained sleep-time artwork scale");
            check(candidates.getBoolean(host)&&hidden.getBoolean(host),"Wake did not request artwork/background reconciliation");
            var sleep=artType.getDeclaredMethod("sleepChanged",boolean.class,boolean.class);sleep.setAccessible(true);
            sleep.invoke(state,true,false);
            check(remembered.getBoolean(state),"Delayed native doze refresh erased screen-off ownership");
            verifyRetainedWakeFrame(scene,host,state,holder,model,nativeExpansion);
            verifyReplacementWake(scene, host, holder, artConstructor, contract, nativeExpansion,
                    usable, rescan, last, target, state);
            nativeExpansion.invoke(host,false);
            remembered.setBoolean(state,false);
            MediaFullscreenExtras.wakefulnessChanged(true);MediaFullscreenExtras.wakefulnessChanged(false);
            check(!(Boolean)usable.invoke(null,state,scene.root),"Sleeping with no expanded player revived stale artwork");
            current.set(host,state);showing.setBoolean(host,true);overlay.setBoolean(state,true);
            MediaFullscreenExtras.wakefulnessChanged(true);overlay.setBoolean(state,false);
            check(!remembered.getBoolean(state),"Sleep during the opening overlay acquired settled-player ownership");
        } finally {
            if(oldHost==null)hosts.remove(scene.root);else hosts.put(scene.root,oldHost);
            remembered.setBoolean(state,false);overlay.setBoolean(state,false);
            target.setVisibility(View.VISIBLE);target.setScaleX(1);target.setScaleY(1);
            model.power(before.interactive(),before.screenOff());model.display(display,before.displayState());
            model.policy(before.wallpaper(),coverBefore.wallpaper(),before.aodMode());
        }
    }

    private static void verifyRetainedWakeFrame(AndroidProbeActivity.Scene scene, Object host, Object state,
            Holder holder, AodState model, java.lang.reflect.Method expansion) throws Exception {
        Class<?> type=host.getClass();
        var current=type.getDeclaredField("current");current.setAccessible(true);
        var showing=type.getDeclaredField("showing");showing.setAccessible(true);
        var bitmap=type.getDeclaredField("bitmap");bitmap.setAccessible(true);
        var destination=type.getDeclaredField("destination");destination.setAccessible(true);
        var progress=type.getDeclaredField("coverProgress");progress.setAccessible(true);
        var card=type.getDeclaredField("expandedCard");card.setAccessible(true);
        var hold=type.getDeclaredMethod("retainWakePresentation",ViewGroup.class);hold.setAccessible(true);
        var opacity=type.getDeclaredMethod("artworkAlpha",View.class,ViewGroup.class);opacity.setAccessible(true);
        var draw=type.getDeclaredMethod("drawArtwork",android.graphics.Canvas.class);draw.setAccessible(true);
        var target=state.getClass().getDeclaredField("target");target.setAccessible(true);
        View carrier=(View)((java.lang.ref.WeakReference<?>)target.get(state)).get();
        View owner=(View)carrier.getParent();
        Object oldCurrent=current.get(host), oldBitmap=bitmap.get(host), oldCard=card.get(host);
        boolean oldShowing=showing.getBoolean(host);float oldProgress=progress.getFloat(host);
        var bounds=(android.graphics.RectF)destination.get(host);var oldBounds=new android.graphics.RectF(bounds);
        int display=scene.root.getDisplay().getDisplayId();var before=model.snapshot(display,false);
        Bitmap output=Bitmap.createBitmap(200,300,Bitmap.Config.ARGB_8888);
        try {
            current.set(host,state);showing.setBoolean(host,true);bitmap.set(host,holder.artwork);
            progress.setFloat(host,1);bounds.set(0,0,200,300);card.set(host,new java.lang.ref.WeakReference<>(owner));
            model.power(false,true);model.display(display,1);
            var foreign=MediaFullscreenExtras.class.getDeclaredMethod("applyNativeMediaState",type,
                    boolean.class,boolean.class,boolean.class);foreign.setAccessible(true);
            foreign.invoke(null,host,true,false,false);
            check(current.get(host)==state && bitmap.get(host)==holder.artwork && showing.getBoolean(host),
                    "Unmatched observer tore down the cached cover during ordinary screen off");
            check((Boolean)hold.invoke(host,scene.root),"Screen-off candidate loss discarded the cached cover");
            model.power(true,false);model.display(display,2);
            holder.controlHost.setVisibility(View.GONE);
            check((Boolean)hold.invoke(host,scene.root),"Wake gap before replacement controls appeared discarded the cover");
            draw.invoke(host,new android.graphics.Canvas(output));
            check(output.getPixel(100,150)==holder.artwork.getPixel(0,0),"Cached artwork pixels disappeared during the wake handoff");
            holder.controlHost.setVisibility(View.VISIBLE);holder.controls.setAlpha(0);
            check((Float)opacity.invoke(host,holder.controls,scene.root)==1f,
                    "Transient page-child fade hid the restored fullscreen cover");
            owner.setAlpha(.4f);
            check(Math.abs((Float)opacity.invoke(host,holder.controls,scene.root)-.4f)<.001f,
                    "Stable player-card fade was ignored by retained artwork");
            owner.setAlpha(1);owner.setVisibility(View.INVISIBLE);
            check(!(Boolean)hold.invoke(host,scene.root),"Invisible native player retained an awake fullscreen cover");
            owner.setVisibility(View.VISIBLE);card.set(host,new java.lang.ref.WeakReference<>(new View(scene.root.getContext())));
            check(!(Boolean)hold.invoke(host,scene.root),"Detached player card retained an awake fullscreen cover");
            card.set(host,new java.lang.ref.WeakReference<>(owner));
            for (Integer setting : new Integer[] {0, 1, null}) {
                model.policy(before.wallpaper(),null,setting);
                for (int physical : new int[] {0, 1, 2, 3, 4}) {
                    model.display(display,physical);
                    model.power(physical == 2,physical != 2);
                    boolean expected = physical == 1 || physical == 2
                            || physical == 0 && Integer.valueOf(0).equals(setting);
                    check((Boolean)hold.invoke(host,scene.root) == expected,
                            "Wake retention used setting=" + setting + " over display=" + physical);
                }
            }
            model.power(true,false);model.display(display,2);
            model.policy(before.wallpaper(),null,0);bitmap.set(host,null);
            check(!(Boolean)hold.invoke(host,scene.root),"Retention accepted a missing cached frame");
            bitmap.set(host,holder.artwork);expansion.invoke(host,false);
            check(!(Boolean)hold.invoke(host,scene.root),"Real player collapse kept the cached cover visible");
        } finally {
            owner.setAlpha(1);owner.setVisibility(View.VISIBLE);holder.controls.setAlpha(1);holder.controlHost.setVisibility(View.VISIBLE);
            model.power(before.interactive(),before.screenOff());model.display(display,before.displayState());
            model.policy(before.wallpaper(),null,before.aodMode());
            expansion.invoke(host,true);MediaFullscreenExtras.wakefulnessChanged(true);
            current.set(host,oldCurrent);showing.setBoolean(host,oldShowing);bitmap.set(host,oldBitmap);
            progress.setFloat(host,oldProgress);bounds.set(oldBounds);card.set(host,oldCard);output.recycle();
        }
    }

    private static void verifyReplacementWake(AndroidProbeActivity.Scene scene, Object host, Holder old,
            java.lang.reflect.Constructor<?> constructor, OneUi9MediaBinding.HolderContract contract,
            java.lang.reflect.Method nativeExpansion, java.lang.reflect.Method usable,
            java.lang.reflect.Method rescan, java.lang.reflect.Field last, View retired, Object retiredState) throws Exception {
        FrameLayout replacement=new FrameLayout(scene.root.getContext());
        ImageView image=new ImageView(scene.root.getContext());
        replacement.addView(image,new FrameLayout.LayoutParams(120,120));scene.attach(replacement,120,120);
        Holder holder=new Holder();holder.artwork=old.artwork;holder.controls=old.controls;holder.controlHost=old.controlHost;
        Object state=constructor.newInstance(replacement,image,holder,contract);
        replacement.setVisibility(View.INVISIBLE);replacement.setScaleX(0);replacement.setScaleY(0);
        ViewGroup parent=(ViewGroup)retired.getParent();int index=parent.indexOfChild(retired);
        var layout=retired.getLayoutParams();parent.removeView(retired);
        last.set(host,new java.lang.ref.WeakReference<>(retiredState));
        try {
            check(!(Boolean)usable.invoke(null,retiredState,scene.root),"Detached pre-sleep holder remained a valid artwork owner");
            check((Boolean)rescan.invoke(host,scene.root),"Recovery waited for the retired last holder after a pager rebind");
            check((Boolean)usable.invoke(null,state,scene.root),"Replacement holder lost the window's expanded wake state");
            old.controls.setAlpha(0);
            check((Boolean)usable.invoke(null,state,scene.root),"Late zero-alpha controls fade removed the recovered replacement");
            old.controls.setAlpha(.5f);
            check((Boolean)usable.invoke(null,state,scene.root),"Intermediate controls fade removed the recovered replacement");
            nativeExpansion.invoke(host,true);
            check((Boolean)usable.invoke(null,state,scene.root),"Repeated expanded notification cleared wake ownership");
            var foreign=MediaFullscreenExtras.class.getDeclaredMethod("applyNativeMediaState",
                    host.getClass(),boolean.class,boolean.class,boolean.class);foreign.setAccessible(true);
            foreign.invoke(null,host,true,false,false);
            check((Boolean)usable.invoke(null,state,scene.root),"Unmatched AOD-window collapse retired awake artwork ownership");
            nativeExpansion.invoke(host,false);
            check(!(Boolean)usable.invoke(null,state,scene.root),"Real media collapse failed to retire replacement wake artwork");
            check(!(Boolean)rescan.invoke(host,scene.root),"Collapsed player kept scanning a retired wake session");
            nativeExpansion.invoke(host,true);
            check(!(Boolean)usable.invoke(null,state,scene.root),"New ordinary opening reused a previous wake session");
        } finally {
            old.controls.setAlpha(1);last.set(host,new java.lang.ref.WeakReference<>(null));
            scene.root.removeView(replacement);parent.addView(retired,index,layout);
        }
    }
    private static AnimatedCoverProvider.TrackQuery query(String song, String id) {
        return new AnimatedCoverProvider.TrackQuery("Artist", song, "Album", "test.player", "", 1440, id, "");
    }
    private static Bitmap bitmap(int size, int color) { Bitmap result = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888); result.eraseColor(color); return result; }
    private static Bitmap shown(ImageView image) { return ((BitmapDrawable) image.getDrawable()).getBitmap(); }
    private static void check(boolean value, String reason) { if (!value) throw new AssertionError(reason); checks++; }
}
