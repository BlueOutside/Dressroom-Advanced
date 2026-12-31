package dev.denver.dressroomadvanced;

import com.android.tools.smali.dexlib2.iface.ClassDef;
import com.android.tools.smali.dexlib2.iface.Method;
import com.android.tools.smali.dexlib2.iface.reference.FieldReference;
import com.android.tools.smali.dexlib2.iface.reference.MethodReference;
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.ZipFile;

/** Offline declaration/call-site audit. Never executes Samsung APK code. */
public final class Matrix {
    private static final String CLOCK="Lcom/samsung/android/uniform/widget/clock/AbsClockView;";
    private static final String FONT="Lcom/samsung/android/clockpack/plugins/clock/ClockFontData;";
    private static final String SHADOW="Lcom/samsung/android/clockpack/plugins/clock/ShadowStyle;";
    private static final String CLOCK_DATA="Lcom/samsung/android/lockscreen/editor/item/domain/entity/item/clock/ClockData;";
    private static final String CLOCK_VIEW="Lcom/samsung/android/clockpack/plugins/clock/ClockView;";
    private static final String NORMALIZER="balanceVerticalFontHeights: already balanced, left=";
    private final Map<String,ClassDef> classes=new HashMap<>();
    private final File apk;
    private final List<String> details=new ArrayList<>();

    private Matrix(File apk) throws Exception {
        this.apk=apk;
        try(var zip=new ZipFile(apk)) {
            for(var entry:Collections.list(zip.entries())) {
                if(!entry.getName().matches("classes[0-9]*\\.dex"))continue;
                try(var input=zip.getInputStream(entry)) {
                    for(var dex:Scan.dexSections(input.readAllBytes()))for(var type:dex.getClasses()) {
                        if(classes.putIfAbsent(type.getType(),type)!=null)
                            throw new IllegalStateException("Duplicate DEX declaration: "+type.getType());
                    }
                }
            }
        }
    }
    public static void main(String[] args) throws Exception {
        if(args.length!=3)throw new IllegalArgumentException("role expected-abi apk");
        var audit=new Matrix(new File(args[2]));
        String abi=DexSignatures.cached(()->switch(args[0]){case "editor"->audit.editor().name();case "provider"->audit.provider().name();default->throw new IllegalArgumentException("Unknown role");});
        if(!abi.equals(args[1]))throw new AssertionError("Expected "+args[1]+", measured "+abi);
        audit.drawOwners();
        System.out.println("PASS "+args[0]+" "+abi+" | "+String.join("; ",audit.details));
    }
    private void drawOwners() {
        for (String root : List.of(CLOCK, "Lcom/samsung/android/uniform/widget/ClockNonePaddingTextView;")) {
            if (!classes.containsKey(root)) continue;
            List<String> owners = new ArrayList<>();
            String type = root;
            while (type != null && classes.containsKey(type)) {
                if (owners.contains(type)) throw new IllegalStateException("Cyclic draw hierarchy");
                owners.add(type);
                type = classes.get(type).getSuperclass();
            }
            List<String> writers = new ArrayList<>();
            for (String owner : owners) {
                for (String op : List.of("draw", "onDraw", "dispatchDraw")) {
                    for (Method method : methods(owner, op, "V", List.of("Landroid/graphics/Canvas;"), false)) {
                        boolean forwards = calls(method).stream().anyMatch(call ->
                                call.endsWith("->" + op + "(Landroid/graphics/Canvas;)V"));
                        writers.add(owner + op + (forwards ? "+" : ""));
                    }
                }
            }
            details.add((root.equals(CLOCK) ? "clockDraw=" : "glyphDraw=") + writers + " base=" + type);
        }
    }

    private EditorAbi editor() throws Exception {
        one(methods("Lcom/samsung/android/app/dressroom/data/profile/wallpaper/EditorData;", "getWhich", "I", List.of(), false).size(), "wallpaper HOME/LOCK target getter");
        var bodies=DexSignatures.read(apk,Set.of("onClockTypeChanged: ","panelView","Start save.","checkSaveCondition","save condition is false.","OnSaveListener Done. ","Save done. Finish the Activity.","Save completed = ","EnableWeatherInfoUseCase"));
        var create=ContractChecks.unique(bodies.stream()
                .filter(b->b.anchors().containsKey("onClockTypeChanged: ") && (b.access()&8)==0 && b.result().equals("V")
                        && (b.parameters().equals(List.of("Landroid/view/ViewGroup;",CLOCK_DATA))
                            || b.parameters().equals(List.of("Landroid/widget/FrameLayout;",CLOCK_DATA)))
                        && fields(b.owner(),"Ljava/lang/ref/WeakReference;")==1)
                .toList(),"editor controller preview creation");
        var factory=bodies.stream().filter(b->b.owner().equals(create.owner()) && b.anchors().containsKey("panelView")
                && b.parameters().isEmpty() && b.result().equals("Landroid/view/View;")).toList();
        boolean modern=false;
        {
            for(var field:type(create.owner()).getInstanceFields()) {
                var helper=classes.get(field.getType());if(helper==null)continue;
                if(fields(helper.getType(),CLOCK_VIEW)>0 && methods(helper.getType(),null,"V",List.of(CLOCK_VIEW),false).size()>0)modern=true;
            }
        }
        // NativeTabs has checked named fast paths before the early/revised body resolvers.
        // panelView alone is shared with 8.5 and cannot identify the 8.0 contract.
        String tabs="Lcom/google/android/material/tabs/TabLayout;";
        String oldTab="Lcom/google/android/material/tabs/TabLayout$g;";
        String oldListener="Lcom/google/android/material/tabs/TabLayout$d;";
        boolean namedLegacy=classes.containsKey(oldTab) && classes.containsKey(oldListener)
                && (type(oldListener).getAccessFlags()&0x200)!=0
                && has(tabs,"g0",oldTab,List.of())
                && has(oldTab,"C",oldTab,List.of("Ljava/lang/CharSequence;"))
                && has(tabs,"D","V",List.of(oldTab,"Z")) && has(tabs,"A","V",List.of(oldListener))
                && has(tabs,"r0","V",List.of()) && has(oldTab,"o","I",List.of());
        boolean namedModern=false;
        for(var method:type(tabs).getMethods())
            if(method.getName().equals("p") && method.getParameterTypes().isEmpty()
                    && (method.getAccessFlags()&(8|0x40))==0
                    && method.getReturnType().startsWith("Lcom/google/android/material/tabs/")) {
                String tab=method.getReturnType(), listener="Lcom/google/android/material/tabs/c;";
                if(classes.containsKey(tab) && classes.containsKey(listener)
                        && (type(listener).getAccessFlags()&0x200)!=0
                        && has(tab,"b","V",List.of("Ljava/lang/CharSequence;"))
                        && has(tabs,"f","V",List.of(tab,"Z")) && has(tabs,"d","V",List.of(listener))
                        && has(tabs,"t","V",List.of()))
                    for(var field:type(tab).getInstanceFields())
                        if(field.getName().equals("d") && field.getType().equals("I"))namedModern=true;
            }
        boolean earlyTabs=!namedLegacy && !namedModern && factory.size()==1;
        EditorAbi abi=EditorAbi.select(earlyTabs,create.parameters().get(0).equals("Landroid/view/ViewGroup;"),
                create.parameters().get(0).equals("Landroid/widget/FrameLayout;"),modern);
        // Save is required on every editor generation, independent of optional blur/detector SDKs.
        var begin=ContractChecks.unique(bodies.stream().filter(b->b.matches("Start save.")
                && (b.anchors().containsKey("checkSaveCondition") || b.anchors().containsKey("save condition is false.")))
                .toList(),"save batch entry");
        if(!begin.anchors().containsKey("checkSaveCondition"))
            one(bodies.stream().filter(b->b.owner().equals(begin.owner()) && b.parameters().isEmpty()
                    && b.result().equals("Z") && (b.access()&8)==0 && b.anchors().containsKey("checkSaveCondition")
                    && begin.calls().stream().anyMatch(c->!c.isStatic() && c.owner().equals(b.owner())
                            && c.name().equals(b.name()) && c.parameters().isEmpty() && c.result().equals("Z")))
                    .count(),"separate save validation helper");
        var completion=bodies.stream().filter(b->b.matches("OnSaveListener Done. ","Save done. Finish the Activity.")).toList();
        if(completion.isEmpty())completion=bodies.stream().filter(b->b.owner().equals(begin.owner())
                && (b.access()&8)==0 && b.result().equals("V") && b.parameters().size()==1
                && b.parameters().get(0).startsWith("L") && b.anchors().keySet().containsAll(Set.of("Save done. Finish the Activity.","Save completed = ")))
                .filter(b->b.reads().stream().anyMatch(r->r.field().owner().equals(begin.owner()) && r.field().type().equals("I")
                        && r.offset()<b.anchors().get("Save done. Finish the Activity.")
                        && b.writes().stream().anyMatch(w->w.field().equals(r.field()) && w.offset()<b.anchors().get("Save done. Finish the Activity."))))
                .toList();
        ContractChecks.unique(completion,"final save completion");
        var weatherArgs=abi==EditorAbi.EARLY || abi==EditorAbi.LEGACY ? List.of("Z") : List.of("Z","Z");
        var weatherOwners=new LinkedHashSet<String>();
        for(var body:bodies)
            if(body.anchors().containsKey("EnableWeatherInfoUseCase")
                    && methods(body.owner(),null,"V",weatherArgs,false).size()==1)weatherOwners.add(body.owner());
        ContractChecks.unique(new ArrayList<>(weatherOwners),"weather use case instance contract");
        type("Lcom/google/android/material/tabs/TabLayout;");
        if (!hasResourceName("preview_menu_icon_effect_enable"))
            throw new AssertionError("Missing preview_menu_icon_effect_enable resource");
        auditWidgetEditor(abi);
        auditShortcutEditor();
        details.add("controller/save-entry/save-completion unique");
        details.add("weather use-case signature unique");
        details.add("tabs="+(namedLegacy?"validated legacy contract":namedModern?"validated reference contract":"structural early/revised resolver"));
        details.add("modern Object Capture SDK="+classes.containsKey("Lcom/samsung/android/app/sdk/deepsky/objectcapture/ObjectCaptureProvider;"));
        if(abi==EditorAbi.EARLY) auditEarlyDepth();
        return abi;
    }

    private void auditEarlyDepth() {
        String sdk="Lcom/samsung/android/app/sdk/deepsky/wallpaper/";
        String provider=sdk+"WallpaperProvider;", capture=sdk+"objectcapture/ObjectCapture;";
        String impl=sdk+"objectcapture/ObjectCaptureImpl;", result=sdk+"objectcapture/ObjectResult;";
        String info=sdk+"objectcapture/ObjectInfo;";
        one(methods(provider,"with",provider,List.of("Landroid/content/Context;"),true).size(),"8.0 depth provider factory");
        one(methods(provider,"getObjectCapture",capture,List.of(),false).size(),"8.0 depth provider capture");
        for(String lifecycle:List.of("init","release")) {
            one(methods(capture,lifecycle,"V",List.of(),false).size(),"8.0 capture "+lifecycle);
            one(methods(impl,lifecycle,"V",List.of(),false).size(),"8.0 capture implementation "+lifecycle);
        }
        one(methods(capture,"isObjectCaptureSupported","Z",List.of(),false).size(),"8.0 capture support query");
        one(methods(capture,"capture",result,List.of("Landroid/graphics/Bitmap;"),false).size(),"8.0 bitmap capture");
        one(methods(result,"isCaptured","Z",List.of(),false).size(),"8.0 capture result status");
        one(methods(result,"getOutput",info,List.of(),false).size(),"8.0 primary subject");
        one(methods(result,"getObjects","Ljava/util/List;",List.of(),false).size(),"8.0 subject list");
        one(methods(info,"getObjBitmap","Landroid/graphics/Bitmap;",List.of(),false).size(),"8.0 subject bitmap");
        one(methods(info,"getBoundRect","Landroid/graphics/Rect;",List.of(),false).size(),"8.0 subject bounds");
        for(String requirement:List.of("CLASS_LOCK:Ljava/lang/Object;","IS_INIT_STATE:Ljava/util/concurrent/atomic/AtomicBoolean;")) {
            int separator=requirement.indexOf(':');
            long count=0;
            for(var field:type(impl).getStaticFields())
                if(field.getName().equals(requirement.substring(0,separator))
                        && field.getType().equals(requirement.substring(separator+1)))count++;
            one(count,"8.0 depth session "+requirement);
        }
        String crop="Lcom/samsung/android/app/dressroom/presentation/preview/widget/CropImageView;";
        one(methods(crop,"getOriginalDrawable","Landroid/graphics/drawable/BitmapDrawable;",List.of(),false).size(),"8.0 crop original drawable");
        one(methods(crop,"getDrawableBounds","Landroid/graphics/RectF;",List.of(),false).size(),"8.0 crop bounds");
        details.add("8.0 depth factory/result/session/crop contracts verified");
    }

    private void auditWidgetEditor(EditorAbi abi) throws Exception {
        List<ClassDef> panels=new ArrayList<>();
        for(var candidate:classes.values()) {
            if(!methods(candidate.getType(),"setAnchorStateSupported","V",List.of("Z"),false).isEmpty()
                    && !methods(candidate.getType(),"setInnerFooterView","V",List.of("Landroid/view/View;"),false).isEmpty()) {
                panels.add(candidate);
            }
        }
        var panel=ContractChecks.unique(panels,"widget editor panel host");
        var footer=ContractChecks.unique(methods(panel.getType(),"setInnerFooterView","V",List.of("Landroid/view/View;"),false),"panel footer setter");
        Set<String> footerReads=new LinkedHashSet<>();
        var footerBody=footer.getImplementation();
        if(footerBody!=null) {
            for(var ins:footerBody.getInstructions()) {
                if(ins instanceof ReferenceInstruction ref && ref.getReference() instanceof FieldReference fr) {
                    if(fr.getDefiningClass().equals(panel.getType()) && fr.getType().equals("Z"))footerReads.add(fr.getName());
                }
            }
        }
        if(footerReads.size()!=1)throw new AssertionError("Expected one nested scroll flag read in setInnerFooterView, found "+footerReads);
        String nestedScrollField=footerReads.iterator().next();
        Set<String> anchorWrites=new LinkedHashSet<>();
        for(var body:DexSignatures.read(apk,Set.of("allowNestedScroll: ","allowNestedScroll: false"))) {
            for(var write:body.writes()) {
                if(write.field().owner().equals(panel.getType()) && write.field().type().equals("Z"))anchorWrites.add(write.field().name());
            }
        }
        if(anchorWrites.size()!=1 || !anchorWrites.contains(nestedScrollField))
            throw new AssertionError("Nested scroll write/read mismatch on "+panel.getType()+": writes="+anchorWrites+" reads="+footerReads);
        details.add("panel nestedScroll="+panel.getType()+"."+nestedScrollField);

        String assist="Lcom/samsung/android/lockscreen/editor/item/domain/entity/item/clock/ClockAssistData;";
        String alignType="Lcom/samsung/android/clockpack/plugins/briefwidget/WidgetAlignType;";
        one(methods(assist,"getWidgetAlignType",alignType,List.of(),false).size(),"clock assist widgetAlignType");
        int alignValueCount=methods(assist,"getWidgetAlignTypeValue",alignType,List.of(),false).size();
        if(abi==EditorAbi.EARLY || abi==EditorAbi.LEGACY) {
            if(alignValueCount>1)throw new AssertionError("Unexpected getWidgetAlignTypeValue overloads: "+alignValueCount);
        } else {
            one(alignValueCount,"clock assist widgetAlignTypeValue");
        }
        details.add("widgetAlignValue="+(alignValueCount==1));

        String widgetSize="Lcom/samsung/android/lockscreen/editor/item/domain/entity/item/widget/WidgetSizeData;";
        for(String setter:List.of("setContainerWidth","setContainerHeight","setDisableHeight","setWidgetUnitSize","setWidgetSideMargin"))
            one(methods(widgetSize,setter,"V",List.of("I"),false).size(),"widget size "+setter);

        String widgetData="Lcom/samsung/android/lockscreen/editor/item/domain/entity/item/widget/WidgetData;";
        if(abi==EditorAbi.EARLY || abi==EditorAbi.LEGACY)
            one(methods(widgetData,"isEditableAlign","Z",List.of(),false).size(),"widget data isEditableAlign");
        else
            one(methods(widgetData,"setEditableAlign","V",List.of("Z"),false).size(),"widget data setEditableAlign");
        String gridData="Lcom/samsung/android/lockscreen/editor/item/domain/entity/item/widget/WidgetGridData;";
        one(methods(gridData,"getCol","I",List.of(),false).size(),"widget grid getCol");
        one(methods(gridData,"getRow","I",List.of(),false).size(),"widget grid getRow");
        one(methods(gridData,"setCol","V",List.of("I"),false).size(),"widget grid setCol");
        one(methods(gridData,"setRow","V",List.of("I"),false).size(),"widget grid setRow");
        String deviceType="Lcom/samsung/android/lockscreen/editor/item/domain/entity/system/DeviceType;";
        one(methods(deviceType,"isTablet","Z",List.of(),false).size(),"deviceType isTablet");
        int multiFold=methods(deviceType,"isMultiFoldMain","Z",List.of(),false).size();
        if(multiFold>1)throw new AssertionError("Unexpected DeviceType.isMultiFoldMain overloads: "+multiFold);
        String uiMode="Lcom/samsung/android/lockscreen/editor/item/domain/entity/preview/UIMode;";
        one(methods(uiMode,"isLockScreen","Z",List.of(),false).size(),"uiMode isLockScreen");
        one(methods(uiMode,"isSubGridModule","Z",List.of(),false).size(),"uiMode isSubGridModule");
        type("Lcomsamsung/android/lockscreen/editor/item/presentation/component/item/widget/widgetlist/WidgetListGridLayoutManager;");
        var storeBodies=DexSignatures.read(apk,Set.of("WidgetListStoreRepositoryImpl"));
        Set<String> storeOwners=new LinkedHashSet<>();
        for(var body:storeBodies) {
            if((type(body.owner()).getAccessFlags()&0x600)==0)storeOwners.add(body.owner());
        }
        one(storeOwners.size(),"WidgetListStoreRepositoryImpl");
        String storeOwner=storeOwners.iterator().next();
        one(methods(storeOwner,null,"Z",List.of("Ljava/util/List;",gridData,"I","I"),false).size(),"widget list space check");
        var updateRawBodies=DexSignatures.read(apk,Set.of("updateRawModuleInfoList: list=")).stream()
                .filter(b->b.owner().equals(storeOwner) && (b.access()&8)==0 && b.result().equals("V")
                        && b.parameters().equals(List.of("Ljava/util/List;")))
                .count();
        one(updateRawBodies,"widget list updateRawModuleInfoList");
        details.add("widget editor icon/panel/size/grid/picker contracts verified (multiFold="+(multiFold==1)+")");
    }

    private void auditShortcutEditor() throws Exception {
        String shortcutData="Lcom/samsung/android/lockscreen/editor/item/domain/entity/item/shortcut/ShortcutData;";
        String uiMode="Lcom/samsung/android/lockscreen/editor/item/domain/entity/preview/UIMode;";
        one(methods(shortcutData,"getPackageName","Ljava/lang/String;",List.of(),false).size(),"shortcutData getPackageName");
        one(methods(shortcutData,"getActivityName","Ljava/lang/String;",List.of(),false).size(),"shortcutData getActivityName");
        if(methods(shortcutData,"getShortcutType","Lcom/samsung/android/lockscreen/editor/item/domain/entity/item/shortcut/ShortcutType;",List.of(),false).size()!=1)
            throw new AssertionError("Missing ShortcutData.getShortcutType");
        one(methods(shortcutData,"isMonotoneIcon","Z",List.of(),false).size(),"shortcutData isMonotoneIcon");
        one(methods(shortcutData,"setMonotoneIcon","V",List.of("Z"),false).size(),"shortcutData setMonotoneIcon");
        one(methods(shortcutData,"setIcon","V",List.of("Landroid/graphics/drawable/Drawable;"),false).size(),"shortcutData setIcon");

        String themeRepo=uniqueConcreteOwner(Set.of("IsIconThemeAppliedSettingRepositoryImpl","current_sec_appicon_theme_package"),"IsIconThemeAppliedSettingRepositoryImpl");
        one(methods(themeRepo,null,"Ljava/lang/Boolean;",List.of(),false).size(),"isIconThemeApplied readBoolean");

        String iconRepo=uniqueConcreteOwner(Set.of("ShortcutIconRepositoryImpl"),"ShortcutIconRepositoryImpl");
        one(methods(iconRepo,null,"V",List.of(shortcutData),false).size(),"shortcutIconRepository loadIcon");
        one(fields(iconRepo,"Landroid/content/Context;"),"shortcutIconRepository context field");

        String decoRepo=uniqueConcreteOwner(Set.of("ShortcutIconDecoRepositoryImpl"),"ShortcutIconDecoRepositoryImpl");
        one(methods(decoRepo,null,"V",List.of(shortcutData,uiMode,"Z"),false).size(),"shortcutIconDecoRepository updateIcon");
        one(fields(decoRepo,"Landroid/content/Context;"),"shortcutIconDecoRepository context field");

        String refreshUc=uniqueConcreteOwner(Set.of("RefreshShortcutUseCase"),"RefreshShortcutUseCase");
        one(methods(refreshUc,null,"V",List.of(),false).size(),"refreshShortcutUseCase invoke");
        details.add("shortcuts=ok");
    }

    private String uniqueConcreteOwner(Set<String> anchors,String role) throws Exception {
        Map<String,Set<String>> byOwner=new LinkedHashMap<>();
        for(var body:DexSignatures.read(apk,anchors)) {
            if((type(body.owner()).getAccessFlags()&0x600)==0) {
                byOwner.computeIfAbsent(body.owner(),k->new LinkedHashSet<>()).addAll(body.anchors().keySet());
            }
        }
        Set<String> owners=new LinkedHashSet<>();
        for(var entry:byOwner.entrySet()) {
            if(entry.getValue().containsAll(anchors))owners.add(entry.getKey());
        }
        one(owners.size(),role);
        return owners.iterator().next();
    }

    private boolean hasResourceName(String name) throws Exception {
        byte[] needle=name.getBytes(StandardCharsets.UTF_8);
        try(var zip=new ZipFile(apk)) {
            for(var entry:Collections.list(zip.entries()))
                if(entry.getName().contains(name))return true;
            var arsc=zip.getEntry("resources.arsc");
            if(arsc==null)return false;
            byte[] data;
            try(var input=zip.getInputStream(arsc)){data=input.readAllBytes();}
            outer:
            for(int i=0;i<=data.length-needle.length;i++) {
                for(int j=0;j<needle.length;j++)if(data[i+j]!=needle[j])continue outer;
                return true;
            }
            return false;
        }
    }
    private ClockAbi provider() throws Exception {
        if(classes.containsKey(ModuleClockBinding.MODULE)) {
            var install=ContractChecks.unique(methods(ModuleClockBinding.MODULE,"setClockType","V",
                    List.of("I",CLOCK_VIEW),false),"module clock installation");
            var body=ContractChecks.unique(DexSignatures.read(apk,Set.of("setClockType: "))
                    .stream().filter(b->b.owner().equals(ModuleClockBinding.MODULE)
                            && b.name().equals(install.getName())
                            && b.parameters().equals(List.of("I",CLOCK_VIEW))).toList(),"module clock body");
            ModuleClockBinding.select(body);
            details.add("module inner renderer=verified native installation write");
        }
        var setter=ContractChecks.unique(methods(CLOCK,"setFontType","V",List.of(FONT),false),"font setter");
        var calls=new LinkedHashSet<String>(calls(setter));
        for(var inner:methods(CLOCK,"setFontTypeInternal","V",List.of(FONT),false))
            if(calls.contains(key(inner)))calls.addAll(calls(inner));
        var providerBodies=DexSignatures.read(apk,Set.of(NORMALIZER,MediaExpansionBinding.PAGE_LOG));
        var candidates=providerBodies.stream()
                .filter(b->b.anchors().containsKey(NORMALIZER) && (b.access()&8)!=0 && b.result().equals("Ljava/util/List;")
                        && (b.parameters().equals(List.of("Ljava/util/List;"))
                            || b.parameters().equals(List.of("I",FONT,"Ljava/util/List;"))
                            || b.parameters().equals(List.of("I",FONT,"Ljava/util/List;","Ljava/lang/Float;"))))
                .filter(b->calls.contains(b.owner()+"->"+b.name()+"("+String.join("",b.parameters())+")"+b.result()))
                .toList();
        ClockAbi abi;
        if(candidates.isEmpty()) {
            if(!methods(CLOCK,"setMediaExpanded","V",List.of("Z"),false).isEmpty())throw new AssertionError("Missing modern/legacy normalizer");
            one(methods(CLOCK,"startSpringAnimation","V",List.of(FONT),false).size(),"native heights spring");
            one(methods(FONT,"getFontHeights","Ljava/util/List;",List.of(),false).size(),"native heights data");
            abi=ClockAbi.NATIVE_HEIGHTS;
        } else abi=ClockAbi.normalized(ContractChecks.unique(candidates,"called height normalizer").parameters().size());
        one(fields(CLOCK,FONT),"stored font data");
        one(methods(CLOCK,null,"V",List.of(FONT),false).stream().filter(m->!Set.of("setFontType","setFontTypeInternal","startSpringAnimation").contains(m.getName())).count(),"font renderer");
        one(methods(CLOCK,null,"V",List.of(SHADOW),false).stream().filter(m->!m.getName().equals("setShadowStyle")).count(),"shadow refresh");
        one(methods(CLOCK,"setDozeAmount","V",List.of("F"),false).size(),"doze progress");
        one(methods(CLOCK,"setDozing","V",List.of("Z"),false).size(),"doze endpoint");
        String measures="Lcom/samsung/android/clockpack/plugins/clock/StretchMeasureData;";
        one(methods(CLOCK,"getStretchMeasureData",measures,List.of(),false).size(),"manual glyph measurements");
        for(String getter:List.of("getMinRects","getMaxRects","getDefaultRects"))
            one(methods(measures,getter,"Ljava/util/List;",List.of(),false).size(),"manual "+getter);
        one(methods(FONT,"getFontHeights","Ljava/util/List;",List.of(),false).size(),"manual glyph heights");
        details.add("height call-site/font-render/shadow/doze unique");
        details.add("manual stretch measurements/heights present");
        details.add("native clock glass="+!methods(CLOCK,"setClockTextBlur","V",List.of(),false).isEmpty());
        if(!abi.legacy) {
            String page="Lcom/samsung/android/app/facewidget/pages/clock/FaceWidgetClockPage;";
            var observer=ContractChecks.unique(providerBodies.stream()
                    .filter(b->b.anchors().containsKey(MediaExpansionBinding.PAGE_LOG)
                            && b.calls().stream().anyMatch(c->c.owner().equals(CLOCK) && c.name().equals("setMediaExpanded")))
                    .toList(),"clock page media observer");
            var expanded=MediaExpansionBinding.pageExpandedMember(observer,page,CLOCK);
            long declarations=0;
            for(var field:type(page).getInstanceFields())
                if(field.getName().equals(expanded.name()) && field.getType().equals("Z"))declarations++;
            one(declarations,"clock page media expansion field");
            details.add("clock page media transition state unique");
        }
        String controller="Lcom/samsung/android/app/facewidget/complication/ComplicationWidgetPluginController;";
        boolean suspend=classes.containsKey(controller)
                && methods(controller,"applyWidgetLayout","Ljava/lang/Object;",List.of("Lcom/samsung/android/app/facewidget/complication/WidgetIdList;","Z","Lkotlin/coroutines/Continuation;"),false).size()==1
                && methods(controller,"applyComplicationRefresh","Ljava/lang/Object;",List.of("Lkotlin/coroutines/Continuation;"),false).size()==1;
        details.add("suspend widget layout="+suspend);
        auditWidgetProvider(abi);
        String plugin="Lcom/samsung/android/app/aodservice/plugin/PluginAODImpl;";
        if(classes.containsKey(plugin)) {
            boolean ambient=methods(plugin,"onDreamingStarted","Z",List.of("Landroid/view/ViewGroup;","Lcom/android/systemui/plugins/aod/PluginAODSystemUIConfiguration;"),false).size()==1
                    && methods(plugin,"onDreamingStopped","V",List.of(),false).size()==1
                    && methods(plugin,"onDestroy","V",List.of(),false).size()==1
                    && methods(plugin,"setIsDozing","V",List.of("Z","Z"),false).size()==1
                    && methods(plugin,"onDozeAmountChanged","V",List.of("F","F"),false).size()==1;
            details.add("ambient session="+(ambient?"named plugin ABI":"platform-only fallback (plugin ABI differs)"));
            if(ambient) {
                var dreams=DexSignatures.read(apk,Set.of("onDreamingStarted()",AodDreamSessionBinding.ALREADY_STARTED));
                var start=ContractChecks.unique(dreams.stream().filter(body->body.owner().equals(plugin)
                        && body.name().equals("onDreamingStarted")).toList(),"Plugin dream entry");
                var nativeStarts=dreams.stream().filter(body->body.anchors().containsKey(AodDreamSessionBinding.ALREADY_STARTED)
                        && start.calls().stream().anyMatch(call->!call.isStatic() && call.owner().equals(body.owner())
                                && call.name().equals(body.name()) && call.parameters().equals(body.parameters())
                                && call.result().equals(body.result()))).toList();
                if(nativeStarts.isEmpty())details.add("deferred dream=unavailable (result-only fallback)");
                else {
                    var boundary=AodDreamSessionBinding.select(start,ContractChecks.unique(nativeStarts,"Native dream entry"));
                    for(var member:List.of(boundary.owner(),boundary.started()))
                        one(java.util.stream.StreamSupport.stream(type(member.owner()).getInstanceFields().spliterator(),false)
                                .filter(field->field.getName().equals(member.name()) && field.getType().equals(member.type())).count(),
                                "Native dream-session member");
                    details.add("deferred dream=native session flag validated");
                }
            }
        }else details.add("ambient session=platform-only fallback (no plugin)");
        var positionBodies=DexSignatures.read(apk,AodPositionContract.ANCHORS);
        if(positionBodies.isEmpty())details.add("native AOD positions=unavailable (existing geometry fallback)");
        else {
            var position=AodPositionContract.select(positionBodies);
            details.add("native AOD positions=validated batch/component callbacks");
        }
        String mediaCard="Lcom/samsung/android/app/facewidget/presentation/NowBarMediaCardView;";
        String auxiliary="Lcom/samsung/android/app/facewidget/FaceWidgetNotificationController;";
        if(classes.containsKey(auxiliary)) {
            one(methods(auxiliary,"createFullScreenView","V",List.of("Landroid/view/View;"),false).size(),
                    "native media auxiliary page entry");
            details.add("Buds/output page=named fullscreen entry validated");
        }else details.add("Buds/output page=unavailable (native fallback)");
        var thumbnails=DexSignatures.read(apk,Set.of("card icon is null")).stream()
                .filter(body->body.owner().equals(mediaCard)).toList();
        if(!thumbnails.isEmpty()) {
            long compact=thumbnails.stream().filter(OneUi9MediaBinding::isCompactArtworkBody).count();
            if(abi==ClockAbi.FONT_HEIGHTS || compact>0) {
                one(compact,"compact artwork binding");
                details.add("compact artwork=validated native icon/previous-image binder");
            }else details.add("compact artwork=not enabled on this Android 16 ABI");
        }else details.add("compact artwork=no matching native binder (optional)");
        return abi;
    }
    private void auditWidgetProvider(ClockAbi abi) throws Exception {
        String comp="Lcom/samsung/android/app/facewidget/complication/";
        String sizeMgr=comp+"ComplicationWidgetSizeManager;";
        String display="Lcom/samsung/android/clockpack/plugins/briefwidget/WidgetDisplayType;";
        String align="Lcom/samsung/android/clockpack/plugins/briefwidget/WidgetAlignType;";
        if(abi==ClockAbi.NATIVE_HEIGHTS) {
            String controller=comp+"ComplicationWidgetPluginController;";
            one(methods(controller,"requestAODState","V",List.of("Z"),false).size(),"8.0 widget AOD update");
            one(methods(controller,"refreshGridLayout","V",List.of(align),false).size(),"8.0 widget realignment");
            if(!hasField(controller,"dozing","Z"))throw new AssertionError("Missing 8.0 widget doze state");
            details.add("8.0 widget alignment/AOD callbacks verified");
        }
        if(!hasField(sizeMgr,"_scaleFactor","F"))throw new AssertionError("Missing _scaleFactor on "+sizeMgr);
        one(methods(sizeMgr,"getColumn","I",List.of(),false).size(),"size getColumn");
        one(methods(sizeMgr,"getRow","I",List.of(),false).size(),"size getRow");
        one(methods(sizeMgr,"isBiggerSize","Z",List.of(),false).size(),"size isBiggerSize");
        one(methods(sizeMgr,"getPadding","F",List.of(),false).size(),"size getPadding");
        one(methods(sizeMgr,"getUnitSize","F",List.of(),false).size(),"size getUnitSize");
        one(methods(sizeMgr,"getCellWidth","F",List.of(),false).size(),"size getCellWidth");
        one(methods(sizeMgr,"init","V",List.of(display),false).size(),"size init");

        String grid=comp+"ComplicationGridUIController;";
        int reconf0=methods(grid,"reconfigureGridLayout","V",List.of(),false).size();
        int reconf1=methods(grid,"reconfigureGridLayout","V",List.of("Z"),false).size();
        one(reconf0+reconf1,"grid reconfigureGridLayout");
        one(methods(grid,"isLargeScreenWidget","Z",List.of(),false).size(),"grid isLargeScreenWidget");
        one(methods(grid,"sendAppWidgetOptions","V",List.of("I","I","I"),false).size(),"grid sendAppWidgetOptions");
        one(methods(grid,"forEachWidgetView","V",List.of("Ljava/util/function/Consumer;"),false).size(),"grid forEachWidgetView");
        one(methods(grid,"updateClockColor","V",List.of("I"),false).size(),"grid updateClockColor");
        one(methods(grid,"animateOffsetX","V",List.of("Z"),false).size(),"grid animateOffsetX");

        boolean createAwait=false;
        if(abi!=ClockAbi.NATIVE_HEIGHTS) {
            one(methods(grid,"getWidthSizePx","Landroid/util/SizeF;",List.of("I","I"),false).size(),"grid getWidthSizePx");
            one(methods(grid,"setUpWidgetSizeTable","V",List.of(),false).size(),"grid setUpWidgetSizeTable");

            String anim=comp+"ComplicationAnimationManager;";
            if(!hasField(anim,"widgetSizeManager",sizeMgr))throw new AssertionError("Missing widgetSizeManager on "+anim);
            one(methods(anim,"calculateOffsetX","F",List.of("I","I","I",align,"Z"),false).size(),"anim calculateOffsetX");
            one(methods(anim,"animateOffset","V",List.of("Landroid/view/View;","I","I","I",align,"Z","Z"),false).size(),"anim animateOffset");

            String factory=comp+"ComplicationWidgetFactory;";
            String resType=comp+"ComplicationWidgetFactory$WidgetCreationResult;";
            String modInfo="Lcom/samsung/android/clockpack/plugins/clock/module/ModuleInfo;";
            String bgInfo="Lcom/samsung/android/clockpack/plugins/briefwidget/WidgetBackgroundInfo;";
            String facade="Lcom/samsung/android/clockpack/plugins/appwidget/IAppWidgetFacade;";
            if(!hasField(factory,"widgetSizeManager",sizeMgr))throw new AssertionError("Missing widgetSizeManager on "+factory);
            one(methods(resType,"getDbWidgetId","I",List.of(),false).size(),"result getDbWidgetId");
            one(methods(resType,"getWidgetView","Landroid/view/View;",List.of(),false).size(),"result getWidgetView");
            int cw4=methods(factory,"createWidget",resType,List.of(modInfo,display,bgInfo,facade),false).size();
            int cw5=methods(factory,"createWidget",resType,List.of("Landroid/content/Context;",modInfo,display,bgInfo,facade),false).size();
            one(cw4+cw5,"factory createWidget");
            int awaitCount=0;
            for(var m:type(factory).getMethods()) {
                if((m.getAccessFlags()&0x40)==0 && m.getName().equals("createWidgetAwait") && m.getReturnType().equals("Ljava/lang/Object;")) {
                    var params=m.getParameterTypes();
                    if((params.size()==5 || params.size()==6) && params.get(params.size()-1).equals("Lkotlin/coroutines/Continuation;"))
                        awaitCount++;
                }
            }
            if(awaitCount>1)throw new AssertionError("Ambiguous createWidgetAwait overloads: "+awaitCount);
            createAwait=awaitCount==1;
        }

        String host=comp+"ComplicationWidgetHostViewContainer;";
        for(String req:List.of("blurView:Landroid/view/View;","dimView:"+comp+"ComplicationDimView;","previewDimView:Landroid/view/View;",
                "darkAmount:F","radius:F","showWallpaperOnAOD:Z","enableBlur:Z","musicExpandState:Z")) {
            int sep=req.indexOf(':');
            if(!hasField(host,req.substring(0,sep),req.substring(sep+1)))
                throw new AssertionError("Missing field "+req+" on "+host);
        }
        one(methods(host,"initConfigurationValues","V",List.of(),false).size(),"host initConfigurationValues");
        one(methods(host,"setCellRoundLayoutParams","V",List.of("Landroid/view/View;"),false).size(),"host setCellRoundLayoutParams");
        one(methods(host,"refreshBlur","V",List.of("F"),false).size(),"host refreshBlur");
        one(methods(host,"setPreviewBGVisible","V",List.of(),false).size(),"host setPreviewBGVisible");
        one(methods(host,"updatePreviewBGColor","V",List.of("I"),false).size(),"host updatePreviewBGColor");
        one(methods(host,"removePreviewDimBG","V",List.of("Z"),false).size(),"host removePreviewDimBG");
        one(methods(host,"addDimBackground","V",List.of("I","D"),false).size(),"host addDimBackground");
        boolean redTrans=hasField(host,"reduceTransparencyEnabled","Z");
        if(redTrans) {
            one(methods(host,"updateComplicationContentColorForReduceTransparency","V",List.of(),false).size(),"host updateComplicationContentColorForReduceTransparency");
        }
        int blendCount=methods(host,"startPresetBlend","V",List.of(comp+"WidgetBlurType;"),false).size();
        if(blendCount>1)throw new AssertionError("Ambiguous startPresetBlend: "+blendCount);

        String bg=comp+"ComplicationWidgetBackgroundDecorator;";
        one(methods(bg,"getAODDimColor","Ljava/lang/Integer;",List.of("Ljava/lang/String;"),false).size(),"bg getAODDimColor");
        int noBlur=methods(bg,"notSupportBlurBg","Z",List.of("Lcom/samsung/android/clockpack/plugins/appwidget/SharedWidgetInfo;"),false).size();
        if(abi==ClockAbi.NATIVE_HEIGHTS) {
            if(noBlur>1)throw new AssertionError("Unexpected notSupportBlurBg count: "+noBlur);
            if(noBlur==0) {
                String info="Lcom/samsung/android/clockpack/plugins/appwidget/SharedWidgetInfo;";
                one(methods(grid,"notSupportBlurBg","Z",List.of(info),false).size(),"8.0 grid camera exclusion");
                one(methods(info,"getComponentName","Ljava/lang/String;",List.of(),false).size(),"8.0 camera component");
                if(!hasField(grid,"context","Landroid/content/Context;"))throw new AssertionError("Missing grid context");
                if(methods(grid,"addModuleInfo","V",List.of("Lcom/samsung/android/clockpack/plugins/clock/module/ModuleInfo;",
                        "Z","Lcom/samsung/android/clockpack/plugins/briefwidget/WidgetBackgroundInfo;"),false)
                        .stream().noneMatch(m -> calls(m).contains(grid+"->notSupportBlurBg("+info+")Z")))
                    throw new AssertionError("8.0 widget creation no longer checks the grid exclusion");
            }
        } else {
            one(noBlur,"bg notSupportBlurBg");
        }
        String swInfo="Lcom/samsung/android/clockpack/plugins/appwidget/SharedWidgetInfo;";
        String bgInfo="Lcom/samsung/android/clockpack/plugins/briefwidget/WidgetBackgroundInfo;";
        String dimInfo="Lcom/samsung/android/clockpack/plugins/briefwidget/WidgetDimInfo;";
        one(methods(dimInfo,"getClockColor","I",List.of(),false).size(),"dimInfo getClockColor");
        one(methods(dimInfo,"getWallpaperBrightness","D",List.of(),false).size(),"dimInfo getWallpaperBrightness");
        one(methods(dimInfo,"isPreview","Z",List.of(),false).size(),"dimInfo isPreview");
        int apply3=methods(bg,"applyBackground","Landroid/view/View;",List.of("Landroid/view/View;",swInfo,bgInfo),false).size();
        int apply4=methods(bg,"applyBackground","Landroid/view/View;",List.of("Landroid/view/View;",swInfo,bgInfo,display),false).size();
        one(apply3+apply4,"bg applyBackground");
        int update2=methods(bg,"updateBackground","V",List.of(host,bgInfo),false).size();
        int update3=methods(bg,"updateBackground","V",List.of(host,bgInfo,display),false).size();
        one(update2+update3,"bg updateBackground");
        long updateColorCount=0, updatePreviewBgCount=0;
        for(var m:type(bg).getMethods()) {
            if((m.getAccessFlags()&0x48)!=0 || !m.getReturnType().equals("V") || m.getParameterTypes().size()!=2)continue;
            if(m.getName().equals("updateWidgetColor") && m.getParameterTypes().get(1).equals("I"))updateColorCount++;
            else if(m.getName().equals("updateWidgetPreviewBgColor") && m.getParameterTypes().get(0).equals(dimInfo))updatePreviewBgCount++;
        }
        one(updateColorCount,"bg updateWidgetColor");
        one(updatePreviewBgCount,"bg updateWidgetPreviewBgColor");
        var colorFilterBodies=DexSignatures.read(apk,Set.of("applyAppWidgetColorFilter","setAppWidgetColorFilter: color="));
        if(colorFilterBodies.isEmpty())throw new AssertionError("Missing widget color filter anchor");

        String compMgr=comp+"ComplicationManager;";
        one(methods(compMgr,"isInContentBounds","Z",List.of("F","F"),false).size(),"compMgr isInContentBounds");
        String observer=comp+"KeyguardComplicationObserver;";
        String ctrl=comp+"ComplicationWidgetPluginController;";
        if(!hasField(compMgr,"container","Landroid/view/ViewGroup;")
                || !hasField(compMgr,"keyguardComplicationObserver",observer)
                || !hasField(compMgr,"complicationWidgetPluginController",ctrl))
            throw new AssertionError("Missing ComplicationManager container/observer/controller fields");

        long obsBind=0, obsChanged=0;
        for(var m:type(observer).getMethods()) {
            if((m.getAccessFlags()&0x48)!=0 || m.getParameterTypes().size()!=1 || !m.getReturnType().equals("V"))continue;
            if(m.getName().equals("bind"))obsBind++;
            else if(m.getName().equals("onChanged"))obsChanged++;
        }
        one(obsBind,"observer bind");
        one(methods(observer,"unbind","V",List.of(),false).size(),"observer unbind");
        one(obsChanged,"observer onChanged");
        if(!hasField(observer,"container","Landroid/view/ViewGroup;")
                || !hasField(observer,"complicationWidgetPluginController",ctrl))
            throw new AssertionError("Missing KeyguardComplicationObserver fields");

        String kgContainer=comp+"KeyguardComplicationWidgetContainer;";
        one(methods(kgContainer,"getVisibleRect","Landroid/graphics/RectF;",List.of(),false).size(),"kgContainer getVisibleRect");
        one(methods(kgContainer,"getTouchableRect","Landroid/graphics/Rect;",List.of(),false).size(),"kgContainer getTouchableRect");
        one(methods(kgContainer,"containsTouchableRect","Z",List.of("I","I"),false).size(),"kgContainer containsTouchableRect");
        one(methods(kgContainer,"dispatchTouchEvent","Z",List.of("Landroid/view/MotionEvent;"),false).size(),"kgContainer dispatchTouchEvent");

        String compContainer=comp+"ComplicationContainer;";
        one(methods(compContainer,"getTouchableRect","Landroid/graphics/Rect;",List.of(),false).size(),"compContainer getTouchableRect");
        one(methods(compContainer,"containsTouchableRect","Z",List.of("I","I"),false).size(),"compContainer containsTouchableRect");

        String vm=comp+"KeyguardComplicationViewModel;";
        one(methods(vm,"getVisibleRect","Landroid/graphics/RectF;",List.of(),false).size(),"vm getVisibleRect");
        one(methods(vm,"isInContentsArea","Z",List.of("I","I"),false).size(),"vm isInContentsArea");
        if(!hasField(vm,"complicationWidgetPluginController",ctrl))
            throw new AssertionError("Missing KeyguardComplicationViewModel controller field");

        one(methods(ctrl,"dispatchTspEventToWidget","V",List.of("Landroid/view/View;","I","I"),false).size(),"ctrl dispatchTspEventToWidget");
        one(methods(ctrl,"getWakeUpReason","I",List.of(),false).size(),"ctrl getWakeUpReason");
        if(!hasField(ctrl,"container","Landroid/view/ViewGroup;")
                || (!hasField(ctrl,"powerManager","Landroid/os/PowerManager;")
                    && !hasField(ctrl,"powerManagerLazy","Ldagger/Lazy;")))
            throw new AssertionError("Missing ComplicationWidgetPluginController container or PowerManager field");

        var tileBodies=DexSignatures.read(apk,Set.of("SharedAppWidgetFacade","LockscreenInternalTileContentController","TileContent"));
        Set<String> sharedFacades=new LinkedHashSet<>();
        Set<String> tileCtrls=new LinkedHashSet<>();
        Set<String> tileContents=new LinkedHashSet<>();
        for(var body:tileBodies) {
            if(body.anchors().containsKey("SharedAppWidgetFacade")
                    && type(body.owner()).getInterfaces().contains("Lcom/samsung/android/clockpack/plugins/appwidget/IAppWidgetFacade;"))
                sharedFacades.add(body.owner());
            if(body.anchors().containsKey("LockscreenInternalTileContentController")
                    && (type(body.owner()).getAccessFlags()&0x600)==0)
                tileCtrls.add(body.owner());
            if(body.anchors().containsKey("TileContent")
                    && type(body.owner()).getInterfaces().contains("Lcom/samsung/android/clockpack/plugins/tile/ITileContent;")
                    && (type(body.owner()).getAccessFlags()&0x600)==0)
                tileContents.add(body.owner());
        }
        one(sharedFacades.size(),"SharedAppWidgetFacade");
        String sharedFacadeOwner=sharedFacades.iterator().next();
        var catalog=methods(sharedFacadeOwner,"getWidgetList","Ljava/util/List;",List.of(),false);
        one(catalog.size(),"sharedFacade getWidgetList");
        if(abi==ClockAbi.NATIVE_HEIGHTS) {
            Set<FieldReference> reads=new LinkedHashSet<>();
            for(var ins:catalog.get(0).getImplementation().getInstructions())
                if(ins instanceof ReferenceInstruction ref && ref.getReference() instanceof FieldReference field
                        && ins.getOpcode().name().startsWith("IGET")) reads.add(field);
            int paths=0;
            for(var field:type(sharedFacadeOwner).getInstanceFields())
                if(field.getType().equals("Landroid/content/Context;")) paths++;
            if(paths==0) for(var field:reads) {
                if(!sharedFacadeOwner.equals(field.getDefiningClass())
                        || reads.stream().noneMatch(r->r.getDefiningClass().equals(field.getType())))continue;
                for(var nested:type(field.getType()).getInstanceFields())
                    if(nested.getType().equals("Landroid/content/Context;"))paths++;
            }
            one(paths,"8.0 widget catalog context");
            details.add("8.0 internal tile context verified");
        }
        one(methods(sharedFacadeOwner,"enable","I",List.of("Lcom/samsung/android/clockpack/plugins/tile/ITileContent;"),false).size(),"sharedFacade enable(ITileContent)");
        one(methods(sharedFacadeOwner,"enable","I",List.of("Ljava/lang/String;"),false).size(),"sharedFacade enable(String)");
        one(methods(sharedFacadeOwner,"disable","V",List.of("I"),false).size(),"sharedFacade disable");
        one(methods(sharedFacadeOwner,"changeHostIds","V",List.of("[I","I"),false).size(),"sharedFacade changeHostIds");
        one(methods(sharedFacadeOwner,"sendAppWidgetInitOption","V",List.of("I","I"),false).size(),"sharedFacade sendAppWidgetInitOption");
        one(methods(sharedFacadeOwner,"setHostViewListener","V",List.of("I","Landroid/view/View;"),false).size(),"sharedFacade setHostViewListener");
        long startConfigCount=0;
        for(var m:type(sharedFacadeOwner).getMethods()) {
            if((m.getAccessFlags()&0x48)==0 && m.getName().equals("startConfigActivity") && m.getReturnType().equals("V")
                    && m.getParameterTypes().size()>=2 && m.getParameterTypes().get(0).equals("Landroid/app/Activity;")
                    && m.getParameterTypes().get(1).equals(swInfo))startConfigCount++;
        }
        if(startConfigCount<1)throw new AssertionError("Missing SharedAppWidgetFacade startConfigActivity");
        one(tileCtrls.size(),"LockscreenInternalTileContentController");
        one(tileContents.size(),"TileContent");
        String tileCtrlOwner=tileCtrls.iterator().next();
        one(methods(tileCtrlOwner,"<init>","V",List.of("Landroid/content/Context;"),false).size(),"tileController ctor");
        one(methods(tileCtrlOwner,null,"Landroid/view/ViewGroup;",List.of("Ljava/lang/String;"),false).size(),"tileController factory");
        String tileContentOwner=tileContents.iterator().next();
        String widgetType="Lcom/samsung/android/clockpack/plugins/briefwidget/WidgetType;";
        int real3=methods(tileContentOwner,"getRealPreview","Landroid/view/View;",List.of("Landroid/content/Context;","I","I"),false).size();
        int real4=methods(tileContentOwner,"getRealPreview","Landroid/view/View;",List.of("Landroid/content/Context;","I","I",widgetType),false).size();
        one(real3+real4,"TileContent getRealPreview");
        int prev1=methods(tileContentOwner,"getPreviewLayout","Landroid/view/View;",List.of("Landroid/view/ViewGroup;"),false).size();
        int prev2Legacy=methods(tileContentOwner,"getPreviewLayout","Landroid/view/View;",List.of("Landroid/view/ViewGroup;","Z"),false).size();
        int prev2Modern=methods(tileContentOwner,"getPreviewLayout","Landroid/view/View;",List.of("Landroid/view/ViewGroup;",widgetType),false).size();
        int prev3Modern=methods(tileContentOwner,"getPreviewLayout","Landroid/view/View;",List.of("Landroid/view/ViewGroup;","Z",widgetType),false).size();
        if(!((prev1==1 && prev2Legacy==1) || (prev2Modern==1 && prev3Modern==1)))
            throw new AssertionError("Unexpected TileContent getPreviewLayout overloads on "+tileContentOwner);
        if(!classes.containsKey("Lcom/samsung/android/uniform/widget/CustomTileBackgroundView;"))
            throw new AssertionError("Missing CustomTileBackgroundView");

        String padOwner=comp+"ComplicationPaddingMetricsFlowOwner;";
        boolean hasPadRefresh=false;
        if(classes.containsKey(padOwner)) {
            one(methods(padOwner,"refresh","V",List.of(),false).size(),"padding owner refresh");
            hasPadRefresh=true;
        }
        details.add("widgets(reconfArg="+(reconf1==1)+",createWidgetAwait="+createAwait+",reduceTransparency="+redTrans+",presetBlend="+(blendCount==1)+",noBlurBg="+(noBlur==1)+",paddingRefresh="+hasPadRefresh+",internalTiles=true)");
    }

    private boolean hasField(String owner,String name,String fieldType) {
        for(var field:type(owner).getInstanceFields())
            if(field.getName().equals(name) && field.getType().equals(fieldType))return true;
        return false;
    }

    private static void one(long count,String role){if(count!=1)throw new AssertionError("Expected one "+role+", found "+count);}
    private boolean has(String owner,String name,String result,List<String> args) {
        return classes.containsKey(owner) && methods(owner,name,result,args,false).size()==1;
    }
    private ClassDef type(String name){var type=classes.get(name);if(type==null)throw new AssertionError("Missing "+name);return type;}
    private long fields(String owner,String value) {
        var type=classes.get(owner);if(type==null)return 0;
        long count=0;for(var field:type.getInstanceFields())if(field.getType().equals(value))count++;return count;
    }
    private List<Method> methods(String owner,String name,String result,List<String> args,boolean isStatic) {
        List<Method> found=new ArrayList<>();
        for(var method:type(owner).getMethods())
            if((name==null || name.equals(method.getName())) && result.equals(method.getReturnType())
                    && args.equals(method.getParameterTypes()) && ((method.getAccessFlags()&8)!=0)==isStatic
                    && (method.getAccessFlags()&0x40)==0)found.add(method);
        return found;
    }
    private static String key(MethodReference method){return method.getDefiningClass()+"->"+method.getName()+"("+String.join("",method.getParameterTypes())+")"+method.getReturnType();}
    private static Set<String> calls(Method method) {
        Set<String> result=new LinkedHashSet<>();var body=method.getImplementation();
        if(body!=null)for(var instruction:body.getInstructions())if(instruction instanceof ReferenceInstruction ref && ref.getReference() instanceof MethodReference call)result.add(key(call));
        return result;
    }
}
