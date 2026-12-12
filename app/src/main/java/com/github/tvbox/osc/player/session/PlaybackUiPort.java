package com.github.tvbox.osc.player.session;

import android.app.Activity;
import android.content.Context;

import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.player.TrackInfoBean;
import com.github.tvbox.osc.util.PlaybackAssistant;

import java.util.List;

/**
 * Dependency-inversion port allowing playback session/controller code to request UI pickers
 * without importing concrete UI dialog or adapter classes from {@code ui.*}.
 */
public interface PlaybackUiPort {
    interface TrackSelectCallback {
        void onTrackSelected(TrackInfoBean selected);
    }

    interface IntSelectCallback {
        void onSelected(int value);
    }

    interface SubtitleActions {
        void setTextSize(int size);
        void setSubtitleDelay(int ms);
        void selectInternalSubtitle();
        void setTextStyle(int style);
        void onSubtitlePathSelected(String urlOrPath);
    }

    void showEpisodeDialog(Context context, VodInfo vodInfo,
                           PlaybackAssistant.EpisodeSelectCallback callback);

    void showPlayLineDialog(Context context, VodInfo vodInfo,
                            PlaybackAssistant.LineSelectCallback callback);

    void showPlayerKernelDialog(Activity activity, int currentPlayerType,
                                IntSelectCallback callback);

    void showTrackPickerDialog(Activity activity, String title, List<TrackInfoBean> tracks,
                               int currentIndex, TrackSelectCallback callback);

    void showSubtitleDialog(Activity activity, String initialSearchWord, SubtitleActions actions);
}
