package com.github.tvbox.osc.player.media3;

import android.annotation.SuppressLint;
import android.content.Context;
import android.net.Uri;

import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.util.Util;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.exoplayer.dash.DashMediaSource;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.ExtractorsFactory;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;
import androidx.media3.extractor.ts.TsExtractor;

import com.github.tvbox.osc.core.player.ExoNetworkSnapshot;
import com.github.tvbox.osc.network.HttpClientFactory;
import com.google.androidx.media3.exoplayer.ext.okhttp.OkHttpDataSource;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.util.Locale;
import java.util.Map;

import okhttp3.OkHttpClient;

/**
 * Per-play Media3 MediaSource builder backed by {@link HttpClientFactory#playbackClient()}
 * and immutable {@link ExoNetworkSnapshot} header/proxy isolation (no global header bleed).
 */
public final class Media3SourceBuilder {
    private final Context appContext;
    private final HttpClientFactory http;
    private final String defaultUserAgent;

    @SuppressLint("UnsafeOptInUsageError")
    public Media3SourceBuilder(Context context, HttpClientFactory http) {
        this.appContext = context.getApplicationContext();
        this.http = http;
        this.defaultUserAgent = Util.getUserAgent(appContext, appContext.getApplicationInfo().name);
    }

    @SuppressLint("UnsafeOptInUsageError")
    public MediaSource build(String uri, Map<String, String> headers, int errorCode,
                             String proxyHost, int proxyPort) {
        Uri contentUri = Uri.parse(uri);
        ExoNetworkSnapshot network = new ExoNetworkSnapshot(defaultUserAgent, headers);
        if (proxyHost != null) {
            network = network.withSocksProxy(proxyHost, proxyPort);
        }
        OkHttpClient client = http.playbackClient();
        if (network.hasProxy()) {
            Proxy proxy = new Proxy(Proxy.Type.SOCKS,
                    new InetSocketAddress(network.proxyHost(), network.proxyPort()));
            client = client.newBuilder().proxy(proxy).build();
        }
        OkHttpDataSource.Factory httpFactory = new OkHttpDataSource.Factory(client)
                .setUserAgent(network.userAgent())
                .setDefaultRequestProperties(network.defaultRequestProperties());
        DataSource.Factory defaultFactory = new DefaultDataSource.Factory(appContext, httpFactory);

        switch (inferContentType(uri)) {
            case C.TYPE_DASH:
                return new DashMediaSource.Factory(defaultFactory)
                        .createMediaSource(MediaItem.fromUri(contentUri));
            case C.TYPE_HLS:
                return new HlsMediaSource.Factory(httpFactory)
                        .setAllowChunklessPreparation(true)
                        .setExtractorFactory(new MyHlsExtractorFactory())
                        .createMediaSource(MediaItem.fromUri(contentUri));
            default:
            case C.TYPE_OTHER:
                if (errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED) {
                    MediaItem item = new MediaItem.Builder()
                            .setUri(Uri.parse(uri.trim().replace("\\", "")))
                            .setMimeType(MimeTypes.APPLICATION_M3U8)
                            .build();
                    return new DefaultMediaSourceFactory(defaultFactory, extractorsFactory())
                            .createMediaSource(item);
                }
                return new ProgressiveMediaSource.Factory(defaultFactory)
                        .createMediaSource(MediaItem.fromUri(contentUri));
        }
    }

    @SuppressLint("UnsafeOptInUsageError")
    private static ExtractorsFactory extractorsFactory() {
        return new DefaultExtractorsFactory()
                .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS)
                .setTsExtractorTimestampSearchBytes(TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES * 3);
    }

    @SuppressLint("UnsafeOptInUsageError")
    private static int inferContentType(String uri) {
        if (uri == null) return C.TYPE_OTHER;
        String lower = uri.toLowerCase(Locale.ROOT);
        if (lower.contains(".mpd") || lower.contains("type=mpd")) return C.TYPE_DASH;
        if (lower.contains("m3u8")) return C.TYPE_HLS;
        return C.TYPE_OTHER;
    }
}
