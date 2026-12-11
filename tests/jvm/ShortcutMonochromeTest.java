package dev.denver.dressroomadvanced;

public final class ShortcutMonochromeTest {
    private static int checks;

    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message + " (check #" + checks + ")");
    }

    private static void testModesAndPackages() {
        check(
                ShortcutMonochrome.clampMode(-5) == ShortcutMonochrome.MODE_OFF,
                "Negative mode clamps to OFF");
        check(
                ShortcutMonochrome.clampMode(ShortcutMonochrome.MODE_DEFAULT)
                        == ShortcutMonochrome.MODE_DEFAULT,
                "MODE_DEFAULT stays MODE_DEFAULT");
        check(
                ShortcutMonochrome.clampMode(ShortcutMonochrome.MODE_ALL)
                        == ShortcutMonochrome.MODE_ALL,
                "MODE_ALL stays MODE_ALL");
        check(
                ShortcutMonochrome.clampMode(99) == ShortcutMonochrome.MODE_ALL,
                "Out-of-range high mode clamps to MODE_ALL");
        check(
                ShortcutMonochrome.mode((android.os.Bundle) null) == ShortcutMonochrome.MODE_OFF,
                "Null bundle defaults to MODE_OFF");

        check(
                ShortcutMonochrome.isLiveIconPackage("com.samsung.android.calendar")
                        && ShortcutMonochrome.isLiveIconPackage("com.android.calendar")
                        && ShortcutMonochrome.isLiveIconPackage("com.sec.android.app.clockpackage")
                        && !ShortcutMonochrome.isLiveIconPackage("com.whatsapp")
                        && !ShortcutMonochrome.isLiveIconPackage(null),
                "Live icon package detection");

        check(
                ShortcutMonochrome.isArShortcutPackage("com.samsung.android.aremoji")
                        && ShortcutMonochrome.isArShortcutPackage(
                                "com.sec.android.mimage.avatarstickers")
                        && !ShortcutMonochrome.isArShortcutPackage("com.sec.android.app.camera")
                        && !ShortcutMonochrome.isArShortcutPackage(null),
                "AR shortcut package exclusion");
    }

    private static void testDecisionTruthTable() {
        // MODE_OFF always leaves shortcuts untouched.
        for (boolean meta : new boolean[] {false, true}) {
            for (boolean live : new boolean[] {false, true}) {
                for (boolean pack : new boolean[] {false, true}) {
                    for (boolean mono : new boolean[] {false, true}) {
                        check(
                                ShortcutMonochrome.decideAction(
                                                ShortcutMonochrome.MODE_OFF,
                                                meta,
                                                live,
                                                pack,
                                                mono,
                                                false)
                                        == ShortcutMonochrome.Action.LEAVE_UNTOUCHED,
                                "MODE_OFF must never modify shortcuts");
                    }
                }
            }
        }

        // AR Emoji is excluded even when active.
        check(
                ShortcutMonochrome.decideAction(
                                ShortcutMonochrome.MODE_ALL, true, false, true, true, true)
                        == ShortcutMonochrome.Action.LEAVE_UNTOUCHED,
                "AR shortcuts excluded from monochrome override");

        // MODE_DEFAULT: metadata shortcuts use metadata; regular non-metadata apps left untouched.
        check(
                ShortcutMonochrome.decideAction(
                                ShortcutMonochrome.MODE_DEFAULT, true, false, true, false, false)
                        == ShortcutMonochrome.Action.USE_METADATA,
                "MODE_DEFAULT uses metadata icon when present");
        check(
                ShortcutMonochrome.decideAction(
                                ShortcutMonochrome.MODE_DEFAULT, false, false, true, true, false)
                        == ShortcutMonochrome.Action.LEAVE_UNTOUCHED,
                "MODE_DEFAULT leaves third-party monochrome apps untouched");

        // Live icons (Calendar/Clock): preserve live native rendering if NO icon pack is active,
        // and switch to stock monochrome glyph when a custom icon pack overrides the live icon.
        check(
                ShortcutMonochrome.decideAction(
                                ShortcutMonochrome.MODE_ALL, false, true, false, true, false)
                        == ShortcutMonochrome.Action.LEAVE_UNTOUCHED,
                "Live icons stay live when no icon pack is active");
        check(
                ShortcutMonochrome.decideAction(
                                ShortcutMonochrome.MODE_DEFAULT, false, true, true, true, false)
                        == ShortcutMonochrome.Action.USE_STOCK_MONOCHROME,
                "Live icons fall back to stock monochrome when an icon pack is active");
        check(
                ShortcutMonochrome.decideAction(
                                ShortcutMonochrome.MODE_ALL, false, true, true, false, false)
                        == ShortcutMonochrome.Action.LEAVE_UNTOUCHED,
                "Live icon without stock monochrome left untouched");

        // MODE_ALL: non-metadata apps with <monochrome> get stock monochrome; apps without are untouched.
        check(
                ShortcutMonochrome.decideAction(
                                ShortcutMonochrome.MODE_ALL, false, false, true, true, false)
                        == ShortcutMonochrome.Action.USE_STOCK_MONOCHROME,
                "MODE_ALL enables stock monochrome on capable apps with icon pack");
        check(
                ShortcutMonochrome.decideAction(
                                ShortcutMonochrome.MODE_ALL, false, false, false, true, false)
                        == ShortcutMonochrome.Action.USE_STOCK_MONOCHROME,
                "MODE_ALL enables stock monochrome even with stock icon pack");
        check(
                ShortcutMonochrome.decideAction(
                                ShortcutMonochrome.MODE_ALL, false, false, true, false, false)
                        == ShortcutMonochrome.Action.LEAVE_UNTOUCHED,
                "MODE_ALL leaves apps without adaptive monochrome untouched");
        check(
                ShortcutMonochrome.decideAction(
                                ShortcutMonochrome.MODE_ALL, true, false, true, true, false)
                        == ShortcutMonochrome.Action.USE_METADATA,
                "MODE_ALL still prefers Samsung metadata icon when present");
    }

    private static void testGlyphNormalizationMath() {
        // Invalid or empty bounds return null.
        check(
                ShortcutMonochrome.computeGlyphFit(256, 200, 100, 150, 180, 192) == null,
                "Empty bbox returns null");
        check(
                ShortcutMonochrome.computeGlyphFit(0, 0, 0, 10, 10, 192) == null,
                "Zero source size returns null");
        check(
                ShortcutMonochrome.computeGlyphFit(256, 0, 0, 256, 100, 192) == null,
                "Out-of-bounds bbox returns null");

        // Typical 108dp adaptive icon: glyph fills central ~112px of 256px canvas (min=72, max=183).
        ShortcutMonochrome.GlyphFit standard =
                ShortcutMonochrome.computeGlyphFit(256, 72, 72, 183, 183, 192);
        check(standard != null, "Standard adaptive icon must fit");
        float expectedSpan = 192f * 0.72f;
        float w = standard.dstRight() - standard.dstLeft();
        float h = standard.dstBottom() - standard.dstTop();
        check(Math.abs(w - expectedSpan) < 0.01f && Math.abs(h - expectedSpan) < 0.01f,
                "Standard glyph normalized to 72% of target size");
        check(Math.abs((standard.dstLeft() + standard.dstRight()) - 192f) < 0.01f
                        && Math.abs((standard.dstTop() + standard.dstBottom()) - 192f) < 0.01f,
                "Standard glyph centered");

        // Wide non-square logo (120x60 in 256px canvas) preserves 2:1 aspect ratio without clipping.
        ShortcutMonochrome.GlyphFit wide =
                ShortcutMonochrome.computeGlyphFit(256, 68, 98, 187, 157, 192);
        check(wide != null, "Wide glyph must fit");
        float wideW = wide.dstRight() - wide.dstLeft();
        float wideH = wide.dstBottom() - wide.dstTop();
        check(Math.abs(wideW - expectedSpan) < 0.01f && Math.abs(wideH - expectedSpan * 0.5f) < 0.01f,
                "Wide glyph preserves aspect ratio");

        // Tiny 4x4 speck caps upscale to 2.2x of base scale so artifacts do not blow up.
        ShortcutMonochrome.GlyphFit tiny =
                ShortcutMonochrome.computeGlyphFit(256, 126, 126, 129, 129, 192);
        check(tiny != null, "Tiny glyph computes");
        float tinyW = tiny.dstRight() - tiny.dstLeft();
        float maxAllowed = 4f * (192f / 256f) * 2.2f;
        check(tinyW <= maxAllowed + 0.01f, "Tiny glyph upscale must stay capped");
    }

    public static void main(String[] args) {
        testModesAndPackages();
        testDecisionTruthTable();
        testGlyphNormalizationMath();
        System.out.println("Shortcut monochrome contracts: " + checks + " checks passed");
    }
}
