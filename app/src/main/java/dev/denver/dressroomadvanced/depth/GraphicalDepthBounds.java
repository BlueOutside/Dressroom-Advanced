package dev.denver.dressroomadvanced;

/** Conservative projected bounds, in GL's bottom-left coordinates. No mask resolution is lost. */
final class GraphicalDepthBounds {
    record Box(int left, int bottom, int right, int top) {
        int width() { return Math.max(0, right - left); }
        int height() { return Math.max(0, top - bottom); }
        boolean empty() { return width() == 0 || height() == 0; }
        Box union(Box other) {
            if (empty()) return other;
            if (other.empty()) return this;
            return new Box(Math.min(left,other.left),Math.min(bottom,other.bottom),Math.max(right,other.right),Math.max(top,other.top));
        }
    }
    static Box full(int width, int height) { return new Box(0,0,width,height); }
    static Box project(float[] projection, float[] world, float cx, float cy, float cz,
            float hx, float hy, float hz, int width, int height) {
        if (hx < 0 || hy < 0 || hz < 0) return full(width,height);
        double minX=Double.POSITIVE_INFINITY,minY=minX,maxX=Double.NEGATIVE_INFINITY,maxY=maxX;
        for(int i=0;i<8;i++) {
            double x=cx+((i&1)==0?-hx:hx),y=cy+((i&2)==0?-hy:hy),z=cz+((i&4)==0?-hz:hz);
            double wx=world[0]*x+world[4]*y+world[8]*z+world[12], wy=world[1]*x+world[5]*y+world[9]*z+world[13],
                    wz=world[2]*x+world[6]*y+world[10]*z+world[14], ww=world[3]*x+world[7]*y+world[11]*z+world[15];
            double px=projection[0]*wx+projection[4]*wy+projection[8]*wz+projection[12]*ww,
                    py=projection[1]*wx+projection[5]*wy+projection[9]*wz+projection[13]*ww,
                    pz=projection[2]*wx+projection[6]*wy+projection[10]*wz+projection[14]*ww,
                    pw=projection[3]*wx+projection[7]*wy+projection[11]*wz+projection[15]*ww;
            // A near-plane intersection needs clipped edges; retaining the full viewport is safe.
            if(pw<=1e-6 || pz < -pw || !Double.isFinite(px+py+pz+pw)) return full(width,height);
            double sx=(px/pw*.5+.5)*width,sy=(py/pw*.5+.5)*height;
            minX=Math.min(minX,sx);minY=Math.min(minY,sy);maxX=Math.max(maxX,sx);maxY=Math.max(maxY,sy);
        }
        int left=(int)Math.max(0,Math.min(width,Math.floor(minX)-2)),bottom=(int)Math.max(0,Math.min(height,Math.floor(minY)-2)),
                right=(int)Math.max(0,Math.min(width,Math.ceil(maxX)+2)),top=(int)Math.max(0,Math.min(height,Math.ceil(maxY)+2));
        return new Box(left,bottom,right,top);
    }
}
