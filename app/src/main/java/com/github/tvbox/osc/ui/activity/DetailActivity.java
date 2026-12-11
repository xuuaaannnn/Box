package com.github.tvbox.osc.ui.activity;

import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.app.RemoteAction;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Paint;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Html;
import android.text.TextUtils;
import android.util.Rational;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.RequiresApi;
import androidx.fragment.app.FragmentContainerView;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.DiffUtil;

import com.blankj.utilcode.util.ServiceUtils;
import com.blankj.utilcode.util.ToastUtils;
import com.chad.library.adapter.base.BaseQuickAdapter;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.bean.AbsXml;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.bean.VodSeriesGroup;
import com.github.tvbox.osc.cache.RoomDataManger;
import com.github.tvbox.osc.core.history.HistoryRepository;
import com.github.tvbox.osc.core.search.TitleNormalizer;
import com.github.tvbox.osc.core.vod.EpisodeGroupPartitioner;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.util.PlaybackResourceGuard;
import com.github.tvbox.osc.util.PlaybackTrace;
import com.github.tvbox.osc.server.PlayService;
import com.github.tvbox.osc.ui.adapter.SelectDialogAdapter;
import com.github.tvbox.osc.ui.adapter.SeriesAdapter;
import com.github.tvbox.osc.ui.adapter.SeriesFlagAdapter;
import com.github.tvbox.osc.ui.adapter.SeriesGroupAdapter;
import com.github.tvbox.osc.ui.dialog.DescDialog;
import com.github.tvbox.osc.ui.dialog.PushDialog;
import com.github.tvbox.osc.ui.dialog.QuickSearchDialog;
import com.github.tvbox.osc.ui.dialog.SelectDialog;
import com.github.tvbox.osc.ui.fragment.PlayFragment;
import com.github.tvbox.osc.util.AppExecutors;
import com.github.tvbox.osc.util.FastClickCheckUtil;
import com.github.tvbox.osc.util.FeatureFlags;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.ImgUtil;
import com.github.tvbox.osc.util.TvFocusAnimator;
import com.github.tvbox.osc.util.SearchHelper;
import com.github.tvbox.osc.util.SearchSessionController;
import com.github.tvbox.osc.util.SubtitleHelper;
import com.github.tvbox.osc.util.thunder.Thunder;
import com.github.tvbox.osc.viewmodel.SourceViewModel;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.AbsCallback;
import com.lzy.okgo.model.Response;
import com.orhanobut.hawk.Hawk;
import com.owen.tvrecyclerview.widget.TvRecyclerView;
import com.owen.tvrecyclerview.widget.V7GridLayoutManager;
import com.owen.tvrecyclerview.widget.V7LinearLayoutManager;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * @author pj567
 * @date :2020/12/22
 * @description:
 */
public class DetailActivity extends BaseActivity {
    private LinearLayout llLayout;
    private FragmentContainerView llPlayerFragmentContainer;
    private View llPlayerFragmentContainerBlock;
    private View llPlayerPlace;
    private PlayFragment playFragment = null;
    private ImageView ivBackdrop;
    private ImageView ivThumb;
    private TextView tvName;
    private TextView tvYear;
    private TextView tvSite;
    private TextView tvArea;
    private TextView tvLang;
    private TextView tvType;
    private TextView tvActor;
    private TextView tvDirector;
    private TextView tvDes;
    private TextView tvDesc;
    private TextView tvPlay;
    private TextView tvSort;
    private TextView tvPush;
    private TextView tvQuickSearch;
    private TextView tvCollect;
    private TextView tvMore;
    private TvRecyclerView mGridViewFlag;
    private TvRecyclerView mGridView;
    private TvRecyclerView mSeriesGroupView;
    private LinearLayout mEmptyPlayList;
    private SourceViewModel sourceViewModel;
    private HistoryRepository<HistorySnapshot> historyRepository;
    static final class HistorySnapshot {
        final String sourceKey;
        final VodInfo vodInfo;
        HistorySnapshot(String sourceKey, VodInfo vodInfo) {
            this.sourceKey = sourceKey;
            this.vodInfo = vodInfo;
        }
    }
    private Movie.Video mVideo;
    private VodInfo vodInfo;
    private SeriesFlagAdapter seriesFlagAdapter;
    private SeriesAdapter seriesAdapter;
    public String vodId;
    public String sourceKey;
    public String firstsourceKey;
    boolean seriesSelect = false;
    private View seriesFlagFocus = null;
    private HashMap<String, String> mCheckSources = null;
    private V7GridLayoutManager mGridViewLayoutMgr = null;
    private String preFlag = "";
    private String searchTitle = "";
    private final List<String> quickSearchWord = new ArrayList<>();
    private final SearchSessionController quickSearchController = new SearchSessionController("detail-search", "route_probe", false);
    private static final int MAX_DYNAMIC_ROUTES = 12;
    private static final int MAX_ROUTE_PROBE_SOURCES = 24;
    private static final Pattern PROBE_QUERY_SUFFIX = Pattern.compile(
            "(?:\\s*[\\(\\（\\[]?\\s*(?:国语版?|粤语版?|英语版?|日语版?|韩语版?|台语版?|未删减版?|完整版|加长版|蓝光版?|高清版?|抢先版|中字|双语|HD|TC|TS|CAM|4K|1080P|720P)\\s*[\\)\\）\\]]?)+$",
            Pattern.CASE_INSENSITIVE);
    private final List<VodInfo.VodSeriesFlag> dynamicRoutes = new ArrayList<>();
    private final Set<String> discoveredSourceKeys = new HashSet<>();
    private String activeRouteTitleNorm = "";
    private int pendingResumeEpisodeIndex = -1;
    private int pendingRouteIndex = -1;
    private boolean routeSwitchInFlight = false;
    private Runnable routeDiscoveryDelayRunnable;
    private SeriesGroupAdapter seriesGroupAdapter;
    private List<List<VodInfo.VodSeries>> uu;
    private int GroupCount;
    private int GroupIndex = 0;

    // preview : true 开启 false 关闭
    VodInfo previewVodInfo = null;
    boolean showPreview = Hawk.get(HawkConfig.SHOW_PREVIEW, true);
    public boolean fullWindows = false;
    ViewGroup.LayoutParams windowsPreview = null;
    ViewGroup.LayoutParams windowsFull = null;

    private final List<Movie.Video> quickSearchData = new ArrayList<>();
    private BroadcastReceiver pipActionReceiver;
    public static final String BROADCAST_ACTION = "VOD_CONTROL";
    public static final int BROADCAST_ACTION_PREV = 0;
    public static final int BROADCAST_ACTION_PLAYPAUSE = 1;
    public static final int BROADCAST_ACTION_NEXT = 2;

    private ImageView tvPlayUrl;
    /**
     * Home键广播,用于触发后台服务
     */
    private BroadcastReceiver mHomeKeyReceiver;
    /**
     * 是否开启后台播放标记,不在广播开启,onPause根据标记开启
     */
    boolean openBackgroundPlay;

    public static int getNum(String str) {
        try {
            Matcher matcher = Pattern.compile("\\d+")
                    .matcher(str);
            if (!matcher.find()) {
                return 0;
            }
            String group = matcher.group(0);
            if (TextUtils.isEmpty(group)) {
                return 0;
            }
            return Integer.parseInt(group);
        } catch (Exception e) {
            return 0;
        }
    }

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_detail;
    }

    @Override
    protected void init() {
        EventBus.getDefault().register(this);
        initReceiver();
        initView();
        initViewModel();
        initData();
    }

    @Override
    protected void onResume() {
        super.onResume();
        openBackgroundPlay = false;
        playServerSwitch(false);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (openBackgroundPlay) {
            playServerSwitch(true);
        }
    }

    private void initReceiver() {
        // 注册广播接收器
        if (mHomeKeyReceiver == null) {
            mHomeKeyReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    String action = intent.getAction();
                    if (action != null && action.equals(Intent.ACTION_CLOSE_SYSTEM_DIALOGS)) {
                        openBackgroundPlay = Hawk.get(HawkConfig.BACKGROUND_PLAY_TYPE, 0) == 1 && playFragment.getPlayer() != null && playFragment.getPlayer().isPlaying();
                    }
                }
            };
            registerReceiver(mHomeKeyReceiver, new IntentFilter(Intent.ACTION_CLOSE_SYSTEM_DIALOGS));
        }
    }

    private void initView() {
        llLayout = findViewById(R.id.llLayout);
        llPlayerPlace = findViewById(R.id.previewPlayerPlace);
        llPlayerFragmentContainer = findViewById(R.id.previewPlayer);
        llPlayerFragmentContainerBlock = findViewById(R.id.previewPlayerBlock);
        ivBackdrop = findViewById(R.id.ivBackdrop);
        ivThumb = findViewById(R.id.ivThumb);
        llPlayerPlace.setVisibility(showPreview ? View.VISIBLE : View.GONE);
        ivThumb.setVisibility(!showPreview ? View.VISIBLE : View.GONE);
        tvName = findViewById(R.id.tvName);
        tvYear = findViewById(R.id.tvYear);
        tvSite = findViewById(R.id.tvSite);
        tvArea = findViewById(R.id.tvArea);
        tvLang = findViewById(R.id.tvLang);
        tvType = findViewById(R.id.tvType);
        tvActor = findViewById(R.id.tvActor);
        tvDirector = findViewById(R.id.tvDirector);
        tvDes = findViewById(R.id.tvDes);
        tvDesc = findViewById(R.id.tvDesc);
        tvPlay = findViewById(R.id.tvPlay);
        tvSort = findViewById(R.id.tvSort);
        tvPush = findViewById(R.id.tvPush);
        tvCollect = findViewById(R.id.tvCollect);
        tvQuickSearch = findViewById(R.id.tvQuickSearch);
        tvMore = findViewById(R.id.tvMore);
        View.OnFocusChangeListener actionFocusListener = new View.OnFocusChangeListener() {
            private long lastFocusAt = 0L;

            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                long now = SystemClock.elapsedRealtime();
                TvFocusAnimator.animatePillFocus(v, hasFocus, lastFocusAt);
                if (hasFocus) {
                    lastFocusAt = now;
                }
            }
        };
        tvPlay.setOnFocusChangeListener(actionFocusListener);
        tvQuickSearch.setOnFocusChangeListener(actionFocusListener);
        tvCollect.setOnFocusChangeListener(actionFocusListener);
        if (tvMore != null) {
            tvMore.setOnFocusChangeListener(actionFocusListener);
        }
        tvPlayUrl = findViewById(R.id.tvPlayUrl);
        mEmptyPlayList = findViewById(R.id.mEmptyPlaylist);
        mGridView = findViewById(R.id.mGridView);
        mGridView.setHasFixedSize(false);
        mGridViewLayoutMgr = new V7GridLayoutManager(this.mContext, 6);
        mGridView.setLayoutManager(mGridViewLayoutMgr);
//        mGridView.setLayoutManager(new V7GridLayoutManager(this.mContext, isBaseOnWidth() ? 6 : 7));
        seriesAdapter = new SeriesAdapter();
        mGridView.setAdapter(seriesAdapter);
        mGridViewFlag = findViewById(R.id.mGridViewFlag);
        mGridViewFlag.setHasFixedSize(true);
        mGridViewFlag.setLayoutManager(new V7LinearLayoutManager(this.mContext, 0, false));
        seriesFlagAdapter = new SeriesFlagAdapter();
        mGridViewFlag.setAdapter(seriesFlagAdapter);
        if (showPreview) {
            playFragment = new PlayFragment();
            getSupportFragmentManager().beginTransaction().add(R.id.previewPlayer, playFragment).commit();
            getSupportFragmentManager().beginTransaction().show(playFragment).commitAllowingStateLoss();
            tvPlay.setText("▶ 全屏播放");
            tvPlay.setVisibility(View.VISIBLE);
        } else {
            tvPlay.setText("▶ 立即播放");
            tvPlay.setVisibility(View.VISIBLE);
        }
        tvPlay.requestFocus();

        mSeriesGroupView = findViewById(R.id.mSeriesGroupView);
        mSeriesGroupView.setHasFixedSize(true);
        mSeriesGroupView.setLayoutManager(new V7LinearLayoutManager(this.mContext, 0, false));
        seriesGroupAdapter = new SeriesGroupAdapter();
        mSeriesGroupView.setAdapter(seriesGroupAdapter);

        tvSort.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (vodInfo != null && vodInfo.seriesMap.size() > 0) {
                    vodInfo.reverseSort = !vodInfo.reverseSort;
                    preFlag = "";
                    if (vodInfo.seriesMap.get(vodInfo.playFlag).size() > vodInfo.getplayIndex()) {
                        vodInfo.seriesMap.get(vodInfo.playFlag).get(vodInfo.getplayIndex()).selected = false;
                    }
                    vodInfo.reverse();
                    if (vodInfo.seriesMap.get(vodInfo.playFlag).size() > vodInfo.getplayIndex()) {
                        vodInfo.seriesMap.get(vodInfo.playFlag).get(vodInfo.getplayIndex()).selected = true;
                    }
                    refreshList();
                    insertVod(firstsourceKey, vodInfo);
                    updateSortButtonText();
                }
            }
        });

        tvPush.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PushDialog pushDialog = new PushDialog(mContext);
                pushDialog.show();
            }
        });
        tvPlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                if (showPreview) {
                    toggleFullPreview();
                } else {
                    jumpToPlay();
                }
            }
        });
        // takagen99 : Added click Image Thummb or Preview Window to play video
        ivThumb.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                jumpToPlay();
            }
        });
        llPlayerFragmentContainerBlock.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                toggleFullPreview();
            }
        });
        tvQuickSearch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startQuickSearch();
                QuickSearchDialog quickSearchDialog = new QuickSearchDialog(DetailActivity.this);
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_QUICK_SEARCH, quickSearchData));
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_QUICK_SEARCH_WORD, quickSearchWord));
                quickSearchDialog.show();
                quickSearchDialog.setOnDismissListener(dialog -> cancelQuickSearch());
            }
        });
        tvCollect.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String text = tvCollect.getText().toString();
                if (getString(R.string.det_fav_unstar).equals(text)) {
                    RoomDataManger.insertVodCollect(sourceKey, vodInfo);
                    Toast.makeText(DetailActivity.this, getString(R.string.det_fav_add), Toast.LENGTH_SHORT).show();
                    tvCollect.setText(getString(R.string.det_fav_star));
                } else {
                    RoomDataManger.deleteVodCollect(sourceKey, vodInfo);
                    Toast.makeText(DetailActivity.this, getString(R.string.det_fav_del), Toast.LENGTH_SHORT).show();
                    tvCollect.setText(getString(R.string.det_fav_unstar));
                }
            }
        });
        tvDesc.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        FastClickCheckUtil.check(v);
                        DescDialog dialog = new DescDialog(mContext);
                        //  dialog.setTip("内容简介");
                        dialog.setDescribe(removeHtmlTag(mVideo.des));
                        dialog.show();
                    }
                });
            }
        });

        tvDesc.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        FastClickCheckUtil.check(v);
                        ClipboardManager clipprofile = (ClipboardManager) DetailActivity.this.getSystemService(Context.CLIPBOARD_SERVICE);
                        String cpContent = removeHtmlTag(mVideo.des);
                        ClipData clipData = ClipData.newPlainText(null, cpContent);
                        clipprofile.setPrimaryClip(clipData);
                        Toast.makeText(DetailActivity.this, "已复制：" + cpContent, Toast.LENGTH_SHORT).show();
                    }
                });
                return true;
            }
        });

        tvPlayUrl.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copyCurrentPlayUrl();
            }
        });
        if (tvMore != null) {
            tvMore.setOnClickListener(v -> {
                FastClickCheckUtil.check(v);
                showMoreActionsDialog();
            });
        }
        mGridView.setOnItemListener(new TvRecyclerView.OnItemListener() {
            @Override
            public void onItemPreSelected(TvRecyclerView parent, View itemView, int position) {
                seriesSelect = false;
            }

            @Override
            public void onItemSelected(TvRecyclerView parent, View itemView, int position) {
                seriesSelect = true;
            }

            @Override
            public void onItemClick(TvRecyclerView parent, View itemView, int position) {
            }
        });
        mGridViewFlag.setOnItemListener(new TvRecyclerView.OnItemListener() {
            @Override
            public void onItemPreSelected(TvRecyclerView parent, View itemView, int position) {
            }

            @Override
            public void onItemSelected(TvRecyclerView parent, View itemView, int position) {
                seriesFlagFocus = itemView;
            }

            @Override
            public void onItemClick(TvRecyclerView parent, View itemView, int position) {
                onRouteClicked(itemView, position);
            }
        });
        seriesAdapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter adapter, View view, int position) {
                FastClickCheckUtil.check(view);
                if (vodInfo != null && vodInfo.seriesMap.get(vodInfo.playFlag).size() > 0) {
                    boolean reload = false;
                    if (vodInfo.getplayIndex() != GroupIndex * GroupCount + position) {
                        for (int i = 0; i < seriesAdapter.getData().size(); i++) {
                            VodInfo.VodSeries Series = seriesAdapter.getData().get(i);
                            Series.selected = false;
                            seriesAdapter.notifyItemChanged(i);
                        }
                        seriesAdapter.getData().get(position).selected = true;
                        seriesAdapter.notifyItemChanged(position);
                        vodInfo.playIndex = position;
                        vodInfo.playGroup = GroupIndex;
                        reload = true;
                    }
                    //解决当前集不刷新的BUG
                    if (!vodInfo.playFlag.equals(preFlag)) {
                        reload = true;
                    }
                    //选集全屏 想选集不全屏的注释下面一行
                    if (showPreview && !fullWindows && playFragment.getPlayer().isPlaying())
                        toggleFullPreview();
                    if (reload || !showPreview) jumpToPlay();
                }
            }
        });

        mSeriesGroupView.setOnItemListener(new TvRecyclerView.OnItemListener() {
            public void refresh(View itemView, int position) {

                if (GroupIndex != position) {
                    seriesGroupAdapter.getData().get(GroupIndex).selected = false;
                    seriesGroupAdapter.notifyItemChanged(GroupIndex);
                    seriesGroupAdapter.getData().get(position).selected = true;
                    seriesGroupAdapter.notifyItemChanged(position);
                    GroupIndex = position;
                    seriesAdapter.setNewData(uu.get(position));
                }
            }

            @Override
            public void onItemPreSelected(TvRecyclerView parent, View itemView, int position) {

            }

            @Override
            public void onItemSelected(TvRecyclerView parent, View itemView, int position) {
                refresh(itemView, position);
            }

            @Override
            public void onItemClick(TvRecyclerView parent, View itemView, int position) {
                refresh(itemView, position);
            }
        });

        setLoadSir(llLayout);

        tvName.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ClipboardManager clipboard = (ClipboardManager) DetailActivity.this.getSystemService(Context.CLIPBOARD_SERVICE);
                String cpContent = "视频ID：" + vodId + "，图片地址：" + (mVideo == null ? "" : mVideo.pic);
                ClipData clipData = ClipData.newPlainText(null, cpContent);
                clipboard.setPrimaryClip(clipData);
                Toast.makeText(DetailActivity.this, "已复制" + cpContent, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void jumpToPlay() {
        jumpToPlay(false);
    }

    private void jumpToPlay(boolean automaticPreview) {
        if (vodInfo != null && vodInfo.seriesMap.get(vodInfo.playFlag).size() > 0) {
            preFlag = vodInfo.playFlag;
            Bundle bundle = new Bundle();
            VodInfo.VodSeries selected = vodInfo.seriesMap.get(vodInfo.playFlag).get(vodInfo.getplayIndex());
            bundle.putString("playbackTraceSessionId",
                    PlaybackTrace.beginTrigger(firstsourceKey, vodInfo.playFlag, selected.url, automaticPreview));
            //保存历史
            insertVod(firstsourceKey, vodInfo);
            bundle.putString("sourceKey", sourceKey);
            bundle.putSerializable("VodInfo", vodInfo);
            if (showPreview) {
                if (previewVodInfo == null) {
                    previewVodInfo = vodInfo.copy();
                }
                if (previewVodInfo != null) {
                    previewVodInfo.playerCfg = vodInfo.playerCfg;
                    previewVodInfo.playFlag = vodInfo.playFlag;
                    previewVodInfo.playIndex = vodInfo.playIndex;
                    previewVodInfo.playGroup = vodInfo.playGroup;
                    previewVodInfo.reverseSort = vodInfo.reverseSort;
                    previewVodInfo.playGroupCount = vodInfo.playGroupCount;
                    previewVodInfo.seriesMap = vodInfo.seriesMap;
                    bundle.putSerializable("VodInfo", previewVodInfo);
                }
                playFragment.setData(bundle);
            } else {
                jumpActivity(PlayActivity.class, bundle);
            }
        }
    }

    private void refreshList() {
        try {
            List<VodInfo.VodSeries> list = vodInfo.seriesMap.get(vodInfo.playFlag);
            if (list == null || list.isEmpty()) return;

            int index = 0;
            for (VodInfo.VodSeries vodSeries : list) {
                index++;
                vodSeries.selected = false;
                if (TextUtils.isEmpty(vodSeries.name)) {
                    vodSeries.name = list.size() == 1 ? vodInfo.name : String.valueOf(index);
                }
            }

            // Dynamic series list width
            Paint pFont = new Paint();
            int listSize = list.size();
            int w = 1;
            for (int i = 0; i < listSize; ++i) {
                String name = list.get(i).name;
                int measured = (int) pFont.measureText(name);
                if (w < measured) w = measured;
            }
            w += 32;
            int screenWidth = getWindowManager().getDefaultDisplay().getWidth() / 3;
            int offset = Math.max(2, Math.min(8, screenWidth / w));
            mGridViewLayoutMgr.setSpanCount(offset);

            EpisodeGroupPartitioner.Partition<VodInfo.VodSeries> partition =
                    EpisodeGroupPartitioner.partition(list, vodInfo.reverseSort, vodInfo.getplayIndex());
            GroupCount = partition.groupSize;
            vodInfo.playGroupCount = partition.groupSize;
            GroupIndex = partition.activeGroupIndex;
            vodInfo.playGroup = partition.activeGroupIndex;
            vodInfo.playIndex = partition.activeIndexInGroup;
            list.get(partition.activeAbsoluteIndex).selected = true;

            List<VodSeriesGroup> seriesGroupList = buildSeriesGroupList(partition);
            if (seriesGroupList.isEmpty()) return;
            seriesGroupList.get(vodInfo.playGroup).selected = true;
            seriesGroupAdapter.setNewData(seriesGroupList);
            seriesAdapter.setNewData(uu.get(vodInfo.playGroup));
            updatePlaylistSectionVisibility();

            mGridView.postDelayed(() -> {
                mGridView.scrollToPosition(vodInfo.playIndex);
                mSeriesGroupView.scrollToPosition(vodInfo.playGroup);
            }, 100);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private List<VodSeriesGroup> buildSeriesGroupList(EpisodeGroupPartitioner.Partition<VodInfo.VodSeries> partition) {
        List<VodSeriesGroup> arrayList = new ArrayList<>(partition.groups.size());
        if (uu != null) {
            uu.clear();
        } else {
            uu = new ArrayList<>();
        }
        for (EpisodeGroupPartitioner.Group<VodInfo.VodSeries> group : partition.groups) {
            arrayList.add(new VodSeriesGroup(group.label));
            uu.add(group.items);
        }
        mSeriesGroupView.setVisibility(arrayList.size() > 1 ? View.VISIBLE : View.GONE);
        return arrayList;
    }

    private void setTextShow(TextView view, String tag, String info) {
        if (info == null || info.trim().isEmpty()) {
            view.setVisibility(View.GONE);
            return;
        }
        view.setVisibility(View.VISIBLE);
        view.setText(Html.fromHtml(getHtml(tag, info)));
    }

    private String removeHtmlTag(String info) {
        if (info == null)
            return "";
        return info.replaceAll("\\<.*?\\>", "").replaceAll("\\s", "");
    }

    private void initViewModel() {
        sourceViewModel = new ViewModelProvider(this).get(SourceViewModel.class);
        sourceViewModel.detailResult.observe(this, new Observer<AbsXml>() {
            @Override
            public void onChanged(AbsXml absXml) {
                if (absXml != null && absXml.movie != null && absXml.movie.videoList != null && absXml.movie.videoList.size() > 0) {
                    showSuccess();
                    if (!TextUtils.isEmpty(absXml.msg) && !absXml.msg.equals("数据列表")) {
                        if (handleFailedRouteSwitch()) {
                            return;
                        }
                        Toast.makeText(DetailActivity.this, absXml.msg, Toast.LENGTH_SHORT).show();
                        showEmpty();
                        return;
                    }
                    Movie.Video incomingVideo = absXml.movie.videoList.get(0);
                    incomingVideo.id = vodId;
                    if (TextUtils.isEmpty(incomingVideo.name)) incomingVideo.name = "片名";
                    VodInfo incomingVod = new VodInfo();
                    incomingVod.setVideo(incomingVideo);
                    incomingVod.sourceKey = incomingVideo.sourceKey;

                    if (incomingVod.seriesMap == null || incomingVod.seriesMap.isEmpty()) {
                        if (handleFailedRouteSwitch()) {
                            return;
                        }
                    }

                    mVideo = incomingVideo;
                    vodInfo = incomingVod;
                    sourceKey = mVideo.sourceKey;

                    tvName.setText(mVideo.name);
                    tvSite.setVisibility(View.GONE);
                    setMetaPlain(tvYear, mVideo.year == 0 ? "" : String.valueOf(mVideo.year));
                    setMetaPlain(tvArea, mVideo.area);
                    setMetaPlain(tvLang, mVideo.lang);
                    setMetaPlain(tvType, mVideo.type);
                    setTextShow(tvActor, getString(R.string.det_actor), mVideo.actor);
                    setTextShow(tvDirector, getString(R.string.det_dir), mVideo.director);
                    setTextShow(tvDes, "", removeHtmlTag(mVideo.des));
                    if (!TextUtils.isEmpty(mVideo.pic)) {
                        ImgUtil.loadDetail(mVideo.pic, ivThumb, 14);
                        ImgUtil.loadBackdrop(mVideo.pic, ivBackdrop);
                    } else {
                        ivThumb.setImageResource(R.drawable.img_loading_placeholder);
                        if (ivBackdrop != null) {
                            ivBackdrop.setImageDrawable(null);
                        }
                    }

                    if (vodInfo.seriesMap != null && vodInfo.seriesMap.size() > 0) {
                        mEmptyPlayList.setVisibility(View.GONE);

                        String titleNorm = normalizeForRouteMatch(mVideo.name);
                        boolean isSameTitleRouteSwitch = routeSwitchInFlight
                                && !activeRouteTitleNorm.isEmpty()
                                && activeRouteTitleNorm.equals(titleNorm)
                                && !dynamicRoutes.isEmpty();
                        routeSwitchInFlight = false;

                        VodInfo vodInfoRecord = RoomDataManger.getVodInfo(sourceKey, vodId);
                        if (isSameTitleRouteSwitch) {
                            vodInfo.playIndex = 0;
                            vodInfo.playGroup = 0;
                            vodInfo.playGroupCount = 0;
                            vodInfo.playFlag = null;
                            vodInfo.playerCfg = vodInfoRecord == null ? "" : vodInfoRecord.playerCfg;
                            vodInfo.reverseSort = false;
                        } else if (vodInfoRecord != null) {
                            vodInfo.playIndex = Math.max(vodInfoRecord.playIndex, 0);
                            vodInfo.playGroup = Math.max(vodInfoRecord.playGroup, 0);
                            GroupIndex = vodInfo.playGroup;
                            vodInfo.playGroupCount = Math.max(vodInfoRecord.playGroupCount, 0);
                            GroupCount = vodInfo.playGroupCount;
                            vodInfo.playFlag = vodInfoRecord.playFlag;
                            vodInfo.playerCfg = vodInfoRecord.playerCfg;
                            vodInfo.reverseSort = vodInfoRecord.reverseSort;
                        } else {
                            vodInfo.playIndex = 0;
                            vodInfo.playGroup = 0;
                            vodInfo.playFlag = null;
                            vodInfo.playerCfg = "";
                            vodInfo.reverseSort = false;
                        }

                        if (vodInfo.reverseSort) {
                            vodInfo.reverse();
                        }

                        updateSortButtonText();

                        if (vodInfo.playFlag == null || !vodInfo.seriesMap.containsKey(vodInfo.playFlag)) {
                            vodInfo.playFlag = (String) vodInfo.seriesMap.keySet().toArray()[0];
                        }

                        if (isSameTitleRouteSwitch && pendingResumeEpisodeIndex >= 0) {
                            List<VodInfo.VodSeries> currentSeries = vodInfo.seriesMap.get(vodInfo.playFlag);
                            if (currentSeries != null && !currentSeries.isEmpty()) {
                                int clamped = Math.max(0, Math.min(pendingResumeEpisodeIndex, currentSeries.size() - 1));
                                vodInfo.playGroup = 0;
                                vodInfo.playGroupCount = 0;
                                vodInfo.playIndex = clamped;
                            }
                            pendingResumeEpisodeIndex = -1;
                        }

                        int flagScrollTo = 0;
                        if (isSameTitleRouteSwitch) {
                            int targetIdx = pendingRouteIndex;
                            pendingRouteIndex = -1;
                            if (targetIdx < 0 || targetIdx >= dynamicRoutes.size()) {
                                for (int j = 0; j < dynamicRoutes.size(); j++) {
                                    if (TextUtils.equals(dynamicRoutes.get(j).remoteSourceKey, sourceKey)) {
                                        targetIdx = j;
                                        break;
                                    }
                                }
                            }
                            for (int j = 0; j < dynamicRoutes.size(); j++) {
                                VodInfo.VodSeriesFlag route = dynamicRoutes.get(j);
                                boolean isSelected = (j == targetIdx);
                                route.selected = isSelected;
                                if (isSelected) {
                                    route.name = vodInfo.playFlag;
                                    route.remoteSourceKey = sourceKey;
                                    route.remoteVodId = vodId;
                                    flagScrollTo = j;
                                }
                            }
                            seriesFlagAdapter.setNewData(new ArrayList<>(dynamicRoutes));
                            mGridViewFlag.scrollToPosition(flagScrollTo);
                        } else {
                            activeRouteTitleNorm = titleNorm;
                            pendingResumeEpisodeIndex = -1;
                            pendingRouteIndex = -1;
                            dynamicRoutes.clear();
                            discoveredSourceKeys.clear();
                            if (!TextUtils.isEmpty(sourceKey)) {
                                discoveredSourceKeys.add(sourceKey);
                            }
                            for (int j = 0; j < vodInfo.seriesFlags.size(); j++) {
                                VodInfo.VodSeriesFlag flag = vodInfo.seriesFlags.get(j);
                                flag.remoteSourceKey = sourceKey;
                                flag.remoteVodId = vodId;
                                if (flag.name.equals(vodInfo.playFlag)) {
                                    flagScrollTo = j;
                                    flag.selected = true;
                                } else {
                                    flag.selected = false;
                                }
                                dynamicRoutes.add(flag);
                            }
                            seriesFlagAdapter.setNewData(new ArrayList<>(dynamicRoutes));
                            mGridViewFlag.scrollToPosition(flagScrollTo);
                        }

                        refreshList();
                        tvPlay.setVisibility(View.VISIBLE);
                        if (showPreview) {
                            jumpToPlay(true);
                            llPlayerFragmentContainer.setVisibility(View.VISIBLE);
                            llPlayerFragmentContainerBlock.setVisibility(View.VISIBLE);
                            tvPlay.requestFocus();
                            toggleSubtitleTextSize();
                        } else {
                            tvPlay.requestFocus();
                        }

                        if (!isSameTitleRouteSwitch) {
                            scheduleDynamicRouteDiscovery();
                        }
                    } else {
                        routeSwitchInFlight = false;
                        mGridViewFlag.setVisibility(View.GONE);
                        mSeriesGroupView.setVisibility(View.GONE);
                        mGridView.setVisibility(View.GONE);
                        tvPlay.setVisibility(View.GONE);
                        mEmptyPlayList.setVisibility(View.VISIBLE);
                    }
                } else {
                    if (handleFailedRouteSwitch()) {
                        return;
                    }
                    showEmpty();
                    llPlayerFragmentContainer.setVisibility(View.GONE);
                    llPlayerFragmentContainerBlock.setVisibility(View.GONE);
                }
            }
        });
    }

    private void setMetaPlain(TextView view, String info) {
        if (view == null) return;
        if (info == null || info.trim().isEmpty()) {
            view.setVisibility(View.GONE);
            return;
        }
        view.setVisibility(View.VISIBLE);
        view.setText(info.trim());
    }

    private void onRouteClicked(View itemView, int position) {
        if (vodInfo == null || position < 0 || position >= seriesFlagAdapter.getData().size()) {
            return;
        }
        seriesFlagFocus = itemView;
        VodInfo.VodSeriesFlag clicked = seriesFlagAdapter.getData().get(position);
        if (clicked == null) {
            return;
        }
        boolean isSameSite = (clicked.remoteSourceKey == null || TextUtils.equals(clicked.remoteSourceKey, sourceKey))
                && clicked.name != null && vodInfo.seriesMap != null && vodInfo.seriesMap.containsKey(clicked.name);
        if (isSameSite) {
            if (TextUtils.equals(vodInfo.playFlag, clicked.name)) {
                return;
            }
            for (int i = 0; i < dynamicRoutes.size(); i++) {
                VodInfo.VodSeriesFlag f = dynamicRoutes.get(i);
                boolean sel = (i == position);
                if (f.selected != sel) {
                    f.selected = sel;
                    seriesFlagAdapter.notifyItemChanged(i);
                }
            }
            List<VodInfo.VodSeries> prevList = vodInfo.seriesMap.get(vodInfo.playFlag);
            if (prevList != null && vodInfo.getplayIndex() >= 0 && vodInfo.getplayIndex() < prevList.size()) {
                prevList.get(vodInfo.getplayIndex()).selected = false;
            }
            vodInfo.playFlag = clicked.name;
            refreshList();
            if (showPreview) {
                jumpToPlay(true);
            }
        } else if (clicked.isRemoteRoute()) {
            pendingResumeEpisodeIndex = Math.max(0, vodInfo.getplayIndex());
            pendingRouteIndex = position;
            routeSwitchInFlight = true;
            for (int i = 0; i < dynamicRoutes.size(); i++) {
                VodInfo.VodSeriesFlag f = dynamicRoutes.get(i);
                boolean sel = (i == position);
                if (f.selected != sel) {
                    f.selected = sel;
                    seriesFlagAdapter.notifyItemChanged(i);
                }
            }
            loadDetail(clicked.remoteVodId, clicked.remoteSourceKey);
        }
    }

    private boolean handleFailedRouteSwitch() {
        if (!routeSwitchInFlight || vodInfo == null || vodInfo.seriesMap == null || vodInfo.seriesMap.isEmpty()) {
            return false;
        }
        routeSwitchInFlight = false;
        pendingRouteIndex = -1;
        pendingResumeEpisodeIndex = -1;
        sourceKey = vodInfo.sourceKey;
        firstsourceKey = vodInfo.sourceKey;
        vodId = vodInfo.id;
        for (int i = 0; i < dynamicRoutes.size(); i++) {
            VodInfo.VodSeriesFlag f = dynamicRoutes.get(i);
            f.selected = TextUtils.equals(f.remoteSourceKey, sourceKey)
                    && (TextUtils.isEmpty(f.name) || TextUtils.equals(f.name, vodInfo.playFlag));
        }
        seriesFlagAdapter.notifyDataSetChanged();
        showSuccess();
        Toast.makeText(DetailActivity.this, "该线路暂不可用，请切换其他线路", Toast.LENGTH_SHORT).show();
        return true;
    }

    private static String normalizeForRouteMatch(String name) {
        String norm = TitleNormalizer.normalize(name);
        if (norm.length() > 4 && norm.matches(".*(?:19|20)\\d{2}$")) {
            norm = norm.substring(0, norm.length() - 4);
        }
        return norm;
    }

    private static String cleanTitleForRouteProbe(String rawName) {
        if (rawName == null) return "";
        String cleaned = PROBE_QUERY_SUFFIX.matcher(rawName.trim()).replaceAll("").trim();
        return cleaned.isEmpty() ? rawName.trim() : cleaned;
    }

    private void scheduleDynamicRouteDiscovery() {
        if (mGridViewFlag != null && routeDiscoveryDelayRunnable != null) {
            mGridViewFlag.removeCallbacks(routeDiscoveryDelayRunnable);
            routeDiscoveryDelayRunnable = null;
        }
        if (mVideo == null || TextUtils.isEmpty(mVideo.name) || dynamicRoutes.size() >= MAX_DYNAMIC_ROUTES) {
            return;
        }
        if (!showPreview) {
            startDynamicRouteDiscovery();
            return;
        }
        // Let preview stream handshake take priority for ~800ms, then stream live routes from HTTP CMS sites.
        routeDiscoveryDelayRunnable = () -> {
            routeDiscoveryDelayRunnable = null;
            if (!isFinishing() && !isDestroyed()) {
                startDynamicRouteDiscovery();
            }
        };
        if (mGridViewFlag != null) {
            mGridViewFlag.postDelayed(routeDiscoveryDelayRunnable, 800L);
        }
    }

    private void startDynamicRouteDiscovery() {
        if (mVideo == null || TextUtils.isEmpty(mVideo.name) || dynamicRoutes.size() >= MAX_DYNAMIC_ROUTES) {
            return;
        }
        final String queryTitle = cleanTitleForRouteProbe(mVideo.name);
        if (TextUtils.isEmpty(queryTitle)) {
            return;
        }
        initCheckedSourcesForSearch();
        List<SourceBean> searchRequestList = new ArrayList<>(ApiConfig.get().getSourceBeanList());
        SourceBean home = ApiConfig.get().getHomeSourceBean();
        searchRequestList.remove(home);
        if (home != null) searchRequestList.add(0, home);

        List<String> siteKeys = SearchSessionController.selectHealthySources(
                searchRequestList, mCheckSources, false, queryTitle);
        List<String> filteredKeys = new ArrayList<>();
        for (String key : siteKeys) {
            if (!TextUtils.isEmpty(key) && !discoveredSourceKeys.contains(key)) {
                filteredKeys.add(key);
                if (filteredKeys.size() >= MAX_ROUTE_PROBE_SOURCES) {
                    break;
                }
            }
        }
        if (filteredKeys.isEmpty()) {
            return;
        }
        quickSearchController.start(queryTitle, filteredKeys, false, false, sourceKey, vodId,
                (key, query, requestId) -> sourceViewModel.probeRoutes(key, query, requestId),
                new SearchSessionController.ResultListener() {
                    @Override
                    public void onValidSourceItems(List<Movie.Video> validItems) {
                        appendDynamicRoutes(validItems);
                    }

                    @Override
                    public void onInitialFlush(List<Movie.Video> rankedBatch) {
                        appendDynamicRoutes(rankedBatch);
                    }

                    @Override
                    public void onLateAppend(List<Movie.Video> additionalItems) {
                        appendDynamicRoutes(additionalItems);
                    }

                    @Override
                    public void onAllFinished(boolean anyResultsDelivered) {
                    }
                });
    }

    private void appendDynamicRoutes(List<Movie.Video> items) {
        if (items == null || items.isEmpty() || activeRouteTitleNorm.isEmpty()) {
            return;
        }
        boolean added = false;
        for (Movie.Video item : items) {
            if (dynamicRoutes.size() >= MAX_DYNAMIC_ROUTES) {
                break;
            }
            if (item == null || TextUtils.isEmpty(item.sourceKey) || TextUtils.isEmpty(item.id)
                    || TextUtils.isEmpty(item.name)) {
                continue;
            }
            if (!activeRouteTitleNorm.equals(normalizeForRouteMatch(item.name))) {
                continue;
            }
            if (!discoveredSourceKeys.add(item.sourceKey)) {
                continue;
            }
            VodInfo.VodSeriesFlag route = new VodInfo.VodSeriesFlag("");
            route.remoteSourceKey = item.sourceKey;
            route.remoteVodId = item.id;
            route.routeNote = item.note;
            route.selected = false;
            dynamicRoutes.add(route);
            seriesFlagAdapter.addData(route);
            added = true;
        }
        if (added && !fullWindows) {
            updatePlaylistSectionVisibility();
        }
    }

    private void updatePlaylistSectionVisibility() {
        if (vodInfo == null || vodInfo.seriesMap == null || vodInfo.seriesMap.isEmpty()) {
            mGridViewFlag.setVisibility(View.GONE);
            mSeriesGroupView.setVisibility(View.GONE);
            mGridView.setVisibility(View.GONE);
            return;
        }
        List<VodInfo.VodSeries> currentList = vodInfo.seriesMap.get(vodInfo.playFlag);
        int epCount = currentList == null ? 0 : currentList.size();
        int flagCount = seriesFlagAdapter == null ? 0 : seriesFlagAdapter.getData().size();
        int groupCount = seriesGroupAdapter == null ? 0 : seriesGroupAdapter.getData().size();

        boolean showEpisodes = epCount > 1;
        boolean showFlags = flagCount > 0;
        boolean showGroups = showEpisodes && groupCount > 1;

        mGridViewFlag.setVisibility(showFlags ? View.VISIBLE : View.GONE);
        mSeriesGroupView.setVisibility(showGroups ? View.VISIBLE : View.GONE);
        mGridView.setVisibility(showEpisodes ? View.VISIBLE : View.GONE);
    }

    private void copyCurrentPlayUrl() {
        try {
            if (vodInfo == null || vodInfo.seriesMap == null || vodInfo.seriesMap.get(vodInfo.playFlag) == null) {
                Toast.makeText(DetailActivity.this, "暂无可复制的播放地址", Toast.LENGTH_SHORT).show();
                return;
            }
            String url = vodInfo.seriesMap.get(vodInfo.playFlag).get(vodInfo.getplayIndex()).url;
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText(null, url));
            Toast.makeText(DetailActivity.this, getString(R.string.det_url), Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
            Toast.makeText(DetailActivity.this, "暂无可复制的播放地址", Toast.LENGTH_SHORT).show();
        }
    }

    private void showMoreActionsDialog() {
        final List<String> actions = new ArrayList<>();
        final String ACTION_DESC = "查看完整简介";
        final String ACTION_SORT = (vodInfo != null && vodInfo.reverseSort) ? "选集切换为正序" : "选集切换为倒序";
        final String ACTION_PUSH = "推送到其他设备";
        final String ACTION_COPY_URL = "复制当前播放地址";

        actions.add(ACTION_DESC);
        if (vodInfo != null && vodInfo.seriesMap != null && vodInfo.seriesMap.get(vodInfo.playFlag) != null
                && vodInfo.seriesMap.get(vodInfo.playFlag).size() > 1) {
            actions.add(ACTION_SORT);
        }
        actions.add(ACTION_PUSH);
        actions.add(ACTION_COPY_URL);

        SelectDialog<String> dialog = new SelectDialog<>(DetailActivity.this);
        dialog.setTip("更多操作");
        dialog.setAdapter(null, new SelectDialogAdapter.SelectDialogInterface<String>() {
            @Override
            public void click(String value, int pos) {
                dialog.dismiss();
                if (ACTION_DESC.equals(value)) {
                    DescDialog descDialog = new DescDialog(mContext);
                    descDialog.setDescribe(mVideo == null ? "" : removeHtmlTag(mVideo.des));
                    descDialog.show();
                } else if (ACTION_SORT.equals(value)) {
                    tvSort.performClick();
                } else if (ACTION_PUSH.equals(value)) {
                    new PushDialog(mContext).show();
                } else if (ACTION_COPY_URL.equals(value)) {
                    copyCurrentPlayUrl();
                }
            }

            @Override
            public String getDisplay(String val) {
                return val;
            }
        }, new DiffUtil.ItemCallback<String>() {
            @Override
            public boolean areItemsTheSame(@NonNull String oldItem, @NonNull String newItem) {
                return oldItem.equals(newItem);
            }

            @Override
            public boolean areContentsTheSame(@NonNull String oldItem, @NonNull String newItem) {
                return oldItem.equals(newItem);
            }
        }, actions, 0);
        dialog.show();
    }

    private void updateSortButtonText() {
        if (vodInfo != null && vodInfo.seriesMap != null && vodInfo.seriesMap.size() > 0) {
            tvSort.setText(vodInfo.reverseSort ? R.string.det_sort_normal : R.string.det_sort);
        }
    }

    private String getHtml(String label, String content) {
        if (content == null) {
            content = "";
        }
        if (label.length() > 0) {
            label = label + ": ";
        }
        return label + "<font color=\"#F5F7FA\">" + content + "</font>";
    }

    private void initData() {
        Intent intent = getIntent();
        if (intent != null && intent.getExtras() != null) {
            Bundle bundle = intent.getExtras();
            loadDetail(bundle.getString("id", null), bundle.getString("sourceKey", ""));
        }
    }

    private void loadDetail(String vid, String key) {
        if (vid != null) {
            vodId = vid;
            sourceKey = key;
            firstsourceKey = key;
            showLoading();
            sourceViewModel.getDetail(sourceKey, vodId);

            boolean isVodCollect = RoomDataManger.isVodCollect(sourceKey, vodId);
            if (isVodCollect) {
                tvCollect.setText(getString(R.string.det_fav_star));
            } else {
                tvCollect.setText(getString(R.string.det_fav_unstar));
            }
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void refresh(RefreshEvent event) {
        if (event.type == RefreshEvent.TYPE_REFRESH) {
            if (event.obj != null) {
                if (event.obj instanceof Integer && GroupCount > 0 && uu != null && !uu.isEmpty()) {
                    int index = (int) event.obj;
                    int mGroupIndex = EpisodeGroupPartitioner.clampGroupIndex(index, GroupCount, uu.size());
                    boolean changeGroup = false;
                    if (mGroupIndex != GroupIndex) {
                        changeGroup = true;
                        if (vodInfo.playIndex >= 0 && vodInfo.playIndex < seriesAdapter.getData().size()) {
                            seriesAdapter.getData().get(vodInfo.playIndex).selected = false;
                            seriesAdapter.notifyItemChanged(vodInfo.playIndex);
                        }
                        if (GroupIndex >= 0 && GroupIndex < seriesGroupAdapter.getData().size()) {
                            seriesGroupAdapter.getData().get(GroupIndex).selected = false;
                            seriesGroupAdapter.notifyItemChanged(GroupIndex);
                        }
                        seriesGroupAdapter.getData().get(mGroupIndex).selected = true;
                        seriesGroupAdapter.notifyItemChanged(mGroupIndex);
                        seriesAdapter.setNewData(uu.get(mGroupIndex));
                        GroupIndex = mGroupIndex;
                        mSeriesGroupView.scrollToPosition(mGroupIndex);
                    }
                    if (index != vodInfo.getplayIndex()) {
                        if (!changeGroup && vodInfo.playIndex >= 0 && vodInfo.playIndex < seriesAdapter.getData().size()) {
                            seriesAdapter.getData().get(vodInfo.playIndex).selected = false;
                            seriesAdapter.notifyItemChanged(vodInfo.playIndex);
                        }
                        vodInfo.playIndex = index % GroupCount;
                        vodInfo.playGroup = mGroupIndex;
                        if (vodInfo.playIndex >= 0 && vodInfo.playIndex < seriesAdapter.getData().size()) {
                            seriesAdapter.getData().get(vodInfo.playIndex).selected = true;
                            seriesAdapter.notifyItemChanged(vodInfo.playIndex);
                            mGridView.scrollToPosition(vodInfo.playIndex);
                        }
                        //保存历史
                        insertVod(firstsourceKey, vodInfo);
                    }
                } else if (event.obj instanceof JSONObject) {
                    vodInfo.playerCfg = ((JSONObject) event.obj).toString();
                    //保存历史
                    insertVod(firstsourceKey, vodInfo);
                }
            }
        } else if (event.type == RefreshEvent.TYPE_QUICK_SEARCH_SELECT) {
            if (event.obj != null) {
                Movie.Video video = (Movie.Video) event.obj;
                cancelQuickSearch();
                loadDetail(video.id, video.sourceKey);
            }
        } else if (event.type == RefreshEvent.TYPE_QUICK_SEARCH_WORD_CHANGE) {
            if (event.obj != null) {
                String word = (String) event.obj;
                switchSearchWord(word);
            }
        } else if (event.type == RefreshEvent.TYPE_QUICK_SEARCH_RESULT && quickSearchController.accepts(event.requestId)) {
            try {
                quickSearchController.onSourceResult(event.obj == null ? null : (AbsXml) event.obj);
            } catch (Exception e) {
                quickSearchController.onSourceResult(null);
            }
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void pushVod(RefreshEvent event) {
        if (event.type == RefreshEvent.TYPE_PUSH_VOD) {
            if (event.obj != null) {
                List<String> data = (List<String>) event.obj;
                OkGo.getInstance().cancelTag("pushVod");
                OkGo.<String>post("http://" + data.get(0) + ":" + data.get(1) + "/action")
                        .tag("pushVod")
                        .params("id", vodId)
                        .params("sourceKey", sourceKey)
                        .params("do", "mirror")
                        .execute(new AbsCallback<String>() {
                            @Override
                            public String convertResponse(okhttp3.Response response) throws Throwable {
                                if (response.body() != null) {
                                    return response.body().string();
                                }
                                throw new IllegalStateException("网络请求错误");
                            }

                            @Override
                            public void onSuccess(Response<String> response) {
                                String r = response.body();
                                if ("mirrored".equals(r))
                                    Toast.makeText(DetailActivity.this, "推送成功", Toast.LENGTH_SHORT).show();
                                else
                                    Toast.makeText(DetailActivity.this, "推送失败，远端tvbox版本不支持", Toast.LENGTH_SHORT).show();
                            }

                            @Override
                            public void onError(Response<String> response) {
                                super.onError(response);
                                Toast.makeText(DetailActivity.this, "推送失败，填的地址可能不对", Toast.LENGTH_SHORT).show();
                            }
                        });
            }
        }
    }

    private void switchSearchWord(String word) {
        cancelQuickSearch();
        quickSearchData.clear();
        searchTitle = word;
        searchResult();
    }

    private void initCheckedSourcesForSearch() {
        mCheckSources = SearchHelper.getSourcesForSearch();
    }

    private void startQuickSearch() {
        cancelQuickSearch();
        initCheckedSourcesForSearch();
        quickSearchWord.clear();
        searchTitle = mVideo.name;
        quickSearchData.clear();
        quickSearchWord.add(searchTitle);
        long requestId = searchResult();
        if (requestId == 0L) return;
        quickSearchController.fetchTokensAsync(searchTitle, requestId, (tokens, tokenReqId) -> {
            quickSearchWord.clear();
            quickSearchWord.addAll(tokens);
            EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_QUICK_SEARCH_WORD, new ArrayList<>(quickSearchWord)));
        });
    }

    private long searchResult() {
        final String title = searchTitle;
        List<SourceBean> searchRequestList = new ArrayList<>(ApiConfig.get().getSourceBeanList());
        SourceBean home = ApiConfig.get().getHomeSourceBean();
        searchRequestList.remove(home);
        if (home != null) searchRequestList.add(0, home);

        List<String> siteKey = SearchSessionController.selectHealthySources(
                searchRequestList, mCheckSources, true, title);
        return quickSearchController.start(title, siteKey, false, false, sourceKey, vodId,
                (key, query, requestId) -> sourceViewModel.getQuickSearch(key, query, requestId),
                new SearchSessionController.ResultListener() {
                    @Override
                    public void onValidSourceItems(List<Movie.Video> validItems) {
                        // Detail quick search dispatches ranked batches to QuickSearchDialog.
                    }

                    @Override
                    public void onInitialFlush(List<Movie.Video> rankedBatch) {
                        quickSearchData.addAll(rankedBatch);
                        EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_QUICK_SEARCH, rankedBatch));
                    }

                    @Override
                    public void onLateAppend(List<Movie.Video> additionalItems) {
                        quickSearchData.addAll(additionalItems);
                        EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_QUICK_SEARCH, additionalItems));
                    }

                    @Override
                    public void onAllFinished(boolean anyResultsDelivered) {
                        // QuickSearchDialog keeps accumulated items.
                    }
                });
    }

    private void cancelQuickSearch() {
        quickSearchController.cancel();
    }

    private void insertVod(String sourceKey, VodInfo vodInfo) {
        try {
            vodInfo.playNote = vodInfo.seriesMap.get(vodInfo.playFlag).get(vodInfo.getplayIndex()).name;
        } catch (Throwable th) {
            vodInfo.playNote = "";
        }
        final VodInfo snapshot = RoomDataManger.snapshotVodInfo(vodInfo);
        if (historyRepository == null) {
            historyRepository = new HistoryRepository<>(AppExecutors.newSingle("detail-history"),
                    value -> RoomDataManger.insertVodRecord(value.sourceKey, value.vodInfo));
        }
        // The writer is long-lived, but every submission owns the source selected for that click.
        historyRepository.submit(new HistorySnapshot(sourceKey, snapshot), (sequence, errorClass) -> {
            if (sequence > 0 && errorClass.isEmpty()) {
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_HISTORY_REFRESH));
            } else {
                android.util.Log.e("DetailActivity", "history write failed: " + errorClass);
            }
        });
    }

    @Override
    protected void onDestroy() {
        if (mGridViewFlag != null && routeDiscoveryDelayRunnable != null) {
            mGridViewFlag.removeCallbacks(routeDiscoveryDelayRunnable);
            routeDiscoveryDelayRunnable = null;
        }
        quickSearchController.destroy();
        OkGo.getInstance().cancelTag("route_probe");
        if (historyRepository != null) {
            historyRepository.close();
            historyRepository = null;
        }
        if (pipActionReceiver != null) {
            try {
                unregisterReceiver(pipActionReceiver);
            } catch (IllegalArgumentException ignored) {
                // Receiver already unregistered.
            }
            pipActionReceiver = null;
        }
        super.onDestroy();
        // 注销广播接收器
        if (mHomeKeyReceiver != null) {
            unregisterReceiver(mHomeKeyReceiver);
            mHomeKeyReceiver = null;
        }
        OkGo.getInstance().cancelTag("detail");
        OkGo.getInstance().cancelTag("pushVod");
        EventBus.getDefault().unregister(this);
        if (!showPreview && FeatureFlags.isThunderEnabled()) Thunder.stop(true);
    }

    @Override
    public void onUserLeaveHint() {
        // takagen99 : Additional check for external player
        if (supportsPiPMode() && showPreview && !playFragment.extPlay && Hawk.get(HawkConfig.BACKGROUND_PLAY_TYPE, 0) == 2) {
            // 创建一个Intent对象，模拟按下Home键
            try { //部分电视使用该方法启动首页闪退比如小米的澎湃OS
                Intent intent = new Intent(Intent.ACTION_MAIN);
                intent.addCategory(Intent.CATEGORY_HOME);
                startActivity(intent);
            } catch (SecurityException e) {
                e.printStackTrace();
                ToastUtils.showShort("画中画 开启失败!");
                return;
            }
            // Calculate Video Resolution
            int vWidth = playFragment.mVideoView.getVideoSize()[0];
            int vHeight = playFragment.mVideoView.getVideoSize()[1];
            Rational ratio = null;
            if (vWidth != 0) {
                if ((((double) vWidth) / ((double) vHeight)) > 2.39) {
                    vHeight = (int) (((double) vWidth) / 2.35);
                }
                ratio = new Rational(vWidth, vHeight);
            } else {
                ratio = new Rational(16, 9);
            }
            List<RemoteAction> actions = new ArrayList<>();
            actions.add(generateRemoteAction(android.R.drawable.ic_media_previous, BROADCAST_ACTION_PREV, "Prev", "Play Previous"));
            actions.add(generateRemoteAction(android.R.drawable.ic_media_play, BROADCAST_ACTION_PLAYPAUSE, "Play", "Play/Pause"));
            actions.add(generateRemoteAction(android.R.drawable.ic_media_next, BROADCAST_ACTION_NEXT, "Next", "Play Next"));
            PictureInPictureParams params = new PictureInPictureParams.Builder()
                    .setAspectRatio(ratio)
                    .setActions(actions).build();
            if (!fullWindows) {
                toggleFullPreview();
            }
            enterPictureInPictureMode(params);
            playFragment.getVodController().hideBottom();
            playFragment.getPlayer().postDelayed(() -> {
                if (!playFragment.getPlayer().isPlaying()) {
                    playFragment.getVodController().togglePlay();
                }
            }, 400);
        }
    }

    @RequiresApi(api = Build.VERSION_CODES.O)
    private RemoteAction generateRemoteAction(int iconResId, int actionCode, String title, String desc) {
        final PendingIntent intent =
                PendingIntent.getBroadcast(
                        DetailActivity.this,
                        actionCode,
                        new Intent(BROADCAST_ACTION).putExtra("action", actionCode),
                        0);
        final Icon icon = Icon.createWithResource(DetailActivity.this, iconResId);
        return (new RemoteAction(icon, title, desc, intent));
    }

    /**
     * 事件接收广播(画中画/后台播放点击事件)
     *
     * @param isRegister 注册/注销
     */
    private void registerActionReceiver(boolean isRegister) {
        if (isRegister) {
            pipActionReceiver = new BroadcastReceiver() {

                @Override
                public void onReceive(Context context, Intent intent) {
                    if (intent == null || !intent.getAction().equals(BROADCAST_ACTION) || playFragment.getVodController() == null) {
                        return;
                    }

                    int currentStatus = intent.getIntExtra("action", 1);
                    if (currentStatus == BROADCAST_ACTION_PREV) {
                        playFragment.playPrevious();
                    } else if (currentStatus == BROADCAST_ACTION_PLAYPAUSE) {
                        playFragment.getVodController().togglePlay();
                    } else if (currentStatus == BROADCAST_ACTION_NEXT) {
                        playFragment.playNext(false);
                    }
                }
            };
            registerReceiver(pipActionReceiver, new IntentFilter(BROADCAST_ACTION));

        } else {
            if (pipActionReceiver != null) {
                unregisterReceiver(pipActionReceiver);
                pipActionReceiver = null;
            }
            if (playFragment.getPlayer().isPlaying()) {
                playFragment.getVodController().togglePlay();
            }
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode);
        registerActionReceiver(supportsPiPMode() && isInPictureInPictureMode);
    }

    /**
     * 后台播放服务开关,开启时注册操作广播,关闭时注销
     */
    private void playServerSwitch(boolean open) {
        if (open) {
            VodInfo.VodSeries vod = vodInfo.seriesMap.get(vodInfo.playFlag).get(vodInfo.getplayIndex());
            PlayService.start(playFragment.getPlayer(), vodInfo.name + "&&" + vod.name);
            registerActionReceiver(true);
        } else {
            if (ServiceUtils.isServiceRunning(PlayService.class)) {
                PlayService.stop();
                registerActionReceiver(false);
            }
        }
    }

    @Override
    public void onBackPressed() {
        boolean showPreview = Hawk.get(HawkConfig.SHOW_PREVIEW, true);
        if (fullWindows) {
            if (playFragment.onBackPressed())
                return;
            playFragment.getVodController().mProgressTop.setVisibility(View.INVISIBLE);
            toggleFullPreview();
            if (mGridView.getVisibility() == View.VISIBLE) {
                mGridView.requestFocus();
            } else {
                tvPlay.requestFocus();
            }
            return;
        } else if (seriesSelect) {
            if (seriesFlagFocus != null && !seriesFlagFocus.isFocused()) {
                seriesFlagFocus.requestFocus();
                return;
            }
        } else if (showPreview && playFragment != null) {
            playFragment.setPlayTitle(false);
            playFragment.mVideoView.release();
        }
        super.onBackPressed();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event != null && playFragment != null && fullWindows) {
            if (playFragment.dispatchKeyEvent(event)) {
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    public void toggleFullPreview() {
        if (windowsPreview == null) {
            windowsPreview = llPlayerFragmentContainer.getLayoutParams();
        }
        if (windowsFull == null) {
            windowsFull = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }

        // Full Window flag
        fullWindows = !fullWindows;
        llPlayerFragmentContainer.setLayoutParams(fullWindows ? windowsFull : windowsPreview);
        llPlayerFragmentContainerBlock.setVisibility(fullWindows ? View.GONE : View.VISIBLE);
        if (fullWindows) {
            mGridView.setVisibility(View.GONE);
            mGridViewFlag.setVisibility(View.GONE);
            mSeriesGroupView.setVisibility(View.GONE);
        } else {
            updatePlaylistSectionVisibility();
        }

        // 全屏下禁用详情页几个按键的焦点 防止上键跑过来 : Disable buttons when full window
        tvPlay.setFocusable(!fullWindows);
        tvCollect.setFocusable(!fullWindows);
        if (tvMore != null) {
            tvMore.setFocusable(!fullWindows);
        }
        toggleSubtitleTextSize();

        // Hide navbar only when video playing on full window, else show navbar
        if (fullWindows) {
            hideSystemUI(false);
        } else {
            showSystemUI();
        }
    }

    void toggleSubtitleTextSize() {
        int subtitleTextSize = SubtitleHelper.getTextSize(this);
        if (!fullWindows) {
            subtitleTextSize *= 0.5;
        }
        EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_SUBTITLE_SIZE_CHANGE, subtitleTextSize));
    }
}
