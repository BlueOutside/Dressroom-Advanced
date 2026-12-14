package dev.denver.dressroomadvanced;

import android.graphics.Matrix;
import android.graphics.RectF;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

/** Active native glyphs and layout owners used by an inline-seconds session. */
record ClockSecondsTarget(
        ViewGroup stage,
        ViewGroup timeGroup,
        TextView refDigit,
        TextView refColon,
        View mmAnchor,
        boolean vertical,
        boolean stretched) {

    /** Native allocation, independent of the temporary transforms on HH:MM and :SS. */
    RectF viewportInWindow() {
        RectF bounds = new RectF(stage.getPaddingLeft(), 0f,
                stage.getWidth() - stage.getPaddingRight(), stage.getHeight());
        Matrix global = new Matrix();
        stage.transformMatrixToGlobal(global);
        global.mapRect(bounds);
        return bounds;
    }

    private static final String VERTICAL_CLOCK =
            "com.samsung.android.uniform.widget.clock.DigitalVerticalClockView";

    static ClockSecondsTarget resolve(View clock, ClockSecondsBinding binding) {
        ClockSecondsBinding.Ids ids = binding.ids(clock);
        if (ids.timeAreaContainer() == 0) return null;
        View containerView = clock.findViewById(ids.timeAreaContainer());
        if (!(containerView instanceof ViewGroup container) || !container.isShown()) return null;

        boolean vertical = VERTICAL_CLOCK.equals(clock.getClass().getName());
        if (vertical) {
            ViewGroup stage =
                    container.getChildCount() > 0
                                    && container.getChildAt(0) instanceof FrameLayout frame
                            ? frame
                            : container;
            ViewGroup stretchGroup = findGroup(stage, ids.stretchTimeArea());
            if (shown(stretchGroup)) {
                TextView ref =
                        firstShownText(
                                stretchGroup, ids.stretchMinute1st(), ids.stretchMinute10th());
                if (ref != null && stretchGroup.getWidth() > 0 && stretchGroup.getHeight() > 0) {
                    return new ClockSecondsTarget(stage, stretchGroup, ref, null, ref, true, true);
                }
            }
            ViewGroup normalGroup = findGroup(stage, ids.timeArea());
            if (shown(normalGroup)) {
                TextView ref =
                        firstShownText(
                                normalGroup, ids.minute1st(), ids.minute10th(), ids.minute());
                if (ref != null && normalGroup.getWidth() > 0 && normalGroup.getHeight() > 0) {
                    return new ClockSecondsTarget(stage, normalGroup, ref, null, ref, true, false);
                }
            }
            return null;
        }

        ViewGroup stage = container;
        ViewGroup stretchGroup = findGroup(stage, ids.stretchTimeArea());
        if (shown(stretchGroup)) {
            TextView ref =
                    firstShownText(stretchGroup, ids.stretchMinute1st(), ids.stretchMinute10th());
            TextView colon = firstShownText(stretchGroup, ids.stretchColon(), ids.colon());
            if (ref != null && stretchGroup.getWidth() > 0 && stretchGroup.getHeight() > 0) {
                return new ClockSecondsTarget(stage, stretchGroup, ref, colon, stretchGroup, false, true);
            }
        }
        ViewGroup normalGroup = findGroup(stage, ids.timeArea());
        if (shown(normalGroup)) {
            TextView ref =
                    firstShownText(
                            normalGroup,
                            ids.minute1st(),
                            ids.minute10th(),
                            ids.minute(),
                            ids.hourMin());
            TextView colon = firstShownText(normalGroup, ids.colon());
            if (ref != null && normalGroup.getWidth() > 0 && normalGroup.getHeight() > 0) {
                return new ClockSecondsTarget(stage, normalGroup, ref, colon, normalGroup, false, false);
            }
        }
        ViewGroup hmGroup = findGroup(stage, ids.timeAreaHourMin());
        if (shown(hmGroup)) {
            TextView ref = firstShownText(hmGroup, ids.hourMin());
            if (ref != null && hmGroup.getWidth() > 0 && hmGroup.getHeight() > 0) {
                return new ClockSecondsTarget(stage, hmGroup, ref, null, hmGroup, false, false);
            }
        }
        return null;
    }

    private static ViewGroup findGroup(View root, int id) {
        if (root == null || id == 0) return null;
        View v = root.findViewById(id);
        return v instanceof ViewGroup group ? group : null;
    }

    static boolean shown(View v) {
        return v != null && v.getVisibility() == View.VISIBLE && v.isShown();
    }

    private static TextView firstShownText(View root, int... ids) {
        for (int id : ids) {
            if (id == 0) continue;
            View v = root.findViewById(id);
            if (v instanceof TextView tv && tv.getVisibility() == View.VISIBLE) return tv;
        }
        return null;
    }

}
