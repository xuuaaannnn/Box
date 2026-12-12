package com.github.tvbox.osc.ui.activity;

import android.app.AlertDialog;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.github.tvbox.osc.BuildConfig;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.core.config.PlaybackConfig;
import com.github.tvbox.osc.core.config.PreferenceConfig;
import com.github.tvbox.osc.core.config.SettingsStore;
import com.github.tvbox.osc.di.AppGraph;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.server.ControlManager;
import com.github.tvbox.osc.ui.adapter.SelectDialogAdapter;
import com.github.tvbox.osc.ui.dialog.AboutDialog;
import com.github.tvbox.osc.ui.dialog.ApiDialog;
import com.github.tvbox.osc.ui.dialog.BackupDialog;
import com.github.tvbox.osc.ui.dialog.ResetDialog;
import com.github.tvbox.osc.ui.dialog.SearchCheckboxDialog;
import com.github.tvbox.osc.ui.dialog.SelectDialog;
import com.github.tvbox.osc.util.AppExecutors;
import com.github.tvbox.osc.util.AppManager;
import com.github.tvbox.osc.util.FastClickCheckUtil;
import com.github.tvbox.osc.util.FileUtils;
import com.github.tvbox.osc.util.LocaleHelper;
import com.github.tvbox.osc.util.OkGoHelper;
import com.github.tvbox.osc.util.PlayerHelper;
import com.github.tvbox.osc.util.SearchHelper;
import com.github.tvbox.osc.util.TvFocusAnimator;

import org.greenrobot.eventbus.EventBus;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;

import okhttp3.HttpUrl;

/**
 * Minimalist Apple tvOS / Google TV grouped Settings screen.
 * Data-driven RecyclerView replacing legacy hardcoded multi-column layouts and ViewPager wrappers.
 */
public class SettingActivity extends BaseActivity {
    private static final int[] HISTORY_LIMIT_VALUES = {20, 40, 60, 80, 100};

    private RecyclerView rvSettings;
    private TextView tvRemoteAddress;
    private SettingAdapter adapter;
    private final List<RowItem> items = new ArrayList<>();

    private SettingsStore settings;
    private String initialApi;
    private int initialDns;
    private String initialLocale;
    private String cacheSizeText = "计算中...";
    private final ExecutorService cacheExecutor = AppExecutors.newSingle("setting-cache");

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_setting;
    }

    @Override
    protected void init() {
        settings = AppGraph.get().settings();
        initialApi = settings.source().apiUrl;
        initialDns = settings.network().dohIndex;
        initialLocale = settings.preference().localeCode;

        rvSettings = findViewById(R.id.rvSettings);
        tvRemoteAddress = findViewById(R.id.tvRemoteAddress);

        String remoteAddr = safeRemoteAddress();
        if (!TextUtils.isEmpty(remoteAddr)) {
            tvRemoteAddress.setText("手机远程配置：" + remoteAddr);
        }

        adapter = new SettingAdapter(items);
        rvSettings.setLayoutManager(new LinearLayoutManager(this));
        rvSettings.setAdapter(adapter);

        rebuildRows();
        refreshCacheSizeAsync();

        rvSettings.post(() -> {
            RecyclerView.ViewHolder firstRow = rvSettings.findViewHolderForAdapterPosition(1);
            if (firstRow != null && firstRow.itemView != null) {
                firstRow.itemView.requestFocus();
            }
        });
    }

    private String safeRemoteAddress() {
        try {
            return ControlManager.get().getAddress(false);
        } catch (Throwable ignored) {
            return "";
        }
    }

    private void rebuildRows() {
        items.clear();

        items.add(RowItem.header("配置与内容"));
        items.add(RowItem.row("配置地址", this::displayApiUrl, this::openApiDialog));
        items.add(RowItem.row("线路管理", this::displayRouteCount, this::openRouteManager));
        items.add(RowItem.row("清理缓存", () -> cacheSizeText, this::confirmClearCache));

        items.add(RowItem.header("播放与画面"));
        items.add(RowItem.row("详情页窗口预览",
                () -> settings.playback().showPreview ? "开启" : "关闭",
                () -> settings.updatePlayback(p -> p.toBuilder().showPreview(!p.showPreview).build())));
        items.add(RowItem.row("画面比例",
                () -> PlayerHelper.getScaleName(settings.playback().scaleType),
                this::openScaleDialog));
        items.add(RowItem.row("后台播放", this::displayBgPlayMode, this::openBgPlayDialog));
        items.add(RowItem.row("视频渲染",
                () -> PlayerHelper.getRenderName(settings.playback().renderType),
                this::toggleRenderType));
        items.add(RowItem.row("扩展解码模式", this::displayExoRendererMode, this::cycleExoRendererMode));
        items.add(RowItem.row("切片广告过滤",
                () -> settings.playback().adPurifyEnabled ? "开启" : "关闭",
                () -> settings.updatePlayback(p -> p.toBuilder().adPurifyEnabled(!p.adPurifyEnabled).build())));

        items.add(RowItem.header("系统与数据"));
        items.add(RowItem.row("历史记录上限", this::displayHistoryLimit, this::cycleHistoryLimit));
        items.add(RowItem.row("安全 DNS (DoH)", this::displayDns, this::openDnsDialog));
        items.add(RowItem.row("备份与恢复", () -> "导出 / 导入", () -> new BackupDialog(this).show()));
        items.add(RowItem.row("显示语言",
                () -> settings.preference().isChinese() ? "简体中文" : "English",
                this::toggleLocale));
        items.add(RowItem.row("重置配置", () -> "恢复默认", () -> new ResetDialog(this).show()));
        items.add(RowItem.row("关于", () -> "v" + BuildConfig.VERSION_NAME, () -> new AboutDialog(this).show()));

        adapter.notifyDataSetChanged();
    }

    private String displayApiUrl() {
        String api = settings.source().apiUrl;
        return TextUtils.isEmpty(api) ? "未配置" : api;
    }

    private String displayRouteCount() {
        List<SourceBean> all = ApiConfig.get().getSourceBeanList();
        int total = 0;
        for (SourceBean sb : all) {
            if (sb != null && sb.isSearchable()) total++;
        }
        HashMap<String, String> checked = SearchHelper.getSourcesForSearch();
        int enabled = 0;
        for (SourceBean sb : all) {
            if (sb != null && sb.isSearchable() && (checked == null || checked.containsKey(sb.getKey()))) {
                enabled++;
            }
        }
        return total == 0 ? "暂无配置" : ("已启用 " + enabled + " / " + total);
    }

    private String displayBgPlayMode() {
        int mode = settings.playback().backgroundPlayMode;
        if (mode == PlaybackConfig.BG_AUDIO) return "后台音频";
        if (mode == PlaybackConfig.BG_PIP) return "画中画";
        return "关闭";
    }

    private String displayExoRendererMode() {
        String[] array = getResources().getStringArray(R.array.media_content_ExoPlayer_renderer_mode);
        return array[settings.playback().exoRendererMode % array.length];
    }

    private void cycleExoRendererMode() {
        String[] array = getResources().getStringArray(R.array.media_content_ExoPlayer_renderer_mode);
        settings.updatePlayback(p -> p.toBuilder().exoRendererMode((p.exoRendererMode + 1) % array.length).build());
    }

    private String displayHistoryLimit() {
        return settings.preference().historyLimitCount() + " 条";
    }

    private String displayDns() {
        int pos = settings.network().dohIndex;
        if (pos < 0 || pos >= OkGoHelper.dnsHttpsList.size()) pos = 0;
        return OkGoHelper.dnsHttpsList.get(pos);
    }

    private void openApiDialog() {
        ApiDialog dialog = new ApiDialog(this);
        EventBus.getDefault().register(dialog);
        dialog.setOnListener(api -> {
            settings.updateSource(s -> s.toBuilder().apiUrl(api).recordApiHistory(api).build());
            adapter.notifyDataSetChanged();
            reloadApiConfigNow();
        });
        dialog.setOnDismissListener(d -> {
            hideSystemUI(true);
            EventBus.getDefault().unregister(dialog);
            adapter.notifyDataSetChanged();
        });
        dialog.show();
    }

    private void reloadApiConfigNow() {
        Toast.makeText(this, "正在加载接口配置...", Toast.LENGTH_SHORT).show();
        com.github.tvbox.osc.viewmodel.SourceViewModel.clearSearchCache();
        ApiConfig.get().loadConfig(false, new ApiConfig.LoadConfigCallback() {
            @Override
            public void retry() {
            }

            @Override
            public void success() {
                String spider = ApiConfig.get().getSpider();
                if (spider != null && !spider.isEmpty()) {
                    ApiConfig.get().loadJar(false, spider, new ApiConfig.LoadConfigCallback() {
                        @Override public void retry() {}
                        @Override public void success() { notifyConfigReloaded(true, null); }
                        @Override public void error(String msg) { notifyConfigReloaded(true, msg); }
                    });
                } else {
                    notifyConfigReloaded(true, null);
                }
            }

            @Override
            public void error(String msg) {
                notifyConfigReloaded(false, msg);
            }
        }, this);
    }

    private void notifyConfigReloaded(boolean ok, String msg) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            adapter.notifyDataSetChanged();
            if (ok) {
                Toast.makeText(this, getString(R.string.hm_ok), Toast.LENGTH_SHORT).show();
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_API_URL_CHANGE, null));
            } else {
                Toast.makeText(this, TextUtils.isEmpty(msg) ? getString(R.string.hm_notok) : msg, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void openRouteManager() {
        List<SourceBean> searchable = new ArrayList<>();
        for (SourceBean sb : ApiConfig.get().getSourceBeanList()) {
            if (sb != null && sb.isSearchable()) searchable.add(sb);
        }
        if (searchable.isEmpty()) {
            Toast.makeText(this, "请先配置影视接口", Toast.LENGTH_SHORT).show();
            return;
        }
        HashMap<String, String> checked = SearchHelper.getSourcesForSearch();
        SearchCheckboxDialog dialog = new SearchCheckboxDialog(this, searchable, checked);
        dialog.setOnDismissListener(d -> adapter.notifyDataSetChanged());
        dialog.show();
    }

    private void confirmClearCache() {
        new AlertDialog.Builder(this)
                .setTitle("清理缓存")
                .setMessage("清除图片与临时缓存不会影响收藏、历史记录与接口配置。")
                .setPositiveButton("清理", (dialog, which) -> clearCacheAsync())
                .setNegativeButton("取消", null)
                .show();
    }

    private void clearCacheAsync() {
        cacheSizeText = "清理中...";
        adapter.notifyDataSetChanged();
        Glide.get(this).clearMemory();
        cacheExecutor.execute(() -> {
            try {
                Glide.get(getApplicationContext()).clearDiskCache();
                FileUtils.recursiveDelete(getCacheDir());
                FileUtils.cleanPlayerCache();
                ApiConfig.get().clearJarLoader();
            } catch (Throwable ignored) {
                // Best-effort cache wipe.
            }
            long bytes = computeCacheBytes();
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                cacheSizeText = formatBytes(bytes);
                adapter.notifyDataSetChanged();
                Toast.makeText(this, getString(R.string.hm_cache_del), Toast.LENGTH_SHORT).show();
            });
        });
    }

    private void refreshCacheSizeAsync() {
        cacheExecutor.execute(() -> {
            long bytes = computeCacheBytes();
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                cacheSizeText = formatBytes(bytes);
                adapter.notifyDataSetChanged();
            });
        });
    }

    private long computeCacheBytes() {
        return folderSize(getCacheDir()) + folderSize(getExternalCacheDir());
    }

    private static long folderSize(File dir) {
        if (dir == null || !dir.exists()) return 0L;
        if (dir.isFile()) return dir.length();
        File[] children = dir.listFiles();
        if (children == null) return 0L;
        long total = 0L;
        for (File child : children) {
            total += folderSize(child);
        }
        return total;
    }

    private static String formatBytes(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb);
        return String.format(Locale.US, "%.1f MB", kb / 1024.0);
    }

    private void openScaleDialog() {
        List<Integer> scales = Arrays.asList(0, 1, 2, 3, 4, 5);
        int current = settings.playback().scaleType;
        SelectDialog<Integer> dialog = new SelectDialog<>(this);
        dialog.setTip("选择画面比例");
        dialog.setAdapter(null, new SelectDialogAdapter.SelectDialogInterface<Integer>() {
            @Override
            public void click(Integer value, int pos) {
                settings.updatePlayback(p -> p.toBuilder().scaleType(value).build());
                adapter.notifyDataSetChanged();
                dialog.dismiss();
            }

            @Override
            public String getDisplay(Integer val) {
                return PlayerHelper.getScaleName(val);
            }
        }, INT_DIFF, scales, Math.max(0, scales.indexOf(current)));
        dialog.show();
    }

    private void openBgPlayDialog() {
        List<String> modes = Arrays.asList("关闭", "后台音频", "画中画");
        int current = settings.playback().backgroundPlayMode;
        SelectDialog<String> dialog = new SelectDialog<>(this);
        dialog.setTip("后台播放模式");
        dialog.setAdapter(null, new SelectDialogAdapter.SelectDialogInterface<String>() {
            @Override
            public void click(String value, int pos) {
                settings.updatePlayback(p -> p.toBuilder().backgroundPlayMode(pos).build());
                adapter.notifyDataSetChanged();
                dialog.dismiss();
            }

            @Override
            public String getDisplay(String val) {
                return val;
            }
        }, STR_DIFF, modes, Math.max(0, Math.min(current, modes.size() - 1)));
        dialog.show();
    }

    private void toggleRenderType() {
        settings.updatePlayback(p -> p.toBuilder()
                .renderType(p.renderType == PlaybackConfig.RENDER_TEXTURE
                        ? PlaybackConfig.RENDER_SURFACE : PlaybackConfig.RENDER_TEXTURE)
                .build());
    }

    private void cycleHistoryLimit() {
        settings.updatePreference(p -> p.toBuilder()
                .historyLimitIndex((p.historyLimitIndex + 1) % PreferenceConfig.HISTORY_LIMIT_TIERS.length)
                .build());
    }

    private void openDnsDialog() {
        int current = settings.network().dohIndex;
        SelectDialog<String> dialog = new SelectDialog<>(this);
        dialog.setTip(getString(R.string.dia_dns));
        dialog.setAdapter(null, new SelectDialogAdapter.SelectDialogInterface<String>() {
            @Override
            public void click(String value, int pos) {
                settings.updateNetwork(n -> n.toBuilder().dohIndex(pos).build());
                AppGraph.get().http().updateDohProvider(pos);
                adapter.notifyDataSetChanged();
                dialog.dismiss();
            }

            @Override
            public String getDisplay(String val) {
                return val;
            }
        }, STR_DIFF, OkGoHelper.dnsHttpsList, Math.max(0, Math.min(current, OkGoHelper.dnsHttpsList.size() - 1)));
        dialog.show();
    }

    private void toggleLocale() {
        String next = settings.preference().isChinese() ? PreferenceConfig.LOCALE_EN : PreferenceConfig.LOCALE_ZH;
        settings.updatePreference(p -> p.toBuilder().localeCode(next).build());
        LocaleHelper.setLocale(this, next);
        Toast.makeText(this, PreferenceConfig.LOCALE_ZH.equals(next) ? "已切换为简体中文，返回首页生效" : "Switched to English, return to apply",
                Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onDestroy() {
        cacheExecutor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        boolean apiChanged = !initialApi.equals(settings.source().apiUrl);
        boolean dnsChanged = initialDns != settings.network().dohIndex;
        boolean localeChanged = !initialLocale.equals(settings.preference().localeCode);
        if (apiChanged || dnsChanged || localeChanged) {
            AppManager.getInstance().finishAllActivity();
            if (!apiChanged) {
                Bundle bundle = new Bundle();
                bundle.putBoolean("useCache", true);
                jumpActivity(HomeActivity.class, bundle);
            } else {
                jumpActivity(HomeActivity.class);
            }
        } else {
            super.onBackPressed();
        }
    }

    private interface ValueSupplier {
        String get();
    }

    private static final class RowItem {
        static final int TYPE_HEADER = 0;
        static final int TYPE_ROW = 1;

        final int type;
        final String title;
        final ValueSupplier valueSupplier;
        final Runnable onClick;

        private RowItem(int type, String title, ValueSupplier valueSupplier, Runnable onClick) {
            this.type = type;
            this.title = title;
            this.valueSupplier = valueSupplier;
            this.onClick = onClick;
        }

        static RowItem header(String title) {
            return new RowItem(TYPE_HEADER, title, null, null);
        }

        static RowItem row(String title, ValueSupplier valueSupplier, Runnable onClick) {
            return new RowItem(TYPE_ROW, title, valueSupplier, onClick);
        }
    }

    private final class SettingAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private final List<RowItem> data;
        private long lastFocusAt = 0L;

        SettingAdapter(List<RowItem> data) {
            this.data = data;
        }

        @Override
        public int getItemViewType(int position) {
            return data.get(position).type;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LayoutInflater inflater = LayoutInflater.from(parent.getContext());
            if (viewType == RowItem.TYPE_HEADER) {
                return new HeaderHolder(inflater.inflate(R.layout.item_setting_header, parent, false));
            }
            return new RowHolder(inflater.inflate(R.layout.item_setting_row, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            RowItem item = data.get(position);
            if (holder instanceof HeaderHolder) {
                ((HeaderHolder) holder).tvHeader.setText(item.title);
                return;
            }
            RowHolder rh = (RowHolder) holder;
            rh.tvTitle.setText(item.title);
            rh.tvValue.setText(item.valueSupplier == null ? "" : item.valueSupplier.get());
            rh.itemView.setOnFocusChangeListener((v, hasFocus) -> {
                long now = SystemClock.elapsedRealtime();
                TvFocusAnimator.animatePillFocus(v, hasFocus, lastFocusAt);
                if (hasFocus) lastFocusAt = now;
            });
            rh.itemView.setOnClickListener(v -> {
                FastClickCheckUtil.check(v);
                if (item.onClick != null) {
                    item.onClick.run();
                    int pos = rh.getBindingAdapterPosition();
                    if (pos >= 0 && pos < data.size()) {
                        notifyItemChanged(pos);
                    }
                }
            });
        }

        @Override
        public int getItemCount() {
            return data.size();
        }
    }

    private static final class HeaderHolder extends RecyclerView.ViewHolder {
        final TextView tvHeader;

        HeaderHolder(@NonNull View itemView) {
            super(itemView);
            tvHeader = itemView.findViewById(R.id.tvHeader);
        }
    }

    private static final class RowHolder extends RecyclerView.ViewHolder {
        final TextView tvTitle;
        final TextView tvValue;

        RowHolder(@NonNull View itemView) {
            super(itemView);
            tvTitle = itemView.findViewById(R.id.tvTitle);
            tvValue = itemView.findViewById(R.id.tvValue);
        }
    }

    private static final DiffUtil.ItemCallback<Integer> INT_DIFF = new DiffUtil.ItemCallback<Integer>() {
        @Override
        public boolean areItemsTheSame(@NonNull @NotNull Integer o, @NonNull @NotNull Integer n) {
            return o.intValue() == n.intValue();
        }

        @Override
        public boolean areContentsTheSame(@NonNull @NotNull Integer o, @NonNull @NotNull Integer n) {
            return o.intValue() == n.intValue();
        }
    };

    private static final DiffUtil.ItemCallback<String> STR_DIFF = new DiffUtil.ItemCallback<String>() {
        @Override
        public boolean areItemsTheSame(@NonNull @NotNull String o, @NonNull @NotNull String n) {
            return o.equals(n);
        }

        @Override
        public boolean areContentsTheSame(@NonNull @NotNull String o, @NonNull @NotNull String n) {
            return o.equals(n);
        }
    };
}
