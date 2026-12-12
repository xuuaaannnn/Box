package com.github.tvbox.osc.storage.db;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

/**
 * Work-level favorite row keyed by {@code workKey} so route switches preserve favorite status.
 */
@Entity(
        tableName = "favorite",
        indices = {@Index(value = {"updated_at_ms"})}
)
public class FavoriteEntity {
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

    @ColumnInfo(name = "title")
    public String title = "";

    @ColumnInfo(name = "pic")
    public String pic = "";

    @ColumnInfo(name = "updated_at_ms")
    public long updatedAtMs = 0L;
}
