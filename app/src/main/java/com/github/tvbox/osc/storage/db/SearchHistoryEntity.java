package com.github.tvbox.osc.storage.db;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

/**
 * Deduplicated search history row keyed by keyword.
 */
@Entity(
        tableName = "search_history",
        indices = {@Index(value = {"updated_at_ms"})}
)
public class SearchHistoryEntity {
    @PrimaryKey
    @NonNull
    @ColumnInfo(name = "keyword")
    public String keyword = "";

    @ColumnInfo(name = "updated_at_ms")
    public long updatedAtMs = 0L;
}
