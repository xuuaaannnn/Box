package com.github.tvbox.osc.storage.db;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import java.util.List;

@Dao
public interface SearchHistoryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void upsert(SearchHistoryEntity entity);

    @Query("SELECT keyword FROM search_history ORDER BY updated_at_ms DESC LIMIT :limit")
    List<String> listRecent(int limit);

    @Query("DELETE FROM search_history WHERE keyword NOT IN (SELECT keyword FROM search_history ORDER BY updated_at_ms DESC LIMIT :maxRows)")
    void trimToLimit(int maxRows);

    @Query("DELETE FROM search_history")
    void deleteAll();
}
