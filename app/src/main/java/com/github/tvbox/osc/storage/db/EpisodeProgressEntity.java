package com.github.tvbox.osc.storage.db;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;

/**
 * Per-route, per-episode playback progress and external subtitle binding.
 * Automatically cascades on deletion of the parent {@link WatchHistoryEntity} — zero orphan rows.
 */
@Entity(
        tableName = "episode_progress",
        primaryKeys = {"work_key", "source_key", "vod_id", "play_flag", "episode_index"},
        foreignKeys = @ForeignKey(
                entity = WatchHistoryEntity.class,
                parentColumns = "work_key",
                childColumns = "work_key",
                onDelete = ForeignKey.CASCADE
        ),
        indices = {
                @Index(value = {"work_key", "episode_index", "updated_at_ms"})
        }
)
public class EpisodeProgressEntity {
    @NonNull
    @ColumnInfo(name = "work_key")
    public String workKey = "";

    @NonNull
    @ColumnInfo(name = "source_key")
    public String sourceKey = "";

    @NonNull
    @ColumnInfo(name = "vod_id")
    public String vodId = "";

    @NonNull
    @ColumnInfo(name = "play_flag")
    public String playFlag = "";

    @ColumnInfo(name = "episode_index")
    public int episodeIndex = 0;

    @ColumnInfo(name = "position_ms")
    public long positionMs = 0L;

    @ColumnInfo(name = "duration_ms")
    public long durationMs = 0L;

    @ColumnInfo(name = "subtitle_path")
    public String subtitlePath = "";

    @ColumnInfo(name = "updated_at_ms")
    public long updatedAtMs = 0L;
}
