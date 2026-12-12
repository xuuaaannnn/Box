package com.github.tvbox.osc.storage;

import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.core.history.WorkKey;
import com.github.tvbox.osc.storage.db.FavoriteEntity;

import java.util.ArrayList;
import java.util.List;

/**
 * Work-level favorites repository keyed by canonical {@link WorkKey}.
 * Switching routes never drops a show's favorited state.
 */
public final class FavoriteRepository {
    private final BoxDatabaseManager dbManager;

    public FavoriteRepository(BoxDatabaseManager dbManager) {
        this.dbManager = dbManager;
    }

    public boolean isFavorite(String workKey) {
        if (workKey == null || workKey.isEmpty()) return false;
        return dbManager.db().favoriteDao().findByWorkKey(workKey) != null;
    }

    public boolean isFavoriteBySource(String sourceKey, String vodId) {
        if (sourceKey == null || vodId == null || vodId.isEmpty()) return false;
        return dbManager.db().favoriteDao().findByPreferredSource(sourceKey, vodId) != null;
    }

    public void add(String sourceKey, VodInfo vodInfo) {
        if (vodInfo == null || vodInfo.id == null) return;
        String effectiveSource = (sourceKey != null && !sourceKey.isEmpty())
                ? sourceKey : (vodInfo.sourceKey == null ? "" : vodInfo.sourceKey);
        FavoriteEntity entity = new FavoriteEntity();
        entity.workKey = WorkKey.of(vodInfo.name, effectiveSource, vodInfo.id);
        entity.preferredSourceKey = effectiveSource;
        entity.preferredVodId = vodInfo.id;
        entity.title = vodInfo.name == null ? "" : vodInfo.name;
        entity.pic = vodInfo.pic == null ? "" : vodInfo.pic;
        entity.updatedAtMs = System.currentTimeMillis();
        dbManager.db().favoriteDao().upsert(entity);
    }

    public void remove(String workKey) {
        if (workKey == null || workKey.isEmpty()) return;
        dbManager.db().favoriteDao().deleteByWorkKey(workKey);
    }

    public List<FavoriteEntity> listAll() {
        List<FavoriteEntity> all = dbManager.db().favoriteDao().listAll();
        return all == null ? new ArrayList<>() : all;
    }

    public void clearAll() {
        dbManager.db().favoriteDao().deleteAll();
    }
}
