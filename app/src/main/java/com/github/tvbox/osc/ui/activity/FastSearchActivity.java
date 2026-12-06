package com.github.tvbox.osc.ui.activity;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.animation.BounceInterpolator;// 添加选中放大效果
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.RecyclerView;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.github.catvod.crawler.JsLoader;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.bean.AbsXml;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.event.ServerEvent;
import com.github.tvbox.osc.core.playback.M3u8AdRuleSet;
import com.github.tvbox.osc.core.player.BackgroundTaskGate;
import com.github.tvbox.osc.core.search.SearchAggregator;
import com.github.tvbox.osc.core.search.TitleNormalizer;
import com.github.tvbox.osc.core.source.EarlyReturnSearchCoordinator;
import com.github.tvbox.osc.ui.adapter.FastListAdapter;
import com.github.tvbox.osc.ui.adapter.FastSearchAdapter;
import com.github.tvbox.osc.ui.adapter.SearchWordAdapter;
import com.github.tvbox.osc.util.AppExecutors;
import com.github.tvbox.osc.util.FastClickCheckUtil;
import com.github.tvbox.osc.util.LowEndProfile;
import com.github.tvbox.osc.util.PlaybackResourceGuard;
import com.github.tvbox.osc.util.SearchHelper;
import com.github.tvbox.osc.util.SourceHealthManager;
import com.github.tvbox.osc.viewmodel.SourceViewModel;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.AbsCallback;
import com.lzy.okgo.model.Response;
import com.owen.tvrecyclerview.widget.TvRecyclerView;
import com.owen.tvrecyclerview.widget.V7GridLayoutManager;
import com.owen.tvrecyclerview.widget.V7LinearLayoutManager;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * @author pj567
 * @date :2020/12/23
 * @description:
 */
public class FastSearchActivity extends BaseActivity {
    private LinearLayout llLayout;
    private TextView mSearchTitle;
    private TvRecyclerView mGridView;
    private TvRecyclerView mGridViewFilter;
    private TvRecyclerView mGridViewWord;
    private TvRecyclerView mGridViewWordFenci;
    SourceViewModel sourceViewModel;

    private SearchWordAdapter searchWordAdapter;
    private FastSearchAdapter searchAdapter;
    private FastSearchAdapter searchAdapterFilter;
    private FastListAdapter spListAdapter;
    private String searchTitle = "";
    private HashMap<String, String> spNames;
    private boolean isFilterMode = false;
    private String searchFilterKey = "";    // 过滤的key
    private HashMap<String, ArrayList<Movie.Video>> resultVods; // 搜索结果
    private int finishedCount = 0;
    private final List<String> quickSearchWord = new ArrayList<>();
    private HashMap<String, String> mCheckSources = null;

    private final View.OnFocusChangeListener focusChangeListener = new View.OnFocusChangeListener() {
        @Override
        public void onFocusChange(View itemView, boolean hasFocus) {
            try {
                if (!hasFocus) {
                    spListAdapter.onLostFocus(itemView);
                } else {
                    int ret = spListAdapter.onSetFocus(itemView);
                    if (ret < 0) return;
                    TextView v = (TextView) itemView;
                    String sb = v.getText().toString();
                    filterResult(sb);
                }
            } catch (Exception e) {
                Toast.makeText(FastSearchActivity.this, e.toString(), Toast.LENGTH_SHORT).show();
            }
        }
    };

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_fast_search;
    }

    @Override
    protected void init() {
        spNames = new HashMap<String, String>();
        resultVods = new HashMap<String, ArrayList<Movie.Video>>();
        initView();
        initViewModel();
        initData();
    }

    private final BackgroundTaskGate searchGate = new BackgroundTaskGate(
            () -> AppExecutors.newSearchPool("fast-search"),
            ExecutorService::shutdownNow,
            PlaybackResourceGuard::isExclusive);
    private final PlaybackResourceGuard.BackgroundListener playbackExclusiveListener = exclusive -> {
        if (exclusive) cancel();
    };

    private void initView() {
        EventBus.getDefault().register(this);
        llLayout = findViewById(R.id.llLayout);
        mSearchTitle = findViewById(R.id.mSearchTitle);
        mGridView = findViewById(R.id.mGridView);
        mGridViewWord = findViewById(R.id.mGridViewWord);
        mGridViewFilter = findViewById(R.id.mGridViewFilter);

        mGridViewWord.setHasFixedSize(true);
        mGridViewWord.setLayoutManager(new V7LinearLayoutManager(this.mContext, 1, false));
        spListAdapter = new FastListAdapter();
        mGridViewWord.setAdapter(spListAdapter);

//        mGridViewWord.setFocusable(true);
//        mGridViewWord.setOnFocusChangeListener(new View.OnFocusChangeListener() {
//            @Override
//            public void onFocusChange(View itemView, boolean hasFocus) {}
//        });

        mGridViewWord.addOnChildAttachStateChangeListener(new RecyclerView.OnChildAttachStateChangeListener() {
            @Override
            public void onChildViewAttachedToWindow(@NonNull View child) {
                child.setFocusable(true);
                child.setOnFocusChangeListener(focusChangeListener);
                TextView t = (TextView) child;
                if (getString(R.string.fs_show_all).contentEquals(t.getText())) {
                    t.requestFocus();
                }
//                if (child.isFocusable() && null == child.getOnFocusChangeListener()) {
//                    child.setOnFocusChangeListener(focusChangeListener);
//                }
            }

            @Override
            public void onChildViewDetachedFromWindow(@NonNull View view) {
                view.setOnFocusChangeListener(null);
            }
        });

        spListAdapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter adapter, View view, int position) {
                String spName = spListAdapter.getItem(position);
                filterResult(spName);
            }
        });
        // 添加选中放大效果（低端机或快速连按方向键时跳过弹性动画防掉帧）
        mGridView.setOnItemListener(new TvRecyclerView.OnItemListener() {
            private long lastFocusAt = 0L;

            @Override
            public void onItemPreSelected(TvRecyclerView parent, View itemView, int position) {
                itemView.animate().cancel();
                long now = android.os.SystemClock.elapsedRealtime();
                if (LowEndProfile.isLowEndDevice(mContext) || LowEndProfile.shouldSkipFocusAnimation(now, lastFocusAt)) {
                    itemView.setScaleX(1.0f);
                    itemView.setScaleY(1.0f);
                } else {
                    itemView.animate().scaleX(1.0f).scaleY(1.0f).setDuration(150).start();
                }
            }

            @Override
            public void onItemSelected(TvRecyclerView parent, View itemView, int position) {
                itemView.animate().cancel();
                long now = android.os.SystemClock.elapsedRealtime();
                boolean skip = LowEndProfile.isLowEndDevice(mContext) || LowEndProfile.shouldSkipFocusAnimation(now, lastFocusAt);
                lastFocusAt = now;
                if (skip) {
                    itemView.setScaleX(1.06f);
                    itemView.setScaleY(1.06f);
                } else {
                    itemView.animate().scaleX(1.12f).scaleY(1.12f).setDuration(180).setInterpolator(new BounceInterpolator()).start();
                }
            }

            @Override
            public void onItemClick(TvRecyclerView parent, View itemView, int position) {

            }
        });
        // mGridView.setHasFixedSize(true);
        mGridView.setLayoutManager(new V7GridLayoutManager(this.mContext, isBaseOnWidth() ? 4 : 5));

        searchAdapter = new FastSearchAdapter();
        mGridView.setAdapter(searchAdapter);

        searchAdapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter adapter, View view, int position) {
                FastClickCheckUtil.check(view);
                Movie.Video video = searchAdapter.getData().get(position);
                if (video != null) {
                    try {
                        cancel();
                        JsLoader.stopAll();
                    } catch (Throwable th) {
                        th.printStackTrace();
                    }
                    Bundle bundle = new Bundle();
                    bundle.putString("id", video.id);
                    bundle.putString("sourceKey", video.sourceKey);
                    jumpActivity(DetailActivity.class, bundle);
                }
            }
        });

        mGridViewFilter.setLayoutManager(new V7GridLayoutManager(this.mContext, isBaseOnWidth() ? 4 : 5));
        searchAdapterFilter = new FastSearchAdapter();
        mGridViewFilter.setAdapter(searchAdapterFilter);
        searchAdapterFilter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter adapter, View view, int position) {
                FastClickCheckUtil.check(view);
                Movie.Video video = searchAdapterFilter.getData().get(position);
                if (video != null) {
                    try {
                        cancel();
                        JsLoader.stopAll();
                    } catch (Throwable th) {
                        th.printStackTrace();
                    }
                    Bundle bundle = new Bundle();
                    bundle.putString("id", video.id);
                    bundle.putString("sourceKey", video.sourceKey);
                    jumpActivity(DetailActivity.class, bundle);
                }
            }
        });

        setLoadSir(llLayout);

        // 分词
        searchWordAdapter = new SearchWordAdapter();
        mGridViewWordFenci = findViewById(R.id.mGridViewWordFenci);
        mGridViewWordFenci.setAdapter(searchWordAdapter);
        mGridViewWordFenci.setLayoutManager(new V7LinearLayoutManager(this.mContext, 0, false));
        searchWordAdapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter adapter, View view, int position) {
                String str = searchWordAdapter.getData().get(position);
                search(str);
            }
        });
        searchWordAdapter.setNewData(new ArrayList<>());
    }

    private void initViewModel() {
        sourceViewModel = new ViewModelProvider(this).get(SourceViewModel.class);
        PlaybackResourceGuard.addBackgroundListener(playbackExclusiveListener);
    }

    private void filterResult(String spName) {
        if (spName == null || getString(R.string.fs_show_all).equals(spName)) {
            searchFilterKey = "";
            mGridView.setVisibility(View.VISIBLE);
            mGridViewFilter.setVisibility(View.GONE);
            return;
        }
        String key = spNames.get(spName);
        if (key == null || key.isEmpty()) return;

        if (key.equals(searchFilterKey)) return;
        searchFilterKey = key;

        List<Movie.Video> list = resultVods.get(key);
        searchAdapterFilter.setNewData(list == null ? new ArrayList<>() : list);
        mGridView.setVisibility(View.GONE);
        mGridViewFilter.setVisibility(View.VISIBLE);
    }

    private void fenci(long requestId) {
        if (!quickSearchWord.isEmpty() || !searchGate.accepts(requestId)) return;
        // 优先提供本地零网络分词，避免第三方分词接口超时或失效导致无词可选
        List<String> localTokens = TitleNormalizer.tokenizeLocal(searchTitle);
        if (!localTokens.isEmpty()) {
            quickSearchWord.clear();
            quickSearchWord.addAll(localTokens);
            EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_QUICK_SEARCH_WORD, new ArrayList<>(quickSearchWord), requestId));
        }
        // 分词
        OkGo.<String>get("https://api.yesapi.cn/?service=App.Scws.GetWords&text=" + searchTitle + "&app_key=CEE4B8A091578B252AC4C92FB4E893C3&sign=CB7602F3AC922808AF5D475D8DA33302")
                .tag("fenci")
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
                        if (!searchGate.accepts(requestId)) return;
                        String json = response.body();
                        ArrayList<String> remoteWords = new ArrayList<>();
                        try {
                            JsonObject resJson = JsonParser.parseString(json).getAsJsonObject();
                            JsonElement wordsJson = resJson.get("data").getAsJsonObject().get("words");

                            for (JsonElement je : wordsJson.getAsJsonArray()) {
                                remoteWords.add(je.getAsJsonObject().get("word").getAsString());
                            }
                        } catch (Throwable th) {
                            th.printStackTrace();
                        }
                        if (!remoteWords.isEmpty()) {
                            quickSearchWord.clear();
                            quickSearchWord.addAll(remoteWords);
                            if (!quickSearchWord.contains(searchTitle)) quickSearchWord.add(searchTitle);
                            EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_QUICK_SEARCH_WORD, new ArrayList<>(quickSearchWord), requestId));
                        }
                    }

                    @Override
                    public void onError(Response<String> response) {
                        super.onError(response);
                    }
                });
    }

    private void initCheckedSourcesForSearch() {
        mCheckSources = SearchHelper.getSourcesForSearch();
    }

    private void initData() {
        initCheckedSourcesForSearch();
        Intent intent = getIntent();
        if (intent != null && intent.hasExtra("title")) {
            String title = intent.getStringExtra("title");
            showLoading();
            search(title);
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void server(ServerEvent event) {
        if (event.type == ServerEvent.SERVER_SEARCH) {
            String title = (String) event.obj;
            showLoading();
            search(title);
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void refresh(RefreshEvent event) {
        if (mSearchTitle != null) {
//            mSearchTitle.setText(String.format(getString(R.string.fs_results) + " : %d/%d", finishedCount, spNames.size()));
            finishedCount = searchAdapter.getData().size();
            mSearchTitle.setText(String.format(getString(R.string.fs_results) + " : %d", finishedCount));
        }
        if (event.type == RefreshEvent.TYPE_SEARCH_RESULT && searchGate.accepts(event.requestId)) {
            try {
                searchData(event.obj == null ? null : (AbsXml) event.obj);
            } catch (Exception e) {
                searchData(null);
            }
        } else if (event.type == RefreshEvent.TYPE_QUICK_SEARCH_WORD && searchGate.accepts(event.requestId)) {
            if (event.obj != null) {
                List<String> data = (List<String>) event.obj;
                searchWordAdapter.setNewData(data);
            }
        }
    }

    private void search(String title) {
        cancel();
        showLoading();
        this.searchTitle = title;
        mGridView.setVisibility(View.INVISIBLE);
        mGridViewFilter.setVisibility(View.GONE);
        searchAdapter.setNewData(new ArrayList<>());
        searchAdapterFilter.setNewData(new ArrayList<>());

        spListAdapter.reset();
        resultVods.clear();
        searchFilterKey = "";
        isFilterMode = false;
        spNames.clear();
        finishedCount = 0;

        searchResult();
        fenci(searchGate.token());
    }

    private final AtomicInteger allRunCount = new AtomicInteger(0);
    private final Handler earlyReturnHandler = new Handler(Looper.getMainLooper());
    private SearchAggregator<Movie.Video> searchAggregator;
    private EarlyReturnSearchCoordinator earlyReturnCoordinator;
    private Runnable earlyFlushRunnable;

    private static final SearchAggregator.Adapter<Movie.Video> VIDEO_ADAPTER = new SearchAggregator.Adapter<Movie.Video>() {
        @Override public String sourceKey(Movie.Video item) { return item.sourceKey; }
        @Override public String vodId(Movie.Video item) { return item.id; }
        @Override public String title(Movie.Video item) { return item.name; }
        @Override public String typeName(Movie.Video item) { return item.type; }
        @Override public String note(Movie.Video item) { return item.note; }
        @Override public int year(Movie.Video item) { return item.year; }
    };

    private void searchResult() {
        if (!searchGate.begin()) {
            showEmpty();
            return;
        }
        final long requestId = searchGate.token();
        final String title = searchTitle;
        searchAggregator = new SearchAggregator<>(title, VIDEO_ADAPTER, SourceHealthManager::score, M3u8AdRuleSet.getActive(), true);
        searchAdapter.setNewData(new ArrayList<>());
        searchAdapterFilter.setNewData(new ArrayList<>());
        resultVods.clear();
        spNames.clear();
        searchFilterKey = "";
        allRunCount.set(0);
        List<SourceBean> searchRequestList = new ArrayList<>();
        searchRequestList.addAll(ApiConfig.get().getSourceBeanList());
        SourceBean home = ApiConfig.get().getHomeSourceBean();
        searchRequestList.remove(home);
        if (home != null) searchRequestList.add(0, home);

        ArrayList<String> candidateKeys = new ArrayList<>();
        ArrayList<String> hots = new ArrayList<>();

        spListAdapter.setNewData(hots);
        spListAdapter.addData(getString(R.string.fs_show_all));
        for (SourceBean bean : searchRequestList) {
            if (bean == null || !bean.isSearchable()) {
                continue;
            }
            if (mCheckSources != null && !mCheckSources.containsKey(bean.getKey())) {
                continue;
            }
            candidateKeys.add(bean.getKey());
            this.spNames.put(bean.getName(), bean.getKey());
        }
        List<String> siteKey = SourceHealthManager.selectHealthyOrFallback(candidateKeys, title);
        allRunCount.set(siteKey.size());
        earlyReturnCoordinator = new EarlyReturnSearchCoordinator(siteKey.size());
        if (siteKey.isEmpty()) {
            showEmpty();
            return;
        }

        for (String key : siteKey) {
            if (!searchGate.execute(() -> {
                if (!searchGate.accepts(requestId)) return;
                try {
                    sourceViewModel.getSearch(key, title, requestId);
                } catch (Exception ignored) {
                    SourceHealthManager.recordFailure(key, title);
                }
            })) {
                searchData(null);
            }
        }
    }

    // 向过滤栏添加有结果的spname
    private String addWordAdapterIfNeed(String key) {
        if (key == null) return "";
        try {
            String name = "";
            for (String n : spNames.keySet()) {
                if (key.equals(spNames.get(n))) {
                    name = n;
                    break;
                }
            }
            if (name.isEmpty()) return key;

            List<String> names = spListAdapter.getData();
            for (int i = 0; i < names.size(); ++i) {
                if (name.equals(names.get(i))) {
                    return key;
                }
            }

            spListAdapter.addData(name);
            return key;
        } catch (Exception e) {
            return key;
        }
    }

    private void flushRankedEarlyResults() {
        if (searchAggregator == null) return;
        List<SearchAggregator.Group<Movie.Video>> groups = searchAggregator.rankedGroups();
        if (groups.isEmpty()) return;
        List<Movie.Video> ranked = new ArrayList<>(groups.size());
        for (SearchAggregator.Group<Movie.Video> group : groups) {
            ranked.add(group.primary);
        }
        showSuccess();
        if (!isFilterMode) {
            mGridView.setVisibility(View.VISIBLE);
        }
        searchAdapter.setNewData(ranked);
        if (mSearchTitle != null) {
            finishedCount = ranked.size();
            mSearchTitle.setText(String.format(getString(R.string.fs_results) + " : %d", finishedCount));
        }
    }

    private void clearEarlyFlushTimer() {
        if (earlyFlushRunnable != null) {
            earlyReturnHandler.removeCallbacks(earlyFlushRunnable);
            earlyFlushRunnable = null;
        }
    }

    private void searchData(AbsXml absXml) {
        String lastSourceKey = "";
        int rawValidCount = 0;
        List<Movie.Video> dedupedNew = new ArrayList<>();

        if (absXml != null && absXml.movie != null && absXml.movie.videoList != null && absXml.movie.videoList.size() > 0) {
            for (Movie.Video video : absXml.movie.videoList) {
                if (video == null) continue;
                if (TitleNormalizer.isAdultContent(video.type, video.name)) continue;
                if (M3u8AdRuleSet.getActive().isExcludedRecord(video.sourceKey, null, video.id)) continue;
                rawValidCount++;
                if (!resultVods.containsKey(video.sourceKey)) {
                    resultVods.put(video.sourceKey, new ArrayList<Movie.Video>());
                }
                resultVods.get(video.sourceKey).add(video);
                if (video.sourceKey != null && !video.sourceKey.equals(lastSourceKey)) {
                    lastSourceKey = this.addWordAdapterIfNeed(video.sourceKey);
                }
                if (searchAggregator == null || searchAggregator.add(video)) {
                    dedupedNew.add(video);
                }
            }
        }

        boolean alreadyFlushed = earlyReturnCoordinator == null || earlyReturnCoordinator.isEarlyFlushed();
        long flushDelay = earlyReturnCoordinator == null
                ? 0L
                : earlyReturnCoordinator.onSourceCompleted(rawValidCount, SystemClock.elapsedRealtime());

        if (alreadyFlushed) {
            if (!dedupedNew.isEmpty()) {
                if (searchAdapter.getData().size() > 0) {
                    searchAdapter.addData(dedupedNew);
                } else {
                    flushRankedEarlyResults();
                }
            }
        } else if (flushDelay == 0L) {
            clearEarlyFlushTimer();
            flushRankedEarlyResults();
        } else if (flushDelay > 0L && earlyFlushRunnable == null) {
            final long expectedToken = searchGate.token();
            earlyFlushRunnable = () -> {
                earlyFlushRunnable = null;
                if (!searchGate.accepts(expectedToken)) return;
                if (earlyReturnCoordinator != null && earlyReturnCoordinator.markEarlyFlushed()) {
                    flushRankedEarlyResults();
                }
            };
            earlyReturnHandler.postDelayed(earlyFlushRunnable, flushDelay);
        }

        int count = allRunCount.decrementAndGet();
        if (count <= 0) {
            clearEarlyFlushTimer();
            if (searchAdapter.getData().size() <= 0) {
                flushRankedEarlyResults();
            }
            if (searchAdapter.getData().size() <= 0) {
                showEmpty();
            }
            cancel();
        }
    }

    private void cancel() {
        clearEarlyFlushTimer();
        earlyReturnCoordinator = null;
        searchGate.cancel();
        OkGo.getInstance().cancelTag("search");
        OkGo.getInstance().cancelTag("fenci");
    }

    @Override
    protected void onDestroy() {
        PlaybackResourceGuard.removeBackgroundListener(playbackExclusiveListener);
        super.onDestroy();
        cancel();
        JsLoader.stopAll();
        EventBus.getDefault().unregister(this);
    }
}
