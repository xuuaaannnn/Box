package com.github.tvbox.osc.ui.fragment;

import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.base.BaseLazyFragment;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.cache.RoomDataManger;
import com.github.tvbox.osc.core.search.TitleNormalizer;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.event.ServerEvent;
import com.github.tvbox.osc.ui.activity.DetailActivity;
import com.github.tvbox.osc.ui.activity.FastSearchActivity;
import com.github.tvbox.osc.ui.activity.HomeActivity;
import com.github.tvbox.osc.ui.activity.SearchActivity;
import com.github.tvbox.osc.ui.adapter.ContinueWatchingAdapter;
import com.github.tvbox.osc.ui.adapter.HomeHotVodAdapter;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.TvFocusAnimator;
import com.github.tvbox.osc.util.UA;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.AbsCallback;
import com.lzy.okgo.model.Response;
import com.orhanobut.hawk.Hawk;
import com.owen.tvrecyclerview.widget.TvRecyclerView;
import com.owen.tvrecyclerview.widget.V7GridLayoutManager;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import me.jessyan.autosize.utils.AutoSizeUtils;

/**
 * Apple TV+ / Google TV ambient-stage Home feed:
 * Full-bleed cross-fading backdrop + Hero spotlight + Up Next rail + Trending shelf.
 */
public class UserFragment extends BaseLazyFragment {
    private LinearLayout llHeroSpotlight;
    private TextView tvHeroBadge;
    private TextView tvHeroTitle;
    private TextView tvHeroSubtitle;
    private LinearLayout llContinueSection;
    private TextView tvContinueHint;
    private TvRecyclerView rvContinueWatching;
    public static ContinueWatchingAdapter continueWatchingAdapter;
    public static HomeHotVodAdapter homeHotVodAdapter;
    public static TvRecyclerView tvHotListForGrid;
    public static TvRecyclerView tvHotListForLine;

    public static UserFragment newInstance() {
        return new UserFragment();
    }

    @Override
    protected int getLayoutResID() {
        return R.layout.fragment_user;
    }

    @Override
    public void onFragmentResume() {
        super.onFragmentResume();
        refreshContinueWatching();
        primeInitialSpotlight(false);
    }

    @Override
    protected void init() {
        EventBus.getDefault().register(this);
        llHeroSpotlight = findViewById(R.id.llHeroSpotlight);
        tvHeroBadge = findViewById(R.id.tvHeroBadge);
        tvHeroTitle = findViewById(R.id.tvHeroTitle);
        tvHeroSubtitle = findViewById(R.id.tvHeroSubtitle);
        llContinueSection = findViewById(R.id.llContinueSection);
        tvContinueHint = findViewById(R.id.tvContinueHint);
        rvContinueWatching = findViewById(R.id.rvContinueWatching);
        tvHotListForLine = findViewById(R.id.tvHotListForLine);
        tvHotListForGrid = findViewById(R.id.tvHotListForGrid);

        // Continue Watching (16:9 Up Next rail)
        continueWatchingAdapter = new ContinueWatchingAdapter();
        rvContinueWatching.setHasFixedSize(true);
        rvContinueWatching.setAdapter(continueWatchingAdapter);
        rvContinueWatching.setOnItemListener(new TvRecyclerView.OnItemListener() {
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
                VodInfo info = continueWatchingAdapter.getItem(position);
                if (info != null) {
                    applySpotlight(info);
                }
            }

            @Override
            public void onItemClick(TvRecyclerView parent, View itemView, int position) {
            }
        });
        continueWatchingAdapter.setOnItemClickListener((adapter, view, position) -> {
            VodInfo info = continueWatchingAdapter.getItem(position);
            if (info == null) return;
            if (HawkConfig.hotVodDelete) {
                continueWatchingAdapter.remove(position);
                RoomDataManger.deleteVodRecord(info.sourceKey, info);
                Toast.makeText(mContext, getString(R.string.hm_hist_del), Toast.LENGTH_SHORT).show();
                if (continueWatchingAdapter.getData().isEmpty()) {
                    HawkConfig.hotVodDelete = false;
                    refreshContinueWatching();
                }
                return;
            }
            if (ApiConfig.get().getSource(info.sourceKey) != null) {
                Bundle bundle = new Bundle();
                bundle.putString("id", info.id);
                bundle.putString("sourceKey", info.sourceKey);
                jumpActivity(DetailActivity.class, bundle);
            } else {
                openSearchForTitle(info.name);
            }
        });
        continueWatchingAdapter.setOnItemLongClickListener((adapter, view, position) -> {
            HawkConfig.hotVodDelete = !HawkConfig.hotVodDelete;
            continueWatchingAdapter.notifyDataSetChanged();
            updateContinueHint();
            return true;
        });

        // Trending Now (6-col wall when no history; sleek horizontal shelf when Continue Watching is visible)
        tvHotListForGrid.setHasFixedSize(true);
        tvHotListForGrid.setLayoutManager(new V7GridLayoutManager(this.mContext, 6));
        homeHotVodAdapter = new HomeHotVodAdapter(null, "");
        homeHotVodAdapter.setOnItemClickListener((adapter, view, position) -> {
            if (ApiConfig.get().getSourceBeanList().isEmpty()) return;
            Movie.Video vod = (Movie.Video) adapter.getItem(position);
            if (vod == null) return;
            if (vod.id != null && !vod.id.isEmpty()) {
                Bundle bundle = new Bundle();
                bundle.putString("id", vod.id);
                bundle.putString("sourceKey", vod.sourceKey);
                if (vod.id.startsWith("msearch:")) {
                    bundle.putString("title", vod.name);
                    jumpActivity(FastSearchActivity.class, bundle);
                } else {
                    jumpActivity(DetailActivity.class, bundle);
                }
            } else {
                openSearchForTitle(vod.name);
            }
        });
        homeHotVodAdapter.setOnItemLongClickListener((adapter, view, position) -> {
            if (ApiConfig.get().getSourceBeanList().isEmpty()) return false;
            Movie.Video vod = (Movie.Video) adapter.getItem(position);
            if (vod == null) return false;
            Intent newIntent = new Intent(mContext, FastSearchActivity.class);
            newIntent.putExtra("title", vod.name);
            newIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            mActivity.startActivity(newIntent);
            return true;
        });

        TvRecyclerView.OnItemListener cardFocusListener = new TvRecyclerView.OnItemListener() {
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
                Movie.Video vod = homeHotVodAdapter.getItem(position);
                if (vod != null) {
                    applySpotlight(vod);
                }
            }

            @Override
            public void onItemClick(TvRecyclerView parent, View itemView, int position) {
            }
        };
        tvHotListForGrid.setOnItemListener(cardFocusListener);
        tvHotListForGrid.setAdapter(homeHotVodAdapter);
        tvHotListForLine.setOnItemListener(cardFocusListener);
        tvHotListForLine.setAdapter(homeHotVodAdapter);

        refreshContinueWatching();
        initHomeHotVod(homeHotVodAdapter);
    }

    private void applySpotlight(VodInfo info) {
        if (info == null) return;
        if (tvHeroBadge != null) {
            String note = info.playNote == null ? "" : info.playNote.trim();
            tvHeroBadge.setText(note.isEmpty() ? "继续观看" : ("继续观看 · " + note));
        }
        if (tvHeroTitle != null) {
            tvHeroTitle.setText(info.name == null ? "" : info.name.trim());
        }
        if (tvHeroSubtitle != null) {
            StringBuilder sub = new StringBuilder();
            if (info.year > 0) sub.append(info.year);
            if (!TextUtils.isEmpty(info.area)) {
                if (sub.length() > 0) sub.append(" · ");
                sub.append(info.area.trim());
            }
            if (!TextUtils.isEmpty(info.type)) {
                if (sub.length() > 0) sub.append(" · ");
                sub.append(info.type.trim());
            }
            if (sub.length() == 0) {
                sub.append("按确定键继续播放 · 长按可移除记录");
            }
            tvHeroSubtitle.setText(sub.toString());
        }
        if (mActivity instanceof HomeActivity) {
            ((HomeActivity) mActivity).updateAmbientBackdrop(info.pic, true);
        }
    }

    private void applySpotlight(Movie.Video vod) {
        if (vod == null) return;
        if (tvHeroBadge != null) {
            String rate = vod.note == null ? "" : vod.note.trim();
            if (!rate.isEmpty()) {
                tvHeroBadge.setText("★ " + rate + " · 当下热播");
            } else {
                tvHeroBadge.setText("当下热播");
            }
        }
        if (tvHeroTitle != null) {
            tvHeroTitle.setText(vod.name == null ? "" : vod.name.trim());
        }
        if (tvHeroSubtitle != null) {
            StringBuilder sub = new StringBuilder();
            if (!TextUtils.isEmpty(vod.director)) {
                sub.append("导演：").append(vod.director.trim());
            }
            if (!TextUtils.isEmpty(vod.actor)) {
                if (sub.length() > 0) sub.append("  ·  ");
                sub.append("主演：").append(vod.actor.trim());
            }
            if (sub.length() == 0) {
                sub.append("热门精选 · 按确定键检索直连播放线路");
            }
            tvHeroSubtitle.setText(sub.toString());
        }
        if (mActivity instanceof HomeActivity) {
            ((HomeActivity) mActivity).updateAmbientBackdrop(vod.pic, true);
        }
    }

    private void primeInitialSpotlight(boolean force) {
        if (!force && tvHeroTitle != null && !TextUtils.isEmpty(tvHeroTitle.getText())) {
            return;
        }
        if (continueWatchingAdapter != null && !continueWatchingAdapter.getData().isEmpty()) {
            applySpotlight(continueWatchingAdapter.getData().get(0));
        } else if (homeHotVodAdapter != null && !homeHotVodAdapter.getData().isEmpty()) {
            applySpotlight(homeHotVodAdapter.getData().get(0));
        }
    }

    private void openSearchForTitle(String title) {
        if (title == null || title.trim().isEmpty()) return;
        Intent newIntent;
        if (Hawk.get(HawkConfig.FAST_SEARCH_MODE, false)) {
            newIntent = new Intent(mContext, FastSearchActivity.class);
        } else {
            newIntent = new Intent(mContext, SearchActivity.class);
        }
        newIntent.putExtra("title", title);
        newIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        mActivity.startActivity(newIntent);
    }

    public void refreshContinueWatching() {
        if (llContinueSection == null || continueWatchingAdapter == null) return;
        List<VodInfo> rawRecords = RoomDataManger.getAllVodRecord(30);
        List<VodInfo> records = deduplicateHistory(rawRecords, 15);
        boolean hasHistory = !records.isEmpty();
        if (hasHistory) {
            continueWatchingAdapter.setNewData(records);
            llContinueSection.setVisibility(View.VISIBLE);
            tvHotListForLine.setVisibility(View.VISIBLE);
            tvHotListForGrid.setVisibility(View.GONE);
            if (llHeroSpotlight != null && mContext != null) {
                llHeroSpotlight.setPadding(0, AutoSizeUtils.mm2px(mContext, 6), 0, AutoSizeUtils.mm2px(mContext, 4));
            }
        } else {
            continueWatchingAdapter.setNewData(new ArrayList<>());
            llContinueSection.setVisibility(View.GONE);
            tvHotListForLine.setVisibility(View.GONE);
            tvHotListForGrid.setVisibility(View.VISIBLE);
            if (llHeroSpotlight != null && mContext != null) {
                llHeroSpotlight.setPadding(0, AutoSizeUtils.mm2px(mContext, 36), 0, AutoSizeUtils.mm2px(mContext, 22));
            }
        }
        updateContinueHint();
        primeInitialSpotlight(false);
    }

    private static List<VodInfo> deduplicateHistory(List<VodInfo> raw, int limit) {
        List<VodInfo> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return out;
        Set<String> seen = new LinkedHashSet<>();
        for (VodInfo info : raw) {
            if (info == null) continue;
            String norm = TitleNormalizer.normalize(info.name);
            String key = norm.isEmpty() ? (info.sourceKey + ":" + info.id) : norm;
            if (seen.add(key)) {
                out.add(info);
                if (out.size() >= limit) break;
            }
        }
        return out;
    }

    private void updateContinueHint() {
        if (tvContinueHint == null) return;
        tvContinueHint.setText(HawkConfig.hotVodDelete ? "点击卡片删除 · 返回键退出" : "长按移除记录");
    }

    private void initHomeHotVod(HomeHotVodAdapter adapter) {
        try {
            Calendar cal = Calendar.getInstance();
            int year = cal.get(Calendar.YEAR);
            int month = cal.get(Calendar.MONTH) + 1;
            int day = cal.get(Calendar.DATE);
            String today = String.format("%d%d%d", year, month, day);
            String requestDay = Hawk.get("home_hot_day", "");
            if (requestDay.equals(today)) {
                String json = Hawk.get("home_hot", "");
                if (!json.isEmpty()) {
                    adapter.setNewData(loadHots(json));
                    primeInitialSpotlight(false);
                    return;
                }
            }
            String doubanHotURL = "https://movie.douban.com/j/new_search_subjects?sort=U&range=0,10&tags=&playable=1&start=0&year_range=" + year + "," + year;
            String userAgent = UA.random();
            OkGo.<String>get(doubanHotURL).headers("User-Agent", userAgent).execute(new AbsCallback<String>() {
                @Override
                public void onSuccess(Response<String> response) {
                    String netJson = response.body();
                    Hawk.put("home_hot_day", today);
                    Hawk.put("home_hot", netJson);
                    mActivity.runOnUiThread(() -> {
                        adapter.setNewData(loadHots(netJson));
                        primeInitialSpotlight(false);
                    });
                }

                @Override
                public String convertResponse(okhttp3.Response response) throws Throwable {
                    return response.body().string();
                }
            });
        } catch (Throwable th) {
            th.printStackTrace();
        }
    }

    private ArrayList<Movie.Video> loadHots(String json) {
        ArrayList<Movie.Video> result = new ArrayList<>();
        try {
            JsonObject infoJson = new Gson().fromJson(json, JsonObject.class);
            JsonArray array = infoJson.getAsJsonArray("data");
            for (JsonElement ele : array) {
                JsonObject obj = (JsonObject) ele;
                Movie.Video vod = new Movie.Video();
                vod.name = obj.get("title").getAsString();
                vod.note = obj.has("rate") && !obj.get("rate").isJsonNull() ? obj.get("rate").getAsString() : "";
                vod.pic = obj.get("cover").getAsString() + "@User-Agent=" + UA.random() + "@Referer=https://www.douban.com/";
                vod.actor = joinJsonArray(obj, "casts", 3);
                vod.director = joinJsonArray(obj, "directors", 2);
                result.add(vod);
            }
        } catch (Throwable ignored) {
        }
        return result;
    }

    private static String joinJsonArray(JsonObject obj, String field, int max) {
        if (obj == null || !obj.has(field) || !obj.get(field).isJsonArray()) return "";
        JsonArray arr = obj.getAsJsonArray(field);
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (JsonElement el : arr) {
            if (el == null || el.isJsonNull()) continue;
            String val = el.getAsString().trim();
            if (val.isEmpty()) continue;
            if (sb.length() > 0) sb.append(" / ");
            sb.append(val);
            if (++count >= max) break;
        }
        return sb.toString();
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onRefresh(RefreshEvent event) {
        if (event.type == RefreshEvent.TYPE_HISTORY_REFRESH) {
            refreshContinueWatching();
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void server(ServerEvent event) {
        if (event.type == ServerEvent.SERVER_CONNECTION) {
            // Reserved for remote connection indicators.
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        EventBus.getDefault().unregister(this);
    }
}
