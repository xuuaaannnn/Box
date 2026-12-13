package com.github.tvbox.osc.ui.activity;

import android.app.Activity;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.DiffUtil;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.bean.AbsXml;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.event.InputMsgEvent;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.event.ServerEvent;
import com.github.tvbox.osc.server.ControlManager;
import com.github.tvbox.osc.ui.adapter.PinyinAdapter;
import com.github.tvbox.osc.ui.adapter.SearchAdapter;
import com.github.tvbox.osc.ui.dialog.RemoteDialog;
import com.github.tvbox.osc.ui.tv.QRCodeGen;
import com.github.tvbox.osc.ui.tv.widget.CustomEditText;
import com.github.tvbox.osc.ui.tv.widget.SearchKeyboard;
import com.github.tvbox.osc.core.config.PreferenceConfig;
import com.github.tvbox.osc.core.vod.RouteSeed;
import com.github.tvbox.osc.di.AppGraph;
import com.github.tvbox.osc.source.RouteDiscoveryService;
import com.github.tvbox.osc.util.FastClickCheckUtil;
import com.github.tvbox.osc.util.SearchHelper;
import com.github.tvbox.osc.util.SearchSessionController;
import com.github.tvbox.osc.util.TvFocusAnimator;
import com.github.tvbox.osc.viewmodel.SourceViewModel;
import com.owen.tvrecyclerview.widget.TvRecyclerView;
import com.owen.tvrecyclerview.widget.V7GridLayoutManager;
import com.owen.tvrecyclerview.widget.V7LinearLayoutManager;
import com.yang.flowlayoutlibrary.FlowLayout;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;

import me.jessyan.autosize.utils.AutoSizeUtils;

/**
 * @author pj567
 * @date :2020/12/23
 * @description:
 */
public class SearchActivity extends BaseActivity {
    private LinearLayout llLayout;
    private TvRecyclerView mGridView;
    private TvRecyclerView mGridViewWord;
    private SourceViewModel sourceViewModel;
    private CustomEditText etSearch;
    private TextView tvSearch;
    private TextView btnRemoteInput;
    private SearchKeyboard keyboard;
    private TextView tvAddress;
    private ImageView ivQRCode;
    private SearchAdapter searchAdapter;
    private PinyinAdapter wordAdapter;
    private String searchTitle = "";

    private RelativeLayout searchTips;
    private FlowLayout tv_history;
    private LinearLayout llWord;

    private ImageView clearHistory;

    public String keyword;

    private TextView tHotSearchText;
    private static ArrayList<String> hots = new ArrayList<>();
    private HashMap<String, String> mCheckSources = null;

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_search;
    }

    private static Boolean hasKeyBoard;

    @Override
    protected void init() {
        disableKeyboard(SearchActivity.this);
        initView();
        initViewModel();
        initData();
    }

    /*
     * 禁止软键盘
     * @param activity Activity
     */
    public static void disableKeyboard(Activity activity) {
        hasKeyBoard = false;
        activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
    }

    /*
     * 启用软键盘
     * @param activity Activity
     */
    public static void enableKeyboard(Activity activity) {
        hasKeyBoard = true;
        activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
    }

    public void openSystemKeyBoard() {
        InputMethodManager imm = (InputMethodManager) this.getSystemService(Context.INPUT_METHOD_SERVICE);
        imm.showSoftInput(this.getCurrentFocus(), InputMethodManager.SHOW_FORCED);
    }

    public void hideSystemKeyBoard() {
        InputMethodManager imm = (InputMethodManager) this.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm.isActive()) {
            imm.hideSoftInputFromWindow(etSearch.getApplicationWindowToken(), InputMethodManager.RESULT_UNCHANGED_SHOWN);
        }
    }

    private boolean isKeyboardHidden() {
        final View rootView = getWindow().getDecorView().findViewById(android.R.id.content);
        Rect r = new Rect();
        rootView.getWindowVisibleDisplayFrame(r);
        return rootView.getBottom() == r.bottom;
    }

    private final SearchSessionController searchController = new SearchSessionController("source", "search");
    private boolean suppressRecOnce = false;
    private List<String> recentHistoryWords = new ArrayList<>();

    private void initView() {
        EventBus.getDefault().register(this);
        llLayout = findViewById(R.id.llLayout);
        llWord = findViewById(R.id.llWord);
        etSearch = findViewById(R.id.etSearch);
        tvSearch = findViewById(R.id.tvSearch);
        tHotSearchText = findViewById(R.id.mHotSearch_text);
        searchTips = findViewById(R.id.search_tips);
        tv_history = findViewById(R.id.tv_history);
        clearHistory = findViewById(R.id.clear_history);
        btnRemoteInput = findViewById(R.id.btnRemoteInput);
        tvAddress = findViewById(R.id.tvAddress);
        ivQRCode = findViewById(R.id.ivQRCode);
        mGridView = findViewById(R.id.mGridView);
        keyboard = findViewById(R.id.keyBoardRoot);
        mGridViewWord = findViewById(R.id.mGridViewWord);
        mGridViewWord.setHasFixedSize(true);
        mGridViewWord.setLayoutManager(new V7LinearLayoutManager(this.mContext, 1, false));
        wordAdapter = new PinyinAdapter();
        mGridViewWord.setAdapter(wordAdapter);


        wordAdapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter adapter, View view, int position) {
                keyword = wordAdapter.getItem(position);
                String[] split = keyword.split("\uFEFF");
                keyword = split[split.length - 1];
                suppressRecOnce = true;
                etSearch.setText(keyword);
                search(keyword);
            }
        });
        mGridView.setOnItemListener(new TvRecyclerView.OnItemListener() {
            private long lastFocusAt = 0L;

            @Override
            public void onItemPreSelected(TvRecyclerView parent, View itemView, int position) {
                TvFocusAnimator.animateCardFocus(itemView, false, lastFocusAt);
            }

            @Override
            public void onItemSelected(TvRecyclerView parent, View itemView, int position) {
                long now = SystemClock.elapsedRealtime();
                TvFocusAnimator.animateCardFocus(itemView, true, lastFocusAt);
                lastFocusAt = now;
            }

            @Override
            public void onItemClick(TvRecyclerView parent, View itemView, int position) {

            }
        });
        mGridView.setHasFixedSize(true);
        // Default to modern poster grid (1) unless user explicitly chose lite text list (0)
        if (AppGraph.get().settings().preference().searchViewMode == PreferenceConfig.SEARCH_VIEW_LIST)
            mGridView.setLayoutManager(new V7LinearLayoutManager(this.mContext, 1, false));
        else
            mGridView.setLayoutManager(new V7GridLayoutManager(this.mContext, 4));
        searchAdapter = new SearchAdapter();
        mGridView.setAdapter(searchAdapter);
        searchAdapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter adapter, View view, int position) {
                FastClickCheckUtil.check(view);
                Movie.Video video = searchAdapter.getData().get(position);
                if (video != null) {
                    ArrayList<RouteSeed> routeSeeds = new ArrayList<>();
                    List<Movie.Video> alternatives = searchController.getMatchedAlternatives(video);
                    for (Movie.Video candidate : alternatives) {
                        if (candidate == null || TextUtils.isEmpty(candidate.sourceKey)
                                || TextUtils.isEmpty(candidate.id)) {
                            continue;
                        }
                        routeSeeds.add(new RouteSeed(candidate.sourceKey, candidate.id, candidate.name, candidate.note));
                        if (routeSeeds.size() >= RouteDiscoveryService.MAX_DYNAMIC_ROUTES) break;
                    }
                    try {
                        cancel();
                    } catch (Throwable th) {
                        th.printStackTrace();
                    }
                    Bundle bundle = new Bundle();
                    bundle.putString("id", video.id);
                    bundle.putString("sourceKey", video.sourceKey);
                    if (!routeSeeds.isEmpty()) {
                        bundle.putSerializable(DetailActivity.EXTRA_ROUTE_SEEDS, routeSeeds);
                    }
                    jumpActivity(DetailActivity.class, bundle);
                }
            }
        });
        tvSearch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                if (!TextUtils.isEmpty(keyword)) {
                    search(keyword);
                } else {
                    Toast.makeText(mContext, getString(R.string.search_input), Toast.LENGTH_SHORT).show();
                }
            }
        });

        this.etSearch.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            public void afterTextChanged(Editable s) {
                keyword = s.toString().trim();
                boolean suppress = suppressRecOnce;
                suppressRecOnce = false;
                if (TextUtils.isEmpty(keyword)) {
                    cancel();
                    tv_history.setVisibility(View.VISIBLE);
                    searchTips.setVisibility(View.VISIBLE);
                    llWord.setVisibility(View.VISIBLE);
                    mGridView.setVisibility(View.GONE);
                    wordAdapter.setNewData(hots);
                    mGridViewWord.smoothScrollToPosition(0);
                    tHotSearchText.setText("热门搜索");
                } else if (!suppress) {
                    loadRec(keyword);
                }
            }
        });
        etSearch.setOnKeyListener(new View.OnKeyListener() {
            @Override
            public boolean onKey(View v, int keyCode, KeyEvent event) {
                if (keyCode == KeyEvent.KEYCODE_ENTER) {
                    hideSystemKeyBoard();
                }
                return false;
            }
        });
        etSearch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
//                Toast.makeText(mContext,"点击",Toast.LENGTH_SHORT).show();
                if (!hasKeyBoard) enableKeyboard(SearchActivity.this);
                openSystemKeyBoard();//再次尝试拉起键盘
                SearchActivity.this.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
            }
        });
        etSearch.setOnKeyListener(new View.OnKeyListener() {
            @Override
            public boolean onKey(View view, int keyCode, KeyEvent keyEvent) {
                if (isKeyboardHidden()) {
                    if (keyEvent.getAction() == KeyEvent.ACTION_DOWN) {
                        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {
                            ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                                    .showSoftInput(etSearch, 0);
                            return false;
                        }
                    } else if (keyEvent.getAction() == KeyEvent.ACTION_UP) {
                        int len = etSearch.getText().length();
                        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {
                            // Avoid show ime keyboard bug
                            return true;
                        } else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                            etSearch.focusSearch(View.FOCUS_DOWN).requestFocus();
                            return true;
                        } else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && (len == 0 || etSearch.getSelectionStart() == len)) {
                            etSearch.focusSearch(View.FOCUS_RIGHT).requestFocus();
                            return true;
                        }
                    }
                }
                return false;
            }
        });
        clearHistory.setOnClickListener(v -> {
            AppGraph.get().searchHistory().clearAll();
            initSearchHistory();
        });

        if (btnRemoteInput != null) {
            btnRemoteInput.setOnClickListener(v -> {
                FastClickCheckUtil.check(v);
                new RemoteDialog(mContext).show();
            });
        }

        keyboard.setOnSearchKeyListener(new SearchKeyboard.OnSearchKeyListener() {
            @Override
            public void onSearchKey(int pos, String key) {
                if (pos > 1) {
                    String text = etSearch.getText().toString().trim();
                    text += key;
                    etSearch.setText(text);
                } else if (pos == 0) {
                    // 退格
                    String text = etSearch.getText().toString().trim();
                    if (text.length() > 0) {
                        text = text.substring(0, text.length() - 1);
                        etSearch.setText(text);
                    }
                } else if (pos == 1) {
                    // 清空
                    etSearch.setText("");
                    wordAdapter.setNewData(hots);
                    mGridViewWord.smoothScrollToPosition(0);
                    tHotSearchText.setText("热门搜索");
                    cancel();
                }
            }
        });
        setLoadSir(llLayout);
    }

    private void refreshSearchHistory(String keyword2) {
        AppGraph.get().searchHistory().record(keyword2);
        initSearchHistory();
    }

    private void initSearchHistory() {
        List<String> historyList = AppGraph.get().searchHistory().listRecent();
        recentHistoryWords = new ArrayList<>(historyList);
        tv_history.setViews(historyList, new FlowLayout.OnItemClickListener() {
            public void onItemClick(String content) {
                suppressRecOnce = true;
                etSearch.setText(content);
                search(content);
            }
        });
    }

    private void initViewModel() {
        sourceViewModel = new ViewModelProvider(this).get(SourceViewModel.class);
    }

    private void loadRec(final String key) {
        if (TextUtils.isEmpty(key)) {
            cancelRecSuggest();
            return;
        }
        AppGraph.get().suggest().suggest(key, recentHistoryWords, (query, suggestions) -> {
            if (!query.equals(keyword) || isFinishing() || isDestroyed()) return;
            applyRecSuggestions(suggestions);
        });
    }

    private void applyRecSuggestions(List<String> suggestions) {
        if (suggestions == null || suggestions.isEmpty()) return;
        tHotSearchText.setText("猜你想搜");
        wordAdapter.setNewData(new ArrayList<>(suggestions));
        mGridViewWord.smoothScrollToPosition(0);
    }

    private void cancelRecSuggest() {
        AppGraph.get().suggest().cancelPendingSuggest();
    }

    private void initData() {
        showSuccess();
        mGridView.setVisibility(View.GONE);
        refreshQRCode();
        initCheckedSourcesForSearch();
        initSearchHistory();
        Intent intent = getIntent();
        if (intent != null && intent.hasExtra("title")) {
            String title = intent.getStringExtra("title");
            if (!TextUtils.isEmpty(title)) {
                suppressRecOnce = true;
                etSearch.setText(title);
            }
            showLoading();
            search(title);
        }
        if (!hots.isEmpty()) {
            wordAdapter.setNewData(hots);
            return;
        }
        AppGraph.get().suggest().fetchHotSearch(loaded -> {
            if (isFinishing() || isDestroyed()) return;
            hots.clear();
            hots.addAll(loaded);
            wordAdapter.setNewData(hots);
        });
    }

    private void refreshQRCode() {
        String address = ControlManager.get().getAddress(false);
        tvAddress.setText(String.format("远程搜索使用手机/电脑扫描下面二维码或者直接浏览器访问地址\n%s", address));
        ivQRCode.setImageBitmap(QRCodeGen.generateBitmap(address, 300, 300));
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
        if (event.type == RefreshEvent.TYPE_SEARCH_RESULT && searchController.accepts(event.requestId)) {
            try {
                searchController.onSourceResult(event.obj == null ? null : (AbsXml) event.obj);
            } catch (Exception e) {
                searchController.onSourceResult(null);
            }
        }
    }

    private void initCheckedSourcesForSearch() {
        mCheckSources = SearchHelper.getSourcesForSearch();
    }

    private void search(String title) {
        cancel();
        showLoading();
        this.searchTitle = title;
        mGridView.setVisibility(View.GONE);
        searchAdapter.setNewData(new ArrayList<>());
        refreshSearchHistory(title);
        searchResult();
    }

    private void searchResult() {
        final String title = searchTitle;
        searchAdapter.setNewData(new ArrayList<>());

        List<SourceBean> searchRequestList = new ArrayList<>(ApiConfig.get().getSourceBeanList());
        SourceBean home = ApiConfig.get().getHomeSourceBean();
        searchRequestList.remove(home);
        if (home != null) searchRequestList.add(0, home);

        List<String> siteKey = SearchSessionController.selectHealthySources(
                searchRequestList, mCheckSources, false, title);
        if (siteKey.isEmpty()) {
            Toast.makeText(mContext, getString(R.string.search_site), Toast.LENGTH_SHORT).show();
            return;
        }

        long reqId = searchController.start(title, siteKey, true, null, null,
                (key, query, requestId) -> sourceViewModel.getSearch(key, query, requestId),
                new SearchSessionController.ResultListener() {
                    @Override
                    public void onValidSourceItems(List<Movie.Video> validItems) {
                        // SearchActivity renders deduplicated titles via initial flush and late append.
                    }

                    @Override
                    public void onInitialFlush(List<Movie.Video> rankedBatch) {
                        revealAndSetResults(rankedBatch);
                    }

                    @Override
                    public void onLateAppend(List<Movie.Video> additionalItems) {
                        searchAdapter.addData(additionalItems);
                    }

                    @Override
                    public void onSourceCountsUpdated() {
                        int count = searchAdapter.getData().size();
                        if (count > 0) {
                            searchAdapter.notifyItemRangeChanged(0, count, SearchAdapter.PAYLOAD_SOURCE_COUNT);
                        }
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
    }

    private void revealAndSetResults(List<Movie.Video> items) {
        showSuccess();
        searchAdapter.setNewData(items);
        tv_history.setVisibility(View.GONE);
        searchTips.setVisibility(View.GONE);
        llWord.setVisibility(View.GONE);
        mGridView.setVisibility(View.VISIBLE);
    }

    private void cancel() {
        cancelRecSuggest();
        searchController.cancel();
    }

    @Override
    protected void onDestroy() {
        cancelRecSuggest();
        searchController.destroy();
        super.onDestroy();
        EventBus.getDefault().unregister(this);
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onInputMsgEvent(InputMsgEvent inputMsgEvent) {
        etSearch.setFocusableInTouchMode(true);
        etSearch.requestFocus();
        suppressRecOnce = true;
        etSearch.setText(inputMsgEvent.getText());
        search(inputMsgEvent.getText());
    }
}
