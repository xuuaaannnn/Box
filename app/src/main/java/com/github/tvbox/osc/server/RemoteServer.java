package com.github.tvbox.osc.server;

import static com.github.tvbox.osc.util.RegexUtils.getPattern;
import android.annotation.SuppressLint;
import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Environment;
import android.os.SystemClock;
import android.util.Base64;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.event.ServerEvent;
import com.github.tvbox.osc.core.playback.HeaderSnapshot;
import com.github.tvbox.osc.core.playback.PlaybackGeneration;
import com.github.tvbox.osc.core.playback.PlaybackSessionRegistry;
import com.github.tvbox.osc.core.playback.PlaylistEntry;
import com.github.tvbox.osc.core.playback.SegmentRequest;
import com.github.tvbox.osc.core.proxy.PathConfinement;
import com.github.tvbox.osc.core.proxy.ProxyAdmissionController;
import com.github.tvbox.osc.core.proxy.WarmSegmentCache;
import com.github.tvbox.osc.di.AppGraph;
import com.github.tvbox.osc.util.FileUtils;
import com.github.tvbox.osc.util.LowEndProfile;
import com.github.tvbox.osc.util.M3U8;
import com.github.tvbox.osc.util.OkGoHelper;
import com.github.tvbox.osc.util.PlaybackTrace;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.github.tvbox.osc.util.Proxy;
import org.greenrobot.eventbus.EventBus;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Comparator;
import java.util.Date;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import fi.iki.elonen.NanoHTTPD;
import okhttp3.Request;
import okhttp3.ResponseBody;

/**
 * @author pj567
 * @date :2021/1/5
 * @description:
 */
public class RemoteServer extends NanoHTTPD {
    private Context mContext;
    public static int serverPort = 9978;
    private boolean isStarted = false;
    private DataReceiver mDataReceiver;
    private ArrayList < RequestProcess > getRequestList = new ArrayList < > ();
    private ArrayList < RequestProcess > postRequestList = new ArrayList < > ();
    private static final String PATTERN_ETH_STR = "^eth\\d+$";
    private static final Pattern ETH_PATTERN = Pattern.compile(PATTERN_ETH_STR);
    private static final PlaybackSessionRegistry PLAYBACK_SESSIONS = new PlaybackSessionRegistry();
    public static String vodName;
    public static String artist;
    private static final Response.IStatus HTTP_BAD_GATEWAY = new SimpleStatus(502, "Bad Gateway");
    private static final Response.IStatus HTTP_GATEWAY_TIMEOUT = new SimpleStatus(504, "Gateway Timeout");
    private static final Response.IStatus HTTP_TOO_MANY_REQUESTS = new SimpleStatus(429, "Too Many Requests");
    private static final Response.IStatus HTTP_SERVICE_UNAVAILABLE = new SimpleStatus(503, "Service Unavailable");
    /** /m3u8-proxy：幂等 GET 最多两次；分段超时 + 12s callTimeout 避免误杀高清慢片。 */
    private static final int M3U8_PROXY_MAX_ATTEMPTS = 2;
    /** 流式投递兜底预算，覆盖高清大切片完整读取窗口。 */
    private static final long M3U8_PROXY_STREAM_BUDGET_MS = 15000;
    private static final WarmSegmentCache WARM_SEGMENT_CACHE = new WarmSegmentCache(
            LowEndProfile.isLowEndDevice(App.getInstance())
                    ? WarmSegmentCache.LOW_RAM_MAX_BYTES : WarmSegmentCache.DEFAULT_MAX_BYTES);
    /* Explicit resource caps, not a calibrated performance/concurrency tuning claim. */
    private static final int M3U8_PROXY_MAX_IN_FLIGHT = 8;
    private static final int M3U8_PROXY_MAX_QUEUED = 8;
    private static final long M3U8_PROXY_ADMISSION_WAIT_MS = 250;
    private ProxyAdmissionController proxyAdmission = new ProxyAdmissionController(
            M3U8_PROXY_MAX_IN_FLIGHT, M3U8_PROXY_MAX_QUEUED);
    private M3u8ProxyEngine proxyEngine = createProxyEngine(proxyAdmission);

    public RemoteServer(int port, Context context) {
        super(port);
        mContext = context;
        addGetRequestProcess();
        addPostRequestProcess();
    }

    private void addGetRequestProcess() {
        getRequestList.add(new RawRequestProcess(this.mContext, "/", R.raw.index, NanoHTTPD.MIME_HTML));
        getRequestList.add(new RawRequestProcess(this.mContext, "/index.html", R.raw.index, NanoHTTPD.MIME_HTML));
        getRequestList.add(new RawRequestProcess(this.mContext, "/style.css", R.raw.style, "text/css"));
        getRequestList.add(new RawRequestProcess(this.mContext, "/ui.css", R.raw.ui, "text/css"));
        getRequestList.add(new RawRequestProcess(this.mContext, "/jquery.js", R.raw.jquery, "application/x-javascript"));
        getRequestList.add(new RawRequestProcess(this.mContext, "/script.js", R.raw.script, "application/x-javascript"));
        getRequestList.add(new RawRequestProcess(this.mContext, "/favicon.ico", R.drawable.app_icon, "image/x-icon"));
    }

    private void addPostRequestProcess() {
        postRequestList.add(new InputRequestProcess(this));
    }

    @Override
    public synchronized void start(int timeout, boolean daemon) throws IOException {
        if (!proxyAdmission.accepting()) {
            proxyAdmission = new ProxyAdmissionController(M3U8_PROXY_MAX_IN_FLIGHT, M3U8_PROXY_MAX_QUEUED);
            proxyEngine = createProxyEngine(proxyAdmission);
        }
        isStarted = true;
        super.start(timeout, daemon);
        EventBus.getDefault().post(new ServerEvent(ServerEvent.SERVER_SUCCESS));
    }

    @Override
    public void stop() {
        proxyEngine.close();
        super.stop();
        isStarted = false;
    }

    private M3u8ProxyEngine createProxyEngine(ProxyAdmissionController controller) {
        return new M3u8ProxyEngine(M3U8_PROXY_MAX_ATTEMPTS, M3U8_PROXY_STREAM_BUDGET_MS,
                M3U8_PROXY_ADMISSION_WAIT_MS, controller, new OkHttpTransport(),
                SystemClock::elapsedRealtime, PlaybackTrace::event, WARM_SEGMENT_CACHE);
    }

    public static WarmSegmentCache warmSegmentCache() {
        return WARM_SEGMENT_CACHE;
    }

    private Response getProxy(Object[] rs){
        try {
            if (rs[0] instanceof NanoHTTPD.Response) return (NanoHTTPD.Response) rs[0];
            int code = (int) rs[0];
            String mime = (String) rs[1];
            InputStream stream = rs[2] != null ? (InputStream) rs[2] : null;
            Response response = NanoHTTPD.newChunkedResponse(
                    Response.Status.lookup(code),
                    mime,
                    stream
            );
            // 添加头部信息
            if (rs.length >= 4 && rs[3] instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, String> mapHeader = (Map<String, String>) rs[3];
                if(!mapHeader.isEmpty()){
                    for (String key : mapHeader.keySet()) {
                        response.addHeader(key, mapHeader.get(key));
                    }
                }
            }
            return response;
        } catch (Throwable th) {
            return NanoHTTPD.newFixedLengthResponse(Response.Status.INTERNAL_ERROR, NanoHTTPD.MIME_PLAINTEXT, "500");
        }
    }
    @Override
    public Response serve(IHTTPSession session) {
        EventBus.getDefault().post(new ServerEvent(ServerEvent.SERVER_CONNECTION));
        if (!session.getUri().isEmpty()) {
            String fileName = session.getUri().trim();
            if (fileName.indexOf('?') >= 0) {
                fileName = fileName.substring(0, fileName.indexOf('?'));
            }
            if (session.getMethod() == Method.GET) {
                for (RequestProcess process: getRequestList) {
                    if (process.isRequest(session, fileName)) {
                        return process.doResponse(session, fileName, session.getParms(), null);
                    }
                }
                if (fileName.equals("/api/remote/version")) {
                    return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, NanoHTTPD.MIME_PLAINTEXT, "hello");
                }
                if (fileName.equals("/api/updateUrl")) {
                    Map<String, String> queryParams = session.getParms();
                    String pushedUrl = queryParams == null ? null : queryParams.get("url");
                    if (pushedUrl != null && pushedUrl.trim().length() > 0) {
                        EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_PUSH_URL, pushedUrl.trim()));
                        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, NanoHTTPD.MIME_PLAINTEXT, "ok");
                    }
                    return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.BAD_REQUEST, NanoHTTPD.MIME_PLAINTEXT, "error:missing url");
                }
                if (fileName.equals("/media")) {
                    JSONObject jsonObject = new JSONObject();
                    try {
                        jsonObject.put("title", vodName);
                        jsonObject.put("artist", artist);
                    } catch (JSONException e) {
                        e.printStackTrace();
                    }
                    return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, NanoHTTPD.MIME_PLAINTEXT, jsonObject.toString());
                }
                if (fileName.equals("/proxy")) {
                    Map < String, String > params = session.getParms();
                    params.putAll(session.getHeaders());
                    params.put("request-headers", new Gson().toJson(session.getHeaders()));
                    if (params.containsKey("do")) {
                        Object[] rs = ApiConfig.get().proxyLocal(params);
                        return getProxy(rs);
                    }
                    if (params.containsKey("go")) {
                        Object[] rs = Proxy.proxy(params);
                        return getProxy(rs);
                    }
                } else if (fileName.startsWith("/file/")) {
                    try {
                        String f = fileName.substring(6);
                        File rootDir = Environment.getExternalStorageDirectory();
                        File localFile = PathConfinement.resolveSafe(rootDir, f);
                        if (localFile == null) {
                            return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.FORBIDDEN, NanoHTTPD.MIME_PLAINTEXT, "Forbidden path");
                        }
                        if (localFile.exists()) {
                            if (localFile.isFile()) {
                                return NanoHTTPD.newChunkedResponse(NanoHTTPD.Response.Status.OK, "application/octet-stream", new FileInputStream(localFile));
                            } else {
                                return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, NanoHTTPD.MIME_PLAINTEXT, fileList(rootDir.getAbsolutePath(), f));
                            }
                        } else {
                            return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.NOT_FOUND, NanoHTTPD.MIME_PLAINTEXT, "File not found");
                        }
                    } catch (Throwable th) {
                        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.INTERNAL_ERROR, NanoHTTPD.MIME_PLAINTEXT, "File error");
                    }
                } else if (fileName.equals("/dns-query")) {
                    String name = session.getParms().get("name");
                    byte[] rs = null;
                    try {
                        rs = OkGoHelper.dnsOverHttps.lookupHttpsForwardSync(name);
                    } catch (Throwable th) {
                        rs = new byte[0];
                    }
                    return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, "application/dns-message", new ByteArrayInputStream(rs), rs.length);
                } else if (fileName.startsWith("/m3u8-proxy/")) {
                    return proxyM3u8Segment(session, fileName);
                } else if (fileName.equals("/m3u8") || fileName.equals("/m3u8.m3u8") || fileName.startsWith("/m3u8/")) {
                    String content = getM3u8Content(fileName);
                    if (content == null) {
                        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.NOT_FOUND, NanoHTTPD.MIME_PLAINTEXT, "m3u8 session not found");
                    }
                    Response response = NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, "application/vnd.apple.mpegurl", content);
                    response.addHeader("Cache-Control", "no-store");
                    return response;
                } else if (fileName.startsWith("/dash/")) {
                    String dashData = App.getInstance().getDashData();
                    try {
                        String data = new String(Base64.decode(dashData, Base64.DEFAULT | Base64.NO_WRAP), "UTF-8");
                        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, "application/dash+xml", data);
                    } catch (Throwable th) {
                        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.INTERNAL_ERROR, NanoHTTPD.MIME_PLAINTEXT, dashData);
                    }
                }
            } else if (session.getMethod() == Method.POST) {
                Map < String, String > files = new HashMap < String, String > ();
                try {
                    if (session.getHeaders().containsKey("content-type")) {
                        String hd = session.getHeaders().get("content-type");
                        if (hd != null) {
                            // cuke: 修正中文乱码问题
                            if (hd.toLowerCase().contains("multipart/form-data") && !hd.toLowerCase().contains("charset=")) {
                                Matcher matcher = getPattern("[ |\t]*(boundary[ |\t]*=[ |\t]*['|\"]?[^\"^'^;^,]*['|\"]?)", Pattern.CASE_INSENSITIVE).matcher(hd);
                                String boundary = matcher.find() ? matcher.group(1) : null;
                                if (boundary != null) {
                                    session.getHeaders().put("content-type", "multipart/form-data; charset=utf-8; " + boundary);
                                }
                            }
                        }
                    }
                    session.parseBody(files);
                } catch (IOException IOExc) {
                    return createPlainTextResponse(NanoHTTPD.Response.Status.INTERNAL_ERROR, "SERVER INTERNAL ERROR: IOException: " + IOExc.getMessage());
                } catch (NanoHTTPD.ResponseException rex) {
                    return createPlainTextResponse(rex.getStatus(), rex.getMessage());
                }
                for (RequestProcess process: postRequestList) {
                    if (process.isRequest(session, fileName)) {
                        return process.doResponse(session, fileName, session.getParms(), files);
                    }
                }
                try {
                    Map < String, String > params = session.getParms();
                    File rootDir = Environment.getExternalStorageDirectory();
                    if (fileName.equals("/upload")) {
                        String path = params.get("path");
                        File targetDir = PathConfinement.resolveSafe(rootDir, path);
                        if (targetDir == null) {
                            return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.FORBIDDEN, NanoHTTPD.MIME_PLAINTEXT, "Forbidden path");
                        }
                        for (String k: files.keySet()) {
                            if (k.startsWith("files-")) {
                                String fn = params.get(k);
                                String tmpFile = files.get(k);
                                File tmp = new File(tmpFile);
                                File file = PathConfinement.resolveSafe(targetDir, fn);
                                if (file == null) continue;
                                if (file.exists()) file.delete();
                                if (tmp.exists()) {
                                    if (fn != null && fn.toLowerCase().endsWith(".zip")) {
                                        unzip(tmp, targetDir.getAbsolutePath());
                                    } else {
                                        FileUtils.copyFile(tmp, file);
                                    }
                                }
                                if (tmp.exists()) tmp.delete();
                            }
                        }
                        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, NanoHTTPD.MIME_PLAINTEXT, "OK");
                    } else if (fileName.equals("/newFolder")) {
                        String path = params.get("path");
                        String name = params.get("name");
                        File parentDir = PathConfinement.resolveSafe(rootDir, path);
                        File file = parentDir == null ? null : PathConfinement.resolveSafe(parentDir, name);
                        if (file == null) {
                            return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.FORBIDDEN, NanoHTTPD.MIME_PLAINTEXT, "Forbidden path");
                        }
                        if (!file.exists()) {
                            file.mkdirs();
                            File flag = new File(file, ".tvbox_folder");
                            if (!flag.exists()) flag.createNewFile();
                        }
                        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, NanoHTTPD.MIME_PLAINTEXT, "OK");
                    } else if (fileName.equals("/delFolder")) {
                        String path = params.get("path");
                        File file = PathConfinement.resolveSafe(rootDir, path);
                        if (file == null || file.equals(rootDir.getCanonicalFile())) {
                            return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.FORBIDDEN, NanoHTTPD.MIME_PLAINTEXT, "Forbidden path");
                        }
                        if (file.exists()) {
                            FileUtils.recursiveDelete(file);
                        }
                        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, NanoHTTPD.MIME_PLAINTEXT, "OK");
                    } else if (fileName.equals("/delFile")) {
                        String path = params.get("path");
                        File file = PathConfinement.resolveSafe(rootDir, path);
                        if (file == null || file.equals(rootDir.getCanonicalFile())) {
                            return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.FORBIDDEN, NanoHTTPD.MIME_PLAINTEXT, "Forbidden path");
                        }
                        if (file.exists()) {
                            file.delete();
                        }
                        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, NanoHTTPD.MIME_PLAINTEXT, "OK");
                    }
                } catch (Throwable th) {
                    return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, NanoHTTPD.MIME_PLAINTEXT, "OK");
                }
            }
        }
        //default page: index.html
        return getRequestList.get(0).doResponse(session, "", null, null);
    }

    public void setDataReceiver(DataReceiver receiver) {
        mDataReceiver = receiver;
    }

    public DataReceiver getDataReceiver() {
        return mDataReceiver;
    }

    public boolean isStarting() {
        return isStarted;
    }

    public static PlaybackGeneration activatePlayback(String ownerId, String opaqueToken) {
        return PLAYBACK_SESSIONS.activate(ownerId, opaqueToken);
    }

    public static boolean isPlaybackActive(PlaybackGeneration generation) {
        return PLAYBACK_SESSIONS.isActive(generation);
    }

    public static PlaybackGeneration playbackGeneration(String ownerId, String opaqueToken) {
        return PLAYBACK_SESSIONS.findActive(ownerId, opaqueToken);
    }

    public static PlaylistEntry putM3u8Session(PlaybackGeneration generation, String content,
                                               Map<String, String> headers, Map<String, String> segmentTargets) {
        return putM3u8Session(generation, content, headers, segmentTargets, "", false);
    }

    public static PlaylistEntry putM3u8Session(PlaybackGeneration generation, String content,
                                               Map<String, String> headers, Map<String, String> segmentTargets,
                                               String sourceKey, boolean preserveTimeline) {
        if (generation == null || content == null || segmentTargets == null) return null;
        return PLAYBACK_SESSIONS.putIfActive(generation, content, new HeaderSnapshot(headers),
                segmentTargets, sourceKey, preserveTimeline);
    }

    public static void removeM3u8Session(PlaybackGeneration generation) {
        if (generation != null) PLAYBACK_SESSIONS.deactivate(generation);
    }

    public static void removeM3u8Session(PlaybackGeneration generation, long entryVersion) {
        if (generation != null) PLAYBACK_SESSIONS.removeIfSame(generation, entryVersion);
    }

    private String getM3u8Content(String fileName) {
        if (!fileName.startsWith("/m3u8/")) return null;
        String sessionId = fileName.substring("/m3u8/".length());
        if (sessionId.endsWith(".m3u8")) sessionId = sessionId.substring(0, sessionId.length() - ".m3u8".length());
        return PLAYBACK_SESSIONS.readPlaylist(sessionId);
    }

    private Response proxyM3u8Segment(IHTTPSession session, String fileName) {
        String[] parts = fileName.split("/");
        if (parts.length != 4) {
            return NanoHTTPD.newFixedLengthResponse(Response.Status.BAD_REQUEST, NanoHTTPD.MIME_PLAINTEXT, "invalid opaque segment");
        }
        PlaylistEntry entry = PLAYBACK_SESSIONS.readEntry(parts[2]);
        if (entry == null) {
            return NanoHTTPD.newFixedLengthResponse(Response.Status.NOT_FOUND, NanoHTTPD.MIME_PLAINTEXT, "m3u8 session not found");
        }
        String traceSessionId = entry.generation().opaque();
        SegmentRequest segment;
        try {
            segment = SegmentRequest.create(entry, parts[3], session.getHeaders().get("range"),
                    session.getHeaders().get("user-agent"));
        } catch (IllegalArgumentException unknownSegment) {
            return NanoHTTPD.newFixedLengthResponse(Response.Status.NOT_FOUND, NanoHTTPD.MIME_PLAINTEXT, "segment not found");
        }
        String url = segment.target();
        M3u8ProxyEngine.Result result = proxyEngine.open(traceSessionId, url, segment.headers());
        if (!result.isUpstreamStream()) {
            return NanoHTTPD.newFixedLengthResponse(statusForCode(result.statusCode()),
                    NanoHTTPD.MIME_PLAINTEXT, result.message());
        }

        InputStream upstreamStream = result.stream();
        try {
            String effectiveUrl = result.finalUrl() != null && result.finalUrl().length() > 0 ? result.finalUrl() : url;
            String mime = result.contentType() == null ? mimeForUrl(effectiveUrl) : result.contentType();
            long contentLength = result.contentLength();
            Response.IStatus status = statusForCode(result.statusCode());
            String rangeHeader = session.getHeaders().get("range");
            boolean noRange = rangeHeader == null || rangeHeader.trim().isEmpty();
            if (noRange && result.statusCode() == 200
                    && contentLength <= M3U8.MAX_PURIFY_CHARS
                    && M3U8.isPlaylistResponse(effectiveUrl, mime)) {
                return servePurifiedSubPlaylist(entry, traceSessionId, effectiveUrl, mime, upstreamStream, result);
            }
            Response response = contentLength >= 0
                    ? NanoHTTPD.newFixedLengthResponse(status, mime, upstreamStream, contentLength)
                    : NanoHTTPD.newChunkedResponse(status, mime, upstreamStream);
            addResultHeader(response, result, "Content-Range");
            addResultHeader(response, result, "Accept-Ranges");
            addResultHeader(response, result, "ETag");
            addResultHeader(response, result, "Last-Modified");
            addResultHeader(response, result, "Expires");
            response.addHeader("X-Proxy-Elapsed", String.valueOf(result.elapsedMs()));
            response.addHeader("Cache-Control", "no-store");
            return response;
        } catch (Throwable adapterError) {
            try {
                upstreamStream.close();
            } catch (IOException closeError) {
                PlaybackTrace.event(traceSessionId, "M3U8_PROXY_ADAPTER_CLOSE",
                        "err=" + closeError.getClass().getSimpleName());
            }
            PlaybackTrace.event(traceSessionId, "M3U8_PROXY_ADAPTER_FAIL",
                    "err=" + adapterError.getClass().getSimpleName());
            return NanoHTTPD.newFixedLengthResponse(HTTP_BAD_GATEWAY, NanoHTTPD.MIME_PLAINTEXT, "proxy error");
        }
    }

    /**
     * Recursively purifies and rewrites child/variant HLS sub-playlists fetched through the local
     * opaque proxy so multi-bitrate master playlists and nested manifests receive full ad filtering.
     */
    private Response servePurifiedSubPlaylist(PlaylistEntry entry, String traceSessionId,
                                              String effectiveUrl, String originalMime,
                                              InputStream upstreamStream, M3u8ProxyEngine.Result result) throws IOException {
        byte[] rawBytes;
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
            byte[] buf = new byte[8192];
            int total = 0;
            int read;
            while ((read = upstreamStream.read(buf)) != -1) {
                total += read;
                if (total > M3U8.MAX_PURIFY_CHARS) {
                    throw new IOException("sub-playlist exceeds max size");
                }
                out.write(buf, 0, read);
            }
            rawBytes = out.toByteArray();
        } finally {
            try {
                upstreamStream.close();
            } catch (IOException ignored) {
                // Best-effort close after bounded read.
            }
        }
        String rawText = new String(rawBytes, StandardCharsets.UTF_8);
        if (!M3U8.isM3u8Content(rawText)) {
            Response passthrough = NanoHTTPD.newFixedLengthResponse(Response.Status.OK, originalMime,
                    new ByteArrayInputStream(rawBytes), rawBytes.length);
            passthrough.addHeader("X-Proxy-Elapsed", String.valueOf(result.elapsedMs()));
            passthrough.addHeader("Cache-Control", "no-store");
            return passthrough;
        }
        String subBaseUrl = baseUrlOf(effectiveUrl);
        boolean preserve = entry.preserveTimeline() || M3U8.hasSynchronizedTracks(rawText);
        boolean purifyOn = !AppGraph.isInitialized() || AppGraph.get().settings().playback().adPurifyEnabled;
        String effectivePlaylist = rawText;
        if (!preserve && purifyOn) {
            M3U8.PurifyOutcome outcome = M3U8.purifyDetailed(subBaseUrl, rawText, entry.sourceKey());
            PlaybackTrace.event(traceSessionId, "M3U8_SUB_PURIFY_RESULT",
                    "mode=" + outcome.mode + " ads=" + outcome.adCount + " ms=" + outcome.costMs);
            if (outcome.content != null) {
                effectivePlaylist = outcome.content;
            }
        }
        String proxyBase = "http://127.0.0.1:" + RemoteServer.serverPort
                + "/m3u8-proxy/" + traceSessionId + "/";
        String rewritten = M3U8.resolveAndProxyAll(subBaseUrl, effectivePlaylist, upstream -> {
            String id = UUID.randomUUID().toString();
            return entry.registerDynamicTarget(id, upstream) ? (proxyBase + id) : upstream;
        });
        byte[] body = rewritten.getBytes(StandardCharsets.UTF_8);
        Response response = NanoHTTPD.newFixedLengthResponse(Response.Status.OK,
                "application/vnd.apple.mpegurl", new ByteArrayInputStream(body), body.length);
        response.addHeader("X-Proxy-Elapsed", String.valueOf(result.elapsedMs()));
        response.addHeader("Cache-Control", "no-store");
        return response;
    }

    private static String baseUrlOf(String url) {
        if (url == null) return "";
        int q = url.indexOf('?');
        String withoutQuery = q >= 0 ? url.substring(0, q) : url;
        int lastSlash = withoutQuery.lastIndexOf('/');
        return lastSlash >= 0 ? withoutQuery.substring(0, lastSlash + 1) : withoutQuery;
    }

    private Response.IStatus statusForCode(int code) {
        if (code == 429) return HTTP_TOO_MANY_REQUESTS;
        if (code == 503) return HTTP_SERVICE_UNAVAILABLE;
        if (code == 504) return HTTP_GATEWAY_TIMEOUT;
        if (code == 502) return HTTP_BAD_GATEWAY;
        Response.IStatus status = Response.Status.lookup(code);
        return status == null ? HTTP_BAD_GATEWAY : status;
    }

    private void addResultHeader(Response response, M3u8ProxyEngine.Result result, String name) {
        String value = result.header(name);
        if (value != null && value.length() > 0) response.addHeader(name, value);
    }

    private String mimeForUrl(String url) {
        String lower = url.toLowerCase();
        if (lower.contains(".ts")) return "video/mp2t";
        if (lower.contains(".m4s") || lower.contains(".mp4")) return "video/mp4";
        if (lower.contains(".aac")) return "audio/aac";
        if (lower.contains(".vtt")) return "text/vtt";
        return "application/octet-stream";
    }

    private static class SimpleStatus implements Response.IStatus {
        private final int code;
        private final String text;

        SimpleStatus(int code, String text) {
            this.code = code;
            this.text = text;
        }

        @Override public int getRequestStatus() { return code; }
        @Override public String getDescription() { return code + " " + text; }
    }

    /** Thin OkHttp adapter; the shared client/pool/dispatcher remain unchanged. */
    private static final class OkHttpTransport implements M3u8ProxyEngine.Transport {
        @Override public M3u8ProxyEngine.TransportCall newCall(String target, Map<String, String> headers) {
            Request.Builder builder = new Request.Builder().url(target).get();
            for (Map.Entry<String, String> header : headers.entrySet()) {
                builder.header(header.getKey(), header.getValue());
            }
            return new OkHttpCall(OkGoHelper.getM3u8ProxyClient().newCall(builder.build()));
        }
    }

    private static final class OkHttpCall implements M3u8ProxyEngine.TransportCall {
        private final okhttp3.Call call;
        OkHttpCall(okhttp3.Call call) { this.call = call; }
        @Override public M3u8ProxyEngine.TransportResponse execute() throws IOException {
            return new OkHttpResponse(call.execute());
        }
        @Override public void cancel() { call.cancel(); }
    }

    private static final class OkHttpResponse implements M3u8ProxyEngine.TransportResponse {
        private final okhttp3.Response response;
        OkHttpResponse(okhttp3.Response response) { this.response = response; }
        @Override public int code() { return response.code(); }
        @Override public boolean isSuccessful() { return response.isSuccessful(); }
        @Override public M3u8ProxyEngine.TransportBody body() {
            ResponseBody body = response.body();
            return body == null ? null : new OkHttpBody(body);
        }
        @Override public String header(String name) { return response.header(name); }
        @Override public String finalUrl() {
            return response.request() == null ? null : response.request().url().toString();
        }
        @Override public void close() { response.close(); }
    }

    private static final class OkHttpBody implements M3u8ProxyEngine.TransportBody {
        private final ResponseBody body;
        OkHttpBody(ResponseBody body) { this.body = body; }
        @Override public String contentType() {
            return body.contentType() == null ? null : body.contentType().toString();
        }
        @Override public long contentLength() { return body.contentLength(); }
        @Override public InputStream byteStream() { return body.byteStream(); }
    }

    public String getServerAddress() {
        String ipAddress = getLocalIPAddress(mContext);
        return "http://" + ipAddress + ":" + RemoteServer.serverPort + "/";
    }

    public String getLoadAddress() {
        return "http://127.0.0.1:" + RemoteServer.serverPort + "/";
    }

    public static Response createPlainTextResponse(Response.IStatus status, String text) {
        return newFixedLengthResponse(status, NanoHTTPD.MIME_PLAINTEXT, text);
    }

    public static Response createJSONResponse(Response.IStatus status, String text) {
        return newFixedLengthResponse(status, "application/json", text);
    }

    @SuppressLint("DefaultLocale")
    public static String getLocalIPAddress(Context context) {
        WifiManager wifiManager = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
        int ipAddress = wifiManager.getConnectionInfo().getIpAddress();
        if (ipAddress == 0) {
            try {
                Enumeration < NetworkInterface > enumerationNi = NetworkInterface.getNetworkInterfaces();
                while (enumerationNi.hasMoreElements()) {
                    NetworkInterface networkInterface = enumerationNi.nextElement();
                    String interfaceName = networkInterface.getDisplayName();
                    if (ETH_PATTERN.matcher(interfaceName).matches() || interfaceName.equals("wlan0")) {
                        Enumeration < InetAddress > enumIpAddr = networkInterface.getInetAddresses();
                        while (enumIpAddr.hasMoreElements()) {
                            InetAddress inetAddress = enumIpAddr.nextElement();
                            if (!inetAddress.isLoopbackAddress() && inetAddress instanceof Inet4Address) {
                                return inetAddress.getHostAddress();
                            }
                        }
                    }
                }
            } catch (SocketException e) {
                e.printStackTrace();
            }
        } else {
            return String.format("%d.%d.%d.%d", (ipAddress & 0xff), (ipAddress >> 8 & 0xff), (ipAddress >> 16 & 0xff), (ipAddress >> 24 & 0xff));
        }
        return "0.0.0.0";
    }

    String fileTime(long time, String fmt) {
        Calendar calendar = Calendar.getInstance();
        calendar.setTimeInMillis(time);
        Date date = calendar.getTime();
        SimpleDateFormat sdf = new SimpleDateFormat(fmt);
        return sdf.format(date);
    }

    String fileList(String root, String path) {
        File file = new File(root + "/" + path);
        File[] list = file.listFiles();
        JsonObject info = new JsonObject();
        info.addProperty("remote", getServerAddress().replace("http://", "clan://"));
        info.addProperty("del", 0);
        if (path.isEmpty()) {
            info.addProperty("parent", ".");
        } else {
            info.addProperty("parent", file.getParentFile().getAbsolutePath().replace(root + "/", "").replace(root, ""));
        }
        if (list == null || list.length == 0) {
            info.add("files", new JsonArray());
            return info.toString();
        }
        Arrays.sort(list, new Comparator<File>() {
            @Override
            public int compare(File o1, File o2) {
                if (o1.isDirectory() && o2.isFile()) return -1;
                return o1.isFile() && o2.isDirectory() ? 1 : o1.getName().compareTo(o2.getName());
            }
        });
        JsonArray result = new JsonArray();
        for (File f: list) {
            if (f.getName().startsWith(".")) {
                if (f.getName().equals(".tvbox_folder")) {
                    info.addProperty("del", 1);
                }
                continue;
            }
            JsonObject fileObj = new JsonObject();
            fileObj.addProperty("name", f.getName());
            fileObj.addProperty("path", f.getAbsolutePath().replace(root + "/", ""));
            fileObj.addProperty("time", fileTime(f.lastModified(), "yyyy/MM/dd aHH:mm:ss"));
            fileObj.addProperty("dir", f.isDirectory() ? 1 : 0);
            result.add(fileObj);
        }
        info.add("files", result);
        return info.toString();
    }

    void unzip(File zipFilePath, String destDirectory) throws Throwable {
        File destDir = new File(destDirectory);
        if (!destDir.exists()) {
            destDir.mkdirs();
        }
        ZipFile zip = new ZipFile(zipFilePath);
        Enumeration < ZipEntry > iter = (Enumeration < ZipEntry > ) zip.entries();
        while (iter.hasMoreElements()) {
            ZipEntry entry = iter.nextElement();
            InputStream is = zip.getInputStream(entry);
            String filePath = destDirectory + File.separator + entry.getName();
            if (!entry.isDirectory()) {
                extractFile(is, filePath);
            } else {
                File dir = new File(filePath);
                if (!dir.exists()) dir.mkdirs();
                File flag = new File(dir + "/.tvbox_folder");
                if (!flag.exists()) flag.createNewFile();
            }
        }
    }

    void extractFile(InputStream inputStream, String destFilePath) throws Throwable {
        File dst = new File(destFilePath);
        if (dst.exists()) dst.delete();
        BufferedOutputStream bos = new BufferedOutputStream(new FileOutputStream(destFilePath));
        byte[] bytesIn = new byte[2048];
        int len = inputStream.read(bytesIn);
        while (len > 0) {
            bos.write(bytesIn, 0, len);
            len = inputStream.read(bytesIn);
        }
        bos.close();
    }

}
