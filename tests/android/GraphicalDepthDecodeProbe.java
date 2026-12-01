package dev.denver.dressroomadvanced;

import android.content.Context;
import java.lang.reflect.*;
import java.nio.*;
import java.util.Arrays;
import java.util.Map;

/** Isolated production decoder timing. Synthetic moving mattes; no wallpaper/settings writes. */
public final class GraphicalDepthDecodeProbe {
    public static void run(Context context) throws Exception {
        Class<?> readerType=Class.forName("dev.denver.dressroomadvanced.GraphicalDepthClient$Reader");
        Class<?> keyType=Class.forName("dev.denver.dressroomadvanced.GraphicalDepthClient$Key");
        Class<?> requestType=Class.forName("dev.denver.dressroomadvanced.GraphicalDepthClient$Request");
        var rc=readerType.getDeclaredConstructor();rc.setAccessible(true);
        var kc=keyType.getDeclaredConstructor(String.class,boolean.class,int.class,int.class,int.class);kc.setAccessible(true);
        var qc=requestType.getDeclaredConstructor(keyType,Context.class);qc.setAccessible(true);
        Object key=kc.newInstance("com.samsung.android.wallpaper.content.basketball85",true,2,-1,0);
        Object request=qc.newInstance(key,context);
        Method read=GraphicalDepthClient.class.getDeclaredMethod("read",readerType,requestType);read.setAccessible(true);
        Field dataField=readerType.getDeclaredField("data"),queryField=readerType.getDeclaredField("queryAt");
        dataField.setAccessible(true);queryField.setAccessible(true);
        for(int[] size:new int[][]{{320,480},{720,1280},{1152,2496}}) {
            int width=size[0],height=size[1],tileWidth=width-2;
            ByteBuffer data=ByteBuffer.allocateDirect(GraphicalDepthPacket.bytes(width,height)).order(ByteOrder.nativeOrder());
            GraphicalDepthPacket.initialize(data,width,height);
            for(int y=0;y<height;y++)for(int x=0;x<tileWidth;x++) {
                double dx=(x-tileWidth*.5)/(tileWidth*.45),dy=(y-height*.5)/(height*.45);
                data.put(GraphicalDepthPacket.HEADER+(y*tileWidth+x)*4+3,(byte)(dx*dx+dy*dy<=1?255:0));
            }
            Object reader=rc.newInstance();dataField.set(reader,data);queryField.setLong(reader,Long.MAX_VALUE);
            long[] times=new long[12];
            for(int i=0;i<times.length+3;i++) {
                int sequence=GraphicalDepthPacket.begin(data);
                GraphicalDepthPacket.finish(data,sequence,width,height,i%2,0,tileWidth,height);
                long start=System.nanoTime();
                VideoDepthTrack.DecodedFrame frame=(VideoDepthTrack.DecodedFrame)read.invoke(null,reader,request);
                long elapsed=System.nanoTime()-start;
                if(frame==null||!frame.drawable())throw new AssertionError("Moving decoder returned no matte");
                if(i>=3) times[i-3]=elapsed;
            }
            Arrays.sort(times);
            System.out.println("Graphical decode "+width+"x"+height+" medianUs="+times[6]/1000+" maxUs="+times[11]/1000);
            dataField.set(reader,null);
        }
        handoff(context,readerType,keyType,requestType,rc,key,request,dataField,queryField);
    }
    private static void handoff(Context context,Class<?> readerType,Class<?> keyType,Class<?> requestType,
            Constructor<?> rc,Object key,Object request,Field dataField,Field queryField) throws Exception {
        Class<?> scanType=Class.forName("dev.denver.dressroomadvanced.GraphicalDepthClient$Scan");
        Class<?> workType=Class.forName("dev.denver.dressroomadvanced.GraphicalDepthClient$Work");
        var wc=workType.getDeclaredConstructor(java.util.List.class,scanType,int.class);wc.setAccessible(true);
        Field workField=GraphicalDepthClient.class.getDeclaredField("work"),readersField=GraphicalDepthClient.class.getDeclaredField("readers"),
                readyField=GraphicalDepthClient.class.getDeclaredField("ready"),pollingField=GraphicalDepthClient.class.getDeclaredField("polling"),
                workerField=GraphicalDepthClient.class.getDeclaredField("worker");
        for(Field f:new Field[]{workField,readersField,readyField,pollingField,workerField})f.setAccessible(true);
        var executor=(java.util.concurrent.ScheduledExecutorService)workerField.get(null);
        var polling=(java.util.concurrent.atomic.AtomicBoolean)pollingField.get(null);
        var ready=(java.util.concurrent.atomic.AtomicReference<?>)readyField.get(null);
        Map readers=(Map)readersField.get(null);
        Method start=GraphicalDepthClient.class.getDeclaredMethod("startPolling");start.setAccessible(true);
        Object reader=rc.newInstance();
        android.os.SharedMemory memory=android.os.SharedMemory.create("graphical-handoff-test",GraphicalDepthPacket.bytes(64,64));
        ByteBuffer data=memory.mapReadWrite().order(ByteOrder.nativeOrder());
        GraphicalDepthPacket.initialize(data,64,64);
        for(int i=0;i<16*16;i++)data.put(GraphicalDepthPacket.HEADER+i*4+3,(byte)255);
        Field memoryField=readerType.getDeclaredField("memory");memoryField.setAccessible(true);memoryField.set(reader,memory);
        dataField.set(reader,data);queryField.setLong(reader,Long.MAX_VALUE);
        int lastWritten=0,lastLeft=0;
        try {
            executor.submit(()->readers.put(key,reader)).get();
            workField.set(null,wc.newInstance(java.util.List.of(request),null,2));start.invoke(null);
            // Deliberately do not run the main tick or drain its single ready slot.
            // The producer and decoder must still advance independently of display cadence.
            for(int i=0;i<60;i++) {
                int sequence=GraphicalDepthPacket.begin(data);
                if(sequence!=0){lastLeft=i%32;lastWritten=sequence;GraphicalDepthPacket.finish(data,sequence,64,64,lastLeft,0,16,16);}
                Thread.sleep(8);
            }
            Field last=readerType.getDeclaredField("lastSequence");last.setAccessible(true);
            long until=System.nanoTime()+1_000_000_000L;
            while(executor.submit(()->last.getInt(reader)).get()!=lastWritten && System.nanoTime()<until)Thread.sleep(2);
            Object delivery=ready.getAndSet(null);
            if(delivery==null)throw new AssertionError("Decoder waited for display tick");
            var frames=delivery.getClass().getDeclaredMethod("frames");frames.setAccessible(true);
            VideoDepthTrack.DecodedFrame frame=(VideoDepthTrack.DecodedFrame)((Map)frames.invoke(delivery)).get(key);
            if(frame==null||frame.bounds().left!=lastLeft)throw new AssertionError("Display slot contains an old queued pose");
        } finally {
            workField.set(null,wc.newInstance(java.util.List.of(),null,250));
            long until=System.nanoTime()+1_000_000_000L;
            while(polling.get()&&System.nanoTime()<until)Thread.sleep(2);
            if(polling.get()||!readers.isEmpty())throw new AssertionError("Inactive sampler did not release its channel");
        }
        System.out.println("Graphical ready-slot handoff advances without display ticks; latest pose and idle cleanup pass");
    }
}
