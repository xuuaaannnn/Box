package com.github.tvbox.osc.subtitle;

import android.os.Handler;
import android.os.HandlerThread;
import android.os.Message;
import androidx.annotation.Nullable;
import android.text.TextUtils;
import android.util.Log;

import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.di.AppGraph;
import com.github.tvbox.osc.core.playback.SubtitleCacheWriter;
import com.github.tvbox.osc.core.playback.SubtitleLoadGuard;
import com.github.tvbox.osc.player.EXOmPlayer;
import com.github.tvbox.osc.subtitle.model.Subtitle;
import com.github.tvbox.osc.subtitle.model.Time;
import com.github.tvbox.osc.util.AppExecutors;
import com.github.tvbox.osc.util.MD5;
import com.github.tvbox.osc.util.SubtitleHelper;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;

import xyz.doikki.videoplayer.player.AbstractPlayer;
import static com.lzy.okgo.utils.HttpUtils.runOnUiThread;

/**
 * @author AveryZhong.
 */

public class DefaultSubtitleEngine implements SubtitleEngine {
    private static final String TAG = DefaultSubtitleEngine.class.getSimpleName();
    private static final int MSG_REFRESH = 0x888;
    private static final int REFRESH_INTERVAL = 100;

    @Nullable
    private HandlerThread mHandlerThread;
    @Nullable
    private Handler mWorkHandler;
    @Nullable
    private List<Subtitle> mSubtitles;
    private volatile UIRenderTask mUIRenderTask;
    private AbstractPlayer mMediaPlayer;
    private OnSubtitlePreparedListener mOnSubtitlePreparedListener;
    private OnSubtitleChangeListener mOnSubtitleChangeListener;
    private final SubtitleLoadGuard loadGuard = new SubtitleLoadGuard();
    private final Object cacheExecutorLock = new Object();
    private ExecutorService cacheExecutor;
    private String playbackGeneration = "";
    private String playSubtitleCacheKey;
    private SubtitleLoader.LoadHandle loadHandle;

    public DefaultSubtitleEngine() {

    }

    @Override
    public void bindToMediaPlayer(AbstractPlayer mediaPlayer) {
        mMediaPlayer = mediaPlayer;
    }

    @Override
    public void setSubtitlePath(final String path) {
        initWorkThread();
        reset();
        if (TextUtils.isEmpty(path)) {
            Log.w(TAG, "loadSubtitleFromRemote: path is null.");
            return;
        }
        final SubtitleLoadGuard.Token token = loadGuard.begin(playbackGeneration, playSubtitleCacheKey, path);
        loadHandle = SubtitleLoader.loadSubtitle(path, new SubtitleLoader.Callback() {
            @Override
            public void onSuccess(final SubtitleLoadSuccessResult result) {
                if (!loadGuard.isActive(token)) return;
                if (result == null || result.timedTextObject == null || result.timedTextObject.captions == null) {
                    Log.d(TAG, "onSuccess: empty subtitle result");
                    return;
                }
                final TreeMap<Integer, Subtitle> captions = result.timedTextObject.captions;
                List<Subtitle> loaded = new ArrayList<>(captions.values());
                if (!loadGuard.isActive(token)) return;
                mSubtitles = loaded;
                setSubtitleDelay(SubtitleHelper.getTimeDelay());
                if (!loadGuard.isActive(token)) return;
                notifyPrepared();
                persistSubtitle(token, result);
            }

            @Override
            public void onError(final Exception exception) {
                if (loadGuard.isActive(token)) {
                    Log.e(TAG, "subtitle load failed: " + exception.getClass().getSimpleName());
                }
            }
        });
    }

    private void persistSubtitle(final SubtitleLoadGuard.Token token,
                                 final SubtitleLoadSuccessResult result) {
        ExecutorService executor;
        synchronized (cacheExecutorLock) {
            if (cacheExecutor == null) cacheExecutor = AppExecutors.newSingle("subtitle-cache");
            executor = cacheExecutor;
        }
        try {
            executor.execute(new Runnable() {
                @Override public void run() {
                    if (!loadGuard.isActive(token)) return;
                    String loadedPath = result.subtitlePath == null ? token.path() : result.subtitlePath;
                    if (loadedPath.startsWith("http://") || loadedPath.startsWith("https://")) {
                        persistRemoteSubtitle(token, result);
                    } else if (token.cacheKey() != null) {
                        try {
                            loadGuard.publishIfActive(token, () ->
                                    AppGraph.get().watchHistory().saveSubtitlePath(token.cacheKey(), token.path()));
                        } catch (java.io.IOException error) {
                            Log.e(TAG, "subtitle cache reference failed: " + error.getClass().getSimpleName());
                        }
                    }
                }
            });
        } catch (RejectedExecutionException rejected) {
            if (loadGuard.isActive(token)) Log.e(TAG, "subtitle cache writer rejected");
        }
    }

    private void persistRemoteSubtitle(SubtitleLoadGuard.Token token, SubtitleLoadSuccessResult result) {
        if (result.content == null) {
            Log.e(TAG, "empty subtitle cache content");
            return;
        }
        File cacheDir = new File(App.getInstance().getCacheDir(), "zimu");
        String fileName = result.fileName == null || result.fileName.length() == 0
                ? "subtitle-" + token.loadId() : new File(result.fileName).getName();
        File target = new File(cacheDir, fileName);
        try {
            boolean published = SubtitleCacheWriter.write(target, token.loadId(), result.content.getBytes(),
                    loadGuard.publisher(token));
            if (published && token.cacheKey() != null) {
                loadGuard.publishIfActive(token, () ->
                        AppGraph.get().watchHistory().saveSubtitlePath(token.cacheKey(), target.getAbsolutePath()));
            }
        } catch (java.io.IOException error) {
            Log.e(TAG, "subtitle cache write failed: " + error.getClass().getSimpleName());
        }
    }

    public void setPlaybackGeneration(String generation) {
        playbackGeneration = generation == null ? "" : generation;
        loadGuard.invalidate();
    }

    @Override
    public void setSubtitleDelay(Integer milliseconds) {
        if (milliseconds == 0) {
            return;
        }
        if (mSubtitles == null || mSubtitles.size() == 0) {
            return;
        }
        List<Subtitle> thisSubtitles = mSubtitles;
        mSubtitles = null;
        for (int i = 0; i < thisSubtitles.size(); i++) {
            Subtitle subtitle = thisSubtitles.get(i);
            Time start = subtitle.start;
            Time end = subtitle.end;
            start.mseconds += milliseconds;
            end.mseconds += milliseconds;
            if (start.mseconds <= 0) {
                start.mseconds = 0;
            }
            if (end.mseconds <= 0) {
                end.mseconds = 0;
            }
            subtitle.start = start;
            subtitle.end = end;
        }
        mSubtitles = thisSubtitles;
    }

    public void setPlaySubtitleCacheKey(String cacheKey) {
        playSubtitleCacheKey = cacheKey;
        loadGuard.invalidate();
    }

    public String getPlaySubtitleCacheKey() {
        return playSubtitleCacheKey;
    }

    @Override
    public void reset() {
        loadGuard.invalidate();
        if (loadHandle != null) {
            loadHandle.cancel();
            loadHandle = null;
        }
        stop();
        mSubtitles = null;
        mUIRenderTask = null;
    }

    @Override
    public void start() {
        Log.d(TAG, "start: ");
        if (mMediaPlayer == null) {
            Log.w(TAG, "MediaPlayer is not bind, You must bind MediaPlayer to "
                    + SubtitleEngine.class.getSimpleName()
                    + " before start() method be called,"
                    + " you can do this by call " +
                    "bindToMediaPlayer(MediaPlayer mediaPlayer) method.");
            return;
        }
        stop();
        if (mWorkHandler != null) {
            mWorkHandler.sendEmptyMessageDelayed(MSG_REFRESH, REFRESH_INTERVAL);
        }

    }

    @Override
    public void pause() {
        stop();
    }

    @Override
    public void resume() {
        start();
    }

    @Override
    public void stop() {
        if (mWorkHandler != null) {
            mWorkHandler.removeMessages(MSG_REFRESH);
        }
    }

    @Override
    public void destroy() {
        Log.d(TAG, "destroy: ");
        loadGuard.invalidate();
        stopWorkThread();
        reset();
        synchronized (cacheExecutorLock) {
            if (cacheExecutor != null) {
                cacheExecutor.shutdownNow();
                cacheExecutor = null;
            }
        }
    }

    private void initWorkThread() {
        stopWorkThread();
        mHandlerThread = new HandlerThread("SubtitleFindThread");
        mHandlerThread.start();
        mWorkHandler = new Handler(mHandlerThread.getLooper(), new Handler.Callback() {
            @Override
            public boolean handleMessage(final Message msg) {
                try {
                	if (mMediaPlayer != null && mMediaPlayer instanceof EXOmPlayer) {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                long delay = REFRESH_INTERVAL;
                                long position = mMediaPlayer.getCurrentPosition();
                                Subtitle subtitle = SubtitleFinder.find(position, mSubtitles);
                                notifyRefreshUI(subtitle);
                                if (subtitle != null) {
                                    delay = subtitle.end.mseconds - position;
                                }

                                if (mWorkHandler != null) {
                                    mWorkHandler.sendEmptyMessageDelayed(MSG_REFRESH, delay);
                                }
                            }
                        });
                        return true;
                    }
                    long delay = REFRESH_INTERVAL;
                    if (mMediaPlayer != null && mMediaPlayer.isPlaying()) {
                        long position = mMediaPlayer.getCurrentPosition();
                        Subtitle subtitle = SubtitleFinder.find(position, mSubtitles);
                        notifyRefreshUI(subtitle);
                        if (subtitle != null) {
                            delay = subtitle.end.mseconds - position;
                        }

                    }
                    if (mWorkHandler != null) {
                        mWorkHandler.sendEmptyMessageDelayed(MSG_REFRESH, delay);
                    }
                } catch (Exception e) {
                    // Best-effort UI refresh: a detached player/view must not kill the worker loop.
                    Log.d(TAG, "subtitle refresh skipped: " + e.getClass().getSimpleName());
                }
                return true;
            }
        });
    }

    private void stopWorkThread() {
        if (mHandlerThread != null) {
            mHandlerThread.quit();
            mHandlerThread = null;
        }
        if (mWorkHandler != null) {
            mWorkHandler.removeCallbacksAndMessages(null);
            mWorkHandler = null;
        }
    }

    private void notifyRefreshUI(final Subtitle subtitle) {
        UIRenderTask task = mUIRenderTask;
        if (task == null) {
            task = new UIRenderTask(mOnSubtitleChangeListener,
                    candidate -> mUIRenderTask == candidate);
            mUIRenderTask = task;
        }
        task.execute(subtitle);
    }

    private void notifyPrepared() {
        if (mOnSubtitlePreparedListener != null) {
            mOnSubtitlePreparedListener.onSubtitlePrepared(mSubtitles);
        }
    }

    @Override
    public void setOnSubtitlePreparedListener(final OnSubtitlePreparedListener listener) {
        mOnSubtitlePreparedListener = listener;
    }

    @Override
    public void setOnSubtitleChangeListener(final OnSubtitleChangeListener listener) {
        mOnSubtitleChangeListener = listener;
    }

}
