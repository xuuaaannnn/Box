package com.github.tvbox.osc.source;

import com.github.tvbox.osc.bean.AbsSortXml;
import com.github.tvbox.osc.bean.AbsXml;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.MovieSort;
import com.github.tvbox.osc.bean.SourceBean;

import org.json.JSONObject;

import java.util.List;

/**
 * Strategy port for a single VOD source protocol (CMS XML, CMS JSON, JAR Spider, Remote Ext, etc.).
 *
 * Adding a new VOD provider protocol only requires implementing this interface and registering it
 * in {@link CatalogRepository}'s driver registry.
 */
public interface VodSourceDriver {
    interface ResultCallback<T> {
        void onResult(T result);
    }

    interface SearchCallback {
        void onResult(AbsXml result, boolean cacheable, boolean unsupported);
    }

    void fetchSort(SourceBean source, ResultCallback<AbsSortXml> callback);

    void fetchCategoryList(SourceBean source, MovieSort.SortData sortData, int page, ResultCallback<AbsXml> callback);

    void fetchHomeRecList(SourceBean source, List<String> ids, ResultCallback<List<Movie.Video>> callback);

    void fetchDetail(SourceBean source, String vodId, ResultCallback<AbsXml> callback);

    void search(SourceBean source, String keyword, boolean quick, boolean allowDuringPlayback,
                SearchCallback callback);

    /**
     * Synchronous play resolution executed inside a bounded cancellable play-session worker.
     */
    JSONObject resolvePlaySync(SourceBean source, String resolvedExtend, String playFlag,
                               String url, String requestTag) throws Exception;
}
