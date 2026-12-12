package com.github.tvbox.osc.player.host;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Point;
import android.net.TrafficStats;
import android.os.Build;
import android.view.Display;
import android.view.MotionEvent;
import android.view.Window;
import android.view.WindowManager;

import androidx.annotation.Nullable;

import java.util.Formatter;
import java.util.Locale;

/**
 * Compact display, time formatting, cutout, and traffic-speed utilities replacing Doikki's
 * PlayerUtils and CutoutUtil.
 */
public final class PlaybackFormatUtil {
    private static long lastTotalRxBytes = 0L;
    private static long lastTimeStampMs = 0L;

    private PlaybackFormatUtil() {}

    public static String stringForTime(int timeMs) {
        if (timeMs <= 0) return "00:00";
        int totalSeconds = timeMs / 1000;
        int seconds = totalSeconds % 60;
        int minutes = (totalSeconds / 60) % 60;
        int hours = totalSeconds / 3600;
        StringBuilder sb = new StringBuilder();
        Formatter formatter = new Formatter(sb, Locale.getDefault());
        if (hours > 0) {
            return formatter.format("%d:%02d:%02d", hours, minutes, seconds).toString();
        }
        return formatter.format("%02d:%02d", minutes, seconds).toString();
    }

    public static String stringForTimeVod(int timeMs) {
        if (timeMs <= 0) return "00:00";
        int totalSeconds = timeMs / 1000;
        int seconds = totalSeconds % 60;
        int minutes = (totalSeconds / 60) % 60;
        int hours = totalSeconds / 3600;
        StringBuilder sb = new StringBuilder();
        Formatter formatter = new Formatter(sb, Locale.getDefault());
        if (hours > 0) {
            return formatter.format("%02d:%02d:%02d", hours, minutes, seconds).toString();
        }
        return formatter.format("%02d:%02d", minutes, seconds).toString();
    }

    public static synchronized long getNetSpeed(Context context) {
        if (context == null) return 0L;
        int uid = context.getApplicationInfo().uid;
        long rx = TrafficStats.getUidRxBytes(uid);
        if (rx == TrafficStats.UNSUPPORTED) return 0L;
        long now = System.currentTimeMillis();
        long elapsed = now - lastTimeStampMs;
        if (lastTimeStampMs == 0L || elapsed <= 0L) {
            lastTotalRxBytes = rx;
            lastTimeStampMs = now;
            return 0L;
        }
        long speedBytesPerSec = Math.max(0L, ((rx - lastTotalRxBytes) * 1000L) / elapsed);
        lastTotalRxBytes = rx;
        lastTimeStampMs = now;
        return speedBytesPerSec;
    }

    public static int getScreenWidth(Context context) {
        WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) return context.getResources().getDisplayMetrics().widthPixels;
        Display display = wm.getDefaultDisplay();
        Point size = new Point();
        display.getRealSize(size);
        return size.x;
    }

    public static int getScreenHeight(Context context) {
        WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) return context.getResources().getDisplayMetrics().heightPixels;
        Display display = wm.getDefaultDisplay();
        Point size = new Point();
        display.getRealSize(size);
        return size.y;
    }

    public static boolean isEdge(Context context, MotionEvent e) {
        float edgeSize = 40f * context.getResources().getDisplayMetrics().density;
        return e.getRawX() < edgeSize
                || e.getRawX() > getScreenWidth(context) - edgeSize
                || e.getRawY() < edgeSize
                || e.getRawY() > getScreenHeight(context) - edgeSize;
    }

    @Nullable
    public static Activity scanForActivity(@Nullable Context context) {
        Context current = context;
        while (current instanceof ContextWrapper) {
            if (current instanceof Activity) return (Activity) current;
            current = ((ContextWrapper) current).getBaseContext();
        }
        return null;
    }

    public static void adaptCutoutAboveAndroidP(@Nullable Context context, boolean enable) {
        Activity activity = scanForActivity(context);
        if (activity != null) {
            applyCutoutMode(activity.getWindow(), enable);
        }
    }

    public static void adaptCutoutAboveAndroidP(@Nullable Dialog dialog, boolean enable) {
        if (dialog != null) {
            applyCutoutMode(dialog.getWindow(), enable);
        }
    }

    private static void applyCutoutMode(@Nullable Window window, boolean enable) {
        if (window == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return;
        WindowManager.LayoutParams lp = window.getAttributes();
        lp.layoutInDisplayCutoutMode = enable
                ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT;
        window.setAttributes(lp);
    }
}
