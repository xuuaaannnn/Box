package com.github.tvbox.osc.viewmodel;

import android.text.TextUtils;
import android.util.Base64;
import android.util.Log;

import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.github.catvod.crawler.Spider;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.bean.AbsJson;
import com.github.tvbox.osc.bean.AbsSortJson;
import com.github.tvbox.osc.bean.AbsSortXml;
import com.github.tvbox.osc.bean.AbsXml;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.MovieSort;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.core.source.FixUrlResolver;
import com.github.tvbox.osc.util.AppExecutors;
import com.github.tvbox.osc.util.DefaultConfig;
import com.github.tvbox.osc.util.FeatureFlags;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.MD5;
import com.github.tvbox.osc.util.PlaybackResourceGuard;
import com.github.tvbox.osc.util.thunder.Thunder;
import com.github.tvbox.osc.util.urlhttp.OkHttpUtil;
import com.github.tvbox.osc.util.FileUtils;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.AbsCallback;
import com.lzy.okgo.model.Response;
import com.orhanobut.hawk.Hawk;
import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.io.xml.DomDriver;

import org.apache.commons.lang3.BooleanUtils;
import org.greenrobot.eventbus.EventBus;
import org.json.JSONObject;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * @author pj567
 * @date :2020/12/18
 * @description:
 */
public class SourceViewModel extends ViewModel {
    public MutableLiveData<AbsSortXml> sortResult;
    public MutableLiveData<AbsXml> listResult;
    public MutableLiveData<AbsXml> searchResult;
    public MutableLiveData<AbsXml> quickSearchResult;
    public MutableLiveData<AbsXml> detailResult;
    public MutableLiveData<JSONObject> playResult;
    public Gson gson;

    public SourceViewModel() {
        sortResult = new MutableLiveData<>();
        listResult = new MutableLiveData<>();
        searchResult = new MutableLiveData<>();
        quickSearchResult = new MutableLiveData<>();
        detailResult = new MutableLiveData<>();
        playResult = new MutableLiveData<>();
        gson=new Gson();
    }

    public static final ExecutorService spThreadPool = AppExecutors.newSpiderPool("source");

    //homeContent缓存，最多存储5个sourceKey的AbsSortXml对象（多线程安全）
    private static final LinkedHashMap<String, AbsSortXml> sortCache = new LinkedHashMap<String, AbsSortXml>(5, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Entry<String, AbsSortXml> eldest) {
            return size() > 5;
        }
    };

    private static AbsSortXml getSortCache(String key) {
        synchronized (sortCache) {
            return sortCache.get(key);
        }
    }

    private static void putSortCache(String key, AbsSortXml value) {
        if (key == null || value == null) return;
        synchronized (sortCache) {
            sortCache.put(key, value);
        }
    }
    // homeContent
    public void getSort(final String sourceKey) {
        if (PlaybackResourceGuard.isExclusive()) return;
        LOG.i("echo--getSort-start");
        if (sourceKey == null) {
            sortResult.postValue(null);
            return;
        }

        // 优先检查缓存
        AbsSortXml cached = getSortCache(sourceKey);
        if (cached != null) {
            LOG.i("echo--getSort-cached--"+sourceKey);
            int homeRec = Hawk.get(HawkConfig.HOME_REC, 0);
            boolean shouldUseCache = (homeRec != 1) || (cached.videoList != null && !cached.videoList.isEmpty());
            if (shouldUseCache) {
                sortResult.postValue(cached);
                return;
            }
        }

        SourceBean sourceBean = ApiConfig.get().getSource(sourceKey);
        final int type = sourceBean.getType();
        if (type == 3) {
            Runnable waitResponse = new Runnable() {
                @Override
                public void run() {
                    ExecutorService executor = AppExecutors.newSingle("source-home-content");
                    Future<String> future = executor.submit(new Callable<String>() {
                        @Override
                        public String call() throws Exception {
                            Spider sp = ApiConfig.get().getCSP(sourceBean);
                            return sp.homeContent(true);
                        }
                    });
                    String sortJson = null;
                    try {
                        sortJson = future.get(20, TimeUnit.SECONDS);
                    } catch (TimeoutException e) {
                        e.printStackTrace();
                        future.cancel(true);
                    } catch (InterruptedException | ExecutionException e) {
                        e.printStackTrace();
                    } finally {
                        if (sortJson != null) {
                            final AbsSortXml sortXml = sortJson(sortResult, sortJson);
                            if (sortXml != null && Hawk.get(HawkConfig.HOME_REC, 0) == 1) {
                                AbsXml absXml = json(null, sortJson, sourceBean.getKey());
                                if (absXml != null && absXml.movie != null && absXml.movie.videoList != null && absXml.movie.videoList.size() > 0) {
                                    sortXml.videoList = absXml.movie.videoList;
                                    sortResult.postValue(sortXml);
                                    putSortCache(sourceKey, sortXml);
                                } else {
                                    getHomeRecList(sourceBean, null, new HomeRecCallback() {
                                        @Override
                                        public void done(List<Movie.Video> videos) {
                                            sortXml.videoList = videos;
                                            sortResult.postValue(sortXml);
                                            putSortCache(sourceKey, sortXml);
                                        }
                                    });
                                }
                            } else {
                                sortResult.postValue(sortXml);
                                putSortCache(sourceKey, sortXml);
                            }
                        } else {
                            sortResult.postValue(null);
                        }
                        try {
                            executor.shutdown();
                        } catch (Throwable th) {
                            th.printStackTrace();
                        }
                    }
                }
            };
            spThreadPool.execute(waitResponse);
        } else if (type == 0 || type == 1) {
            OkGo.<String>get(sourceBean.getApi())
                    .tag(sourceBean.getKey() + "_sort")
                    .execute(new AbsCallback<String>() {
                        @Override
                        public String convertResponse(okhttp3.Response response) throws Throwable {
                            if (response.body() != null) {
                                return response.body().string();
                            } else {
                                throw new IllegalStateException("网络请求错误");
                            }
                        }

                        @Override
                        public void onSuccess(Response<String> response) {
                            AbsSortXml sortXml = null;
                            if (type == 0) {
                                String xml = response.body();
                                sortXml = sortXml(sortResult, xml);
                            } else if (type == 1) {
                                String json = response.body();
                                sortXml = sortJson(sortResult, json);
                            }
                            if (sortXml != null && Hawk.get(HawkConfig.HOME_REC, 0) == 1 && sortXml.list != null && sortXml.list.videoList != null && sortXml.list.videoList.size() > 0) {
                                ArrayList<String> ids = new ArrayList<>();
                                for (Movie.Video vod : sortXml.list.videoList) {
                                    ids.add(vod.id);
                                }
                                final AbsSortXml finalSortXml = sortXml;
                                getHomeRecList(sourceBean, ids, new HomeRecCallback() {
                                    @Override
                                    public void done(List<Movie.Video> videos) {
                                        finalSortXml.videoList = videos;
                                        sortResult.postValue(finalSortXml);
                                        putSortCache(sourceKey, finalSortXml);
                                    }
                                });
                            } else {
                                sortResult.postValue(sortXml);
                                putSortCache(sourceKey, sortXml);
                            }
                        }

                        @Override
                        public void onError(Response<String> response) {
                            super.onError(response);
                            sortResult.postValue(null);
                        }
                    });
        } else if (type == 4) {
            resolveExtend(sourceBean.getExt(), extend -> {
            OkGo.<String>get(sourceBean.getApi())
                    .tag(sourceBean.getKey() + "_sort")
                    .params("filter", "true")
                    .params("extend", extend)
                    .execute(new AbsCallback<String>() {
                        @Override
                        public String convertResponse(okhttp3.Response response) throws Throwable {
                            if (response.body() != null) {
                                return response.body().string();
                            } else {
                                throw new IllegalStateException("网络请求错误");
                            }
                        }

                        @Override
                        public void onSuccess(Response<String> response) {
                            String sortJson = response.body();
                            if (sortJson != null) {
                                final AbsSortXml sortXml = sortJson(sortResult, sortJson);
                                if (sortXml != null && Hawk.get(HawkConfig.HOME_REC, 0) == 1) {
                                    AbsXml absXml = json(null, sortJson, sourceBean.getKey());
                                    if (absXml != null && absXml.movie != null && absXml.movie.videoList != null && absXml.movie.videoList.size() > 0) {
                                        sortXml.videoList = absXml.movie.videoList;
                                        sortResult.postValue(sortXml);
                                        putSortCache(sourceKey, sortXml);
                                    } else {
                                        getHomeRecList(sourceBean, null, new HomeRecCallback() {
                                            @Override
                                            public void done(List<Movie.Video> videos) {
                                                sortXml.videoList = videos;
                                                sortResult.postValue(sortXml);
                                                putSortCache(sourceKey, sortXml);
                                            }
                                        });
                                    }
                                } else {
                                    sortResult.postValue(sortXml);
                                    putSortCache(sourceKey, sortXml);
                                }
                            } else {
                                sortResult.postValue(null);
                            }
                        }

                        @Override
                        public void onError(Response<String> response) {
                            super.onError(response);
                            sortResult.postValue(null);
                        }
                    });
            });
        } else {
            sortResult.postValue(null);
        }
    }

    // categoryContent
    public void getList(MovieSort.SortData sortData, int page) {
        if (PlaybackResourceGuard.isExclusive()) return;
        SourceBean homeSourceBean = ApiConfig.get().getHomeSourceBean();
        int type = homeSourceBean.getType();
        if (type == 3) {
            spThreadPool.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        Spider sp = ApiConfig.get().getCSP(homeSourceBean);
                        json(listResult, sp.categoryContent(sortData.id, page + "", true, sortData.filterSelect), homeSourceBean.getKey());
                    } catch (Throwable th) {
                        th.printStackTrace();
                        listResult.postValue(null);
                    }
                }
            });
        } else if (type == 0 || type == 1) {
            OkGo.<String>get(homeSourceBean.getApi())
                    .tag(homeSourceBean.getApi())
                    .params("ac", type == 0 ? "videolist" : "detail")
                    .params("t", sortData.id)
                    .params("pg", page)
                    .params(sortData.filterSelect)
                    .params("f", (sortData.filterSelect == null || sortData.filterSelect.size() <= 0) ? "" : new JSONObject(sortData.filterSelect).toString())
                    .execute(new AbsCallback<String>() {

                        @Override
                        public String convertResponse(okhttp3.Response response) throws Throwable {
                            if (response.body() != null) {
                                return response.body().string();
                            } else {
                                throw new IllegalStateException("网络请求错误");
                            }
                        }

                        @Override
                        public void onSuccess(Response<String> response) {
                            if (type == 0) {
                                String xml = response.body();
                                xml(listResult, xml, homeSourceBean.getKey());
                            } else {
                                String json = response.body();
                                json(listResult, json, homeSourceBean.getKey());
                            }
                        }

                        @Override
                        public void onError(Response<String> response) {
                            super.onError(response);
                            listResult.postValue(null);
                        }
                    });
        } else if (type == 4) {
            String ext = "";
            if (sortData.filterSelect != null && sortData.filterSelect.size() > 0) {
                try {
                    LOG.i(new JSONObject(sortData.filterSelect).toString());
                    ext = Base64.encodeToString(new JSONObject(sortData.filterSelect).toString().getBytes("UTF-8"), Base64.DEFAULT | Base64.NO_WRAP);
                    LOG.i(ext);
                } catch (UnsupportedEncodingException e) {
                    e.printStackTrace();
                }
            }
            OkGo.<String>get(homeSourceBean.getApi())
                    .tag(homeSourceBean.getApi())
                    .params("ac", "detail")
                    .params("filter", "true")
                    .params("t", sortData.id)
                    .params("pg", page)
                    .params("ext", ext)
                    .execute(new AbsCallback<String>() {
                        @Override
                        public String convertResponse(okhttp3.Response response) throws Throwable {
                            if (response.body() != null) {
                                return response.body().string();
                            } else {
                                throw new IllegalStateException("网络请求错误");
                            }
                        }

                        @Override
                        public void onSuccess(Response<String> response) {
                            String json = response.body();
                            LOG.i(json);
                            json(listResult, json, homeSourceBean.getKey());
                        }

                        @Override
                        public void onError(Response<String> response) {
                            super.onError(response);
                            listResult.postValue(null);
                        }
                    });
        } else {
            listResult.postValue(null);
        }
    }

    interface HomeRecCallback {
        void done(List<Movie.Video> videos);
    }

    //    homeVideoContent
    void getHomeRecList(SourceBean sourceBean, ArrayList<String> ids, HomeRecCallback callback) {
        int type = sourceBean.getType();
        if (type == 3) {
            Runnable waitResponse = new Runnable() {
                @Override
                public void run() {
                    ExecutorService executor = AppExecutors.newSingle("source-home-video");
                    Future<String> future = executor.submit(new Callable<String>() {
                        @Override
                        public String call() throws Exception {
                            Spider sp = ApiConfig.get().getCSP(sourceBean);
                            return sp.homeVideoContent();
                        }
                    });
                    String sortJson = null;
                    try {
                        sortJson = future.get(15, TimeUnit.SECONDS);
                    } catch (TimeoutException e) {
                        e.printStackTrace();
                        future.cancel(true);
                    } catch (InterruptedException | ExecutionException e) {
                        e.printStackTrace();
                    } finally {
                        if (sortJson != null) {
                            AbsXml absXml = json(null, sortJson, sourceBean.getKey());
                            if (absXml != null && absXml.movie != null && absXml.movie.videoList != null) {
                                callback.done(absXml.movie.videoList);
                            } else {
                                callback.done(null);
                            }
                        } else {
                            callback.done(null);
                        }
                        try {
                            executor.shutdown();
                        } catch (Throwable th) {
                            th.printStackTrace();
                        }
                    }
                }
            };
            spThreadPool.execute(waitResponse);
        } else if (type == 0 || type == 1) {
            OkGo.<String>get(sourceBean.getApi())
                    .tag("detail")
                    .params("ac", sourceBean.getType() == 0 ? "videolist" : "detail")
                    .params("ids", TextUtils.join(",", ids))
                    .execute(new AbsCallback<String>() {

                        @Override
                        public String convertResponse(okhttp3.Response response) throws Throwable {
                            if (response.body() != null) {
                                return response.body().string();
                            } else {
                                throw new IllegalStateException("网络请求错误");
                            }
                        }

                        @Override
                        public void onSuccess(Response<String> response) {
                            AbsXml absXml;
                            if (sourceBean.getType() == 0) {
                                String xml = response.body();
                                absXml = xml(null, xml, sourceBean.getKey());
                            } else {
                                String json = response.body();
                                absXml = json(null, json, sourceBean.getKey());
                            }
                            if (absXml != null && absXml.movie != null && absXml.movie.videoList != null) {
                                callback.done(absXml.movie.videoList);
                            } else {
                                callback.done(null);
                            }
                        }

                        @Override
                        public void onError(Response<String> response) {
                            super.onError(response);
                            callback.done(null);
                        }
                    });
        } else {
            callback.done(null);
        }
    }

    // detailContent
    public void getDetail(String sourceKey, String urlid) {

        if (urlid.startsWith("push://") && ApiConfig.get().getSource("push_agent") != null) {
            String pushUrl = urlid.substring(7);
            if (pushUrl.startsWith("b64:")) {
                try {
                    pushUrl = new String(Base64.decode(pushUrl.substring(4), Base64.DEFAULT | Base64.URL_SAFE | Base64.NO_WRAP), "UTF-8");
                } catch (UnsupportedEncodingException e) {
                    e.printStackTrace();
                }
            } else {
                pushUrl = URLDecoder.decode(pushUrl);
            }
            sourceKey = "push_agent";
            urlid = pushUrl;
        }
        String id = urlid;
    
        SourceBean sourceBean = ApiConfig.get().getSource(sourceKey);
        if (sourceBean == null) {
            detailResult.postValue(null);
            Log.e("sourceBean", "get sourceBean got null, this should not be happended, maybe apiconfig get from http failed and use cache, sourceKey is " + sourceKey);
            return;
        }
        int type = sourceBean.getType();
        if (type == 3) {
            spThreadPool.execute(new Runnable() {
                @Override
                public void run() {
                    ExecutorService executor = AppExecutors.newSingle("source-detail");
                    Future<String> future = executor.submit(new Callable<String>() {
                        @Override
                        public String call() {
                            Spider sp = ApiConfig.get().getCSP(sourceBean);
                            List<String> ids = new ArrayList<>();
                            ids.add(id);
                            try {
                                return sp.detailContent(ids);
                            } catch (Exception e) {
                                LOG.i("echo--getDetail--error: " + e.getMessage());
                                return "";
                            }
                        }
                    });

                    String json = null;
                    try {
                        json = future.get(15, TimeUnit.SECONDS);
                        LOG.i("echo--getDetail--result:" + json);
                    } catch (TimeoutException e) {
                        LOG.i("echo--getDetail--timeout");
                        future.cancel(true);
                    } catch (Exception e) {
                        LOG.i("echo--getDetail--error: " + e.getMessage());
                    } finally {
                        json(detailResult, json, sourceBean.getKey());
                        executor.shutdown();
                    }
                }
            });
        } else if (type == 0 || type == 1|| type == 4) {
            resolveExtend(sourceBean.getExt(), extend -> {
            OkGo.<String>get(sourceBean.getApi())
                    .tag("detail")
                    .params("ac", type == 0 ? "videolist" : "detail")
                    .params("ids", id)
                    .params("extend", extend)
                    .execute(new AbsCallback<String>() {

                        @Override
                        public String convertResponse(okhttp3.Response response) throws Throwable {
                            if (response.body() != null) {
                                return response.body().string();
                            } else {
                                throw new IllegalStateException("网络请求错误");
                            }
                        }

                        @Override
                        public void onSuccess(Response<String> response) {
                            if (type == 0) {
                                String xml = response.body();
                                xml(detailResult, xml, sourceBean.getKey());
                            } else {
                                String json = response.body();
                                LOG.i(json);
                                json(detailResult, json, sourceBean.getKey());
                            }
                        }

                        @Override
                        public void onError(Response<String> response) {
                            super.onError(response);
                            json(detailResult, "", sourceBean.getKey());
                        }
                    });
            });
        } else {
            detailResult.postValue(null);
        }
    }

    // searchContent
    public void getSearch(String sourceKey, String wd, long requestId) {
        if (PlaybackResourceGuard.isExclusive()) return;
        SourceBean sourceBean = ApiConfig.get().getSource(sourceKey);
        int type = sourceBean.getType();
        if (type == 3) {
            try {
                Spider sp = ApiConfig.get().getCSP(sourceBean);
                String search = sp.searchContent(wd, false);
                if (!TextUtils.isEmpty(search)) {
                    json(searchResult, search, sourceBean.getKey(), requestId);
                } else {
                    json(searchResult, "", sourceBean.getKey(), requestId);
                }
            } catch (Throwable th) {
                th.printStackTrace();
                json(searchResult, "", sourceBean.getKey(), requestId);
            }
        } else if (type == 0 || type == 1) {
            OkGo.<String>get(sourceBean.getApi())
                    .params("wd", wd)
                    .params(type == 1 ? "ac" : null, type == 1 ? "detail" : null)
                    .tag("search")
                    .execute(new AbsCallback<String>() {
                        @Override
                        public String convertResponse(okhttp3.Response response) throws Throwable {
                            if (response.body() != null) {
                                return response.body().string();
                            } else {
                                throw new IllegalStateException("网络请求错误");
                            }
                        }

                        @Override
                        public void onSuccess(Response<String> response) {
                            if (type == 0) {
                                String xml = response.body();
                                xml(searchResult, xml, sourceBean.getKey(), requestId);
                            } else {
                                String json = response.body();
                                json(searchResult, json, sourceBean.getKey(), requestId);
                            }
                        }

                        @Override
                        public void onError(Response<String> response) {
                            super.onError(response);
                            // searchResult.postValue(null);
                            EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_SEARCH_RESULT, null, requestId));
                        }
                    });
        } else if (type == 4) {
            OkGo.<String>get(sourceBean.getApi())
                    .params("wd", wd)
                    .params("ac", "detail")
                    .params("quick", "false")
                    .tag("search")
                    .execute(new AbsCallback<String>() {
                        @Override
                        public String convertResponse(okhttp3.Response response) throws Throwable {
                            if (response.body() != null) {
                                return response.body().string();
                            } else {
                                throw new IllegalStateException("网络请求错误");
                            }
                        }

                        @Override
                        public void onSuccess(Response<String> response) {
                            String json = response.body();
                            json(searchResult, json, sourceBean.getKey(), requestId);
                        }

                        @Override
                        public void onError(Response<String> response) {
                            super.onError(response);
                            EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_SEARCH_RESULT, null, requestId));
                        }
                    });
        } else {
            EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_SEARCH_RESULT, null, requestId));
        }
    }

    // searchContent
    public void getQuickSearch(String sourceKey, String wd, long requestId) {
        if (PlaybackResourceGuard.isExclusive()) return;
        SourceBean sourceBean = ApiConfig.get().getSource(sourceKey);
        int type = sourceBean.getType();
        if (type == 3) {
            try {
                Spider sp = ApiConfig.get().getCSP(sourceBean);
                json(quickSearchResult, sp.searchContent(wd, true), sourceBean.getKey(), requestId);
            } catch (Throwable th) {
                th.printStackTrace();
                json(quickSearchResult, "", sourceBean.getKey(), requestId);
            }
        } else if (type == 0 || type == 1) {
            OkGo.<String>get(sourceBean.getApi())
                    .params("wd", wd)
                    .params(type == 1 ? "ac" : null, type == 1 ? "detail" : null)
                    .tag("quick_search")
                    .execute(new AbsCallback<String>() {
                        @Override
                        public String convertResponse(okhttp3.Response response) throws Throwable {
                            if (response.body() != null) {
                                return response.body().string();
                            } else {
                                throw new IllegalStateException("网络请求错误");
                            }
                        }

                        @Override
                        public void onSuccess(Response<String> response) {
                            if (type == 0) {
                                String xml = response.body();
                                xml(quickSearchResult, xml, sourceBean.getKey(), requestId);
                            } else {
                                String json = response.body();
                                json(quickSearchResult, json, sourceBean.getKey(), requestId);
                            }
                        }

                        @Override
                        public void onError(Response<String> response) {
                            super.onError(response);
                            // quickSearchResult.postValue(null);
                            EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_QUICK_SEARCH_RESULT, null, requestId));
                        }
                    });
        } else if (type == 4) {
            OkGo.<String>get(sourceBean.getApi())
                    .params("wd", wd)
                    .params("ac", "detail")
                    .params("quick", "true")
                    .tag("quick_search")
                    .execute(new AbsCallback<String>() {
                        @Override
                        public String convertResponse(okhttp3.Response response) throws Throwable {
                            if (response.body() != null) {
                                return response.body().string();
                            } else {
                                throw new IllegalStateException("网络请求错误");
                            }
                        }

                        @Override
                        public void onSuccess(Response<String> response) {
                            String json = response.body();
                            json(quickSearchResult, json, sourceBean.getKey(), requestId);
                        }

                        @Override
                        public void onError(Response<String> response) {
                            super.onError(response);
                            EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_QUICK_SEARCH_RESULT, null, requestId));
                        }
                    });
        } else {
            EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_QUICK_SEARCH_RESULT, null, requestId));
        }
    }

    // playerContent
    public static final String PLAY_SESSION_KEY = "__playSessionId";
    public static final String PLAY_ERROR_KEY = "__playError";
    private final Object playRequestLock = new Object();
    private ExecutorService threadPoolGetPlay;
    private Future<JSONObject> playFuture;
    private Future<?> playWorkerFuture;
    private FixUrlResolver playFixUrlResolver;

    /** minSdk-21-safe settable future; set/setException do not require running the placeholder task. */
    private static final class SettableFuture<V> extends FutureTask<V> {
        SettableFuture() {
            super(new Callable<V>() {
                @Override public V call() { return null; }
            });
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
    private String playRequestTag;

    public void getPlay(String sourceKey, String playFlag, String progressKey, String url, String subtitleKey) {
        getPlay(sourceKey, playFlag, progressKey, url, subtitleKey, null);
    }

    public void getPlay(String sourceKey, String playFlag, String progressKey, String url, String subtitleKey,
                        String playbackSessionId) {
        cancelPlay();
        final String requestTag = playbackSessionId == null
                ? "play:" + java.util.UUID.randomUUID() : "play:" + playbackSessionId;
        final ExecutorService requestExecutor = AppExecutors.newParsePool("play");
        final SettableFuture<JSONObject> resultFuture = new SettableFuture<>();
        synchronized (playRequestLock) {
            threadPoolGetPlay = requestExecutor;
            playFuture = resultFuture;
            playRequestTag = requestTag;
        }

        // The overall 15 second wait starts before extend resolution, so the existing 5 second
        // extend fallback remains inside (not additional to) the play-request deadline.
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
        int type = sourceBean.getType();
        JSONObject result = null;
        if (type == 3) {
            Spider sp = ApiConfig.get().getCSP(sourceBean);
            String json = sp.playerContent(playFlag, url, ApiConfig.get().getVipParseFlags());
            result = new JSONObject(json);
        } else if (type == 0 || type == 1) {
            result = new JSONObject();
            String playUrl = sourceBean.getPlayerUrl().trim();
            String resolvedUrl = resolveKnownShareUrl(url, requestTag + "_share");
            boolean parse = DefaultConfig.isVideoFormat(resolvedUrl) && playUrl.isEmpty();
            result.put("parse", BooleanUtils.toInteger(!parse));
            result.put("url", resolvedUrl);
            result.put("playUrl", playUrl);
        } else if (type == 4) {
            try (okhttp3.Response response = OkGo.<String>get(sourceBean.getApi()).params("play", url)
                    .params("flag", playFlag).params("extend", resolvedExtend).tag(requestTag).execute()) {
                if (response.body() == null) throw new java.io.IOException("empty play response");
                result = new JSONObject(response.body().string());
            }
        }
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
        FixUrlResolver resolver = new FixUrlResolver(spThreadPool,
                AppExecutors.newSingle("fix-url-wait"), AppExecutors.newSingleScheduled("fix-url-timeout"),
                5000, this::loadFixUrl);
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
            @Override protected void done() {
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
                    // Never read/cancel B's fields from A's late finally after A -> B.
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
            OkGo.getInstance().cancelTag(requestTag);
            OkGo.getInstance().cancelTag(requestTag + "_share");
        }
        if (executor != null) executor.shutdownNow();
    }

    private String resolveKnownShareUrl(String url, String requestTag) {
        if (TextUtils.isEmpty(url) || DefaultConfig.isVideoFormat(url) || !url.contains("/share/")) return url;
        try {
            String html;
            try (okhttp3.Response response = OkGo.<String>get(url)
                    .headers("User-Agent", "Mozilla/5.0")
                    .tag(requestTag)
                    .execute()) {
                if (response.body() == null) return url;
                html = response.body().string();
            }
            String direct = findFirstGroup(html,
                    "playlist\\s*=\\s*'\\[\\{\\\"url\\\":\\\"([^\\\"]+)\\\"\\}\\]'",
                    "main\\s*=\\s*\\\"([^\\\"]+\\.m3u8[^\\\"]*)\\\"",
                    "mp4\\s*=\\s*\\\"([^\\\"]+\\.mp4[^\\\"]*)\\\"");
            if (TextUtils.isEmpty(direct)) return url;
            direct = direct.replace("\\/", "/").trim();
            String resolved = toAbsoluteUrl(url, direct);
            LOG.i("echo--resolveKnownShareUrl: resolved=" + !TextUtils.isEmpty(resolved));
            return TextUtils.isEmpty(resolved) ? url : resolved;
        } catch (Throwable th) {
            LOG.i("echo--resolveKnownShareUrl--error: " + th.getClass().getSimpleName());
            return url;
        }
    }

    private String findFirstGroup(String text, String... patterns) {
        if (TextUtils.isEmpty(text)) return "";
        for (String pattern : patterns) {
            java.util.regex.Matcher matcher = java.util.regex.Pattern.compile(pattern).matcher(text);
            if (matcher.find()) return matcher.group(1);
        }
        return "";
    }

    private String toAbsoluteUrl(String base, String url) {
        try {
            if (TextUtils.isEmpty(url)) return "";
            if (url.startsWith("//")) return "https:" + url;
            return java.net.URI.create(base).resolve(url).toString();
        } catch (Throwable th) {
            return url;
        }
    }
    private static final int EXTEND_CACHE_MAX_ENTRIES = 128;
    private static final LinkedHashMap<String, String> extendCache =
            new LinkedHashMap<String, String>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > EXTEND_CACHE_MAX_ENTRIES;
                }
            };

    private static String getExtendCache(String key) {
        synchronized (extendCache) {
            return extendCache.get(key);
        }
    }

    private static void putExtendCacheIfAbsent(String key, String value) {
        if (key == null || value == null) return;
        synchronized (extendCache) {
            if (!extendCache.containsKey(key)) {
                extendCache.put(key, value);
            }
        }
    }

    private void resolveExtend(String extend, FixUrlResolver.Callback callback) {
        final FixUrlResolver resolver = new FixUrlResolver(spThreadPool,
                AppExecutors.newSingle("extend-wait"), AppExecutors.newSingleScheduled("extend-timeout"),
                5000, this::loadFixUrl);
        try {
            resolver.resolve(extend, value -> {
                try {
                    callback.onResolved(value);
                } finally {
                    resolver.close();
                }
            });
        } catch (RuntimeException error) {
            resolver.close();
            throw error;
        }
    }

    /** Runs only on FixUrlResolver's borrowed I/O worker; never waits on the click/UI thread. */
    private String loadFixUrl(final String extend) {
        if (extend == null || !extend.startsWith("http")) return extend;
        final String key = MD5.string2MD5(extend);
        String cached = getExtendCache(key);
        if (cached != null) {
            LOG.i("echo-getFixUrl Cache");
            return cached;
        }
        LOG.i("echo-getFixUrl load");
        String result = extend;
        if (extend.startsWith("http://127.0.0.1")) {
            String path = extend.replaceAll("^http.+/file/", FileUtils.getRootPath() + "/");
            path = path.replaceAll("localhost/", "/");
            result = tryMinifyJson(FileUtils.readFileToString(path, "UTF-8"));
            putExtendCacheIfAbsent(key, result);
        } else {
            result = OkHttpUtil.string(extend, null);
            if (result == null || result.isEmpty()) return extend;
            result = tryMinifyJson(result);
            putExtendCacheIfAbsent(key, result);
        }
        return result;
    }

    private String tryMinifyJson(String raw) {
        try {
            raw = raw.trim();
            JsonElement jsonElement = JsonParser.parseString(raw);
            return gson.toJson(jsonElement);
        } catch (Exception e) {
            return raw;
        }

    }

    private MovieSort.SortFilter getSortFilter(JsonObject obj) {
        String key = obj.get("key").getAsString();
        String name = obj.get("name").getAsString();
        JsonArray kv = obj.getAsJsonArray("value");
        LinkedHashMap<String, String> values = new LinkedHashMap<>();
        for (JsonElement ele : kv) {
            JsonObject ele_obj = ele.getAsJsonObject();
            String values_key=ele_obj.has("n")?ele_obj.get("n").getAsString():"";
            String values_value=ele_obj.has("v")?ele_obj.get("v").getAsString():"";
            values.put(values_key, values_value);
        }
        MovieSort.SortFilter filter = new MovieSort.SortFilter();
        filter.key = key;
        filter.name = name;
        filter.values = values;
        return filter;
    }

    private AbsSortXml sortJson(MutableLiveData<AbsSortXml> result, String json) {
        try {
            JsonObject obj = JsonParser.parseString(json).getAsJsonObject();
            AbsSortJson sortJson = gson.fromJson(obj, new TypeToken<AbsSortJson>() {
            }.getType());
            AbsSortXml data = sortJson.toAbsSortXml();
            try {
                if (obj.has("filters")) {
                    LinkedHashMap<String, ArrayList<MovieSort.SortFilter>> sortFilters = new LinkedHashMap<>();
                    JsonObject filters = obj.getAsJsonObject("filters");
                    for (String key : filters.keySet()) {
                        ArrayList<MovieSort.SortFilter> sortFilter = new ArrayList<>();
                        JsonElement one = filters.get(key);
                        if (one.isJsonObject()) {
                            sortFilter.add(getSortFilter(one.getAsJsonObject()));
                        } else {
                            for (JsonElement ele : one.getAsJsonArray()) {
                                sortFilter.add(getSortFilter(ele.getAsJsonObject()));
                            }
                        }
                        sortFilters.put(key, sortFilter);
                    }
                    for (MovieSort.SortData sort : data.classes.sortList) {
                        if (sortFilters.containsKey(sort.id) && sortFilters.get(sort.id) != null) {
                            sort.filters = sortFilters.get(sort.id);
                        }
                    }
                }
            } catch (RuntimeException error) {
                // Filters are optional; retain the parsed categories and expose a non-sensitive diagnostic.
                Log.e("SourceViewModel", "optional sort filters ignored: " + error.getClass().getSimpleName());
            }
            return data;
        } catch (Exception e) {
            return null;
        }
    }

    private AbsSortXml sortXml(MutableLiveData<AbsSortXml> result, String xml) {
        try {
            XStream xstream = new XStream(new DomDriver());//创建Xstram对象
            xstream.autodetectAnnotations(true);
            xstream.processAnnotations(AbsSortXml.class);
            xstream.ignoreUnknownElements();
            xstream.allowTypes(new Class[]{AbsSortXml.class});
            AbsSortXml data = (AbsSortXml) xstream.fromXML(xml);
            for (MovieSort.SortData sort : data.classes.sortList) {
                if (sort.filters == null) {
                    sort.filters = new ArrayList<>();
                }
            }
            return data;
        } catch (Exception e) {
            return null;
        }
    }

    private void absXml(AbsXml data, String sourceKey) {
        if (data.movie != null && data.movie.videoList != null) {
            for (Movie.Video video : data.movie.videoList) {
                if (video.urlBean != null && video.urlBean.infoList != null) {
                    for (Movie.Video.UrlBean.UrlInfo urlInfo : video.urlBean.infoList) {
                        String[] str = null;
                        if (urlInfo.urls.contains("#")) {
                            str = urlInfo.urls.split("#");
                        } else {
                            str = new String[]{urlInfo.urls};
                        }
                        List<Movie.Video.UrlBean.UrlInfo.InfoBean> infoBeanList = new ArrayList<>();
//                        for (String s : str) {
//                            if (s.contains("$")) {
//                                String[] ss = s.split("\\$");
//                                if (ss.length >= 2) {
//                                    infoBeanList.add(new Movie.Video.UrlBean.UrlInfo.InfoBean(ss[0], ss[1]));
//                                }
//                                //infoBeanList.add(new Movie.Video.UrlBean.UrlInfo.InfoBean(s.substring(0, s.indexOf("$")), s.substring(s.indexOf("$") + 1)));
//                            }
//                        }
                        for (String s : str) {
                            String[] ss = s.split("\\$");
                            if (ss.length > 0) {
                                if (ss.length >= 2) {
                                    infoBeanList.add(new Movie.Video.UrlBean.UrlInfo.InfoBean(ss[0], ss[1]));
                                } else {
                                    infoBeanList.add(new Movie.Video.UrlBean.UrlInfo.InfoBean((infoBeanList.size() + 1) + "", ss[0]));
                                }
                            }
                        }
                        urlInfo.beanList = infoBeanList;
                    }
                }
                if (video.sourceKey == null)
                    video.sourceKey = sourceKey;
            }
        }
    }

    private AbsXml checkPush(AbsXml data) {
        if (data.movie != null && data.movie.videoList != null && data.movie.videoList.size() > 0) {
            Movie.Video video = data.movie.videoList.get(0);
            if (video != null && video.urlBean != null && video.urlBean.infoList != null && video.urlBean.infoList.size() > 0) {
                for (int i = 0; i < video.urlBean.infoList.size(); i++) {
                    Movie.Video.UrlBean.UrlInfo urlinfo = video.urlBean.infoList.get(i);
                    if (urlinfo != null && urlinfo.beanList != null && !urlinfo.beanList.isEmpty()) {
                        for (Movie.Video.UrlBean.UrlInfo.InfoBean infoBean : urlinfo.beanList) {
                            if (infoBean.url.startsWith("push://")) {
                                String pushUrl = infoBean.url.substring(7);
                                if (pushUrl.startsWith("b64:")) {
                                    try {
                                        pushUrl = new String(Base64.decode(pushUrl.substring(4), Base64.DEFAULT | Base64.URL_SAFE | Base64.NO_WRAP), "UTF-8");
                                    } catch (UnsupportedEncodingException e) {
                                        e.printStackTrace();
                                    }
                                } else {
                                    pushUrl = URLDecoder.decode(pushUrl);
                                }

                                final AbsXml[] resData = {null};

                                final CountDownLatch countDownLatch = new CountDownLatch(1);
                                ExecutorService threadPool = AppExecutors.newSingle("source-push-agent");
                                String finalPushUrl = pushUrl;
                                threadPool.execute(new Runnable() {
                                    @Override
                                    public void run() {
                                        SourceBean sb = ApiConfig.get().getSource("push_agent");
                                        if (sb == null) {
                                            countDownLatch.countDown();
                                            return;
                                        }
                                        if (sb.getType() == 4) {
                                            OkGo.<String>get(sb.getApi())
                                                    .tag("detail")
                                                    .params("ac", "detail")
                                                    .params("ids", finalPushUrl)
                                                    .execute(new AbsCallback<String>() {
                                                        @Override
                                                        public String convertResponse(okhttp3.Response response) throws Throwable {
                                                            if (response.body() != null) {
                                                                return response.body().string();
                                                            } else {
                                                                return "";
                                                            }
                                                        }

                                                        @Override
                                                        public void onSuccess(Response<String> response) {
                                                            String res = response.body();
                                                            if (!TextUtils.isEmpty(res)) {
                                                                try {
                                                                    AbsJson absJson = gson.fromJson(res, new TypeToken<AbsJson>() {
                                                                    }.getType());
                                                                    resData[0] = absJson.toAbsXml();
                                                                    absXml(resData[0], sb.getKey());
                                                                } catch (Exception e) {
                                                                    e.printStackTrace();
                                                                }
                                                            }
                                                            countDownLatch.countDown();
                                                        }

                                                        @Override
                                                        public void onError(Response<String> response) {
                                                            super.onError(response);
                                                            countDownLatch.countDown();
                                                        }
                                                    });
                                        } else {
                                            try {
                                                Spider sp = ApiConfig.get().getCSP(sb);
                                                //   ApiConfig.get().setPlayJarKey(sb.getJar());
                                                List<String> ids = new ArrayList<>();
                                                ids.add(finalPushUrl);
                                                String res = sp.detailContent(ids);
                                                if (!TextUtils.isEmpty(res)) {
                                                    try {
                                                        AbsJson absJson = gson.fromJson(res, new TypeToken<AbsJson>() {
                                                        }.getType());
                                                        resData[0] = absJson.toAbsXml();
                                                        absXml(resData[0], sb.getKey());
                                                    } catch (Exception e) {
                                                        e.printStackTrace();
                                                    }
                                                }
                                            } catch (Throwable th) {
                                                th.printStackTrace();
                                            }
                                            countDownLatch.countDown();
                                        }
                                    }
                                });
                                try {
                                    countDownLatch.await(15, TimeUnit.SECONDS);
                                } catch (InterruptedException e) {
                                    Thread.currentThread().interrupt();
                                } finally {
                                    threadPool.shutdownNow();
                                }
                                if (resData[0] != null) {
                                    AbsXml res = resData[0];
                                    if (res.movie != null && res.movie.videoList != null && res.movie.videoList.size() > 0) {
                                        Movie.Video resVideo = res.movie.videoList.get(0);
                                        if (resVideo != null && resVideo.urlBean != null && resVideo.urlBean.infoList != null && resVideo.urlBean.infoList.size() > 0) {
                                            if (urlinfo.beanList.size() == 1) {
                                                video.urlBean.infoList.remove(i);
                                            } else {
                                                urlinfo.beanList.remove(infoBean);
                                            }
                                            for (Movie.Video.UrlBean.UrlInfo resUrlinfo : resVideo.urlBean.infoList) {
                                                if (resUrlinfo != null && resUrlinfo.beanList != null && !resUrlinfo.beanList.isEmpty()) {
                                                    video.urlBean.infoList.add(resUrlinfo);
                                                }
                                            }
                                            video.sourceKey = "push_agent";
                                            return data;
                                        }
                                    }
                                }
                                infoBean.name = "解析失败 >>> " + infoBean.name;
                            }
                        }
                    }
                }
            }
        }
        return data;
    }

    public void checkThunder(AbsXml data, int index) {
        if (!FeatureFlags.isThunderEnabled()) {
            if (index == 0) detailResult.postValue(data);
            return;
        }

        boolean thunderParse = false;
        if (data.movie != null && data.movie.videoList != null && data.movie.videoList.size() == 1) {
            Movie.Video video = data.movie.videoList.get(0);
            if (video != null && video.urlBean != null && video.urlBean.infoList != null) {
            	boolean hasThunder=false;
                thunderLoop:
                for (int idx=0;idx<video.urlBean.infoList.size();idx++) {
                    Movie.Video.UrlBean.UrlInfo urlInfo = video.urlBean.infoList.get(idx);
                    for (Movie.Video.UrlBean.UrlInfo.InfoBean infoBean : urlInfo.beanList) {
                        if(Thunder.isSupportUrl(infoBean.url)){
                            hasThunder=true;
                            break thunderLoop;
                        }
                    }
                }
                if (hasThunder) {
                    thunderParse = true;
                    Thunder.parse(App.getInstance(), video.urlBean, new Thunder.ThunderCallback() {
                        @Override
                        public void status(int code, String info) {
                            if (code >= 0) {
                                LOG.i(info);
                            } else {
                                video.urlBean.infoList.get(0).beanList.get(0).name = info;
                                detailResult.postValue(data);
                            }
                        }

                        @Override
                        public void list(Map<Integer, String> urlMap) {
                            for (int key : urlMap.keySet()) {
                                String playList=urlMap.get(key);
                                video.urlBean.infoList.get(key).urls = playList;
                                String[] str = playList.split("#");
                                List<Movie.Video.UrlBean.UrlInfo.InfoBean> infoBeanList = new ArrayList<>();
                                for (String s : str) {
                                    if (s.contains("$")) {
                                        String[] ss = s.split("\\$");

                                        if (ss.length > 0) {
                                            if (ss.length >= 2) {
                                                infoBeanList.add(new Movie.Video.UrlBean.UrlInfo.InfoBean(ss[0], ss[1]));
                                            } else {
                                                infoBeanList.add(new Movie.Video.UrlBean.UrlInfo.InfoBean((infoBeanList.size() + 1) + "", ss[0]));
                                            }
                                        }
                                    }
                                }
                                video.urlBean.infoList.get(key).beanList = infoBeanList;
                            }
                            detailResult.postValue(data);
                        }

                        @Override
                        public void play(String url) {

                        }
                    });
                }
            }
        }
        if (!thunderParse && index==0) {
            detailResult.postValue(data);
        }
    }

    private AbsXml xml(MutableLiveData<AbsXml> result, String xml, String sourceKey) {
        return xml(result, xml, sourceKey, 0);
    }

    private AbsXml xml(MutableLiveData<AbsXml> result, String xml, String sourceKey, long requestId) {
        try {
            XStream xstream = new XStream(new DomDriver());//创建Xstram对象
            xstream.autodetectAnnotations(true);
            xstream.processAnnotations(AbsXml.class);
            xstream.ignoreUnknownElements();
            xstream.allowTypes(new Class[]{AbsXml.class});
            if (xml.contains("<year></year>")) {
                xml = xml.replace("<year></year>", "<year>0</year>");
            }
            if (xml.contains("<state></state>")) {
                xml = xml.replace("<state></state>", "<state>0</state>");
            }
            AbsXml data = (AbsXml) xstream.fromXML(xml);
            absXml(data, sourceKey);
            if (searchResult == result) {
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_SEARCH_RESULT, data, requestId));
            } else if (quickSearchResult == result) {
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_QUICK_SEARCH_RESULT, data, requestId));
            } else if (result != null) {
                if (result == detailResult) {
                    data = checkPush(data);
                    checkThunder(data, 0);
                } else {
                    result.postValue(data);
                }
            }
            return data;
        } catch (Exception e) {
            if (searchResult == result) {
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_SEARCH_RESULT, null, requestId));
            } else if (quickSearchResult == result) {
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_QUICK_SEARCH_RESULT, null, requestId));
            } else if (result != null) {
                result.postValue(null);
            }
            return null;
        }
    }

    private AbsXml json(MutableLiveData<AbsXml> result, String json, String sourceKey) {
        return json(result, json, sourceKey, 0);
    }

    private AbsXml json(MutableLiveData<AbsXml> result, String json, String sourceKey, long requestId) {
        try {
            // 测试数据
            /*json = "{\n" +
                    "\t\"list\": [{\n" +
                    "\t\t\"vod_id\": \"137133\",\n" +
                    "\t\t\"vod_name\": \"磁力测试\",\n" +
                    "\t\t\"vod_pic\": \"https:/img9.doubanio.com/view/photo/s_ratio_poster/public/p2656327176.webp\",\n" +
                    "\t\t\"type_name\": \"剧情 / 爱情 / 古装\",\n" +
                    "\t\t\"vod_year\": \"2022\",\n" +
                    "\t\t\"vod_area\": \"中国大陆\",\n" +
                    "\t\t\"vod_remarks\": \"40集全\",\n" +
                    "\t\t\"vod_actor\": \"刘亦菲\",\n" +
                    "\t\t\"vod_director\": \"杨阳\",\n" +
                    "\t\t\"vod_content\": \"　　在钱塘开茶铺的赵盼儿（刘亦菲 饰）惊闻未婚夫、新科探花欧阳旭（徐海乔 饰）要另娶当朝高官之女，不甘命运的她誓要上京讨个公道。在途中她遇到了出自权门但生性正直的皇城司指挥顾千帆（陈晓 饰），并卷入江南一场大案，两人不打不相识从而结缘。赵盼儿凭借智慧解救了被骗婚而惨遭虐待的“江南第一琵琶高手”宋引章（林允 饰）与被苛刻家人逼得离家出走的豪爽厨娘孙三娘（柳岩 饰），三位姐妹从此结伴同行，终抵汴京，见识世间繁华。为了不被另攀高枝的欧阳旭从东京赶走，赵盼儿与宋引章、孙三娘一起历经艰辛，将小小茶坊一步步发展为汴京最大的酒楼，揭露了负心人的真面目，收获了各自的真挚感情和人生感悟，也为无数平凡女子推开了一扇平等救赎之门。\",\n" +
                    "\t\t\"vod_play_from\": \"磁力测试\",\n" +
                    "\t\t\"vod_play_url\": \"0$magnet:?xt=urn:btih:9e9358b946c427962533472efdd2efd9e9e38c67&dn=%e9%98%b3%e5%85%89%e7%94%b5%e5%bd%b1www.ygdy8.com.%e7%83%ad%e8%a1%80.2022.BD.1080P.%e9%9f%a9%e8%af%ad%e4%b8%ad%e8%8b%b1%e5%8f%8c%e5%ad%97.mkv&tr=udp%3a%2f%2ftracker.opentrackr.org%3a1337%2fannounce&tr=udp%3a%2f%2fexodus.desync.com%3a6969%2fannounce\"\n" +
                    "\t}]\n" +
                    "}";*/
            AbsJson absJson = gson.fromJson(json, new TypeToken<AbsJson>() {
            }.getType());
            AbsXml data = absJson.toAbsXml();
            absXml(data, sourceKey);
            if (searchResult == result) {
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_SEARCH_RESULT, data, requestId));
            } else if (quickSearchResult == result) {
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_QUICK_SEARCH_RESULT, data, requestId));
            } else if (result != null) {
                if (result == detailResult) {
                    data = checkPush(data);
                    checkThunder(data, 0);
                } else {
                    result.postValue(data);
                }
            }
            return data;
        } catch (Exception e) {
            if (searchResult == result) {
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_SEARCH_RESULT, null, requestId));
            } else if (quickSearchResult == result) {
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_QUICK_SEARCH_RESULT, null, requestId));
            } else if (result != null) {
                result.postValue(null);
            }
            return null;
        }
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
                // shutdownNow is best-effort during ViewModel teardown; report security/runtime failures.
                Log.e("SourceViewModel", "executor close failed: " + error.getClass().getSimpleName());
            }
        }
    }
}
