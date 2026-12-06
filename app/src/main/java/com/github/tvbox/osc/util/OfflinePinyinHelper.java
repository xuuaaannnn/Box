package com.github.tvbox.osc.util;

import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.core.search.PinyinInitialsIndex;

import java.io.InputStream;
import java.util.Collections;
import java.util.List;

/**
 * Lazy Android asset loader for {@link PinyinInitialsIndex} (assets/search-titles.tsv).
 * Zero startup cost: loaded only on the first ASCII initials search query.
 */
public final class OfflinePinyinHelper {
    private static volatile PinyinInitialsIndex cachedIndex = null;
    private static volatile boolean attempted = false;

    private OfflinePinyinHelper() {}

    public static List<String> suggest(String query, int limit) {
        if (!PinyinInitialsIndex.isAsciiInitialsQuery(query)) {
            return Collections.emptyList();
        }
        PinyinInitialsIndex index = getOrLoad();
        return index == null ? Collections.<String>emptyList() : index.suggest(query, limit);
    }

    private static PinyinInitialsIndex getOrLoad() {
        PinyinInitialsIndex existing = cachedIndex;
        if (existing != null || attempted) return existing;
        synchronized (OfflinePinyinHelper.class) {
            if (cachedIndex != null || attempted) return cachedIndex;
            attempted = true;
            App app = App.getInstance();
            if (app == null) return null;
            try (InputStream in = app.getAssets().open("search-titles.tsv")) {
                cachedIndex = PinyinInitialsIndex.load(in);
            } catch (Throwable ignored) {
                // Missing asset degrades gracefully to online suggestions.
            }
            return cachedIndex;
        }
    }
}
