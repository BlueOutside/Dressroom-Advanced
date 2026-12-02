package dev.denver.dressroomadvanced;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Set;

public final class DexQueryCacheTest {
    private static int checks;
    private static void check(boolean value,String why){checks++;if(!value)throw new AssertionError(why);}
    private static byte[] fixture(String anchor) {
        return OneUi95ContractsTest.buildDex041Container("Lcom/example/SecZero;","firstMethod",anchor,
                "Lcom/example/SecOne;","secondMethod","second_anchor");
    }
    @SuppressWarnings("unchecked")
    private static List<DexSignatures.Body> scoped(File source,String owner,Set<String> anchors) throws Exception {
        Class<?> target=Class.forName(DexSignatures.class.getName()+"$Target");
        var ctor=target.getDeclaredConstructors()[0];ctor.setAccessible(true);
        Object scope=ctor.newInstance(owner,null,null,null,false);
        var read=DexSignatures.class.getDeclaredMethod("read",File.class,Set.class,target);read.setAccessible(true);
        return (List<DexSignatures.Body>)read.invoke(null,source,anchors,scope);
    }
    public static void main(String[] args) throws Exception {
        Path directory=Files.createTempDirectory("dex-query-contract");
        try {
            Path file=directory.resolve("source.dex");Files.write(file,fixture("first_anchor"));
            check(DexSignatures.sessionStats()==null,"No process-wide session retained");
            DexSignatures.cached(()->{
                var anchors=new java.util.HashSet<>(Set.of("first_anchor"));
                var first=DexSignatures.read(file.toFile(),anchors);
                check(first.size()==1,"DEX 041 first section");
                check(DexSignatures.sessionStats().files()==1,"One source load");
                var again=DexSignatures.cached(()->DexSignatures.read(file.toFile(),Set.of("first_anchor")));
                check(first==again,"Nested scope shares the immutable query result");
                check(DexSignatures.sessionStats().queryScans()==1 && DexSignatures.sessionStats().queryHits()==1,"Repeated query performs no instruction scan");
                anchors.clear();anchors.add("second_anchor");
                check(DexSignatures.read(file.toFile(),anchors).get(0).owner().equals("Lcom/example/SecOne;"),"Caller mutation cannot corrupt the first query key");
                check(DexSignatures.read(file.toFile(),Set.of("first_anchor"))==first,"Original key remains valid");
                check(scoped(file.toFile(),"Lcom/example/SecOne;",Set.of("first_anchor")).isEmpty(),"Different owner target cannot reuse unscoped result");
                check(scoped(file.toFile(),"Lcom/example/SecZero;",Set.of("first_anchor")).size()==1,"Correct owner target remains independent");
                try {first.clear();throw new AssertionError("Mutable shared result");}
                catch(UnsupportedOperationException expected){checks++;}
                check(DexSignatures.read(file.toFile(),Set.of("missing")).isEmpty(),"Empty query");
                int scans=DexSignatures.sessionStats().queryScans();
                check(DexSignatures.read(file.toFile(),Set.of("missing")).isEmpty() && DexSignatures.sessionStats().queryScans()==scans,"Empty results are reused only inside this source snapshot");
                return null;
            });
            check(DexSignatures.sessionStats()==null,"Session released after completion");
            DexSignatures.cached(()->{
                check(DexSignatures.read(file.toFile(),Set.of("replacement_anchor")).isEmpty(),"Initial negative result");
                Files.write(file,fixture("replacement_anchor"));
                Files.setLastModifiedTime(file,FileTime.fromMillis(System.currentTimeMillis()+2000));
                check(DexSignatures.read(file.toFile(),Set.of("replacement_anchor")).size()==1,"Changed source invalidates readers and negative queries");
                check(DexSignatures.sessionStats().files()==2,"Changed file decoded afresh");
                Files.write(file,new byte[20]);
                try {DexSignatures.read(file.toFile(),Set.of("replacement_anchor"));throw new AssertionError("Malformed input accepted");}
                catch(java.io.IOException expected){checks++;}
                Files.write(file,fixture("repaired_anchor"));
                Files.setLastModifiedTime(file,FileTime.fromMillis(System.currentTimeMillis()+4000));
                check(DexSignatures.read(file.toFile(),Set.of("repaired_anchor")).size()==1,"Failed decoding does not poison retry");
                for(int i=0;i<280;i++)DexSignatures.read(file.toFile(),Set.of("absent_"+i));
                int scans=DexSignatures.sessionStats().queryScans();
                DexSignatures.read(file.toFile(),Set.of("absent_279"));
                check(DexSignatures.sessionStats().queryScans()==scans+1,"Query cache stays bounded");
                return null;
            });
            try {DexSignatures.cached(()->{throw new IllegalStateException("fixture");});}
            catch(IllegalStateException expected){checks++;}
            check(DexSignatures.sessionStats()==null,"Failed scope releases all cached readers/results");
            var executor=java.util.concurrent.Executors.newFixedThreadPool(2);
            var ready=new java.util.concurrent.CountDownLatch(2);
            try {
                var work=(java.util.concurrent.Callable<DexSignatures.SessionStats>)()->DexSignatures.cached(()->{
                    DexSignatures.read(file.toFile(),Set.of("repaired_anchor"));ready.countDown();
                    if(!ready.await(5,java.util.concurrent.TimeUnit.SECONDS))throw new AssertionError("Parallel test timed out");
                    DexSignatures.read(file.toFile(),Set.of("repaired_anchor"));return DexSignatures.sessionStats();
                });
                var a=executor.submit(work);var b=executor.submit(work);
                for(var result:List.of(a,b)){var stats=result.get();check(stats.files()==1 && stats.queryScans()==1 && stats.queryHits()==1,"Concurrent threads have independent sessions");}
            }finally{executor.shutdownNow();}
            System.out.println("Session DEX query reuse, bounds, source changes and retry: "+checks+" checks passed");
        }finally {
            try(var paths=Files.walk(directory)){for(Path path:paths.sorted(java.util.Comparator.reverseOrder()).toList())Files.deleteIfExists(path);}
        }
    }
}
