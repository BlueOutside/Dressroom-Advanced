package dev.denver.dressroomadvanced;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.widget.FrameLayout;
import android.widget.ImageView;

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
            System.out.println("Compact artwork identity, resolution and frame ownership: " + checks + " checks passed");
        } finally {
            MediaCompactArtwork.clear(card); latest.set(null, previous); scene.root.removeView(card);
        }
    }
    private static AnimatedCoverProvider.TrackQuery query(String song, String id) {
        return new AnimatedCoverProvider.TrackQuery("Artist", song, "Album", "test.player", "", 1440, id, "");
    }
    private static Bitmap bitmap(int size, int color) { Bitmap result = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888); result.eraseColor(color); return result; }
    private static Bitmap shown(ImageView image) { return ((BitmapDrawable) image.getDrawable()).getBitmap(); }
    private static void check(boolean value, String reason) { if (!value) throw new AssertionError(reason); checks++; }
}
