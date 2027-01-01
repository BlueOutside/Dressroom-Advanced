package dev.denver.dressroomadvanced;

import java.util.List;
import java.util.Map;
import java.util.Set;

public final class WidgetLayoutTest {
    private static int checks;

    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        String mode = "Lpreview/UIMode;";
        var height = new DexSignatures.Call(36, mode, "isSubGridModule", List.of(), "Z", false);
        var internal = new DexSignatures.Call(176, mode, "isSubGridModule", List.of(), "Z", false);
        for (String list : List.of("Ljava/util/List;", "Ljava/util/ArrayList;")) {
            var clear = new DexSignatures.Call(182, list, "clear", List.of(), "V", false);
            check(InternalAodWidgets.hasPickerFilters(List.of(height, internal, clear), mode),
                    "Supported picker clears the internal list after its second filter");
            check(!InternalAodWidgets.hasPickerFilters(List.of(height, clear), mode)
                            && !InternalAodWidgets.hasPickerFilters(List.of(height, clear, internal), mode)
                            && !InternalAodWidgets.hasPickerFilters(List.of(height, internal, clear), "LOther;"),
                    "Unrelated or missing picker policy must not expose internal tiles");
        }
        String battery = "com.samsung.android.app.aodservice/InformativeBattery1x1Tile";
        var names = Map.of(battery, 12, "unknown", 25);
        var context = List.of("Landroid/content/Context;");
        var metadata = new DexSignatures.Body("LController;", "metadata", context, "V", 0,
                names, List.of(), List.of(), List.of());
        var registry = new DexSignatures.Body("LController;", "<init>", context, "V", 0,
                names, List.of(), List.of(), List.of());
        check(InternalAodWidgets.registeredTiles(List.of(metadata)).isEmpty()
                        && !InternalAodWidgets.catalogAvailable(null),
                "Metadata alone or a missing provider must not expose the setting");
        check(InternalAodWidgets.registeredTiles(List.of(registry)).equals(Set.of(battery)),
                "A partial provider should expose only registered extras");
        int[][] items = {{1, 1}, {1, 1}, {2, 2}};
        check(WidgetLayout.fits(4, 2, items), "A supported 2-row widget should fit");
        check(!WidgetLayout.fits(4, 1, items), "Shrinking must reject a 2-row widget");
        check(!WidgetLayout.fits(1, 4, items), "Vertical grid cannot hold a 2-column widget");
        check(
                WidgetLayout.fits(1, 4, new int[][] {{1, 1}, {1, 1}, {1, 2}}),
                "Vertical packing failed");
        check(WidgetLayout.fits(4, 1, new int[0][2]), "Empty grid failed");
        check(!WidgetLayout.fits(8, 8, new int[0][2]), "Oversized grid accepted");
        check(!WidgetLayout.fits(4, 2, new int[][] {{0, 1}}), "Malformed provider span accepted");
        check(items[0][0] == 1 && items[2][0] == 2, "Fit check changed provider ordering");
        check(
                WidgetLayout.positionsValid(
                        4, 2, new int[][] {{0, 0, 2, 1}, {2, 0, 2, 2}, {0, 1, 2, 1}}),
                "Valid mixed-size grid was marked for repair");
        check(
                !WidgetLayout.positionsValid(4, 2, new int[][] {{0, 0, 2, 1}, {0, 0, 2, 2}}),
                "Overlapping widgets were accepted");
        check(
                !WidgetLayout.positionsValid(2, 4, new int[][] {{0, 0, 2, 2}, {1, 2, 2, 1}}),
                "A horizontal coordinate survived outside the vertical grid");
        check(
                WidgetLayout.positionsValid(
                        2, 4, new int[][] {{0, 0, 2, 2}, {0, 2, 2, 1}, {0, 3, 2, 1}}),
                "Valid vertical secondary positions were rejected");
        check(
                !WidgetLayout.positionsValid(4, 2, new int[][] {{-1, 0, 1, 1}}),
                "An unplaced widget was accepted");
        check(
                !WidgetLayout.positionsValid(4, 2, new int[][] {{Integer.MAX_VALUE, 0, 2, 1}}),
                "Overflowed coordinates bypassed grid bounds");
        int[] projected = WidgetLayout.dimensions(4, 2, false, true);
        check(
                projected[0] == 2 && projected[1] == 4,
                "Native vertical layout did not transpose capacity");
        int[] unchanged = WidgetLayout.dimensions(2, 4, true, true);
        check(unchanged[0] == 2 && unchanged[1] == 4, "Native vertical capacity transposed twice");
        check(
                !WidgetLayout.matchesOrientation(4, 2, true),
                "Vertical control disagrees with Samsung position type");
        check(
                WidgetLayout.matchesOrientation(2, 4, true),
                "Tall grid should use secondary native positions");
        check(
                WidgetLayout.matchesOrientation(2, 2, false)
                        && !WidgetLayout.matchesOrientation(2, 2, true),
                "Square grids must use native Default positions");
        float[] below =
                WidgetLayout.place(1, 200, 300, 600, 500, 200, 100, 1000, 2000, 10, .5f, .5f);
        check(below[0] == 300 && below[1] == 510, "Below docking failed");
        float[] above =
                WidgetLayout.place(2, 200, 300, 600, 500, 200, 100, 1000, 2000, 10, .5f, .5f);
        check(above[0] == 300 && above[1] == 190, "Above docking failed");
        float[] left =
                WidgetLayout.place(3, 200, 300, 600, 500, 100, 100, 1000, 2000, 10, .5f, .5f);
        check(left[0] == 90 && left[1] == 350, "Left docking failed");
        float[] right =
                WidgetLayout.place(4, 200, 300, 600, 500, 100, 100, 1000, 2000, 10, .5f, .5f);
        check(right[0] == 610 && right[1] == 350, "Right docking failed");
        float[] slidRight =
                WidgetLayout.place(4, 200, 300, 600, 500, 100, 100, 1000, 2000, 10, .5f, .5f, 70);
        check(
                slidRight[0] == 610 && slidRight[1] == 420,
                "A snapped right grid must slide vertically without detaching");
        float[] slidAbove =
                WidgetLayout.place(2, 200, 300, 600, 500, 100, 100, 1000, 2000, 10, .5f, .5f, -80);
        check(
                slidAbove[0] == 270 && slidAbove[1] == 190,
                "An above-clock grid must slide horizontally without changing its gap");
        float[] extreme =
                WidgetLayout.place(3, 200, 300, 600, 500, 100, 100, 1000, 2000, 10, .5f, .5f, 5000);
        check(
                extreme[0] == 90 && extreme[1] == 1900,
                "Sliding a snapped grid escaped screen bounds");
        float[] zero = WidgetLayout.place(5, 200, 300, 600, 500, 200, 100, 1000, 2000, 10, 0, 0);
        check(zero[0] == 0 && zero[1] == 0, "Free origin was treated as a sentinel");
        float[] edge = WidgetLayout.place(5, 200, 300, 600, 500, 200, 100, 1000, 2000, 10, 1, 1);
        check(edge[0] == 800 && edge[1] == 1900, "Free edge escapes screen");
        float[] oversized = WidgetLayout.place(5, 0, 0, 0, 0, 2000, 3000, 1000, 2000, 0, 1, 1);
        check(oversized[0] == 0 && oversized[1] == 0, "Oversized grid produced negative position");
        check(WidgetLayout.finite(Float.NaN, 1, .5f, 2) == 1, "NaN reached native metrics");
        check(WidgetLayout.effectiveAnchor(0, true, true, true) == 4, "Fold8 default vertical must dock right");
        check(WidgetLayout.effectiveAnchor(0, true, false, true) == 0, "Horizontal native placement changed");
        check(WidgetLayout.effectiveAnchor(5, true, true, true) == 5, "Free placement changed");
        check(WidgetLayout.effectiveAnchor(0, true, true, false) == 0, "Existing providers changed");
        check(WidgetLayout.effectiveAnchor(0, false, true, true) == 0, "Stock non-custom layout changed");
        verifyMod5WidgetContracts();
        verifyWidgetWiper();
        verifyCrossVersionWidgetContracts();
        verifySection4Contracts();
        verifyAllWidgetsUnlockContracts();
        System.out.println("Widget layout contracts: " + checks + " checks passed");
    }

    private enum AlignVerStub {
        Default(false),
        Vertical(true);

        private final boolean vertical;

        AlignVerStub(boolean vertical) {
            this.vertical = vertical;
        }

        public boolean isVertical() {
            return vertical;
        }
    }

    @SuppressWarnings("unused")
    private static final class ContainerMgrStub {
        public String getContainerId() {
            return "LOCK_COMPLICATION_GRID_CONTAINER";
        }
    }

    @SuppressWarnings("unused")
    private static final class GridContainerStub {
        boolean arranged;

        public java.util.List<String> items() {
            return java.util.List.of("w1", "w2");
        }

        public boolean rearrange(
                java.util.List<?> list, java.util.Set<?> fixed, boolean animate) {
            arranged = list.size() == 2 && fixed.isEmpty() && animate;
            return arranged;
        }
    }

    @SuppressWarnings("unused")
    private static final class GridManagerStub {
        final GridContainerStub container = new GridContainerStub();

        public GridContainerStub lookupRenamed(String id) {
            return "LOCK_COMPLICATION_GRID_CONTAINER".equals(id) ? container : null;
        }
    }

    @SuppressWarnings("unused")
    private static final class ModernGridStub {
        final ContainerMgrStub containerManager = new ContainerMgrStub();
        final GridManagerStub gridManager = new GridManagerStub();

        public GridManagerStub getGridManager() {
            return gridManager;
        }
    }

    @SuppressWarnings("unused")
    private static final class GridRefreshArgStub {
        Boolean passedArg;

        void reconfigureGridLayout(boolean triggerPaddingRefresh) {
            passedArg = triggerPaddingRefresh;
        }
    }

    @SuppressWarnings("unused")
    private static final class GridRefreshZeroArgStub {
        boolean refreshed;

        void reconfigureGridLayout() {
            refreshed = true;
        }
    }

    @SuppressWarnings("unused")
    private static final class SizeTableStub {
        boolean updated;

        void setUpWidgetSizeTable() {
            updated = true;
        }
    }

    @SuppressWarnings("unused")
    private static final class ReduceTransparency95Stub {
        boolean reduceTransparencyEnabled;
    }

    @SuppressWarnings("unused")
    private static final class ReduceTransparencyLegacyStub {}

    private static void verifyCrossVersionWidgetContracts() {
        try {
            check(!WidgetEngine.isVertical(null), "Null widgetAlignType must default to horizontal");
            check(
                    !WidgetEngine.isVertical(AlignVerStub.Default),
                    "Default widgetAlignType must report horizontal");
            check(
                    WidgetEngine.isVertical(AlignVerStub.Vertical),
                    "Vertical widgetAlignType must report vertical");
            check(
                    !Boolean.TRUE.equals(WidgetHostSizing.unscaled.get()),
                    "WidgetHostSizing.unscaled must default to false");
            check(
                    !RuntimeWidgetHooks.nextAodRequested(false, true),
                    "requestAODState(true) while awake must stay false");
            check(
                    RuntimeWidgetHooks.nextAodRequested(true, true),
                    "requestAODState(true) while dozing must be true");
            check(
                    !RuntimeWidgetHooks.nextAodRequested(true, false),
                    "requestAODState(false) while dozing must be false");
            check(
                    !RuntimeWidgetHooks.nextAodRequested(false, false),
                    "requestAODState(false) while awake must be false");

            GridRefreshArgStub argGrid = new GridRefreshArgStub();
            WidgetEngine.invokeGridRefresh(argGrid);
            check(
                    Boolean.FALSE.equals(argGrid.passedArg),
                    "reconfigureGridLayout(boolean) must be called with false to avoid rebuilding widgets from DB");
            GridRefreshZeroArgStub zeroArgGrid = new GridRefreshZeroArgStub();
            WidgetEngine.invokeGridRefresh(zeroArgGrid);
            check(zeroArgGrid.refreshed, "0-arg reconfigureGridLayout() overload must still invoke");

            // Custom grid horizontal centering offset math (even and odd total columns).
            float pitch = 100f;
            check(WidgetLayout.customGridOffsetX(1, 4, 1, false, pitch) == 50f, "4-col grid with 1-col widget shifts +0.5 cell");
            check(WidgetLayout.customGridOffsetX(2, 4, 1, false, pitch) == 0f, "4-col grid with 2-col widget needs 0 shift");
            check(WidgetLayout.customGridOffsetX(3, 4, 1, false, pitch) == 50f, "4-col grid with 3-col widget shifts +0.5 cell");
            check(WidgetLayout.customGridOffsetX(4, 4, 1, false, pitch) == 0f, "Full-width 4-col row needs 0 shift");
            check(WidgetLayout.customGridOffsetX(0, 4, 1, false, pitch) == 0f, "Empty row needs 0 shift");
            check(WidgetLayout.customGridOffsetX(1, 5, 1, false, pitch) == 0f, "5-col odd grid with 1-col widget needs 0 shift");
            check(WidgetLayout.customGridOffsetX(2, 5, 1, false, pitch) == 50f, "5-col odd grid with 2-col widget shifts +0.5 cell");
            check(WidgetLayout.customGridOffsetX(3, 5, 1, false, pitch) == 0f, "5-col odd grid with 3-col widget needs 0 shift");
            check(WidgetLayout.customGridOffsetX(4, 5, 1, false, pitch) == 50f, "5-col odd grid with 4-col widget shifts +0.5 cell");
            check(WidgetLayout.customGridOffsetX(5, 5, 1, false, pitch) == 0f, "Full 5-col row needs 0 shift");
            check(WidgetLayout.customGridOffsetX(2, 7, 1, false, pitch) == 50f, "7-col odd grid with 2-col widget shifts +0.5 cell");
            check(WidgetLayout.customGridOffsetX(3, 7, 1, false, pitch) == 0f, "7-col odd grid with 3-col widget needs 0 shift");
            check(WidgetLayout.customGridOffsetX(1, 4, 1, true, pitch) == 0f, "Vertical alignment suppresses horizontal offset");
            check(WidgetLayout.customGridOffsetX(1, 4, 8388611, false, pitch) == 0f, "Start gravity suppresses center offset");
            check(WidgetLayout.customGridOffsetX(1, 4, 8388613, false, pitch) == 0f, "End gravity suppresses center offset");
            check(WidgetLayout.customGridOffsetX(1, 4, 1, false, 0f) == 0f, "Zero cell pitch suppresses offset");
            check(WidgetLayout.customGridOffsetX(1, 4, 1, false, Float.NaN) == 0f, "NaN cell pitch suppresses offset");

            // Optional setUpWidgetSizeTable() invocation.
            SizeTableStub sizeTableGrid = new SizeTableStub();
            check(
                    WidgetEngine.invokeSizeTableRefresh(sizeTableGrid) && sizeTableGrid.updated,
                    "setUpWidgetSizeTable() must invoke when present");
            check(
                    !WidgetEngine.invokeSizeTableRefresh(zeroArgGrid),
                    "Missing setUpWidgetSizeTable() on 8.0 must return false safely");

            // Thread-scoped unscaling must target only the scoped manager and isolate threads.
            Object mgrA = new Object();
            Object mgrB = new Object();
            WidgetHostSizing.unscaleScope.set(new WidgetHostSizing.UnscaleScope(mgrA, 0.8f));
            try {
                check(
                        Math.abs(WidgetHostSizing.unscaleIfScoped(mgrA, 80f) - 100f) < 0.001f,
                        "Scoped manager must unscale value by divisor");
                check(
                        WidgetHostSizing.unscaleIfScoped(mgrB, 80f) == 80f,
                        "Unrelated manager must stay unaffected");
            } finally {
                WidgetHostSizing.unscaleScope.remove();
            }
            check(
                    WidgetHostSizing.unscaleIfScoped(mgrA, 80f) == 80f,
                    "Cleared scope must restore native scaling");

            // AodWidgetBackground reduceTransparency guard.
            check(
                    AodWidgetBackground.optionalReduceTransparencyField(ReduceTransparency95Stub.class) != null,
                    "9.0/9.5 reduceTransparencyEnabled field must resolve");
            check(
                    AodWidgetBackground.optionalReduceTransparencyField(ReduceTransparencyLegacyStub.class) == null,
                    "8.0/8.5 container without reduceTransparencyEnabled must return null");
            check(
                    AodWidgetBackground.shouldSkipSubstitution(true, true, true, true, false, false, true),
                    "Reduce transparency enabled must skip AOD blur substitution");
            check(
                    !AodWidgetBackground.shouldSkipSubstitution(true, true, true, false, false, false, true),
                    "Eligible widget blur must proceed with substitution");

            ModernGridStub modernGrid = new ModernGridStub();
            OneUi80WidgetRuntime.Grid binding =
                    new OneUi80WidgetRuntime.Grid(
                            ModernGridStub.class.getDeclaredMethod("getGridManager"),
                            null,
                            GridManagerStub.class.getDeclaredMethod("lookupRenamed", String.class),
                            GridContainerStub.class.getDeclaredMethod("items"),
                            GridContainerStub.class.getDeclaredMethod(
                                    "rearrange",
                                    java.util.List.class,
                                    java.util.Set.class,
                                    boolean.class));
            check(
                    binding.reflow(modernGrid) && modernGrid.gridManager.container.arranged,
                    "ContainerManager-backed grid must reflow via resolved lookup method");
        } catch (ReflectiveOperationException error) {
            throw new AssertionError("Cross-version widget contract failure", error);
        }
    }

    private enum AlignStub {
        LEFT, RIGHT
    }

    @SuppressWarnings("unused")
    private static final class PanelUiStub {
        static void f(
                Object a,
                Object b,
                Object c,
                Object d,
                Object e,
                int i,
                AlignStub g,
                android.graphics.Rect r,
                Object fn,
                Object j) {}

        void k(
                Object a,
                Object b,
                Object c,
                Object d,
                Object e,
                int i,
                AlignStub g,
                android.graphics.Rect r,
                boolean show,
                Object j) {}
    }

    @SuppressWarnings("unused")
    private static final class RefreshPosStub {
        boolean ran;

        RefreshPosStub(
                Object a1,
                Object a2,
                Object a3,
                Object a4,
                Object a5,
                Object a6,
                Object a7,
                Object a8,
                Object a9,
                Object a10,
                Object a11,
                Object a12,
                Object a13,
                Object a14) {}

        void x() {
            ran = true;
        }
    }

    @SuppressWarnings("unused")
    private static final class AlignUpdaterStub {
        AlignStub applied;

        boolean q(AlignStub align) {
            applied = align;
            return true;
        }
    }

    @SuppressWarnings("unused")
    private static final class PreviewStub {
        final PanelUiStub obfuscatedUi = new PanelUiStub();
        final RefreshPosStub obfuscatedRefresh =
                new RefreshPosStub(
                        null, null, null, null, null, null, null, null, null, null, null, null,
                        null, null);
        final AlignUpdaterStub obfuscatedAlign = new AlignUpdaterStub();
    }

    private static void verifyMod5WidgetContracts() {
        try {
            Class<?> syncMapClass =
                    java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>())
                            .getClass();
            Class<?> syncSetClass =
                    java.util.Collections.synchronizedSet(
                                    java.util.Collections.newSetFromMap(
                                            new java.util.WeakHashMap<>()))
                            .getClass();
            for (String mapField :
                    new String[] {
                        "roots", "geometry", "originals", "windowOwners", "blurDisabled"
                    }) {
                java.lang.reflect.Field f = WidgetDepthBlur.class.getDeclaredField(mapField);
                f.setAccessible(true);
                check(
                        f.get(null).getClass() == syncMapClass,
                        "WidgetDepthBlur." + mapField + " must stay synchronized");
            }
            for (String setField :
                    new String[] {
                        "verified", "hidden", "previewLayout", "clippedBlur", "deoptimized"
                    }) {
                java.lang.reflect.Field f = WidgetDepthBlur.class.getDeclaredField(setField);
                f.setAccessible(true);
                check(
                        f.get(null).getClass() == syncSetClass,
                        "WidgetDepthBlur." + setField + " must stay synchronized");
            }

            PreviewStub preview = new PreviewStub();
            check(
                    WidgetEditorBinding.findUiController(preview, "missing")
                            == preview.obfuscatedUi,
                    "Structural UI controller lookup must ignore renamed field name");

            java.lang.reflect.Method findShow =
                    NativeWidgetPanelHost.class.getDeclaredMethod("findShowMethod", Class.class);
            findShow.setAccessible(true);
            java.lang.reflect.Method show =
                    (java.lang.reflect.Method) findShow.invoke(null, PanelUiStub.class);
            check(
                    "k".equals(show.getName())
                            && !java.lang.reflect.Modifier.isStatic(show.getModifiers()),
                    "NativeWidgetPanelHost.findShowMethod must skip static 10-arg methods");

            OneUi9WidgetEditor.recalculate(preview);
            check(
                    preview.obfuscatedRefresh.ran,
                    "OneUi9WidgetEditor.recalculate must resolve structural refresh use case");
            check(
                    OneUi9WidgetEditor.applyAlign(preview, AlignStub.RIGHT)
                            && preview.obfuscatedAlign.applied == AlignStub.RIGHT,
                    "OneUi9WidgetEditor.applyAlign must resolve structural align updater");
        } catch (ReflectiveOperationException error) {
            throw new AssertionError("Mod #5 contract failure", error);
        }
    }

    @SuppressWarnings("unused")
    private static final class WidgetGridDataStub {
        int col = 6;
        int row = 3;
        boolean gridType = true;

        void setCol(int c) { col = c; }
        void setRow(int r) { row = r; }
        void setGridType(boolean t) { gridType = t; }
    }

    private enum AlignModeStub {
        Default, Vertical
    }

    @SuppressWarnings("unused")
    private static final class WidgetDataStub {
        boolean enable = true;
        String widgetList = "12;com.example-34;";
        boolean editableAlign = true;
        boolean widgetAlignChanging = true;
        AlignModeStub align = AlignModeStub.Vertical;
        int x = 50, y = 80, width = 400, height = 200;
        final WidgetGridDataStub grid = new WidgetGridDataStub();

        void setEnable(boolean v) { enable = v; }
        void setWidgetList(String s) { widgetList = s; }
        void setEditableAlign(boolean v) { editableAlign = v; }
        void setWidgetAlignChanging(boolean v) { widgetAlignChanging = v; }
        AlignModeStub getWidgetAlignType() { return align; }
        void setWidgetAlignType(AlignModeStub v) { align = v; }
        WidgetGridDataStub getWidgetGridData() { return grid; }
        void setX(int v) { x = v; }
        void setY(int v) { y = v; }
        void setWidth(int v) { width = v; }
        void setHeight(int v) { height = v; }
    }

    @SuppressWarnings("unused")
    private static final class ProfileStub {}

    @SuppressWarnings("unused")
    private static final class Store9Stub {
        private void hidden(WidgetDataStub d, ProfileStub p) {}
        public static void s(WidgetDataStub d, ProfileStub p) {}
        public int other(WidgetDataStub d, ProfileStub p) { return 0; }
        public void a(WidgetDataStub d, ProfileStub p) {}
    }

    @SuppressWarnings("unused")
    private static final class Store85Stub {
        public void b(WidgetDataStub d, ProfileStub p, android.os.Bundle extras) {}
        public void c() {}
        public boolean helper() { return false; }
    }

    @SuppressWarnings("unused")
    private static final class StoreAmbiguousStub {
        public void a(WidgetDataStub d, ProfileStub p) {}
        public void b(WidgetDataStub d, ProfileStub p, android.os.Bundle extras) {}
    }

    @SuppressWarnings("unused")
    private static final class AssistWithoutValueStub {}

    @SuppressWarnings("unused")
    private static final class AssistWithValueStub {
        AlignModeStub getWidgetAlignTypeValue() { return AlignModeStub.Default; }
    }

    @SuppressWarnings("unused")
    private static final class SizeManagerMetricsStub {
        int getColumn() { return 4; }
        int getRow() { return 2; }
        float getUnitSize() { return 100f; }
        float getPadding() { return 10f; }
        float getScaleFactor() { return 0.5f; }
        float radius(int type) { return 24f; }
    }

    @SuppressWarnings("unused")
    private static final class SizeDataMetricsStub {
        int unitSize, innerPadding, sideMargin;
        float scaleFactor, previewLayoutScale, radius, previewRadius;
        int containerWidth, containerHeight, disableWidth;
        int disableHeight = 321;
        int disableExpandWidth;

        void setWidgetUnitSize(int v) { unitSize = v; }
        void setWidgetInnerSizePadding(int v) { innerPadding = v; }
        void setWidgetSideMargin(int v) { sideMargin = v; }
        void setScaleFactor(float v) { scaleFactor = v; }
        void setPreviewLayoutScale(float v) { previewLayoutScale = v; }
        void setContainerWidth(int v) { containerWidth = v; }
        void setContainerHeight(int v) { containerHeight = v; }
        void setDisableWidth(int v) { disableWidth = v; }
        void setDisableHeight(int v) { disableHeight = v; }
        void setDisableExpandWidth(int v) { disableExpandWidth = v; }
        void setRadius(float v) { radius = v; }
        void setPreviewRadius(float v) { previewRadius = v; }
    }

    private static final class EqualByValueStub {
        final int value;

        EqualByValueStub(int value) { this.value = value; }

        @Override
        public int hashCode() { return value; }

        @Override
        public boolean equals(Object other) {
            return other instanceof EqualByValueStub that && that.value == value;
        }
    }

    private static void verifyWidgetWiper() {
        check(WidgetWiper.extractWidgetIds(null).isEmpty(), "null widget list must yield empty ids");
        check(WidgetWiper.extractWidgetIds("").isEmpty(), "empty widget list must yield empty ids");
        check(WidgetWiper.extractWidgetIds("-5, 0, abc").isEmpty(), "non-positive tokens must be ignored");
        check(
                java.util.List.of(12, 34).equals(WidgetWiper.extractWidgetIds("12-34")),
                "Dash-delimited widget IDs must extract cleanly");
        check(
                java.util.List.of(7, 19).equals(WidgetWiper.extractWidgetIds("[7, -5, 19]")),
                "Mixed negative and positive bracket tokens must ignore negative IDs");
        check(
                java.util.List.of(12, 34)
                        .equals(
                                WidgetWiper.extractWidgetIds(
                                        "12;com.sec.android.daemonapp.widget2x1-34;com.example.v2.ClockWidget4;")),
                "Samsung widget list must extract only prefix widget IDs");
        check(
                java.util.List.of(12, 34)
                        .equals(
                                WidgetWiper.extractWidgetIds(
                                        "12;com.my-app/Widget-1;true-34;com.other/Cls-2;")),
                "Hyphenated component names with rebind flag must not emit spurious IDs");
        check(
                java.util.List.of(12, 34)
                        .equals(
                                WidgetWiper.extractWidgetIds(
                                        "12;com.my-app/Widget-1-34;com.other/Cls")),
                "Hyphenated component names without flag must still extract IDs");
        check(
                java.util.List.of(12, 34)
                        .equals(
                                WidgetWiper.extractWidgetIds(
                                        "com.my-app/Widget-1;12;2;1;0~0;0~0-com.other/Cls;34;2;1;null~null;null~null")),
                "WidgetListStoreRepositoryImpl delimited records must extract widget IDs only");
        check(
                java.util.List.of(12, 34)
                        .equals(
                                WidgetWiper.extractWidgetIds(
                                        "[{\"uri\":\"12;com.my-app/Widget-1;true\",\"width\":2},{\"uri\":\"34;com.other/Cls\"}]")),
                "JSON ArrayList<ModuleInfo> widgetList must extract leading widget IDs");
        check(
                java.util.List.of(7, 19, 42)
                        .equals(WidgetWiper.extractWidgetIds("[7, 19, 7, 42]")),
                "CSV enabled widget list must preserve unique ID order");
        check(WidgetEditorBinding.containerSpan(4, 100, 10) == 460, "4-col span formula must avoid outer 2*padding");
        check(WidgetEditorBinding.containerSpan(1, 100, 10) == 100, "1-col span formula must have no padding");
        check(WidgetEditorBinding.containerSpan(2, 100, 10) == 220, "2-row span formula must use (rows-1)*2*padding");
        check(WidgetEditorBinding.containerSpan(0, 100, 10) == 0, "Zero span must clamp to 0");
        check(
                WidgetPreferences.coversLayout(3, 0)
                        && !WidgetPreferences.coversLayout(1, 0)
                        && !WidgetPreferences.coversLayout(2, 0)
                        && WidgetPreferences.coversLayout(0, 0)
                        && WidgetPreferences.coversLayout(1, 1)
                        && !WidgetPreferences.coversLayout(1, 2)
                        && WidgetPreferences.coversLayout(2, 2)
                        && WidgetPreferences.coversLayout(3, 1)
                        && WidgetPreferences.coversLayout(3, 2),
                "WidgetPreferences.coversLayout truth table mismatch");
        check(
                OneUi85WidgetLayout.optionalAlignValue(
                                AssistWithoutValueStub.class, AlignModeStub.class, false)
                        == null,
                "Early 8.5 ClockAssistData without getWidgetAlignTypeValue must return null");
        check(
                OneUi85WidgetLayout.optionalAlignValue(
                                AssistWithValueStub.class, AlignModeStub.class, false)
                        != null,
                "Full 8.5 ClockAssistData with getWidgetAlignTypeValue must resolve");
        EqualByValueStub firstBlur = new EqualByValueStub(7);
        EqualByValueStub equalBlur = new EqualByValueStub(7);
        EditorWidgetBlur.canvasRequest(firstBlur);
        check(EditorWidgetBlur.isCanvasRequest(firstBlur), "Tagged canvas request instance must match");
        check(
                !EditorWidgetBlur.isCanvasRequest(equalBlur),
                "Distinct instance with equal value must not match identity canvasRequest tracking");
        java.util.List<Runnable> scheduled = new java.util.ArrayList<>();
        PostApplyWallpaper postApply =
                new PostApplyWallpaper(
                        (task, delay) -> scheduled.add(task), () -> 0L, screen -> 1, (m, b) -> {});
        postApply.follow("commitWidgets", null);
        check(scheduled.isEmpty(), "Null PostApplyWallpaper commit must not schedule");
        try {
            WidgetDataStub model = new WidgetDataStub();
            SizeDataMetricsStub phoneSize = new SizeDataMetricsStub();
            WidgetGridDataStub phoneGrid = new WidgetGridDataStub();
            SizeManagerMetricsStub manager = new SizeManagerMetricsStub();
            WidgetEditorBinding.metrics(phoneSize, phoneGrid, manager, false);
            check(
                    phoneGrid.col == 4
                            && phoneGrid.row == 2
                            && phoneSize.containerWidth == 460
                            && phoneSize.containerHeight == 220
                            && phoneSize.disableWidth == 460
                            && phoneSize.disableExpandWidth == 460
                            && phoneSize.disableHeight == 321
                            && phoneSize.previewRadius == 48f,
                    "Phone WidgetEditorBinding.metrics must use (n-1)*2*padding + n*unit and preserve disableHeight");
            SizeDataMetricsStub tabletSize = new SizeDataMetricsStub();
            WidgetEditorBinding.metrics(tabletSize, new WidgetGridDataStub(), manager, true);
            check(
                    tabletSize.disableHeight == 220,
                    "Tablet WidgetEditorBinding.metrics must sync disableHeight to containerHeight");
            WidgetWiper.clearWidgetModel(model, WidgetLayoutTest.class.getClassLoader(), null);
            check(
                    !model.enable
                            && "".equals(model.widgetList)
                            && !model.editableAlign
                            && !model.widgetAlignChanging
                            && model.align == AlignModeStub.Default
                            && model.grid.col == 4
                            && model.grid.row == 1
                            && !model.grid.gridType
                            && model.x == 0
                            && model.y == 0
                            && model.width == 0
                            && model.height == 0,
                    "clearWidgetModel must reset widget model and 4x1 grid defaults");

            check(
                    "a".equals(
                            WidgetWiper.resolveStoreSaveMethod(
                                            Store9Stub.class, WidgetDataStub.class, ProfileStub.class)
                                    .getName()),
                    "One UI 9 two-arg save method must resolve uniquely");
            check(
                    "b".equals(
                            WidgetWiper.resolveStoreSaveMethod(
                                            Store85Stub.class, WidgetDataStub.class, ProfileStub.class)
                                    .getName()),
                    "One UI 8.5 three-arg Bundle save method must resolve uniquely");
            check(
                    "c".equals(
                            WidgetWiper.resolveStoreNotifyOnPauseMethod(Store85Stub.class)
                                    .getName()),
                    "notifyOnPause single-zero-void fallback must resolve");
            check(
                    WidgetWiper.resolveFacadeGetter(Store9Stub.class) == null,
                    "resolveFacadeGetter must return null when absent");

            boolean threwAmbiguous = false;
            try {
                WidgetWiper.resolveStoreSaveMethod(
                        StoreAmbiguousStub.class, WidgetDataStub.class, ProfileStub.class);
            } catch (NoSuchMethodException expected) {
                threwAmbiguous = true;
            }
            check(threwAmbiguous, "Ambiguous store save methods must fail closed");
        } catch (ReflectiveOperationException error) {
            throw new AssertionError("WidgetWiper contract failure", error);
        }
    }

    @SuppressWarnings("unused")
    private static final class RotatedGridDataStub {
        int col = 2;
        int row = 6;

        int getCol() { return col; }
        int getRow() { return row; }
        void setCol(int c) { col = c; }
        void setRow(int r) { row = r; }
    }

    @SuppressWarnings("unused")
    private static final class RotatedManagerMetricsStub {
        int getColumn() { return 6; }
        int getRow() { return 2; }
        float getUnitSize() { return 100f; }
        float getPadding() { return 10f; }
        float getScaleFactor() { return 0.5f; }
        float radius(int type) { return 24f; }
    }

    private static void verifySection4Contracts() {
        int[] rotPortrait = WidgetEditorBinding.resolveMetricsDimensions(2, 6, 6, 2);
        check(rotPortrait[0] == 2 && rotPortrait[1] == 6,
                "Live rotation swap (2,6 vs 6,2) must preserve grid target dimensions");
        int[] rotLandscape = WidgetEditorBinding.resolveMetricsDimensions(6, 2, 2, 6);
        check(rotLandscape[0] == 6 && rotLandscape[1] == 2,
                "Live rotation swap (6,2 vs 2,6) must preserve grid target dimensions");
        int[] sliderChanged = WidgetEditorBinding.resolveMetricsDimensions(4, 1, 6, 2);
        check(sliderChanged[0] == 6 && sliderChanged[1] == 2,
                "Non-swap slider change must follow manager dimensions");
        int[] square = WidgetEditorBinding.resolveMetricsDimensions(4, 4, 4, 4);
        check(square[0] == 4 && square[1] == 4, "Square grid must resolve unchanged");
        int[] uninitialized = WidgetEditorBinding.resolveMetricsDimensions(0, 0, 4, 2);
        check(uninitialized[0] == 4 && uninitialized[1] == 2,
                "Uninitialized grid must adopt manager dimensions");

        try {
            SizeDataMetricsStub rotatedSize = new SizeDataMetricsStub();
            RotatedGridDataStub rotatedGrid = new RotatedGridDataStub();
            RotatedManagerMetricsStub rotatedManager = new RotatedManagerMetricsStub();
            WidgetEditorBinding.metrics(rotatedSize, rotatedGrid, rotatedManager, false);
            check(
                    rotatedGrid.col == 2
                            && rotatedGrid.row == 6
                            && rotatedSize.containerWidth == 220
                            && rotatedSize.containerHeight == 700,
                    "WidgetEditorBinding.metrics must keep rotated target grid dimensions over stale manager");
        } catch (ReflectiveOperationException error) {
            throw new AssertionError("WidgetEditorBinding rotation metrics contract failure", error);
        }

        String[] internalTiles = {
            "com.samsung.android.app.aodservice/InformativeDate1x1Tile",
            "com.samsung.android.app.aodservice/InformativeDate2x1Tile",
            "com.samsung.android.app.aodservice/InformativeNoti1x1Tile",
            "com.samsung.android.app.aodservice/InformativeNoti2x1Tile",
            "com.samsung.android.app.aodservice/InformativeAnalogTime2x2Tile",
            "com.samsung.android.app.aodservice/InformativeDigitalTime2x1Tile",
            "com.samsung.android.app.aodservice/InformativeTimeDate2x1Tile",
            "com.samsung.android.app.aodservice/InformativeBattery1x1Tile",
            "com.samsung.android.app.aodservice/InformativeDualTime2x1Tile",
            "com.samsung.android.app.aodservice/InformativeDualTime2x2Tile"
        };
        for (String component : internalTiles) {
            check(
                    InternalAodWidgets.isInternalTile(component),
                    "Known internal AOD tile must match: " + component);
        }
        check(
                !InternalAodWidgets.isInternalTile(null)
                        && !InternalAodWidgets.isInternalTile("")
                        && !InternalAodWidgets.isInternalTile("com.example/com.example.WidgetProvider")
                        && !InternalAodWidgets.isInternalTile(
                                "com.samsung.android.app.aodservice/InformativeUnknownTile"),
                "Non-internal tiles and typos must not match");
        check(
                InternalAodWidgets.shouldSkipWidgetId(Integer.MIN_VALUE)
                        && InternalAodWidgets.shouldSkipWidgetId(
                                InternalAodWidgets.SYNTHETIC_WIDGET_ID_MIN)
                        && InternalAodWidgets.shouldSkipWidgetId(
                                InternalAodWidgets.SYNTHETIC_WIDGET_ID_MAX)
                        && !InternalAodWidgets.shouldSkipWidgetId(0)
                        && !InternalAodWidgets.shouldSkipWidgetId(42)
                        && !InternalAodWidgets.shouldSkipWidgetId(100029)
                        && !InternalAodWidgets.shouldSkipWidgetId(
                                InternalAodWidgets.SYNTHETIC_WIDGET_ID_MIN - 1)
                        && !InternalAodWidgets.shouldSkipWidgetId(
                                InternalAodWidgets.SYNTHETIC_WIDGET_ID_MAX + 1),
                "shouldSkipWidgetId must match Integer.MIN_VALUE and the synthetic ID range only");

        check(
                !InternalAodWidgets.allowSubGridModule(false, true, true, 0)
                        && !InternalAodWidgets.allowSubGridModule(false, true, false, 1)
                        && !InternalAodWidgets.allowSubGridModule(true, false, true, 0)
                        && !InternalAodWidgets.allowSubGridModule(true, false, false, 1),
                "allowSubGridModule must stay false when not lockscreen or toggle disabled");
        check(
                InternalAodWidgets.allowSubGridModule(true, true, true, 0)
                        && InternalAodWidgets.allowSubGridModule(true, true, true, 1),
                "allowSubGridModule with twoRowAllowed must return true from call 0");
        check(
                !InternalAodWidgets.allowSubGridModule(true, true, false, 0)
                        && InternalAodWidgets.allowSubGridModule(true, true, false, 1),
                "allowSubGridModule without twoRowAllowed must preserve 1-row filter at call 0 and unlock at call 1");

        check(
                InternalAodWidgets.isWhiteWallpaperValue(Boolean.TRUE)
                        && !InternalAodWidgets.isWhiteWallpaperValue(Boolean.FALSE)
                        && !InternalAodWidgets.isWhiteWallpaperValue(0)
                        && !InternalAodWidgets.isWhiteWallpaperValue(50)
                        && !InternalAodWidgets.isWhiteWallpaperValue(70)
                        && InternalAodWidgets.isWhiteWallpaperValue(71)
                        && !InternalAodWidgets.isWhiteWallpaperValue(0.8f)
                        && InternalAodWidgets.isWhiteWallpaperValue(80.0f)
                        && !InternalAodWidgets.isWhiteWallpaperValue(null),
                "isWhiteWallpaperValue must normalize boolean and 0..100 brightness values");

        check(
                java.util.Arrays.asList(ExtrasPreferences.FLAGS).contains(InternalAodWidgets.KEY),
                "ExtrasPreferences.FLAGS must include InternalAodWidgets.KEY");
        check(
                !java.util.Arrays.asList(ExtrasPreferences.DEFAULT_TRUE_FLAGS)
                        .contains(InternalAodWidgets.KEY),
                "internalAodWidgets must default to false (not in DEFAULT_TRUE_FLAGS)");

        check(
                WidgetClickBlock.isLockscreenContainerName(WidgetClickBlock.KEYGUARD_CONTAINER)
                        && WidgetClickBlock.isLockscreenContainerName(
                                WidgetClickBlock.COMPLICATION_CONTAINER)
                        && !WidgetClickBlock.isLockscreenContainerName("android.widget.FrameLayout"),
                "WidgetClickBlock lockscreen container matcher check");
        check(
                WidgetClickBlock.shouldSuppressTouch(true, android.view.MotionEvent.ACTION_DOWN)
                        && !WidgetClickBlock.shouldSuppressTouch(
                                true, android.view.MotionEvent.ACTION_CANCEL)
                        && !WidgetClickBlock.shouldSuppressTouch(
                                false, android.view.MotionEvent.ACTION_DOWN),
                "WidgetClickBlock.shouldSuppressTouch check");

        float scale1x1 = InternalAodWidgets.fitScale(173, 173, 213, 213);
        check(
                Math.abs(scale1x1 - (173f / 213f)) < 0.0001f
                        && Math.abs(InternalAodWidgets.centerOffset(173, 213, scale1x1)) < 0.01f,
                "1x1 phone slot must scale uniformly and center without overflow");

        float scale2x1 = InternalAodWidgets.fitScale(379, 173, 448, 213);
        float offset2x1X = InternalAodWidgets.centerOffset(379, 448, scale2x1);
        float offset2x1Y = InternalAodWidgets.centerOffset(173, 213, scale2x1);
        check(
                Math.abs(scale2x1 - (173f / 213f)) < 0.0001f
                        && offset2x1X > 0f
                        && Math.abs(offset2x1Y) < 0.01f
                        && offset2x1X + 448f * scale2x1 <= 379.01f
                        && offset2x1Y + 213f * scale2x1 <= 173.01f,
                "2x1 phone slot must fit height ratio and center horizontally inside bounds");

        float scale2x2 = InternalAodWidgets.fitScale(379, 379, 448, 448);
        check(
                Math.abs(scale2x2 - (379f / 448f)) < 0.0001f
                        && Math.abs(InternalAodWidgets.centerOffset(379, 448, scale2x2)) < 0.01f,
                "2x2 phone slot must scale uniformly and center cleanly");

        float scaleEditor = InternalAodWidgets.fitScale(95, 95, 213, 213);
        check(
                Math.abs(scaleEditor - (95f / 213f)) < 0.0001f,
                "Dressroom editor preview must downscale internal tile without clipping");

        float scaleZoomed = InternalAodWidgets.fitScale(250, 250, 213, 213);
        check(
                Math.abs(scaleZoomed - (250f / 213f)) < 0.0001f
                        && Math.abs(InternalAodWidgets.centerOffset(250, 213, scaleZoomed)) < 0.01f,
                "Zoomed >1x container must upscale internal tile proportionally");

        check(
                InternalAodWidgets.fitScale(0, 173, 213, 213) == 1f
                        && InternalAodWidgets.fitScale(173, 0, 213, 213) == 1f
                        && InternalAodWidgets.fitScale(173, 173, 0, 213) == 1f
                        && InternalAodWidgets.fitScale(173, 173, 213, -5) == 1f,
                "Non-positive dimensions must guard fitScale to 1f");

        check(
                Math.abs(InternalAodWidgets.effectiveCornerRadius(173, 173, 56f) - 56f) < 0.001f
                        && Math.abs(InternalAodWidgets.effectiveCornerRadius(173, 173, 200f) - 86.5f)
                                < 0.001f
                        && Math.abs(
                                        InternalAodWidgets.effectiveCornerRadius(173, 173, 0f)
                                                - 173f * 0.3243f)
                                < 0.01f
                        && Math.abs(
                                        InternalAodWidgets.effectiveCornerRadius(173, 173, -10f)
                                                - 173f * 0.3243f)
                                < 0.01f
                        && Math.abs(
                                        InternalAodWidgets.effectiveCornerRadius(173, 173, Float.NaN)
                                                - 173f * 0.3243f)
                                < 0.01f
                        && InternalAodWidgets.effectiveCornerRadius(0, 173, 56f) == 0f
                        && InternalAodWidgets.effectiveCornerRadius(173, -1, 56f) == 0f,
                "effectiveCornerRadius must apply explicit, fallback ratio, and clamp guards");

        check(
                InternalAodWidgets.isLockscreenDisplayName("LockComplication")
                        && !InternalAodWidgets.isLockscreenDisplayName("Informative")
                        && !InternalAodWidgets.isLockscreenDisplayName("CoverComplication")
                        && !InternalAodWidgets.isLockscreenDisplayName("Undefined")
                        && !InternalAodWidgets.isLockscreenDisplayName(null),
                "isLockscreenDisplayName must only match LockComplication");

        check(
                InternalAodWidgets.previewBackgroundColorForState(false, false, false)
                                == InternalAodWidgets.PREVIEW_BG_LIGHT
                        && InternalAodWidgets.previewBackgroundColorForState(true, false, false)
                                == InternalAodWidgets.PREVIEW_BG_DARK
                        && InternalAodWidgets.previewBackgroundColorForState(false, true, false)
                                == InternalAodWidgets.PREVIEW_BG_DARK
                        && InternalAodWidgets.previewBackgroundColorForState(false, false, true)
                                == InternalAodWidgets.PREVIEW_BG_DARK,
                "previewBackgroundColorForState must pick light/dark preview pill color accurately");
    }

    private static void verifyAllWidgetsUnlockContracts() {
        check(
                InternalAodWidgets.BATTERY_1X1_ID == 100029
                        && InternalAodWidgets.DUAL_TIME_2X1_ID == 100030
                        && InternalAodWidgets.DUAL_TIME_2X2_ID == 100031,
                "Extra internal AOD tile IDs must match Samsung config IDs");
        check(
                InternalAodWidgets.includeDualTimeTile(1, false)
                        && !InternalAodWidgets.includeDualTimeTile(2, false)
                        && InternalAodWidgets.includeDualTimeTile(2, true),
                "Dual time tile gating must follow 2-row grid allowance");

        check(AllLockscreenWidgets.shouldDefer(false, false)
                        && !AllLockscreenWidgets.shouldDefer(false, true)
                        && !AllLockscreenWidgets.shouldDefer(false, null)
                        && !AllLockscreenWidgets.shouldDefer(true, false),
                "Only a known disabled runtime profile may defer app widget discovery");
        check(
                AllLockscreenWidgets.parseHexBitmask("0x1f") == 0x1f
                        && AllLockscreenWidgets.parseHexBitmask("1F") == 0x1f
                        && AllLockscreenWidgets.parseHexBitmask("0x0") == 0
                        && AllLockscreenWidgets.parseHexBitmask(null) == 0
                        && AllLockscreenWidgets.parseHexBitmask("xyz") == 0,
                "parseHexBitmask must parse Samsung hex bitmasks safely");

        check(
                AllLockscreenWidgets.parseResourceId("@2131558400") == 2131558400
                        && AllLockscreenWidgets.parseResourceId("2131558400") == 2131558400
                        && AllLockscreenWidgets.parseResourceId(null) == 0
                        && AllLockscreenWidgets.parseResourceId("bad") == 0,
                "parseResourceId must parse Samsung @resId strings safely");

        java.util.List<int[]> maskSpans = AllLockscreenWidgets.spansFromWidgetSizeMask(0x1f | 64);
        check(
                maskSpans.size() == 5
                        && maskSpans.get(0)[0] == 1 && maskSpans.get(0)[1] == 1
                        && maskSpans.get(1)[0] == 2 && maskSpans.get(1)[1] == 1
                        && maskSpans.get(2)[0] == 4 && maskSpans.get(2)[1] == 1
                        && maskSpans.get(3)[0] == 2 && maskSpans.get(3)[1] == 2
                        && maskSpans.get(4)[0] == 4 && maskSpans.get(4)[1] == 2,
                "spansFromWidgetSizeMask must decode 1x1..4x2 and skip 4x6 bit 64");

        check(
                AllLockscreenWidgets.spanToSemWidgetSize(1, 1) == 1
                        && AllLockscreenWidgets.spanToSemWidgetSize(2, 1) == 2
                        && AllLockscreenWidgets.spanToSemWidgetSize(4, 1) == 4
                        && AllLockscreenWidgets.spanToSemWidgetSize(2, 2) == 8
                        && AllLockscreenWidgets.spanToSemWidgetSize(4, 2) == 16
                        && AllLockscreenWidgets.spanToSemWidgetSize(4, 4) == 32
                        && AllLockscreenWidgets.spanToSemWidgetSize(3, 1) == 4
                        && AllLockscreenWidgets.spanToSemWidgetSize(3, 2) == 16,
                "spanToSemWidgetSize must map standard and 3-col spans cleanly");

        java.util.List<int[]> resizableSpans =
                AllLockscreenWidgets.deriveAndroidSpans(5, 3, 250, 120, 3, 250, 70);
        check(
                resizableSpans.size() == 2
                        && resizableSpans.get(0)[0] == 4 && resizableSpans.get(0)[1] == 1
                        && resizableSpans.get(1)[0] == 4 && resizableSpans.get(1)[1] == 3,
                "deriveAndroidSpans must clamp target to 4x3 and prepend 4x1 compact span when vertically resizable");
        java.util.List<int[]> singleRowSpans =
                AllLockscreenWidgets.deriveAndroidSpans(0, 0, 110, 40, 2, 110, 40);
        check(
                singleRowSpans.size() == 1
                        && singleRowSpans.get(0)[0] == 2 && singleRowSpans.get(0)[1] == 1,
                "deriveAndroidSpans must convert legacy dp to 2x1 without duplicating single-row");

        check(
                AllLockscreenWidgets.classifyWidgetStyle(
                                true, 2, 0x3, false, 0, false, 0, 0, 8192, 2, 1)
                        == AllLockscreenWidgets.WidgetStyle.NATIVE_MONOTONE,
                "Monotone lockscreen widget must stay NATIVE_MONOTONE");
        check(
                AllLockscreenWidgets.classifyWidgetStyle(
                                false, 0, 0, true, 0x10, false, 0, 0, 1, 4, 2)
                        == AllLockscreenWidgets.WidgetStyle.SAMSUNG_COLORFUL,
                "Colorful-only Samsung widget must classify as SAMSUNG_COLORFUL");
        check(
                AllLockscreenWidgets.classifyWidgetStyle(
                                true, 2, 0x3, true, 0x13, false, 0, 0, 8193, 2, 1)
                        == AllLockscreenWidgets.WidgetStyle.NATIVE_MONOTONE
                        && AllLockscreenWidgets.classifyWidgetStyle(
                                        true, 2, 0x3, true, 0x13, false, 0, 0, 8193, 4, 2)
                                == AllLockscreenWidgets.WidgetStyle.SAMSUNG_COLORFUL,
                "Dual widget must use NATIVE_MONOTONE on 2x1 and SAMSUNG_COLORFUL on colorful-only 4x2");
        check(
                AllLockscreenWidgets.classifyWidgetStyle(
                                false, 0, 0, false, 0, false, 0, 0, 8192, 2, 1)
                        == AllLockscreenWidgets.WidgetStyle.NATIVE_MONOTONE,
                "One UI 8.0/8.5 category 8192 widget must stay NATIVE_MONOTONE");
        check(
                AllLockscreenWidgets.classifyWidgetStyle(
                                false, 0, 0, false, 0, false, 0, 0, 1, 4, 1)
                        == AllLockscreenWidgets.WidgetStyle.STANDARD_ANDROID,
                "Third-party home widget must classify as STANDARD_ANDROID");

        float[] exact1to1 = AllLockscreenWidgets.computeUnlockedSizeSpec(800, 200, 600f, 150f);
        check(
                Math.abs(exact1to1[0] - 800f) < 0.01f
                        && Math.abs(exact1to1[1] - 200f) < 0.01f
                        && Math.abs(exact1to1[2] - 1f) < 0.001f,
                "computeUnlockedSizeSpec must keep 1:1 when view satisfies min target");
        float[] capped = AllLockscreenWidgets.computeUnlockedSizeSpec(200, 100, 1000f, 100f);
        check(
                Math.abs(capped[0] - 500f) < 0.01f
                        && Math.abs(capped[2] - 0.4f) < 0.001f,
                "computeUnlockedSizeSpec must cap scaleUp ratio at 2.5x");
        float[] wide4x1 =
                AllLockscreenWidgets.computeNonStandardMonotoneSizeSpec(4, 1, 900, 220, 3f);
        check(
                wide4x1[2] > 0.7f,
                "4x1 non-standard monotone spec must not shrink to 4x6 (20% scale)");

        int[] mixed = {1, 1, 1, 2, 2, 4};
        check(
                AllLockscreenWidgets.pickerSpanSize(mixed, 0) == 2
                        && AllLockscreenWidgets.pickerSpanSize(mixed, 1) == 2
                        && AllLockscreenWidgets.pickerSpanSize(mixed, 2) == 2
                        && AllLockscreenWidgets.pickerSpanSize(mixed, 3) == 3
                        && AllLockscreenWidgets.pickerSpanSize(mixed, 4) == 3
                        && AllLockscreenWidgets.pickerSpanSize(mixed, 5) == 6,
                "pickerSpanSize must assign 2,2,2,3,3,6 cleanly");
        int[] wideRow = {1, 1, 4};
        check(
                AllLockscreenWidgets.pickerSpanSize(wideRow, 0) == 3
                        && AllLockscreenWidgets.pickerSpanSize(wideRow, 1) == 3
                        && AllLockscreenWidgets.pickerSpanSize(wideRow, 2) == 6,
                "pickerSpanSize must stretch trailing pair of 1x1 before 4x1 row");
        int[] twoThenFour = {2, 4};
        check(
                AllLockscreenWidgets.pickerSpanSize(twoThenFour, 0) == 6
                        && AllLockscreenWidgets.pickerSpanSize(twoThenFour, 1) == 6,
                "pickerSpanSize must stretch singleton 2x1 before 4x1 row");

        java.util.Set<Integer> used = new java.util.HashSet<>(java.util.List.of(50000, 50001));
        int id = AllLockscreenWidgets.nextProxyId(used, 50000);
        check(
                id == 50002 && id < 100000,
                "nextProxyId must skip collisions and stay below Samsung's 100000 internal threshold");

        verifyWidgetSaveAndReloadContracts();
        verifyInternalWidgetTintContracts();
    }

    private static void verifyInternalWidgetTintContracts() {
        check(
                InternalAodWidgets.opaqueWidgetColor(0xE6FCFCFF) == 0xFFFCFCFF,
                "opaqueWidgetColor must preserve RGB and force opaque alpha");
        check(
                InternalAodWidgets.opaqueWidgetColor(0x00123456) == 0xFF123456,
                "opaqueWidgetColor must force alpha even when input alpha is zero");

        check(InternalAodWidgets.isWhiteWallpaperValue(Boolean.TRUE), "boolean true -> white wallpaper");
        check(!InternalAodWidgets.isWhiteWallpaperValue(Boolean.FALSE), "boolean false -> dark wallpaper");
        check(!InternalAodWidgets.isWhiteWallpaperValue(1), "small 0..100 brightness 1 is not white wallpaper");
        check(!InternalAodWidgets.isWhiteWallpaperValue(70), "brightness 70 is threshold boundary (false)");
        check(!InternalAodWidgets.isWhiteWallpaperValue(70.0f), "float brightness 70.0 is false");
        check(InternalAodWidgets.isWhiteWallpaperValue(71), "brightness 71 > 70 is white wallpaper");
        check(InternalAodWidgets.isWhiteWallpaperValue(85.5d), "brightness 85.5 > 70 is white wallpaper");
        check(!InternalAodWidgets.isWhiteWallpaperValue(null), "null brightness is false");

        check(InternalAodWidgets.isDarkContentColor(0xFF010102), "near-black content color is dark");
        check(!InternalAodWidgets.isDarkContentColor(0xFFFAFAFA), "near-white content color is light");

        check(
                InternalAodWidgets.reduceTransparencyTextColor(true, 0.0f)
                        == InternalAodWidgets.REDUCE_TRANSPARENCY_LIGHT_TEXT,
                "white wallpaper reduce transparency uses light text at lockscreen");
        check(
                InternalAodWidgets.reduceTransparencyTextColor(true, 1.0f)
                        == InternalAodWidgets.REDUCE_TRANSPARENCY_LIGHT_TEXT,
                "white wallpaper reduce transparency uses light text at AOD");
        check(
                InternalAodWidgets.reduceTransparencyTextColor(false, 0.0f)
                        == InternalAodWidgets.REDUCE_TRANSPARENCY_DARK_TEXT,
                "dark wallpaper reduce transparency uses dark text at lockscreen");
        check(
                InternalAodWidgets.reduceTransparencyTextColor(false, 1.0f)
                        == InternalAodWidgets.REDUCE_TRANSPARENCY_LIGHT_TEXT,
                "dark wallpaper reduce transparency uses light text at AOD");
        int mid = InternalAodWidgets.reduceTransparencyTextColor(false, 0.5f);
        int midR = (mid >>> 16) & 0xFF;
        check(
                (mid >>> 24) == 0xFF && midR > 1 && midR < 0xFA,
                "midpoint reduce transparency color blends RGB while keeping opaque alpha");
    }

    private static void verifyWidgetSaveAndReloadContracts() {
        int firstId = InternalAodWidgets.allocateSyntheticWidgetId();
        int secondId = InternalAodWidgets.allocateSyntheticWidgetId();
        check(
                firstId >= InternalAodWidgets.SYNTHETIC_WIDGET_ID_MIN
                        && firstId <= InternalAodWidgets.SYNTHETIC_WIDGET_ID_MAX
                        && secondId >= InternalAodWidgets.SYNTHETIC_WIDGET_ID_MIN
                        && secondId <= InternalAodWidgets.SYNTHETIC_WIDGET_ID_MAX
                        && firstId > 0
                        && firstId != secondId
                        && !String.valueOf(firstId).contains("-")
                        && !String.valueOf(secondId).contains("-"),
                "allocateSyntheticWidgetId must return distinct positive IDs without minus signs");

        // Round-trip through Samsung's "-" and ";" serialization format (negative coords serialize as null).
        String stockComp = "com.sec.android.daemonapp/com.sec.android.daemonapp.appwidget.WeatherAppWidget";
        String internalComp = "com.samsung.android.app.aodservice/InformativeDate1x1Tile";
        String thirdPartyComp = "com.example.widgets/.ExampleProvider";
        String serialized =
                stockComp + ";42;2;1;0~0,null~null-"
                        + internalComp + ";" + firstId + ";1;1;2~0,null~null-"
                        + thirdPartyComp + ";77;1;1;3~0,null~null";
        String[] entries = serialized.split("-");
        check(entries.length == 3, "Synthetic ID must not break Samsung '-' delimiter split");
        java.util.List<String> parsedComps = new java.util.ArrayList<>();
        java.util.List<Integer> parsedIds = new java.util.ArrayList<>();
        for (String entry : entries) {
            String[] fields = entry.split(";");
            check(fields.length >= 2, "Serialized entry must have component and ID: " + entry);
            parsedComps.add(fields[0]);
            parsedIds.add(Integer.parseInt(fields[1]));
        }
        check(
                parsedComps.equals(java.util.List.of(stockComp, internalComp, thirdPartyComp))
                        && parsedIds.equals(java.util.List.of(42, firstId, 77)),
                "Serialization round-trip must preserve stock, internal AOD, and unlocked widgets");

        java.util.List<Integer> extractedIds = WidgetWiper.extractWidgetIds(serialized);
        check(
                extractedIds.equals(java.util.List.of(42, firstId, 77)),
                "WidgetWiper.extractWidgetIds must parse positive synthetic and real widget IDs cleanly");

        int[] unchanged = {12, 42, 77};
        check(
                InternalAodWidgets.filterHostWidgetIds(unchanged) == unchanged,
                "filterHostWidgetIds must return original array when all IDs are real AppWidget IDs");
        int[] mixedIds = {12, firstId, 42, Integer.MIN_VALUE, secondId, 77};
        int[] filtered = InternalAodWidgets.filterHostWidgetIds(mixedIds);
        check(
                java.util.Arrays.equals(filtered, new int[] {12, 42, 77}),
                "filterHostWidgetIds must strip synthetic and MIN_VALUE IDs while preserving order");
        int[] onlySynthetic = {firstId, Integer.MIN_VALUE, secondId};
        check(
                InternalAodWidgets.filterHostWidgetIds(onlySynthetic).length == 0
                        && InternalAodWidgets.filterHostWidgetIds(null) == null
                        && InternalAodWidgets.filterHostWidgetIds(new int[0]).length == 0,
                "filterHostWidgetIds must handle all-synthetic, null, and empty arrays");

        check(
                EditorWidgets.hasValidRawModuleInfo("42;pkg/cls", 2, 1)
                        && EditorWidgets.hasValidRawModuleInfo(
                                firstId + ";" + internalComp, 1, 1)
                        && !EditorWidgets.hasValidRawModuleInfo(null, 1, 1)
                        && !EditorWidgets.hasValidRawModuleInfo("", 1, 1)
                        && !EditorWidgets.hasValidRawModuleInfo("nosplit", 1, 1)
                        && !EditorWidgets.hasValidRawModuleInfo(";pkg/cls", 1, 1)
                        && !EditorWidgets.hasValidRawModuleInfo("42;", 1, 1)
                        && !EditorWidgets.hasValidRawModuleInfo("42;pkg/cls", 0, 1)
                        && !EditorWidgets.hasValidRawModuleInfo("42;pkg/cls", 1, 0),
                "hasValidRawModuleInfo must accept complete uri+span entries and reject empty/malformed ones");
    }
}
