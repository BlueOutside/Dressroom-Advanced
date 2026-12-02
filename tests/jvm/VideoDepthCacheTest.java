package dev.denver.dressroomadvanced;

import java.io.*;
import java.nio.file.*;
import java.util.*;

public final class VideoDepthCacheTest {
    private static int checks;
    private static void check(boolean value, String message) {
        checks++; if (!value) throw new AssertionError(message);
    }
    public static void main(String[] args) throws Exception {
        Path root=Files.createTempDirectory("video-depth-cache-test");
        try {
            Path video=root.resolve("video"), copy=root.resolve("copy");
            Files.write(video,new byte[]{1,2,3,4});Files.copy(video,copy);
            String key=VideoDepthCache.key(video.toString(),100,200,"backend1",()->false);
            check(key.equals(VideoDepthCache.key(copy.toString(),100,200,"backend1",()->false)),"Identical copied video missed reuse");
            check(!key.equals(VideoDepthCache.key(video.toString(),200,100,"backend1",()->false)),"Different detail viewport reused cache");
            check(!key.equals(VideoDepthCache.key(video.toString(),100,200,"backend2",()->false)),"Different backend reused cache");
            long modified=video.toFile().lastModified();Files.write(video,new byte[]{4,3,2,1});video.toFile().setLastModified(modified);
            check(!key.equals(VideoDepthCache.key(video.toString(),100,200,"backend1",()->false)),"Same-size/timestamp content replacement reused cache");
            var frame=VideoDepthTimeline.compress(0,0,0,2,2,new byte[]{0,1,127,(byte)255});
            byte[] track=new VideoDepthTimeline(2,2,100,List.of(frame)).encode();
            File dir=root.resolve("cache").toFile();VideoDepthCache cache=new VideoDepthCache(dir,2L*(track.length+40));
            cache.put(key,track,()->false);
            check(Arrays.equals(track,cache.read(key,()->false)),"Prepared track changed on disk");
            cache.put(key,track,()->false);
            File stored=new File(dir,key+".dra");byte[] corrupt=Files.readAllBytes(stored.toPath());corrupt[corrupt.length-1]^=1;
            Files.write(stored.toPath(),corrupt);
            check(cache.read(key,()->false)==null&&!stored.exists(),"Corrupt cached mask was reused");
            try { cache.put(key,track,()->true);throw new AssertionError("Cancelled cache write completed"); }
            catch(InterruptedException expected){ checks++; }
            int[] polls={0};
            try { cache.put(key,track,()->++polls[0]>1);throw new AssertionError("Mid-write cancellation completed"); }
            catch(InterruptedException expected){ checks++; }
            check(dir.listFiles((d,n)->n.endsWith(".tmp")).length==0,"Cancellation leaked temporary preparation");
            for(int i=1;i<=5;i++) cache.put(String.format("%064x",i),track,()->false);
            check(Arrays.stream(dir.listFiles()).mapToLong(File::length).sum()<=2L*(track.length+40),"Completed cache exceeded byte budget");
            check(dir.listFiles().length<=4,"Completed cache exceeded entry budget");
            try { cache.read("../outside",()->false);throw new AssertionError("Accepted invalid cache path"); }
            catch(IllegalArgumentException expected){ checks++; }
            byte[] padded={0,1,127,(byte)255,42,42,42};
            check(Arrays.equals(VideoDepthTimeline.inflate(VideoDepthTimeline.compress(0,0,0,2,2,padded,4)),new byte[]{0,1,127,(byte)255}),"Packing included stale workspace tail");
            check(VideoDepthTimeline.inflate(frame)[2]==127,"Soft alpha changed");
            System.out.println("Video preparation cache: "+checks+" checks passed");
        } finally {
            try(var paths=Files.walk(root)) {for(Path path:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);}
        }
    }
}
