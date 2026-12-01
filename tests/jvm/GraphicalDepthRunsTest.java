package dev.denver.dressroomadvanced;

import java.util.Arrays;
import java.util.Random;

public final class GraphicalDepthRunsTest {
    public static void main(String[] args) {
        GraphicalDepthRuns runs=new GraphicalDepthRuns();
        byte[] solid=new byte[120*300];Arrays.fill(solid,(byte)255);
        int rectangles=runs.trace(solid,120,0,0,120,300,(l,t,r,b)->{
            if(l!=0||t!=0||r!=120||b!=300) throw new AssertionError("Solid rectangle shifted");
        });
        if(rectangles!=1) throw new AssertionError("Solid foreground still emits per-row Region operations");
        Random random=new Random(128);
        for(int trial=0;trial<100;trial++) {
            int width=1+random.nextInt(35),height=1+random.nextInt(28);
            byte[] alpha=new byte[width*height];random.nextBytes(alpha);
            int left=random.nextInt(width),top=random.nextInt(height);
            int right=left+1+random.nextInt(width-left),bottom=top+1+random.nextInt(height-top);
            boolean[] reconstructed=new boolean[alpha.length];
            runs.trace(alpha,width,left,top,right,bottom,(l,t,r,b)->{
                if(l<left||r>right||t<top||b>bottom||l>=r||t>=b) throw new AssertionError("Run escaped tile");
                for(int y=t;y<b;y++)for(int x=l;x<r;x++) {
                    int p=y*width+x;
                    if(reconstructed[p])throw new AssertionError("Runs overlap");
                    reconstructed[p]=true;
                }
            });
            for(int y=0;y<height;y++)for(int x=0;x<width;x++) {
                boolean expected=x>=left&&x<right&&y>=top&&y<bottom&&(alpha[y*width+x]&255)>=128;
                if(expected!=reconstructed[y*width+x])throw new AssertionError("Run merge altered coverage");
            }
        }
        if(runs.trace(new byte[8],4,0,0,4,2,(l,t,r,b)->{throw new AssertionError("Empty coverage emitted");})!=0)
            throw new AssertionError("Empty coverage");
        for(int trial=0;trial<100;trial++) {
            int width=1+random.nextInt(35),height=1+random.nextInt(28),uniform=trial%3==0?83:255;
            byte[] alpha=new byte[width*height],rgba=new byte[width*height*4];
            boolean[] restored=new boolean[alpha.length];
            int expectedOr=0,expectedAnd=255,left=width,top=height,right=0,bottom=0;
            for(int y=0;y<height;y++)for(int x=0;x<width;x++) {
                int value=random.nextBoolean()?(trial%3==1?random.nextInt(255)+1:uniform):0;
                alpha[y*width+x]=(byte)value;rgba[((height-1-y)*width+x)*4+3]=(byte)value;
                if(value!=0) {expectedOr|=value;expectedAnd&=value;left=Math.min(left,x);top=Math.min(top,y);right=Math.max(right,x+1);bottom=Math.max(bottom,y+1);}
            }
            var result=runs.rgba(rgba,width,height,(l,t,r,b)->{
                for(int y=t;y<b;y++)for(int x=l;x<r;x++) {
                    if(restored[y*width+x])throw new AssertionError("RGBA runs overlap");
                    restored[y*width+x]=true;
                }
            });
            for(int i=0;i<alpha.length;i++)if(restored[i]!=(alpha[i]!=0))throw new AssertionError("RGBA flip/hole coverage changed");
            if(right==0) {if(result.alpha()!=0||result.right()!=0)throw new AssertionError("Empty RGBA frame");}
            else if(result.left()!=left||result.top()!=top||result.right()!=right||result.bottom()!=bottom
                    ||result.alpha()!=(expectedOr==expectedAnd?expectedOr:-1))throw new AssertionError("RGBA bounds/opacity changed");
        }
        System.out.println("Graphical depth runs: solid coalescing and 100 lossless random masks pass");
    }
}
