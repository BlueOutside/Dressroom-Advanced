package srib.vizinsight.dvs;

/** JNI data object populated by {@code libdvs.camera.samsung.so}. */
public final class UNF_Object_RoI_Info {
    public float x1;
    public float y1;
    public float x2;
    public float y2;
    public float score;
    public int label;

    public UNF_Object_RoI_Info() {}

    public UNF_Object_RoI_Info(float x1, float y1, float x2, float y2, float score, int label) {
        this.x1 = x1;
        this.y1 = y1;
        this.x2 = x2;
        this.y2 = y2;
        this.score = score;
        this.label = label;
    }
}
