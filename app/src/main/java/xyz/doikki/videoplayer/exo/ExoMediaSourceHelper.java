package xyz.doikki.videoplayer.exo;

import android.annotation.SuppressLint;
import android.content.Context;
import android.net.Uri;

import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.util.Util;
import androidx.media3.database.StandaloneDatabaseProvider;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.cache.Cache;
import androidx.media3.datasource.cache.CacheDataSource;
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor;
import androidx.media3.datasource.cache.SimpleCache;
import androidx.media3.datasource.rtmp.RtmpDataSource;
import androidx.media3.exoplayer.dash.DashMediaSource;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.rtsp.RtspMediaSource;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.ExtractorsFactory;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;
import androidx.media3.extractor.ts.TsExtractor;

import com.github.tvbox.osc.core.player.ExoNetworkSnapshot;
import com.github.tvbox.osc.util.FileUtils;
import com.google.androidx.media3.exoplayer.ext.okhttp.OkHttpDataSource;

import java.io.File;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.util.Map;

import okhttp3.OkHttpClient;

public final class ExoMediaSourceHelper {
    private static volatile ExoMediaSourceHelper sInstance;

    private final String mUserAgent;
    private final Context mAppContext;
    private OkHttpClient mOkClient;
    private Cache mCache;

    @SuppressLint("UnsafeOptInUsageError")
    private ExoMediaSourceHelper(Context context) {
        mAppContext = context.getApplicationContext();
        mUserAgent = Util.getUserAgent(mAppContext, mAppContext.getApplicationInfo().name);
    }

    public static ExoMediaSourceHelper getInstance(Context context) {
        if (sInstance == null) {
            synchronized (ExoMediaSourceHelper.class) {
                if (sInstance == null) sInstance = new ExoMediaSourceHelper(context);
            }
        }
        return sInstance;
    }

    private static MediaItem getMediaItem(String uri, int errorCode) {
        MediaItem.Builder builder = new MediaItem.Builder().setUri(Uri.parse(uri.trim().replace("\\", "")));
        if (errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED) {
            builder.setMimeType(MimeTypes.APPLICATION_M3U8);
        }
        return builder.build();
    }

    @SuppressLint("UnsafeOptInUsageError")
    private static synchronized ExtractorsFactory getExtractorsFactory() {
        return new DefaultExtractorsFactory()
                .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS)
                .setTsExtractorTimestampSearchBytes(TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES * 3);
    }

    public void setOkClient(OkHttpClient client) {
        mOkClient = client;
    }

    public MediaSource getMediaSource(String uri) { return getMediaSource(uri, null, false); }
    public MediaSource getMediaSource(String uri, Map<String, String> headers) {
        return getMediaSource(uri, headers, false);
    }
    public MediaSource getMediaSource(String uri, boolean isCache) {
        return getMediaSource(uri, null, isCache);
    }
    public MediaSource getMediaSource(String uri, Map<String, String> headers, boolean isCache) {
        return getMediaSource(uri, headers, isCache, -1);
    }
    public MediaSource getMediaSource(String uri, Map<String, String> headers, boolean isCache, int errorCode) {
        return getMediaSource(uri, headers, isCache, errorCode, null, -1);
    }

    @SuppressLint("UnsafeOptInUsageError")
    public MediaSource getMediaSource(String uri, Map<String, String> headers, boolean isCache,
                                      int errorCode, String proxyHost, int proxyPort) {
        Uri contentUri = Uri.parse(uri);
        if ("rtmp".equals(contentUri.getScheme())) {
            return new ProgressiveMediaSource.Factory(new RtmpDataSource.Factory())
                    .createMediaSource(MediaItem.fromUri(contentUri));
        } else if ("rtsp".equals(contentUri.getScheme())) {
            return new RtspMediaSource.Factory().createMediaSource(MediaItem.fromUri(contentUri));
        }
        ExoNetworkSnapshot network = new ExoNetworkSnapshot(mUserAgent, headers);
        if (proxyHost != null) network = network.withSocksProxy(proxyHost, proxyPort);
        PlaybackDataSources sources = new PlaybackDataSources(network, isCache);
        switch (inferContentType(uri)) {
            case C.TYPE_DASH:
                return new DashMediaSource.Factory(sources.defaultFactory).createMediaSource(MediaItem.fromUri(contentUri));
            case C.TYPE_HLS:
                return new HlsMediaSource.Factory(sources.httpFactory)
                        .setAllowChunklessPreparation(true)
                        .setExtractorFactory(new MyHlsExtractorFactory())
                        .createMediaSource(MediaItem.fromUri(contentUri));
            default:
            case C.TYPE_OTHER:
                if (errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED) {
                    return new DefaultMediaSourceFactory(sources.defaultFactory, getExtractorsFactory())
                            .createMediaSource(getMediaItem(uri, errorCode));
                }
                return new ProgressiveMediaSource.Factory(sources.defaultFactory)
                        .createMediaSource(MediaItem.fromUri(contentUri));
        }
    }

    private final class PlaybackDataSources {
        final OkHttpDataSource.Factory httpFactory;
        final DataSource.Factory defaultFactory;

        @SuppressLint("UnsafeOptInUsageError")
        PlaybackDataSources(ExoNetworkSnapshot network, boolean isCache) {
            OkHttpClient playbackClient = mOkClient;
            if (network.hasProxy()) {
                Proxy proxy = new Proxy(Proxy.Type.SOCKS,
                        new InetSocketAddress(network.proxyHost(), network.proxyPort()));
                // newBuilder retains the shared pool/dispatcher while proxy state belongs to this play.
                playbackClient = playbackClient.newBuilder().proxy(proxy).build();
            }
            httpFactory = newHttpFactory(playbackClient, network);
            DataSource.Factory upstream = new DefaultDataSource.Factory(mAppContext, httpFactory);
            if (isCache) {
                if (mCache == null) mCache = newCache();
                upstream = new CacheDataSource.Factory()
                        .setCache(mCache)
                        .setUpstreamDataSourceFactory(upstream)
                        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR);
            }
            defaultFactory = upstream;
        }
    }

    @SuppressLint("UnsafeOptInUsageError")
    OkHttpDataSource.Factory newHttpFactory(OkHttpClient client, ExoNetworkSnapshot network) {
        if (client == null) throw new IllegalStateException("Exo OkHttpClient not initialized");
        return new OkHttpDataSource.Factory(client)
                .setUserAgent(network.userAgent())
                .setDefaultRequestProperties(network.defaultRequestProperties());
    }

    @SuppressLint("UnsafeOptInUsageError")
    private Cache newCache() {
        return new SimpleCache(new File(FileUtils.getExternalCachePath(), "exo-video-cache"),
                new LeastRecentlyUsedCacheEvictor(512 * 1024 * 1024),
                new StandaloneDatabaseProvider(mAppContext));
    }

    @SuppressLint("UnsafeOptInUsageError")
    private int inferContentType(String fileName) {
        fileName = fileName.toLowerCase();
        if (fileName.contains(".mpd") || fileName.contains("type=mpd")) return C.TYPE_DASH;
        if (fileName.contains("m3u8")) return C.TYPE_HLS;
        return C.TYPE_OTHER;
    }

    public void setCache(Cache cache) {
        this.mCache = cache;
    }
}
