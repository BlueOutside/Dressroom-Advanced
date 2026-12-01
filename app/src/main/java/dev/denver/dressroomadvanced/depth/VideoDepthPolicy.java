package dev.denver.dressroomadvanced;

import java.io.File;
import java.io.IOException;

/** Samsung's lockscreen limit applies to the actual input file, not just a trim selection. */
final class VideoDepthPolicy {
    static final long MAX_DURATION_US = 15_000_000L;
    static final class TrimRequired extends IOException {
        TrimRequired() { super("Trim the video to 15 seconds or less before preparing depth."); }
    }
    static final class InputNotReady extends IOException {
        InputNotReady() { super("Waiting for Samsung to finish preparing a readable video..."); }
    }
    static void requireDuration(long durationUs) throws IOException {
        if (durationUs <= 0) throw new InputNotReady();
        if (durationUs > MAX_DURATION_US) throw new TrimRequired();
    }
    static String fileStamp(String path) {
        File file = new File(path);
        return path + "\n" + file.length() + "\n" + file.lastModified();
    }
    static String requestKey(String sourceKey, String path) {
        return "video:" + sourceKey + ":" + fileStamp(path);
    }
}
