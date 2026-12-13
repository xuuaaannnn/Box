package com.github.tvbox.osc.ui.activity;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.content.res.Resources;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.View;
import android.view.animation.AccelerateInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager.widget.ViewPager;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.base.BaseLazyFragment;
import com.github.tvbox.osc.bean.MovieSort;
import com.github.tvbox.osc.core.catalog.DoubanCatalog;
import com.github.tvbox.osc.di.AppGraph;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.server.ControlManager;
import com.github.tvbox.osc.ui.adapter.HomePageAdapter;
import com.github.tvbox.osc.ui.adapter.SortAdapter;
import com.github.tvbox.osc.ui.dialog.TipDialog;
import com.github.tvbox.osc.ui.fragment.GridFragment;
import com.github.tvbox.osc.ui.fragment.LibraryFragment;
import com.github.tvbox.osc.ui.fragment.UserFragment;
import com.github.tvbox.osc.ui.tv.widget.DefaultTransformer;
import com.github.tvbox.osc.ui.tv.widget.FixedSpeedScroller;
import com.github.tvbox.osc.ui.tv.widget.NoScrollViewPager;
import com.github.tvbox.osc.util.AppManager;
import com.github.tvbox.osc.util.FastClickCheckUtil;
import com.github.tvbox.osc.util.ImgUtil;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.TvFocusAnimator;
import com.owen.tvrecyclerview.widget.TvRecyclerView;
import com.owen.tvrecyclerview.widget.V7LinearLayoutManager;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.lang.reflect.Field;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import me.jessyan.autosize.utils.AutoSizeUtils;

public class HomeActivity extends BaseActivity {
    private static final String LIBRARY_TAB_ID = "library:local";

    // takagen99: Added to allow read string
    private static Resources res;

    private View currentView;
    private ImageView ivHomeBackdrop;
    private String lastBackdropUrl = "";
    private Runnable pendingBackdropRunnable;
    private LinearLayout contentLayout;
    private View tvFind;
    private ImageView ivFindIcon;
    private ImageView tvMenu;
    private TextView tvDate;
    private TvRecyclerView mGridView;
    private NoScrollViewPager mViewPager;
    private SortAdapter sortAdapter;
    private HomePageAdapter pageAdapter;
    private final List<BaseLazyFragment> fragments = new ArrayList<>();
    private boolean isDownOrUp = false;
    private boolean sortChange = false;
    private int currentSelected = 0;
    private int sortFocused = 0;
    public View sortFocusView = null;
    private final Handler mHandler = new Handler();
    private long mExitTime = 0;
    private final Runnable mRunnable = new Runnable() {
        @SuppressLint({"DefaultLocale", "SetTextI18n"})
        @Override
        public void run() {
            SimpleDateFormat timeFormat = new SimpleDateFormat("HH:mm", Locale.getDefault());
            tvDate.setText(timeFormat.format(new Date()));
            mHandler.postDelayed(this, 10_000);
        }
    };

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_home;
    }

    boolean useCacheConfig = true;

    @Override
    protected void init() {
        res = getResources();

        EventBus.getDefault().register(this);
        ControlManager.get().startServer();
        App.startWebserver();
        initView();
        initHomeCatalog();
        useCacheConfig = true;
        Intent intent = getIntent();
        if (intent != null && intent.getExtras() != null) {
            Bundle bundle = intent.getExtras();
            useCacheConfig = bundle.getBoolean("useCache", true);
        }
        initData();
    }

    public static Resources getRes() {
        return res;
    }

    private void initView() {
        this.ivHomeBackdrop = findViewById(R.id.ivHomeBackdrop);
        this.tvFind = findViewById(R.id.tvFind);
        this.ivFindIcon = findViewById(R.id.ivFindIcon);
        this.tvMenu = findViewById(R.id.tvMenu);
        this.tvDate = findViewById(R.id.tvDate);
        this.contentLayout = findViewById(R.id.contentLayout);
        this.mGridView = findViewById(R.id.mGridViewCategory);
        this.mViewPager = findViewById(R.id.mViewPager);
        this.sortAdapter = new SortAdapter();
        this.mGridView.setLayoutManager(new V7LinearLayoutManager(this.mContext, 0, false));
        this.mGridView.setSpacingWithMargins(0, AutoSizeUtils.dp2px(this.mContext, 8.0f));
        this.mGridView.setAdapter(this.sortAdapter);

        sortAdapter.registerAdapterDataObserver(new RecyclerView.AdapterDataObserver() {
            @Override
            public void onChanged() {
                mGridView.post(() -> {
                    View firstChild = Objects.requireNonNull(mGridView.getLayoutManager()).findViewByPosition(0);
                    if (firstChild != null) {
                        mGridView.setSelectedPosition(0);
                        firstChild.requestFocus();
                    }
                });
            }
        });

        this.mGridView.setOnItemListener(new TvRecyclerView.OnItemListener() {
            private long lastSortFocusAt = 0L;

            public void onItemPreSelected(TvRecyclerView tvRecyclerView, View view, int position) {
                if (view != null) {
                    TvFocusAnimator.animatePillFocus(view, false, lastSortFocusAt);
                    boolean keepActive = (position == currentSelected);
                    view.setActivated(keepActive);
                    if (!keepActive) {
                        view.findViewById(R.id.tvFilter).setVisibility(View.GONE);
                    }
                }
            }

            public void onItemSelected(TvRecyclerView tvRecyclerView, View view, int position) {
                if (view != null) {
                    HomeActivity.this.currentView = view;
                    HomeActivity.this.isDownOrUp = false;
                    HomeActivity.this.sortChange = true;
                    long now = SystemClock.elapsedRealtime();
                    TvFocusAnimator.animatePillFocus(view, true, lastSortFocusAt);
                    lastSortFocusAt = now;
                    view.setActivated(true);
                    if (position == -1) {
                        position = 0;
                        HomeActivity.this.mGridView.setSelection(0);
                    }
                    MovieSort.SortData sortData = sortAdapter.getItem(position);
                    if (null != sortData && !sortData.filters.isEmpty()) {
                        showFilterIcon(sortData.filterSelectCount());
                    }
                    HomeActivity.this.sortFocusView = view;
                    HomeActivity.this.sortFocused = position;
                    mHandler.removeCallbacks(mDataRunnable);
                    mHandler.postDelayed(mDataRunnable, 160);
                }
            }

            @Override
            public void onItemClick(TvRecyclerView parent, View itemView, int position) {
                if (itemView != null && currentSelected == position) {
                    BaseLazyFragment baseLazyFragment = fragments.get(currentSelected);
                    if ((baseLazyFragment instanceof GridFragment) && !sortAdapter.getItem(position).filters.isEmpty()) {
                        ((GridFragment) baseLazyFragment).showFilter();
                    }
                }
            }
        });

        this.mGridView.setOnInBorderKeyEventListener((direction, view) -> {
            if (direction == View.FOCUS_UP) {
                BaseLazyFragment baseLazyFragment = fragments.get(sortFocused);
                if (baseLazyFragment instanceof GridFragment) {
                    ((GridFragment) baseLazyFragment).forceRefresh();
                }
            }
            if (direction != View.FOCUS_DOWN) {
                return false;
            }
            BaseLazyFragment baseLazyFragment = fragments.get(sortFocused);
            if (!(baseLazyFragment instanceof GridFragment)) {
                return false;
            }
            return !((GridFragment) baseLazyFragment).isLoad();
        });

        View.OnFocusChangeListener topPillFocus = new View.OnFocusChangeListener() {
            private long lastAt = 0L;

            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                long now = SystemClock.elapsedRealtime();
                TvFocusAnimator.animatePillFocus(v, hasFocus, lastAt);
                if (hasFocus) lastAt = now;
            }
        };
        if (ivFindIcon != null) {
            ivFindIcon.setColorFilter(getResources().getColor(R.color.cinema_text_secondary));
        }
        tvFind.setOnFocusChangeListener((v, hasFocus) -> {
            topPillFocus.onFocusChange(v, hasFocus);
            if (ivFindIcon != null) {
                ivFindIcon.setColorFilter(getResources().getColor(
                        hasFocus ? R.color.cinema_text_on_light : R.color.cinema_text_secondary));
            }
        });
        tvMenu.setOnFocusChangeListener(topPillFocus);

        tvFind.setOnClickListener(view -> {
            FastClickCheckUtil.check(view);
            jumpActivity(SearchActivity.class);
        });
        tvMenu.setOnClickListener(view -> {
            FastClickCheckUtil.check(view);
            jumpActivity(SettingActivity.class);
        });
        tvMenu.setOnLongClickListener(view -> {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null)));
            return true;
        });

        setLoadSir(this.contentLayout);
    }

    public static boolean reHome(Context appContext) {
        Intent intent = new Intent(appContext, HomeActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK);
        Bundle bundle = new Bundle();
        bundle.putBoolean("useCache", true);
        intent.putExtras(bundle);
        appContext.startActivity(intent);
        return true;
    }

    private void initHomeCatalog() {
        showSuccess();
        List<MovieSort.SortData> categories = new ArrayList<>(DoubanCatalog.createCategories(getString(R.string.app_home)));
        categories.add(new MovieSort.SortData(LIBRARY_TAB_ID, "片库"));
        sortAdapter.setNewData(categories);
        initViewPager();
    }

    private boolean dataInitOk = false;
    private boolean jarInitOk = false;

    private void initData() {
        mGridView.requestFocus();

        if (dataInitOk && jarInitOk) {
            showSuccess();
            if (hasPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
                LOG.e("有");
            } else {
                LOG.e("无");
            }
            return;
        }
        if (dataInitOk && !jarInitOk) {
            if (!ApiConfig.get().getSpider().isEmpty()) {
                ApiConfig.get().loadJar(useCacheConfig, ApiConfig.get().getSpider(), new ApiConfig.LoadConfigCallback() {
                    @Override
                    public void success() {
                        jarInitOk = true;
                        mHandler.postDelayed(() -> {
                            if (!useCacheConfig) {
                                Toast.makeText(HomeActivity.this, getString(R.string.hm_ok), Toast.LENGTH_SHORT).show();
                            }
                            initData();
                        }, 50);
                    }

                    @Override
                    public void retry() {
                    }

                    @Override
                    public void error(String msg) {
                        jarInitOk = true;
                        dataInitOk = true;
                        mHandler.postDelayed(() -> {
                            if ("".equals(msg))
                                Toast.makeText(HomeActivity.this, getString(R.string.hm_notok), Toast.LENGTH_SHORT).show();
                            else
                                Toast.makeText(HomeActivity.this, msg, Toast.LENGTH_SHORT).show();
                            initData();
                        }, 50);
                    }
                });
            }
            return;
        }
        ApiConfig.get().loadConfig(useCacheConfig, new ApiConfig.LoadConfigCallback() {
            TipDialog dialog = null;

            @Override
            public void retry() {
                mHandler.post(HomeActivity.this::initData);
            }

            @Override
            public void success() {
                dataInitOk = true;
                if (ApiConfig.get().getSpider().isEmpty()) {
                    jarInitOk = true;
                }
                mHandler.postDelayed(HomeActivity.this::initData, 50);
            }

            @Override
            public void error(String msg) {
                if (msg.equalsIgnoreCase("-1")) {
                    mHandler.post(() -> {
                        dataInitOk = true;
                        jarInitOk = true;
                        initData();
                    });
                    return;
                }
                mHandler.post(() -> {
                    if (dialog == null)
                        dialog = new TipDialog(HomeActivity.this, msg, getString(R.string.hm_retry), getString(R.string.hm_cancel), new TipDialog.OnListener() {
                            @Override
                            public void left() {
                                mHandler.post(() -> {
                                    initData();
                                    dialog.hide();
                                });
                            }

                            @Override
                            public void right() {
                                dataInitOk = true;
                                jarInitOk = true;
                                mHandler.post(() -> {
                                    initData();
                                    dialog.hide();
                                });
                            }

                            @Override
                            public void cancel() {
                                dataInitOk = true;
                                jarInitOk = true;
                                mHandler.post(() -> {
                                    initData();
                                    dialog.hide();
                                });
                            }
                        });
                    if (!dialog.isShowing())
                        dialog.show();
                });
            }
        }, this);
    }

    private void initViewPager() {
        fragments.clear();
        if (sortAdapter.getData().size() > 0) {
            for (MovieSort.SortData data : sortAdapter.getData()) {
                if ("my0".equals(data.id)) {
                    fragments.add(UserFragment.newInstance());
                } else if (LIBRARY_TAB_ID.equals(data.id)) {
                    fragments.add(LibraryFragment.newInstance());
                } else {
                    fragments.add(GridFragment.newInstance(data));
                }
            }
            pageAdapter = new HomePageAdapter(getSupportFragmentManager(), fragments);
            try {
                Field field = ViewPager.class.getDeclaredField("mScroller");
                field.setAccessible(true);
                FixedSpeedScroller scroller = new FixedSpeedScroller(mContext, new AccelerateInterpolator());
                field.set(mViewPager, scroller);
                scroller.setmDuration(260);
            } catch (Exception ignored) {
            }
            mViewPager.setPageTransformer(true, new DefaultTransformer());
            mViewPager.setAdapter(pageAdapter);
            mViewPager.setCurrentItem(currentSelected, false);
        }
    }

    @Override
    public void onBackPressed() {
        if (isLoading()) {
            refreshEmpty();
            return;
        }
        if (currentSelected >= 0 && currentSelected < fragments.size()) {
            BaseLazyFragment current = fragments.get(currentSelected);
            if (current instanceof UserFragment && ((UserFragment) current).exitDeleteMode()) {
                return;
            }
            if (current instanceof LibraryFragment && ((LibraryFragment) current).exitDeleteMode()) {
                return;
            }
        }

        if (this.fragments.isEmpty() || this.sortFocused >= this.fragments.size() || this.sortFocused < 0) {
            doExit();
            return;
        }

        BaseLazyFragment active = this.fragments.get(this.sortFocused);
        if (active instanceof GridFragment) {
            GridFragment grid = (GridFragment) active;
            if (grid.restoreView()) {
                return;
            }
            if (this.sortFocusView != null && !this.sortFocusView.isFocused()) {
                this.sortFocusView.requestFocus();
            } else if (this.sortFocused != 0) {
                this.mGridView.setSelection(0);
            } else {
                doExit();
            }
        } else if (active instanceof LibraryFragment) {
            LibraryFragment lib = (LibraryFragment) active;
            if (lib.canScrollUp()) {
                lib.scrollToTop();
            }
            if (this.sortFocusView != null && !this.sortFocusView.isFocused()) {
                this.sortFocusView.requestFocus();
            } else {
                this.mGridView.setSelection(0);
            }
        } else if (active instanceof UserFragment) {
            if (UserFragment.tvHotListForGrid != null && UserFragment.tvHotListForGrid.canScrollVertically(-1)) {
                UserFragment.tvHotListForGrid.scrollToPosition(0);
            }
            if (this.sortFocusView != null && !this.sortFocusView.isFocused()) {
                this.sortFocusView.requestFocus();
            } else {
                doExit();
            }
        } else {
            doExit();
        }
    }

    private void doExit() {
        if (System.currentTimeMillis() - mExitTime < 2000) {
            AppManager.getInstance().finishAllActivity();
            EventBus.getDefault().unregister(this);
            ControlManager.get().stopServer();
            finish();
            android.os.Process.killProcess(android.os.Process.myPid());
            System.exit(0);
        } else {
            mExitTime = System.currentTimeMillis();
            Toast.makeText(mContext, getString(R.string.hm_exit), Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        mHandler.post(mRunnable);
    }

    @Override
    protected void onPause() {
        super.onPause();
        mHandler.removeCallbacksAndMessages(null);
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void refresh(RefreshEvent event) {
        if (event.type == RefreshEvent.TYPE_PUSH_URL) {
            if (ApiConfig.get().getSource("push_agent") != null) {
                Intent newIntent = new Intent(mContext, DetailActivity.class);
                newIntent.putExtra("id", (String) event.obj);
                newIntent.putExtra("sourceKey", "push_agent");
                newIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                HomeActivity.this.startActivity(newIntent);
            }
        } else if (event.type == RefreshEvent.TYPE_API_URL_CHANGE) {
            if (event.obj instanceof String) {
                String pushedApi = ((String) event.obj).trim();
                if (!pushedApi.isEmpty()) {
                    AppGraph.get().settings().updateSource(
                            s -> s.toBuilder().apiUrl(pushedApi).recordApiHistory(pushedApi).build());
                }
            }
            com.github.tvbox.osc.viewmodel.SourceViewModel.clearSearchCache();
            dataInitOk = false;
            jarInitOk = false;
            useCacheConfig = false;
            initData();
        }
    }

    public void updateAmbientBackdrop(String picUrl, boolean heroEmphasis) {
        if (ivHomeBackdrop == null || isFinishing() || isDestroyed()) return;
        float targetAlpha = heroEmphasis ? 0.78f : 0.42f;
        if (Math.abs(ivHomeBackdrop.getAlpha() - targetAlpha) > 0.02f) {
            ivHomeBackdrop.animate().alpha(targetAlpha).setDuration(240).start();
        }
        if (picUrl == null || picUrl.trim().isEmpty()) return;
        final String trimmed = picUrl.trim();
        if (trimmed.equals(lastBackdropUrl)) return;
        if (pendingBackdropRunnable != null) {
            mHandler.removeCallbacks(pendingBackdropRunnable);
        }
        pendingBackdropRunnable = () -> {
            pendingBackdropRunnable = null;
            if (isFinishing() || isDestroyed() || ivHomeBackdrop == null) return;
            lastBackdropUrl = trimmed;
            ImgUtil.loadAmbientBackdrop(trimmed, ivHomeBackdrop);
        };
        mHandler.postDelayed(pendingBackdropRunnable, 90L);
    }

    private void showFilterIcon(int count) {
        if (currentView == null) return;
        boolean activated = count > 0;
        ImageView imgView = currentView.findViewById(R.id.tvFilter);
        if (imgView != null) {
            imgView.setVisibility(View.VISIBLE);
            int tint = activated
                    ? getResources().getColor(R.color.cinema_badge_gold)
                    : getResources().getColor(currentView.isFocused() ? R.color.cinema_text_on_light : R.color.cinema_text_primary);
            imgView.setColorFilter(tint);
        }
    }

    private final Runnable mDataRunnable = new Runnable() {
        @Override
        public void run() {
            if (sortChange) {
                sortChange = false;
                if (sortFocused != currentSelected) {
                    int prevSelected = currentSelected;
                    currentSelected = sortFocused;
                    if (mGridView.getLayoutManager() != null) {
                        View prevView = mGridView.getLayoutManager().findViewByPosition(prevSelected);
                        if (prevView != null) {
                            prevView.setActivated(false);
                            View prevFilter = prevView.findViewById(R.id.tvFilter);
                            if (prevFilter != null) prevFilter.setVisibility(View.GONE);
                        }
                        View newView = mGridView.getLayoutManager().findViewByPosition(currentSelected);
                        if (newView != null) {
                            newView.setActivated(true);
                        }
                    }
                    mViewPager.setCurrentItem(sortFocused, false);
                    if (ivHomeBackdrop != null) {
                        ivHomeBackdrop.animate().alpha(sortFocused == 0 ? 0.78f : 0.42f).setDuration(240).start();
                    }
                }
            }
        }
    };

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event != null && event.getAction() == KeyEvent.ACTION_DOWN
                && event.getKeyCode() == KeyEvent.KEYCODE_SEARCH) {
            jumpActivity(SearchActivity.class);
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        EventBus.getDefault().unregister(this);
    }

    private void refreshEmpty() {
        initHomeCatalog();
    }
}
