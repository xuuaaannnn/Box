package com.github.tvbox.osc.player.live;

import android.os.SystemClock;
import android.text.TextUtils;

import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.bean.Epginfo;
import com.github.tvbox.osc.bean.LiveChannelGroup;
import com.github.tvbox.osc.bean.LiveChannelItem;
import com.github.tvbox.osc.core.live.LiveChannelNavigator;
import com.github.tvbox.osc.util.SourceHealthManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Coordinates Live TV stream headers (cached once per ApiConfig snapshot), channel/source
 * navigation via {@link LiveChannelNavigator}, timeshift URL assembly, and live stream
 * health telemetry via {@link SourceHealthManager}.
 */
public final class LiveStreamCoordinator {
    private static final String DEFAULT_USER_AGENT = "Lavf/59.27.100";

    private static final class HeaderRule {
        final List<String> flags;
        final HashMap<String, String> headers;

        HeaderRule(List<String> flags, HashMap<String, String> headers) {
            this.flags = flags;
            this.headers = headers;
        }
    }

    private String cachedHeaderRulesRaw = null;
    private List<HeaderRule> cachedHeaderRules = new ArrayList<>();
    private long streamStartedAtMs = 0L;
    private boolean currentStreamReportedSuccess = false;
    private int consecutiveSourceTimeouts = 0;

    public HashMap<String, String> resolvePlayHeaders(String url) {
        HashMap<String, String> header = new HashMap<>();
        if (TextUtils.isEmpty(url)) {
            header.put("User-Agent", DEFAULT_USER_AGENT);
            return header;
        }
        ensureHeaderRulesLoaded();
        for (HeaderRule rule : cachedHeaderRules) {
            for (String flag : rule.flags) {
                if (!flag.isEmpty() && url.contains(flag)) {
                    header.putAll(rule.headers);
                    return header;
                }
            }
        }
        header.put("User-Agent", DEFAULT_USER_AGENT);
        return header;
    }

    public void onStreamLaunch() {
        streamStartedAtMs = SystemClock.elapsedRealtime();
        currentStreamReportedSuccess = false;
    }

    public void onStreamPlaying(String channelName, int videoHeight) {
        consecutiveSourceTimeouts = 0;
        if (!currentStreamReportedSuccess && !TextUtils.isEmpty(channelName)) {
            currentStreamReportedSuccess = true;
            double startupSec = streamStartedAtMs <= 0L
                    ? 0.5d
                    : Math.max(0.05d, (SystemClock.elapsedRealtime() - streamStartedAtMs) / 1000.0d);
            SourceHealthManager.recordSuccess("live:" + channelName, channelName, startupSec, videoHeight);
        }
    }

    /**
     * Records a live stream source failure/timeout and returns true if all sources on the
     * current channel have been exhausted and failover should advance to the next channel.
     */
    public boolean onSourceTimeout(LiveChannelItem item) {
        if (item == null) return true;
        if (!TextUtils.isEmpty(item.getChannelName())) {
            SourceHealthManager.recordFailure("live:" + item.getChannelName(), item.getChannelName());
        }
        consecutiveSourceTimeouts++;
        if (LiveChannelNavigator.shouldAdvanceChannelAfterSourceTimeout(
                consecutiveSourceTimeouts, item.getSourceNum())) {
            consecutiveSourceTimeouts = 0;
            return true;
        }
        return false;
    }

    public void resetSourceTimeoutCount() {
        consecutiveSourceTimeouts = 0;
    }

    public static List<LiveChannelNavigator.GroupDescriptor> buildGroupDescriptors(
            List<LiveChannelGroup> groups, PasswordCheck passwordCheck) {
        List<LiveChannelNavigator.GroupDescriptor> result = new ArrayList<>(groups.size());
        for (int i = 0; i < groups.size(); i++) {
            LiveChannelGroup group = groups.get(i);
            boolean locked = passwordCheck != null && passwordCheck.isLocked(i);
            int count = (group == null || group.getLiveChannels() == null || locked)
                    ? 0
                    : group.getLiveChannels().size();
            result.add(new LiveChannelNavigator.GroupDescriptor(count, locked));
        }
        return result;
    }

    public interface PasswordCheck {
        boolean isLocked(int groupIndex);
    }

    public static String buildTimeshiftUrl(String baseUrl, Date date, Epginfo program) {
        SimpleDateFormat dateFormat = new SimpleDateFormat("yyyyMMdd", Locale.US);
        dateFormat.setTimeZone(TimeZone.getTimeZone("GMT+8:00"));
        String targetDate = dateFormat.format(date);
        String start = targetDate + program.originStart.replace(":", "") + "30";
        String end = targetDate + program.originEnd.replace(":", "") + "30";
        return baseUrl + "?playseek=" + start + "-" + end;
    }

    public static boolean supportsTimeshift(String url) {
        return url != null && url.contains("PLTV/8888");
    }

    public static String formatSourceBadge(LiveChannelItem item) {
        if (item == null || item.getSourceNum() <= 0) {
            return "1/1";
        }
        return "线路 " + (item.getSourceIndex() + 1) + "/" + item.getSourceNum();
    }

    private void ensureHeaderRulesLoaded() {
        String raw = ApiConfig.get().getLivePlayHeaders() == null
                ? ""
                : ApiConfig.get().getLivePlayHeaders().toString();
        if (raw.equals(cachedHeaderRulesRaw)) return;
        cachedHeaderRulesRaw = raw;
        List<HeaderRule> parsed = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.getJSONObject(i);
                JSONArray flagsArr = obj.getJSONArray("flag");
                JSONObject headerData = obj.getJSONObject("header");
                List<String> flags = new ArrayList<>(flagsArr.length());
                for (int j = 0; j < flagsArr.length(); j++) {
                    flags.add(flagsArr.getString(j));
                }
                HashMap<String, String> headers = new HashMap<>();
                Iterator<String> keys = headerData.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    headers.put(k, headerData.getString(k));
                }
                parsed.add(new HeaderRule(flags, headers));
            }
        } catch (Exception ignored) {
            // Malformed live header config falls back cleanly to default UA.
        }
        cachedHeaderRules = parsed;
    }
}
