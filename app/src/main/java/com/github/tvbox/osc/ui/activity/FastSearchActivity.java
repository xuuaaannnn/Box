package com.github.tvbox.osc.ui.activity;

import android.content.Intent;
import android.os.Bundle;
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
import com.github.tvbox.osc.ui.adapter.FastListAdapter;
import com.github.tvbox.osc.ui.adapter.FastSearchAdapter;
import com.github.tvbox.osc.ui.adapter.SearchWordAdapter;
import com.github.tvbox.osc.util.FastClickCheckUtil;
import com.github.tvbox.osc.util.LowEndProfile;
import com.github.tvbox.osc.util.SearchHelper;
import com.github.tvbox.osc.util.SearchSessionController;
import com.github.tvbox.osc.viewmodel.SourceViewModel;
import com.owen.tvrecyclerview.widget.TvRecyclerView;
import com.owen.tvrecyclerview.widget.V7GridLayoutManager;
import com.owen.tvrecyclerview.widget.V7LinearLayoutManager;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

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

    private final SearchSessionController searchController = new SearchSessionController("fast-search", "search");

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
        if (!quickSearchWord.isEmpty() || !searchController.accepts(requestId)) return;
        searchController.fetchTokensAsync(searchTitle, requestId, (tokens, tokenReqId) -> {
            quickSearchWord.clear();
            quickSearchWord.addAll(tokens);
            EventBus.getDefault().post(new RefreshEvent(
                    RefreshEvent.TYPE_QUICK_SEARCH_WORD, new ArrayList<>(quickSearchWord), tokenReqId));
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
        updateResultCountTitle();
        if (event.type == RefreshEvent.TYPE_SEARCH_RESULT && searchController.accepts(event.requestId)) {
            try {
                searchController.onSourceResult(event.obj == null ? null : (AbsXml) event.obj);
            } catch (Exception e) {
                searchController.onSourceResult(null);
            }
        } else if (event.type == RefreshEvent.TYPE_QUICK_SEARCH_WORD && searchController.accepts(event.requestId)) {
            if (event.obj != null) {
                List<String> data = (List<String>) event.obj;
                searchWordAdapter.setNewData(data);
            }
        }
    }

    private void updateResultCountTitle() {
        if (mSearchTitle != null) {
            finishedCount = searchAdapter.getData().size();
            mSearchTitle.setText(String.format(getString(R.string.fs_results) + " : %d", finishedCount));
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

        long reqId = searchResult();
        if (reqId > 0L) {
            fenci(reqId);
        }
    }

    private long searchResult() {
        final String title = searchTitle;
        searchAdapter.setNewData(new ArrayList<>());
        searchAdapterFilter.setNewData(new ArrayList<>());
        resultVods.clear();
        spNames.clear();
        searchFilterKey = "";

        List<SourceBean> searchRequestList = new ArrayList<>(ApiConfig.get().getSourceBeanList());
        SourceBean home = ApiConfig.get().getHomeSourceBean();
        searchRequestList.remove(home);
        if (home != null) searchRequestList.add(0, home);

        spListAdapter.setNewData(new ArrayList<>());
        spListAdapter.addData(getString(R.string.fs_show_all));
        for (SourceBean bean : searchRequestList) {
            if (bean == null || !bean.isSearchable()) continue;
            if (mCheckSources != null && !mCheckSources.containsKey(bean.getKey())) continue;
            this.spNames.put(bean.getName(), bean.getKey());
        }
        List<String> siteKey = SearchSessionController.selectHealthySources(
                searchRequestList, mCheckSources, false, title);
        if (siteKey.isEmpty()) {
            showEmpty();
            return 0L;
        }
        long reqId = searchController.start(title, siteKey, true, null, null,
                (key, query, requestId) -> sourceViewModel.getSearch(key, query, requestId),
                new SearchSessionController.ResultListener() {
                    @Override
                    public void onValidSourceItems(List<Movie.Video> validItems) {
                        String lastSourceKey = "";
                        for (Movie.Video video : validItems) {
                            if (!resultVods.containsKey(video.sourceKey)) {
                                resultVods.put(video.sourceKey, new ArrayList<>());
                            }
                            resultVods.get(video.sourceKey).add(video);
                            if (video.sourceKey != null && !video.sourceKey.equals(lastSourceKey)) {
                                lastSourceKey = addWordAdapterIfNeed(video.sourceKey);
                            }
                        }
                    }

                    @Override
                    public void onInitialFlush(List<Movie.Video> rankedBatch) {
                        showSuccess();
                        if (!isFilterMode) {
                            mGridView.setVisibility(View.VISIBLE);
                        }
                        searchAdapter.setNewData(rankedBatch);
                        updateResultCountTitle();
                    }

                    @Override
                    public void onLateAppend(List<Movie.Video> additionalItems) {
                        searchAdapter.addData(additionalItems);
                        updateResultCountTitle();
                    }

                    @Override
                    public void onAllFinished(boolean anyResultsDelivered) {
                        if (!anyResultsDelivered && searchAdapter.getData().isEmpty()) {
                            showEmpty();
                        }
                    }
                });
        if (reqId == 0L) {
            showEmpty();
        }
        return reqId;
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

    private void cancel() {
        searchController.cancel();
    }

    @Override
    protected void onDestroy() {
        searchController.destroy();
        super.onDestroy();
        JsLoader.stopAll();
        EventBus.getDefault().unregister(this);
    }
}
