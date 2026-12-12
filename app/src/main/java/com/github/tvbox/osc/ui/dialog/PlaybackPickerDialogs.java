package com.github.tvbox.osc.ui.dialog;

import android.app.Activity;
import android.content.Context;
import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.player.TrackInfoBean;
import com.github.tvbox.osc.player.session.PlaybackUiPort;
import com.github.tvbox.osc.player.thirdparty.Kodi;
import com.github.tvbox.osc.player.thirdparty.MXPlayer;
import com.github.tvbox.osc.player.thirdparty.ReexPlayer;
import com.github.tvbox.osc.ui.adapter.SelectDialogAdapter;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.PlaybackAssistant;
import com.github.tvbox.osc.util.PlayerHelper;
import com.github.tvbox.osc.util.StringUtils;
import com.obsez.android.lib.filechooser.ChooserDialog;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * UI-layer implementation of {@link PlaybackUiPort} hosting all playback picker dialogs
 * so the {@code player/} and {@code util/} layers stay strictly free of {@code ui.*} imports.
 */
public final class PlaybackPickerDialogs implements PlaybackUiPort {
    private static final PlaybackPickerDialogs INSTANCE = new PlaybackPickerDialogs();

    public static PlaybackPickerDialogs get() {
        return INSTANCE;
    }

    private PlaybackPickerDialogs() {}

    @Override
    public void showEpisodeDialog(Context context, VodInfo vodInfo,
                                  PlaybackAssistant.EpisodeSelectCallback callback) {
        if (context == null || vodInfo == null || vodInfo.seriesMap == null || callback == null) return;
        List<VodInfo.VodSeries> list = vodInfo.seriesMap.get(vodInfo.playFlag);
        if (list == null || list.isEmpty()) return;
        final List<VodInfo.VodSeries> episodes = new ArrayList<>(list);
        int current = vodInfo.getplayIndex();
        if (current < 0 || current >= episodes.size()) current = 0;
        SelectDialog<VodInfo.VodSeries> dialog = new SelectDialog<>(context);
        dialog.setTip("选择剧集 (" + (current + 1) + "/" + episodes.size() + ")");
        dialog.setAdapter(null, new SelectDialogAdapter.SelectDialogInterface<VodInfo.VodSeries>() {
            @Override
            public void click(VodInfo.VodSeries value, int pos) {
                dialog.cancel();
                callback.onEpisodeSelected(pos);
            }

            @Override
            public String getDisplay(VodInfo.VodSeries val) {
                return val == null || val.name == null ? "" : val.name;
            }
        }, new DiffUtil.ItemCallback<VodInfo.VodSeries>() {
            @Override
            public boolean areItemsTheSame(@NonNull VodInfo.VodSeries oldItem, @NonNull VodInfo.VodSeries newItem) {
                return oldItem == newItem || (oldItem.url != null && oldItem.url.equals(newItem.url));
            }

            @Override
            public boolean areContentsTheSame(@NonNull VodInfo.VodSeries oldItem, @NonNull VodInfo.VodSeries newItem) {
                return oldItem.name != null && oldItem.name.equals(newItem.name);
            }
        }, episodes, current);
        dialog.show();
    }

    @Override
    public void showPlayLineDialog(Context context, VodInfo vodInfo,
                                   PlaybackAssistant.LineSelectCallback callback) {
        if (context == null || vodInfo == null || vodInfo.seriesFlags == null
                || vodInfo.seriesMap == null || callback == null) {
            return;
        }
        final List<VodInfo.VodSeriesFlag> lines = new ArrayList<>();
        int current = 0;
        for (VodInfo.VodSeriesFlag flag : vodInfo.seriesFlags) {
            if (flag == null || flag.name == null) continue;
            List<VodInfo.VodSeries> s = vodInfo.seriesMap.get(flag.name);
            if (s == null || s.isEmpty()) continue;
            if (flag.name.equals(vodInfo.playFlag)) current = lines.size();
            lines.add(flag);
        }
        if (lines.isEmpty()) return;
        List<VodInfo.VodSeries> currentSeries = vodInfo.seriesMap.get(vodInfo.playFlag);
        int currentIdx = vodInfo.getplayIndex();
        final String currentEpName = (currentSeries != null && currentIdx >= 0
                && currentIdx < currentSeries.size() && currentSeries.get(currentIdx) != null)
                ? currentSeries.get(currentIdx).name : null;

        SelectDialog<VodInfo.VodSeriesFlag> dialog = new SelectDialog<>(context);
        dialog.setTip("切换线路");
        dialog.setAdapter(null, new SelectDialogAdapter.SelectDialogInterface<VodInfo.VodSeriesFlag>() {
            @Override
            public void click(VodInfo.VodSeriesFlag value, int pos) {
                dialog.cancel();
                if (value == null || value.name == null || value.name.equals(vodInfo.playFlag)) return;
                List<VodInfo.VodSeries> targetSeries = vodInfo.seriesMap.get(value.name);
                int matched = PlaybackAssistant.findMatchingEpisodeIndex(targetSeries, currentEpName, currentIdx);
                if (matched < 0) matched = 0;
                callback.onLineSelected(value.name, matched);
            }

            @Override
            public String getDisplay(VodInfo.VodSeriesFlag val) {
                int idx = lines.indexOf(val);
                String base = "线路 " + (Math.max(0, idx) + 1);
                if (val != null && !TextUtils.isEmpty(val.qualityBadge)) {
                    return base + " · " + val.qualityBadge;
                }
                return base;
            }
        }, new DiffUtil.ItemCallback<VodInfo.VodSeriesFlag>() {
            @Override
            public boolean areItemsTheSame(@NonNull VodInfo.VodSeriesFlag oldItem, @NonNull VodInfo.VodSeriesFlag newItem) {
                return oldItem == newItem || (oldItem.name != null && oldItem.name.equals(newItem.name));
            }

            @Override
            public boolean areContentsTheSame(@NonNull VodInfo.VodSeriesFlag oldItem, @NonNull VodInfo.VodSeriesFlag newItem) {
                return oldItem.name != null && oldItem.name.equals(newItem.name);
            }
        }, lines, current);
        dialog.show();
    }

    @Override
    public void showPlayerKernelDialog(Activity activity, int currentPlayerType, IntSelectCallback callback) {
        if (activity == null || activity.isFinishing() || callback == null) return;
        ArrayList<Integer> players = new ArrayList<>();
        players.add(PlayerHelper.PLAYER_EXO);
        players.add(PlayerHelper.PLAYER_SYSTEM);
        if (MXPlayer.getPackageInfo() != null) players.add(10);
        if (ReexPlayer.getPackageInfo() != null) players.add(11);
        if (Kodi.getPackageInfo() != null) players.add(12);
        int selectedIdx = Math.max(0, players.indexOf(currentPlayerType));

        SelectDialog<Integer> dialog = new SelectDialog<>(activity);
        dialog.setTip(activity.getString(R.string.dia_player));
        dialog.setAdapter(null, new SelectDialogAdapter.SelectDialogInterface<Integer>() {
            @Override
            public void click(Integer value, int pos) {
                dialog.cancel();
                callback.onSelected(value);
            }

            @Override
            public String getDisplay(Integer val) {
                return PlayerHelper.getPlayerName(val);
            }
        }, new DiffUtil.ItemCallback<Integer>() {
            @Override
            public boolean areItemsTheSame(@NonNull Integer oldItem, @NonNull Integer newItem) {
                return oldItem.intValue() == newItem.intValue();
            }

            @Override
            public boolean areContentsTheSame(@NonNull Integer oldItem, @NonNull Integer newItem) {
                return oldItem.intValue() == newItem.intValue();
            }
        }, players, selectedIdx);
        dialog.show();
    }

    @Override
    public void showTrackPickerDialog(Activity activity, String title, List<TrackInfoBean> tracks,
                                      int currentIndex, TrackSelectCallback callback) {
        if (activity == null || activity.isFinishing() || tracks == null || tracks.isEmpty() || callback == null) {
            return;
        }
        SelectDialog<TrackInfoBean> dialog = new SelectDialog<>(activity);
        dialog.setTip(title);
        dialog.setAdapter(null, new SelectDialogAdapter.SelectDialogInterface<TrackInfoBean>() {
            @Override
            public void click(TrackInfoBean value, int pos) {
                dialog.dismiss();
                callback.onTrackSelected(value);
            }

            @Override
            public String getDisplay(TrackInfoBean val) {
                if (val == null) return "";
                String name = val.name == null ? "" : val.name.replace("AUDIO,", "").replace("N/A,", "");
                return name + (StringUtils.isEmpty(val.language) ? "" : " " + val.language);
            }
        }, new DiffUtil.ItemCallback<TrackInfoBean>() {
            @Override
            public boolean areItemsTheSame(@NonNull TrackInfoBean oldItem, @NonNull TrackInfoBean newItem) {
                return oldItem.trackId == newItem.trackId && oldItem.renderId == newItem.renderId;
            }

            @Override
            public boolean areContentsTheSame(@NonNull TrackInfoBean oldItem, @NonNull TrackInfoBean newItem) {
                return oldItem.trackId == newItem.trackId && oldItem.selected == newItem.selected;
            }
        }, tracks, Math.max(0, currentIndex));
        dialog.show();
    }

    @Override
    public void showSubtitleDialog(Activity activity, String initialSearchWord, SubtitleActions actions) {
        if (activity == null || activity.isFinishing() || actions == null) return;
        SubtitleDialog subtitleDialog = new SubtitleDialog(activity);
        subtitleDialog.setSubtitleViewListener(new SubtitleDialog.SubtitleViewListener() {
            @Override public void setTextSize(int size) { actions.setTextSize(size); }
            @Override public void setSubtitleDelay(int milliseconds) { actions.setSubtitleDelay(milliseconds); }
            @Override public void selectInternalSubtitle() { actions.selectInternalSubtitle(); }
            @Override public void setTextStyle(int style) { actions.setTextStyle(style); }
        });
        subtitleDialog.setSearchSubtitleListener(() -> {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            SearchSubtitleDialog searchDialog = new SearchSubtitleDialog(activity);
            searchDialog.setSubtitleLoader(subtitle -> {
                if (activity.isFinishing() || activity.isDestroyed() || subtitle == null) return;
                activity.runOnUiThread(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    String zimuUrl = subtitle.getUrl();
                    LOG.i("Remote SubtitleBean Url: " + zimuUrl);
                    actions.onSubtitlePathSelected(zimuUrl);
                    searchDialog.dismiss();
                });
            });
            if (!TextUtils.isEmpty(initialSearchWord)) {
                searchDialog.setSearchWord(initialSearchWord);
            }
            searchDialog.show();
        });
        subtitleDialog.setLocalFileChooserListener(() -> {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            new ChooserDialog(activity)
                    .withFilter(false, false, "srt", "ass", "ssa")
                    .withStartFile("/storage/emulated/0/Download")
                    .withChosenListener((String path, File pathFile) -> {
                        LOG.i("Local SubtitleBean Path: " + path);
                        actions.onSubtitlePathSelected(path);
                    })
                    .build()
                    .show();
        });
        subtitleDialog.show();
    }
}
