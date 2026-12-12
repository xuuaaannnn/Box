package com.github.tvbox.osc.util;

import android.app.Activity;
import android.content.Context;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.core.config.SubtitleConfig;
import com.github.tvbox.osc.di.AppGraph;
import com.github.tvbox.osc.subtitle.widget.SimpleSubtitleView;

public class SubtitleHelper {
    private static int[][] subtitleTextColor = null;

    public static void initSubtitleColor(Context context) {
        int[] subtitleColor = context.getApplicationContext().getResources().getIntArray(R.array.subtitle_text_color);
        int[] shadowColor = context.getApplicationContext().getResources().getIntArray(R.array.subtitle_text_shadow_color);
        SubtitleHelper.subtitleTextColor = new int[][]{subtitleColor, shadowColor};
    }

    public static int[][] getSubtitleTextColor() {
        return subtitleTextColor;
    }

    public static int getSubtitleTextAutoSize(Activity activity) {
        double screenSqrt = ScreenUtils.getSqrt(activity);
        int subtitleTextSize = 20;
        if (screenSqrt > 7.0 && screenSqrt <= 13.0) {
            subtitleTextSize = 24;
        } else if (screenSqrt > 13.0 && screenSqrt <= 50.0) {
            subtitleTextSize = 36;
        } else if (screenSqrt > 50.0) {
            subtitleTextSize = 46;
        }
        return subtitleTextSize;
    }

    public static int getTextSize(Activity activity) {
        int configured = AppGraph.get().settings().subtitle().textSize;
        return configured > 0 ? configured : getSubtitleTextAutoSize(activity);
    }

    public static void setTextSize(int size) {
        AppGraph.get().settings().updateSubtitle(s -> s.toBuilder().textSize(size).build());
    }

    public static int getTimeDelay() {
        return AppGraph.get().settings().subtitle().delayMs;
    }

    public static void setTimeDelay(int delay) {
        AppGraph.get().settings().updateSubtitle(s -> s.toBuilder().delayMs(delay).build());
    }

    public static void upTextStyle(SimpleSubtitleView mSubtitleView) {
        upTextStyle(mSubtitleView, -1);
    }

    public static void upTextStyle(SimpleSubtitleView mSubtitleView, int style) {
        int colorIndex;
        if (style == -1) {
            colorIndex = AppGraph.get().settings().subtitle().textStyle;
        } else {
            colorIndex = style;
            AppGraph.get().settings().updateSubtitle(s -> s.toBuilder().textStyle(style).build());
        }
        int[][] palette = getSubtitleTextColor();
        if (palette == null || palette[0].length == 0) return;
        int safeIdx = Math.max(0, Math.min(colorIndex, Math.min(palette[0].length, palette[1].length) - 1));
        mSubtitleView.setTextColor(palette[0][safeIdx]);
        mSubtitleView.setShadowLayer(10, 0, 0, palette[1][safeIdx]);
    }

    public static int getTextStyle() {
        SubtitleConfig cfg = AppGraph.get().settings().subtitle();
        return cfg.textStyle;
    }

    public static int getTextStyleSize() {
        int[][] palette = getSubtitleTextColor();
        return palette == null ? 0 : Math.min(palette[0].length, palette[1].length);
    }
}
