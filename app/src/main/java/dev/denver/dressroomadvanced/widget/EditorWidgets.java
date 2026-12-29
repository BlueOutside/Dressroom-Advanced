package dev.denver.dressroomadvanced;

import android.content.Context;
import android.graphics.Rect;
import android.os.Bundle;
import android.view.View;

import java.lang.ref.WeakReference;
import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

final class EditorWidgets {
    private static final String TAG = "dressroom.advanced.widgets.menu";
    private final DressroomModule module;
    private WeakReference<Object> owner = new WeakReference<>(null);
    private WeakReference<Object> ui = new WeakReference<>(null);
    private WeakReference<Context> host = new WeakReference<>(null);
    private WeakReference<Object> storeRepo = new WeakReference<>(null);
    private WeakReference<Object> profileData = new WeakReference<>(null);
    private Bundle draft, clock;
    private WeakReference<WidgetPanel> activePanel = new WeakReference<>(null);
    private String scene;
    private boolean dirty;
    private final WidgetDepthPolicies depthPolicies = new WidgetDepthPolicies();
    private final java.util.Map<String, Bundle> layoutDrafts =
            java.util.Collections.synchronizedMap(new java.util.HashMap<>());
    private final java.util.Set<String> dirtyLayouts =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    private static final String WIDGET_LIST_GRID_LM =
            "comsamsung.android.lockscreen.editor.item.presentation.component.item.widget.widgetlist.WidgetListGridLayoutManager";

    private static final class PickerScope {
        final boolean lockScreen;
        final boolean largeGrid;
        final boolean internalWidgets;
        final boolean allWidgets;
        boolean twoRowAllowed;
        int subGridCalls;

        PickerScope(
                boolean lockScreen,
                boolean largeGrid,
                boolean internalWidgets,
                boolean allWidgets) {
            this.lockScreen = lockScreen;
            this.largeGrid = largeGrid;
            this.internalWidgets = internalWidgets;
            this.allWidgets = allWidgets;
        }
    }

    private final ThreadLocal<Boolean> nativePreview = ThreadLocal.withInitial(() -> false);
    private final ThreadLocal<PickerScope> pickerScopeState = new ThreadLocal<>();
    private final ThreadLocal<Boolean> nativeLifecycle = ThreadLocal.withInitial(() -> false);
    private Bundle dragStart;
    private android.view.MotionEvent dragDown;
    private WeakReference<View> dragRoot = new WeakReference<>(null);
    private boolean drainDrag;
    private float dragX, dragY, dragModelX, dragModelY;
    private boolean dragging;
    private boolean dragWasDirty;
    private long lastDrag;
    private WidgetEditorBinding legacyBinding;
    private boolean legacyScaleReady, legacyGridReady, legacyLayoutReady;
    private volatile boolean internalPickerReady;
    private volatile WeakReference<ClassLoader> widgetProvider = new WeakReference<>(null);
    private OneUi85WidgetLayout legacyLayout;
    private final WidgetRotationGuide rotationGuide;
    private Boolean nativeRotationCapability;
    private boolean panelSizeUnavailableReported;

    boolean customGridAvailable() {
        return !legacy() || legacyGridReady;
    }

    boolean scaleAvailable() {
        return !earlyClockEditor() || legacyScaleReady;
    }

    void clearRotationGuide() {
        rotationGuide.clear();
    }

    static boolean hasValidRawModuleInfo(String uri, int width, int height) {
        if (uri == null || width <= 0 || height <= 0) return false;
        int sep = uri.indexOf(';');
        return sep > 0 && sep < uri.length() - 1;
    }

    private static Object findDeviceTypeArg(List<?> args) {
        if (args == null) return null;
        for (Object arg : args) {
            if (arg != null && arg.getClass().getName().endsWith(".DeviceType")) return arg;
        }
        return null;
    }

    private boolean updateDeviceCapabilities(Object device) throws ReflectiveOperationException {
        if (device == null) return false;
        // The picker can temporarily report a phone as a tablet to allow two-row tiles.
        // Never cache that answer as the device's native rotation capability.
        PickerScope picker = pickerScopeState.get();
        if (picker != null) pickerScopeState.remove();
        boolean tablet;
        try {
            tablet = Boolean.TRUE.equals(Reflect.call(device, "isTablet"));
        } finally {
            if (picker != null) pickerScopeState.set(picker);
        }
        boolean foldMain = Boolean.TRUE.equals(Reflect.call(device, "isFoldMain"));
        boolean multiFoldMain =
                Boolean.TRUE.equals(optionalDeviceRole(device, "isMultiFoldMain"));
        nativeRotationCapability = tablet || foldMain || multiFoldMain;
        return tablet || multiFoldMain;
    }

    private static Object optionalDeviceRole(Object device, String role)
            throws ReflectiveOperationException {
        try {
            return Reflect.call(device, role);
        } catch (NoSuchMethodException unavailable) {
            return Boolean.FALSE;
        }
    }

    boolean nativeRotationAvailable() {
        if (nativeRotationCapability != null) return nativeRotationCapability;
        Context context = host.get();
        return context != null
                && context.getResources().getConfiguration().smallestScreenWidthDp >= 600;
    }

    private Method pendingBinding;
    private WeakReference<View> nativeToolbar = new WeakReference<>(null);
    private final WidgetScalePreview scalePreview = new WidgetScalePreview();
    private final RootLayoutWatch previewLayoutWatch = new RootLayoutWatch();

    EditorWidgets(DressroomModule module) {
        this.module = module;
        rotationGuide = new WidgetRotationGuide(() -> !nativeRotationAvailable());
    }

    boolean legacy() {
        return legacyBinding != null;
    }

    boolean earlyClockEditor() {
        return module.editorBinding().early != null;
    }

    Method earlyPanelShow() {
        return legacyBinding == null || legacyBinding.earlyPanel == null
                ? null : legacyBinding.earlyPanel.show();
    }

    Integer[] nativePanelHeightLimits() {
        if (android.os.Build.VERSION.SDK_INT < 37) return null;
        Object preview = owner.get();
        if (preview == null || legacyBinding != null) return null;
        try {
            int[] heights = OneUi9WidgetEditor.nativePanelHeightLimits(preview);
            return new Integer[] {heights[0], heights[1]};
        } catch (ReflectiveOperationException | LinkageError | RuntimeException error) {
            if (!panelSizeUnavailableReported) {
                panelSizeUnavailableReported = true;
                module.report("Native widget panel sizing unavailable", error);
            }
            return null;
        }
    }

    boolean stackAvailable() {
        if (!legacy()) return true;
        try {
            NowBarStackBinding.of(
                    Class.forName(
                            "com.samsung.android.uniform.widget.clock.AbsClockView",
                            false,
                            grid().getClass().getClassLoader()));
            return true;
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return false;
        }
    }

    boolean depthAvailable() {
        if (!legacy()) return true;
        try {
            return module.depthAvailable(
                    Class.forName(
                            "com.samsung.android.uniform.widget.clock.AbsClockView",
                            false,
                            grid().getClass().getClassLoader()));
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return false;
        }
    }

    boolean depthImageAvailable() {
        return module.depthImageAvailable();
    }

    boolean depthHardwareAvailable() {
        return module.depthHardwareAvailable();
    }

    boolean depthActive(int mode) {
        if (mode == 2) return false;
        if (mode == 1) return true;
        return clock != null && ScreenIdentity.value(clock) == ScreenIdentity.current()
                && clock.getBoolean("depthEnabled");
    }

    void observePanel(WidgetPanel panel) { activePanel = new WeakReference<>(panel); }

    void depthStatus(String message) {
        WidgetPanel panel = activePanel.get();
        if (panel != null) panel.depthFailed(message);
    }

    void clearDepth(int screen) {
        java.util.function.Consumer<Bundle> clear = DepthSafety::disableWidget;
        java.util.List<Bundle> draftSnapshot;
        synchronized (layoutDrafts) {
            draftSnapshot = new ArrayList<>(layoutDrafts.values());
        }
        EditorDepthSources.forScreen(draftSnapshot, screen, clear);
        if (draft != null && ScreenIdentity.value(draft) == screen) clear.accept(draft);
        depthPolicies.clearDepth(screen);
        if (draft != null && ScreenIdentity.value(draft) == screen) {
            dirty = true;
            clock = null;
            applyPolicy();
            applyEffects();
        }
    }

    String rowTag(EditorBinding.Row row) {
        return module.editorBinding().rowTag(row);
    }

    void reset() {
        activePanel.clear();
        rotationGuide.clear();
        nativeRotationCapability = null;
        cancelScalePreview();
        previewLayoutWatch.clear();
        owner.clear();
        ui.clear();
        host.clear();
        storeRepo.clear();
        profileData.clear();
        draft = clock = null;
        scene = null;
        dirty = false;
        layoutDrafts.clear();
        dirtyLayouts.clear();
        depthPolicies.clear();
        finishDrag(false);
        legacyScaleReady = false;
        widgetProvider.clear();
        legacyGridReady = false;
        DepthEffects.setEditorWidgetPolicy(null, null);
    }

    Bundle settings(Context context) {
        Context application = context.getApplicationContext();
        host = new WeakReference<>(application == null ? context : application);
        String current = module.scene();
        int orientation = module.layoutOrientation(context);
        int screen = ScreenIdentity.current();
        if (draft == null
                || !current.equals(scene)
                || draft.getInt(LayoutOrientation.FIELD) != orientation
                || ScreenIdentity.value(draft) != screen) {
            if (!current.equals(scene)) depthPolicies.clear();
            String key = current + ":" + orientation + ":" + screen;
            Bundle previous = layoutDrafts.get(key);
            draft =
                    previous == null
                            ? WidgetPreferences.read(context, current, orientation)
                            : new Bundle(previous);
            scene = current;
            if (previous == null && module.depthProfileInvalid(draft)) {
                DepthSafety.clearMask(draft);
                if (draft.getInt("depth") == 1) draft.putInt("depth", 2);
            }
            dirty = dirtyLayouts.contains(key);
            clock = null;
            if (!depthPolicies.contains(screen)) adoptDepthPolicy(draft);
            overlayDepthPolicy(draft);
            applyPolicy();
        }
        return draft;
    }

    void layoutChanging() {
        cancelScalePreview();
        if (draft == null) return;
        String key = scene + ":" + ScreenIdentity.draft(draft);
        Bundle frozen = DepthEffects.freezeMask(draft);
        frozen.putString("scene", scene);
        layoutDrafts.put(key, frozen);
        if (dirty) dirtyLayouts.add(key);
    }

    void clockProfile(Context context, Bundle profile) {
        settings(context);
        clock = profile == null ? null : new Bundle(profile);
        if (clock != null
                && clock.getByteArray("depthMask") != null
                && draft.getInt("depth") == 1) {
            draft.putByteArray("depthMask", clock.getByteArray("depthMask").clone());
            draft.remove("depthMaskRef");
            DepthMetadata.replace(clock, draft);
        }
        applyPolicy();
        applyEffects();
    }

    private void applyPolicy() {
        if (draft == null) return;
        int mode = draft.getInt("depth");
        Boolean policy = mode == 0 ? null : Boolean.valueOf(mode == 1);
        if (!WidgetPreferences.covers(draft)) policy = Boolean.FALSE;
        DepthEffects.setEditorWidgetPolicy(policy, WidgetPreferences.mask(draft, clock));
    }

    private void adoptDepthPolicy(Bundle value) {
        depthPolicies.adopt(value);
    }

    private void overlayDepthPolicy(Bundle value) {
        depthPolicies.overlay(value);
    }

    Bundle freeze() {
        cancelScalePreview();
        if (draft == null) return null;
        DepthEffects.requireSaveReady(draft);
        try {
            if (dirty && owner.get() != null
                    && (!earlyClockEditor() || legacyGridReady && draft.getBoolean("layout"))) {
                if ((Boolean) Reflect.call(data(), "getWidgetAlignChanging"))
                    throw new IllegalStateException(
                            "Wait for widget rotation to finish before Apply.");
                if (legacy()) legacyBinding.finalizeList(owner.get());
                else OneUi9WidgetEditor.finalizeList(owner.get());
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Could not finalize Samsung widget positions", e);
        }
        Bundle b = DepthEffects.freezeMask(WidgetPreferences.clean(draft));
        DepthEffects.requireSaveReady(b);
        b.putString("scene", module.scene());
        layoutDrafts.put(scene + ":" + ScreenIdentity.draft(b), b);
        java.util.ArrayList<Bundle> layouts = new java.util.ArrayList<>();
        java.util.List<Bundle> snapshot;
        synchronized (layoutDrafts) {
            snapshot = new ArrayList<>(layoutDrafts.values());
        }
        for (Bundle value : snapshot) {
            if (module.scene().equals(value.getString("scene", ""))) {
                Bundle layout = new Bundle(value);
                overlayDepthPolicy(layout);
                layouts.add(layout);
            }
        }
        int currentOrientation = b.getInt(LayoutOrientation.FIELD);
        int siblingOrientation = currentOrientation == 1 ? 2 : currentOrientation == 2 ? 1 : 0;
        if (siblingOrientation != 0 && host.get() != null) {
            String siblingKey = scene + ":" + siblingOrientation + ":" + ScreenIdentity.value(b);
            if (!layoutDrafts.containsKey(siblingKey)) {
                Bundle sibling =
                        WidgetPreferences.readSaved(host.get(), module.scene(), siblingOrientation);
                if (sibling != null) {
                    sibling = DepthEffects.freezeMask(WidgetPreferences.clean(sibling));
                    DepthEffects.requireSaveReady(sibling);
                    sibling.putString("scene", module.scene());
                    overlayDepthPolicy(sibling);
                    layouts.add(sibling);
                }
            }
        }
        Bundle batch = new Bundle();
        batch.putParcelableArrayList("layoutProfiles", layouts);
        return batch;
    }

    Context context() {
        return host.get();
    }

    EditorExtras extras() {
        return module.editorExtras;
    }

    void committed() {
        dirty = false;
        dirtyLayouts.clear();
    }

    boolean vertical() throws ReflectiveOperationException {
        return (Boolean) Reflect.call(Reflect.call(data(), "getWidgetAlignType"), "isVertical");
    }

    void rotate() throws Exception {
        if (!draft.getBoolean("layout"))
            throw new IllegalStateException("Enable Custom grid to unlock rotation on this phone.");
        Object target =
                WidgetEngine.enumValue(
                        Reflect.call(data(), "getWidgetAlignType").getClass(),
                        vertical() ? "Default" : "Vertical");
        Object result =
                legacy()
                        ? legacyLayout.rotate.invoke(legacyLayout.rotation(owner.get()), target)
                        : OneUi9WidgetEditor.applyAlign(owner.get(), target);
        if (!Boolean.TRUE.equals(result))
            throw new IllegalStateException("Wait for the current layout change to finish.");
    }

    void orient(Bundle b, boolean vertical) throws ReflectiveOperationException {
        int[] dimensions =
                WidgetLayout.dimensions(
                        b.getInt("columns"), b.getInt("rows"), b.getBoolean("vertical"), vertical);
        int columns = dimensions[0], rows = dimensions[1];
        Object value = Reflect.call(grid(), "getModuleInfo");
        if (value instanceof List<?> items)
            for (Object item : items) {
                columns = Math.max(columns, ((Number) Reflect.call(item, "getWidth")).intValue());
                rows = Math.max(rows, ((Number) Reflect.call(item, "getHeight")).intValue());
            }
        if (vertical) rows = Math.max(rows, columns + 1);
        else columns = Math.max(columns, rows);
        b.putBoolean("vertical", vertical);
        b.putInt("columns", columns);
        b.putInt("rows", rows);
    }

    private Object grid() throws ReflectiveOperationException {
        Object item = owner.get();
        if (item == null) throw new IllegalStateException("Widget preview is not ready");
        if (legacy()) return legacyBinding.grid(item);
        return OneUi9WidgetEditor.grid(item);
    }

    private Object data() throws ReflectiveOperationException {
        if (legacy()) return legacyBinding.data(owner.get());
        return OneUi9WidgetEditor.repoData(owner.get());
    }

    private View previewRoot(Object item) throws ReflectiveOperationException {
        if (item == null) return null;
        return legacy() ? legacyBinding.root(item) : OneUi9WidgetEditor.root(item);
    }

    void update(Bundle next, boolean structural) throws Exception {
        cancelScalePreview();
        Context c = host.get();
        if (c == null || owner.get() == null)
            throw new IllegalStateException("Widget preview is not ready");
        if (!next.containsKey(LayoutOrientation.FIELD) && draft != null)
            LayoutOrientation.copy(draft, next);
        if (!next.containsKey(ScreenIdentity.FIELD) && draft != null)
            ScreenIdentity.copy(draft, next);
        if (ScreenIdentity.value(next) != ScreenIdentity.current())
            throw new IllegalStateException("Reopen widget controls after switching screens.");
        if (next.getInt(LayoutOrientation.FIELD) != module.layoutOrientation(c))
            throw new IllegalStateException("Layout changed. Open Advanced again.");
        next = WidgetPreferences.clean(next);
        if (structural) {
            if (!customGridAvailable())
                throw new IllegalStateException("Custom grid hooks are not ready");
            if (!next.getBoolean("layout") && vertical() && !nativeRotationAvailable())
                throw new IllegalArgumentException(
                        "Rotate back to Horizontal before restoring the stock phone grid.");
            if (next.getBoolean("layout")
                    && !WidgetLayout.matchesOrientation(
                            next.getInt("columns"), next.getInt("rows"), vertical()))
                throw new IllegalArgumentException(
                        vertical()
                                ? "A vertical grid needs more rows than columns. Use Rotate to"
                                        + " change arrangement."
                                : "A horizontal grid needs at least as many columns as rows. Use"
                                        + " Rotate to change arrangement.");
            if (!module.widgetEngine.fits(grid(), next))
                throw new IllegalArgumentException(
                        "The current widgets do not fit this grid. Remove a widget or increase"
                                + " rows/columns.");
        }
        if (WidgetPreferences.covers(next) && next.getInt("depth") == 1) {
            byte[] mask = WidgetPreferences.mask(next, clock);
            if (mask == null)
                throw new IllegalStateException(
                        "Detect a wallpaper subject in Clock → Advanced → Depth effect first.");
            next.putByteArray("depthMask", mask.clone());
            next.remove("depthMaskRef");
            if (clock != null) DepthMetadata.replace(clock, next);
        }
        if (legacy()) {
            boolean early = earlyClockEditor();
            if (!early && !legacyScaleReady)
                throw new IllegalStateException("Widget sizing is not ready.");
            boolean scaleChanged = next.getFloat("scale", 1f)
                    != (draft == null ? 1f : draft.getFloat("scale", 1f));
            if (scaleChanged && !legacyScaleReady)
                throw new IllegalStateException("Widget sizing is not ready.");
            Bundle previous = draft;
            boolean previousDirty = dirty;
            draft = next;
            dirty = true;
            adoptDepthPolicy(next);
            try {
                if (structural) {
                    restoreModel(data());
                    Reflect.call(
                            data(),
                            "setEditableAlign",
                            next.getBoolean("layout") || nativeRotationAvailable());
                    module.widgetEngine.refreshChecked(grid());
                    module.widgetEngine.reflow(grid());
                    legacyBinding.finalizeList(owner.get());
                } else if (scaleChanged || (!early && previous == null))
                    module.widgetEngine.refreshChecked(grid());
                recalculate();
                applyPolicy();
                applyEffects();
                if (structural
                        || previous == null
                        || previous.getInt("depth") != draft.getInt("depth")
                        || previous.getInt("depthLayouts") != draft.getInt("depthLayouts"))
                    module.widgetDepthChanged();
            } catch (Exception error) {
                draft = previous;
                dirty = previousDirty;
                adoptDepthPolicy(previous);
                applyPolicy();
                applyEffects();
                try {
                    if (!early || scaleChanged) module.widgetEngine.refreshChecked(grid());
                    recalculate();
                } catch (Exception rollback) {
                    error.addSuppressed(rollback);
                }
                throw error;
            }
            return;
        }
        Bundle previous = draft;
        boolean wasDirty = dirty;
        draft = next;
        dirty = true;
        adoptDepthPolicy(next);
        try {
            if (structural) {
                Object model = data();
                Reflect.call(
                        model,
                        "setEditableAlign",
                        draft.getBoolean("layout") || nativeRotationAvailable());
                module.widgetEngine.refreshChecked(grid());
                module.widgetEngine.reflow(grid());
                OneUi9WidgetEditor.refreshList(owner.get()); // Refresh native widget list after reflow.
            } else if (previous == null
                    || previous.getFloat("scale", 1) != draft.getFloat("scale", 1)) {
                module.widgetEngine.refreshChecked(grid());
            }
            recalculate();
            applyPolicy();
            applyEffects();
            if (structural
                    || previous == null
                    || previous.getInt("depth") != draft.getInt("depth")
                    || previous.getInt("depthLayouts") != draft.getInt("depthLayouts"))
                module.widgetDepthChanged();
        } catch (Exception e) {
            draft = previous;
            dirty = wasDirty;
            adoptDepthPolicy(previous);
            applyPolicy();
            try {
                module.widgetEngine.refresh(grid());
                recalculate();
                applyEffects();
            } catch (Exception rollback) {
                e.addSuppressed(rollback);
            }
            throw e;
        }
    }

    void previewScale(float zoom) throws ReflectiveOperationException {
        Object item = owner.get();
        if (item == null || draft == null) return;
        View view = previewRoot(item);
        if (view != null)
            scalePreview.show(
                    view, draft.getFloat("scale", 1), WidgetLayout.finite(zoom, 1, .5f, 2));
    }

    void cancelScalePreview() {
        scalePreview.clear();
    }

    void resetAdjustments() throws Exception {
        Bundle b = WidgetPreferences.defaults();
        if (legacy()) {
            update(b, legacyGridReady);
            return;
        }
        b.putBoolean("vertical", false);
        if (!module.widgetEngine.fits(grid(), b))
            throw new IllegalStateException(
                    "The selected widgets need more than the stock 4 × 1 grid.");
        update(b, true);
    }

    private void captureStore(Object repo, Object profile) {
        if (repo != null) storeRepo = new WeakReference<>(repo);
        if (profile != null) profileData = new WeakReference<>(profile);
    }

    void wipeWidgets(Context fallbackContext) throws Exception {
        Object preview = owner.get();
        if (preview == null) throw new IllegalStateException("Editor is not ready.");
        Context ctx = host.get() != null ? host.get() : fallbackContext;
        Object currentGrid = grid();
        Object widgetData = data();
        Object observableRepo = legacy() ? legacyBinding.repo(preview) : null;
        Bundle sourceDraft = draft != null ? draft : settings(ctx);
        WidgetWiper.wipe(
                ctx,
                preview,
                currentGrid,
                widgetData,
                observableRepo,
                storeRepo.get(),
                profileData.get());
        scalePreview.clear();
        layoutDrafts.clear();
        dirtyLayouts.clear();
        depthPolicies.clear();
        draft = WidgetWiper.wipeSavedPreferences(ctx, sourceDraft);
        dirty = true;
        if (currentGrid != null && (!legacy() || legacyGridReady || legacyScaleReady)) {
            module.widgetEngine.refreshChecked(currentGrid);
        }
        recalculate();
        applyPolicy();
        applyEffects();
        module.widgetDepthChanged();
    }

    private void recalculate() throws ReflectiveOperationException {
        if (legacy()) {
            if (owner.get() != null) legacyBinding.recalculate(owner.get());
            return;
        }
        Object item = owner.get();
        if (item != null) OneUi9WidgetEditor.recalculate(item);
    }

    void applyEffects() {
        Object item = owner.get();
        if (item == null || draft == null) return;
        try {
            if (legacy()) {
                View root = previewRoot(item);
                if (root != null) {
                    rotationGuide.update(root.getRootView());
                    WidgetDepthBlur.blur(root, draft.getBoolean("blurOff"));
                }
                if (depthAvailable() && root != null) {
                    DepthEffects.applyEditorWidgets(
                            root,
                            clock != null && clock.getBoolean("depthEnabled"),
                            clock == null ? null : clock.getByteArray("depthMask"));
                    GraphicalDepthClient.bind(root, clock != null ? clock : draft, WidgetPreferences.depth(draft, clock));
                }
                return;
            }
            Object view = OneUi9WidgetEditor.root(item);
            if (view instanceof View root) {
                // A later selection/layout pass can show the assist overlay again.
                rotationGuide.update(root.getRootView());
                DepthEffects.applyEditorWidgets(
                        root,
                        clock != null && clock.getBoolean("depthEnabled"),
                        clock == null ? null : clock.getByteArray("depthMask"));
                GraphicalDepthClient.bind(root, clock != null ? clock : draft, WidgetPreferences.depth(draft, clock));
            }
            Object inner = OneUi9WidgetEditor.inner(item);
            if (inner instanceof View root) WidgetDepthBlur.blur(root, draft.getBoolean("blurOff"));
        } catch (Exception e) {
            module.report("Widget editor effects unavailable", e);
        }
    }

    private boolean isMain(Object item) {
        if (legacy()) {
            try {
                return legacyBinding.main(item);
            } catch (ReflectiveOperationException error) {
                return false;
            }
        }
        try {
            return OneUi9WidgetEditor.isMain(item);
        } catch (Exception e) {
            return false;
        }
    }

    void install(ClassLoader loader) throws ReflectiveOperationException {
        try (HookTransaction hooks = new HookTransaction()) {
            Method rebuild = OneUi9WidgetEditor.toolbar(loader);
            hooks.add(
                    module.hook(rebuild)
                            .setId("dressroom-advanced.widgets-toolbar")
                            .intercept(
                                    chain -> {
                                        try {
                                            addMenu(chain.getThisObject(), rebuild.getDeclaringClass());
                                        } catch (Exception e) {
                                            module.report("Advanced toolbar item unavailable", e);
                                        }
                                        return chain.proceed();
                                    })::unhook);
            module.deoptimize(rebuild);
            Method getGrid = OneUi9WidgetEditor.getGrid(loader);
            hooks.add(
                    module.hook(getGrid)
                            .setId("dressroom-advanced.editor-widget-provider")
                            .intercept(
                                    chain -> {
                                        Object result = chain.proceed();
                                        if (result != null) {
                                            ClassLoader provider = result.getClass().getClassLoader();
                                            if (widgetProvider.get() != provider)
                                                widgetProvider = new WeakReference<>(provider);
                                            module.widgetEngine.install(provider);
                                        }
                                        return result;
                                    })::unhook);
            module.deoptimize(getGrid);
            Method create = OneUi9WidgetEditor.create(loader);
            hooks.add(
                    module.hook(create)
                            .setId("dressroom-advanced.widget-editor-binding")
                            .intercept(
                                    chain -> {
                                        Object item = chain.getThisObject();
                                        if (isMain(item)) {
                                            owner = new WeakReference<>(item);
                                            Context c = OneUi9WidgetEditor.context(item);
                                            host = new WeakReference<>(c);
                                            ui = new WeakReference<>(OneUi9WidgetEditor.ui(item));
                                            settings(c);
                                            restoreModel(OneUi9WidgetEditor.data(item));
                                        }
                                        boolean wasPreview = nativePreview.get();
                                        Object result;
                                        nativePreview.set(item == owner.get());
                                        try {
                                            result = chain.proceed();
                                        } finally {
                                            nativePreview.set(wasPreview);
                                        }
                                        if (item == owner.get()) {
                                            applyEffects();
                                            if (result instanceof View view) {
                                                WeakReference<Object> expected =
                                                        new WeakReference<>(item);
                                                previewLayoutWatch.bind(
                                                        view,
                                                        (v, l, t, r, b, ol, ot, or, ob) -> {
                                                            if (expected.get() == owner.get())
                                                                applyEffects();
                                                        });
                                            }
                                        }
                                        return result;
                                    })::unhook);
            module.deoptimize(create);
            Method restore = OneUi9WidgetEditor.restore(loader);
            hooks.add(
                    module.hook(restore)
                            .setId("dressroom-advanced.restore-widget-draft")
                            .intercept(
                                    chain -> {
                                        Object model = chain.proceed();
                                        if (model != null
                                                && (Boolean)
                                                        Reflect.call(
                                                                chain.getArg(1),
                                                                "isLockScreen")) {
                                            Context c =
                                                    (Context)
                                                            NativeContract.findField(
                                                                            chain.getThisObject()
                                                                                    .getClass(),
                                                                            "a",
                                                                            Context.class)
                                                                    .get(chain.getThisObject());
                                            settings(c);
                                            captureStore(chain.getThisObject(), chain.getArg(0));
                                            restoreModel(model);
                                        }
                                        return model;
                                    })::unhook);
            module.deoptimize(restore);
            installMetrics(loader, hooks);
            installPicker(loader, hooks);
            Class<?> alignType =
                    Class.forName(
                            "com.samsung.android.clockpack.plugins.briefwidget.WidgetAlignType",
                            false,
                            loader);
            try {
                Method trimmed = OneUi9WidgetEditor.rotationTrimmed(loader, alignType);
                hooks.add(
                        module.hook(trimmed)
                                .setId("dressroom-advanced.portrait-widget-arrangement")
                                .intercept(
                                        chain -> {
                                            if (owner.get() != null
                                                    && draft != null
                                                    && draft.getBoolean("layout")
                                                    && chain.getThisObject()
                                                            == OneUi9WidgetEditor
                                                                    .rotationTrimmedOwner(
                                                                            owner.get(), alignType))
                                                return Reflect.call(data(), "getWidgetAlignType");
                                            return chain.proceed();
                                        })::unhook);
                module.deoptimize(trimmed);
            } catch (ReflectiveOperationException missingTrimmedPolicy) {
                DressroomModule.note(
                        "Optional GetTrimmedWidgetAlignTypeUseCase unavailable; falling back to portraitPolicy",
                        missingTrimmedPolicy);
                Method portrait = OneUi9WidgetEditor.portraitPolicy(loader);
                hooks.add(
                        module.hook(portrait)
                                .setId("dressroom-advanced.widget-portrait-policy")
                                .intercept(
                                        chain ->
                                                nativePreview.get()
                                                                && draft != null
                                                                && draft.getBoolean("layout")
                                                        ? false
                                                        : chain.proceed())::unhook);
                module.deoptimize(portrait);
            }
            Method editable =
                    Class.forName(
                                    "com.samsung.android.lockscreen.editor.item.domain.entity.item.widget.WidgetData",
                                    false,
                                    loader)
                            .getDeclaredMethod("setEditableAlign", boolean.class);
            hooks.add(
                    module.hook(editable)
                            .setId("dressroom-advanced.widget-rotation-capability")
                            .intercept(
                                    chain -> {
                                        if (owner.get() != null
                                                && draft != null
                                                && draft.getBoolean("layout")
                                                && chain.getThisObject()
                                                        == OneUi9WidgetEditor.data(owner.get()))
                                            return chain.proceed(new Object[] {true});
                                        return chain.proceed();
                                    })::unhook);
            module.deoptimize(editable);
            Method lifecycle = OneUi9WidgetEditor.lifecycle(loader);
            hooks.add(
                    module.hook(lifecycle)
                            .setId("dressroom-advanced.widget-resume-scope")
                            .intercept(
                                    chain -> {
                                        boolean previous = nativeLifecycle.get();
                                        Object mode =
                                                OneUi9WidgetEditor.lifecycleMode(
                                                        chain.getThisObject());
                                        nativeLifecycle.set(
                                                (Boolean) Reflect.call(mode, "isLockScreen"));
                                        try {
                                            return chain.proceed();
                                        } finally {
                                            nativeLifecycle.set(previous);
                                        }
                                    })::unhook);
            module.deoptimize(lifecycle);
            Method providerAlign = OneUi9WidgetEditor.providerAlign(loader, alignType);
            hooks.add(
                    module.hook(providerAlign)
                            .setId("dressroom-advanced.widget-resume-arrangement")
                            .intercept(
                                    chain -> {
                                        if (nativeLifecycle.get()
                                                && owner.get() != null
                                                && draft != null
                                                && draft.getBoolean("layout"))
                                            return chain.proceed(
                                                    new Object[] {
                                                        Reflect.call(data(), "getWidgetAlignType")
                                                    });
                                        return chain.proceed();
                                    })::unhook);
            module.deoptimize(providerAlign);
            Method rotate = OneUi9WidgetEditor.rotate(loader, alignType);
            hooks.add(
                    module.hook(rotate)
                            .setId("dressroom-advanced.native-widget-rotation")
                            .intercept(
                                    chain -> {
                                        if (owner.get() == null
                                                || draft == null
                                                || !draft.getBoolean("layout")
                                                || chain.getThisObject()
                                                        != OneUi9WidgetEditor.alignUpdater(
                                                                owner.get(), alignType))
                                            return chain.proceed();
                                        Object model = data();
                                        if ((Boolean) Reflect.call(model, "getWidgetAlignChanging"))
                                            return chain.proceed();
                                        boolean target =
                                                (Boolean) Reflect.call(chain.getArg(0), "isVertical");
                                        if (target == vertical()) return chain.proceed();
                                        Bundle previous = draft;
                                        boolean wasDirty = dirty;
                                        Bundle next = new Bundle(draft);
                                        orient(next, target);
                                        if (!WidgetLayout.fits(
                                                        next.getInt("columns"),
                                                        next.getInt("rows"),
                                                        new int[0][])
                                                || !module.widgetEngine.fits(grid(), next)) {
                                            android.widget.Toast.makeText(
                                                            context(),
                                                            ModuleStrings.getOrFallback(
                                                                    context(),
                                                                    R.string.widget_grid_too_small_toast,
                                                                    "These widgets need a larger grid for this arrangement."),
                                                            android.widget.Toast.LENGTH_LONG)
                                                    .show();
                                            return false;
                                        }
                                        draft = WidgetPreferences.clean(next);
                                        dirty = true;
                                        try {
                                            Object result = chain.proceed();
                                            if (!Boolean.TRUE.equals(result)) {
                                                draft = previous;
                                                dirty = wasDirty;
                                            } else queueClockDepthRefresh();
                                            return result;
                                        } catch (Throwable error) {
                                            draft = previous;
                                            dirty = wasDirty;
                                            throw error;
                                        }
                                    })::unhook);
            module.deoptimize(rotate);
            module.commitEditorHooks(hooks);
        }
    }

    void installLegacy(ClassLoader loader) throws ReflectiveOperationException {
        WidgetEditorBinding nativeWidgets = new WidgetEditorBinding(loader);
        Class<?> widgetData =
                Class.forName(
                        "com.samsung.android.lockscreen.editor.item.domain.entity.item.widget.WidgetData",
                        false,
                        loader);
        Method feedback = WidgetEditorBinding.clockFeedback(loader, widgetData);
        legacyBinding = nativeWidgets;
        try (HookTransaction hooks = new HookTransaction()) {
            var menu =
                    module.hook(nativeWidgets.toolbar)
                            .setId("dressroom-advanced.85-widget-menu")
                            .intercept(
                                    chain -> {
                                        try {
                                            Object toolbar = chain.getThisObject();
                                            if (nativeWidgets.earlyToolbarView != null
                                                    && nativeWidgets.earlyToolbarView.get(toolbar)
                                                            instanceof View view)
                                                nativeToolbar = new WeakReference<>(view);
                                            addMenu(toolbar,
                                                    nativeWidgets.toolbar.getDeclaringClass());
                                        } catch (Exception error) {
                                            module.report("8.5 Advanced menu unavailable", error);
                                        }
                                        return chain.proceed();
                                    });
            hooks.add(menu::unhook);
            module.deoptimize(nativeWidgets.toolbar);
            var provider =
                    module.hook(nativeWidgets.getGrid)
                            .setId("dressroom-advanced.85-widget-provider")
                            .intercept(
                                    chain -> {
                                        Object result = chain.proceed();
                                        if (result != null)
                                            try {
                                                ClassLoader providerLoader = result.getClass().getClassLoader();
                                                if (widgetProvider.get() != providerLoader)
                                                    widgetProvider = new WeakReference<>(providerLoader);
                                                boolean capacity = false;
                                                if (nativeWidgets.earlyPanel != null) {
                                                    capacity = module.widgetEngine.installEarlyCapacity(providerLoader);
                                                    if (!legacyScaleReady)
                                                        WidgetDepthBlur.install(module, providerLoader, true);
                                                } else capacity = module.widgetEngine.installLegacyCapacity(providerLoader);
                                                legacyGridReady = legacyLayoutReady && capacity;
                                                legacyScaleReady = true;
                                                if (legacyGridReady
                                                        && owner.get() != null
                                                        && draft != null) restoreModel(data());
                                            } catch (Exception | LinkageError error) {
                                                module.report(
                                                        "Legacy widget sizing unavailable", error);
                                            }
                                        return result;
                                    });
            hooks.add(provider::unhook);
            module.deoptimize(nativeWidgets.getGrid);
            var preview =
                    module.hook(nativeWidgets.create)
                            .setId("dressroom-advanced.85-widget-preview")
                            .intercept(
                                    chain -> {
                                        Object item = chain.getThisObject();
                                        if (isMain(item)) {
                                            try {
                                                Context context = WidgetEditorBinding.previewContext(item);
                                                Object panel = nativeWidgets.panel(item);
                                                owner = new WeakReference<>(item);
                                                host = new WeakReference<>(context);
                                                ui = new WeakReference<>(panel);
                                                settings(context);
                                                if (legacyGridReady) restoreModel(data());
                                            } catch (ReflectiveOperationException | RuntimeException error) {
                                                module.report("Legacy widget preview unavailable", error);
                                            }
                                        }
                                        Object result = chain.proceed();
                                        if (item == owner.get() && result instanceof View root) {
                                            long generation = module.generation();
                                            WeakReference<Object> expected =
                                                    new WeakReference<>(item);
                                            root.post(
                                                    () -> {
                                                        if (expected.get() != owner.get()
                                                                || module.generation() != generation
                                                                || !root.isAttachedToWindow())
                                                            return;
                                                        try {
                                                            if (legacyScaleReady && (nativeWidgets.earlyPanel == null
                                                                    || (draft != null && (draft.getFloat("scale", 1f) != 1f
                                                                            || (legacyGridReady && draft.getBoolean("layout"))))))
                                                                module.widgetEngine.refreshChecked(grid());
                                                            if (legacyGridReady
                                                                    && draft != null
                                                                    && draft.getBoolean("layout")
                                                                    && module.widgetEngine
                                                                            .repairPositions(
                                                                                    grid()))
                                                                legacyBinding.finalizeList(
                                                                        owner.get());
                                                            recalculate();
                                                            applyEffects();
                                                        } catch (Exception error) {
                                                            module.report(
                                                                    "Saved widget sizing"
                                                                            + " unavailable",
                                                                    error);
                                                        }
                                                    });
                                        }
                                        return result;
                                    });
            hooks.add(preview::unhook);
            module.deoptimize(nativeWidgets.create);
            var metrics =
                    module.hook(nativeWidgets.metrics)
                            .setId("dressroom-advanced.85-widget-metrics")
                            .intercept(
                                    chain -> {
                                        boolean syncDisableHeight = false;
                                        if (Boolean.TRUE.equals(
                                                Reflect.call(chain.getArg(10), "isLockScreen"))) {
                                            syncDisableHeight =
                                                    updateDeviceCapabilities(chain.getArg(8));
                                        }
                                        Object result = chain.proceed();
                                        if (owner.get() != null
                                                && draft != null
                                                && (draft.getFloat("scale", 1) != 1
                                                        || draft.getBoolean("layout"))
                                                && Boolean.TRUE.equals(
                                                        Reflect.call(
                                                                chain.getArg(10),
                                                                "isLockScreen"))) {
                                            Object manager =
                                                    WidgetEditorBinding.widgetSizeManager(
                                                            chain.getThisObject(), loader);
                                            WidgetEditorBinding.metrics(
                                                    chain.getArg(1),
                                                    chain.getArg(0),
                                                    manager,
                                                    syncDisableHeight);
                                        }
                                        return result;
                                    });
            hooks.add(metrics::unhook);
            module.deoptimize(nativeWidgets.metrics);
            var position =
                    module.hook(nativeWidgets.position)
                            .setId("dressroom-advanced.85-widget-placement")
                            .intercept(
                                    chain -> {
                                        Object result = chain.proceed();
                                        boolean resized =
                                                draft != null
                                                        && ((legacyGridReady
                                                                        && draft.getBoolean(
                                                                                "layout"))
                                                                || (legacyScaleReady
                                                                        && draft.getFloat(
                                                                                        "scale", 1f)
                                                                                != 1f));
                                        if (owner.get() == null
                                                || draft == null
                                                || (!resized && draft.getInt("anchor") == 0)
                                                || !Boolean.TRUE.equals(
                                                        Reflect.call(
                                                                chain.getArg(3), "isLockScreen")))
                                            return result;
                                        placeLegacy(
                                                chain.getArg(0), chain.getArg(1), chain.getArg(5));
                                        return result;
                                    });
            hooks.add(position::unhook);
            module.deoptimize(nativeWidgets.position);
            var align =
                    module.hook(feedback)
                            .setId("dressroom-advanced.85-widget-feedback")
                            .intercept(
                                    chain -> {
                                        if (owner.get() != null
                                                && draft != null
                                                && draft.getInt("anchor") != 0
                                                && legacyBinding.isClockFeedback(
                                                        owner.get(),
                                                        chain.getThisObject(),
                                                        feedback)) return null;
                                        return chain.proceed();
                                    });
            hooks.add(align::unhook);
            module.deoptimize(feedback);
            try (HookTransaction structural = new HookTransaction()) {
                installLegacyLayout(loader, nativeWidgets.create.getDeclaringClass(), structural,
                        nativeWidgets.earlyPanel != null);
                structural.commitTo(hooks);
            } catch (ReflectiveOperationException error) {
                legacyGridReady = false;
                module.report("Legacy custom widget layout unavailable", error);
            }
            var direct = installDirectDragBinding(loader);
            hooks.add(direct::unhook);
            var drag = installDrag(loader);
            hooks.add(drag::unhook);
            hooks.commit();
        } catch (RuntimeException | LinkageError error) {
            legacyBinding = null;
            throw error;
        }
    }

    private void queueClockDepthRefresh() {
        Object current = owner.get();
        if (current == null) return;
        try {
            Object root = previewRoot(current);
            long generation = module.generation();
            if (root instanceof View view)
                view.postOnAnimation(
                        () -> {
                            if (generation == module.generation() && owner.get() == current)
                                module.widgetDepthChanged();
                        });
        } catch (ReflectiveOperationException error) {
            module.report("Widget rotation depth refresh unavailable", error);
        }
    }

    private void installLegacyLayout(ClassLoader loader, Class<?> preview,
            HookTransaction hooks, boolean early)
            throws ReflectiveOperationException {
        legacyLayout = new OneUi85WidgetLayout(loader, preview, early);
        var dimensions =
                module.hook(legacyLayout.gridMetrics)
                        .setId("dressroom-advanced.85-grid-dimensions")
                        .intercept(
                                chain -> {
                                    Object result = chain.proceed();
                                    if (legacyGridReady
                                            && owner.get() != null
                                            && draft != null
                                            && draft.getBoolean("layout")
                                            && chain.getArg(0)
                                                    == Reflect.call(data(), "getWidgetGridData")) {
                                        boolean vertical =
                                                Boolean.TRUE.equals(
                                                        Reflect.call(
                                                                chain.getArg(1), "isVertical"));
                                        int[] size =
                                                WidgetLayout.dimensions(
                                                        draft.getInt("columns"),
                                                        draft.getInt("rows"),
                                                        draft.getBoolean("vertical"),
                                                        vertical);
                                        // The provider already reports oriented dimensions. Native
                                        // 8.5 transposes
                                        // them again when editable rotation is enabled.
                                        Reflect.call(chain.getArg(0), "setCol", size[0]);
                                        Reflect.call(chain.getArg(0), "setRow", size[1]);
                                    }
                                    return result;
                                });
        hooks.add(dimensions::unhook);
        module.deoptimize(legacyLayout.gridMetrics);
        var restored =
                module.hook(legacyLayout.restore)
                        .setId("dressroom-advanced.85-grid-restore")
                        .intercept(
                                chain -> {
                                    Object model = chain.proceed();
                                    if (model != null
                                            && Boolean.TRUE.equals(
                                                    Reflect.call(
                                                            chain.getArg(1), "isLockScreen"))) {
                                        Context context =
                                                (Context)
                                                        NativeContract.findField(
                                                                        chain.getThisObject()
                                                                                .getClass(),
                                                                        "a",
                                                                        Context.class)
                                                                .get(chain.getThisObject());
                                        settings(context);
                                        captureStore(chain.getThisObject(), chain.getArg(0));
                                        if (legacyGridReady) restoreModel(model);
                                    }
                                    return model;
                                });
        hooks.add(restored::unhook);
        module.deoptimize(legacyLayout.restore);
        Method editable = legacyLayout.editable;
        var editHook =
                module.hook(editable)
                        .setId("dressroom-advanced.85-grid-editable")
                        .intercept(
                                chain ->
                                        legacyGridReady
                                                        && owner.get() != null
                                                        && draft != null
                                                        && draft.getBoolean("layout")
                                                        && chain.getThisObject() == data()
                                                ? true
                                                : chain.proceed());
        hooks.add(editHook::unhook);
        module.deoptimize(editable);
        Method alignValue = legacyLayout.alignValue;
        if (alignValue != null) {
            var alignHook =
                module.hook(alignValue)
                        .setId("dressroom-advanced.85-grid-clock-align")
                        .intercept(
                                chain ->
                                        legacyGridReady
                                                        && owner.get() != null
                                                        && draft != null
                                                        && draft.getBoolean("layout")
                                                ? Reflect.call(
                                                        chain.getThisObject(), "getWidgetAlignType")
                                                : chain.proceed());
            hooks.add(alignHook::unhook);
            module.deoptimize(alignValue);
        }
        installLegacyPicker(hooks);
        if (early) {
            try {
                installEarlyCatalog(preview, hooks);
            } catch (ReflectiveOperationException | RuntimeException error) {
                module.report("Optional 8.0 widget catalog refresh unavailable", error);
            }
        }
        var rotated =
                module.hook(legacyLayout.rotate)
                        .setId("dressroom-advanced.85-grid-rotate")
                        .intercept(
                                chain -> {
                                    if (!legacyGridReady
                                            || owner.get() == null
                                            || draft == null
                                            || !draft.getBoolean("layout")
                                            || chain.getThisObject()
                                                    != legacyLayout.rotation(owner.get()))
                                        return chain.proceed();
                                    if (Boolean.TRUE.equals(
                                            Reflect.call(data(), "getWidgetAlignChanging")))
                                        return chain.proceed();
                                    boolean target =
                                            Boolean.TRUE.equals(
                                                    Reflect.call(chain.getArg(0), "isVertical"));
                                    if (target == vertical()) return chain.proceed();
                                    Bundle previous = draft;
                                    boolean wasDirty = dirty;
                                    Bundle next = new Bundle(draft);
                                    orient(next, target);
                                    if (!WidgetLayout.fits(
                                                    next.getInt("columns"),
                                                    next.getInt("rows"),
                                                    new int[0][])
                                            || !module.widgetEngine.fits(grid(), next)) {
                                        android.widget.Toast.makeText(
                                                        context(),
                                                        ModuleStrings.getOrFallback(
                                                                context(),
                                                                R.string.widget_grid_too_small_toast,
                                                                "These widgets need a larger grid for this arrangement."),
                                                        android.widget.Toast.LENGTH_LONG)
                                                .show();
                                        return false;
                                    }
                                    draft = WidgetPreferences.clean(next);
                                    dirty = true;
                                    try {
                                        Object result = chain.proceed();
                                        if (!Boolean.TRUE.equals(result)) {
                                            draft = previous;
                                            dirty = wasDirty;
                                        } else queueClockDepthRefresh();
                                        return result;
                                    } catch (Throwable error) {
                                        draft = previous;
                                        dirty = wasDirty;
                                        throw error;
                                    }
                                });
        hooks.add(rotated::unhook);
        module.deoptimize(legacyLayout.rotate);
        legacyLayoutReady = true;
    }

    private boolean largeWidgetGrid() {
        return draft != null && draft.getBoolean("layout") && draft.getInt("rows") >= 2;
    }

    boolean internalAodWidgetsAvailable() {
        if (!internalPickerReady) return false;
        try {
            // Ask the current preview, even if a different provider was loaded earlier.
            Object current = grid();
            return current != null
                    && InternalAodWidgets.catalogAvailable(current.getClass().getClassLoader());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    private boolean internalAodWidgetsEnabled() {
        Context c = host.get();
        return c != null && internalPickerReady
                && InternalAodWidgets.catalogAvailable(widgetProvider.get())
                && extras().internalWidgetsEnabled(c);
    }

    private boolean allLockscreenWidgetsEnabled() {
        Context c = host.get();
        return c != null && RuntimeExtras.enabled(c, AllLockscreenWidgets.KEY);
    }

    private void installEarlyCatalog(Class<?> preview, HookTransaction hooks)
            throws ReflectiveOperationException {
        OneUi80WidgetPanel.Catalog catalog = OneUi80WidgetPanel.catalog(preview);
        var pickerStates = new java.util.WeakHashMap<Object, Integer>();
        hooks.add(module.hook(catalog.open())
                .setId("dressroom-advanced.80-widget-catalog-refresh")
                .intercept(chain -> {
                    Object item = chain.getThisObject();
                    if (item != owner.get() || !legacyGridReady) return chain.proceed();
                    int state =
                            (largeWidgetGrid() ? 1 : 0)
                                    | (internalAodWidgetsEnabled() ? 2 : 0)
                                    | (allLockscreenWidgetsEnabled() ? 4 : 0);
                    Integer previous = pickerStates.get(item);
                    if (previous == null || previous != state)
                        catalog.loaded().setBoolean(item, false);
                    Object result = chain.proceed();
                    pickerStates.put(item, state);
                    return result;
                })::unhook);
        module.deoptimize(catalog.open());
    }

    private void installLegacyPicker(HookTransaction hooks)
            throws ReflectiveOperationException {
        installPickerInternalHooks(
                legacyLayout.tablet.getDeclaringClass().getClassLoader(),
                legacyLayout.tablet,
                legacyLayout.picker,
                "dressroom-advanced.85-grid-picker",
                hooks);
    }

    private void placeLegacy(Object model, Object assist, Object screen)
            throws ReflectiveOperationException {
        Rect clockRect = (Rect) Reflect.call(assist, "getClockPositionRect");
        float width = ((Number) Reflect.call(model, "getWidth")).floatValue();
        float height = ((Number) Reflect.call(model, "getHeight")).floatValue();
        boolean resized =
                (legacyGridReady && draft.getBoolean("layout"))
                        || (legacyScaleReady && draft.getFloat("scale", 1f) != 1f);
        if (resized) {
            Object size = Reflect.call(model, "getWidgetSizeData");
            width = ((Number) Reflect.call(size, "getContainerWidth")).floatValue();
            boolean enabled = Boolean.TRUE.equals(Reflect.call(model, "getEnable"));
            height =
                    ((Number)
                                    Reflect.call(
                                            size,
                                            enabled ? "getContainerHeight" : "getDisableHeight"))
                            .floatValue();
            Reflect.call(model, "setWidth", Math.round(width));
            Reflect.call(model, "setHeight", Math.round(height));
        }
        float sw = ((Number) Reflect.call(screen, "getWidth")).floatValue();
        float sh = ((Number) Reflect.call(screen, "getHeight")).floatValue();
        if (draft.getInt("anchor") == 0) {
            int x = ((Number) Reflect.call(model, "getX")).intValue();
            int y = ((Number) Reflect.call(model, "getY")).intValue();
            x = Math.max(0, Math.min(Math.max(0, Math.round(sw - width)), x));
            y = Math.max(0, Math.min(Math.max(0, Math.round(sh - height)), y));
            Reflect.call(model, "setX", x);
            Reflect.call(model, "setY", y);
            Reflect.call(
                    model,
                    "setWidgetPositionRect",
                    new Rect(x, y, x + Math.round(width), y + Math.round(height)));
            return;
        }
        Context context = host.get();
        if (context == null) return;
        float density =
                context.getResources().getDisplayMetrics().density
                        * sw
                        / context.getResources().getDisplayMetrics().widthPixels;
        float[] point =
                WidgetLayout.place(
                        draft.getInt("anchor"),
                        clockRect.left,
                        clockRect.top,
                        clockRect.right,
                        clockRect.bottom,
                        width,
                        height,
                        sw,
                        sh,
                        draft.getFloat("gap", 8) * density,
                        draft.getFloat("freeX", .5f),
                        draft.getFloat("freeY", .4f),
                        draft.getFloat("dockOffset") * density);
        int x = Math.round(point[0]), y = Math.round(point[1]);
        Reflect.call(model, "setX", x);
        Reflect.call(model, "setY", y);
        Reflect.call(
                model,
                "setWidgetPositionRect",
                new Rect(x, y, x + Math.round(width), y + Math.round(height)));
    }

    private void restoreModel(Object model) throws ReflectiveOperationException {
        if (draft == null) return;
        boolean vertical =
                (Boolean) Reflect.call(Reflect.call(model, "getWidgetAlignType"), "isVertical");
        int[] dimensions =
                WidgetLayout.dimensions(
                        draft.getInt("columns"),
                        draft.getInt("rows"),
                        draft.getBoolean("vertical"),
                        vertical);
        draft.putBoolean("vertical", vertical);
        draft.putInt("columns", dimensions[0]);
        draft.putInt("rows", dimensions[1]);
        if (!draft.getBoolean("layout")) return;
        Reflect.call(model, "setEditableAlign", true);
        Object grid = Reflect.call(model, "getWidgetGridData");
        Reflect.call(grid, "setCol", draft.getInt("columns"));
        Reflect.call(grid, "setRow", draft.getInt("rows"));
    }

    private void installMetrics(ClassLoader loader, HookTransaction hooks)
            throws ReflectiveOperationException {
        try {
            Method guide = OneUi9WidgetEditor.guide(loader);
            hooks.add(
                    module.hook(guide)
                            .setId("dressroom-advanced.hide-widget-rotation-guide")
                            .intercept(
                                    chain -> {
                                        Object result = chain.proceed();
                                        View guideRoot = (View) Reflect.call(chain.getThisObject(), "getRoot");
                                        if (guideRoot.isAttachedToWindow())
                                            rotationGuide.update(guideRoot.getRootView());
                                        return result;
                                    })::unhook);
            module.deoptimize(guide);
        } catch (ReflectiveOperationException missingGuide) {
            module.report("Optional widget rotation guide unavailable", missingGuide);
        }
        hooks.add(installDrag(loader)::unhook);
        hooks.add(installDirectDragBinding(loader)::unhook);
        Class<?> gridType =
                Class.forName(
                        "com.samsung.android.lockscreen.editor.item.domain.entity.item.widget.WidgetGridData",
                        false,
                        loader);
        Class<?> alignType =
                Class.forName(
                        "com.samsung.android.clockpack.plugins.briefwidget.WidgetAlignType",
                        false,
                        loader);
        Class<?> sizeType =
                Class.forName(
                        "com.samsung.android.lockscreen.editor.item.domain.entity.item.widget.WidgetSizeData",
                        false,
                        loader);
        Class<?> widgetDataType =
                Class.forName(
                        "com.samsung.android.lockscreen.editor.item.domain.entity.item.widget.WidgetData",
                        false,
                        loader);
        Class<?> widgetAssistType =
                Class.forName(
                        "com.samsung.android.lockscreen.editor.item.domain.entity.item.widget.WidgetAssistData",
                        false,
                        loader);
        Method gridMetrics = OneUi9WidgetEditor.gridMetrics(loader, gridType, alignType);
        hooks.add(
                module.hook(gridMetrics)
                        .setId("dressroom-advanced.widget-editor-grid-metrics")
                        .intercept(
                                chain -> {
                                    Object result = chain.proceed();
                                    if (draft != null && draft.getBoolean("layout")) {
                                        boolean vertical =
                                                (Boolean)
                                                        Reflect.call(
                                                                chain.getArg(1), "isVertical");
                                        int[] dimensions =
                                                WidgetLayout.dimensions(
                                                        draft.getInt("columns"),
                                                        draft.getInt("rows"),
                                                        draft.getBoolean("vertical"),
                                                        vertical);
                                        Reflect.call(chain.getArg(0), "setCol", dimensions[0]);
                                        Reflect.call(chain.getArg(0), "setRow", dimensions[1]);
                                    }
                                    return result;
                                })::unhook);
        module.deoptimize(gridMetrics);
        Method cellMetrics = OneUi9WidgetEditor.cellMetrics(loader, gridType, sizeType);
        hooks.add(
                module.hook(cellMetrics)
                        .setId("dressroom-advanced.widget-editor-cell-metrics")
                        .intercept(
                                chain -> {
                                    boolean lockScreen =
                                            Boolean.TRUE.equals(
                                                    Reflect.call(
                                                            chain.getArg(7), "isLockScreen"));
                                    boolean syncDisableHeight =
                                            lockScreen
                                                    && updateDeviceCapabilities(
                                                            findDeviceTypeArg(chain.getArgs()));
                                    Object result = chain.proceed();
                                    if (draft != null
                                            && (draft.getBoolean("layout")
                                                    || draft.getFloat("scale", 1) != 1)
                                            && lockScreen) {
                                        Object manager =
                                                WidgetEditorBinding.widgetSizeManager(
                                                        chain.getThisObject(), loader);
                                        WidgetEditorBinding.metrics(
                                                chain.getArg(1),
                                                chain.getArg(0),
                                                manager,
                                                syncDisableHeight);
                                    }
                                    return result;
                                })::unhook);
        module.deoptimize(cellMetrics);
        Method placement = OneUi9WidgetEditor.placement(loader, widgetDataType, widgetAssistType);
        hooks.add(
                module.hook(placement)
                        .setId("dressroom-advanced.widget-editor-placement")
                        .intercept(
                                chain -> {
                                    Object result = chain.proceed();
                                    if (draft == null
                                            || !(Boolean)
                                                    Reflect.call(chain.getArg(3), "isLockScreen"))
                                        return result;
                                    boolean custom = draft.getBoolean("layout");
                                    boolean resized =
                                            custom || draft.getFloat("scale", 1f) != 1f;
                                    int anchor = draft.getInt("anchor");
                                    if (!resized && anchor == 0) return result;
                                    Object model = chain.getArg(0),
                                            assist = chain.getArg(1),
                                            screen = chain.getArg(5);
                                    Rect clockRect =
                                            (Rect) Reflect.call(assist, "getClockPositionRect");
                                    float width =
                                                    ((Number) Reflect.call(model, "getWidth"))
                                                            .floatValue(),
                                            height =
                                                    ((Number) Reflect.call(model, "getHeight"))
                                                            .floatValue();
                                    if (resized) {
                                        Object size = Reflect.call(model, "getWidgetSizeData");
                                        width =
                                                ((Number) Reflect.call(size, "getContainerWidth"))
                                                        .floatValue();
                                        boolean enabled =
                                                Boolean.TRUE.equals(
                                                        Reflect.call(model, "getEnable"));
                                        height =
                                                ((Number)
                                                                Reflect.call(
                                                                        size,
                                                                        enabled
                                                                                ? "getContainerHeight"
                                                                                : "getDisableHeight"))
                                                        .floatValue();
                                        Reflect.call(model, "setWidth", Math.round(width));
                                        Reflect.call(model, "setHeight", Math.round(height));
                                    }
                                    if (anchor == 0) {
                                        int x = ((Number) Reflect.call(model, "getX")).intValue(),
                                                y =
                                                        ((Number) Reflect.call(model, "getY"))
                                                                .intValue();
                                        float sw =
                                                ((Number) Reflect.call(screen, "getWidth"))
                                                        .floatValue();
                                        float sh =
                                                ((Number) Reflect.call(screen, "getHeight"))
                                                        .floatValue();
                                        x =
                                                Math.max(
                                                        0,
                                                        Math.min(
                                                                Math.max(0, Math.round(sw - width)),
                                                                x));
                                        y =
                                                Math.max(
                                                        0,
                                                        Math.min(
                                                                Math.max(
                                                                        0, Math.round(sh - height)),
                                                                y));
                                        Reflect.call(model, "setX", x);
                                        Reflect.call(model, "setY", y);
                                        Reflect.call(
                                                model,
                                                "setWidgetPositionRect",
                                                new Rect(
                                                        x,
                                                        y,
                                                        x + Math.round(width),
                                                        y + Math.round(height)));
                                        return result;
                                    }
                                    float sw =
                                                    ((Number) Reflect.call(screen, "getWidth"))
                                                            .floatValue(),
                                            sh =
                                                    ((Number) Reflect.call(screen, "getHeight"))
                                                            .floatValue();
                                    Context c =
                                            (Context)
                                                    NativeContract.findField(
                                                                    chain.getThisObject()
                                                                            .getClass(),
                                                                    "a",
                                                                    Context.class)
                                                            .get(chain.getThisObject());
                                    float density =
                                            c.getResources().getDisplayMetrics().density
                                                    * sw
                                                    / c.getResources()
                                                            .getDisplayMetrics()
                                                            .widthPixels;
                                    float[] position =
                                            WidgetLayout.place(
                                                    anchor,
                                                    clockRect.left,
                                                    clockRect.top,
                                                    clockRect.right,
                                                    clockRect.bottom,
                                                    width,
                                                    height,
                                                    sw,
                                                    sh,
                                                    draft.getFloat("gap", 8) * density,
                                                    draft.getFloat("freeX"),
                                                    draft.getFloat("freeY"),
                                                    draft.getFloat("dockOffset") * density);
                                    int x = Math.round(position[0]), y = Math.round(position[1]);
                                    Reflect.call(model, "setX", x);
                                    Reflect.call(model, "setY", y);
                                    Reflect.call(
                                            model,
                                            "setWidgetPositionRect",
                                            new Rect(
                                                    x,
                                                    y,
                                                    x + Math.round(width),
                                                    y + Math.round(height)));
                                    return result;
                                })::unhook);
        module.deoptimize(placement);
        Method alignFeedback = OneUi9WidgetEditor.alignFeedback(loader, widgetDataType);
        hooks.add(
                module.hook(alignFeedback)
                        .setId("dressroom-advanced.widget-clock-feedback")
                        .intercept(
                                chain -> {
                                    if (draft != null && draft.getInt("anchor") != 0) return null;
                                    return chain.proceed();
                                })::unhook);
        module.deoptimize(alignFeedback);
    }

    private io.github.libxposed.api.XposedInterface.HookHandle installDrag(ClassLoader loader)
            throws ReflectiveOperationException {
        Method touch =
                Class.forName(
                                "com.samsung.android.app.dressroom.presentation.preview.activity.EditMainActivity",
                                false,
                                loader)
                        .getDeclaredMethod("dispatchTouchEvent", android.view.MotionEvent.class);
        Class<?> bindingType = Class.forName("androidx.databinding.ViewDataBinding", false, loader);
        pendingBinding = bindingType.getDeclaredMethod("getBinding", View.class);
        pendingBinding.setAccessible(true);
        var handle =
                module.hook(touch)
                        .setId("dressroom-advanced.drag-widget-group")
                        .intercept(
                                chain -> {
                                    android.view.MotionEvent event =
                                            (android.view.MotionEvent) chain.getArg(0);
                                    int action = event.getActionMasked();
                                    boolean down = action == android.view.MotionEvent.ACTION_DOWN;
                                    boolean up = action == android.view.MotionEvent.ACTION_UP;
                                    boolean cancel = action == android.view.MotionEvent.ACTION_CANCEL;
                                    if (down) drainDrag = false;
                                    if (drainDrag) {
                                        if (up || cancel) drainDrag = false;
                                        return true;
                                    }
                                    Object controller = owner.get();
                                    Object preview = previewRoot(controller);
                                    if (dragStart != null && (preview == null || dragRoot.get() != preview)) {
                                        finishDrag(!down && !up && !cancel);
                                        if (!down) return true;
                                    }
                                    if (!(preview instanceof View root) || !root.isShown()) {
                                        if (dragStart == null) return chain.proceed();
                                        cancelDrag(!up && !cancel && !down);
                                        return down ? chain.proceed() : true;
                                    }
                                    if (dragStart == null
                                            && (draft == null || draft.getInt("anchor") == 0))
                                        return chain.proceed();
                                    if (down) {
                                        if (dragStart != null) cancelDrag(false);
                                        Rect bounds = new Rect();
                                        if (!root.getGlobalVisibleRect(bounds)
                                                || !bounds.contains(
                                                        Math.round(event.getRawX()),
                                                        Math.round(event.getRawY())))
                                            return chain.proceed();
                                        Object model = data();
                                        dragModelX =
                                                ((Number) Reflect.call(model, "getX"))
                                                        .floatValue();
                                        dragModelY =
                                                ((Number) Reflect.call(model, "getY"))
                                                        .floatValue();
                                        dragStart = new Bundle(settings(root.getContext()));
                                        dragDown = android.view.MotionEvent.obtain(event);
                                        dragRoot = new WeakReference<>(root);
                                        dragWasDirty = dirty;
                                        dragX = event.getRawX();
                                        dragY = event.getRawY();
                                        return true;
                                    }
                                    if (dragStart == null) return chain.proceed();
                                    if (cancel || action == android.view.MotionEvent.ACTION_POINTER_DOWN
                                            || action == android.view.MotionEvent.ACTION_POINTER_UP) {
                                        cancelDrag(!cancel);
                                        return true;
                                    }
                                    if (action == android.view.MotionEvent.ACTION_MOVE
                                            && !dragging
                                            && Math.hypot(
                                                            event.getRawX() - dragX,
                                                            event.getRawY() - dragY)
                                                    > android.view.ViewConfiguration.get(
                                                                    root.getContext())
                                                            .getScaledTouchSlop()) {
                                        dragging = true;
                                        lastDrag = 0;
                                    }
                                    if (!dragging) {
                                        if (up) {
                                            try {
                                                if (dragDown != null) {
                                                    chain.proceed(new Object[] {dragDown});
                                                    return chain.proceed();
                                                }
                                            } finally {
                                                finishDrag(false);
                                            }
                                        }
                                        return true;
                                    }
                                    try {
                                        if (action == android.view.MotionEvent.ACTION_MOVE || up) {
                                            if (up
                                                    || event.getEventTime() - lastDrag >= 16) {
                                                lastDrag = event.getEventTime();
                                                moveGroup(
                                                        event.getRawX() - dragX,
                                                        event.getRawY() - dragY);
                                            }
                                        }
                                    } catch (Exception e) {
                                        module.report("Widget dragging failed", e);
                                    }
                                    if (up) finishDrag(false);
                                    return true;
                                });
        module.deoptimize(touch);
        return handle;
    }

    private void cancelDrag(boolean drain) {
        try {
            if (dragging) {
                update(new Bundle(dragStart), false);
                dirty = dragWasDirty;
            }
        } catch (Exception error) {
            module.report("Could not restore the widget position after cancelling drag", error);
        } finally {
            finishDrag(drain);
        }
    }

    private void finishDrag(boolean drain) {
        dragStart = null;
        dragRoot.clear();
        dragging = false;
        drainDrag = drain;
        if (dragDown != null) {
            dragDown.recycle();
            dragDown = null;
        }
    }

    private io.github.libxposed.api.XposedInterface.HookHandle installDirectDragBinding(
            ClassLoader loader) throws ReflectiveOperationException {
        Method position = legacy()
                ? NativeContract.findStaticMethod(
                        OneUi85WidgetEditor.adapter(loader),
                        OneUi85WidgetEditor.ADAPTER_METHOD,
                        void.class,
                        View.class,
                        int.class,
                        int.class,
                        float.class,
                        int.class,
                        int.class,
                        boolean.class)
                : OneUi9WidgetEditor.resizeAnimation(loader);
        var handle =
                module.hook(position)
                        .setId("dressroom-advanced.widget-drag-immediate-binding")
                        .intercept(
                                chain -> {
                                    if (dragging
                                            && owner.get() != null
                                            && chain.getArg(0) == previewRoot(owner.get())) {
                                        Object[] args = new Object[7];
                                        for (int i = 0; i < args.length; i++)
                                            args[i] = chain.getArg(i);
                                        args[6] = true;
                                        return chain.proceed(args);
                                    }
                                    return chain.proceed();
                                });
        module.deoptimize(position);
        return handle;
    }

    private void moveGroup(float rawX, float rawY) throws Exception {
        float dx, dy;
        if (legacy()) {
            View root = previewRoot(owner.get());
            android.graphics.Matrix global = new android.graphics.Matrix(),
                    inverse = new android.graphics.Matrix();
            root.transformMatrixToGlobal(global);
            if (!global.invert(inverse)) return;
            float[] delta = {rawX, rawY};
            inverse.mapVectors(delta);
            dx = delta[0];
            dy = delta[1];
        } else {
            float previewScale = OneUi9WidgetEditor.previewScale(owner.get());
            if (!Float.isFinite(previewScale) || previewScale <= 0) return;
            dx = rawX / previewScale;
            dy = rawY / previewScale;
        }
        Bundle next = new Bundle(dragStart);
        int anchor = next.getInt("anchor");
        if (anchor >= 1 && anchor <= 4) {
            float density = context().getResources().getDisplayMetrics().density;
            next.putFloat(
                    "dockOffset", next.getFloat("dockOffset") + (anchor <= 2 ? dx : dy) / density);
        } else {
            Object screen =
                    Reflect.call(
                            WidgetEditorBinding.screenSizeObservable(
                                    owner.get(), legacy() ? "E" : "C"),
                            "getData");
            float sw = ((Number) Reflect.call(screen, "getWidth")).floatValue(),
                    sh = ((Number) Reflect.call(screen, "getHeight")).floatValue();
            float width = ((Number) Reflect.call(data(), "getWidth")).floatValue(),
                    height = ((Number) Reflect.call(data(), "getHeight")).floatValue();
            next.putInt("anchor", 5);
            next.putFloat("freeX", (dragModelX + dx) / Math.max(1, sw - width));
            next.putFloat("freeY", (dragModelY + dy) / Math.max(1, sh - height));
        }
        update(next, false);
        if (pendingBinding != null) {
            View root = previewRoot(owner.get());
            Object binding = pendingBinding.invoke(null, root);
            if (binding != null) Reflect.call(binding, "executePendingBindings");
        }
    }

    private void installPicker(ClassLoader loader, HookTransaction hooks)
            throws ReflectiveOperationException {
        Method tablet =
                Class.forName(
                                "com.samsung.android.lockscreen.editor.item.domain.entity.system.DeviceType",
                                false,
                                loader)
                        .getDeclaredMethod("isTablet");
        Method pickerScope = OneUi9WidgetEditor.pickerScope(loader);
        installPickerInternalHooks(
                loader, tablet, pickerScope, "dressroom-advanced.widget-picker", hooks);
    }

    private void installPickerInternalHooks(
            ClassLoader loader,
            Method tabletMethod,
            Method scopeMethod,
            String idPrefix,
            HookTransaction hooks) {
        hooks.add(
                module.hook(tabletMethod)
                        .setId(idPrefix + "-tablet")
                        .intercept(
                                chain -> {
                                    PickerScope scope = pickerScopeState.get();
                                    if (scope != null && (scope.largeGrid || scope.allWidgets)) {
                                        scope.twoRowAllowed = true;
                                        return true;
                                    }
                                    Object result = chain.proceed();
                                    if (scope != null && Boolean.TRUE.equals(result)) {
                                        scope.twoRowAllowed = true;
                                    }
                                    return result;
                                })
                        ::unhook);
        module.deoptimize(tabletMethod);

        try {
            Method multiFoldMain = tabletMethod.getDeclaringClass().getDeclaredMethod("isMultiFoldMain");
            hooks.add(
                    module.hook(multiFoldMain)
                            .setId(idPrefix + "-multifold")
                            .intercept(
                                    chain -> {
                                        Object result = chain.proceed();
                                        PickerScope scope = pickerScopeState.get();
                                        if (scope != null && Boolean.TRUE.equals(result)) {
                                            scope.twoRowAllowed = true;
                                        }
                                        return result;
                                    })
                            ::unhook);
            module.deoptimize(multiFoldMain);
        } catch (NoSuchMethodException ignored) {
        }

        if (scopeMethod.getParameterCount() > 0) {
            try {
                Class<?> uiMode = scopeMethod.getParameterTypes()[0];
                Method subGrid = uiMode.getDeclaredMethod("isSubGridModule");
                // The first call filters height. Only the second unlocks tiles on phones.
                if (!InternalAodWidgets.hasPickerFilters(
                        DexSignatures.body(scopeMethod).calls(), DexSignatures.descriptor(uiMode)))
                    throw new NoSuchMethodException("Unexpected internal widget filters");
                hooks.add(
                        module.hook(subGrid)
                                .setId(idPrefix + "-subgrid")
                                .intercept(
                                        chain -> {
                                            PickerScope scope = pickerScopeState.get();
                                            if (scope != null && scope.internalWidgets) {
                                                int index = scope.subGridCalls++;
                                                if (InternalAodWidgets.allowSubGridModule(
                                                        scope.lockScreen,
                                                        true,
                                                        scope.twoRowAllowed,
                                                        index)) {
                                                    return true;
                                                }
                                            }
                                            return chain.proceed();
                                        })
                                ::unhook);
                module.deoptimize(subGrid);
                internalPickerReady = true;
                hooks.add(() -> internalPickerReady = false);
            } catch (ReflectiveOperationException | java.io.IOException | RuntimeException | LinkageError missing) {
                DressroomModule.note("Internal widget picker unavailable", missing);
            }
        }

        hooks.add(
                module.hook(scopeMethod)
                        .setId(idPrefix + "-scope")
                        .intercept(
                                chain -> {
                                    PickerScope previous = pickerScopeState.get();
                                    boolean lockScreen =
                                            Boolean.TRUE.equals(
                                                    Reflect.call(chain.getArg(0), "isLockScreen"));
                                    boolean large = lockScreen && largeWidgetGrid();
                                    boolean internal = lockScreen && internalAodWidgetsEnabled();
                                    boolean all = lockScreen && allLockscreenWidgetsEnabled();
                                    PickerScope currentScope =
                                            new PickerScope(lockScreen, large, internal, all);
                                    pickerScopeState.set(currentScope);
                                    try {
                                        Object result = chain.proceed();
                                        if (internal && result instanceof List<?> groups) {
                                            mergeDualTimeTiles(groups, currentScope.twoRowAllowed);
                                        }
                                        return result;
                                    } finally {
                                        if (previous == null) pickerScopeState.remove();
                                        else pickerScopeState.set(previous);
                                    }
                                })
                        ::unhook);
        module.deoptimize(scopeMethod);
        installPickerWideSpanHook(loader, idPrefix, hooks);
        installSpaceCheckHook(loader, idPrefix, hooks);
    }

    private void mergeDualTimeTiles(List<?> groups, boolean twoRowAllowed) {
        try {
            List<Object> dualTiles = InternalAodWidgets.capturedDualTimeTiles(twoRowAllowed);
            if (dualTiles.isEmpty()) return;
            for (Object group : groups) {
                if (group == null || !Boolean.TRUE.equals(Reflect.call(group, "isInternal"))) {
                    continue;
                }
                Object rawChildren = Reflect.call(group, "getChildList");
                if (!(rawChildren instanceof List<?> children) || children.isEmpty()) continue;
                boolean timeDateGroup = false;
                java.util.Set<String> existingNames = new java.util.HashSet<>();
                for (Object child : children) {
                    if (child == null) continue;
                    Object compObj = Reflect.call(child, "getComponentName");
                    if (compObj instanceof String comp) {
                        existingNames.add(comp);
                        if (comp.contains("InformativeDate")
                                || comp.contains("InformativeDigitalTime")
                                || comp.contains("InformativeAnalogTime")
                                || comp.contains("InformativeTimeDate")) {
                            timeDateGroup = true;
                        }
                    }
                }
                if (!timeDateGroup) continue;
                List<Object> merged = new ArrayList<>(children);
                boolean changed = false;
                for (Object tile : dualTiles) {
                    Object compObj = Reflect.call(tile, "getComponentName");
                    if (compObj instanceof String comp && !existingNames.contains(comp)) {
                        merged.add(tile);
                        existingNames.add(comp);
                        changed = true;
                    }
                }
                if (changed) {
                    Reflect.call(group, "setChildList", merged);
                }
                return;
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            DressroomModule.note("Optional Dual Time picker merge unavailable", error);
        }
    }

    private void installPickerWideSpanHook(
            ClassLoader loader, String idPrefix, HookTransaction hooks) {
        try {
            Class<?> glmClass =
                    Class.forName("androidx.recyclerview.widget.GridLayoutManager", false, loader);
            Class<?> lmClass =
                    Class.forName(
                            "androidx.recyclerview.widget.RecyclerView$LayoutManager",
                            false,
                            loader);
            Class<?> rvClass =
                    Class.forName("androidx.recyclerview.widget.RecyclerView", false, loader);
            Class<?> lookupBase =
                    Class.forName(
                            "androidx.recyclerview.widget.GridLayoutManager$SpanSizeLookup",
                            false,
                            loader);
            Class<?> tileIface =
                    Class.forName(
                            "com.samsung.android.clockpack.plugins.tile.ITileContent",
                            false,
                            loader);
            Method getTileWidth = NativeContract.method(tileIface, "getTargetCellWidth", int.class);
            Method onAttached = lmClass.getDeclaredMethod("onAttachedToWindow", rvClass);
            Method setLookup = glmClass.getDeclaredMethod("setSpanSizeLookup", lookupBase);

            java.util.Map<Object, WeakReference<Object>> lmToRv =
                    java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
            java.util.Map<Object, WeakReference<Object>> lookupToLm =
                    java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
            java.util.Set<Class<?>> hookedLookupClasses =
                    java.util.Collections.synchronizedSet(new java.util.HashSet<>());
            java.util.Map<Class<?>, java.lang.reflect.Field> adapterListFieldCache =
                    java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
            java.util.Map<Class<?>, java.lang.reflect.Field> itemTileFieldCache =
                    java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

            hooks.add(
                    module.hook(onAttached)
                            .setId(idPrefix + "-wide-span-attach")
                            .intercept(
                                    chain -> {
                                        Object lm = chain.getThisObject();
                                        if (lm != null
                                                && WIDGET_LIST_GRID_LM.equals(
                                                        lm.getClass().getName())) {
                                            lmToRv.put(lm, new WeakReference<>(chain.getArg(0)));
                                        }
                                        return chain.proceed();
                                    })
                            ::unhook);
            module.deoptimize(onAttached);

            hooks.add(
                    module.hook(setLookup)
                            .setId(idPrefix + "-wide-span-lookup")
                            .intercept(
                                    chain -> {
                                        Object lm = chain.getThisObject();
                                        Object lookup = chain.getArg(0);
                                        if (lm != null
                                                && lookup != null
                                                && WIDGET_LIST_GRID_LM.equals(
                                                        lm.getClass().getName())) {
                                            lookupToLm.put(lookup, new WeakReference<>(lm));
                                            Class<?> lookupCls = lookup.getClass();
                                            if (hookedLookupClasses.add(lookupCls)) {
                                                try {
                                                    Method getSpanSize =
                                                            lookupCls.getDeclaredMethod(
                                                                    "getSpanSize", int.class);
                                                    module.hook(getSpanSize)
                                                            .setId(
                                                                    idPrefix
                                                                            + "-wide-span-"
                                                                            + lookupCls
                                                                                    .getSimpleName())
                                                            .intercept(
                                                                    spanChain -> {
                                                                        Object lk =
                                                                                spanChain
                                                                                        .getThisObject();
                                                                        WeakReference<Object>
                                                                                lmRef =
                                                                                        lookupToLm
                                                                                                .get(
                                                                                                        lk);
                                                                        Object manager =
                                                                                lmRef != null
                                                                                        ? lmRef
                                                                                                .get()
                                                                                        : null;
                                                                        WeakReference<Object>
                                                                                rvRef =
                                                                                        manager
                                                                                                        != null
                                                                                                ? lmToRv
                                                                                                        .get(
                                                                                                                manager)
                                                                                                : null;
                                                                        Object rv =
                                                                                rvRef != null
                                                                                        ? rvRef
                                                                                                .get()
                                                                                        : null;
                                                                        if (rv != null
                                                                                && spanChain.getArg(
                                                                                                0)
                                                                                        instanceof
                                                                                        Number
                                                                                                posNum) {
                                                                            int[] widths =
                                                                                    extractPickerItemWidths(
                                                                                            rv,
                                                                                            tileIface,
                                                                                            getTileWidth,
                                                                                            adapterListFieldCache,
                                                                                            itemTileFieldCache);
                                                                            if (widths != null
                                                                                    && hasWideWidth(
                                                                                            widths)) {
                                                                                return AllLockscreenWidgets
                                                                                        .pickerSpanSize(
                                                                                                widths,
                                                                                                posNum
                                                                                                        .intValue());
                                                                            }
                                                                        }
                                                                        return spanChain.proceed();
                                                                    });
                                                    module.deoptimize(getSpanSize);
                                                } catch (ReflectiveOperationException
                                                        | RuntimeException
                                                        | LinkageError error) {
                                                    DressroomModule.note(
                                                            "Optional picker span lookup hook unavailable",
                                                            error);
                                                }
                                            }
                                        }
                                        return chain.proceed();
                                    })
                            ::unhook);
            module.deoptimize(setLookup);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            DressroomModule.note("Optional picker wide span hook unavailable", error);
        }
    }

    private static boolean hasWideWidth(int[] widths) {
        for (int w : widths) {
            if (w >= 3) return true;
        }
        return false;
    }

    private static int[] extractPickerItemWidths(
            Object rv,
            Class<?> tileIface,
            Method getTileWidth,
            java.util.Map<Class<?>, java.lang.reflect.Field> adapterListCache,
            java.util.Map<Class<?>, java.lang.reflect.Field> itemTileCache) {
        try {
            Object adapter = Reflect.call(rv, "getAdapter");
            if (adapter == null) return null;
            Class<?> adapterCls = adapter.getClass();
            java.lang.reflect.Field listField = adapterListCache.get(adapterCls);
            if (listField == null && !adapterListCache.containsKey(adapterCls)) {
                for (java.lang.reflect.Field f : adapterCls.getDeclaredFields()) {
                    if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())
                            && List.class.isAssignableFrom(f.getType())) {
                        f.setAccessible(true);
                        listField = f;
                        break;
                    }
                }
                adapterListCache.put(adapterCls, listField);
            }
            if (listField == null) return null;
            Object rawList = listField.get(adapter);
            if (!(rawList instanceof List<?> items) || items.isEmpty()) return null;
            int[] widths = new int[items.size()];
            for (int i = 0; i < items.size(); i++) {
                Object entry = items.get(i);
                if (entry == null) {
                    widths[i] = 1;
                    continue;
                }
                Class<?> entryCls = entry.getClass();
                java.lang.reflect.Field tileField = itemTileCache.get(entryCls);
                if (tileField == null && !itemTileCache.containsKey(entryCls)) {
                    for (java.lang.reflect.Field f : entryCls.getDeclaredFields()) {
                        if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())
                                && tileIface.isAssignableFrom(f.getType())) {
                            f.setAccessible(true);
                            tileField = f;
                            break;
                        }
                    }
                    itemTileCache.put(entryCls, tileField);
                }
                if (tileField == null) {
                    widths[i] = 1;
                    continue;
                }
                Object tile = tileField.get(entry);
                if (tile == null) {
                    widths[i] = 1;
                    continue;
                }
                widths[i] = ((Number) getTileWidth.invoke(tile)).intValue();
            }
            return widths;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    private void installSpaceCheckHook(
            ClassLoader loader, String idPrefix, HookTransaction hooks) {
        try {
            Class<?> gridType =
                    Class.forName(
                            "com.samsung.android.lockscreen.editor.item.domain.entity.item.widget.WidgetGridData",
                            false,
                            loader);
            java.util.Set<Class<?>> storeClasses = new java.util.LinkedHashSet<>();
            for (DexSignatures.Body body :
                    DexSignatures.find(loader, java.util.Set.of("WidgetListStoreRepositoryImpl"))) {
                Class<?> owner = body.loadOwner(loader);
                if (!owner.isInterface()
                        && !java.lang.reflect.Modifier.isAbstract(owner.getModifiers())) {
                    storeClasses.add(owner);
                }
            }
            if (storeClasses.size() != 1) return;
            Class<?> storeClass = storeClasses.iterator().next();
            installRawModuleInfoPreserveHook(loader, storeClass, idPrefix, hooks);
            Method spaceMethod = null;
            for (Method m : storeClass.getDeclaredMethods()) {
                if (m.isBridge()
                        || java.lang.reflect.Modifier.isStatic(m.getModifiers())
                        || m.getReturnType() != boolean.class) {
                    continue;
                }
                Class<?>[] params = m.getParameterTypes();
                if (params.length == 4
                        && params[0] == List.class
                        && params[1] == gridType
                        && params[2] == int.class
                        && params[3] == int.class) {
                    if (spaceMethod != null) return;
                    spaceMethod = m;
                }
            }
            if (spaceMethod == null) return;
            hooks.add(
                    module.hook(spaceMethod)
                            .setId(idPrefix + "-space-check")
                            .intercept(
                                    chain -> {
                                        // Stock grids use Samsung's own capacity and placement rules.
                                        if (draft == null || !draft.getBoolean("layout"))
                                            return chain.proceed();
                                        if (chain.getArg(0) instanceof List<?> placed
                                                && chain.getArg(1) != null
                                                && chain.getArg(2) instanceof Number wn
                                                && chain.getArg(3) instanceof Number hn) {
                                            int w = wn.intValue();
                                            int h = hn.intValue();
                                            Object gridData = chain.getArg(1);
                                            int cols =
                                                    ((Number) Reflect.call(gridData, "getCol"))
                                                            .intValue();
                                            int rows =
                                                    ((Number) Reflect.call(gridData, "getRow"))
                                                            .intValue();
                                            if (cols > 0 && rows > 0) {
                                                if (w <= 0 || h <= 0 || w > cols || h > rows) {
                                                    return false;
                                                }
                                                int[][] items = new int[placed.size() + 1][2];
                                                for (int i = 0; i < placed.size(); i++) {
                                                    Object mi =
                                                            Reflect.call(
                                                                    placed.get(i),
                                                                    "getRawModuleInfo");
                                                    items[i][0] =
                                                            ((Number) Reflect.call(mi, "getWidth"))
                                                                    .intValue();
                                                    items[i][1] =
                                                            ((Number) Reflect.call(mi, "getHeight"))
                                                                    .intValue();
                                                }
                                                items[placed.size()][0] = w;
                                                items[placed.size()][1] = h;
                                                if (!WidgetLayout.fits(cols, rows, items)) {
                                                    return false;
                                                }
                                            }
                                        }
                                        return chain.proceed();
                                    })
                            ::unhook);
            module.deoptimize(spaceMethod);
        } catch (ReflectiveOperationException
                | java.io.IOException
                | RuntimeException
                | LinkageError error) {
            DressroomModule.note("Optional picker space check hook unavailable", error);
        }
    }

    private void installRawModuleInfoPreserveHook(
            ClassLoader loader, Class<?> storeClass, String idPrefix, HookTransaction hooks) {
        try {
            Method anchorMatch = null;
            int anchorCount = 0;
            Method singleListMethod = null;
            int listMethodCount = 0;
            for (Method m : storeClass.getDeclaredMethods()) {
                if (m.isBridge()
                        || java.lang.reflect.Modifier.isStatic(m.getModifiers())
                        || m.getReturnType() != void.class) {
                    continue;
                }
                Class<?>[] params = m.getParameterTypes();
                if (params.length != 1 || params[0] != List.class) {
                    continue;
                }
                listMethodCount++;
                singleListMethod = m;
                try {
                    if (DexSignatures.body(m, java.util.Set.of("updateRawModuleInfoList: list="))
                            .anchors()
                            .containsKey("updateRawModuleInfoList: list=")) {
                        anchorCount++;
                        anchorMatch = m;
                    }
                } catch (ReflectiveOperationException | java.io.IOException | LinkageError ignored) {
                }
            }
            Method updateRawMethod =
                    anchorCount == 1
                            ? anchorMatch
                            : (anchorCount == 0 && listMethodCount == 1 ? singleListMethod : null);
            if (updateRawMethod == null) return;
            hooks.add(
                    module.hook(updateRawMethod)
                            .setId(idPrefix + "-preserve-raw-module-info")
                            .intercept(
                                    chain -> {
                                        if (!(chain.getArg(0) instanceof List<?> items)
                                                || items.isEmpty()) {
                                            return chain.proceed();
                                        }
                                        Object[] preserved = new Object[items.size()];
                                        boolean allValid = true;
                                        for (int i = 0; i < items.size(); i++) {
                                            Object item = items.get(i);
                                            if (item == null) {
                                                allValid = false;
                                                continue;
                                            }
                                            Object mi = Reflect.call(item, "getRawModuleInfo");
                                            if (mi != null) {
                                                String uri =
                                                        Reflect.call(mi, "getUri") instanceof String s
                                                                ? s
                                                                : null;
                                                int w =
                                                        Reflect.call(mi, "getWidth")
                                                                        instanceof Number wn
                                                                ? wn.intValue()
                                                                : 0;
                                                int h =
                                                        Reflect.call(mi, "getHeight")
                                                                        instanceof Number hn
                                                                ? hn.intValue()
                                                                : 0;
                                                if (hasValidRawModuleInfo(uri, w, h)) {
                                                    preserved[i] = mi;
                                                } else {
                                                    allValid = false;
                                                }
                                            } else {
                                                allValid = false;
                                            }
                                        }
                                        if (allValid) {
                                            return null;
                                        }
                                        Object result = chain.proceed();
                                        for (int i = 0; i < items.size(); i++) {
                                            Object item = items.get(i);
                                            if (item == null) continue;
                                            if (preserved[i] != null) {
                                                Reflect.call(item, "setRawModuleInfo", preserved[i]);
                                            } else {
                                                Object mi = Reflect.call(item, "getRawModuleInfo");
                                                if (mi != null) {
                                                    String uri =
                                                            Reflect.call(mi, "getUri")
                                                                            instanceof String s
                                                                    ? s
                                                                    : null;
                                                    if (uri == null || uri.isEmpty()) {
                                                        String comp =
                                                                Reflect.call(
                                                                                        item,
                                                                                        "getComponentName")
                                                                                instanceof String s
                                                                        ? s
                                                                        : null;
                                                        int id =
                                                                Reflect.call(item, "getId")
                                                                                instanceof Number n
                                                                        ? n.intValue()
                                                                        : Integer.MIN_VALUE;
                                                        if (comp != null && !comp.isEmpty()) {
                                                            Reflect.call(mi, "setUri", id + ";" + comp);
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        return result;
                                    })
                            ::unhook);
            module.deoptimize(updateRawMethod);
        } catch (RuntimeException | LinkageError error) {
            DressroomModule.note("Optional raw module info preserve hook unavailable", error);
        }
    }

    private void addMenu(Object toolbar, Class<?> rendererOwner) throws Exception {
        boolean enabled = EditorAdvancedFallback.lockTarget(module.editorEntryData());
        if (legacy()) {
            legacyBinding.addMenu(toolbar, context -> () -> open(context), TAG, enabled);
            return;
        }
        OneUi9WidgetEditor.addMenu(toolbar, rendererOwner, context -> () -> open(context), TAG, enabled);
    }

    boolean previewAvailable() {
        return owner.get() != null && ui.get() != null;
    }

    View blurPreviewScene() {
        try {
            Object item = owner.get();
            View preview = item == null ? null : previewRoot(item);
            if (preview != null) return preview.getRootView();
        } catch (ReflectiveOperationException | RuntimeException ignored) {}
        View toolbar = nativeToolbar.get();
        return toolbar == null ? null : toolbar.getRootView();
    }

    View nativeToolbarView(View root) {
        View toolbar = nativeToolbar.get();
        return toolbar != null && toolbar.getRootView() == root.getRootView() ? toolbar : null;
    }

    boolean entryTargetsLock(android.app.Activity activity) {
        return EditorAdvancedFallback.lockTarget(module.editorEntryData(activity));
    }

    void openFromClock(Context context) {
        try {
            ClassLoader loader=legacyBinding==null?context.getClassLoader():legacyBinding.toolbar.getDeclaringClass().getClassLoader();
            new WidgetPanel(context, loader,
                    this).showDialog(previewAvailable());
        } catch (Exception e) {
            module.report("Clock panel shortcut unavailable", e);
            android.widget.Toast.makeText(
                    context,
                    ModuleStrings.getOrFallback(
                            context, R.string.editor_error_open_extras_failed, "Could not open Extras."),
                    android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    private void open(Context context) {
        if (!EditorAdvancedFallback.lockTarget(module.editorEntryData())) return;
        try {
            Object preview = owner.get();
            Object panel = ui.get();
            if ((preview == null || panel == null) && earlyClockEditor()) {
                openFromClock(context);
                return;
            }
            if (preview == null || panel == null)
                throw new IllegalStateException(
                        ModuleStrings.getOrFallback(
                                context,
                                R.string.editor_error_open_widgets_first,
                                "Open the lockscreen editor with widgets available first."));
            new WidgetPanel(context, preview.getClass().getClassLoader(), this).show(panel);
        } catch (Exception e) {
            module.report("Widget Advanced panel unavailable", e);
            android.widget.Toast.makeText(context, e.getMessage(), android.widget.Toast.LENGTH_LONG)
                    .show();
        }
    }
}
