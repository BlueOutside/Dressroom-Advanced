package dev.denver.dressroomadvanced;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipFile;

/** Reads only the code needed for anchored bindings. Nothing runs in a draw hook. */
final class DexSignatures {
    private static final int MAX_DEX = 128 * 1024 * 1024;
    private static final byte[] OPCODE_WIDTH = new byte[256];

    static {
        java.util.Arrays.fill(OPCODE_WIDTH, (byte) 1);
        for (int op = 0xe3; op <= 0xf9; op++) OPCODE_WIDTH[op] = -1;
        for (int op :
                new int[] {
                    0x02, 0x05, 0x08, 0x13, 0x15, 0x16, 0x19, 0x1a, 0x1c, 0x1f, 0x20, 0x22, 0x23,
                    0x29, 0xfe, 0xff
                }) OPCODE_WIDTH[op] = 2;
        for (int op = 0x2d; op <= 0x6d; op++) OPCODE_WIDTH[op] = 2;
        for (int op = 0x90; op <= 0xaf; op++) OPCODE_WIDTH[op] = 2;
        for (int op = 0xd0; op <= 0xe2; op++) OPCODE_WIDTH[op] = 2;
        for (int op :
                new int[] {
                    0x03, 0x06, 0x09, 0x14, 0x17, 0x1b, 0x24, 0x25, 0x26, 0x2a, 0x2b, 0x2c, 0xfc,
                    0xfd
                }) OPCODE_WIDTH[op] = 3;
        for (int op = 0x6e; op <= 0x78; op++) OPCODE_WIDTH[op] = 3;
        OPCODE_WIDTH[0xfa] = 4;
        OPCODE_WIDTH[0xfb] = 4;
        OPCODE_WIDTH[0x18] = 5;
    }

    record Member(String owner, String name, String type) {
        Field field(ClassLoader loader) throws ReflectiveOperationException {
            Field field = load(owner, loader).getDeclaredField(name);
            if (!descriptor(field.getType()).equals(type)
                    || java.lang.reflect.Modifier.isStatic(field.getModifiers()))
                throw new NoSuchFieldException("DEX field contract changed: " + this);
            field.setAccessible(true);
            return field;
        }
    }

    interface Access {
        int offset();

        Member field();
    }

    record Read(int offset, Member field) implements Access {}

    record Write(int offset, Member field) implements Access {}

    record Call(
            int offset,
            String owner,
            String name,
            List<String> parameters,
            String result,
            boolean isStatic) {
        Method method(ClassLoader loader) throws ReflectiveOperationException {
            Class<?>[] args = new Class<?>[parameters.size()];
            for (int i = 0; i < args.length; i++) args[i] = load(parameters.get(i), loader);
            Method method = load(owner, loader).getDeclaredMethod(name, args);
            if (!descriptor(method.getReturnType()).equals(result)
                    || java.lang.reflect.Modifier.isStatic(method.getModifiers()) != isStatic)
                throw new NoSuchMethodException("DEX call contract changed: " + owner);
            method.setAccessible(true);
            return method;
        }
    }

    record Body(
            String owner,
            String name,
            List<String> parameters,
            String result,
            int access,
            Map<String, Integer> anchors,
            List<Read> reads,
            List<Write> writes,
            List<Call> calls) {
        boolean matches(String... required) {
            if ((access & 8) != 0 || !parameters.isEmpty() || !result.equals("V")) return false;
            for (String anchor : required) if (!anchors.containsKey(anchor)) return false;
            return true;
        }

        Method method(ClassLoader loader) throws ReflectiveOperationException {
            Class<?>[] arguments = new Class<?>[parameters.size()];
            for (int i = 0; i < arguments.length; i++)
                arguments[i] = load(parameters.get(i), loader);
            Method method = load(owner, loader).getDeclaredMethod(name, arguments);
            if (!descriptor(method.getReturnType()).equals(result)
                    || java.lang.reflect.Modifier.isStatic(method.getModifiers())
                            != ((access & 8) != 0))
                throw new NoSuchMethodException("DEX method contract changed: " + owner);
            method.setAccessible(true);
            return method;
        }

        Class<?> loadOwner(ClassLoader loader) throws ClassNotFoundException {
            return load(owner, loader);
        }

        Member uniqueRead(String declaringType, String fieldType, String before)
                throws NoSuchFieldException {
            return uniqueAccess(reads, declaringType, fieldType, before, "read");
        }

        Member uniqueWrite(String declaringType, String fieldType, String before)
                throws NoSuchFieldException {
            return uniqueAccess(writes, declaringType, fieldType, before, "write");
        }

        private Member uniqueAccess(
                List<? extends Access> accesses,
                String declaringType,
                String fieldType,
                String before,
                String kind)
                throws NoSuchFieldException {
            int limit = before == null ? Integer.MAX_VALUE : anchors.getOrDefault(before, -1);
            Set<Member> candidates = new LinkedHashSet<>();
            for (Access entry : accesses) {
                Member field = entry.field();
                if (entry.offset() < limit
                        && field.owner.equals(declaringType)
                        && field.type.equals(fieldType)) candidates.add(field);
            }
            if (candidates.size() != 1)
                throw new NoSuchFieldException(
                        "Expected one "
                                + fieldType
                                + " "
                                + kind
                                + " in "
                                + owner
                                + ", found "
                                + candidates.size());
            return candidates.iterator().next();
        }
    }

    private record Target(
            String owner, String name, List<String> parameters, String result, boolean callers) {}

    static Body body(Method method) throws ReflectiveOperationException, IOException {
        return body(method, Set.of());
    }

    static Body body(Method method, Set<String> anchors)
            throws ReflectiveOperationException, IOException {
        Target target = methodTarget(method, false);
        List<Body> matches = find(method.getDeclaringClass().getClassLoader(), anchors, target);
        if (matches.size() != 1)
            throw new NoSuchMethodException("Missing or duplicate DEX method: " + method);
        return matches.get(0);
    }

    static Body constructor(java.lang.reflect.Constructor<?> ctor)
            throws ReflectiveOperationException, IOException {
        Target target = constructorTarget(ctor);
        List<Body> matches = find(ctor.getDeclaringClass().getClassLoader(), Set.of(), target);
        if (matches.size() != 1)
            throw new NoSuchMethodException("Missing or duplicate DEX constructor: " + ctor);
        return matches.get(0);
    }

    /**
     * Maps static {@code int} field names read inside {@code ctor} to the unique instance field
     * subsequently assigned on {@code declaringType} before the next static {@code int} read.
     */
    static Map<String, Member> staticReadWrites(
            java.lang.reflect.Constructor<?> ctor, Class<?> declaringType)
            throws ReflectiveOperationException, IOException {
        Target target = constructorTarget(ctor);
        String ownerDesc = descriptor(declaringType);
        Map<String, Member> result = new LinkedHashMap<>();
        boolean found = false;
        for (String source : dexSources(ctor.getDeclaringClass().getClassLoader())) {
            Map<String, Member> partial = readStaticReadWrites(new File(source), target, ownerDesc);
            if (partial != null) {
                if (found) throw new NoSuchMethodException("Duplicate DEX constructor: " + ctor);
                result.putAll(partial);
                found = true;
            }
        }
        if (!found) throw new NoSuchMethodException("Missing DEX constructor: " + ctor);
        return Map.copyOf(result);
    }

    /**
     * Resolves the unique constant integer literal passed to {@code argIndex} (0-based excluding
     * {@code this}) when {@code caller} invokes {@code <init>} of {@code targetOwner}.
     */
    static int constructorIntArgument(
            Method caller, Class<?> targetOwner, int paramCount, int argIndex)
            throws ReflectiveOperationException, IOException {
        Target target = methodTarget(caller, false);
        String ownerDesc = descriptor(targetOwner);
        Integer matched = null;
        for (String source : dexSources(caller.getDeclaringClass().getClassLoader())) {
            Integer found =
                    readConstructorIntArgument(
                            new File(source), target, ownerDesc, paramCount, argIndex);
            if (found == null) continue;
            if (matched != null)
                throw new NoSuchMethodException("Ambiguous constructor call in " + caller);
            matched = found;
        }
        if (matched == null)
            throw new NoSuchMethodException(
                    "Missing constructor constant int argument in " + caller + " -> " + ownerDesc);
        return matched;
    }

    /** Resolves the DEX switch case integer whose basic block contains {@code anchor}. */
    static int switchCase(Method method, String anchor)
            throws ReflectiveOperationException, IOException {
        Target target = methodTarget(method, false);
        Integer matched = null;
        for (String source : dexSources(method.getDeclaringClass().getClassLoader())) {
            Integer found = readSwitchCase(new File(source), anchor, target);
            if (found == null) continue;
            if (matched != null)
                throw new NoSuchMethodException("Duplicate DEX switch target for " + method);
            matched = found;
        }
        if (matched == null)
            throw new NoSuchMethodException(
                    "Missing switch case for anchor in " + method + ": " + anchor);
        return matched;
    }

    private static Target methodTarget(Method method, boolean callers) {
        return memberTarget(
                method.getDeclaringClass(),
                method.getName(),
                method.getParameterTypes(),
                method.getReturnType(),
                callers);
    }

    private static Target constructorTarget(java.lang.reflect.Constructor<?> ctor) {
        return memberTarget(
                ctor.getDeclaringClass(), "<init>", ctor.getParameterTypes(), void.class, false);
    }

    private static Target memberTarget(
            Class<?> owner,
            String name,
            Class<?>[] parameterTypes,
            Class<?> returnType,
            boolean callers) {
        var args = new ArrayList<String>();
        for (Class<?> parameter : parameterTypes) args.add(descriptor(parameter));
        return new Target(
                descriptor(owner), name, List.copyOf(args), descriptor(returnType), callers);
    }

    static List<Body> callers(Method method) throws ReflectiveOperationException, IOException {
        return find(method.getDeclaringClass().getClassLoader(), Set.of(), methodTarget(method, true));
    }

    static List<Body> callers(
            ClassLoader loader,
            Class<?> owner,
            String name,
            Class<?> result,
            Class<?>... parameters)
            throws ReflectiveOperationException, IOException {
        Method method = owner.getMethod(name, parameters);
        if (method.getReturnType() != result)
            throw new NoSuchMethodException("Call result changed: " + method);
        var args = new ArrayList<String>();
        for (Class<?> parameter : parameters) args.add(descriptor(parameter));
        return find(
                loader,
                Set.of(),
                new Target(descriptor(owner), name, List.copyOf(args), descriptor(result), true));
    }

    static List<Body> find(ClassLoader loader, Set<String> anchors)
            throws ReflectiveOperationException, IOException {
        return find(loader, anchors, null);
    }

    static List<Body> findInClass(Class<?> owner, Set<String> anchors)
            throws ReflectiveOperationException, IOException {
        return findInClass(owner.getClassLoader(), descriptor(owner), anchors);
    }

    static List<Body> findInClass(ClassLoader loader, String ownerDesc, Set<String> anchors)
            throws ReflectiveOperationException, IOException {
        return find(loader, anchors, new Target(ownerDesc, null, null, null, false));
    }

    // Inspecting a hooked process's BaseDexClassLoader elements requires DexFile.getName().
    @SuppressWarnings("deprecation")
    private static Set<String> dexSources(ClassLoader loader) throws ReflectiveOperationException {
        Object elements = Reflect.field(Reflect.field(loader, "pathList"), "dexElements");
        Set<String> sources = new LinkedHashSet<>();
        for (int i = 0; i < Array.getLength(elements); i++) {
            Object dex = Reflect.field(Array.get(elements, i), "dexFile");
            if (dex instanceof dalvik.system.DexFile file) sources.add(file.getName());
        }
        return sources;
    }

    private static List<Body> find(ClassLoader loader, Set<String> anchors, Target target)
            throws ReflectiveOperationException, IOException {
        List<Body> result = new ArrayList<>();
        for (String source : dexSources(loader)) result.addAll(read(new File(source), anchors, target));
        return List.copyOf(result);
    }

    static List<Body> read(File source, Set<String> anchors) throws IOException {
        return read(source, anchors, null);
    }

    /** File-based counterpart for offline contract checks without loading Samsung classes. */
    static List<Body> readCallers(
            File source, String owner, String name, List<String> parameters, String result)
            throws IOException {
        return read(source, Set.of(), new Target(owner, name, List.copyOf(parameters), result, true));
    }

    interface Work<T> {
        T run() throws Exception;
    }

    interface ReflectiveWork {
        void run() throws ReflectiveOperationException;
    }

    /**
     * Keeps decoded DEX files for the duration of {@code work} on this thread only, so a burst
     * of {@link #body} lookups opens each APK once instead of once per method.
     */
    static <T> T cached(Work<T> work) throws Exception {
        if (session.get() != null) return work.run();
        session.set(new Session());
        try {
            return work.run();
        } finally {
            session.remove();
        }
    }

    static void cachedReflective(ReflectiveWork work) throws ReflectiveOperationException {
        if (session.get() != null) {
            work.run();
            return;
        }
        session.set(new Session());
        try {
            work.run();
        } finally {
            session.remove();
        }
    }

    static void cachedRun(Runnable work) {
        if (session.get() != null) {
            work.run();
            return;
        }
        session.set(new Session());
        try {
            work.run();
        } finally {
            session.remove();
        }
    }

    /** Shares a startup snapshot with a queued continuation on the same thread.
     * The holder is cleared before running, so retaining a completed callback
     * cannot retain the APK. A cross-thread callback gets its own fresh session.
     */
    static Runnable cachedContinuation(Runnable work) {
        Thread owner = Thread.currentThread();
        var pending = new java.util.concurrent.atomic.AtomicReference<>(session.get());
        return () -> {
            Session captured = pending.getAndSet(null);
            if (session.get() != null) {
                work.run();
            } else if (captured != null && Thread.currentThread() == owner) {
                session.set(captured);
                try {
                    work.run();
                } finally {
                    session.remove();
                }
            } else {
                cachedRun(work);
            }
        };
    }

    private static final ThreadLocal<Session> session = new ThreadLocal<>();

    private record WarmStamp(long size, long modified) {}
    private static final Map<String, WarmSource> warming = new HashMap<>();
    private static final Map<String, WarmStamp> warmed = new HashMap<>();
    private static final class WarmWorker {
        static final java.util.concurrent.ExecutorService EXECUTOR =
                java.util.concurrent.Executors.newSingleThreadExecutor(task -> {
                    Thread thread = new Thread(() -> {
                        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                        task.run();
                    }, "dressroom-dex-prepare");
                    thread.setDaemon(true);
                    return thread;
                });
    }

    /** No hook/view work runs here. Publication transfers exclusive ownership of prepared readers. */
    static void prewarm(ClassLoader loader) throws ReflectiveOperationException {
        for (String path : dexSources(loader)) prewarm(new File(path), WarmWorker.EXECUTOR);
    }

    static void prewarm(File file, java.util.concurrent.Executor executor) {
        if (!file.isFile() || file.length() > 64L * 1024 * 1024) return;
        String key = file.toPath().toAbsolutePath().normalize().toString();
        WarmStamp stamp = new WarmStamp(file.length(), file.lastModified());
        WarmSource task;
        synchronized (warming) {
            if (warming.size() >= 2 || warmed.size() >= 32 || stamp.equals(warmed.get(key))) return;
            task = new WarmSource(key, file);
            warming.put(key, task); warmed.put(key, stamp);
        }
        try { executor.execute(task); }
        catch (RuntimeException error) {
            synchronized (warming) {
                if (warming.remove(key, task)) warmed.remove(key, stamp);
            }
            throw error;
        }
    }

    private static final class WarmSource implements Runnable {
        final String key;
        final File file;
        volatile boolean canceled;
        volatile Source ready;
        WarmSource(String key, File file) { this.key = key; this.file = file; }
        public void run() {
            try {
                if (canceled) return;
                if (!file.getName().endsWith(".dex")) try (ZipFile zip = new ZipFile(file)) {
                    long bytes = 0;
                    var entries = zip.entries();
                    while (entries.hasMoreElements()) {
                        var entry = entries.nextElement();
                        if (!entry.getName().matches("classes[0-9]*\\.dex")) continue;
                        if (entry.getSize() < 0 || (bytes += entry.getSize()) > 64L * 1024 * 1024) return;
                    }
                }
                if (canceled) return;
                Source source = new Session().source(file, false);
                for (Reader reader : source.readers) {
                    if (canceled) return;
                    reader.ensureAnchorIndex(true);
                }
                synchronized (warming) {
                    if (!canceled && warming.get(key) == this && source.matches(file)) ready = source;
                }
            } catch (IOException | RuntimeException ignored) {
                // Optional preparation cannot change the foreground resolver's result/error.
            } finally {
                if (ready == null) {
                    synchronized (warming) { warming.remove(key, this); }
                } else {
                    java.util.concurrent.CompletableFuture.delayedExecutor(10, java.util.concurrent.TimeUnit.SECONDS)
                            .execute(() -> {
                                synchronized (warming) { warming.remove(key, this); }
                                canceled = true; ready = null;
                            });
                }
            }
        }
    }

    private static Source takeWarm(String key) {
        synchronized (warming) {
            WarmSource task = warming.remove(key);
            if (task == null) return null;
            task.canceled = true;
            Source result = task.ready;
            task.ready = null;
            return result;
        }
    }

    record SessionStats(int files,int queryScans,int queryHits,int anchorIndexes,int callerIndexes,int indexBytes,int metadataBytes,int warmSources) {}
    static SessionStats sessionStats() {
        Session active=session.get();
        if (active == null) return null;
        int indexes = 0, callers = 0;
        for (Source source : active.sources.values())
            for (Reader reader : source.readers) {
                if (reader.stringUses != null) indexes++;
                if (reader.callUses != null) callers++;
            }
        return new SessionStats(active.loads,active.scans,active.hits,indexes,callers,
                16 * 1024 * 1024 - active.anchorBudget.remaining,
                1024 * 1024 - active.metadataBudget.remaining, active.warmSources);
    }

    private record Query(Set<String> anchors,Target target) {
        Query {anchors=Set.copyOf(anchors);}
    }
    private static final class Source {
        final long size,modified;
        final List<Reader> readers;
        final Map<Query,List<Body>> queries=new HashMap<>();
        int bodies;
        Source(long size,long modified,List<Reader> readers) {
            this.size=size;this.modified=modified;this.readers=List.copyOf(readers);
        }
        boolean matches(File file){return size==file.length() && modified==file.lastModified();}
    }

    static long sessionQueryMillis() {
        Session active = session.get();
        return active == null ? 0 : active.queryNanos / 1_000_000L;
    }

    private static final class Session {
        long queryNanos;
        final Map<String,Source> sources=new HashMap<>();
        // Shared by this installation only, including multidex/container sections.
        final AnchorBudget anchorBudget = new AnchorBudget();
        final MetadataBudget metadataBudget = new MetadataBudget();
        int loads,scans,hits,warmSources;

        Source source(File source) throws IOException {
            return source(source, true);
        }

        private Source source(File source, boolean allowPrepared) throws IOException {
            String key=source.toPath().toAbsolutePath().normalize().toString();
            Source cached=sources.get(key);
            if(cached!=null && cached.matches(source))return cached;
            sources.remove(key);
            if (cached != null) {
                for (Reader reader : cached.readers) {
                    anchorBudget.remaining += reader.anchorBytes;
                    metadataBudget.remaining += reader.metadataBytes;
                }
            }
            long size=source.length(),modified=source.lastModified();
            Source prepared = allowPrepared ? takeWarm(key) : null;
            if (prepared != null && prepared.matches(source)) {
                int bytes = prepared.readers.stream().mapToInt(reader -> reader.anchorBytes).sum();
                boolean fits = bytes <= anchorBudget.remaining;
                for (Reader reader : prepared.readers) {
                    if (!fits) {
                        reader.stringUses = reader.callUses = null;
                        reader.anchoredMethods = null;
                        reader.anchorIndexAttempted = reader.callIndexAttempted = false;
                        reader.anchorBytes = 0;
                    }
                    reader.anchorBudget = anchorBudget;
                    reader.metadataBudget = metadataBudget;
                    anchorBudget.remaining -= reader.anchorBytes;
                }
                sources.put(key, prepared); loads++; warmSources++;
                return prepared;
            }
            List<Reader> loaded = new ArrayList<>();
            visitDex(source, bytes -> {
                try {
                    for (Reader reader : Reader.readers(bytes)) {
                        reader.indexed = true;
                        reader.anchorBudget = anchorBudget;
                        reader.metadataBudget = metadataBudget;
                        loaded.add(reader);
                    }
                } catch (IndexOutOfBoundsException | IllegalArgumentException error) {
                    throw new IOException("Invalid DEX while caching editor signatures", error);
                }
                return false;
            });
            Source result=new Source(size,modified,loaded);
            if(!result.matches(source))throw new IOException("DEX source changed during discovery");
            sources.put(key,result);loads++;
            return result;
        }

        List<Reader> readers(File file) throws IOException {return source(file).readers;}

        List<Body> find(File file,Set<String> anchors,Target target) throws IOException {
            long start = System.nanoTime();
            try {
                return findCached(file, anchors, target);
            } finally {
                queryNanos += System.nanoTime() - start;
            }
        }

        private List<Body> findCached(File file, Set<String> anchors, Target target) throws IOException {
            Source source=source(file);Query query=new Query(anchors,target);
            List<Body> cached=source.queries.get(query);
            if(cached!=null){hits++;return cached;}
            List<Body> found=new ArrayList<>();scans++;
            for(Reader reader:source.readers)try {
                found.addAll(reader.find(query.anchors,target));
            }catch(IndexOutOfBoundsException | IllegalArgumentException | ArithmeticException error) {
                throw new IOException("Invalid DEX while resolving editor signatures",error);
            }
            List<Body> result=List.copyOf(found);
            // Session-local and bounded; broad APK-wide results do not monopolize memory.
            if(source.queries.size()<256 && result.size()<=512 && source.bodies+result.size()<=4096) {
                source.queries.put(query,result);source.bodies+=result.size();
            }
            return result;
        }
    }

    private static final class AnchorBudget {
        int remaining = 16 * 1024 * 1024;
    }

    private static final class MetadataBudget { int remaining = 1024 * 1024; }

    private static List<Body> read(File source, Set<String> anchors, Target target)
            throws IOException {
        List<Body> result = new ArrayList<>();
        Session active = session.get();
        if (active != null) {
            return active.find(source,anchors,target);
        }
        visitDex(source, bytes -> {
            result.addAll(inspect(bytes, anchors, target));
            return false;
        });
        return result;
    }

    static Integer readSwitchCase(File source, String anchor, Target target) throws IOException {
        Integer[] matched = new Integer[1];
        forReaders(source, "switch case", reader -> {
            Integer found = reader.findSwitchCase(anchor, target);
            if (found != null) {
                if (matched[0] != null)
                    throw new IllegalStateException("Duplicate DEX switch target for " + target.name);
                matched[0] = found;
            }
        });
        return matched[0];
    }

    static Map<String, Member> readStaticReadWrites(
            File source, String ctorOwnerDesc, List<String> ctorParams, String declaringType)
            throws IOException {
        return readStaticReadWrites(
                source, new Target(ctorOwnerDesc, "<init>", ctorParams, "V", false), declaringType);
    }

    static Integer readConstructorIntArgument(
            File source,
            String callerOwnerDesc,
            String callerName,
            List<String> callerParams,
            String callerResult,
            String targetOwnerDesc,
            int paramCount,
            int argIndex)
            throws IOException {
        return readConstructorIntArgument(
                source,
                new Target(callerOwnerDesc, callerName, callerParams, callerResult, false),
                targetOwnerDesc,
                paramCount,
                argIndex);
    }

    private static Map<String, Member> readStaticReadWrites(
            File source, Target target, String declaringType) throws IOException {
        List<Map<String, Member>> matched = new ArrayList<>(1);
        forReaders(source, "constructor view bindings", reader -> {
            Map<String, Member> found = reader.findStaticReadWrites(target, declaringType);
            if (found != null) {
                if (!matched.isEmpty())
                    throw new IllegalStateException("Duplicate DEX constructor for " + target.owner);
                matched.add(found);
            }
        });
        return matched.isEmpty() ? null : matched.get(0);
    }

    private static Integer readConstructorIntArgument(
            File source, Target target, String ownerDesc, int paramCount, int argIndex)
            throws IOException {
        Integer[] matched = new Integer[1];
        forReaders(source, "constructor int argument", reader -> {
            Integer found =
                    reader.findConstructorIntArgument(target, ownerDesc, paramCount, argIndex);
            if (found != null) {
                if (matched[0] != null)
                    throw new IllegalStateException("Ambiguous DEX constructor call in " + target.name);
                matched[0] = found;
            }
        });
        return matched[0];
    }

    private interface ReaderConsumer {
        void accept(Reader reader);
    }

    private static void forReaders(File source, String context, ReaderConsumer consumer)
            throws IOException {
        Session active = session.get();
        if (active != null) {
            for (Reader reader : active.readers(source)) {
                try {
                    consumer.accept(reader);
                } catch (IndexOutOfBoundsException | IllegalArgumentException | ArithmeticException error) {
                    throw new IOException("Invalid DEX while resolving " + context, error);
                }
            }
            return;
        }
        visitDex(source, bytes -> {
            try {
                for (Reader reader : Reader.readers(bytes)) consumer.accept(reader);
                return false;
            } catch (IndexOutOfBoundsException | IllegalArgumentException | ArithmeticException error) {
                throw new IOException("Invalid DEX while resolving " + context, error);
            }
        });
    }

    private interface DexVisitor {
        boolean accept(byte[] bytes) throws IOException;
    }

    private static void visitDex(File source, DexVisitor visitor) throws IOException {
        if (source.getName().endsWith(".dex")) {
            if (source.length() > MAX_DEX) throw new IOException("DEX is too large");
            visitor.accept(Files.readAllBytes(source.toPath()));
            return;
        }
        try (ZipFile zip = new ZipFile(source)) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (!entry.getName().matches("classes[0-9]*\\.dex")) continue;
                long declaredSize = entry.getSize();
                if (declaredSize > MAX_DEX) throw new IOException("DEX is too large");
                try (var input = zip.getInputStream(entry)) {
                    byte[] bytes;
                    if (declaredSize > 0) {
                        int size = (int) declaredSize;
                        byte[] buf = new byte[size];
                        int read = 0;
                        while (read < size) {
                            int n = input.read(buf, read, size - read);
                            if (n < 0) break;
                            read += n;
                        }
                        int extra = read == size ? input.read() : -1;
                        if (read == size && extra == -1) {
                            bytes = buf;
                        } else if (extra == -1) {
                            bytes = java.util.Arrays.copyOf(buf, read);
                        } else {
                            byte[] rest = input.readNBytes(MAX_DEX - size);
                            if (input.read() != -1) throw new IOException("DEX is too large");
                            bytes = new byte[size + 1 + rest.length];
                            System.arraycopy(buf, 0, bytes, 0, size);
                            bytes[size] = (byte) extra;
                            System.arraycopy(rest, 0, bytes, size + 1, rest.length);
                        }
                    } else {
                        bytes = input.readNBytes(MAX_DEX + 1);
                        if (bytes.length > MAX_DEX) throw new IOException("DEX is too large");
                    }
                    if (visitor.accept(bytes)) return;
                }
            }
        }
    }

    static List<Body> inspect(byte[] bytes, Set<String> anchors) throws IOException {
        return inspect(bytes, anchors, null);
    }

    static Body inspect(byte[] bytes, Method method) throws IOException {
        List<Body> found = inspect(bytes, Set.of(), methodTarget(method, false));
        if (found.size() != 1)
            throw new IllegalStateException("Expected 1 DEX body for " + method + ", found " + found.size());
        return found.get(0);
    }

    private static List<Body> inspect(byte[] bytes, Set<String> anchors, Target target)
            throws IOException {
        try {
            List<Reader> sections = Reader.readers(bytes);
            if (sections.size() == 1) return sections.get(0).find(anchors, target);
            List<Body> found = new ArrayList<>();
            for (Reader reader : sections) found.addAll(reader.find(anchors, target));
            return found;
        } catch (IndexOutOfBoundsException | IllegalArgumentException | ArithmeticException error) {
            throw new IOException("Invalid DEX while resolving editor signatures", error);
        }
    }

    // Uses arrive in method ordinal order. A stable operand bucket pass preserves that
    // order within each ID, including repeated calls, without comparison sorting large DEXes.
    static long[] orderedUses(long[] uses, int count) {
        if (count >= 4096) {
            int[] offsets = new int[65536];
            int i = 0;
            for (; i < count; i++) {
                int id = (int) (uses[i] >>> 32);
                if ((id & ~0xffff) != 0) break; // Jumbo string, use the general sorter.
                offsets[id]++;
            }
            if (i == count) {
                int next = 0;
                for (int id = 0; id < offsets.length; id++) {
                    int size = offsets[id];
                    offsets[id] = next;
                    next += size;
                }
                long[] sorted = new long[count];
                for (i = 0; i < count; i++) {
                    long use = uses[i];
                    sorted[offsets[(int) (use >>> 32)]++] = use;
                }
                return sorted;
            }
        }
        long[] sorted = java.util.Arrays.copyOf(uses, count);
        java.util.Arrays.sort(sorted);
        return sorted;
    }

    private static final class Reader {
        final byte[] data;
        final int headerOffset;
        final int stringCount, strings, typeCount, types, protos, fields, methodCount, methods, classCount, classDefs;
        Map<Set<String>, Map<Integer, String>> anchorCache;
        boolean indexed;
        private AnchorBudget anchorBudget;
        private int anchorBytes;
        private MetadataBudget metadataBudget;
        private int metadataBytes;
        private boolean anchorIndexAttempted;
        private boolean callIndexAttempted;
        private long[] stringUses;
        private long[] callUses;
        private int[] anchoredMethods;
        private int[] classDefByType;
        private Map<Integer, Member> fieldMetadata;
        private Map<Integer, Call> callMetadata;
        private byte stringsSortedState;
        private byte typesSortedState;
        private byte methodsSortedState;

        static List<Reader> readers(byte[] data) {
            Reader first = new Reader(data, 0, null);
            int headerSize = first.u32(36);
            if (headerSize < 120 || data.length < 120) return List.of(first);
            int containerSize = first.u32(112);
            int declaredOffset = first.u32(116);
            int firstSize = first.u32(32);
            if (declaredOffset != 0 || containerSize > data.length || containerSize <= firstSize) {
                return List.of(first);
            }
            Map<Long, Map<Set<String>, Map<Integer, String>>> sharedAnchors = new HashMap<>();
            List<Reader> sections = new ArrayList<>();
            int offset = 0;
            while (offset < containerSize) {
                if (containerSize - offset < 120)
                    throw new IllegalArgumentException("Truncated DEX container section");
                Reader section = new Reader(data, offset, sharedAnchors);
                int sectionHeader = section.u32(offset + 36);
                int sectionSize = section.u32(offset + 32);
                int sectionOffset = section.u32(offset + 116);
                if (sectionHeader < 120
                        || sectionSize <= 0
                        || sectionOffset != offset
                        || sectionSize > containerSize - offset) {
                    throw new IllegalArgumentException(
                            "Invalid DEX container section at " + offset);
                }
                sections.add(section);
                offset += sectionSize;
            }
            return sections;
        }

        int classDef(String owner) {
            int typeIdx = findTypeIndex(owner);
            if (typeIdx < 0) return -1;
            if (indexed && typeIdx < typeCount) {
                if (classDefByType == null) {
                    int[] index = new int[typeCount];
                    java.util.Arrays.fill(index, -1);
                    for (int i = 0; i < classCount; i++) {
                        int t = u32(classDefs + i * 32);
                        if (t < typeCount && index[t] < 0) index[t] = i;
                    }
                    classDefByType = index;
                }
                return classDefByType[typeIdx];
            }
            for (int i = 0; i < classCount; i++) {
                if (u32(classDefs + i * 32) == typeIdx) return i;
            }
            return -1;
        }

        Reader(
                byte[] data,
                int headerOffset,
                Map<Long, Map<Set<String>, Map<Integer, String>>> sharedAnchors) {
            this.data = data;
            this.headerOffset = headerOffset;
            if (headerOffset < 0
                    || data.length - headerOffset < 112
                    || data[headerOffset] != 'd'
                    || data[headerOffset + 1] != 'e'
                    || data[headerOffset + 2] != 'x'
                    || data[headerOffset + 3] != '\n'
                    || u32(headerOffset + 40) != 0x12345678)
                throw new IllegalArgumentException("Unsupported DEX header");
            stringCount = u32(headerOffset + 56);
            strings = u32(headerOffset + 60);
            typeCount = u32(headerOffset + 64);
            types = u32(headerOffset + 68);
            protos = u32(headerOffset + 76);
            fields = u32(headerOffset + 84);
            methodCount = u32(headerOffset + 88);
            methods = u32(headerOffset + 92);
            classCount = u32(headerOffset + 96);
            classDefs = u32(headerOffset + 100);
            if (sharedAnchors != null) {
                long tableKey = (((long) strings) << 32) | (stringCount & 0xffffffffL);
                anchorCache = sharedAnchors.computeIfAbsent(tableKey, ignored -> new HashMap<>());
            } else {
                anchorCache = null;
            }
        }

        int u16(int offset) {
            return (data[offset] & 255) | ((data[offset + 1] & 255) << 8);
        }

        int u32(int offset) {
            int value = s32(offset);
            if (value < 0) throw new IllegalArgumentException("DEX offset exceeds limit");
            return value;
        }

        int s32(int offset) {
            return u16(offset) | (u16(offset + 2) << 16);
        }

        int leb(int[] cursor) {
            int value = 0;
            for (int shift = 0; shift < 35; shift += 7) {
                int next = data[cursor[0]++] & 255;
                if (shift == 28 && (next & 0xf8) != 0)
                    throw new IllegalArgumentException("Invalid DEX ULEB128");
                value |= (next & 127) << shift;
                if ((next & 128) == 0) return value;
            }
            throw new IllegalArgumentException("Invalid DEX ULEB128");
        }

        int textOffset(int index) {
            int[] cursor = {u32(strings + index * 4)};
            leb(cursor);
            return cursor[0];
        }

        String text(int index) {
            int start = textOffset(index), end = start;
            while (data[end] != 0) end++;
            return new String(data, start, end - start, StandardCharsets.UTF_8);
        }

        String type(int index) {
            return text(u32(types + index * 4));
        }

        boolean matchesText(int index, String expected) {
            int start = textOffset(index), len = expected.length();
            for (int p = 0; p < len; p++) {
                char c = expected.charAt(p);
                if (c >= 0x80) return text(index).equals(expected);
                if (data[start + p] != (byte) c) return false;
            }
            return data[start + len] == 0;
        }

        boolean matchesType(int index, String expected) {
            return matchesText(u32(types + index * 4), expected);
        }

        private int compareString(int index, String expected) {
            int pos = textOffset(index);
            int len = expected.length();
            for (int p = 0; p < len; p++) {
                int b = data[pos] & 0xff;
                if (b == 0) return -1;
                char ec = expected.charAt(p);
                if (b < 0x80 && ec < 0x80) {
                    if (b != ec) return b - ec;
                    pos++;
                } else {
                    return text(index).compareTo(expected);
                }
            }
            return data[pos] == 0 ? 0 : 1;
        }

        private int compareStrings(int a, int b) {
            int pa = textOffset(a), pb = textOffset(b);
            while (true) {
                int ba = data[pa] & 0xff;
                int bb = data[pb] & 0xff;
                if (ba == 0 || bb == 0) return ba - bb;
                if (ba < 0x80 && bb < 0x80) {
                    if (ba != bb) return ba - bb;
                    pa++;
                    pb++;
                } else {
                    return text(a).compareTo(text(b));
                }
            }
        }

        private boolean isStringsSorted() {
            if (stringsSortedState != 0) return stringsSortedState > 0;
            if (stringCount <= 1) {
                stringsSortedState = 1;
                return true;
            }
            int step = stringCount <= 256 ? 1 : Math.max(1, (stringCount - 1) / 32);
            for (int i = 0; i < stringCount - 1; i += step) {
                if (compareStrings(i, i + 1) > 0) {
                    stringsSortedState = -1;
                    return false;
                }
            }
            if (compareStrings(stringCount - 2, stringCount - 1) > 0) {
                stringsSortedState = -1;
                return false;
            }
            stringsSortedState = 1;
            return true;
        }

        private int findStringIndex(String expected) {
            if (isStringsSorted()) {
                int lo = 0, hi = stringCount - 1;
                while (lo <= hi) {
                    int mid = (lo + hi) >>> 1;
                    int cmp = compareString(mid, expected);
                    if (cmp == 0) return mid;
                    if (cmp < 0) lo = mid + 1;
                    else hi = mid - 1;
                }
                return -1;
            }
            for (int i = 0; i < stringCount; i++) {
                if (matchesText(i, expected)) return i;
            }
            return -1;
        }

        private boolean isTypesSorted() {
            if (typesSortedState != 0) return typesSortedState > 0;
            if (typeCount <= 1) {
                typesSortedState = 1;
                return true;
            }
            int step = typeCount <= 256 ? 1 : Math.max(1, (typeCount - 1) / 32);
            for (int i = 0; i < typeCount - 1; i += step) {
                if (u32(types + i * 4) > u32(types + (i + 1) * 4)) {
                    typesSortedState = -1;
                    return false;
                }
            }
            if (u32(types + (typeCount - 2) * 4) > u32(types + (typeCount - 1) * 4)) {
                typesSortedState = -1;
                return false;
            }
            typesSortedState = 1;
            return true;
        }

        private int findTypeIndex(String expected) {
            int strIdx = findStringIndex(expected);
            if (strIdx < 0) return -1;
            if (isTypesSorted()) {
                int lo = 0, hi = typeCount - 1;
                while (lo <= hi) {
                    int mid = (lo + hi) >>> 1;
                    int desc = u32(types + mid * 4);
                    if (desc == strIdx) return mid;
                    if (desc < strIdx) lo = mid + 1;
                    else hi = mid - 1;
                }
                return -1;
            }
            for (int i = 0; i < typeCount; i++) {
                if (u32(types + i * 4) == strIdx) return i;
            }
            return -1;
        }

        private boolean isMethodsSorted() {
            if (methodsSortedState != 0) return methodsSortedState > 0;
            if (methodCount <= 1) {
                methodsSortedState = 1;
                return true;
            }
            int step = methodCount <= 256 ? 1 : Math.max(1, (methodCount - 1) / 32);
            for (int i = 0; i < methodCount - 1; i += step) {
                if (compareMethodOrder(i, i + 1) > 0) {
                    methodsSortedState = -1;
                    return false;
                }
            }
            if (compareMethodOrder(methodCount - 2, methodCount - 1) > 0) {
                methodsSortedState = -1;
                return false;
            }
            methodsSortedState = 1;
            return true;
        }

        private int compareMethodOrder(int a, int b) {
            int oa = methods + a * 8, ob = methods + b * 8;
            int ca = u16(oa), cb = u16(ob);
            if (ca != cb) return ca - cb;
            int na = u32(oa + 4), nb = u32(ob + 4);
            if (na != nb) return Integer.compare(na, nb);
            return u16(oa + 2) - u16(ob + 2);
        }

        Map<Integer, String> anchorIds(Set<String> anchors) {
            if (anchors.isEmpty()) return Map.of();
            if (anchorCache == null && indexed) anchorCache = new HashMap<>();
            if (anchorCache != null) {
                Map<Integer, String> cached = anchorCache.get(anchors);
                if (cached != null) return cached;
            }
            Map<Integer, String> ids = new HashMap<>();
            if (isStringsSorted()) {
                for (String anchor : anchors) {
                    int idx = findStringIndex(anchor);
                    if (idx >= 0) ids.put(idx, anchor);
                }
            } else {
                for (int i = 0; i < stringCount; i++) {
                    for (String anchor : anchors) {
                        if (matchesText(i, anchor)) ids.put(i, anchor);
                    }
                }
            }
            if (anchorCache != null) anchorCache.put(Set.copyOf(anchors), ids);
            return ids;
        }

        boolean matchesMethodProto(int index, Target target) {
            int method = methods + index * 8, proto = protos + u16(method + 2) * 12;
            int args = u32(proto + 8), size = args == 0 ? 0 : u32(args);
            if (size != target.parameters.size()
                    || !matchesType(u32(proto + 4), target.result)) return false;
            for (int a = 0; a < size; a++)
                if (!matchesType(u16(args + 4 + a * 2), target.parameters.get(a))) return false;
            return true;
        }

        boolean matchesMethod(int index, Target target) {
            int method = methods + index * 8;
            return matchesText(u32(method + 4), target.name) && matchesMethodProto(index, target);
        }

        int findMethodCode(Target target) {
            int def = classDef(target.owner);
            if (def < 0) return -1;
            int offset = u32(classDefs + def * 32 + 24);
            if (offset == 0) return -1;
            int[] cursor = {offset};
            int staticFields = leb(cursor), instanceFields = leb(cursor);
            int direct = leb(cursor), virtual = leb(cursor);
            for (int n = 0; n < staticFields + instanceFields; n++) {
                leb(cursor);
                leb(cursor);
            }
            for (int countMethods : new int[] {direct, virtual}) {
                int index = 0;
                for (int n = 0; n < countMethods; n++) {
                    index += leb(cursor);
                    leb(cursor);
                    int code = leb(cursor);
                    if (code != 0 && matchesMethod(index, target)) return code;
                }
            }
            return -1;
        }

        Integer findSwitchCase(String anchor, Target target) {
            Map<Integer, String> ids = anchorIds(Set.of(anchor));
            if (ids.isEmpty()) return null;
            int code = findMethodCode(target);
            return code < 0 ? null : resolveSwitchCase(code, ids);
        }

        Map<String, Member> findStaticReadWrites(Target target, String declaringType) {
            int code = findMethodCode(target);
            if (code < 0) return null;
            Map<String, Member> assigned = new LinkedHashMap<>();
            Map<Integer, String> staticIntIds = new HashMap<>();
            Map<Integer, String> derivedViewIds = new HashMap<>();
            String pendingInvokeId = null;
            int units = u32(code + 12), base = code + 16;
            for (int pc = 0; pc < units; ) {
                int word = u16(base + pc * 2), op = word & 255;
                if (op >= 0x60 && op <= 0x66) {
                    int dst = word >>> 8;
                    Member m = fieldMember(u16(base + pc * 2 + 2));
                    if (m.type.equals("I")) staticIntIds.put(dst, m.name);
                    else staticIntIds.remove(dst);
                    derivedViewIds.remove(dst);
                    pendingInvokeId = null;
                } else if (op == 0x01 || op == 0x02 || op == 0x03) {
                    int dst = op == 0x01 ? (word >>> 8) & 15
                            : op == 0x02 ? word >>> 8 : u16(base + pc * 2 + 2);
                    int src = op == 0x01 ? (word >>> 12) & 15
                            : op == 0x02 ? u16(base + pc * 2 + 2) : u16(base + pc * 2 + 4);
                    copyTrackingEntry(staticIntIds, src, dst);
                    derivedViewIds.remove(dst);
                } else if (op == 0x07 || op == 0x08 || op == 0x09) {
                    int dst = op == 0x07 ? (word >>> 8) & 15
                            : op == 0x08 ? word >>> 8 : u16(base + pc * 2 + 2);
                    int src = op == 0x07 ? (word >>> 12) & 15
                            : op == 0x08 ? u16(base + pc * 2 + 2) : u16(base + pc * 2 + 4);
                    copyTrackingEntry(derivedViewIds, src, dst);
                    staticIntIds.remove(dst);
                } else if (op >= 0x6e && op <= 0x72 || op >= 0x74 && op <= 0x78) {
                    pendingInvokeId = invokedStaticId(word, op, base, pc, staticIntIds);
                } else if (op == 0x0c) {
                    int dst = word >>> 8;
                    if (pendingInvokeId != null) derivedViewIds.put(dst, pendingInvokeId);
                    else derivedViewIds.remove(dst);
                    staticIntIds.remove(dst);
                    pendingInvokeId = null;
                } else if (op == 0x1f) {
                    staticIntIds.remove(word >>> 8);
                    pendingInvokeId = null;
                } else if (op >= 0x59 && op <= 0x5f) {
                    int valReg = (word >>> 8) & 15;
                    String idName = derivedViewIds.get(valReg);
                    if (idName == null) idName = staticIntIds.get(valReg);
                    Member w = fieldMember(u16(base + pc * 2 + 2));
                    if (idName != null && w.owner.equals(declaringType)) {
                        assigned.putIfAbsent(idName, w);
                    }
                    pendingInvokeId = null;
                } else {
                    invalidateWrittenRegister(staticIntIds, word, op, base, pc);
                    invalidateWrittenRegister(derivedViewIds, word, op, base, pc);
                    pendingInvokeId = null;
                }
                int width = width(base, pc);
                if (width <= 0 || width > units - pc)
                    throw new IllegalArgumentException("Invalid DEX instruction span");
                pc += width;
            }
            return assigned;
        }

        private static void copyTrackingEntry(Map<Integer, String> map, int src, int dst) {
            String value = map.get(src);
            if (value != null) map.put(dst, value);
            else map.remove(dst);
        }

        private String invokedStaticId(
                int word, int op, int base, int pc, Map<Integer, String> staticIntIds) {
            if (op >= 0x6e && op <= 0x72) {
                int count = Math.min((word >>> 12) & 15, 5);
                int word2 = u16(base + pc * 2 + 4);
                for (int slot = 0; slot < count; slot++) {
                    int reg = slot == 4 ? ((word >>> 8) & 15) : ((word2 >>> (slot * 4)) & 15);
                    String id = staticIntIds.get(reg);
                    if (id != null) return id;
                }
            } else {
                int count = word >>> 8;
                int firstReg = u16(base + pc * 2 + 4);
                for (int slot = 0; slot < count; slot++) {
                    String id = staticIntIds.get(firstReg + slot);
                    if (id != null) return id;
                }
            }
            return null;
        }

        Integer findConstructorIntArgument(
                Target target, String ownerDesc, int paramCount, int argIndex) {
            int code = findMethodCode(target);
            if (code < 0) return null;
            Map<Integer, Integer> consts = new HashMap<>();
            Integer matched = null;
            int units = u32(code + 12), base = code + 16;
            for (int pc = 0; pc < units; ) {
                int word = u16(base + pc * 2), op = word & 255;
                if (op == 0x12) {
                    consts.put((word >>> 8) & 15, ((short) word) >> 12);
                } else if (op == 0x13) {
                    consts.put(word >>> 8, (int) (short) u16(base + pc * 2 + 2));
                } else if (op == 0x14) {
                    consts.put(word >>> 8, s32(base + pc * 2 + 2));
                } else if (op == 0x15) {
                    consts.put(word >>> 8, ((short) u16(base + pc * 2 + 2)) << 16);
                } else if (op == 0x01 || op == 0x02 || op == 0x03) {
                    int dst = op == 0x01 ? (word >>> 8) & 15
                            : op == 0x02 ? word >>> 8 : u16(base + pc * 2 + 2);
                    int src = op == 0x01 ? (word >>> 12) & 15
                            : op == 0x02 ? u16(base + pc * 2 + 2) : u16(base + pc * 2 + 4);
                    Integer v = consts.get(src);
                    if (v != null) consts.put(dst, v);
                    else consts.remove(dst);
                } else if (op == 0x70 || op == 0x76) {
                    Call invoked = call(u16(base + pc * 2 + 2), pc, false);
                    if (invoked.owner.equals(ownerDesc)
                            && invoked.name.equals("<init>")
                            && invoked.parameters.size() == paramCount) {
                        int slot = 1 + argIndex;
                        int reg;
                        if (op == 0x70) {
                            int argCount = (word >>> 12) & 15;
                            if (slot >= 0 && slot <= 4 && slot < argCount) {
                                int word2 = u16(base + pc * 2 + 4);
                                reg = slot == 4 ? ((word >>> 8) & 15) : ((word2 >>> (slot * 4)) & 15);
                            } else {
                                reg = -1;
                            }
                        } else {
                            reg = u16(base + pc * 2 + 4) + slot;
                        }
                        Integer val = reg < 0 ? null : consts.get(reg);
                        if (val != null) {
                            if (matched != null && !matched.equals(val))
                                throw new IllegalStateException(
                                        "Multiple constructor int literals for " + ownerDesc);
                            matched = val;
                        }
                    }
                } else {
                    invalidateWrittenRegister(consts, word, op, base, pc);
                }
                int width = width(base, pc);
                if (width <= 0 || width > units - pc)
                    throw new IllegalArgumentException("Invalid DEX instruction span");
                pc += width;
            }
            return matched;
        }

        private void invalidateWrittenRegister(
                Map<Integer, ?> regs, int word, int op, int base, int pc) {
            if (op == 0x04 || op == 0x07 || op == 0x12 || op == 0x20 || op == 0x21
                    || op >= 0x52 && op <= 0x58 || op >= 0x7b && op <= 0x8f
                    || op >= 0xb0 && op <= 0xd7) {
                int dst = (word >>> 8) & 15;
                regs.remove(dst);
                if (op == 0x04) regs.remove(dst + 1);
            } else if (op == 0x05 || op == 0x08 || op >= 0x0a && op <= 0x0d
                    || op >= 0x13 && op <= 0x1f || op == 0x22 || op == 0x23
                    || op >= 0x44 && op <= 0x4a || op >= 0x60 && op <= 0x66
                    || op >= 0x90 && op <= 0xaf || op >= 0xd8 && op <= 0xe2) {
                int dst = word >>> 8;
                regs.remove(dst);
                if (op == 0x05 || op == 0x0b || op >= 0x16 && op <= 0x19) regs.remove(dst + 1);
            } else if (op == 0x06 || op == 0x09) {
                int dst = u16(base + pc * 2 + 2);
                regs.remove(dst);
                if (op == 0x06) regs.remove(dst + 1);
            }
        }

        private Integer resolveSwitchCase(int code, Map<Integer, String> ids) {
            int units = u32(code + 12), base = code + 16;
            List<Integer> anchorPcs = new ArrayList<>();
            List<int[]> targets = new ArrayList<>();
            int switchCount = 0;
            for (int pc = 0; pc < units; ) {
                int op = u16(base + pc * 2) & 255;
                if (op == 0x1a || op == 0x1b) {
                    int id = op == 0x1a ? u16(base + pc * 2 + 2) : u32(base + pc * 2 + 2);
                    if (ids.containsKey(id)) anchorPcs.add(pc);
                } else if (op == 0x2b || op == 0x2c) {
                    switchCount++;
                    int payloadPc = pc + s32(base + pc * 2 + 2);
                    int payload = base + payloadPc * 2;
                    int ident = u16(payload);
                    int size = u16(payload + 2);
                    if (ident == 0x0100) {
                        int firstKey = s32(payload + 4);
                        for (int k = 0; k < size; k++)
                            targets.add(new int[] {firstKey + k, pc + s32(payload + 8 + k * 4)});
                    } else if (ident == 0x0200) {
                        for (int k = 0; k < size; k++)
                            targets.add(new int[] {
                                s32(payload + 4 + k * 4),
                                pc + s32(payload + 4 + size * 4 + k * 4)
                            });
                    }
                }
                int width = width(base, pc);
                if (width <= 0 || width > units - pc)
                    throw new IllegalArgumentException("Invalid DEX instruction span");
                pc += width;
            }
            if (anchorPcs.isEmpty()) return null;
            if (anchorPcs.size() != 1 || switchCount != 1)
                throw new IllegalArgumentException("Ambiguous DEX switch structure for anchor");
            int anchorPc = anchorPcs.get(0);
            int bestTarget = -1;
            for (int[] entry : targets)
                if (entry[1] <= anchorPc && entry[1] > bestTarget) bestTarget = entry[1];
            if (bestTarget < 0) return null;
            Integer key = null;
            for (int[] entry : targets) {
                if (entry[1] == bestTarget) {
                    if (key != null)
                        throw new IllegalArgumentException("Merged DEX switch case for anchor");
                    key = entry[0];
                }
            }
            return key;
        }

        List<Body> find(Set<String> anchors, Target target) {
            Map<Integer, String> ids = anchorIds(anchors);
            List<Body> found = new ArrayList<>();
            boolean classAnchorOnly = target != null && target.name == null;
            if (ids.isEmpty() && (target == null || classAnchorOnly)) return found;
            // Exact methods and owner-scoped queries already avoid unrelated classes.
            if (indexed && target == null && ensureAnchorIndex()) {
                scanIndexed(stringUses, ids.keySet(), ids, found, false);
                return found;
            }
            Set<Integer> callIds = null;
            int singleCallId = -1;
            if (target != null && target.callers) {
                int ownerTypeIdx = findTypeIndex(target.owner);
                if (ownerTypeIdx < 0) return found;
                int nameStrIdx = findStringIndex(target.name);
                if (nameStrIdx < 0) return found;
                callIds = new LinkedHashSet<>();
                if (isMethodsSorted()) {
                    int lo = 0, hi = methodCount;
                    while (lo < hi) {
                        int mid = (lo + hi) >>> 1;
                        int mOff = methods + mid * 8;
                        int cls = u16(mOff);
                        if (cls < ownerTypeIdx) lo = mid + 1;
                        else if (cls > ownerTypeIdx) hi = mid;
                        else if (u32(mOff + 4) < nameStrIdx) lo = mid + 1;
                        else hi = mid;
                    }
                    for (int i = lo; i < methodCount; i++) {
                        int mOff = methods + i * 8;
                        if (u16(mOff) != ownerTypeIdx || u32(mOff + 4) != nameStrIdx) break;
                        if (matchesMethodProto(i, target)) callIds.add(i);
                    }
                } else {
                    for (int i = 0; i < methodCount; i++) {
                        int mOff = methods + i * 8;
                        if (u16(mOff) == ownerTypeIdx
                                && u32(mOff + 4) == nameStrIdx
                                && matchesMethodProto(i, target)) callIds.add(i);
                    }
                }
                if (callIds.isEmpty()) return found;
                if (indexed && ensureCallIndex()) {
                    scanIndexed(callUses, callIds, ids, found, true);
                    return found;
                }
                if (callIds.size() == 1) singleCallId = callIds.iterator().next();
            }
            int first = 0, count = classCount, base = classDefs;
            if (target != null && !target.callers) {
                int def = classDef(target.owner);
                if (def < 0) return found;
                first = def;
                count = def + 1;
            }
            int singleAnchorId = ids.size() == 1 ? ids.keySet().iterator().next() : -1;
            String singleAnchorName = singleAnchorId >= 0 ? ids.get(singleAnchorId) : null;
            boolean unanchored = target != null && !classAnchorOnly;
            for (int i = first; i < count; i++) {
                int offset = u32(base + i * 32 + 24);
                if (offset == 0) continue;
                int[] cursor = {offset};
                int staticFields = leb(cursor), instanceFields = leb(cursor);
                int direct = leb(cursor), virtual = leb(cursor);
                for (int n = 0; n < staticFields + instanceFields; n++) {
                    leb(cursor);
                    leb(cursor);
                }
                for (int countMethods : new int[] {direct, virtual}) {
                    int index = 0;
                    for (int n = 0; n < countMethods; n++) {
                        index += leb(cursor);
                        int access = leb(cursor), code = leb(cursor);
                        if (code == 0) continue;
                        if (target != null && !target.callers && !classAnchorOnly
                                && !matchesMethod(index, target)) continue;
                        if (callIds != null) {
                            boolean calls = false;
                            int units = u32(code + 12), instructions = code + 16;
                            for (int pc = 0; pc < units; ) {
                                int op = u16(instructions + pc * 2) & 255;
                                if (op >= 0x6e && op <= 0x72 || op >= 0x74 && op <= 0x78) {
                                    int invoked = u16(instructions + pc * 2 + 2);
                                    if (singleCallId >= 0
                                            ? invoked == singleCallId
                                            : callIds.contains(invoked)) {
                                        calls = true;
                                        break;
                                    }
                                }
                                int w = width(instructions, pc);
                                if (w <= 0 || w > units - pc)
                                    throw new IllegalArgumentException(
                                            "Invalid DEX instruction span");
                                pc += w;
                            }
                            if (!calls) continue;
                        }
                        scan(index, access, code, ids, singleAnchorId, singleAnchorName, found, unanchored);
                    }
                }
            }
            return found;
        }

        private void scanIndexed(
                long[] uses, Set<Integer> operandIds, Map<Integer, String> anchors,
                List<Body> found, boolean unanchored) {
            java.util.BitSet candidates = new java.util.BitSet();
            for (int id : operandIds) {
                long key = ((long) id) << 32;
                int lo = 0, hi = uses.length;
                while (lo < hi) {
                    int mid = (lo + hi) >>> 1;
                    if (uses[mid] < key) lo = mid + 1;
                    else hi = mid;
                }
                for (int n = lo; n < uses.length && (uses[n] >>> 32) == id; n++)
                    candidates.set((int) uses[n]);
            }
            int single = anchors.size() == 1 ? anchors.keySet().iterator().next() : -1;
            // Ordinals retain class/direct/virtual order, and multiple calls in the
            // same method still produce exactly one body, as in the linear scanner.
            for (int ordinal = candidates.nextSetBit(0); ordinal >= 0;
                    ordinal = candidates.nextSetBit(ordinal + 1)) {
                int entry = ordinal * 3;
                scan(anchoredMethods[entry], anchoredMethods[entry + 1], anchoredMethods[entry + 2],
                        anchors, single, single >= 0 ? anchors.get(single) : null, found, unanchored, true);
            }
        }

        private boolean ensureCallIndex() {
            if (callIndexAttempted) return callUses != null;
            callIndexAttempted = true;
            // Reuse method coordinates from the anchor index. If that index was too
            // large, retain the original caller scanner rather than adding memory.
            if (!ensureAnchorIndex()) return false;
            int limit = Math.min(262144, anchorBudget.remaining / Long.BYTES);
            if (limit < 256) return false;
            long[] uses = new long[Math.min(1024, limit)];
            int count = 0;
            for (int entry = 0; entry < anchoredMethods.length; entry += 3) {
                int code = anchoredMethods[entry + 2];
                int units = u32(code + 12), base = code + 16;
                for (int pc = 0; pc < units; ) {
                    int op = u16(base + pc * 2) & 255;
                    int span = width(base, pc);
                    if (span <= 0 || span > units - pc)
                        throw new IllegalArgumentException("Invalid DEX instruction span");
                    if (op >= 0x6e && op <= 0x72 || op >= 0x74 && op <= 0x78) {
                        if (count == limit) return false;
                        if (count == uses.length)
                            uses = java.util.Arrays.copyOf(uses, Math.min(limit, uses.length * 2));
                        int method = u16(base + pc * 2 + 2);
                        uses[count++] = (((long) method) << 32) | (entry / 3);
                    }
                    pc += span;
                }
            }
            callUses = orderedUses(uses, count);
            int bytes = count * Long.BYTES;
            anchorBytes += bytes;
            anchorBudget.remaining -= bytes;
            return true;
        }

        /** Index instruction operands, never raw byte matches or rendered method bodies. */
        private boolean ensureAnchorIndex() {
            return ensureAnchorIndex(false);
        }

        private boolean ensureAnchorIndex(boolean prepareCallers) {
            if (anchorIndexAttempted) return stringUses != null;
            anchorIndexAttempted = true;
            // A large/unusual DEX falls back to the original scanner. Keep both retained
            // and temporary index allocations bounded even in a heavily split APK.
            int methodLimit = Math.min(methodCount, 65536);
            int methodBytes = methodLimit * 3 * Integer.BYTES;
            int useLimit = Math.min(131072, (anchorBudget.remaining - methodBytes) / Long.BYTES);
            if (methodCount > methodLimit || useLimit < 256) return false;
            int[] entries = new int[methodLimit * 3];
            long[] uses = new long[Math.min(1024, useLimit)];
            // Only the runtime provider worker expects caller queries. Reserve space for
            // strings first. If the optional buffer overflows, keep normal lazy discovery.
            int callLimit = prepareCallers ? Math.min(262144,
                    (anchorBudget.remaining - methodBytes) / Long.BYTES - useLimit) : 0;
            long[] calls = callLimit >= 256 ? new long[Math.min(1024, callLimit)] : null;
            int callCount = 0;
            int entryCount = 0, useCount = 0;
            for (int i = 0; i < classCount; i++) {
                int offset = u32(classDefs + i * 32 + 24);
                if (offset == 0) continue;
                int[] cursor = {offset};
                int staticFields = leb(cursor), instanceFields = leb(cursor);
                int direct = leb(cursor), virtual = leb(cursor);
                for (int n = 0; n < staticFields + instanceFields; n++) {
                    leb(cursor);
                    leb(cursor);
                }
                for (int count : new int[] {direct, virtual}) {
                    int method = 0;
                    for (int n = 0; n < count; n++) {
                        method += leb(cursor);
                        int access = leb(cursor), code = leb(cursor);
                        if (code == 0) continue;
                        if (entryCount == methodLimit) return false;
                        int entry = entryCount * 3;
                        entries[entry] = method;
                        entries[entry + 1] = access;
                        entries[entry + 2] = code;
                        int units = u32(code + 12), base = code + 16;
                        for (int pc = 0; pc < units; ) {
                            int op = u16(base + pc * 2) & 255;
                            int span = width(base, pc);
                            if (span <= 0 || span > units - pc)
                                throw new IllegalArgumentException("Invalid DEX instruction span");
                            if (op == 0x1a || op == 0x1b) {
                                int id = op == 0x1a ? u16(base + pc * 2 + 2) : u32(base + pc * 2 + 2);
                                if (id >= stringCount)
                                    throw new IllegalArgumentException("Invalid DEX string operand");
                                if (useCount == useLimit) return false;
                                if (useCount == uses.length)
                                    uses = java.util.Arrays.copyOf(uses, Math.min(useLimit, uses.length * 2));
                                uses[useCount++] = (((long) id) << 32) | entryCount;
                            } else if (calls != null && (op >= 0x6e && op <= 0x72
                                    || op >= 0x74 && op <= 0x78)) {
                                if (callCount == callLimit) {
                                    calls = null;
                                } else {
                                    if (callCount == calls.length)
                                        calls = java.util.Arrays.copyOf(calls, Math.min(callLimit, callCount * 2));
                                    int id = u16(base + pc * 2 + 2);
                                    calls[callCount++] = (((long) id) << 32) | entryCount;
                                }
                            }
                            pc += span;
                        }
                        entryCount++;
                    }
                }
            }
            long[] sorted = orderedUses(uses, useCount);
            anchoredMethods = java.util.Arrays.copyOf(entries, entryCount * 3);
            stringUses = sorted;
            anchorBytes = useCount * Long.BYTES + anchoredMethods.length * Integer.BYTES;
            if (calls != null) {
                callUses = orderedUses(calls, callCount);
                callIndexAttempted = true;
                anchorBytes += callCount * Long.BYTES;
            }
            anchorBudget.remaining -= anchorBytes;
            return true;
        }

        void scan(
                int index,
                int access,
                int code,
                Map<Integer, String> ids,
                int singleAnchorId,
                String singleAnchorName,
                List<Body> found,
                boolean unanchored) {
            scan(index, access, code, ids, singleAnchorId, singleAnchorName, found, unanchored, false);
        }

        private void scan(int index, int access, int code, Map<Integer, String> ids,
                int singleAnchorId, String singleAnchorName, List<Body> found,
                boolean unanchored, boolean knownCandidate) {
            int units = u32(code + 12), base = code + 16;
            Map<String, Integer> anchors = Map.of();
            boolean collectInBody = knownCandidate || unanchored;
            if (!ids.isEmpty() && !collectInBody) {
                Map<String, Integer> matched = null;
                for (int pc = 0; pc < units; ) {
                    int op = u16(base + pc * 2) & 255;
                    if (op == 0x1a || op == 0x1b) {
                        int id = op == 0x1a ? u16(base + pc * 2 + 2) : u32(base + pc * 2 + 2);
                        String anchor =
                                singleAnchorId >= 0
                                        ? (id == singleAnchorId ? singleAnchorName : null)
                                        : ids.get(id);
                        if (anchor != null) {
                            if (matched == null) matched = new HashMap<>();
                            matched.putIfAbsent(anchor, pc);
                        }
                    }
                    int width = width(base, pc);
                    if (width <= 0 || width > units - pc)
                        throw new IllegalArgumentException("Invalid DEX instruction span");
                    pc += width;
                }
                if (matched == null && !unanchored) return;
                if (matched != null) anchors = Map.copyOf(matched);
            } else if (ids.isEmpty() && !unanchored) {
                return;
            }
            List<Read> reads = new ArrayList<>();
            List<Write> writes = new ArrayList<>();
            List<Call> calls = new ArrayList<>();
            Map<String, Integer> matched = null;
            for (int pc = 0; pc < units; ) {
                int op = u16(base + pc * 2) & 255;
                if (collectInBody && !ids.isEmpty() && (op == 0x1a || op == 0x1b)) {
                    int id = op == 0x1a ? u16(base + pc * 2 + 2) : u32(base + pc * 2 + 2);
                    String anchor = singleAnchorId >= 0
                            ? (id == singleAnchorId ? singleAnchorName : null) : ids.get(id);
                    if (anchor != null) {
                        if (matched == null) matched = new HashMap<>();
                        matched.putIfAbsent(anchor, pc);
                    }
                }
                if (op >= 0x6e && op <= 0x72 || op >= 0x74 && op <= 0x78)
                    calls.add(call(u16(base + pc * 2 + 2), pc, op == 0x71 || op == 0x77));
                if (op >= 0x52 && op <= 0x58)
                    reads.add(new Read(pc, fieldMember(u16(base + pc * 2 + 2))));
                else if (op >= 0x59 && op <= 0x5f)
                    writes.add(new Write(pc, fieldMember(u16(base + pc * 2 + 2))));
                int width = width(base, pc);
                if (width <= 0 || width > units - pc)
                    throw new IllegalArgumentException("Invalid DEX instruction span");
                pc += width;
            }
            if (collectInBody) {
                if (matched == null && !unanchored) return;
                if (matched != null) anchors = Map.copyOf(matched);
            }
            int method = methods + index * 8, proto = protos + u16(method + 2) * 12;
            List<String> parameters = new ArrayList<>();
            int args = u32(proto + 8);
            if (args != 0)
                for (int p = 0, size = u32(args); p < size; p++)
                    parameters.add(type(u16(args + 4 + p * 2)));
            found.add(
                    new Body(
                            type(u16(method)),
                            text(u32(method + 4)),
                            List.copyOf(parameters),
                            type(u32(proto + 4)),
                            access,
                            anchors,
                            List.copyOf(reads),
                            List.copyOf(writes),
                            List.copyOf(calls)));
        }

        private Member fieldMember(int index) {
            if (fieldMetadata != null) {
                Member cached = fieldMetadata.get(index);
                if (cached != null) return cached;
            }
            int field = fields + index * 8;
            Member value = new Member(type(u16(field)), text(u32(field + 4)), type(u16(field + 2)));
            int cost = 256 + 2 * (value.owner().length() + value.name().length() + value.type().length());
            if (indexed && metadataBudget != null && cost <= metadataBudget.remaining) {
                if (fieldMetadata == null) fieldMetadata = new HashMap<>();
                fieldMetadata.put(index, value);
                metadataBytes += cost; metadataBudget.remaining -= cost;
            }
            return value;
        }

        Call call(int index, int pc, boolean isStatic) {
            if (callMetadata != null) {
                Call cached = callMetadata.get(index);
                if (cached != null) return new Call(pc, cached.owner(), cached.name(),
                        cached.parameters(), cached.result(), isStatic);
            }
            int method = methods + index * 8, proto = protos + u16(method + 2) * 12;
            List<String> parameters = new ArrayList<>();
            int args = u32(proto + 8);
            if (args != 0)
                for (int p = 0, size = u32(args); p < size; p++)
                    parameters.add(type(u16(args + 4 + p * 2)));
            Call value = new Call(
                    pc,
                    type(u16(method)),
                    text(u32(method + 4)),
                    List.copyOf(parameters),
                    type(u32(proto + 4)),
                    isStatic);
            long cost = 384L + 2L * (value.owner().length() + value.name().length() + value.result().length());
            for (String parameter : value.parameters()) cost += 32 + 2 * parameter.length();
            if (indexed && metadataBudget != null && cost <= metadataBudget.remaining) {
                if (callMetadata == null) callMetadata = new HashMap<>();
                callMetadata.put(index, new Call(0, value.owner(), value.name(),
                        value.parameters(), value.result(), false));
                metadataBytes += (int) cost; metadataBudget.remaining -= (int) cost;
            }
            return value;
        }

        int width(int base, int pc) {
            int word = u16(base + pc * 2), op = word & 255;
            if (op == 0 && word != 0) {
                int size = u16(base + pc * 2 + 2);
                return switch (word >>> 8) {
                    case 1 -> Math.addExact(4, Math.multiplyExact(size, 2));
                    case 2 -> Math.addExact(2, Math.multiplyExact(size, 4));
                    case 3 -> Math.toIntExact(4 + ((long) size * u32(base + pc * 2 + 4) + 1) / 2);
                    default -> throw new IllegalArgumentException("Unknown DEX payload");
                };
            }
            int w = OPCODE_WIDTH[op];
            if (w < 0) throw new IllegalArgumentException("Unsupported DEX opcode");
            return w;
        }
    }

    static String descriptor(Class<?> type) {
        if (type == void.class) return "V";
        if (type == int.class) return "I";
        if (type == boolean.class) return "Z";
        if (type == long.class) return "J";
        if (type == float.class) return "F";
        if (type == double.class) return "D";
        if (type == byte.class) return "B";
        if (type == short.class) return "S";
        if (type == char.class) return "C";
        return type.isArray()
                ? type.getName().replace('.', '/')
                : "L" + type.getName().replace('.', '/') + ";";
    }

    private static Class<?> load(String descriptor, ClassLoader loader)
            throws ClassNotFoundException {
        return switch (descriptor) {
            case "V" -> void.class;
            case "I" -> int.class;
            case "Z" -> boolean.class;
            case "J" -> long.class;
            case "F" -> float.class;
            case "D" -> double.class;
            case "B" -> byte.class;
            case "S" -> short.class;
            case "C" -> char.class;
            default ->
                    Class.forName(
                            descriptor.startsWith("[")
                                    ? descriptor.replace('/', '.')
                                    : descriptor
                                            .substring(1, descriptor.length() - 1)
                                            .replace('/', '.'),
                            false,
                            loader);
        };
    }
}
