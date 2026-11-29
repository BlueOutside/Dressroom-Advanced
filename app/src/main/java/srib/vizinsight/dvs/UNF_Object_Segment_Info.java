package srib.vizinsight.dvs;

import android.graphics.Bitmap;

/** JNI result object returned by {@code Java_srib_vizinsight_dvs_DVS_getSegmentInfoJni}. */
public final class UNF_Object_Segment_Info {
    public int errorCode;
    public int mSalientNum;
    public Bitmap mSingleBitmap;
    public UNF_Object_RoI_Info mSingleRect;
    public Bitmap[] mObjectsBitmap;
    public UNF_Object_RoI_Info[] mObjectsRect;
    public String solutionInfo;

    public UNF_Object_Segment_Info() {}
}
