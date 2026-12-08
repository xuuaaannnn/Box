package com.github.tvbox.osc.util;

import android.content.Context;
import android.os.Build;
import android.os.SystemClock;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.Interpolator;

/**
 * Restrained Apple TV / Infuse focus elevation & scale animator.
 * Replaces jarring BounceInterpolator animations with crisp 120ms deceleration and
 * automatically degrades to instant focus transitions on low-RAM TV boxes or rapid D-pad repeats.
 */
public final class TvFocusAnimator {
    private static final Interpolator DECEL = new DecelerateInterpolator(2.0f);
    private static final long DURATION_MS = 120L;
    private static final float CARD_SCALE = 1.06f;
    private static final float PILL_SCALE = 1.04f;
    private static final float FOCUSED_ELEVATION_DP = 10f;

    private TvFocusAnimator() {}

    public static void animateCardFocus(View view, boolean focused, long lastFocusAtMs) {
        animate(view, focused, CARD_SCALE, lastFocusAtMs);
    }

    public static void animatePillFocus(View view, boolean focused, long lastFocusAtMs) {
        animate(view, focused, PILL_SCALE, lastFocusAtMs);
    }

    public static void animate(View view, boolean focused, float targetScale, long lastFocusAtMs) {
        if (view == null) return;
        Context ctx = view.getContext();
        long now = SystemClock.elapsedRealtime();
        boolean instant = LowEndProfile.isLowEndDevice(ctx)
                || LowEndProfile.shouldSkipFocusAnimation(now, lastFocusAtMs);
        float scale = focused ? targetScale : 1.0f;
        view.animate().cancel();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            float elev = focused ? FOCUSED_ELEVATION_DP * view.getResources().getDisplayMetrics().density : 0f;
            view.setElevation(elev);
            view.setTranslationZ(focused ? elev * 0.5f : 0f);
        }
        if (instant) {
            view.setScaleX(scale);
            view.setScaleY(scale);
            return;
        }
        view.animate()
                .scaleX(scale)
                .scaleY(scale)
                .setDuration(DURATION_MS)
                .setInterpolator(DECEL)
                .start();
    }
}
