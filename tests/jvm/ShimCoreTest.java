package dev.denver.dressroomadvanced;

import java.nio.file.Files;
import java.util.List;
import java.util.Map;

public final class ShimCoreTest {
    private static int checks;
    private static void check(boolean value,String message){checks++;if(!value)throw new AssertionError(message);}
    private interface Checked {void run() throws Exception;}
    private static void fails(Class<? extends Throwable> type,Checked action) throws Exception {
        try {action.run();throw new AssertionError("Expected "+type.getName());}
        catch(Throwable error){if(!type.isInstance(error))throw new AssertionError(error);checks++;}
    }
    private static class Direct {String context="direct";}
    private static class Inherited extends Direct {}
    private static class StaticCollision {static String context="invalid";String contextProvider="invalid";}
    private interface Lazy {Object get();}
    private static class Ambiguous {Lazy first=()->"one";Lazy second=()->"two";}
    private static class NoLayout {public Object applyWidgetLayout(Object a,boolean b,Object c){return null;}}
    private static class Repo {
        Object value;
        Repo(Object value){this.value=value;}
        public Object getData(){return value;}
    }
    private static class Repos {
        static Repo staticCollision=new Repo("static");
        Repo a=new Repo(42);
        Repo renamed=new Repo("wanted");
        Object alias=renamed;
        String irrelevant="unrelated JDK internals must not be opened";
    }
    private static class InheritedRepos extends Repos {}
    private static class NestedRepos {Object renamedUseCase=new InheritedRepos();}
    private static class DuplicateRoles {Repo a=new Repo("one");Repo b=new Repo("two");}
    private static class StaticGetter {public static Object getData(){return "invalid";}}
    private static class WrongGetter {StaticGetter e=new StaticGetter();Repo real=new Repo("valid");}
    private static class BrokenRepo extends Repo {
        BrokenRepo(){super(null);}
        public Object getData(){throw new IllegalStateException("native getter failed");}
    }
    private static class BrokenOwner {Repo repo=new BrokenRepo();}
    private static class CountingRepo extends Repo {
        int reads;
        CountingRepo(){super("value");}
        public Object getData(){reads++;return super.getData();}
    }
    private static class EditingState {
        boolean changing;
        static void renamed(EditingState state,boolean value){state.changing=value;}
        static int c(EditingState state,boolean value){return 0;}
    }
    private static class AmbiguousEditing {
        static void first(AmbiguousEditing state,boolean value){}
        static void second(AmbiguousEditing state,boolean value){}
    }

    public static void main(String[] args) throws Exception {
        check(ClockAbi.normalized(1)==ClockAbi.LIST_HEIGHTS,"Legacy list transport");
        check(ClockAbi.normalized(3)==ClockAbi.FONT_HEIGHTS,"Modern transport");
        check(ClockAbi.normalized(4)==ClockAbi.FONT_HEIGHTS,"Contrast-aware transport");
        fails(NoSuchMethodException.class,()->ClockAbi.normalized(2));
        check(EditorAbi.select(true,true,false,false)==EditorAbi.EARLY,"8.0 panel");
        check(EditorAbi.select(false,true,false,false)==EditorAbi.LEGACY,"8.5 panel");
        check(EditorAbi.select(false,true,false,true)==EditorAbi.MODERN,"9.0 panel");
        check(EditorAbi.select(false,false,true,true)==EditorAbi.REVISED,"Revised panel on any supported host OS");
        fails(NoSuchMethodException.class,()->EditorAbi.select(false,false,false,true));
        fails(NoSuchMethodException.class,()->ContractChecks.unique(List.of(),"fixture"));
        fails(NoSuchMethodException.class,()->ContractChecks.unique(List.of("a","b"),"fixture"));
        check(ContractChecks.unique(List.of("only"),"fixture").equals("only"),"Unique member");
        var first=new DexSignatures.Call(10,"Lfixture/Api;","named",List.of(),"V",false);
        var second=new DexSignatures.Call(20,"Lfixture/Api;","named",List.of(),"V",false);
        var body=new DexSignatures.Body("Lfixture/Owner;","entry",List.of(),"V",0,Map.of(),List.of(),List.of(),List.of(first,second));
        check(ContractChecks.firstCall(body,first.owner(),first.name())==first,"Ordered boundaries must not become ambiguous-match queries");
        check(NativeDependency.member(new Inherited(),"context","contextProvider").equals("direct"),"Inherited direct dependency");
        fails(NoSuchFieldException.class,()->NativeDependency.member(new StaticCollision(),"context","contextProvider"));
        fails(NoSuchFieldException.class,()->NativeDependency.unwrapSupplier(new Ambiguous(),null,String.class));
        verifySupplierProbes();
        check(!WidgetLayoutCompletion.present(NoLayout.class),"A same-name, wrong-signature method is not the suspend ABI");
        for(EditorAbi abi:EditorAbi.values())check(RuntimeDiagnostics.abiLabel(abi.label).equals(abi.label),"Editor ABI report");
        check(RuntimeDiagnostics.abiLabel("aod.obfuscated").equals("Not observed"),"Raw implementation names are not reported");
        verifyProviderContracts();
        verifyObservableRepositories();
        var editing=new EditingState();
        OneUi95Editor.editing(editing,true);
        check(editing.changing,"Renamed editing operation; same-name wrong-return decoy is ignored");
        fails(NoSuchMethodException.class,()->OneUi95Editor.editing(new AmbiguousEditing(),true));
        System.out.println("Shared shim selection, dependencies and ambiguity: "+checks+" checks passed");
    }

    private static void verifySupplierProbes() throws Exception {
        class Failing {
            int reads;
            Lazy preferred=()->{reads++;throw new IllegalStateException("native supplier failed");};
            String fallback="correct role";
        }
        var preferred=new Failing();
        check(NativeDependency.unwrapSupplier(preferred,"preferred",String.class).equals("correct role"),
                "An unrelated preferred supplier failure cannot hide a valid role");
        check(preferred.reads==1,"A failing heuristic preferred getter is not retried");
        var scanned=new Failing();
        check(NativeDependency.unwrapSupplier(scanned,null,String.class).equals("correct role"),
                "An unrelated scanned supplier failure cannot hide a valid role");
        check(scanned.reads==1,"A scanned supplier is inspected once");
        class NotReady {
            int reads;
            Lazy preferred=()->{reads++;return null;};
            String replacement="renamed role";
        }
        var pending=new NotReady();
        check(NativeDependency.unwrapSupplier(pending,"preferred",String.class).equals("renamed role"),
                "A heuristic preferred supplier with an unknown role retains fallback");
        check(pending.reads==1,"A null preferred supplier is inspected only once");
        pending.replacement="replacement";
        check(NativeDependency.unwrapSupplier(pending,"preferred",String.class).equals("replacement"),
                "Supplier resolution must not cache live values");
        class WrongRole {Lazy preferred=()->42;String renamed="correct role";}
        check(NativeDependency.unwrapSupplier(new WrongRole(),"preferred",String.class).equals("correct role"),
                "A preferred name alone cannot establish supplier ownership");
    }

    private static void verifyObservableRepositories() throws Exception {
        var owner=new InheritedRepos();
        check(ObservableRepository.find(owner,String.class)==owner.renamed,
                "A wrong-role short-name field must not hide a renamed repository");
        check(ObservableRepository.find(owner,Integer.class)==owner.a,"Resolve by data role");
        check(ObservableRepository.find(new WrongGetter(),String.class) instanceof Repo,
                "Static getData collision is not a repository");
        check(ObservableRepository.findNested(new NestedRepos(),String.class) instanceof Repo,
                "Nested use cases and inherited fields");
        class Aliases {Repo repo;Aliases(Repo repo){this.repo=repo;}}
        class Shared {Aliases one,two;Shared(Repo repo){one=new Aliases(repo);two=new Aliases(repo);}}
        var counter=new CountingRepo();
        check(ObservableRepository.findNested(new Shared(counter),String.class)==counter && counter.reads==1,
                "Multiple use cases sharing a repository must read it only once per lookup");
        var captured=new Repo("captured");
        Object syntheticHolder=new Object(){Object value(){return captured;}};
        check(ObservableRepository.find(syntheticHolder,String.class)==captured,
                "Compiler-generated captured repository fields still participate in the role contract");
        fails(NoSuchFieldException.class,()->ObservableRepository.find(new DuplicateRoles(),String.class));
        class NestedAmbiguous {Repos first=new Repos();Repos second=new Repos();}
        fails(NoSuchFieldException.class,()->ObservableRepository.findNested(new NestedAmbiguous(),String.class));
        owner.renamed.value=null;
        fails(NoSuchFieldException.class,()->ObservableRepository.find(owner,String.class));
        owner.renamed=new Repo("replacement");owner.alias=owner.renamed;
        check(ObservableRepository.find(owner,String.class)==owner.renamed,
                "Metadata cache must not retain repository instances or readiness values");
        fails(java.lang.reflect.InvocationTargetException.class,
                ()->ObservableRepository.find(new BrokenOwner(),String.class));
    }

    private static void verifyProviderContracts() throws Exception {
        var directory=Files.createTempDirectory("shim-provider-fixture");
        var sources=Map.of(
            "javax/inject/Provider.java","package javax.inject; public interface Provider<T>{T get();}",
            "fixture/Child.java","package fixture; public interface Child extends javax.inject.Provider<Object>{}",
            "fixture/Owner.java","""
                package fixture;
                public class Owner {
                    public int reads;
                    public Object current="first";
                    public Child contextProvider=()->{reads++;return current;};
                }
                """,
            "fixture/Failure.java","""
                package fixture;
                public class Failure {
                    public javax.inject.Provider<Object> context=()->{throw new IllegalStateException("getter failed");};
                    public Object contextProvider="must not hide the failure";
                }
                """,
            "com/google/android/material/tabs/TabLayout.java","""
                package com.google.android.material.tabs;
                public class TabLayout {
                    public static class g {public g C(CharSequence text){return this;}public int o(){return 0;}}
                    public interface d {}
                    public g g0(){return new g();}
                    public void D(g tab,boolean selected){}
                    public void A(d listener){}
                    public void r0(){}
                }
                """,
            "com/google/android/material/tabs/c.java","package com.google.android.material.tabs; public interface c {}",
            "com/google/android/material/tabs/ReferenceStrip.java","""
                package com.google.android.material.tabs;
                public class ReferenceStrip {
                    public static class Tab {public int d;public void b(CharSequence text){}}
                    public Tab p(){return new Tab();}
                    public void f(Tab tab,boolean selected){}
                    public void d(c listener){}
                    public void t(){}
                }
                """,
            "com/google/android/material/tabs/StaticStrip.java","""
                package com.google.android.material.tabs;
                public class StaticStrip {
                    public static class Tab {public int d;public void b(CharSequence text){}}
                    public static Tab p(){return new Tab();}
                    public void f(Tab tab,boolean selected){}
                    public void d(c listener){}
                    public void t(){}
                }
                """);
        var files=new java.util.ArrayList<String>();
        for(var entry:sources.entrySet()) {
            var file=directory.resolve(entry.getKey());Files.createDirectories(file.getParent());
            Files.writeString(file,entry.getValue());files.add(file.toString());
        }
        var compiler=javax.tools.ToolProvider.getSystemJavaCompiler();
        var arguments=new java.util.ArrayList<String>(List.of("-d",directory.toString()));arguments.addAll(files);
        check(compiler.run(null,null,null,arguments.toArray(String[]::new))==0,"Provider fixture compilation");
        try(var loader=new java.net.URLClassLoader(new java.net.URL[]{directory.toUri().toURL()},ShimCoreTest.class.getClassLoader())) {
            var type=loader.loadClass("fixture.Owner");var owner=type.getConstructor().newInstance();
            check(type.getField("reads").getInt(owner)==0,"Class/field discovery must not initialize a dependency");
            check(NativeDependency.member(owner,"context","contextProvider").equals("first"),"Provider subinterface");
            type.getField("current").set(owner,"replacement");
            check(NativeDependency.member(owner,"context","contextProvider").equals("replacement"),"Only metadata is cached, not a replaceable dependency value");
            check(type.getField("reads").getInt(owner)==2,"Exactly one getter call per read");
            type.getField("current").set(owner,null);
            check(NativeDependency.member(owner,"context","contextProvider")==null,"Null provider value remains a readiness state");
            var failure=loader.loadClass("fixture.Failure").getConstructor().newInstance();
            fails(java.lang.reflect.InvocationTargetException.class,()->NativeDependency.member(failure,"context","contextProvider"));
            var legacy=loader.loadClass("com.google.android.material.tabs.TabLayout");
            var modern=loader.loadClass("com.google.android.material.tabs.ReferenceStrip");
            check(NativeTabs.hasLegacyFactory(legacy),"Complete legacy tabs contract");
            check(NativeTabs.hasReferenceFactory(modern),"Complete reference tabs contract");
            check(!NativeTabs.hasLegacyFactory(modern),"Unrelated tabs do not select legacy ABI");
            check(!NativeTabs.hasReferenceFactory(loader.loadClass("com.google.android.material.tabs.StaticStrip")),
                    "Same-package static factory must not select reference ABI");
            check(!NativeTabs.forType(legacy).early && !NativeTabs.forType(modern).early,
                    "Validated fast paths keep their native ABI selection");
        }
    }
}
