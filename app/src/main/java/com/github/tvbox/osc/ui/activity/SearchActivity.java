package com.github.tvbox.osc.ui.activity;

import android.app.Activity;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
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
import com.github.tvbox.osc.cache.SearchHistory;
import com.github.tvbox.osc.core.search.SearchSuggestCache;
import com.github.tvbox.osc.data.SearchPresenter;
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
import com.github.tvbox.osc.di.AppGraph;
import com.github.tvbox.osc.util.FastClickCheckUtil;
import com.github.tvbox.osc.util.OkGoHelper;
import com.github.tvbox.osc.util.SearchHelper;
import com.github.tvbox.osc.util.SearchSessionController;
import com.github.tvbox.osc.util.TvFocusAnimator;
import com.github.tvbox.osc.viewmodel.SourceViewModel;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.AbsCallback;
import com.lzy.okgo.model.Response;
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
    private SearchPresenter searchPresenter;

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

    private static final SearchSuggestCache SUGGEST_CACHE = new SearchSuggestCache();
    private final SearchSessionController searchController = new SearchSessionController("source", "search");
    private final Handler recHandler = new Handler(Looper.getMainLooper());
    private Runnable pendingRecRunnable;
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
                    try {
                        cancel();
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
            searchPresenter.clearSearchHistory();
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
        if (!this.searchPresenter.keywordsExist(keyword2)) {
            this.searchPresenter.addKeyWordsTodb(keyword2);
            initSearchHistory();
        }
    }

    private void initSearchHistory() {
        ArrayList<SearchHistory> searchHistory = this.searchPresenter.getSearchHistory();
        List<String> historyList = new ArrayList<>();
        for (SearchHistory history : searchHistory) {
            historyList.add(history.searchKeyWords);
        }
        Collections.reverse(historyList);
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
        searchPresenter = new SearchPresenter();
    }

    /**
     * 零维护双在线主备联想 + 会话内存 LRU 缓存：
     * 1) 命中会话缓存直接 0ms 返回（退格回改免重复请求）；
     * 2) 主接口（腾讯 TV 联想）失败或为空时自动切备接口（爱奇艺联想）；
     * 3) 叠加本地搜索历史提示，无需任何静态片名表。
     */
    private void loadRec(final String key) {
        cancelRecSuggest();
        if (TextUtils.isEmpty(key)) return;
        final List<String> historyHints = SearchSuggestCache.matchHistory(key, recentHistoryWords, 10);
        List<String> cached = SUGGEST_CACHE.get(key);
        if (cached != null && !cached.isEmpty()) {
            applyRecSuggestions(SearchSuggestCache.mergeSuggestions(cached, historyHints, 50));
            return;
        }
        if (!historyHints.isEmpty()) {
            applyRecSuggestions(historyHints);
        }
        pendingRecRunnable = () -> {
            pendingRecRunnable = null;
            if (!key.equals(keyword) || isFinishing() || isDestroyed()) return;
            fetchPrimarySuggest(key, historyHints);
        };
        recHandler.postDelayed(pendingRecRunnable, 100L);
    }

    private void fetchPrimarySuggest(final String key, final List<String> historyHints) {
        OkGo.<String>get("https://tv.aiseet.atianqi.com/i-tvbin/qtv_video/search/get_search_smart_box")
                .client(OkGoHelper.getSearchClient())
                .retryCount(0)
                .tag("rec_suggest")
                .params("format", "json")
                .params("page_num", 0)
                .params("page_size", 50)
                .params("key", key)
                .execute(new AbsCallback<String>() {
                    @Override
                    public void onSuccess(Response<String> response) {
                        if (!key.equals(keyword) || isFinishing() || isDestroyed()) return;
                        List<String> online = parseTencentSmartBox(response.body());
                        if (!online.isEmpty()) {
                            SUGGEST_CACHE.put(key, online);
                            applyRecSuggestions(SearchSuggestCache.mergeSuggestions(online, historyHints, 50));
                        } else {
                            fetchFallbackSuggest(key, historyHints);
                        }
                    }

                    @Override
                    public void onError(Response<String> response) {
                        super.onError(response);
                        okhttp3.Call rawCall = response == null ? null : response.getRawCall();
                        if (rawCall != null && rawCall.isCanceled()) return;
                        if (!key.equals(keyword) || isFinishing() || isDestroyed()) return;
                        fetchFallbackSuggest(key, historyHints);
                    }

                    @Override
                    public String convertResponse(okhttp3.Response response) throws Throwable {
                        return response.body() == null ? "" : response.body().string();
                    }
                });
    }

    private void fetchFallbackSuggest(final String key, final List<String> historyHints) {
        OkGo.<String>get("https://suggest.video.iqiyi.com/")
                .client(OkGoHelper.getSearchClient())
                .retryCount(0)
                .tag("rec_suggest")
                .params("if", "mobile")
                .params("key", key)
                .execute(new AbsCallback<String>() {
                    @Override
                    public void onSuccess(Response<String> response) {
                        if (!key.equals(keyword) || isFinishing() || isDestroyed()) return;
                        List<String> online = parseIqiyiSuggest(response.body());
                        if (!online.isEmpty()) {
                            SUGGEST_CACHE.put(key, online);
                            applyRecSuggestions(SearchSuggestCache.mergeSuggestions(online, historyHints, 50));
                        }
                    }

                    @Override
                    public String convertResponse(okhttp3.Response response) throws Throwable {
                        return response.body() == null ? "" : response.body().string();
                    }
                });
    }

    private void applyRecSuggestions(List<String> suggestions) {
        if (suggestions == null || suggestions.isEmpty()) return;
        tHotSearchText.setText("猜你想搜");
        wordAdapter.setNewData(new ArrayList<>(suggestions));
        mGridViewWord.smoothScrollToPosition(0);
    }

    private static List<String> parseTencentSmartBox(String result) {
        ArrayList<String> online = new ArrayList<>();
        if (TextUtils.isEmpty(result)) return online;
        try {
            JsonElement json = JsonParser.parseString(result);
            JsonArray groupDataArr = json.getAsJsonObject()
                    .get("data").getAsJsonObject()
                    .get("search_data").getAsJsonObject()
                    .get("vecGroupData").getAsJsonArray()
                    .get(0).getAsJsonObject()
                    .get("group_data").getAsJsonArray();
            for (JsonElement groupDataElement : groupDataArr) {
                String suggestion = extractSmartBoxKeyword(groupDataElement.getAsJsonObject());
                if (!TextUtils.isEmpty(suggestion)) {
                    online.add(suggestion);
                }
            }
        } catch (Throwable ignored) {
            // Malformed payload triggers fallback suggest provider.
        }
        return SearchSuggestCache.normalizeSuggestions(online, 50);
    }

    private static List<String> parseIqiyiSuggest(String result) {
        ArrayList<String> online = new ArrayList<>();
        if (TextUtils.isEmpty(result)) return online;
        try {
            JsonObject root = JsonParser.parseString(result).getAsJsonObject();
            if (!root.has("data") || !root.get("data").isJsonArray()) return online;
            JsonArray dataArr = root.getAsJsonArray("data");
            for (JsonElement el : dataArr) {
                if (!el.isJsonObject()) continue;
                JsonObject obj = el.getAsJsonObject();
                String name = "";
                if (obj.has("name") && !obj.get("name").isJsonNull()) {
                    name = obj.get("name").getAsString().trim();
                } else if (obj.has("normalize_query") && !obj.get("normalize_query").isJsonNull()) {
                    name = obj.get("normalize_query").getAsString().trim();
                }
                if (!name.isEmpty()) online.add(name);
            }
        } catch (Throwable ignored) {
            // Malformed fallback payload leaves existing history hints intact.
        }
        return SearchSuggestCache.normalizeSuggestions(online, 50);
    }

    private static String extractSmartBoxKeyword(JsonObject groupData) {
        if (groupData == null) return "";
        try {
            JsonObject dt = groupData.getAsJsonObject("dtReportInfo");
            if (dt != null && dt.has("reportData")) {
                JsonObject report = dt.getAsJsonObject("reportData");
                if (report != null && report.has("keyword_txt") && !report.get("keyword_txt").isJsonNull()) {
                    String txt = report.get("keyword_txt").getAsString().trim();
                    if (!txt.isEmpty()) return txt;
                }
            }
        } catch (Throwable ignored) {
            // Fall through to actionArgs / cell_info fallback.
        }
        try {
            JsonObject action = groupData.getAsJsonObject("action");
            if (action != null && action.has("actionArgs")) {
                JsonObject args = action.getAsJsonObject("actionArgs");
                if (args != null && args.has("search_keyword")) {
                    JsonObject kw = args.getAsJsonObject("search_keyword");
                    if (kw != null && kw.has("strVal") && !kw.get("strVal").isJsonNull()) {
                        String txt = kw.get("strVal").getAsString().trim();
                        if (!txt.isEmpty()) return txt;
                    }
                }
            }
        } catch (Throwable ignored) {
            // Fall through to cell_info title fallback.
        }
        try {
            JsonObject cell = groupData.getAsJsonObject("cell_info");
            if (cell != null && cell.has("title") && !cell.get("title").isJsonNull()) {
                return cell.get("title").getAsString().trim();
            }
        } catch (Throwable ignored) {
            // Ignore malformed item.
        }
        return "";
    }

    private void cancelRecSuggest() {
        if (pendingRecRunnable != null) {
            recHandler.removeCallbacks(pendingRecRunnable);
            pendingRecRunnable = null;
        }
        OkGo.getInstance().cancelTag("rec_suggest");
        OkGo.cancelTag(OkGoHelper.getSearchClient(), "rec_suggest");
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
        // 加载热词
        if (hots.size() != 0) {
            wordAdapter.setNewData(hots);
            return;
        }
        OkGo.<String>get("https://node.video.qq.com/x/api/hot_search")
                .params("channdlId", "0")
                .params("_", System.currentTimeMillis())
                .execute(new AbsCallback<String>() {
                    @Override
                    public void onSuccess(Response<String> response) {
                        try {
                            JsonObject mapResult = JsonParser.parseString(response.body())
                                    .getAsJsonObject()
                                    .get("data").getAsJsonObject()
                                    .get("mapResult").getAsJsonObject();
                            List<String> emoji;
                            if(Build.VERSION.SDK_INT <= Build.VERSION_CODES.N)
                                emoji = Arrays.asList(" ❶ "," ❷ "," ❸ "," ❹ "," ❺ "," ❻ "," ❼ "," ❽ "," ❾ "," ❿ "," ⑪ "," ⑫ "," ⑬ "," ⑭ "," ⑮ "," ⑯ "," ⑰ "," ⑱ "," ⑲ "," ⑳ ");
                             else
                                emoji = Arrays.asList("\uD83E\uDD47","\uD83E\uDD48","\uD83E\uDD49"," ❹ "," ❺ "," ❻ "," ❼ "," ❽ "," ❾ "," ❿ "," ⑪ "," ⑫ "," ⑬ "," ⑭ "," ⑮ "," ⑯ "," ⑰ "," ⑱ "," ⑲ "," ⑳ ");
                            JsonArray itemList = mapResult.get("0").getAsJsonObject()
                                    .get("listInfo").getAsJsonArray();
                            for (int i = 0; i < 10; i++) {
                                JsonObject obj = itemList.get(i).getAsJsonObject();
                                String hotKey = obj.get("title").getAsString().trim().replaceAll("<|>|《|》|-", "").split(" ")[0];
                                hots.add(emoji.get(i) + "\uFEFF" + hotKey);
                            }
                            wordAdapter.setNewData(hots);
                        } catch (Throwable th) {
                            th.printStackTrace();
                        }
                    }

                    @Override
                    public String convertResponse(okhttp3.Response response) throws Throwable {
                        return response.body().string();
                    }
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
