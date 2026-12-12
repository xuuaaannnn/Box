package com.github.tvbox.osc.storage.db;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import java.util.List;

@Dao
public interface WatchHistoryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void upsertHistory(WatchHistoryEntity entity);

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    void insertHistoryIfAbsent(WatchHistoryEntity stub);

    @Query("SELECT * FROM watch_history WHERE work_key = :workKey LIMIT 1")
    WatchHistoryEntity findByWorkKey(String workKey);

    @Query("SELECT * FROM watch_history WHERE preferred_source_key = :sourceKey AND preferred_vod_id = :vodId LIMIT 1")
    WatchHistoryEntity findByPreferredSource(String sourceKey, String vodId);

    @Query("SELECT * FROM watch_history ORDER BY updated_at_ms DESC LIMIT :limit")
    List<WatchHistoryEntity> listRecent(int limit);

    @Query("DELETE FROM watch_history WHERE work_key = :workKey")
    void deleteByWorkKey(String workKey);

    @Query("DELETE FROM watch_history")
    void deleteAllHistory();

    @Query("DELETE FROM watch_history WHERE work_key NOT IN (SELECT work_key FROM watch_history ORDER BY updated_at_ms DESC LIMIT :maxRows)")
    void trimToLimit(int maxRows);

    @Query("UPDATE watch_history SET preferred_source_key = :sourceKey, preferred_vod_id = :vodId, preferred_play_flag = :playFlag, episode_index = :episodeIndex, updated_at_ms = :nowMs WHERE work_key = :workKey")
    void updatePreferredRoute(String workKey, String sourceKey, String vodId, String playFlag, int episodeIndex, long nowMs);

    @Query("UPDATE watch_history SET last_position_ms = :posMs, last_duration_ms = :durMs, updated_at_ms = :nowMs WHERE work_key = :workKey")
    void updateLastPosition(String workKey, long posMs, long durMs, long nowMs);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void upsertProgress(EpisodeProgressEntity entity);

    @Query("SELECT * FROM episode_progress WHERE work_key = :workKey AND source_key = :sourceKey AND vod_id = :vodId AND play_flag = :playFlag AND episode_index = :episodeIndex LIMIT 1")
    EpisodeProgressEntity findExactProgress(String workKey, String sourceKey, String vodId, String playFlag, int episodeIndex);

    @Query("SELECT * FROM episode_progress WHERE work_key = :workKey AND episode_index = :episodeIndex AND position_ms > 0 ORDER BY updated_at_ms DESC LIMIT 1")
    EpisodeProgressEntity findLatestSiblingProgress(String workKey, int episodeIndex);

    @Query("DELETE FROM episode_progress WHERE work_key = :workKey AND source_key = :sourceKey AND vod_id = :vodId AND play_flag = :playFlag AND episode_index = :episodeIndex")
    void deleteProgress(String workKey, String sourceKey, String vodId, String playFlag, int episodeIndex);

    @Query("UPDATE episode_progress SET subtitle_path = :subtitlePath, updated_at_ms = :nowMs WHERE work_key = :workKey AND source_key = :sourceKey AND vod_id = :vodId AND play_flag = :playFlag AND episode_index = :episodeIndex")
    int updateSubtitlePath(String workKey, String sourceKey, String vodId, String playFlag, int episodeIndex, String subtitlePath, long nowMs);
}
