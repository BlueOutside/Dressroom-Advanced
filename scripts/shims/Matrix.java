package dev.denver.dressroomadvanced;

import com.android.tools.smali.dexlib2.iface.ClassDef;
import com.android.tools.smali.dexlib2.iface.Method;
import com.android.tools.smali.dexlib2.iface.reference.MethodReference;
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction;
import java.io.File;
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
        System.out.println("PASS "+args[0]+" "+abi+" | "+String.join("; ",audit.details));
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
        details.add("controller/save-entry/save-completion unique");
        details.add("weather use-case signature unique");
        details.add("tabs="+(namedLegacy?"validated legacy contract":namedModern?"validated reference contract":"structural early/revised resolver"));
        details.add("modern Object Capture SDK="+classes.containsKey("Lcom/samsung/android/app/sdk/deepsky/objectcapture/ObjectCaptureProvider;"));
        return abi;
    }
    private ClockAbi provider() throws Exception {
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
        String plugin="Lcom/samsung/android/app/aodservice/plugin/PluginAODImpl;";
        if(classes.containsKey(plugin)) {
            boolean ambient=methods(plugin,"onDreamingStarted","Z",List.of("Landroid/view/ViewGroup;","Lcom/android/systemui/plugins/aod/PluginAODSystemUIConfiguration;"),false).size()==1
                    && methods(plugin,"onDreamingStopped","V",List.of(),false).size()==1
                    && methods(plugin,"onDestroy","V",List.of(),false).size()==1
                    && methods(plugin,"setIsDozing","V",List.of("Z","Z"),false).size()==1
                    && methods(plugin,"onDozeAmountChanged","V",List.of("F","F"),false).size()==1;
            details.add("ambient session="+(ambient?"named plugin ABI":"platform-only fallback (plugin ABI differs)"));
        }else details.add("ambient session=platform-only fallback (no plugin)");
        var positionBodies=DexSignatures.read(apk,AodPositionContract.ANCHORS);
        if(positionBodies.isEmpty())details.add("native AOD positions=unavailable (existing geometry fallback)");
        else {
            var position=AodPositionContract.select(positionBodies);
            details.add("native AOD positions=validated batch/component callbacks");
        }
        String mediaCard="Lcom/samsung/android/app/facewidget/presentation/NowBarMediaCardView;";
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
