package com.github.tvbox.osc.storage.db;

import androidx.room.Database;
import androidx.room.RoomDatabase;

/**
 * Greenfield Room v1 database for Box ({@code box.db}).
 * Zero legacy schema migrations, zero untyped MD5 cache tables, full foreign-key cascade.
 */
@Database(
        entities = {
                WatchHistoryEntity.class,
                EpisodeProgressEntity.class,
                FavoriteEntity.class,
                SearchHistoryEntity.class
        },
        version = 1,
        exportSchema = false
)
public abstract class BoxDatabase extends RoomDatabase {
    public abstract WatchHistoryDao watchHistoryDao();

    public abstract FavoriteDao favoriteDao();

    public abstract SearchHistoryDao searchHistoryDao();
}
