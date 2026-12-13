package com.github.tvbox.osc.util;

import static com.github.tvbox.osc.util.RegexUtils.getPattern;

import com.github.tvbox.osc.core.playback.M3u8AdRuleSet;
import com.github.tvbox.osc.core.playback.M3u8EvidenceFilter;

import java.io.UnsupportedEncodingException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;


/**
 * @author asdfgh、FongMi
 * 参考 FongMi/TV 的代码
 * https://github.com/FongMi/TV
 *
 * 净化输出契约：
 *  - {@link #purify}/{@link #purifyDetailed} 返回 null（或 outcome.content == null）一律表示
 *    “透传原始内容”，涵盖：非 m3u8 / 无广告 / 规则未命中 / 超大跳过 / 输入异常 / 净化结果不合法；
 *  - 非 null 输出保证：#EXTM3U 头完整、EXTINF 与分片行一一对应、无孤立 #EXT-X-KEY、
 *    无相邻重复/悬空的 #EXT-X-DISCONTINUITY、ENDLIST 之后无分片。
 *
 * 统计过滤只作用于 DISCONTINUITY 块中的少数派分片，并保留超过 timesNoAd 的桶。
 * 对没有结构标记的多 CDN/多前缀正片宁可透传，也不以 0.8 投票结果单独删除内容。
 */
public class M3U8 {
    private static final String TAG_DISCONTINUITY = "#EXT-X-DISCONTINUITY";
    private static final String TAG_MEDIA_DURATION = "#EXTINF";
    private static final String TAG_ENDLIST = "#EXT-X-ENDLIST";
    private static final String TAG_KEY = "#EXT-X-KEY";
    private static final String TAG_BYTERANGE = "#EXT-X-BYTERANGE";
    private static final String TAG_PROGRAM_DATE_TIME = "#EXT-X-PROGRAM-DATE-TIME";

    /* 中间 tombstone 只存在于净化管线内；最终压实前全部删除，泄露即校验失败。 */
    private static final String REMOVED_SEGMENT = "\u0001M3U8_REMOVED_SEGMENT";
    private static final String REMOVED_DISCONTINUITY = "\u0001M3U8_REMOVED_DISCONTINUITY";
    private static final String REMOVED_TAG = "\u0001M3U8_REMOVED_TAG";

    private static final Pattern REGEX_X_DISCONTINUITY = Pattern.compile("#EXT-X-DISCONTINUITY[\\s\\S]*?(?=#EXT-X-DISCONTINUITY|$)");
    /* 只捕获合法十进制 EXTINF；多点/NaN 等垃圾不会进入 BigDecimal。 */
    private static final Pattern REGEX_MEDIA_DURATION = Pattern.compile(TAG_MEDIA_DURATION + ":((?:\\d+(?:\\.\\d*)?|\\.\\d+))(?=[,\\r\\n])");
    private static final Pattern REGEX_URI = Pattern.compile("URI=\"(.+?)\"");

    /** 播放列表字符数超过该值时跳过净化（低端机内存保护），仍走 127.0.0.1 代理透传。 */
    public static final int MAX_PURIFY_CHARS = 2 * 1024 * 1024;
    private static final int TIMES_NO_AD = 15;
    private static final double MAJORITY_THRESHOLD = 0.8d;

    /** 净化结果的显式类型。content == null 时调用方必须使用原始播放列表。 */
    public static final class PurifyOutcome {
        public final String content;
        public final String mode;   // prefix | domain | regex | none | invalid | skip-size
        public final int adCount;
        public final long costMs;
        public final String error;  // 仅异常简单类名；不记录 URL/正文，避免泄漏签名参数

        private PurifyOutcome(String content, String mode, int adCount, long costMs, String error) {
            this.content = content;
            this.mode = mode;
            this.adCount = adCount;
            this.costMs = costMs;
            this.error = error;
        }

        private static PurifyOutcome of(String content, String mode, int adCount, long start) {
            return new PurifyOutcome(content, mode, adCount, System.currentTimeMillis() - start, "");
        }

        /** 超大播放列表跳过净化。 */
        public static PurifyOutcome skipped(int chars) {
            return new PurifyOutcome(null, "skip-size", 0, 0L, "chars=" + chars);
        }
    }

    private static final class FilterResult {
        final String content;
        final String mode;
        final int adCount;

        FilterResult(String content, String mode, int adCount) {
            this.content = content;
            this.mode = mode;
            this.adCount = adCount;
        }
    }

    public static boolean isAd(String regex) {
        return regex != null && (regex.contains(TAG_DISCONTINUITY) || regex.contains(TAG_MEDIA_DURATION)
                || regex.contains(TAG_ENDLIST) || regex.contains(TAG_KEY) || M3U8.isDouble(regex));
    }

    public static String purify(String tsUrlPre, String m3u8content) {
        return purifyDetailed(tsUrlPre, m3u8content, null).content;
    }

    public static String purify(String tsUrlPre, String m3u8content, String sourceKey) {
        return purifyDetailed(tsUrlPre, m3u8content, sourceKey).content;
    }

    /**
     * 所有外部正文与配置正则都在此边界 containment：任何解析/正则异常都变成显式 invalid
     * 透传结果，绝不让 OkGo 回调线程因 SIOOBE/NFE/PSE 等异常静默中断起播。
     */
    public static PurifyOutcome purifyDetailed(String tsUrlPre, String m3u8content) {
        return purifyDetailed(tsUrlPre, m3u8content, null);
    }

    /**
     * Source-aware 净化管线：
     *  1. 高精度显式证据（cue / marker / source adPaths / discontinuity 时长指纹）
     *  2. 少数派前缀/域名投票（保留既有 prefix / domain 契约）
     *  3. 用户外部配置规则（VideoParseRuler regex / duration）
     *  4. 异目录短块时长占比兜底（foreign，主目录 >= 80% 时剥离 <= 60s 异目录块）
     */
    public static PurifyOutcome purifyDetailed(String tsUrlPre, String m3u8content, String sourceKey) {
        long start = System.currentTimeMillis();
        if (m3u8content == null || m3u8content.length() == 0) return PurifyOutcome.of(null, "none", 0, start);
        if (m3u8content.length() > MAX_PURIFY_CHARS) return PurifyOutcome.skipped(m3u8content.length());
        String trimmedContent = stripBomAndLeadingWhitespace(m3u8content);
        if (!trimmedContent.startsWith("#EXTM3U")) return PurifyOutcome.of(null, "none", 0, start);
        try {
            boolean uniformCrlf = isUniformCrlf(trimmedContent);
            String lineSplit = uniformCrlf ? "\r\n" : "\n";
            String normalized = normalizeLineEndings(trimmedContent);
            // 仅在确有删除时交付绝对化结果；无广告仍由上面的 null 契约逐字节透传原文。
            String resolved = resolveAll(tsUrlPre, normalized);

            M3u8EvidenceFilter.FilterOutcome explicit = M3u8EvidenceFilter.filterExplicit(
                    resolved, tsUrlPre, sourceKey, M3u8AdRuleSet.getActive());
            if (explicit.content != null && explicit.removedSegments > 0) {
                String finalized = finalizePurified(explicit.content, lineSplit);
                if (finalized != null) {
                    return PurifyOutcome.of(finalized, explicit.mode, explicit.removedSegments, start);
                }
            }

            FilterResult result = removeMinorityUrl(resolved);
            if (result == null) result = get(tsUrlPre, resolved);
            if (result == null) {
                M3u8EvidenceFilter.FilterOutcome foreign = M3u8EvidenceFilter.filterForeign(
                        resolved, tsUrlPre, sourceKey, M3u8AdRuleSet.getActive());
                if (foreign.content != null && foreign.removedSegments > 0) {
                    String finalized = finalizePurified(foreign.content, lineSplit);
                    if (finalized != null) {
                        return PurifyOutcome.of(finalized, foreign.mode, foreign.removedSegments, start);
                    }
                }
                return PurifyOutcome.of(null, "none", 0, start);
            }
            String finalized = finalizePurified(result.content, lineSplit);
            if (finalized == null) return PurifyOutcome.of(null, "invalid", result.adCount, start);
            if (result.adCount == 0) return PurifyOutcome.of(null, "none", 0, start);
            return PurifyOutcome.of(finalized, result.mode, result.adCount, start);
        } catch (Throwable error) {
            // 有意捕获配置 PatternSyntaxException、脏输入及运行时边界异常；显式 outcome 非静默 catch。
            return new PurifyOutcome(null, "invalid", 0, System.currentTimeMillis() - start,
                    error.getClass().getSimpleName());
        }
    }

    /** Extracts the first non-m3u8 HTTP(S) media segment URL from a resolved playlist (for warm prefetch). */
    public static String firstMediaSegmentUrl(String resolvedContent) {
        if (resolvedContent == null || resolvedContent.length() == 0) return null;
        String[] lines = normalizeLineEndings(resolvedContent).split("\\n", -1);
        for (String raw : lines) {
            String line = raw.trim();
            if (line.length() == 0 || line.startsWith("#")) continue;
            if (isProxyableMedia(line)) return line;
        }
        return null;
    }

    /**
     * 少数派前缀/域名过滤。所有计数与删除数均为调用局部状态，避免并发播放会话串话。
     */
    private static FilterResult removeMinorityUrl(String resolvedContent) {
        String[] lines = resolvedContent.split("\\n", -1);
        LinkedHashMap<String, Integer> buckets = new LinkedHashMap<>();
        for (String line : lines) {
            String prefix = prefixBucket(line);
            if (prefix != null) increment(buckets, prefix);
        }
        if (buckets.size() <= 1) return null;

        boolean domainFiltering = false;
        if (maxPercent(buckets) < MAJORITY_THRESHOLD) {
            buckets = new LinkedHashMap<>();
            for (String line : lines) {
                if (!isSegmentLine(line)) continue;
                String domain = domainBucket(line);
                // 已在入口 resolveAll；仍存在相对/data 分片时无法安全做域名投票。
                if (domain == null) return null;
                increment(buckets, domain);
            }
            if (buckets.size() <= 1 || maxPercent(buckets) < MAJORITY_THRESHOLD) return null;
            domainFiltering = true;
        }

        // prefix/domain 两分支使用相同的次数护栏：无法区分广告与长期次要 CDN 时整体透传。
        if (allBucketsExceedThreshold(buckets)) return null;
        String dominant = dominantBucket(buckets);
        if (dominant.length() == 0) return null;

        boolean[] candidates = new boolean[lines.length];
        for (int i = 0; i < lines.length; i++) {
            candidates[i] = isSegmentLine(lines[i])
                    && isMinorityCandidate(lines[i], buckets, dominant, domainFiltering);
        }
        // opening[i] 等价于旧实现从 i 向前回扫：候选 run 不回跨非候选分片或 ENDLIST。
        boolean[] opening = new boolean[lines.length];
        boolean discontinuityInRun = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.equals(TAG_DISCONTINUITY)) {
                discontinuityInRun = true;
            } else if (line.equals(TAG_ENDLIST)) {
                discontinuityInRun = false;
            } else if (isSegmentLine(line)) {
                if (candidates[i]) opening[i] = discontinuityInRun;
                else discontinuityInRun = false;
            }
        }
        int adCount = markCandidateSegmentsRemoved(lines, candidates, opening);
        if (adCount == 0) return null;
        return new FilterResult(joinLines(lines, "\n"), domainFiltering ? "domain" : "prefix", adCount);
    }

    private static void increment(Map<String, Integer> buckets, String bucket) {
        Integer count = buckets.get(bucket);
        buckets.put(bucket, count == null ? 1 : count + 1);
    }

    private static double maxPercent(Map<String, Integer> buckets) {
        int maxTimes = 0;
        int totalTimes = 0;
        for (Integer count : buckets.values()) {
            maxTimes = Math.max(maxTimes, count);
            totalTimes += count;
        }
        return totalTimes == 0 ? 0.0d : maxTimes * 1.0d / totalTimes;
    }

    private static boolean allBucketsExceedThreshold(Map<String, Integer> buckets) {
        for (Integer count : buckets.values()) {
            if (count <= TIMES_NO_AD) return false;
        }
        return true;
    }

    private static String dominantBucket(Map<String, Integer> buckets) {
        int maxTimes = 0;
        String dominant = "";
        for (Map.Entry<String, Integer> entry : buckets.entrySet()) {
            if (entry.getValue() > maxTimes) {
                dominant = entry.getKey();
                maxTimes = entry.getValue();
            }
        }
        return dominant;
    }

    private static String prefixBucket(String line) {
        if (!isSegmentLine(line)) return null;
        int lastDot = line.lastIndexOf('.');
        if (lastDot <= 4) return null;
        int end = lastDot - 4;
        return end <= 0 ? null : line.substring(0, end);
    }

    private static String domainBucket(String line) {
        if (!isSegmentLine(line)) return null;
        int scheme = line.indexOf("://");
        if (scheme <= 0 || !(line.startsWith("http://") || line.startsWith("https://"))) return null;
        int path = line.indexOf('/', scheme + 3);
        return path < 0 ? line : line.substring(0, path);
    }

    private static boolean isMinorityCandidate(String line, Map<String, Integer> buckets,
                                                String dominant, boolean domainFiltering) {
        String bucket = domainFiltering ? domainBucket(line) : prefixBucket(line);
        if (bucket == null || bucket.equals(dominant)) return false;
        Integer count = buckets.get(bucket);
        return count != null && count <= TIMES_NO_AD;
    }

    /**
     * Replays legacy removal in encounter order without rescanning tombstones/empty metadata.
     * Each deleted or skippable line is linked once; every candidate examines at most one live boundary.
     */
    private static int markCandidateSegmentsRemoved(String[] lines, boolean[] candidates, boolean[] opening) {
        int[] previousLive = new int[lines.length];
        for (int i = 0; i < lines.length; i++) previousLive[i] = i;
        int adCount = 0;
        for (int index = 0; index < lines.length; index++) {
            if (!candidates[index] || !opening[index]) continue;
            adCount++;
            removeLine(lines, previousLive, index, REMOVED_SEGMENT);
            int cursor = previousLive(previousLive, index - 1);
            while (cursor >= 0) {
                String line = lines[cursor];
                if (line.startsWith(TAG_MEDIA_DURATION)) {
                    removeLine(lines, previousLive, cursor, REMOVED_SEGMENT);
                    break;
                }
                if (line.startsWith(TAG_BYTERANGE) || line.startsWith(TAG_PROGRAM_DATE_TIME)) {
                    removeLine(lines, previousLive, cursor, REMOVED_SEGMENT);
                    cursor = previousLive(previousLive, cursor - 1);
                    continue;
                }
                if (line.length() == 0 || isRemoved(line)) {
                    skipLine(previousLive, cursor);
                    cursor = previousLive(previousLive, cursor - 1);
                    continue;
                }
                if (line.startsWith("#")) {
                    // Shared KEY/MAP/DISCONTINUITY are live boundaries, not owned metadata.
                    if (line.startsWith(TAG_KEY) || line.equals(TAG_DISCONTINUITY) || line.startsWith("#EXT-X-MAP")) break;
                    removeLine(lines, previousLive, cursor, REMOVED_TAG);
                    cursor = previousLive(previousLive, cursor - 1);
                    continue;
                }
                break;
            }
        }
        return adCount;
    }

    private static void removeLine(String[] lines, int[] previousLive, int index, String marker) {
        lines[index] = marker;
        previousLive[index] = previousLive(previousLive, index - 1);
    }

    private static void skipLine(int[] previousLive, int index) {
        previousLive[index] = previousLive(previousLive, index - 1);
    }

    /** Iterative find with path compression; no recursive stack on a 2 MiB playlist. */
    private static int previousLive(int[] previousLive, int index) {
        if (index < 0) return -1;
        int root = index;
        while (root >= 0 && previousLive[root] != root) root = previousLive[root];
        int current = index;
        while (current >= 0 && previousLive[current] != current) {
            int next = previousLive[current];
            previousLive[current] = root;
            current = next;
        }
        return root;
    }

    private static FilterResult get(String tsUrlPre, String resolvedContent) {
        List<String> ads = getRegex(tsUrlPre);
        if (ads.isEmpty()) return null;
        String content = resolvedContent;
        int adCount = 0;
        boolean scanDurations = false;
        for (String ad : ads) {
            if (ad == null) continue;
            if (ad.contains(TAG_DISCONTINUITY) || ad.contains(TAG_MEDIA_DURATION)) {
                FilterResult removed = scanAd(content, ad);
                content = removed.content;
                adCount += removed.adCount;
            } else if (isDouble(ad)) {
                scanDurations = true;
            }
        }
        if (scanDurations) {
            FilterResult removed = scan(content, ads);
            content = removed.content;
            adCount += removed.adCount;
        }
        // 即使命中块没有分片（如配置误写 #EXTINF），也要进入结构校验并安全回退，不能静默丢弃变更。
        return content.equals(resolvedContent) ? null : new FilterResult(content, "regex", adCount);
    }

    private static List<String> getRegex(String tsUrlPre) {
        List<String> result = new ArrayList<>();
        if (tsUrlPre == null) return result;
        Map<String, ArrayList<String>> hostsRegex = VideoParseRuler.getHostsRegex();
        if (hostsRegex == null) return result;
        for (Map.Entry<String, ArrayList<String>> entry : hostsRegex.entrySet()) {
            String host = entry.getKey();
            if (host == null || !tsUrlPre.contains(host) || entry.getValue() == null) continue;
            result.addAll(new ArrayList<>(entry.getValue()));
            break;
        }
        return result;
    }

    /** 配置 DISCONTINUITY/EXTINF 正则块删除；appendReplacement 避免逐块全文 replace 的平方复杂度。 */
    private static FilterResult scanAd(String content, String tagAd) {
        Matcher matcher = getPattern(tagAd).matcher(content);
        StringBuffer output = new StringBuffer(content.length());
        int adCount = 0;
        while (matcher.find()) {
            String group = matcher.group();
            adCount += countSegments(group);
            matcher.appendReplacement(output, Matcher.quoteReplacement(removalBlock(group)));
        }
        matcher.appendTail(output);
        return new FilterResult(output.toString(), "regex", adCount);
    }

    /** 数值规则按 BigDecimal 精确值比较首片/末片/总时长，杜绝 "2.0" 前缀误配 "20.0"。 */
    private static FilterResult scan(String content, List<String> ads) {
        Matcher matcher = REGEX_X_DISCONTINUITY.matcher(content);
        StringBuffer output = new StringBuffer(content.length());
        int adCount = 0;
        while (matcher.find()) {
            String group = matcher.group();
            Matcher durations = REGEX_MEDIA_DURATION.matcher(group);
            BigDecimal first = null;
            BigDecimal last = null;
            BigDecimal total = BigDecimal.ZERO;
            while (durations.find()) {
                BigDecimal value = new BigDecimal(durations.group(1));
                if (first == null) first = value;
                last = value;
                total = total.add(value);
            }
            if (first != null && matchesDurationRule(first, last, total, ads)) {
                adCount += countSegments(group);
                matcher.appendReplacement(output, Matcher.quoteReplacement(removalBlock(group)));
            }
        }
        matcher.appendTail(output);
        return new FilterResult(output.toString(), "regex", adCount);
    }

    private static boolean matchesDurationRule(BigDecimal first, BigDecimal last, BigDecimal total, List<String> ads) {
        for (String configured : ads) {
            if (configured == null) continue;
            boolean matchLast = configured.startsWith("-");
            String value = matchLast ? configured.substring(1) : configured;
            if (!isDouble(value)) continue;
            try {
                BigDecimal rule = new BigDecimal(value);
                if (matchLast ? last.compareTo(rule) == 0
                        : first.compareTo(rule) == 0 || total.compareTo(rule) == 0) return true;
            } catch (NumberFormatException ignored) {
                // isDouble 与 BigDecimal 对特殊浮点文本接受范围不同；该条规则安全跳过。
            }
        }
        return false;
    }

    /** 将被删文本换成等行数 tombstone，保留后续 KEY/DISCONTINUITY 的删除感知能力。 */
    private static String removalBlock(String group) {
        String[] lines = normalizeLineEndings(group).split("\\n", -1);
        StringBuilder result = new StringBuilder(group.length() + lines.length * 8);
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) result.append('\n');
            String line = lines[i];
            if (line.length() == 0 || line.equals(TAG_ENDLIST)) {
                result.append(line);
            } else if (line.equals(TAG_DISCONTINUITY)) {
                result.append(REMOVED_DISCONTINUITY);
            } else {
                result.append(line.startsWith("#") && !line.startsWith(TAG_MEDIA_DURATION)
                        && !line.startsWith(TAG_BYTERANGE) && !line.startsWith(TAG_PROGRAM_DATE_TIME)
                        ? REMOVED_TAG : REMOVED_SEGMENT);
            }
        }
        return result.toString();
    }

    private static int countSegments(String content) {
        int count = 0;
        for (String line : normalizeLineEndings(content).split("\\n", -1)) {
            if (isSegmentLine(line)) count++;
        }
        return count;
    }

    /** KEY/DISCONTINUITY 均在压实前处理，tombstone 明确区分“原本相邻”与“删除后相邻”。 */
    private static String finalizePurified(String content, String outputLineSplit) {
        if (content == null || content.length() == 0) return null;
        String[] raw = normalizeLineEndings(content).split("\\n", -1);
        removeOrphanKeyTags(raw);
        removeOrphanDiscontinuityTags(raw);
        removeSupersededKeyTags(raw);

        List<String> lines = new ArrayList<>(raw.length);
        for (String line : raw) {
            if (line.length() != 0 && !isRemoved(line)) lines.add(line);
        }
        return isValidMediaPlaylist(lines) ? joinLines(lines.toArray(new String[0]), outputLineSplit) : null;
    }

    /**
     * 若 KEY 后第一个内容块已被删除，则该 KEY 是广告遗留并清除；若先遇到
     * DISCONTINUITY/存活分片则保留。V1 的 pre-roll 主 KEY→DISC→ads 因先遇 DISC 保留，
     * 广告 KEY→被删 EXTINF 因删除感知而清除；无尾部 DISC 的广告 KEY 同样可清除。
     */
    private static void removeOrphanKeyTags(String[] lines) {
        // Exact legacy skip/break semantics: empty/RM_TAG/comments/MAP/BYTERANGE/PDT
        // are skipped; RM_SEG orphans; DISC/RM_DISC/INF/segment/KEY/ENDLIST preserve.
        boolean[] orphanAfter = new boolean[lines.length];
        boolean removedSegmentBeforeBreak = false;
        for (int i = lines.length - 1; i >= 0; i--) {
            orphanAfter[i] = removedSegmentBeforeBreak;
            String line = lines[i];
            if (line.length() == 0 || line.equals(REMOVED_TAG)) continue;
            if (line.equals(REMOVED_SEGMENT)) {
                removedSegmentBeforeBreak = true;
            } else if (line.equals(REMOVED_DISCONTINUITY) || line.equals(TAG_DISCONTINUITY)
                    || line.startsWith(TAG_MEDIA_DURATION) || isSegmentLine(line)
                    || line.startsWith(TAG_KEY) || line.equals(TAG_ENDLIST)) {
                removedSegmentBeforeBreak = false;
            }
        }
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].startsWith(TAG_KEY) && !isRemoved(lines[i]) && orphanAfter[i]) {
                lines[i] = REMOVED_TAG;
            }
        }
    }

    /** 删除广告块后，若下一 KEY 前已无任何存活分片，前一个 KEY 已被后者取代。 */
    private static void removeSupersededKeyTags(String[] lines) {
        // Empty/removed/DISC and non-decisive metadata are skipped. KEY/ENDLIST supersede;
        // INF/segment terminate the search and preserve the earlier key.
        boolean[] supersededAfter = new boolean[lines.length];
        boolean keyOrEndBeforeSegment = false;
        for (int i = lines.length - 1; i >= 0; i--) {
            supersededAfter[i] = keyOrEndBeforeSegment;
            String line = lines[i];
            if (line.length() == 0 || isRemoved(line) || line.equals(TAG_DISCONTINUITY)) continue;
            if (line.startsWith(TAG_KEY) || line.equals(TAG_ENDLIST)) {
                keyOrEndBeforeSegment = true;
            } else if (line.startsWith(TAG_MEDIA_DURATION) || isSegmentLine(line)) {
                keyOrEndBeforeSegment = false;
            }
        }
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].startsWith(TAG_KEY) && !isRemoved(lines[i]) && supersededAfter[i]) {
                lines[i] = REMOVED_TAG;
            }
        }
    }

    private static void removeOrphanDiscontinuityTags(String[] lines) {
        // 反向维护 nextMeaningful，保留旧实现删除后相邻 DISCONTINUITY 的级联语义。
        String next = null;
        for (int i = lines.length - 1; i >= 0; i--) {
            if (lines[i].equals(TAG_DISCONTINUITY)
                    && (next == null || next.equals(TAG_DISCONTINUITY) || next.equals(TAG_ENDLIST))) {
                lines[i] = REMOVED_DISCONTINUITY;
            }
            if (lines[i].length() != 0 && !isRemoved(lines[i])) next = lines[i];
        }
        boolean segmentBefore = false;
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].equals(TAG_DISCONTINUITY) && !segmentBefore) lines[i] = REMOVED_DISCONTINUITY;
            if (isSegmentLine(lines[i])) segmentBefore = true;
        }
    }

    /** 独立结构门：固定元数据预计算后为 O(N)，不在 DISCONTINUITY 循环内复制/回扫。 */
    private static boolean isValidMediaPlaylist(List<String> lines) {
        if (lines.isEmpty() || !lines.get(0).startsWith("#EXTM3U")) return false;
        int size = lines.size();
        boolean[] segmentBefore = new boolean[size];
        boolean[] segmentAfter = new boolean[size];
        int[] nextSegment = new int[size];
        int[] nextKeyOrEndlist = new int[size];
        int segments = 0;
        boolean pendingExtinf = false;
        boolean endlistSeen = false;
        boolean seenSegment = false;
        for (int i = 0; i < size; i++) {
            String line = lines.get(i);
            segmentBefore[i] = seenSegment;
            if (line.length() == 0 || isRemoved(line)) return false;
            if (line.equals(TAG_ENDLIST)) {
                if (pendingExtinf) return false;
                endlistSeen = true;
            } else if (line.startsWith(TAG_MEDIA_DURATION)) {
                if (pendingExtinf || endlistSeen) return false;
                pendingExtinf = true;
            } else if (line.charAt(0) != '#') {
                if (endlistSeen || !pendingExtinf) return false;
                pendingExtinf = false;
                segments++;
                seenSegment = true;
            }
        }
        if (segments == 0 || pendingExtinf) return false;

        int segmentIndex = size;
        int keyOrEndlistIndex = size;
        boolean survivingAfter = false;
        for (int i = size - 1; i >= 0; i--) {
            segmentAfter[i] = survivingAfter;
            nextSegment[i] = segmentIndex;
            nextKeyOrEndlist[i] = keyOrEndlistIndex;
            String line = lines.get(i);
            if (line.equals(TAG_ENDLIST)) {
                survivingAfter = false;
                keyOrEndlistIndex = i;
            } else if (line.startsWith(TAG_KEY)) {
                keyOrEndlistIndex = i;
            } else if (line.charAt(0) != '#') {
                survivingAfter = true;
                segmentIndex = i;
            }
        }
        for (int i = 0; i < size; i++) {
            String line = lines.get(i);
            if (line.startsWith(TAG_KEY) && nextSegment[i] >= nextKeyOrEndlist[i]) return false;
            if (line.equals(TAG_DISCONTINUITY)) {
                if (!segmentBefore[i] || !segmentAfter[i]) return false;
                String next = i + 1 < size ? lines.get(i + 1) : null;
                if (next == null || next.equals(TAG_DISCONTINUITY) || next.equals(TAG_ENDLIST)) return false;
            }
        }
        return true;
    }

    private static boolean isSegmentLine(String line) {
        return line != null && line.length() > 0 && line.charAt(0) != '#' && !isRemoved(line);
    }

    private static boolean isRemoved(String line) {
        return line != null && (line.equals(REMOVED_SEGMENT) || line.equals(REMOVED_DISCONTINUITY)
                || line.equals(REMOVED_TAG));
    }

    private static String normalizeLineEndings(String content) {
        return content.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static boolean isUniformCrlf(String content) {
        if (!content.contains("\r\n")) return false;
        String remainder = content.replace("\r\n", "");
        return remainder.indexOf('\n') < 0 && remainder.indexOf('\r') < 0;
    }

    private static String joinLines(String[] lines, String lineSplit) {
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) result.append(lineSplit);
            result.append(lines[i]);
        }
        return result.toString();
    }

    private static boolean isDouble(String ad) {
        try {
            return Double.parseDouble(ad) != 0;
        } catch (Exception e) {
            return false;
        }
    }

    public static String stripBomAndLeadingWhitespace(String content) {
        return M3u8EvidenceFilter.stripBomAndLeadingWhitespace(content);
    }

    public static boolean isM3u8Content(String content) {
        return stripBomAndLeadingWhitespace(content).startsWith("#EXTM3U");
    }

    public static boolean isPlaylistResponse(String url, String contentType) {
        if (isM3u8Like(url)) return true;
        if (contentType == null || contentType.length() == 0) return false;
        String lower = contentType.toLowerCase(Locale.US);
        return lower.contains("mpegurl");
    }

    public static boolean hasSynchronizedTracks(String content) {
        if (content == null || content.length() == 0) return false;
        String[] lines = normalizeLineEndings(stripBomAndLeadingWhitespace(content)).split("\\n");
        for (String raw : lines) {
            String line = raw.trim();
            if (line.startsWith("#EXT-X-MEDIA:")
                    && (line.contains("TYPE=AUDIO") || line.contains("TYPE=SUBTITLES"))
                    && line.contains("URI=\"")) {
                return true;
            }
        }
        return false;
    }

    public static boolean isDirectNonHlsMediaUrl(String url) {
        if (url == null || url.length() == 0) return false;
        String lower = url.toLowerCase(Locale.US);
        int q = lower.indexOf('?');
        int h = lower.indexOf('#');
        int end = lower.length();
        if (q >= 0 && q < end) end = q;
        if (h >= 0 && h < end) end = h;
        String path = lower.substring(0, end);
        return path.endsWith(".mp4") || path.endsWith(".mkv") || path.endsWith(".avi")
                || path.endsWith(".flv") || path.endsWith(".mov") || path.endsWith(".webm")
                || path.endsWith(".ts") || path.endsWith(".m4s") || path.endsWith(".mp3")
                || path.endsWith(".aac") || path.endsWith(".flac") || path.endsWith(".mpd");
    }

    public static boolean isM3u8Like(String url) {
        if (url == null || url.length() == 0) return false;
        String lower = url.toLowerCase(Locale.US);
        return lower.contains(".m3u8") || lower.contains("type=m3u8") || lower.contains("format=m3u8") || lower.contains("m3u8");
    }

    public static String resolveAll(String base, String m3u8Content) {
        if (m3u8Content == null || m3u8Content.length() == 0) return m3u8Content;
        String lineSplit = isUniformCrlf(m3u8Content) ? "\r\n" : "\n";
        String[] lines = normalizeLineEndings(m3u8Content).split("\\n", -1);
        if (base == null || base.length() == 0) return joinLines(lines, lineSplit);
        for (int i = 0; i < lines.length; i++) {
            if (shouldResolve(lines[i])) lines[i] = resolve(base, lines[i]);
        }
        return joinLines(lines, lineSplit);
    }

    public interface SegmentMapper {
        /** Maps an already-resolved upstream media URL to an opaque local URL. */
        String map(String upstreamUrl);
    }

    public static String proxySegments(String proxyBase, String m3u8Content) {
        return proxySegments(m3u8Content, url -> proxyUrl(proxyBase, url));
    }

    public static String proxySegments(String m3u8Content, SegmentMapper mapper) {
        if (m3u8Content == null || m3u8Content.length() == 0) return m3u8Content;
        if (mapper == null) throw new IllegalArgumentException("mapper == null");
        String lineSplit = isUniformCrlf(m3u8Content) ? "\r\n" : "\n";
        String[] lines = normalizeLineEndings(m3u8Content).split("\\n", -1);
        for (int i = 0; i < lines.length; i++) lines[i] = proxyLine(mapper, lines[i]);
        return joinLines(lines, lineSplit);
    }

    /**
     * P1 single-pass equivalent of resolveAll(base, content) followed by proxySegments(..., mapper).
     * Public two-pass APIs remain unchanged for compatibility and differential testing.
     */
    public static String resolveAndProxySegments(String base, String m3u8Content, SegmentMapper mapper) {
        return resolveAndProxyInternal(base, m3u8Content, mapper, false);
    }

    /**
     * Resolves and proxies ALL upstream HTTP(S) targets including nested/variant child {@code .m3u8}
     * playlists so multi-bitrate master manifests and multi-hop playlists are recursively purified
     * when served through the local opaque proxy.
     */
    public static String resolveAndProxyAll(String base, String m3u8Content, SegmentMapper mapper) {
        return resolveAndProxyInternal(base, stripBomAndLeadingWhitespace(m3u8Content), mapper, true);
    }

    private static String resolveAndProxyInternal(String base, String m3u8Content,
                                                  SegmentMapper mapper, boolean includeSubPlaylists) {
        if (m3u8Content == null || m3u8Content.length() == 0) return m3u8Content;
        if (mapper == null) throw new IllegalArgumentException("mapper == null");
        String lineSplit = isUniformCrlf(m3u8Content) ? "\r\n" : "\n";
        String[] lines = normalizeLineEndings(m3u8Content).split("\\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (base != null && base.length() > 0 && shouldResolve(line)) line = resolve(base, line);
            lines[i] = proxyLine(mapper, line, includeSubPlaylists);
        }
        return joinLines(lines, lineSplit);
    }

    private static String proxyLine(SegmentMapper mapper, String line) {
        return proxyLine(mapper, line, false);
    }

    private static String proxyLine(SegmentMapper mapper, String line, boolean includeSubPlaylists) {
        if (line.startsWith("#")) {
            Matcher matcher = REGEX_URI.matcher(line);
            String value = matcher.find() ? matcher.group(1) : null;
            if (value == null || !isProxyableTarget(value, includeSubPlaylists)) return line;
            String mapped = mapper.map(value);
            return mapped == null || mapped.length() == 0 ? line : line.replace(value, mapped);
        }
        if (!isProxyableTarget(line, includeSubPlaylists)) return line;
        String mapped = mapper.map(line);
        return mapped == null || mapped.length() == 0 ? line : mapped;
    }

    private static boolean isProxyableTarget(String url, boolean includeSubPlaylists) {
        if (url == null || url.length() == 0 || url.startsWith("data:")) return false;
        String lower = url.toLowerCase(Locale.US);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false;
        return includeSubPlaylists || !lower.contains(".m3u8");
    }

    private static boolean isProxyableMedia(String url) {
        return isProxyableTarget(url, false);
    }

    private static String proxyUrl(String proxyBase, String url) {
        try {
            return proxyBase + URLEncoder.encode(url, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            // UTF-8 为 JVM 必需编码；若运行时不符合规范则保留原 URL，不交付半编码地址。
            return url;
        }
    }

    private static boolean shouldResolve(String line) {
        return line.length() > 0 && ((!line.startsWith("#") && !line.startsWith("http") && !line.startsWith("data:"))
                || line.contains("URI=\""));
    }

    private static String resolve(String base, String line) {
        if (line.startsWith("#")) {
            Matcher matcher = REGEX_URI.matcher(line);
            String value = matcher.find() ? matcher.group(1) : null;
            if (value == null || value.length() == 0) return line;
            return line.replace(value, resolveReference(base, value));
        }
        return resolveReference(base, line);
    }

    /** java.net.URI 在 Android 与本地 JVM 行为一致，避免 media3 UriUtil 对 android.text 的隐式依赖。 */
    private static String resolveReference(String base, String reference) {
        if (reference == null || reference.length() == 0) return reference;
        if (base == null || base.length() == 0) return reference;
        try {
            return new URI(base).resolve(new URI(reference)).toString();
        } catch (URISyntaxException invalidUri) {
            // 非规范但现网可播放的空格等 URL：保留绝对地址，否则按源目录做保守拼接。
            if (reference.contains("://") || reference.startsWith("data:")) return reference;
            if (reference.startsWith("/")) {
                int scheme = base.indexOf("://");
                if (scheme > 0) {
                    int path = base.indexOf('/', scheme + 3);
                    return (path < 0 ? base : base.substring(0, path)) + reference;
                }
            }
            int lastSlash = base.lastIndexOf('/');
            return lastSlash < 0 ? reference : base.substring(0, lastSlash + 1) + reference;
        }
    }
}
