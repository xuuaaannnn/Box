package com.github.tvbox.osc.storage;

import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.core.config.SettingsStore;
import com.github.tvbox.osc.core.history.EpisodeKey;
import com.github.tvbox.osc.core.history.RouteProgressResolver;
import com.github.tvbox.osc.core.history.WorkKey;
import com.github.tvbox.osc.storage.db.EpisodeProgressEntity;
import com.github.tvbox.osc.storage.db.WatchHistoryDao;
import com.github.tvbox.osc.storage.db.WatchHistoryEntity;
import com.github.tvbox.osc.util.AppExecutors;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;

/**
 * Deep repository owning work-level watch history, per-route episode progress,
 * cross-route resume alignment, and external subtitle bindings.
 *
 * Zero reverse dependencies on ApiConfig, Hawk, or UI activities.
 */
public final class WatchHistoryRepository {
    private static final int HOT_CACHE_MAX = 256;

    private final BoxDatabaseManager dbManager;
    private final SettingsStore settings;
    private final ExecutorService writeExecutor;

    private final LinkedHashMap<String, EpisodeProgressEntity> progressCache =
            new LinkedHashMap<String, EpisodeProgressEntity>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, EpisodeProgressEntity> eldest) {
                    return size() > HOT_CACHE_MAX;
                }
            };

    public WatchHistoryRepository(BoxDatabaseManager dbManager, SettingsStore settings) {
        this.dbManager = dbManager;
        this.settings = settings;
        this.writeExecutor = AppExecutors.newSingle("box-history-db");
    }

    private WatchHistoryDao dao() {
        return dbManager.db().watchHistoryDao();
    }

    /** Copies mutable scalar fields on the caller thread so background persistence never races UI edits. */
    public static VodInfo snapshotVodInfo(VodInfo source) {
        if (source == null) throw new IllegalArgumentException("vodInfo == null");
        VodInfo snapshot = new VodInfo();
        snapshot.last = source.last;
        snapshot.id = source.id;
        snapshot.tid = source.tid;
        snapshot.name = source.name;
        snapshot.type = source.type;
        snapshot.dt = source.dt;
        snapshot.pic = source.pic;
        snapshot.lang = source.lang;
        snapshot.area = source.area;
        snapshot.year = source.year;
        snapshot.state = source.state;
        snapshot.note = source.note;
        snapshot.actor = source.actor;
        snapshot.director = source.director;
        snapshot.des = source.des;
        snapshot.playFlag = source.playFlag;
        snapshot.playIndex = source.playIndex;
        snapshot.playGroup = source.playGroup;
        snapshot.playGroupCount = source.playGroupCount;
        snapshot.playNote = source.playNote;
        snapshot.sourceKey = source.sourceKey;
        snapshot.playerCfg = source.playerCfg;
        snapshot.reverseSort = source.reverseSort;
        return snapshot;
    }

    public void recordWatchSync(String sourceKey, VodInfo vodInfo) {
        if (vodInfo == null || vodInfo.id == null) return;
        final String effectiveSource = (sourceKey != null && !sourceKey.isEmpty())
                ? sourceKey : (vodInfo.sourceKey == null ? "" : vodInfo.sourceKey);
        final int maxRows = settings.preference().historyLimitCount();
        long now = System.currentTimeMillis();
        String workKey = WorkKey.of(vodInfo.name, effectiveSource, vodInfo.id);
        WatchHistoryEntity existing = dao().findByWorkKey(workKey);
        long prevPos = existing == null ? 0L : existing.lastPositionMs;
        long prevDur = existing == null ? 0L : existing.lastDurationMs;
        WatchHistoryEntity entity = WatchHistoryEntity.fromVodInfo(
                effectiveSource, vodInfo, prevPos, prevDur, now);
        dao().upsertHistory(entity);
        dao().trimToLimit(maxRows);
    }

    public void recordWatchAsync(String sourceKey, VodInfo vodInfo) {
        if (vodInfo == null || vodInfo.id == null) return;
        final VodInfo snap = snapshotVodInfo(vodInfo);
        writeExecutor.execute(() -> {
            try {
                recordWatchSync(sourceKey, snap);
            } catch (Throwable ignored) {
                // Best-effort ordered background write.
            }
        });
    }

    public void updatePreferredRouteAsync(String workKey, String sourceKey, String vodId,
                                          String playFlag, int episodeIndex) {
        if (workKey == null || workKey.isEmpty() || vodId == null || vodId.isEmpty()) return;
        writeExecutor.execute(() -> {
            try {
                dao().updatePreferredRoute(
                        workKey,
                        sourceKey == null ? "" : sourceKey,
                        vodId,
                        playFlag == null ? "" : playFlag,
                        Math.max(0, episodeIndex),
                        System.currentTimeMillis()
                );
            } catch (Throwable ignored) {
                // Best-effort preference update.
            }
        });
    }

    public void saveEpisodeProgress(EpisodeKey key, long positionMs, long durationMs) {
        if (key == null || !key.isValid()) return;
        final long now = System.currentTimeMillis();
        final String encoded = key.encode();
        final EpisodeProgressEntity entity = new EpisodeProgressEntity();
        entity.workKey = key.workKey;
        entity.sourceKey = key.sourceKey;
        entity.vodId = key.vodId;
        entity.playFlag = key.playFlag;
        entity.episodeIndex = key.episodeIndex;
        entity.positionMs = Math.max(0L, positionMs);
        entity.durationMs = Math.max(0L, durationMs);
        entity.updatedAtMs = now;

        synchronized (progressCache) {
            EpisodeProgressEntity cached = progressCache.get(encoded);
            if (cached != null && cached.subtitlePath != null) {
                entity.subtitlePath = cached.subtitlePath;
            }
            progressCache.put(encoded, entity);
        }

        writeExecutor.execute(() -> {
            try {
                ensureParentWorkExists(key, now);
                EpisodeProgressEntity existing = dao().findExactProgress(
                        key.workKey, key.sourceKey, key.vodId, key.playFlag, key.episodeIndex);
                if (existing != null && (entity.subtitlePath == null || entity.subtitlePath.isEmpty())) {
                    entity.subtitlePath = existing.subtitlePath == null ? "" : existing.subtitlePath;
                }
                dao().upsertProgress(entity);
                if (positionMs > 0L) {
                    dao().updateLastPosition(key.workKey, positionMs, durationMs, now);
                }
            } catch (Throwable ignored) {
                // Best-effort background progress write.
            }
        });
    }

    public void clearEpisodeProgress(EpisodeKey key) {
        if (key == null || !key.isValid()) return;
        synchronized (progressCache) {
            progressCache.remove(key.encode());
        }
        writeExecutor.execute(() -> {
            try {
                dao().deleteProgress(key.workKey, key.sourceKey, key.vodId, key.playFlag, key.episodeIndex);
            } catch (Throwable ignored) {
                // Ignore deletion failure.
            }
        });
    }

    /**
     * Resolves resume position for an episode:
     * exact same-route progress wins; otherwise safely aligns sibling-route progress via
     * {@link RouteProgressResolver}.
     */
    public RouteProgressResolver.ResumeDecision resolveResume(EpisodeKey key,
                                                              long knownTargetDurationMs,
                                                              long introSkipMs) {
        if (key == null || !key.isValid()) {
            return new RouteProgressResolver.ResumeDecision(Math.max(0L, introSkipMs), RouteProgressResolver.Mode.NONE);
        }
        EpisodeProgressEntity exact = findExactProgress(key);
        long exactPos = exact == null ? 0L : exact.positionMs;
        if (exactPos > 0L) {
            return RouteProgressResolver.resolve(exactPos, 0L, 0L, knownTargetDurationMs, introSkipMs);
        }
        EpisodeProgressEntity sibling = null;
        try {
            sibling = dao().findLatestSiblingProgress(key.workKey, key.episodeIndex);
        } catch (Throwable ignored) {
            // Fall through to NONE.
        }
        if (sibling != null && sibling.positionMs > 0L) {
            return RouteProgressResolver.resolve(
                    0L, sibling.positionMs, sibling.durationMs, knownTargetDurationMs, introSkipMs);
        }
        return RouteProgressResolver.resolve(0L, 0L, 0L, knownTargetDurationMs, introSkipMs);
    }

    public void saveSubtitlePath(String encodedEpisodeKey, String subtitlePath) {
        EpisodeKey key = EpisodeKey.decode(encodedEpisodeKey);
        if (key == null) return;
        final String safePath = subtitlePath == null ? "" : subtitlePath;
        final long now = System.currentTimeMillis();
        synchronized (progressCache) {
            EpisodeProgressEntity cached = progressCache.get(encodedEpisodeKey);
            if (cached != null) {
                cached.subtitlePath = safePath;
                cached.updatedAtMs = now;
            }
        }
        writeExecutor.execute(() -> {
            try {
                ensureParentWorkExists(key, now);
                int updated = dao().updateSubtitlePath(
                        key.workKey, key.sourceKey, key.vodId, key.playFlag, key.episodeIndex, safePath, now);
                if (updated == 0) {
                    EpisodeProgressEntity row = new EpisodeProgressEntity();
                    row.workKey = key.workKey;
                    row.sourceKey = key.sourceKey;
                    row.vodId = key.vodId;
                    row.playFlag = key.playFlag;
                    row.episodeIndex = key.episodeIndex;
                    row.subtitlePath = safePath;
                    row.updatedAtMs = now;
                    dao().upsertProgress(row);
                }
            } catch (Throwable ignored) {
                // Best-effort subtitle binding persistence.
            }
        });
    }

    public String getSubtitlePath(String encodedEpisodeKey) {
        EpisodeKey key = EpisodeKey.decode(encodedEpisodeKey);
        if (key == null) return null;
        EpisodeProgressEntity row = findExactProgress(key);
        if (row == null || row.subtitlePath == null || row.subtitlePath.isEmpty()) return null;
        return row.subtitlePath;
    }

    public void clearSubtitlePath(String encodedEpisodeKey) {
        saveSubtitlePath(encodedEpisodeKey, "");
    }

    public VodInfo findByWorkKey(String workKey) {
        if (workKey == null || workKey.isEmpty()) return null;
        WatchHistoryEntity entity = dao().findByWorkKey(workKey);
        return entity == null ? null : entity.toVodInfo();
    }

    public VodInfo findBySource(String sourceKey, String vodId) {
        if (sourceKey == null || vodId == null) return null;
        WatchHistoryEntity entity = dao().findByPreferredSource(sourceKey, vodId);
        return entity == null ? null : entity.toVodInfo();
    }

    public List<VodInfo> listRecent(int limit) {
        List<WatchHistoryEntity> rows = dao().listRecent(Math.max(1, limit));
        List<VodInfo> result = new ArrayList<>();
        if (rows != null) {
            for (WatchHistoryEntity row : rows) {
                if (row != null && row.title != null && !row.title.isEmpty()) {
                    result.add(row.toVodInfo());
                }
            }
        }
        return result;
    }

    public void deleteWork(String workKey) {
        if (workKey == null || workKey.isEmpty()) return;
        synchronized (progressCache) {
            progressCache.entrySet().removeIf(e -> e.getValue() != null && workKey.equals(e.getValue().workKey));
        }
        dao().deleteByWorkKey(workKey);
    }

    public void clearAll() {
        synchronized (progressCache) {
            progressCache.clear();
        }
        dao().deleteAllHistory();
    }

    private EpisodeProgressEntity findExactProgress(EpisodeKey key) {
        String encoded = key.encode();
        synchronized (progressCache) {
            EpisodeProgressEntity cached = progressCache.get(encoded);
            if (cached != null) return cached;
        }
        EpisodeProgressEntity row = dao().findExactProgress(
                key.workKey, key.sourceKey, key.vodId, key.playFlag, key.episodeIndex);
        if (row != null) {
            synchronized (progressCache) {
                progressCache.put(encoded, row);
            }
        }
        return row;
    }

    private void ensureParentWorkExists(EpisodeKey key, long nowMs) {
        WatchHistoryEntity stub = new WatchHistoryEntity();
        stub.workKey = key.workKey;
        stub.preferredSourceKey = key.sourceKey;
        stub.preferredVodId = key.vodId;
        stub.preferredPlayFlag = key.playFlag;
        stub.episodeIndex = key.episodeIndex;
        stub.updatedAtMs = nowMs;
        dao().insertHistoryIfAbsent(stub);
    }
}
