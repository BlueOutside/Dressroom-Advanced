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
    private static void put32(byte[] bytes,int offset,int value) {
        for(int i=0;i<4;i++)bytes[offset+i]=(byte)(value >>> (i*8));
    }
    private static byte[] withCode(int... units) {
        byte[] original=fixture("first_anchor");
        int code=(original.length+3)&~3;
        byte[] bytes=java.util.Arrays.copyOf(original,code+16+units.length*2);
        put32(bytes,112,bytes.length);
        put32(bytes,224+32,bytes.length-224);
        put32(bytes,224+112,bytes.length);
        bytes[214]=(byte)((code&127)|128);bytes[215]=(byte)(code>>>7);
        put32(bytes,code+12,units.length);
        for(int i=0;i<units.length;i++) {
            bytes[code+16+i*2]=(byte)units[i];bytes[code+17+i*2]=(byte)(units[i]>>>8);
        }
        return bytes;
    }
    @SuppressWarnings("unchecked")
    private static List<DexSignatures.Body> scoped(File source,String owner,Set<String> anchors) throws Exception {
        Class<?> target=Class.forName(DexSignatures.class.getName()+"$Target");
        var ctor=target.getDeclaredConstructors()[0];ctor.setAccessible(true);
        Object scope=ctor.newInstance(owner,null,null,null,false);
        var read=DexSignatures.class.getDeclaredMethod("read",File.class,Set.class,target);read.setAccessible(true);
        return (List<DexSignatures.Body>)read.invoke(null,source,anchors,scope);
    }

    private static List<DexSignatures.Body> callers(File source) throws Exception {
        return DexSignatures.readCallers(source,"Lcom/example/SecZero;","firstMethod",List.of(),"V");
    }

    private static void verifyCallers(Path file) throws Exception {
        for (byte[] bytes : List.of(
                withCode(0x001a,0,0x106e,0,0,0x0071,0,0,0x0074,0,0,0x000e),
                withCode(0x0300,1,6,0,0x006e,0,0,0x001a,1,0x000e))) {
            Files.write(file,bytes);
            var linear=callers(file.toFile());
            Path prepared = Files.createTempFile("prepared-callers", ".dex");
            try {
                Files.write(prepared, bytes);
                DexSignatures.prewarm(prepared.toFile(), Runnable::run);
                DexSignatures.cached(() -> {
                    check(callers(prepared.toFile()).equals(linear),
                            "Prepared caller index differs from linear discovery");
                    check(DexSignatures.sessionStats().warmSources() == 1,
                            "Prepared caller test used the foreground scanner");
                    return null;
                });
            } finally {
                Files.deleteIfExists(prepared);
            }
            DexSignatures.cached(()->{
                check(callers(file.toFile()).equals(linear),
                        "Indexed virtual/static/range calls and payload bytes match the original scanner");
                var bodies = callers(file.toFile());
                if (!bodies.isEmpty() && bodies.get(0).calls().size() > 1) {
                    var calls = bodies.get(0).calls();
                    check(calls.get(0).owner() == calls.get(1).owner(),
                            "Repeated call metadata was decoded into separate strings");
                    check(!calls.get(0).isStatic() && calls.get(1).isStatic()
                                    && calls.get(0).offset() != calls.get(1).offset(),
                            "Metadata reuse changed invocation kind or instruction coordinates");
                    check(DexSignatures.sessionStats().metadataBytes() > 0
                                    && DexSignatures.sessionStats().metadataBytes() <= 1024 * 1024,
                            "Metadata reuse exceeded its session budget");
                }
                check(DexSignatures.sessionStats().callerIndexes()==1,
                        "Caller index is local to the section that references this target owner");
                int bytesUsed=DexSignatures.sessionStats().indexBytes();
                DexSignatures.read(file.toFile(),Set.of("first_anchor","second_anchor"));
                check(DexSignatures.sessionStats().indexBytes()>=bytesUsed,
                        "Anchor queries can reuse method coordinates built by caller discovery");
                check(DexSignatures.readCallers(file.toFile(),"Lcom/example/SecZero;","firstMethod",List.of("I"),"V").isEmpty(),
                        "Same method name with a different parameter list cannot match");
                check(DexSignatures.readCallers(file.toFile(),"Lcom/example/SecZero;","firstMethod",List.of(),"I").isEmpty(),
                        "Same method name with a different return descriptor cannot match");
                check(callers(file.toFile()).equals(linear),"Alternating query kinds retain caller results");
                return null;
            });
        }
        int[] excessive=new int[262145*3+1];
        for(int i=0;i<262145;i++)excessive[i*3]=0x106e;
        excessive[excessive.length-1]=0x000e;
        Files.write(file,withCode(excessive));
        var fallback=callers(file.toFile());
        DexSignatures.cached(()->{
            check(callers(file.toFile()).equals(fallback),"Oversized caller index preserves the full-scan result");
            check(DexSignatures.sessionStats().callerIndexes()==0,"Oversized caller index is discarded");
            check(DexSignatures.sessionStats().indexBytes()==12,"Discarded caller operands consume no memory budget");
            return null;
        });
        Files.write(file,withCode(0x106e,0,0,0x000e));
        DexSignatures.cached(()->{
            check(callers(file.toFile()).size()==1,"Caller before source replacement");
            Files.write(file,withCode(0x000e));
            Files.setLastModifiedTime(file,FileTime.fromMillis(System.currentTimeMillis()+6000));
            check(callers(file.toFile()).isEmpty(),"Source replacement invalidates positive caller results");
            check(DexSignatures.sessionStats().indexBytes()==12,"Replacing source releases old caller operands from the budget");
            check(DexSignatures.sessionStats().metadataBytes()==0,
                    "Replacing a source retained stale member/call metadata");
            return null;
        });
        Files.write(file,withCode(0x106e,0));
        DexSignatures.cached(()->{
            try {callers(file.toFile());throw new AssertionError("Truncated invoke accepted");}
            catch(java.io.IOException expected){checks++;}
            return null;
        });
    }
    public static void main(String[] args) throws Exception {
        long[] uses = new long[10001];
        for (int i = 0; i < uses.length; i++)
            uses[i] = ((long) ((i * 331) & 65535) << 32) | (i / 3);
        for (int id : new int[]{0, 65535, 70000}) {
            for (int i = 0; i < uses.length; i += 5) uses[i] = ((long) id << 32) | (i / 3);
            long[] expected = java.util.Arrays.copyOf(uses, 10000);
            java.util.Arrays.sort(expected);
            check(java.util.Arrays.equals(expected, DexSignatures.orderedUses(uses, 10000)),
                    "Operand index lost ordering for ID " + id);
        }
        Path directory=Files.createTempDirectory("dex-query-contract");
        try {
            Path file=directory.resolve("source.dex");Files.write(file,fixture("first_anchor"));
            verifyPreparation(directory);
            verifyCallers(file);
            Files.write(file,fixture("first_anchor"));
            check(DexSignatures.sessionStats()==null,"No process-wide session retained");
            DexSignatures.cached(()->{
                var anchors=new java.util.HashSet<>(Set.of("first_anchor"));
                var first=DexSignatures.read(file.toFile(),anchors);
                check(first.size()==1,"DEX 041 first section");
                check(DexSignatures.sessionStats().files()==1,"One source load");
                check(DexSignatures.sessionStats().anchorIndexes()==2,"DEX 041 uses separate code indexes for shared string tables");
                var again=DexSignatures.cached(()->DexSignatures.read(file.toFile(),Set.of("first_anchor")));
                check(first==again,"Nested scope shares the immutable query result");
                check(DexSignatures.sessionStats().queryScans()==1 && DexSignatures.sessionStats().queryHits()==1,"Repeated query performs no instruction scan");
                anchors.clear();anchors.add("second_anchor");
                check(DexSignatures.read(file.toFile(),anchors).get(0).owner().equals("Lcom/example/SecOne;"),"Caller mutation cannot corrupt the first query key");
                check(DexSignatures.read(file.toFile(),Set.of("first_anchor"))==first,"Original key remains valid");
                check(DexSignatures.sessionStats().anchorIndexes()==2,"DEX 041 sections share strings but retain separate method indexes");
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
            for(byte[] bytes:List.of(
                    withCode(0x001b,0,0,0x001a,1,0x001a,0,0x000e),
                    withCode(0x0300,1,4,0,0x001a,0,0x001a,1,0x000e))) {
                Files.write(file,bytes);
                var both=Set.of("first_anchor","second_anchor");
                var expected=DexSignatures.read(file.toFile(),both);
                var singles=new java.util.HashMap<String,List<DexSignatures.Body>>();
                for(String anchor:both)singles.put(anchor,DexSignatures.read(file.toFile(),Set.of(anchor)));
                DexSignatures.cached(()->{
                    check(DexSignatures.read(file.toFile(),both).equals(expected),"Indexed jumbo/duplicate strings and payload operands match linear scanner in order");
                    for(String anchor:both)
                        check(DexSignatures.read(file.toFile(),Set.of(anchor)).equals(singles.get(anchor)),
                                "Different anchors reuse index without returning unrelated bodies");
                    return null;
                });
            }
            Files.write(file,fixture("first_anchor"));
            Runnable[] next={null};
            DexSignatures.cached(()->{
                DexSignatures.read(file.toFile(),Set.of("first_anchor"));
                next[0]=DexSignatures.cachedContinuation(()->{
                    try {
                        DexSignatures.read(file.toFile(),Set.of("first_anchor"));
                        check(DexSignatures.sessionStats().files()==1 && DexSignatures.sessionStats().queryHits()==1,
                                "Queued same-thread startup phase reuses decoded source and query");
                    }catch(Exception e){throw new AssertionError(e);}
                });
                return null;
            });
            check(DexSignatures.sessionStats()==null,"Capture does not leave a thread-local session behind");
            next[0].run();
            check(DexSignatures.sessionStats()==null,"Continuation releases thread-local session");
            Runnable[] changed={null};
            DexSignatures.cached(()->{
                DexSignatures.read(file.toFile(),Set.of("first_anchor"));
                changed[0]=DexSignatures.cachedContinuation(()->{
                    try {
                        check(DexSignatures.read(file.toFile(),Set.of("queued_replacement")).size()==1,
                                "Source identity is revalidated between queued startup phases");
                        check(DexSignatures.sessionStats().files()==2,"Changed queued source is decoded afresh");
                    }catch(Exception e){throw new AssertionError(e);}
                });
                return null;
            });
            Files.write(file,fixture("queued_replacement"));
            Files.setLastModifiedTime(file,FileTime.fromMillis(System.currentTimeMillis()+1000));
            changed[0].run();
            Files.write(file,fixture("first_anchor"));
            Runnable[] failed={null},otherThread={null};
            DexSignatures.cached(()->{
                DexSignatures.read(file.toFile(),Set.of("first_anchor"));
                failed[0]=DexSignatures.cachedContinuation(()->{throw new IllegalStateException("queued failure");});
                otherThread[0]=DexSignatures.cachedContinuation(()->check(DexSignatures.sessionStats().files()==0,
                        "Cross-thread continuation never shares mutable DEX readers"));
                return null;
            });
            try{failed[0].run();throw new AssertionError("Expected failure");}catch(IllegalStateException expected){checks++;}
            check(DexSignatures.sessionStats()==null,"Failing continuation releases its snapshot");
            var background=java.util.concurrent.Executors.newSingleThreadExecutor();
            try{background.submit(otherThread[0]).get();}finally{background.shutdownNow();}
            int[] excessive=new int[131073*2+1];
            for(int i=0;i<131073;i++)excessive[i*2]=0x001a;
            excessive[excessive.length-1]=0x000e;
            Files.write(file,withCode(excessive));
            var fallback=DexSignatures.read(file.toFile(),Set.of("first_anchor","second_anchor"));
            DexSignatures.cached(()->{
                check(DexSignatures.read(file.toFile(),Set.of("first_anchor","second_anchor")).equals(fallback),
                        "Oversized reverse index falls back to full signature scanning");
                check(DexSignatures.sessionStats().anchorIndexes()==1,"Only the bounded section retains an index");
                check(DexSignatures.sessionStats().indexBytes()==20,"Abandoned partial indexes consume no session budget");
                return null;
            });
            Files.write(file,fixture("first_anchor"));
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

    private static void verifyPreparation(Path directory) throws Exception {
        Path ready = directory.resolve("prepared.dex"); Files.write(ready, fixture("prepared_anchor"));
        DexSignatures.prewarm(ready.toFile(), Runnable::run);
        DexSignatures.cached(() -> {
            check(DexSignatures.read(ready.toFile(),Set.of("prepared_anchor")).size()==1,
                    "Prepared source changed query results");
            check(DexSignatures.sessionStats().callerIndexes()>0, "Missing prepared caller index");
            check(DexSignatures.sessionStats().warmSources()==1,
                    "Prepared readers were not transferred into the install session");
            return null;
        });
        DexSignatures.cached(() -> {
            DexSignatures.read(ready.toFile(),Set.of("prepared_anchor"));
            check(DexSignatures.sessionStats().warmSources()==0,
                    "Prepared readers were shared across independent sessions");
            return null;
        });
        Path race = directory.resolve("foreground-wins.dex"); Files.write(race, fixture("foreground_anchor"));
        var jobs = new java.util.ArrayDeque<Runnable>();
        DexSignatures.prewarm(race.toFile(), jobs::add);
        DexSignatures.cached(() -> {
            check(DexSignatures.read(race.toFile(),Set.of("foreground_anchor")).size()==1
                            && DexSignatures.sessionStats().warmSources()==0,
                    "Foreground resolver waited for unfinished preparation");
            return null;
        });
        jobs.remove().run();
        DexSignatures.cached(() -> {
            DexSignatures.read(race.toFile(),Set.of("foreground_anchor"));
            check(DexSignatures.sessionStats().warmSources()==0,
                    "Canceled worker published a stale snapshot");
            return null;
        });
        Path replaced = directory.resolve("prepared-replaced.dex"); Files.write(replaced, fixture("old_anchor"));
        DexSignatures.prewarm(replaced.toFile(), Runnable::run);
        Files.write(replaced, fixture("new_anchor"));
        Files.setLastModifiedTime(replaced,FileTime.fromMillis(System.currentTimeMillis()+9000));
        DexSignatures.cached(() -> {
            check(DexSignatures.read(replaced.toFile(),Set.of("old_anchor")).isEmpty()
                            && DexSignatures.read(replaced.toFile(),Set.of("new_anchor")).size()==1,
                    "Preparation ignored an APK/source replacement");
            check(DexSignatures.sessionStats().warmSources()==0,"Replaced prepared source was adopted");
            return null;
        });
        Path retry = directory.resolve("prepare-rejected.dex"); Files.write(retry, fixture("retry_anchor"));
        try {DexSignatures.prewarm(retry.toFile(), task -> {throw new IllegalStateException("queue rejected");});}
        catch(IllegalStateException expected){checks++;}
        DexSignatures.prewarm(retry.toFile(), Runnable::run);
        DexSignatures.cached(() -> {
            DexSignatures.read(retry.toFile(),Set.of("retry_anchor"));
            check(DexSignatures.sessionStats().warmSources()==1,"Rejected preparation poisoned later retries");
            return null;
        });
    }
}
