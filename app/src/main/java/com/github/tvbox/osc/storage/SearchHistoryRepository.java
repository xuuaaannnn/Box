package com.github.tvbox.osc.storage;

import com.github.tvbox.osc.storage.db.SearchHistoryEntity;

import java.util.ArrayList;
import java.util.List;

/**
 * Clean deduplicated search history repository replacing legacy DbHelper + SearchPresenter.
 */
public final class SearchHistoryRepository {
    public static final int MAX_KEYWORDS = 30;

    private final BoxDatabaseManager dbManager;

    public SearchHistoryRepository(BoxDatabaseManager dbManager) {
        this.dbManager = dbManager;
    }

    public void record(String keyword) {
        if (keyword == null) return;
        String trimmed = keyword.trim();
        if (trimmed.isEmpty()) return;
        SearchHistoryEntity entity = new SearchHistoryEntity();
        entity.keyword = trimmed;
        entity.updatedAtMs = System.currentTimeMillis();
        dbManager.db().searchHistoryDao().upsert(entity);
        dbManager.db().searchHistoryDao().trimToLimit(MAX_KEYWORDS);
    }

    public List<String> listRecent() {
        List<String> list = dbManager.db().searchHistoryDao().listRecent(MAX_KEYWORDS);
        return list == null ? new ArrayList<>() : list;
    }

    public void clearAll() {
        dbManager.db().searchHistoryDao().deleteAll();
    }
}
