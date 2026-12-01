package dev.denver.dressroomadvanced;

/** Lossless scanline coalescing: identical neighboring rows need one native Region operation. */
final class GraphicalDepthRuns {
    interface Sink { void rect(int left,int top,int right,int bottom); }
    private int[] previous=new int[0],current=new int[0];
    record Coverage(int left,int top,int right,int bottom,int alpha) {}
    /** One pass over bottom-up GPU bytes: no full alpha-plane copy or per-pixel min/max calls. */
    Coverage rgba(byte[] pixels,int width,int height,Sink sink) {
        if(previous.length<width+1) {previous=new int[width+1];current=new int[width+1];}
        int previousCount=0,startY=0,left=width,top=height,right=0,bottom=0,alphaOr=0,alphaAnd=255;
        for(int y=0;y<=height;y++) {
            int count=0;
            if(y<height) {
                int row=(height-1-y)*width*4+3,x=0;
                while(x<width) {
                    while(x<width && pixels[row+x*4]==0) x++;
                    int start=x;
                    while(x<width) {
                        int value=pixels[row+x*4]&255;
                        if(value==0) break;
                        alphaOr|=value;alphaAnd&=value;x++;
                    }
                    if(start<x) {current[count++]=start;current[count++]=x;}
                }
                if(count>0) {
                    if(current[0]<left)left=current[0];if(current[count-1]>right)right=current[count-1];
                    if(y<top)top=y;bottom=y+1;
                }
            }
            boolean same=count==previousCount;
            for(int i=0;same&&i<count;i++)same=current[i]==previous[i];
            if(same)continue;
            for(int i=0;i<previousCount;i+=2)sink.rect(previous[i],startY,previous[i+1],y);
            int[] swap=previous;previous=current;current=swap;previousCount=count;startY=y;
        }
        return right==0?new Coverage(0,0,0,0,0):new Coverage(left,top,right,bottom,alphaOr==alphaAnd?alphaOr:-1);
    }
    int trace(byte[] alpha,int stride,int left,int top,int right,int bottom,Sink sink) {
        return trace(alpha,stride,left,top,right,bottom,128,sink);
    }
    int trace(byte[] alpha,int stride,int left,int top,int right,int bottom,int threshold,Sink sink) {
        int capacity=right-left+1;
        if(previous.length<capacity) { previous=new int[capacity];current=new int[capacity]; }
        int previousCount=0,startY=top,rectangles=0;
        for(int y=top;y<=bottom;y++) {
            int count=0,start=-1;
            if(y<bottom) for(int x=left;x<=right;x++) {
                boolean inside=x<right && (alpha[y*stride+x]&255)>=threshold;
                if(inside && start<0) start=x;
                if(!inside && start>=0) { current[count++]=start;current[count++]=x;start=-1; }
            }
            boolean same=count==previousCount;
            for(int i=0;same&&i<count;i++) same=current[i]==previous[i];
            if(same) continue;
            for(int i=0;i<previousCount;i+=2) { sink.rect(previous[i],startY,previous[i+1],y);rectangles++; }
            int[] swap=previous;previous=current;current=swap;previousCount=count;startY=y;
        }
        return rectangles;
    }
}
