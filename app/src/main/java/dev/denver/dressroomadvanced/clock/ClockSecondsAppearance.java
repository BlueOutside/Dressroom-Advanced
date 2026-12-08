package dev.denver.dressroomadvanced;

import android.content.res.ColorStateList;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Build;
import android.util.TypedValue;
import android.view.View;
import android.widget.TextView;

import java.util.Objects;

/** Mirrors native glyph appearance without owning seconds timing, layout or animations. */
final class ClockSecondsAppearance {
    private final ClockSecondsBinding binding;
    private final View clock;
    private final TextView colonView;
    private final TextView sec10View;
    private final TextView sec1View;

    private record FontSignature(
            Typeface typeface,
            Object fixedTypeface,
            int fixedFontType,
            float textSize,
            String axes,
            boolean variableClockFont) {}

    private FontSignature lastDigitSig;
    private FontSignature lastColonSig;
    private ColorStateList lastRefColors;
    private boolean lastRefPathMode;
    private int lastRefPathColor;
    private Shader lastRefShader;
    private boolean lastContrastOverride;
    private boolean colorsInitialized;
    private float lastShadowRadius = Float.NaN;
    private float lastShadowDx;
    private float lastShadowDy;
    private int lastShadowColor;
    private boolean lastShadowContrast;

    ClockSecondsAppearance(ClockSecondsBinding binding, View clock,
            TextView colonView, TextView sec10View, TextView sec1View) {
        this.binding = binding;
        this.clock = clock;
        this.colonView = colonView;
        this.sec10View = sec10View;
        this.sec1View = sec1View;
    }

    void invalidateColors() {
        colorsInitialized = false;
    }

    void invalidateReference() {
        colorsInitialized = false;
        lastShadowRadius = Float.NaN;
    }

    void rememberFonts(TextView digit, TextView colon) {
        lastDigitSig = readFontSig(digit);
        lastColonSig = readFontSig(colon);
    }

    boolean fontChanged(ClockSecondsTarget target) {
        TextView ref = target.refDigit();
        if (ref == null) return false;
        TextView colonRef = target.refColon() != null ? target.refColon() : ref;
        return !readFontSig(ref).equals(lastDigitSig)
                || !readFontSig(colonRef).equals(lastColonSig);
    }

    private FontSignature readFontSig(TextView tv) {
        return new FontSignature(
                tv.getTypeface(),
                readFixedTypeface(tv),
                readFixedFontType(tv),
                tv.getTextSize(),
                readRefAxes(tv),
                readVariableClockFont(tv));
    }

    private boolean readVariableClockFont(TextView tv) {
        try {
            if (binding.isVariableClockFont != null
                    && binding.isVariableClockFont.getDeclaringClass().isInstance(tv)) {
                return binding.isVariableClockFont.getBoolean(tv);
            }
        } catch (IllegalAccessException | RuntimeException ignored) {
        }
        return false;
    }

    private void writeVariableClockFont(TextView tv, boolean enabled) {
        try {
            if (binding.setVariableClockFont != null
                    && binding.setVariableClockFont.getDeclaringClass().isInstance(tv)) {
                binding.setVariableClockFont.invoke(tv, enabled);
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
    }

    private Object readFixedTypeface(TextView tv) {
        try {
            if (binding.glyphTextClass.isInstance(tv)) {
                return binding.glyphFont.fixed().get(tv);
            }
        } catch (IllegalAccessException | RuntimeException ignored) {
        }
        return null;
    }

    private int readFixedFontType(TextView tv) {
        try {
            if (binding.glyphTextClass.isInstance(tv)) {
                return binding.glyphFont.fontType().getInt(tv);
            }
        } catch (IllegalAccessException | RuntimeException ignored) {
        }
        return 0;
    }

    private String readRefAxes(TextView ref) {
        try {
            if (binding.glyphTextClass.isInstance(ref)) {
                return (String) binding.glyphFont.variation().get(ref);
            }
        } catch (IllegalAccessException | RuntimeException ignored) {
        }
        return Build.VERSION.SDK_INT >= 26 ? ref.getFontVariationSettings() : null;
    }

    void syncColors(ClockSecondsTarget target) {
        TextView ref = target.refDigit();
        if (ref == null) return;
        ColorStateList refColors = ref.getTextColors();
        boolean refPathMode = false;
        int refPathColor = ref.getCurrentTextColor();
        try {
            if (binding.pathMode != null
                    && binding.pathTextColor != null
                    && binding.pathMode.getDeclaringClass().isInstance(ref)) {
                refPathMode = binding.pathMode.getBoolean(ref);
                refPathColor = binding.pathTextColor.getInt(ref);
            }
        } catch (IllegalAccessException ignored) {
        }
        Shader refShader = refPathMode ? null : ref.getPaint().getShader();
        boolean anyContrast =
                MediaClockContrast.overridesDraw(colonView)
                        || MediaClockContrast.overridesDraw(sec10View)
                        || MediaClockContrast.overridesDraw(sec1View);
        if (colorsInitialized
                && !anyContrast
                && !lastContrastOverride
                && refColors == lastRefColors
                && refPathMode == lastRefPathMode
                && refPathColor == lastRefPathColor
                && refShader == lastRefShader) {
            return;
        }
        ColorStateList effectiveColors = refColors;
        if (refPathMode) {
            int pathRgb = refPathColor & 0x00ffffff;
            if (effectiveColors == null
                    || (effectiveColors.getDefaultColor() & 0x00ffffff) != pathRgb) {
                effectiveColors = ColorStateList.valueOf(0xff000000 | pathRgb);
            }
        }

        for (TextView dest : new TextView[] {colonView, sec10View, sec1View}) {
            boolean contrastActive = MediaClockContrast.overridesDraw(dest);
            try {
                if (binding.pathMode != null
                        && binding.pathTextColor != null
                        && binding.pathMode.getDeclaringClass().isInstance(dest)) {
                    if (!contrastActive && effectiveColors != null) {
                        binding.pathMode.setBoolean(dest, false);
                        dest.setTextColor(effectiveColors);
                    }
                    binding.pathMode.setBoolean(dest, refPathMode);
                    binding.pathTextColor.setInt(dest, refPathColor);
                } else if (!contrastActive && effectiveColors != null) {
                    dest.setTextColor(effectiveColors);
                }
            } catch (IllegalAccessException ignored) {
                if (!contrastActive && effectiveColors != null) {
                    dest.setTextColor(effectiveColors);
                }
            }
            if (!contrastActive) {
                dest.getPaint().setShader(refShader);
            }
            dest.invalidate();
        }
        lastRefColors = refColors;
        lastRefPathMode = refPathMode;
        lastRefPathColor = refPathColor;
        lastRefShader = refShader;
        lastContrastOverride = anyContrast;
        colorsInitialized = true;
    }

    void syncShadows(ClockSecondsTarget target) {
        TextView ref = target.refDigit();
        if (ref == null) return;
        float radius = ref.getShadowRadius();
        float dx = ref.getShadowDx();
        float dy = ref.getShadowDy();
        int color = ref.getShadowColor();
        boolean anyContrast =
                MediaClockContrast.overridesDraw(colonView)
                        || MediaClockContrast.overridesDraw(sec10View)
                        || MediaClockContrast.overridesDraw(sec1View);
        if (!anyContrast
                && !lastShadowContrast
                && Float.compare(radius, lastShadowRadius) == 0
                && Float.compare(dx, lastShadowDx) == 0
                && Float.compare(dy, lastShadowDy) == 0
                && color == lastShadowColor) {
            return;
        }
        for (TextView dest : new TextView[] {colonView, sec10View, sec1View}) {
            if (!MediaClockContrast.overridesDraw(dest)) {
                dest.setShadowLayer(radius, dx, dy, color);
            }
        }
        lastShadowRadius = radius;
        lastShadowDx = dx;
        lastShadowDy = dy;
        lastShadowColor = color;
        lastShadowContrast = anyContrast;
    }

    boolean copyGlyphFontAndSize(
            TextView source,
            TextView dest,
            float textSizePx,
            int bottomPad,
            boolean compactVertical) {
        int padL = source.getPaddingLeft();
        int padT = source.getPaddingTop();
        int padR = source.getPaddingRight();
        boolean padChanged =
                dest.getPaddingLeft() != padL
                        || dest.getPaddingTop() != padT
                        || dest.getPaddingRight() != padR
                        || dest.getPaddingBottom() != bottomPad;
        if (padChanged) {
            dest.setPadding(padL, padT, padR, bottomPad);
        }
        Typeface prevTf = dest.getTypeface();
        Object prevFixedTf = readFixedTypeface(dest);
        int prevFixedType = readFixedFontType(dest);
        String prevAxes = readRefAxes(dest);
        boolean prevVarFont = readVariableClockFont(dest);
        float prevSize = dest.getTextSize();

        try {
            if (binding.glyphTextClass.isInstance(source)
                    && binding.glyphTextClass.isInstance(dest)) {
                int orig = binding.originalFontType.getInt(source);
                if (binding.originalFontType.getInt(dest) != orig) {
                    binding.originalFontType.setInt(dest, orig);
                }
                Object fixedTypeface = binding.glyphFont.fixed().get(source);
                int fixedType = binding.glyphFont.fontType().getInt(source);
                String axes = (String) binding.glyphFont.variation().get(source);
                boolean srcVarFont = readVariableClockFont(source);
                if (fixedTypeface instanceof Typeface srcFixedTf) {
                    Typeface targetTf =
                            compactVertical
                                    ? VariableFonts.compactTypeface(clock, srcFixedTf)
                                    : srcFixedTf;
                    if (binding.glyphFont.fixed().get(dest) != targetTf
                            || dest.getTypeface() != targetTf) {
                        binding.glyphFont.fixed().set(dest, targetTf);
                        binding.glyphFont.fontType().setInt(dest, fixedType);
                        binding.glyphFont.variation().set(dest, null);
                        binding.glyphFont.update().invoke(dest);
                    }
                    if (readVariableClockFont(dest) != srcVarFont) {
                        writeVariableClockFont(dest, srcVarFont);
                    }
                } else if (fixedType > 0) {
                    int mappedType =
                            compactVertical
                                    ? ClockSecondsLayout.compactVerticalFontType(fixedType)
                                    : fixedType;
                    String mappedAxes =
                            compactVertical ? ClockSecondsLayout.stripStretchAxis(axes) : axes;
                    binding.glyphFont.fix().invoke(dest, mappedType, mappedAxes);
                } else {
                    if (dest.getTypeface() != source.getTypeface()) {
                        dest.setTypeface(source.getTypeface());
                        binding.glyphFont.update().invoke(dest);
                    }
                    if (readVariableClockFont(dest) != srcVarFont) {
                        writeVariableClockFont(dest, srcVarFont);
                    }
                }
            } else {
                if (dest.getTypeface() != source.getTypeface()) {
                    dest.setTypeface(source.getTypeface());
                }
                if (Build.VERSION.SDK_INT >= 26) {
                    String srcVar = source.getFontVariationSettings();
                    if (!Objects.equals(dest.getFontVariationSettings(), srcVar)) {
                        dest.setFontVariationSettings(srcVar);
                    }
                }
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            dest.setTypeface(source.getTypeface());
        }

        if (Float.compare(dest.getTextSize(), textSizePx) != 0) {
            dest.setTextSize(TypedValue.COMPLEX_UNIT_PX, textSizePx);
        }
        return padChanged
                || dest.getTypeface() != prevTf
                || readFixedTypeface(dest) != prevFixedTf
                || readFixedFontType(dest) != prevFixedType
                || !Objects.equals(readRefAxes(dest), prevAxes)
                || readVariableClockFont(dest) != prevVarFont
                || Float.compare(dest.getTextSize(), prevSize) != 0;
    }

}
