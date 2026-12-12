package com.github.tvbox.osc.viewmodel;

import android.util.Log;

import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.bean.AbsSortXml;
import com.github.tvbox.osc.bean.AbsXml;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.MovieSort;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.core.source.FixUrlResolver;
import com.github.tvbox.osc.di.AppGraph;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.source.CatalogRepository;
import com.github.tvbox.osc.util.AppExecutors;
import com.github.tvbox.osc.util.LOG;

import org.greenrobot.eventbus.EventBus;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/**
 * Thin lifecycle ViewModel adapting {@link CatalogRepository} to LiveData/EventBus consumers
 * and owning bounded, cancellable playback resolution sessions.
 */
public class SourceViewModel extends ViewModel {
    public static final String PLAY_SESSION_KEY = "__playSessionId";
    public static final String PLAY_ERROR_KEY = "__playError";

    public MutableLiveData<AbsSortXml> sortResult = new MutableLiveData<>();
    public MutableLiveData<AbsXml> listResult = new MutableLiveData<>();
    public MutableLiveData<AbsXml> searchResult = new MutableLiveData<>();
    public MutableLiveData<AbsXml> quickSearchResult = new MutableLiveData<>();
    public MutableLiveData<AbsXml> detailResult = new MutableLiveData<>();
    public MutableLiveData<JSONObject> playResult = new MutableLiveData<>();

    public static final ExecutorService spThreadPool = AppExecutors.newSpiderPool("source-vm");

    private final Object playRequestLock = new Object();
    private ExecutorService threadPoolGetPlay;
    private Future<JSONObject> playFuture;
    private Future<?> playWorkerFuture;
    private FixUrlResolver playFixUrlResolver;
    private String playRequestTag;

    private CatalogRepository catalog() {
        return AppGraph.get().catalog();
    }

    public static void clearSearchCache() {
        if (AppGraph.isInitialized()) {
            AppGraph.get().catalog().clearSearchCache();
        }
    }

    public static boolean isSourceSearchUnsupported(String sourceKey) {
        return AppGraph.isInitialized() && AppGraph.get().catalog().isSourceSearchUnsupported(sourceKey);
    }

    public void getSort(final String sourceKey) {
        catalog().fetchSort(sourceKey, sortResult::postValue);
    }

    public void getList(MovieSort.SortData sortData, int page) {
        catalog().fetchCategoryList(sortData, page, listResult::postValue);
    }

    interface HomeRecCallback {
        void done(List<Movie.Video> videos);
    }

    void getHomeRecList(SourceBean sourceBean, ArrayList<String> ids, HomeRecCallback callback) {
        catalog().fetchHomeRecList(sourceBean, ids, callback::done);
    }

    public void getDetail(String sourceKey, String urlId) {
        catalog().fetchDetail(sourceKey, urlId, detailResult::postValue);
    }

    public void getSearch(String sourceKey, String wd, long requestId) {
        executeSearch(sourceKey, wd, requestId, false, false);
    }

    public void getQuickSearch(String sourceKey, String wd, long requestId) {
        executeSearch(sourceKey, wd, requestId, true, false);
    }

    /** Lightweight cross-site route discovery allowed during Detail preview playback. */
    public void probeRoutes(String sourceKey, String wd, long requestId) {
        executeSearch(sourceKey, wd, requestId, true, true);
    }

    private void executeSearch(String sourceKey, String wd, long requestId,
                               boolean quick, boolean allowDuringPlayback) {
        final int eventType = quick ? RefreshEvent.TYPE_QUICK_SEARCH_RESULT : RefreshEvent.TYPE_SEARCH_RESULT;
        catalog().search(sourceKey, wd, quick, allowDuringPlayback,
                parsed -> EventBus.getDefault().post(new RefreshEvent(eventType, parsed, requestId)));
    }

    /** minSdk-21-safe settable future; set/setException do not require running the placeholder task. */
    private static final class SettableFuture<V> extends FutureTask<V> {
        SettableFuture() {
            super(() -> null);
        }

        boolean complete(V value) {
            if (isDone()) return false;
            set(value);
            return true;
        }

        boolean completeExceptionally(Throwable error) {
            if (isDone()) return false;
            setException(error);
            return true;
        }
    }

    public void getPlay(String sourceKey, String playFlag, String progressKey, String url, String subtitleKey) {
        getPlay(sourceKey, playFlag, progressKey, url, subtitleKey, null);
    }

    public void getPlay(String sourceKey, String playFlag, String progressKey, String url, String subtitleKey,
                        String playbackSessionId) {
        cancelPlay();
        final String requestTag = playbackSessionId == null
                ? "play:" + UUID.randomUUID() : "play:" + playbackSessionId;
        final ExecutorService requestExecutor = AppExecutors.newParsePool("play");
        final SettableFuture<JSONObject> resultFuture = new SettableFuture<>();
        synchronized (playRequestLock) {
            threadPoolGetPlay = requestExecutor;
            playFuture = resultFuture;
            playRequestTag = requestTag;
        }

        requestExecutor.execute(() -> awaitPlayResult(requestExecutor, resultFuture, playbackSessionId));
        SourceBean sourceBean = ApiConfig.get().getSource(sourceKey);
        if (sourceBean == null) {
            resultFuture.complete(null);
            return;
        }
        if (sourceBean.getType() == 4) {
            resolvePlayExtend(requestExecutor, resultFuture, sourceBean.getExt(),
                    resolved -> () -> executePlayRequest(sourceBean, resolved, playFlag, progressKey, url,
                            subtitleKey, playbackSessionId, requestTag));
        } else {
            submitPlayWorker(requestExecutor, resultFuture,
                    () -> executePlayRequest(sourceBean, null, playFlag, progressKey, url,
                            subtitleKey, playbackSessionId, requestTag));
        }
    }

    private JSONObject executePlayRequest(SourceBean sourceBean, String resolvedExtend, String playFlag,
                                          String progressKey, String url, String subtitleKey,
                                          String playbackSessionId, String requestTag) throws Exception {
        if (Thread.currentThread().isInterrupted()) return null;
        JSONObject result = catalog().resolvePlaySync(sourceBean, resolvedExtend, playFlag, url, requestTag);
        if (result != null) {
            if (playbackSessionId != null) result.put(PLAY_SESSION_KEY, playbackSessionId);
            result.put("key", url);
            result.put("proKey", progressKey);
            result.put("subtKey", subtitleKey);
            if (!result.has("flag")) result.put("flag", playFlag);
        }
        return result;
    }

    private interface ExtendContinuation {
        Callable<JSONObject> withExtend(String resolvedExtend);
    }

    private void resolvePlayExtend(ExecutorService executor, SettableFuture<JSONObject> resultFuture,
                                   String extend, ExtendContinuation continuation) {
        FixUrlResolver resolver = catalog().createPlayExtendResolver(5_000L);
        synchronized (playRequestLock) {
            if (threadPoolGetPlay != executor || playFuture != resultFuture) {
                resolver.close();
                return;
            }
            playFixUrlResolver = resolver;
        }
        resolver.resolve(extend, resolved -> {
            synchronized (playRequestLock) {
                if (playFixUrlResolver == resolver) playFixUrlResolver = null;
            }
            resolver.close();
            if (isCurrentPlayRequest(executor, resultFuture)) {
                submitPlayWorker(executor, resultFuture, continuation.withExtend(resolved));
            }
        });
    }

    private void submitPlayWorker(ExecutorService executor, SettableFuture<JSONObject> resultFuture,
                                  Callable<JSONObject> callable) {
        FutureTask<JSONObject> worker = new FutureTask<JSONObject>(callable) {
            @Override
            protected void done() {
                if (isCancelled()) {
                    resultFuture.cancel(false);
                    return;
                }
                try {
                    resultFuture.complete(get());
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    resultFuture.completeExceptionally(interrupted);
                } catch (ExecutionException | CancellationException failure) {
                    resultFuture.completeExceptionally(failure);
                }
            }
        };
        synchronized (playRequestLock) {
            if (threadPoolGetPlay != executor || playFuture != resultFuture || resultFuture.isDone()) {
                worker.cancel(true);
                return;
            }
            playWorkerFuture = worker;
        }
        try {
            executor.execute(worker);
        } catch (RuntimeException rejected) {
            worker.cancel(true);
            resultFuture.completeExceptionally(rejected);
        }
    }

    private void awaitPlayResult(ExecutorService executor, SettableFuture<JSONObject> resultFuture,
                                 String playbackSessionId) {
        try {
            JSONObject value = resultFuture.get(15, TimeUnit.SECONDS);
            if (isCurrentPlayRequest(executor, resultFuture)) playResult.postValue(value);
        } catch (Throwable error) {
            if (isCurrentPlayRequest(executor, resultFuture)) {
                if (playbackSessionId == null) {
                    playResult.postValue(null);
                } else {
                    try {
                        JSONObject failure = new JSONObject();
                        failure.put(PLAY_SESSION_KEY, playbackSessionId);
                        failure.put(PLAY_ERROR_KEY, error.getClass().getSimpleName());
                        playResult.postValue(failure);
                    } catch (Exception jsonError) {
                        LOG.i("echo--getPlay--error-result: " + jsonError.getClass().getSimpleName());
                    }
                }
            }
        } finally {
            resultFuture.cancel(true);
            Future<?> worker = null;
            FixUrlResolver resolver = null;
            synchronized (playRequestLock) {
                if (threadPoolGetPlay == executor && playFuture == resultFuture) {
                    worker = playWorkerFuture;
                    resolver = playFixUrlResolver;
                    threadPoolGetPlay = null;
                    playFuture = null;
                    playWorkerFuture = null;
                    playFixUrlResolver = null;
                    playRequestTag = null;
                }
            }
            if (worker != null) worker.cancel(true);
            if (resolver != null) resolver.close();
            executor.shutdownNow();
        }
    }

    private boolean isCurrentPlayRequest(ExecutorService executor, Future<JSONObject> future) {
        synchronized (playRequestLock) {
            return threadPoolGetPlay == executor && playFuture == future && !future.isCancelled();
        }
    }

    public void cancelPlay() {
        ExecutorService executor;
        Future<JSONObject> future;
        Future<?> worker;
        FixUrlResolver resolver;
        String requestTag;
        synchronized (playRequestLock) {
            executor = threadPoolGetPlay;
            future = playFuture;
            worker = playWorkerFuture;
            resolver = playFixUrlResolver;
            requestTag = playRequestTag;
            threadPoolGetPlay = null;
            playFuture = null;
            playWorkerFuture = null;
            playFixUrlResolver = null;
            playRequestTag = null;
        }
        if (future != null) future.cancel(true);
        if (worker != null) worker.cancel(true);
        if (resolver != null) resolver.close();
        if (requestTag != null) {
            catalog().cancelPlayTag(requestTag);
        }
        if (executor != null) executor.shutdownNow();
    }

    @Override
    protected void onCleared() {
        super.onCleared();
        closeExecutor(threadPoolGetPlay);
    }

    private void closeExecutor(ExecutorService executorService) {
        if (executorService != null) {
            try {
                executorService.shutdownNow();
            } catch (RuntimeException error) {
                Log.e("SourceViewModel", "executor close failed: " + error.getClass().getSimpleName());
            }
        }
    }
}
