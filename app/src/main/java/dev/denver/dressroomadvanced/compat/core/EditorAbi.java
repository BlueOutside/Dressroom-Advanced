package dev.denver.dressroomadvanced;

/** The loaded APK's contract, independent of the phone's One UI version. */
enum EditorAbi {
    EARLY("8.0 panel", true, "binding_8", "binding_7", "binding_4"),
    LEGACY("8.5 panel", true, "binding_8", "binding_7", "binding_4"),
    MODERN("9.0 panel", false, "binding_10", "binding_9", "binding_5"),
    REVISED("9.5 panel", false, "binding_13", "binding_12", "binding_6");

    final String label;
    final boolean legacy;
    private final String labelTag, toggleTag, sliderTag;

    EditorAbi(String label, boolean legacy, String labelTag, String toggleTag, String sliderTag) {
        this.label=label;this.legacy=legacy;
        this.labelTag=labelTag;this.toggleTag=toggleTag;this.sliderTag=sliderTag;
    }

    static EditorAbi select(boolean earlyTabs,boolean standardController,boolean frameController,boolean modernHelper)
            throws NoSuchMethodException {
        if(standardController)return earlyTabs?EARLY:modernHelper?MODERN:LEGACY;
        if(frameController && !earlyTabs)return REVISED;
        throw new NoSuchMethodException("Unrecognized editor controller/tab contract");
    }

    String rowTag(EditorBinding.Row row) {
        return switch(row) {
            case TABS -> "binding_1";
            case LABEL -> labelTag;
            case TOGGLE -> toggleTag;
            case SLIDER -> sliderTag;
        };
    }
}
