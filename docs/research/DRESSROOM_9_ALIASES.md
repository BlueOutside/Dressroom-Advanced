# One UI 9 Dressroom research aliases

Reference package `com.samsung.android.app.dressroom`, version 3.0.10.38
(301038000). The alias names are for JADX. Use the original DEX names when
comparing other builds.

## Apply, preview, and touch dispatch

| DEX owner and member | Alias |
| --- | --- |
| `p8.a` | `ComponentMediator` |
| `p8.a.i()` | `beginWallpaperSave` |
| `p8.a.e(MotionEvent)` | `dispatchTouchToPreviewComponents` |
| `p8.a.e` (field) | `applyButton` |
| `p8.a.H` | `saveComponents` |
| `p8.a.I` | `completedSaveCount` |
| `j6.d.w()` | `finishWallpaperSaveWhenReady` |
| `p8.a.f` (method) | `hideEditorPanel` |
| `p8.a.j` (method) | `notifyOtherPreviewComponents` |
| `j6.d.v` (method) | `onComponentSaveCompleted` |
| `p8.a.b` (field) | `editorActivity` |
| `p8.a.g` (field) | `lockscreenPreview` |
| `p8.a.J` (field) | `saveCompletionListener` |

`EditMainActivity.dispatchTouchEvent` calls the component mediator before
Android's normal dispatch. The save callback increments the component count
before the final completion check. The class `j6.d` also implements unrelated
callbacks, so the class itself keeps its original name.

## Wallpaper crop and layers

All entries below are on
`com.samsung.android.app.dressroom.presentation.preview.widget.CropImageView`.

| DEX / JADX method before alias | Alias |
| --- | --- |
| `D` / `m3375D` | `setLayerBitmap` |
| `F` / `m3377F` | `syncDrawableBounds` |
| `G` / `m3378G` | `animateDrawableBounds` |
| `J` / `m3379J` | `updateSingleFingerPan` |
| `K` / `m3380K` | `finishSingleFingerPan` |
| `L` / `m3381L` | `refreshDrawableBounds` |
| `M` / `m3382M` | `updateObjectLayerVisibility` |
| `N` / `m3383N` | `scaleAroundGestureFocus` |
| `j` / `m3388j` | `convertIntelligentCropToDrawableBounds` |
| `k` / `m3389k` | `convertToExpandableDrawable` |
| `m` / `m3390m` | `getCropRectF` |
| `p` / `m3393p` | `renderCroppedBitmap` |
| `s` / `m3395s` | `initializeCropGestures` |
| `u` / `m3396u` | `initializeDrawableBounds` |
| `w` / `m3398w` | `usesExpandableCenterCrop` |

Start with `getCropRectF` and `renderCroppedBitmap` when following saved crop
coordinates. `setLayerBitmap` and `updateObjectLayerVisibility` are the
separate path for the preview's object layer.

## Clock ownership

These are JADX display aliases verified in this pass. The previous-name
column can contain JADX-generated identifiers; compare raw DEX descriptors
and call/field contracts before using any result in a runtime shim.

| Kind | JADX owner / previous name | Alias |
| --- | --- | --- |
| class | `p441vo.C7374x` | `ClockPreviewItem` |
| class | `p035bp.C1549l` | `ClockBlurCallback` |
| class | `p260mf.C5441c0` | `ClockBlurIdleStateCoordinator` |
| class | `p260mf.C5464h2` | `SetClockIdleBlurUseCase` |
| class | `p260mf.C5446d0` | `ClockMeasureStateCoordinator` |
| class | `p292oc.C5791a` | `ClockDataBindingHelper` |
| class | `p347qo.C6397a` | `BlurInfoFactory` |
| class | `p347qo.C6398b` | `BlurItemController` |
| class | `p260mf.C5517v` | `ClockPositionIdleFlow` |
| class | `p260mf.C5513u` | `ClockIdleConditions` |
| field | `p260mf.C5441c0.f16752i` | `animationSettleJob` |
| field | `p260mf.C5441c0.f16753j` | `animationIdleFlow` |
| field | `p260mf.C5441c0.f16754k` | `layoutChangingFlow` |
| field | `p260mf.C5441c0.f16755l` | `measureStateEvents` |
| field | `p260mf.C5441c0.f16761r` | `positionIdleFlow` |
| field | `p260mf.C5441c0.f16746c` | `setClockIdleBlurUseCase` |
| field | `p035bp.C1549l.f1667c` | `idleStateCoordinator` |
| field | `p292oc.C5791a.f18015a` | `boundClockView` |
| field | `p441vo.C7374x.f24100Q` | `clockBlurCallback` |
| field | `p441vo.C7374x.f24097N` | `measureStateCoordinator` |
| field | `p347qo.C6397a.f20474c` | `presetAttributesCache` |
| field | `p347qo.C6398b.f20480f` | `blurInfoFactory` |
| method | `p347qo.C6398b.m8580a` | `reconcileBlurItemViews` |
| method | `p347qo.C6398b.m8581b` | `applyBlurItem` |
| method | `p347qo.C6398b.m8582c` | `scalePreviewCoordinate` |
| method | `p347qo.C6397a.m8576a` | `buildCustomBlurInfo` |
| method | `p347qo.C6397a.m8577b` | `getCachedPresetAttributes` |
| method | `p347qo.C6397a.m8578c` | `buildCanvasPresetBlur` |
| method | `p347qo.C6397a.m8579d` | `buildWindowPresetBlur` |
| method | `p292oc.C5791a.m7990a` | `addClockBlurCallback` |
| method | `p292oc.C5791a.m7992c` | `removeClockBlurCallback` |
| method | `p292oc.C5791a.m7994e` | `setBoundClockView` |
| method | `p260mf.C5464h2.m7661a` | `setIdleBlur` |
| method | `p260mf.C5446d0.m7650a` | `notifyMeasureTrigger` |
| method | `p260mf.C5446d0.m7651b` | `updateRequestedPositionInfo` |
| method | `p260mf.C5446d0.m7652c` | `updateRequestedSize` |

## Clock data and editor fields

Field names derived from constructor parameter names (exact match) unless noted.

- `p260mf.ClockBlurIdleStateCoordinator`: f16744a→`coroutineScope`,
  f16745b→`getObservableClockDataUseCase`, f16747d→`getObservablePreviewStateUseCase`,
  f16748e→`getObservableClockAssistDataUseCase`, f16749f→`getPreviewScrollUpHelperDataUseCase`,
  f16750g→`getObservableWallpaperInfoDataUseCase`, f16751h→`updateClockIdleUseCase`,
  f16756m→`lazyClockDataFlow` (Lazy fields m,n,o,p,q,s left raw  -  no evidence)
- `p035bp.ClockBlurCallback`: f1665a→`getObservableClockDataUseCase`, f1666b→`getObservablePreviewStateUseCase`
- `p260mf.ClockMeasureStateCoordinator`: f16792a→`clockDataObservable`
- `p347qo.BlurItemController`: f20475a→`context`, f20476b→`itemDataSet`, f20477c→`lifecycleOwner`,
  f20478d→`previewViewModel`, f20479e→`getPreviewScaleUseCase`, f20481g→`clockBlurLayoutViewModelProvider`,
  f20482h→`widgetBlurLayoutViewModelProvider`, f20483i→`shortcutBlurLayoutViewModel`,
  f20484j→`getObservableBlurConfigurationUseCase`
- `p347qo.BlurInfoFactory`: f20472a→`getObservableBlurConfigurationUseCase`
- `p260mf.C5456f2` → class `p260mf.SaveClockDataUseCase`; f16836b..f16845k →
  `clockStoreRepository`/`clockDataRepository`/`profileDataRepository`/`screenSizeRepository`/
  `deviceTypeRepository`/`clockAssistDataRepository`/`isThemeAppliedSettingRepository`/
  `clockMovableAreaRectRepository`/`clockMarginRepository`/`orientationRepository`,
  f16846l→`tag`, f16847m→`executionPhase` (EnumC3656g.End)
- `p260mf.ClockPositionIdleFlow` (coroutine lambda): f17079a→`label`, f17080b→`collector`,
  f17081c→`clockPositionRect`, f17082d→`ownerCoordinator`
- `p260mf.ClockIdleConditions` (Function6, result = a&&b&&c&&d&&!e): f17065a→`animationIdle`,
  f17066b→`layoutStable`, f17067c→`measureIdle`, f17068d→`positionIdle`, f17069e→`scrollUp`
- `p441vo.ClockPreviewItem`: 35 fields → ctor param names (lifecycleOwner, layoutChangeListener,
  getObservableClockData, clockView, clockPreviewViewModel, sidePanelView,
  clockPanelViewModelProvider, worldClockPreviewController, palettePanelViewModelProvider,
  weatherInfoListener, uiController, activityRef, clockManagerWrapper, clockPreviewContainer,
  previewViewModel, initialized, getObservableScreenSize, screenSizeLiveData, saLogging,
  coroutineScope, initClockSizeUseCase, changeClockSizeUseCase, initClockPositionInfoUseCase,
  getUIModeUseCase, getClockBackgroundBitmapUseCase, updateClockCustomDataUseCase,
  worldClockPreviewControllerProvider, updateWeatherInfoUpdateListenerUseCase, updateMovableAreaUseCase,
  getObservableLockStarItemUseCase, lockStarContentsController, clockDataBindingHelper,
  wallpaperColorsController, getThumbnailDataUseCase, saveMotionClockThumbnailBitmapUseCase)
  + m9664f→`isThumbnailSavePending`, m9665g→`unregisterWeatherListener`.
  10 pure `Lazy` fields (f24129j0..f24147s0) left raw; m9663e (huge duplicated body) left raw.

## Classes identified by log tag

Method: searched `getSubTag` implementors (Dressroom's logger interface
`p292oc.InterfaceC5793c`), extracted each class's own `getTag()` literal, and
renamed the class to that tag. 74 classes renamed across ad/ag/ca/cd/cg/dk/ee/eg/gg/gh/md/pf/ro/sd/so/td +
p013ah/p075d7/p080dc/p083dg/p103eh/p128fh/p156hd/p158hf/p159hg/p180ih/p192j6/p199jf/p205jn/p210k2/p260mf/
p283o3/p294of/p295og/p320pd/p348qp/p362rd/p364rh/p366rj/p414ud/p434v9/p436vd/p437vf/p477xc/p481xg/p501yc +
`com.samsung.android.app.dressroom.data.media.C2333b` (MultipleItemMediatorControllerImpl).
Full list = tag names like `SaveProfileDataUseCase`, `ClockStoreRepositoryImpl`,
`PreviewController`, `LockScreenSaveFinalizer`, `StretchMediatorControllerImpl`,
`ColorOverrideAreaCoordinator`, `WidgetStoreRepositoryImpl`, … (all in DRESSROOM_9_ALIASES.md).
Skipped: already-aliased classes, empty tags, and non-obfuscated packages
(com.google/com.samsung/comsamsung hits were misattributions).

## Use-case repository fields

Ctor-param-named fields (`this.fX = param;`) on 10 p260mf use cases:
- `ApplyStretchResultUseCase`: context, clockDataRepository, clockManagerWrapper
- `InitClockPositionInfoUseCase`: clockDataRepository, clockPositionRepository, screenSizeRepository, deviceTypeRepository, previewScaleRepository, widgetAssistDataRepository, clockSizeConstraintRepository, clockMeasureStateCoordinator, clockAssistDataRepository
- `ApplyWallpaperClockBundleDataUseCase`: focusedWallpaperSceneRepository, wallpaperClockBundleRepository, cachedWallpaperClockBundleRepository, clockDataRepository, clockBundleConvertRepository, widgetAssistDataRepository, notificationAssistDataRepository, clockAlignPositionDataRepository, clockTypeRepository, deviceTypeDataRepository, screenSizeRepository, orientationRepository, wallpaperObjectDataRepository
- `ResetStretchDataUseCase`: clockDataRepository, regionCacheRepository
- `ChangeClockPositionInfoUseCase`: clockDataRepository, clockPositionRepository, clockAssistDataRepository, widgetAssistDataRepository, screenSizeRepository, deviceTypeRepository, previewScaleRepository, clockSizeConstraintRepository
- `ChangeClockSizeUseCase`: clockDataRepository, clockPositionRepository, clockAssistDataRepository, widgetAssistDataRepository, notificationAssistDataRepository, screenSizeRepository, deviceTypeRepository, previewScaleRepository, clockMeasureStateCoordinator, clockSizeConstraintRepository
- `EnableFontStretchUseCase`: clockDataRepository
- `InitClockSizeUseCase`: clockDataRepository, clockPositionRepository, widgetAssistDataRepository, notificationAssistDataRepository, screenSizeRepository, deviceTypeRepository, previewScaleRepository, clockAssistDataRepository, previewStateRepository, clockRectOptimizerRepository, clockDataBindingHelper, clockMeasureStateCoordinator, clockSizeConstraintRepository
- `InitClockStretchDataUseCase`: clockDataRepository, clockDataBindingHelper, clockPositionRepository, clockManagerWrapper, screenSizeRepository
- `GetExclusiveAreaUseCase`: clockDataRepository, screenSizeRepository

## Debug settings repositories

- `be.C1510a`→`be.HighTextContrastSettingRepositoryImpl` (fields tag/settingType/settingKey; methods readRawValue/getSettingType/readBooleanValue)
- `be.C1514e`→`be.MinimalBatterySettingRepositoryImpl` (same member renames)
Keys found: `high_text_contrast_enabled`, `minimal_battery_use`.

## Component log tags

Method: search code for `UseCase"`/`RepositoryImpl"`/`ControllerImpl"`/`ManagerImpl"`, extract the
self-tag string (`tag = "X"` / `return "X"` / first CamelCase literal), rename class to tag.
- ag: RefreshShortcutColorUseCase, RefreshShortcutUseCase, UpdateShortcutBackgroundBrightnessUseCase,
  UpdateShortcutDataUseCase, LoadRightShortcutDataUseCase, SaveInformativeClockUseCase
- p013ah.C0140g→PreviewImageFileStoreRepositoryImpl; p021ap.C1449a→SubClockPreviewFactory
- bg: UpdateFocusAreaUseCase, UpdateSubShortcutDataUseCase; p035bp.C1554q→WorldClockPreviewController
- cg: AddWidgetUseCase, BackupWidgetComponentDataListUseCase, CheckAvailableSpaceUseCase,
  EnableWidgetDataUseCase, LoadAvailableTileDataListUseCase, LoadWidgetDataUseCase,
  MakeLockStarWidgetItemUseCase, ManageLifeCycleWidgetDataUseCase, RefreshWidgetListUseCase,
  RefreshWidgetPositionUseCase, RestoreWidgetDataUseCase, SaveWidgetDataUseCase, SetWidgetIdleBlurUseCase,
  UpdateGridDataUseCase, UpdateWidgetAlignDataUseCase, UpdateWidgetBackgroundBrightnessUseCase,
  UpdateWidgetListStringUseCase
- p080dc: LockScreenBackupAndRestore, LockScreenObserverInitializer, UiControllerImpl,
  MediatorControllerImpl, MultipleItemMediatorControllerImpl, GetFocusedWallpaperSceneUseCase,
  SyncShortcutAppListUseCase
- ad: SuggestedClockStoreRepositoryImpl, SubWallpaperClockBundleMigrationRepositoryImpl,
  ClockMarginRepositoryImpl, SubClockMovableAreaRectRepositoryImpl, SubClockPositionRepositoryImpl,
  SubClockSizeConstraintRepositoryImpl, SubClockTypeRepositoryImpl, SubClockAlignPositionDataRepositoryImpl,
  SubClockItemListRepositoryImpl
- ae: SubProfileDataRepositoryImpl, SubProfileDataStoreRepositoryImpl; bd: SubWallpaperClockBundleStoreRepositoryImpl
- be: IsIconThemeApplied/IsSGGWallpaperApplied/IsThemeApplied/ReduceTransparency/SupportAODFullScreen SettingRepositoryImpl
- bh: PreloadProfileManageRepositoryImpl, SubProfileDataBuilderRepositoryImpl; cd: SceneIdsRepositoryImpl,
  WallpaperClockBundleRepositoryImpl
- p047ce: CoverAttachmentRepositoryImpl, DeviceTypeRepositoryImpl, LockThumbnailScreenSizeRepositoryImpl,
  OrientationRepositoryImpl, SystemPropertiesRepositoryImpl, ThumbnailOrientationRepositoryImpl, ScreenSizeRepositoryImpl
- de: HardwareBitmapRepositoryImpl, MotionClockThumbnailDataRepositoryImpl; ee: ColorOverrideAreaStoreRepositoryImpl,
  ColorOverrideAreaDataRepositoryImpl, WallpaperCustomColorRepositoryImpl
- p124fd: ContactInfoColorRepositoryImpl, ContactInfoPositionRepositoryImpl; gd: FrameStoreRepositoryImpl
- p156hd: InformativeImageDataRepositoryImpl; p198jd: MenuItemDataStoreRepositoryImpl; p221kd: SubMenuItemDataStoreRepositoryImpl
- p239ld: NioColorRepositoryImpl, NotificationAssistDataRepositoryImpl, NotificationPositionRepositoryImpl,
  NotificationStoreRepositoryImpl; md: SubNotificationAssistDataRepositoryImpl, SubNotificationColorRepositoryImpl
- p066cp: PreviewBlurViewModel, ClockColorPickerViewModel, UpdateEditModeLambda, GetObservableScreenSizeUseCase
- p035bp: WorldClockPreviewViewModel, CityViewHolder, WorldClockRecyclerViewAdapter
- kn.AbstractC4435a→CorpAppInfoStore; lb.C5184b→RestrictionManagerImpl
- …data.preferences.C2340b→ShortcutViewModelFactory; …provider.handler.bnr.C2383a→CancelCustomPackHandler
Skipped: SuspendLambda/Factory/Function synthetics (p007a6.C0033e, ad.C0093f/C0094g, p031b9.C1498c).

## Preferences and debug menus

- `com.samsung.android.app.dressroom.data.preferences.C2339a`→`LocalPreferenceDataSourceImpl`
- `p453wb.C7513c`→`p453wb.DebugMenuVisibilityChecker` (m9844p = debug-menu gate)

## Editor actions

- p075d7.C3017z→SaveImageMaker (AOD image saver: masked.jpg, port/land/square XML v1.0.3)
- p080dc.C3088p→LockScreenComponent
- p083dg: RequestExtraScaleModeUseCase, UpdateEditModeUseCase, UpdateEditorVisibilityUseCase,
  UpdateIdleStateUseCase, UpdateIgnoreTouchViewUseCase, UpdateMovingDataUseCase,
  UpdatePendingSelectedDataUseCase, UpdatePreviewScrollUpHelperDataUseCase, UpdateResizingDataUseCase,
  UpdateSavableUseCase, UpdateSelectedDataUseCase, UpdateSelectedMenuItemDataUseCase,
  UpdateTouchedDataUseCase, UpdateWallpaperColorOverrideAreasUseCase, DefinedPanelSizeUseCase
- eg: SaveMotionClockThumbnailBitmapUseCase, UpdateMotionClockThumbnailDataUseCase
- p108ep: InformativeClockPreviewItem, InformativeClockPreviewViewModel
- p127fg: IsIconThemeAppliedUseCase, IsThemeAppliedUseCase, IsThemeUseDarkUseCase
- p128fh.C3500e→UpdateBnRSubFrameDataSolution; p129fl.C3535a→ViewHolderItem; p130fp.C3548a→LockStarItemViewModel
- gp: CustomClockItemViewModel, CustomClockRecyclerViewAdapter
- p158hf.C3830a→ConvertCachedWallpaperColorUseCase; p164hp: NotificationPreviewItem, NotificationPreviewViewModel
- p088dp.C3170d→ContactInfoEditPanel
Skipped: p123fc.C3469c… mega DI aggregate (125 KB, no tag) + Factory synthetics.

## View models and stores

- p035bp.getObservableClockDataUseCase(dup)→WorldClockCityListViewModel
- p045c9: GenAiWallpaperCategoryViewModel, GenAiDialogFragment, TextViewAddAdapter,
  GenAiWallpaperPromptViewModel, OptionAdapter
- p043c7: ImagePreviewController (C1623b0), DownloadableImagePreviewController (was dup C1645v),
  ImageViewerController, UneditableImagePreviewController
- p014aj.C0144c→ModuleClockPreviewController; p029b7.C1492a→GraphicalPreviewController,
  p029b7.LOCK→LockScreenGraphicalPreviewController; p038c2.C1573d→ResponsivePaneController
- p102eb.C3297j→ImageInfo; fi.C3506f→LockScreenDataNotifier

## Notification and behavior classes

- fi: LockScreenDataStoreImpl (C3505e), LockScreenRemoteItemStoreImpl (C3517q)
- p161hi.C3849a→PackageBroadcastReceiver; p091e0.C3178a→FloatingPaneViewModel
- p113f2.C3393a→ResponsivePaneCallbackNotifier; p516z1.C7977a→FloatingPaneCallbackNotifier
- p467x1: BottomBehavior, FloatingBehavior, SideBehavior (+AbstractC7600b base skipped)
- ad.C0109v→EditorMultiItemMediator; p043c7: EditorProfilePagerEventMediator,
  EditorZoomButtonContainerMediator; p045c9.C1672h→EditBaseActivity(helper)
- p098e7: DesignPreviewController, EditorWallpaperContentMediator
- ga: FavoriteListManager, ProfileActionMediator; p151h7: StylePreviewController(+Base dup fix),
  EditorPreviewVisibilityMediator; p154ha.C3812b→ProfileActionProviderHandler
- io.C3993a→EditorProgressMediator; p174i7.RunnableC3918e→ViewHolderItem
- p173i6.C3904a→WallpaperBackupFileHandler (backup image/multipack/gif/video/live/theme handlers)

## Data sources and panels

- p072d4 (wallpaper library DataSources, extend AbstractC2962i): C2958e→DataSourceThemeStudio,
  AbstractC2963j→CategoryDataSourceBase, AbstractC2964k→DataSourceAnimals, C2966m→DataSourceDownloaded,
  C2967n→DataSourceTiltClockWallpaper (flip-cover emoji), C2974u→DataSourceGallery,
  C2965l→DataSourceColorWallpapers, C2969p→DataSourceFlipCoverInformative
- p121fa.C3465a→WallpaperProfileActionHandler; p102eb.C3291d→BitmapUtils
- p098e7: AbstractC3245p→EditorPanelBase, C3215d→CoverDesignPanel, C3223f1→MainDesignPanel,
  C3227h→GraphicalDesignPanel
- p333q7.C6294d0→MultiplePreviewPanelController; p043c7.C1642s→ImageFilterPanel; p114f3.C3395b→GeneratedWallpaperHandler

## Clock movement and download handlers

- p260mf: C5433a2→ResetClockPositionAndApplyScaleUseCase, C5448d2→RestoreClockDataUseCase,
  C5519v1→MoveClockPositionUseCase, C5528x2→UpdateScaledClockBoundaryUseCase
- p323po.C6209y→ItemEditorController; p348qp.C6403e→ClockPositionSuggestionController
- p289o9.C5767g→DownloadCoordinator
- p434v9/p435vb/p316p8 checked: only gesture-listener/synthetic classes + already-named
  (LoadPresetDataUseCase, ComponentMediator)  -  no self-tags, skipped per convention.

## Local video trim guard (2026-11-30)

Connected Dressroom 3.0.10.38: traced EditorData.setVideoEditingPath/getVideoEditingPath xrefs to saved-state restoration and Video_Editing, then the current-path writer used by live trim reinitialization. Successful aliases:

- p393t7.SurfaceHolderCallbackC6891i -> VideoWallpaperPreviewController (DEX owner t7.i).
- f22324s1 -> currentVideoPath (DEX field s1).
- m9006Q1 -> reinitializeVideoPreview (DEX method Q1).

## Graphical wallpapers and content downloads (2026-11-30)

Connected Dressroom 3.0.10.38. Successful aliases from source inspection and xrefs:

- p494y3.C7826i -> GalaxyStoreWallpaperDownloadManager; m10140b -> downloadWallpaperContent.
- p494y3.C7821d -> DownloadedWallpaperStoragePaths.
- p005a4.InterfaceC0023a -> GalaxyStoreWallpaperApi; m135a -> checkWallpaperContentUpdate; m136b -> streamWallpaperContent; m137c -> requestAuthenticatedWallpaperDownload; m138d -> requestWallpaperDownload.
- p005a4.C0024b -> WallpaperContentDownloadResponse; f37d -> downloadUrl.
- p029b7.C1493b -> GraphicalWallpaperPreviewController; f1477x1 -> graphicalEngineInterface; f1478y1 -> initialModelFrameReady; mo170I0 -> requestGraphicalSave; mo1343a2 -> buildGraphicalPreviewBundle.
- p029b7.C1492a -> GraphicalPreviewCallbacks.

## Dressroom editor blur pass (2026-12-01)

Connected Dressroom 3.0.10.38. Inspected BlurItemController.applyBlurItem,
BlurInfoFactory, ClockBlurCallback.isClockBlurAvailable and SetClockIdleBlurUseCase;
followed setIdleBlur xrefs to the observer and preview blur-type change callback.
Successful additional semantic aliases:

- p347qo.BlurInfoFactory.f20473b -> semBlurInfoClass.
- p260mf.SetClockIdleBlurUseCase.f16886a -> clockDataRepository.
- cg.C1753t.m1688b -> capturePreviewThumbnail (this R8 class has several merged roles;
  the thumbnail method uses HardwareRenderer, while the widget-idle role is distinct).

See EDITOR_LIVE_BLUR.md for the lifecycle, separate-surface and coordinate findings.
