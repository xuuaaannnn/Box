package com.github.tvbox.osc.player.live;

import android.os.SystemClock;
import android.text.TextUtils;

import com.github.tvbox.osc.bean.Epginfo;
import com.github.tvbox.osc.core.live.EpgMemoryCache;
import com.github.tvbox.osc.util.EpgUtil;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.StringCallback;
import com.lzy.okgo.model.Response;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Bounded EPG loader & cache for LivePlayActivity.
 * Replaces unbounded static Hashtable storage, fixes OkGo error handling, cancels stale EPG
 * requests cleanly, and centralizes EPG program lookup and URL formatting.
 */
public final class LiveEpgRepository {
    public static final String DEFAULT_EPG_URL = "https://epg.112114.xyz/";
    private static final String OKGO_TAG = "live-epg";

    public interface Callback {
        void onEpgLoaded(String channelName, Date date, String dateLabel, ArrayList<Epginfo> programs, String logoUrl);
    }

    public static final class ProgramWindow {
        public final Epginfo current;
        public final Epginfo next;
        public final int currentIndex;

        ProgramWindow(Epginfo current, Epginfo next, int currentIndex) {
            this.current = current;
            this.next = next;
            this.currentIndex = currentIndex;
        }
    }

    private static final EpgMemoryCache<ArrayList<Epginfo>> SHARED_CACHE = new EpgMemoryCache<>();

    private final String epgBaseUrl;

    public LiveEpgRepository(String configuredEpgUrl) {
        this.epgBaseUrl = TextUtils.isEmpty(configuredEpgUrl) || configuredEpgUrl.trim().isEmpty()
                ? DEFAULT_EPG_URL
                : configuredEpgUrl.trim();
    }

    public String logoUrlForChannel(String channelName) {
        String[] epgInfo = EpgUtil.getEpgInfo(channelName);
        return epgInfo == null ? null : epgInfo[0];
    }

    public ArrayList<Epginfo> getCached(String channelName, String dateLabel) {
        if (channelName == null || dateLabel == null) return null;
        return SHARED_CACHE.get(cacheKey(channelName, dateLabel), SystemClock.elapsedRealtime());
    }

    public void fetchEpg(final String channelName, final Date date, final String dateLabel, final Callback callback) {
        if (TextUtils.isEmpty(channelName) || date == null || callback == null) return;
        String[] epgInfo = EpgUtil.getEpgInfo(channelName);
        final String logoUrl = epgInfo == null ? null : epgInfo[0];
        String epgTagName = (epgInfo != null && epgInfo.length > 1 && !TextUtils.isEmpty(epgInfo[1]))
                ? epgInfo[1]
                : channelName;

        ArrayList<Epginfo> cached = getCached(channelName, dateLabel);
        if (cached != null) {
            callback.onEpgLoaded(channelName, date, dateLabel, cached, logoUrl);
            return;
        }

        SimpleDateFormat dateFmt = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        dateFmt.setTimeZone(TimeZone.getTimeZone("GMT+8:00"));
        String encodedTag = encodeUtf8(epgTagName);
        String formattedDate = dateFmt.format(date);
        String epgUrl;
        if (epgBaseUrl.contains("{name}") && epgBaseUrl.contains("{date}")) {
            epgUrl = epgBaseUrl.replace("{name}", encodedTag).replace("{date}", formattedDate);
        } else {
            epgUrl = epgBaseUrl + "?ch=" + encodedTag + "&date=" + formattedDate;
        }

        OkGo.getInstance().cancelTag(OKGO_TAG);
        OkGo.<String>get(epgUrl)
                .tag(OKGO_TAG)
                .execute(new StringCallback() {
                    @Override
                    public void onSuccess(Response<String> response) {
                        String body = response == null ? null : response.body();
                        ArrayList<Epginfo> programs = parsePrograms(body, date);
                        if (!programs.isEmpty() && dateLabel != null) {
                            SHARED_CACHE.put(cacheKey(channelName, dateLabel), programs, SystemClock.elapsedRealtime());
                        }
                        callback.onEpgLoaded(channelName, date, dateLabel, programs, logoUrl);
                    }

                    @Override
                    public void onError(Response<String> response) {
                        super.onError(response);
                        callback.onEpgLoaded(channelName, date, dateLabel, new ArrayList<>(), logoUrl);
                    }
                });
    }

    public void cancelPending() {
        OkGo.getInstance().cancelTag(OKGO_TAG);
    }

    public static ProgramWindow findActiveProgram(List<Epginfo> programs, Date now) {
        if (programs == null || programs.isEmpty() || now == null) {
            return new ProgramWindow(null, null, -1);
        }
        for (int i = programs.size() - 1; i >= 0; i--) {
            Epginfo item = programs.get(i);
            if (item == null || item.startdateTime == null || item.enddateTime == null) continue;
            if (!now.before(item.startdateTime) && !now.after(item.enddateTime)) {
                Epginfo next = (i + 1 < programs.size()) ? programs.get(i + 1) : null;
                return new ProgramWindow(item, next, i);
            }
        }
        return new ProgramWindow(null, null, -1);
    }

    public static String formatIsoDate(Date date) {
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        return fmt.format(date);
    }

    private static ArrayList<Epginfo> parsePrograms(String body, Date date) {
        ArrayList<Epginfo> result = new ArrayList<>();
        if (TextUtils.isEmpty(body) || !body.contains("epg_data")) {
            return result;
        }
        try {
            JSONArray arr = new JSONObject(body).optJSONArray("epg_data");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject obj = arr.getJSONObject(i);
                    result.add(new Epginfo(date, obj.optString("title"), date,
                            obj.optString("start"), obj.optString("end"), i));
                }
            }
        } catch (JSONException ignored) {
            // Malformed EPG payload degrades cleanly to empty schedule.
        }
        return result;
    }

    private static String cacheKey(String channelName, String dateLabel) {
        return channelName + "_" + dateLabel;
    }

    private static String encodeUtf8(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (Exception e) {
            return value;
        }
    }
}
