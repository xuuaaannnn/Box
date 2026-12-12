package com.github.tvbox.osc.storage.db;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.core.history.WorkKey;

/**
 * Canonical work-level watch history row (exactly 1 row per logical show/movie).
 * Tracks the user's most recently chosen route so re-entering from Home/Library always
 * lands on their locked route.
 */
@Entity(
        tableName = "watch_history",
        indices = {
                @Index(value = {"updated_at_ms"}),
                @Index(value = {"preferred_source_key", "preferred_vod_id"})
        }
)
public class WatchHistoryEntity {
    @PrimaryKey
    @NonNull
    @ColumnInfo(name = "work_key")
    public String workKey = "";

    @NonNull
    @ColumnInfo(name = "preferred_source_key")
    public String preferredSourceKey = "";

    @NonNull
    @ColumnInfo(name = "preferred_vod_id")
    public String preferredVodId = "";

    @NonNull
    @ColumnInfo(name = "preferred_play_flag")
    public String preferredPlayFlag = "";

    @ColumnInfo(name = "title")
    public String title = "";

    @ColumnInfo(name = "pic")
    public String pic = "";

    @ColumnInfo(name = "year")
    public int year = 0;

    @ColumnInfo(name = "area")
    public String area = "";

    @ColumnInfo(name = "lang")
    public String lang = "";

    @ColumnInfo(name = "type")
    public String type = "";

    @ColumnInfo(name = "note")
    public String note = "";

    @ColumnInfo(name = "actor")
    public String actor = "";

    @ColumnInfo(name = "director")
    public String director = "";

    @ColumnInfo(name = "description")
    public String description = "";

    @ColumnInfo(name = "episode_index")
    public int episodeIndex = 0;

    @ColumnInfo(name = "episode_group")
    public int episodeGroup = 0;

    @ColumnInfo(name = "episode_group_count")
    public int episodeGroupCount = 0;

    @ColumnInfo(name = "episode_name")
    public String episodeName = "";

    @ColumnInfo(name = "reverse_sort")
    public boolean reverseSort = false;

    @ColumnInfo(name = "player_config_json")
    public String playerConfigJson = "";

    @ColumnInfo(name = "last_position_ms")
    public long lastPositionMs = 0L;

    @ColumnInfo(name = "last_duration_ms")
    public long lastDurationMs = 0L;

    @ColumnInfo(name = "updated_at_ms")
    public long updatedAtMs = 0L;

    public VodInfo toVodInfo() {
        VodInfo info = new VodInfo();
        info.sourceKey = preferredSourceKey;
        info.id = preferredVodId;
        info.playFlag = preferredPlayFlag;
        info.name = title;
        info.pic = pic;
        info.year = year;
        info.area = area;
        info.lang = lang;
        info.type = type;
        info.note = note;
        info.actor = actor;
        info.director = director;
        info.des = description;
        info.playIndex = episodeIndex;
        info.playGroup = episodeGroup;
        info.playGroupCount = episodeGroupCount;
        info.playNote = episodeName;
        info.reverseSort = reverseSort;
        info.playerCfg = playerConfigJson == null ? "" : playerConfigJson;
        return info;
    }

    public static WatchHistoryEntity fromVodInfo(String sourceKey, VodInfo vod,
                                                 long positionMs, long durationMs, long nowMs) {
        String effectiveSource = (sourceKey != null && !sourceKey.isEmpty())
                ? sourceKey : (vod.sourceKey == null ? "" : vod.sourceKey);
        String effectiveId = vod.id == null ? "" : vod.id;
        WatchHistoryEntity e = new WatchHistoryEntity();
        e.workKey = WorkKey.of(vod.name, effectiveSource, effectiveId);
        e.preferredSourceKey = effectiveSource;
        e.preferredVodId = effectiveId;
        e.preferredPlayFlag = vod.playFlag == null ? "" : vod.playFlag;
        e.title = vod.name == null ? "" : vod.name;
        e.pic = vod.pic == null ? "" : vod.pic;
        e.year = vod.year;
        e.area = vod.area == null ? "" : vod.area;
        e.lang = vod.lang == null ? "" : vod.lang;
        e.type = vod.type == null ? "" : vod.type;
        e.note = vod.note == null ? "" : vod.note;
        e.actor = vod.actor == null ? "" : vod.actor;
        e.director = vod.director == null ? "" : vod.director;
        e.description = vod.des == null ? "" : vod.des;
        e.episodeIndex = Math.max(0, vod.getplayIndex());
        e.episodeGroup = Math.max(0, vod.playGroup);
        e.episodeGroupCount = Math.max(0, vod.playGroupCount);
        e.episodeName = vod.playNote == null ? "" : vod.playNote;
        e.reverseSort = vod.reverseSort;
        e.playerConfigJson = vod.playerCfg == null ? "" : vod.playerCfg;
        e.lastPositionMs = Math.max(0L, positionMs);
        e.lastDurationMs = Math.max(0L, durationMs);
        e.updatedAtMs = nowMs;
        return e;
    }
}
