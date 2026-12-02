package dev.denver.dressroomadvanced;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.Arrays;
import java.util.function.BooleanSupplier;

/** Completed preparations only. Cache failure must never prevent ordinary detection. */
final class VideoDepthCache {
    private static final int MAGIC = 0x56444331, HEADER = 40;
    private final File directory;
    private final long budget;

    VideoDepthCache(File directory) { this(directory, 3L * VideoDepthTimeline.MAX_BYTES); }
    VideoDepthCache(File directory, long budget) { this.directory = directory; this.budget = budget; }

    static void check(BooleanSupplier cancelled) throws InterruptedException {
        if (cancelled.getAsBoolean()) throw new InterruptedException("Video depth cancelled");
    }

    static String key(String path, int width, int height, String backend, BooleanSupplier cancelled)
            throws IOException, InterruptedException {
        MessageDigest hash = sha();
        // Bump this revision whenever detection/refinement/coordinate semantics change.
        hash.update(("video-depth-quality-1\n" + width + "x" + height + "\n" + backend + "\n")
                .getBytes(StandardCharsets.UTF_8));
        try (InputStream input = new FileInputStream(path)) {
            byte[] buffer = new byte[64 * 1024];
            for (int count; (count = input.read(buffer)) != -1;) {
                check(cancelled); hash.update(buffer, 0, count);
            }
        }
        check(cancelled);
        return java.util.HexFormat.of().formatHex(hash.digest());
    }

    byte[] read(String key, BooleanSupplier cancelled) throws IOException, InterruptedException {
        check(cancelled);
        File file = file(key);
        if (!file.isFile()) return null;
        if (file.length() < HEADER || file.length() > HEADER + VideoDepthTimeline.MAX_BYTES) {
            file.delete(); return null;
        }
        byte[] bytes;
        try { bytes = readPayload(file, cancelled); }
        catch (EOFException truncated) { bytes = null; }
        // Close before deleting: Windows does not permit deleting an open cache entry.
        if (bytes == null) file.delete();
        else file.setLastModified(System.currentTimeMillis());
        return bytes;
    }

    private static byte[] readPayload(File file, BooleanSupplier cancelled) throws IOException, InterruptedException {
        try (DataInputStream input = new DataInputStream(new FileInputStream(file))) {
            if (input.readInt() != MAGIC) return null;
            int length = input.readInt();
            if (length < 24 || length > VideoDepthTimeline.MAX_BYTES || file.length() != HEADER + length) {
                return null;
            }
            byte[] checksum = input.readNBytes(32), bytes = new byte[length];
            for (int offset = 0; offset < length;) {
                check(cancelled);
                int count = input.read(bytes, offset, Math.min(64 * 1024, length - offset));
                if (count < 0) return null;
                offset += count;
            }
            check(cancelled);
            if (!MessageDigest.isEqual(checksum, sha().digest(bytes)) || VideoDepthTimeline.decode(bytes) == null) {
                return null;
            }
            return bytes;
        }
    }

    void put(String key, byte[] bytes, BooleanSupplier cancelled) throws IOException, InterruptedException {
        check(cancelled);
        if (bytes == null || bytes.length + HEADER > budget || VideoDepthTimeline.decode(bytes) == null) return;
        if (!directory.isDirectory() && !directory.mkdirs()) return;
        File destination = file(key), pending = File.createTempFile("preparing-", ".tmp", directory);
        try {
            try (DataOutputStream output = new DataOutputStream(new FileOutputStream(pending))) {
                output.writeInt(MAGIC); output.writeInt(bytes.length); output.write(sha().digest(bytes));
                for (int offset = 0; offset < bytes.length;) {
                    check(cancelled);
                    int count = Math.min(64 * 1024, bytes.length - offset);
                    output.write(bytes, offset, count); offset += count;
                }
            }
            check(cancelled);
            Files.move(pending.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            prune();
        } finally { pending.delete(); }
    }

    private File file(String key) {
        if (key == null || !key.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Invalid video cache key");
        return new File(directory, key + ".dra");
    }

    private void prune() {
        File[] files = directory.listFiles(file -> file.getName().matches("[0-9a-f]{64}\\.dra"));
        if (files == null) return;
        Arrays.sort(files, java.util.Comparator.comparingLong(File::lastModified).reversed());
        long used = 0;
        for (int i = 0; i < files.length; i++) {
            used += files[i].length();
            if (used > budget || i >= 4) files[i].delete();
        }
    }

    private static MessageDigest sha() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
}
