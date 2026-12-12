package com.github.tvbox.osc.util;

import com.github.tvbox.osc.core.config.PlaybackConfig;
import com.github.tvbox.osc.di.AppGraph;
import com.github.tvbox.osc.player.core.ScaleMode;
import com.github.tvbox.osc.player.host.PlaybackHostView;

import org.json.JSONException;
import org.json.JSONObject;

public class PlayerHelper {
    public static final int PLAYER_SYSTEM = 0;
    public static final int PLAYER_EXO = 2;

    public static int normalizeInternalPlayerType(int playerType) {
        return playerType == PLAYER_SYSTEM ? PLAYER_SYSTEM : PLAYER_EXO;
    }

    public static void updateCfg(PlaybackHostView videoView, JSONObject playerCfg) {
        updateCfg(videoView, playerCfg, -1);
    }

    public static void updateCfg(PlaybackHostView videoView, JSONObject playerCfg, int forcePlayerType) {
        PlaybackConfig cfg = AppGraph.get().settings().playback();
        int playerType = cfg.playerType;
        int renderType = cfg.renderType;
        int scale = cfg.scaleType;
        if (playerCfg != null) {
            try {
                if (playerCfg.has("pl")) playerType = playerCfg.getInt("pl");
                if (playerCfg.has("sc")) scale = playerCfg.getInt("sc");
            } catch (JSONException ignored) {
                // Use defaults on partial config JSON.
            }
        }
        if (forcePlayerType >= 0) playerType = forcePlayerType;
        playerType = normalizeInternalPlayerType(playerType);
        videoView.setEngineConfig(playerType, renderType, scale);
    }

    public static void updateCfg(PlaybackHostView videoView) {
        updateCfg(videoView, null, -1);
    }

    public static String getPlayerName(int playType) {
        if (playType == PLAYER_SYSTEM) {
            return "系统";
        } else if (playType == 10) {
            return "MX";
        } else if (playType == 11) {
            return "Reex";
        } else if (playType == 12) {
            return "Kodi";
        } else {
            return "Exo";
        }
    }

    public static String getRenderName(int renderType) {
        return renderType == 1 ? "SurfaceView" : "TextureView";
    }

    public static String getScaleName(int screenScaleType) {
        switch (screenScaleType) {
            case ScaleMode.RATIO_16_9:
                return "16:9";
            case ScaleMode.RATIO_4_3:
                return "4:3";
            case ScaleMode.MATCH_PARENT:
                return "填充";
            case ScaleMode.ORIGINAL:
                return "原始";
            case ScaleMode.CENTER_CROP:
                return "裁剪";
            case ScaleMode.DEFAULT:
            default:
                return "默认";
        }
    }

    public static String getRootCauseMessage(Throwable th) {
        if (th == null) return "";
        for (int i = 0; i < 10; i++) {
            if (th.getCause() == null) return th.getLocalizedMessage();
            th = th.getCause();
        }
        return th.getLocalizedMessage();
    }
}
