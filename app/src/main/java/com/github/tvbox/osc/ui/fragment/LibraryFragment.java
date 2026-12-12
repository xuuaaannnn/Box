package com.github.tvbox.osc.ui.fragment;

import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.widget.TextView;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.base.BaseLazyFragment;
import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.cache.RoomDataManger;
import com.github.tvbox.osc.cache.VodCollect;
import com.github.tvbox.osc.core.search.TitleNormalizer;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.ui.activity.DetailActivity;
import com.github.tvbox.osc.ui.activity.HomeActivity;
import com.github.tvbox.osc.ui.activity.PushActivity;
import com.github.tvbox.osc.ui.activity.SearchActivity;
import com.github.tvbox.osc.ui.adapter.CollectAdapter;
import com.github.tvbox.osc.ui.adapter.HistoryAdapter;
import com.github.tvbox.osc.ui.dialog.ConfirmClearDialog;
import com.github.tvbox.osc.util.FastClickCheckUtil;
import com.github.tvbox.osc.util.TvFocusAnimator;
import com.owen.tvrecyclerview.widget.TvRecyclerView;
import com.owen.tvrecyclerview.widget.V7GridLayoutManager;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Unified "片库" tab consolidating Watch History, Favorites, Cloud Drive, and Phone Push.
 */
public class LibraryFragment extends BaseLazyFragment {
    private TextView tabHistory;
    private TextView tabCollect;
    private TextView btnManage;
    private TextView btnClear;
    private TextView btnPush;
    private TvRecyclerView rvGrid;
    private TextView tvEmpty;

    private HistoryAdapter historyAdapter;
    private CollectAdapter collectAdapter;
    private boolean showCollect = false;
    private boolean deleteMode = false;

    public static LibraryFragment newInstance() {
        return new LibraryFragment();
    }

    @Override
    protected int getLayoutResID() {
        return R.layout.fragment_library;
    }

    @Override
    protected void init() {
        EventBus.getDefault().register(this);
        tabHistory = findViewById(R.id.tabHistory);
        tabCollect = findViewById(R.id.tabCollect);
        btnManage = findViewById(R.id.btnLibManage);
        btnClear = findViewById(R.id.btnLibClear);
        btnPush = findViewById(R.id.btnLibPush);
        rvGrid = findViewById(R.id.rvLibraryGrid);
        tvEmpty = findViewById(R.id.tvLibraryEmpty);

        rvGrid.setHasFixedSize(true);
        rvGrid.setLayoutManager(new V7GridLayoutManager(mContext, 5));
        rvGrid.setOnItemListener(new TvRecyclerView.OnItemListener() {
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
                if (mActivity instanceof HomeActivity) {
                    String pic = null;
                    if (showCollect && collectAdapter != null && position >= 0 && position < collectAdapter.getData().size()) {
                        VodCollect c = collectAdapter.getData().get(position);
                        if (c != null) pic = c.pic;
                    } else if (!showCollect && historyAdapter != null && position >= 0 && position < historyAdapter.getData().size()) {
                        VodInfo h = historyAdapter.getData().get(position);
                        if (h != null) pic = h.pic;
                    }
                    if (pic != null) {
                        ((HomeActivity) mActivity).updateAmbientBackdrop(pic, false);
                    }
                }
            }

            @Override
            public void onItemClick(TvRecyclerView parent, View itemView, int position) {
            }
        });

        historyAdapter = new HistoryAdapter();
        historyAdapter.setOnItemClickListener((adapter, view, position) -> {
            FastClickCheckUtil.check(view);
            VodInfo info = historyAdapter.getItem(position);
            if (info == null) return;
            if (deleteMode) {
                historyAdapter.remove(position);
                RoomDataManger.deleteVodRecord(info.sourceKey, info);
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_HISTORY_REFRESH));
                updateEmptyState();
                return;
            }
            if (ApiConfig.get().getSource(info.sourceKey) != null) {
                Bundle bundle = new Bundle();
                bundle.putString("id", info.id);
                bundle.putString("sourceKey", info.sourceKey);
                jumpActivity(DetailActivity.class, bundle);
            } else {
                Intent intent = new Intent(mContext, SearchActivity.class);
                intent.putExtra("title", info.name);
                startActivity(intent);
            }
        });

        collectAdapter = new CollectAdapter();
        collectAdapter.setOnItemClickListener((adapter, view, position) -> {
            FastClickCheckUtil.check(view);
            VodCollect info = collectAdapter.getItem(position);
            if (info == null) return;
            if (deleteMode) {
                collectAdapter.remove(position);
                RoomDataManger.deleteVodCollect(info.getId());
                updateEmptyState();
                return;
            }
            if (ApiConfig.get().getSource(info.sourceKey) != null) {
                Bundle bundle = new Bundle();
                bundle.putString("id", info.vodId);
                bundle.putString("sourceKey", info.sourceKey);
                jumpActivity(DetailActivity.class, bundle);
            } else {
                Intent intent = new Intent(mContext, SearchActivity.class);
                intent.putExtra("title", info.name);
                startActivity(intent);
            }
        });

        tabHistory.setOnClickListener(v -> switchSection(false));
        tabCollect.setOnClickListener(v -> switchSection(true));
        btnManage.setOnClickListener(v -> {
            setDeleteMode(!deleteMode);
            refreshCurrentSection();
        });
        btnClear.setOnClickListener(v -> {
            ConfirmClearDialog dialog = new ConfirmClearDialog(
                    mContext, showCollect ? "Collect" : "History", this::refreshCurrentSection);
            dialog.show();
        });
        btnPush.setOnClickListener(v -> {
            FastClickCheckUtil.check(v);
            jumpActivity(PushActivity.class);
        });

        // Default to Favorites if user has saved items, otherwise Watch History.
        List<VodCollect> collects = RoomDataManger.getAllVodCollect();
        showCollect = collects != null && !collects.isEmpty();
        switchSection(showCollect);
    }

    private void setDeleteMode(boolean enabled) {
        deleteMode = enabled;
        if (historyAdapter != null) historyAdapter.setDeleteMode(enabled);
        if (collectAdapter != null) collectAdapter.setDeleteMode(enabled);
    }

    public boolean exitDeleteMode() {
        if (deleteMode) {
            setDeleteMode(false);
            refreshCurrentSection();
            return true;
        }
        return false;
    }

    private void switchSection(boolean collect) {
        showCollect = collect;
        setDeleteMode(false);
        tabHistory.setSelected(!collect);
        tabCollect.setSelected(collect);
        rvGrid.setAdapter(collect ? collectAdapter : historyAdapter);
        refreshCurrentSection();
    }

    public void refreshCurrentSection() {
        if (rvGrid == null) return;
        btnManage.setText(deleteMode ? "完成" : "管理");
        if (showCollect) {
            List<VodCollect> items = RoomDataManger.getAllVodCollect();
            collectAdapter.setNewData(items == null ? new ArrayList<>() : items);
        } else {
            List<VodInfo> raw = RoomDataManger.getAllVodRecord(80);
            List<VodInfo> dedup = new ArrayList<>();
            if (raw != null) {
                Set<String> seen = new LinkedHashSet<>();
                for (VodInfo info : raw) {
                    if (info == null) continue;
                    String norm = TitleNormalizer.normalize(info.name);
                    String key = norm.isEmpty() ? (info.sourceKey + ":" + info.id) : norm;
                    if (seen.add(key)) {
                        dedup.add(info);
                    }
                }
            }
            historyAdapter.setNewData(dedup);
        }
        updateEmptyState();
    }

    private void updateEmptyState() {
        if (tvEmpty == null) return;
        boolean empty = showCollect
                ? collectAdapter.getData().isEmpty()
                : historyAdapter.getData().isEmpty();
        tvEmpty.setText(showCollect ? "暂无收藏，在影片详情页点击“收藏”即可加入" : "暂无观看历史");
        tvEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
    }

    @Override
    public void onFragmentResume() {
        super.onFragmentResume();
        refreshCurrentSection();
    }

    public boolean canScrollUp() {
        return rvGrid != null && rvGrid.canScrollVertically(-1);
    }

    public void scrollToTop() {
        if (rvGrid != null) rvGrid.scrollToPosition(0);
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onRefresh(RefreshEvent event) {
        if (event.type == RefreshEvent.TYPE_HISTORY_REFRESH) {
            refreshCurrentSection();
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        EventBus.getDefault().unregister(this);
    }
}
