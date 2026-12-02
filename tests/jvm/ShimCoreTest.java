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
        check(!WidgetLayoutCompletion.present(NoLayout.class),"A same-name, wrong-signature method is not the suspend ABI");
        for(EditorAbi abi:EditorAbi.values())check(RuntimeDiagnostics.abiLabel(abi.label).equals(abi.label),"Editor ABI report");
        check(RuntimeDiagnostics.abiLabel("aod.obfuscated").equals("Not observed"),"Raw implementation names are not reported");
        verifyProviderContracts();
        System.out.println("Shared shim selection, dependencies and ambiguity: "+checks+" checks passed");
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
        }
    }
}
