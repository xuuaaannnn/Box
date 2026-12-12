package com.github.tvbox.osc.util;

import android.content.Context;

import com.github.tvbox.osc.core.config.PlaybackConfig;
import com.github.tvbox.osc.di.AppGraph;
import com.github.tvbox.osc.player.EXOmPlayer;
import com.github.tvbox.osc.player.render.SurfaceRenderViewFactory;

import org.json.JSONException;
import org.json.JSONObject;

import xyz.doikki.videoplayer.player.AndroidMediaPlayerFactory;
import xyz.doikki.videoplayer.player.PlayerFactory;
import xyz.doikki.videoplayer.player.VideoView;
import xyz.doikki.videoplayer.render.PlayerViewRenderViewFactory;
import xyz.doikki.videoplayer.render.RenderViewFactory;
import xyz.doikki.videoplayer.render.TextureRenderViewFactory;

public class PlayerHelper {
    public static final int PLAYER_SYSTEM = 0;
    public static final int PLAYER_EXO = 2;

    public static int normalizeInternalPlayerType(int playerType) {
        return playerType == PLAYER_SYSTEM ? PLAYER_SYSTEM : PLAYER_EXO;
    }

    public static void updateCfg(VideoView videoView, JSONObject playerCfg) {
        updateCfg(videoView, playerCfg, -1);
    }

    public static void updateCfg(VideoView videoView, JSONObject playerCfg, int forcePlayerType) {
        PlaybackConfig cfg = AppGraph.get().settings().playback();
        int playerType = cfg.playerType;
        int renderType = cfg.renderType;
        int scale = cfg.scaleType;
        if (playerCfg != null) {
            try {
                if (playerCfg.has("pl")) playerType = playerCfg.getInt("pl");
                if (playerCfg.has("sc")) scale = playerCfg.getInt("sc");
            } catch (JSONException e) {
                e.printStackTrace();
            }
        }
        if (forcePlayerType >= 0) playerType = forcePlayerType;
        playerType = normalizeInternalPlayerType(playerType);

        PlayerFactory<?> playerFactory;
        RenderViewFactory renderViewFactory;
        if (playerType == PLAYER_SYSTEM) {
            playerFactory = AndroidMediaPlayerFactory.create();
            renderViewFactory = renderType == 1
                    ? SurfaceRenderViewFactory.create()
                    : TextureRenderViewFactory.create();
        } else {
            playerFactory = new PlayerFactory<EXOmPlayer>() {
                @Override
                public EXOmPlayer createPlayer(Context context) {
                    return new EXOmPlayer(context);
                }
            };
            renderViewFactory = PlayerViewRenderViewFactory.create(renderType);
        }

        videoView.setPlayerFactory(playerFactory);
        videoView.setRenderViewFactory(renderViewFactory);
        videoView.setScreenScaleType(scale);
    }

    public static void updateCfg(VideoView videoView) {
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
        if (renderType == 1) {
            return "SurfaceView";
        } else {
            return "TextureView";
        }
    }

    public static String getScaleName(int screenScaleType) {
        String scaleText = "默认";
        switch (screenScaleType) {
            case VideoView.SCREEN_SCALE_DEFAULT:
                scaleText = "默认";
                break;
            case VideoView.SCREEN_SCALE_16_9:
                scaleText = "16:9";
                break;
            case VideoView.SCREEN_SCALE_4_3:
                scaleText = "4:3";
                break;
            case VideoView.SCREEN_SCALE_MATCH_PARENT:
                scaleText = "填充";
                break;
            case VideoView.SCREEN_SCALE_ORIGINAL:
                scaleText = "原始";
                break;
            case VideoView.SCREEN_SCALE_CENTER_CROP:
                scaleText = "裁剪";
                break;
        }
        return scaleText;
    }

    public static String getRootCauseMessage(Throwable th) {
        for (int i = 0; i < 10; i++) {
            if (th.getCause() == null) return th.getLocalizedMessage();
            else th = th.getCause();
        }
        return th.getLocalizedMessage();
    }
}
