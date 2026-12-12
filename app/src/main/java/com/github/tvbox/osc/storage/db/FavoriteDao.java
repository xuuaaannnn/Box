package com.github.tvbox.osc.storage.db;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import java.util.List;

@Dao
public interface FavoriteDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void upsert(FavoriteEntity entity);

    @Query("SELECT * FROM favorite WHERE work_key = :workKey LIMIT 1")
    FavoriteEntity findByWorkKey(String workKey);

    @Query("SELECT * FROM favorite WHERE preferred_source_key = :sourceKey AND preferred_vod_id = :vodId LIMIT 1")
    FavoriteEntity findByPreferredSource(String sourceKey, String vodId);

    @Query("SELECT * FROM favorite ORDER BY updated_at_ms DESC")
    List<FavoriteEntity> listAll();

    @Query("DELETE FROM favorite WHERE work_key = :workKey")
    void deleteByWorkKey(String workKey);

    @Query("DELETE FROM favorite")
    void deleteAll();
}
