package dev.denver.dressroomadvanced;

/** Height transport is a renderer ABI; the provider's package and device OS are separate. */
enum ClockAbi {
    NATIVE_HEIGHTS("8.0 native heights", true, true, 0),
    LIST_HEIGHTS("8.5 list heights", true, false, 0),
    FONT_HEIGHTS("9.x font heights", false, false, 2);

    final String label;
    final boolean legacy, early;
    final int heightsArgument;

    ClockAbi(String label, boolean legacy, boolean early, int heightsArgument) {
        this.label=label;this.legacy=legacy;this.early=early;this.heightsArgument=heightsArgument;
    }

    static ClockAbi normalized(int parameterCount) throws NoSuchMethodException {
        if(parameterCount==1)return LIST_HEIGHTS;
        if(parameterCount==3 || parameterCount==4)return FONT_HEIGHTS;
        throw new NoSuchMethodException("Unsupported height-normalizer arity: "+parameterCount);
    }
}
