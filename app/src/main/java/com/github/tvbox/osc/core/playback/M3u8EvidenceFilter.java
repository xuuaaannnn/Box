package com.github.tvbox.osc.core.playback;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Evidence-only 5-tier HLS VOD ad filter.
 *
 * Admissible evidence types:
 *  1. cue         - Closed #EXT-X-CUE-OUT ... #EXT-X-CUE-IN block
 *  2. marker      - CMS marker (# ppvod-ad-injected) immediately before #EXT-X-DISCONTINUITY
 *  3. path        - Per-source reserved ad directory prefix (e.g. /video/adjump/)
 *  4. fingerprint - Discontinuity-bounded duration sequence matching a captured tuple (±0.04s)
 *  5. foreign     - Short discontinuity block (<=60s) outside the main host+dir (>=80% duration)
 *
 * Safety invariants:
 *  - Preserves untouched on live/master/LL-HLS/anchored/BYTERANGE/subtitle/DRM/synced-track playlists.
 *  - Protects AES-128 implicit IVs: allows dropping METHOD=NONE clear ad inserts, aborts if dropping
 *    an encrypted segment lacking an explicit IV=0x... attribute.
 *  - Enforces hard drop ceilings (<=15% total duration, <=90s contiguous run).
 *  - Re-emits #EXT-X-DISCONTINUITY and #EXT-X-KEY state transitions cleanly across removed gaps.
 */
public final class M3u8EvidenceFilter {
    private static final double MAIN_DIR_SHARE = 0.80d;
    private static final Pattern EXTINF_DURATION = Pattern.compile("^#EXTINF:([0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)");
    private static final Pattern KEY_METHOD = Pattern.compile("METHOD=([^,\\s]+)");
    private static final Pattern KEY_EXPLICIT_IV = Pattern.compile("(?:^|,)IV=0[xX][0-9a-fA-F]+");
    private static final Pattern SYNCED_MEDIA_TRACK = Pattern.compile(
            "^#EXT-X-MEDIA:.*TYPE=(?:AUDIO|SUBTITLES).*URI=\"[^\"]+\"");

    public static final class FilterOutcome {
        public final String content;      // null when untouched or aborted
        public final String mode;         // cue | marker | path | fingerprint | foreign | none | aborted
        public final int removedSegments;
        public final double removedSeconds;
        public final String reason;

        private FilterOutcome(String content, String mode, int removedSegments,
                              double removedSeconds, String reason) {
            this.content = content;
            this.mode = mode;
            this.removedSegments = removedSegments;
            this.removedSeconds = removedSeconds;
            this.reason = reason == null ? "" : reason;
        }

        static FilterOutcome none(String reason) {
            return new FilterOutcome(null, "none", 0, 0.0d, reason);
        }

        static FilterOutcome aborted(String reason) {
            return new FilterOutcome(null, "aborted", 0, 0.0d, reason);
        }

        static FilterOutcome cleaned(String content, String mode, int removedSegments, double removedSeconds) {
            return new FilterOutcome(content, mode, removedSegments, removedSeconds, "");
        }
    }

    private static final class Segment {
        final double duration;
        final String extinfLine;
        final String uri;
        final List<String> leadingTags;
        final String keyLine;           // null or active #EXT-X-KEY line
        final boolean encrypted;        // true when METHOD=AES-128 (or non-NONE)
        final boolean explicitIv;       // true when active key has IV=0x...
        final boolean discontinuityBefore;
        final int blockIndex;
        final boolean inCue;
        final boolean markerBlock;
        String dropReason;              // non-null when marked for removal

        Segment(double duration, String extinfLine, String uri, List<String> leadingTags,
                String keyLine, boolean encrypted, boolean explicitIv,
                boolean discontinuityBefore, int blockIndex, boolean inCue, boolean markerBlock) {
            this.duration = duration;
            this.extinfLine = extinfLine;
            this.uri = uri;
            this.leadingTags = leadingTags;
            this.keyLine = keyLine;
            this.encrypted = encrypted;
            this.explicitIv = explicitIv;
            this.discontinuityBefore = discontinuityBefore;
            this.blockIndex = blockIndex;
            this.inCue = inCue;
            this.markerBlock = markerBlock;
        }
    }

    private M3u8EvidenceFilter() {}

    /**
     * Runs explicit high-precision evidence filtering (cue, marker, path, fingerprint) only.
     */
    public static FilterOutcome filterExplicit(String resolvedPlaylist, String playlistUrl,
                                               String sourceKey, M3u8AdRuleSet ruleSet) {
        return filterInternal(resolvedPlaylist, playlistUrl, sourceKey, ruleSet, true, false);
    }

    /**
     * Runs foreign-directory duration-share filtering only.
     */
    public static FilterOutcome filterForeign(String resolvedPlaylist, String playlistUrl,
                                              String sourceKey, M3u8AdRuleSet ruleSet) {
        return filterInternal(resolvedPlaylist, playlistUrl, sourceKey, ruleSet, false, true);
    }

    /**
     * Runs all 5 evidence layers (cue, marker, path, fingerprint, foreign).
     */
    public static FilterOutcome filterAll(String resolvedPlaylist, String playlistUrl,
                                          String sourceKey, M3u8AdRuleSet ruleSet) {
        return filterInternal(resolvedPlaylist, playlistUrl, sourceKey, ruleSet, true, true);
    }

    /**
     * Computes total HLS VOD duration in seconds from #EXTINF tags. Returns <= 0 if invalid or live.
     */
    public static double totalDurationSeconds(String m3u8Content) {
        if (m3u8Content == null) return 0.0d;
        String cleaned = stripBomAndLeadingWhitespace(m3u8Content);
        if (!cleaned.startsWith("#EXTM3U")) return 0.0d;
        if (!cleaned.contains("#EXT-X-ENDLIST") || cleaned.contains("#EXT-X-STREAM-INF")) return 0.0d;
        double sum = 0.0d;
        int count = 0;
        String[] lines = cleaned.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        for (String raw : lines) {
            String line = raw.trim();
            if (line.startsWith("#EXTINF:")) {
                double d = parseExtinf(line);
                if (d > 0.0d) {
                    sum += d;
                    count++;
                }
            }
        }
        return count > 0 ? sum : 0.0d;
    }

    public static String stripBomAndLeadingWhitespace(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        int i = 0;
        int len = raw.length();
        while (i < len) {
            char c = raw.charAt(i);
            if (c == '\uFEFF' || c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                i++;
            } else {
                break;
            }
        }
        return i == 0 ? raw : raw.substring(i);
    }

    private static FilterOutcome filterInternal(String resolvedPlaylist, String playlistUrl,
                                                String sourceKey, M3u8AdRuleSet ruleSet,
                                                boolean runExplicit, boolean runForeign) {
        if (resolvedPlaylist == null || resolvedPlaylist.length() == 0) {
            return FilterOutcome.none("empty");
        }
        M3u8AdRuleSet rules = ruleSet == null ? M3u8AdRuleSet.getActive() : ruleSet;
        String normalized = stripBomAndLeadingWhitespace(resolvedPlaylist)
                .replace("\r\n", "\n").replace('\r', '\n');
        String[] rawLines = normalized.split("\n", -1);
        if (rawLines.length == 0 || !rawLines[0].trim().startsWith("#EXTM3U")) {
            return FilterOutcome.none("not-m3u8");
        }

        // Phase 0: Pre-filter structural safety guards.
        boolean hasEndlist = false;
        for (String raw : rawLines) {
            String line = raw.trim();
            if (line.length() == 0) continue;
            if (line.equals("#EXT-X-ENDLIST")) hasEndlist = true;
            else if (line.startsWith("#EXT-X-STREAM-INF")) return FilterOutcome.none("master");
            else if (SYNCED_MEDIA_TRACK.matcher(line).matches()) return FilterOutcome.none("synced-tracks");
            else if (line.startsWith("#EXT-X-PART") || line.startsWith("#EXT-X-PRELOAD-HINT")
                    || line.startsWith("#EXT-X-SKIP") || line.startsWith("#EXT-X-MAP:")) {
                return FilterOutcome.none("ll-hls-or-fmp4");
            } else if (line.startsWith("#EXT-X-START:") || line.startsWith("#EXT-X-PROGRAM-DATE-TIME:")
                    || line.startsWith("#EXT-X-DATERANGE:") || line.startsWith("#EXT-X-DISCONTINUITY-SEQUENCE:")) {
                return FilterOutcome.none("anchored-timeline");
            } else if (line.startsWith("#EXT-X-BYTERANGE")) {
                return FilterOutcome.none("byterange");
            } else if (line.startsWith("#EXT-X-SESSION-KEY:")) {
                return FilterOutcome.none("session-key");
            } else if (line.startsWith("#EXT-X-KEY:")) {
                String method = parseKeyMethod(line);
                if (!"NONE".equals(method) && !"AES-128".equals(method)) {
                    return FilterOutcome.none("unsupported-drm");
                }
            } else if (!line.startsWith("#")) {
                String lower = stripQuery(line).toLowerCase(Locale.US);
                if (lower.endsWith(".vtt") || lower.endsWith(".ttml")) {
                    return FilterOutcome.none("subtitle-playlist");
                }
            }
        }
        if (!hasEndlist) return FilterOutcome.none("live-or-incomplete");

        // Phase 1: Parse header & segments with exact key/discontinuity/cue/marker state.
        List<String> headerLines = new ArrayList<>();
        List<Segment> segments = new ArrayList<>();
        List<String> pendingTags = new ArrayList<>();
        String pendingExtinf = null;
        double pendingDuration = -1.0d;
        String activeKeyLine = null;
        boolean activeEncrypted = false;
        boolean activeExplicitIv = false;
        boolean pendingDiscontinuity = false;
        boolean markerArmed = false;
        boolean currentBlockMarker = false;
        boolean inCue = false;
        int blockIndex = 0;
        boolean seenFirstSegment = false;

        for (String raw : rawLines) {
            String line = raw.trim();
            if (line.length() == 0) continue;
            if (line.equals("#EXT-X-ENDLIST")) break;

            if (line.equals("# ppvod-ad-injected") || line.equalsIgnoreCase("#ppvod-ad-injected")) {
                markerArmed = true;
                continue;
            }
            if (line.startsWith("#EXT-X-CUE-OUT")) {
                inCue = true;
                continue;
            }
            if (line.startsWith("#EXT-X-CUE-IN")) {
                inCue = false;
                continue;
            }
            if (line.equals("#EXT-X-DISCONTINUITY")) {
                pendingDiscontinuity = true;
                if (seenFirstSegment) {
                    blockIndex++;
                }
                currentBlockMarker = markerArmed;
                markerArmed = false;
                continue;
            }
            if (line.startsWith("#EXT-X-KEY:")) {
                activeKeyLine = line;
                String method = parseKeyMethod(line);
                activeEncrypted = "AES-128".equals(method);
                activeExplicitIv = activeEncrypted && KEY_EXPLICIT_IV.matcher(line).find();
                continue;
            }
            if (line.startsWith("#EXTINF:")) {
                pendingExtinf = line;
                pendingDuration = parseExtinf(line);
                continue;
            }
            if (line.startsWith("#")) {
                if (!seenFirstSegment && pendingExtinf == null) {
                    headerLines.add(line);
                } else {
                    pendingTags.add(line);
                }
                continue;
            }

            // Segment URI line
            if (pendingExtinf == null || pendingDuration <= 0.0d) {
                return FilterOutcome.aborted("malformed-extinf");
            }
            seenFirstSegment = true;
            segments.add(new Segment(
                    pendingDuration,
                    pendingExtinf,
                    line,
                    new ArrayList<>(pendingTags),
                    activeKeyLine,
                    activeEncrypted,
                    activeExplicitIv,
                    pendingDiscontinuity,
                    blockIndex,
                    inCue,
                    currentBlockMarker
            ));
            pendingExtinf = null;
            pendingDuration = -1.0d;
            pendingTags.clear();
            pendingDiscontinuity = false;
            markerArmed = false;
        }

        if (inCue) return FilterOutcome.aborted("unclosed-ad-break");
        if (segments.size() < 3) return FilterOutcome.none("too-few-segments");

        // Build discontinuity blocks index.
        Map<Integer, List<Segment>> blocks = new HashMap<>();
        int maxBlock = 0;
        for (Segment seg : segments) {
            List<Segment> block = blocks.get(seg.blockIndex);
            if (block == null) {
                block = new ArrayList<>();
                blocks.put(seg.blockIndex, block);
            }
            block.add(seg);
            if (seg.blockIndex > maxBlock) maxBlock = seg.blockIndex;
        }

        List<M3u8AdRuleSet.SourceRule> matchedRules = rules.matchingRules(sourceKey, playlistUrl);
        Set<String> adPaths = new HashSet<>();
        List<double[]> fingerprints = new ArrayList<>();
        for (M3u8AdRuleSet.SourceRule rule : matchedRules) {
            adPaths.addAll(rule.adPaths);
            fingerprints.addAll(rule.fingerprints);
        }
        // Also allow matching known fingerprints globally if sourceKey was not provided or renamed,
        // because 4-5 segment duration tuples within ±0.04s bounded by both-sided DISCONTINUITY
        // have negligible collision probability (~10^-9) while catching renamed user sources.
        if (fingerprints.isEmpty()) {
            for (M3u8AdRuleSet.SourceRule rule : rules.rules()) {
                fingerprints.addAll(rule.fingerprints);
                adPaths.addAll(rule.adPaths);
            }
        }

        String primaryMode = null;

        // Phase 2: Mark segments by admissible evidence.
        if (runExplicit) {
            // 1. cue & 2. marker & 3. path
            for (Segment seg : segments) {
                if (seg.inCue) {
                    seg.dropReason = "cue";
                    if (primaryMode == null) primaryMode = "cue";
                } else if (seg.markerBlock) {
                    seg.dropReason = "marker";
                    if (primaryMode == null) primaryMode = "marker";
                } else if (!adPaths.isEmpty() && matchesAdPath(seg.uri, adPaths)) {
                    seg.dropReason = "path";
                    if (primaryMode == null) primaryMode = "path";
                }
            }

            // 4. fingerprint: discontinuity-bounded at start, bounded by DISCONTINUITY or ENDLIST at end
            if (!fingerprints.isEmpty() && blocks.size() > 1) {
                for (int b = 0; b <= maxBlock; b++) {
                    List<Segment> block = blocks.get(b);
                    if (block == null || block.isEmpty()) continue;
                    boolean hasStartDisc = block.get(0).discontinuityBefore;
                    boolean hasEndBoundary = (b == maxBlock) || blocks.containsKey(b + 1);
                    if (!hasStartDisc || !hasEndBoundary) continue;
                    if (matchesAnyFingerprint(block, fingerprints, rules.fingerprintTolerance())) {
                        for (Segment seg : block) {
                            if (seg.dropReason == null) seg.dropReason = "fingerprint";
                        }
                        if (primaryMode == null) primaryMode = "fingerprint";
                    }
                }
            }
        }

        // 5. foreign: out-of-directory short discontinuity block when main dir >= 80% duration
        if (runForeign && blocks.size() > 1) {
            Map<String, Double> dirDurations = new HashMap<>();
            double totalDur = 0.0d;
            for (Segment seg : segments) {
                totalDur += seg.duration;
                String dir = hostAndDirectory(seg.uri);
                if (dir != null) {
                    Double prev = dirDurations.get(dir);
                    dirDurations.put(dir, prev == null ? seg.duration : prev + seg.duration);
                }
            }
            String mainDir = null;
            double mainDur = 0.0d;
            for (Map.Entry<String, Double> entry : dirDurations.entrySet()) {
                if (entry.getValue() > mainDur) {
                    mainDur = entry.getValue();
                    mainDir = entry.getKey();
                }
            }
            if (mainDir != null && totalDur > 0.0d && (mainDur / totalDur) >= MAIN_DIR_SHARE) {
                for (int b = 0; b <= maxBlock; b++) {
                    List<Segment> block = blocks.get(b);
                    if (block == null || block.isEmpty()) continue;
                    boolean hasDiscBoundary = block.get(0).discontinuityBefore || b < maxBlock;
                    if (!hasDiscBoundary) continue;
                    double blockDur = 0.0d;
                    boolean allForeign = true;
                    for (Segment seg : block) {
                        blockDur += seg.duration;
                        String dir = hostAndDirectory(seg.uri);
                        if (dir == null || dir.equals(mainDir)) {
                            allForeign = false;
                            break;
                        }
                    }
                    if (allForeign && blockDur <= rules.foreignBlockMaxSeconds()) {
                        for (Segment seg : block) {
                            if (seg.dropReason == null) seg.dropReason = "foreign";
                        }
                        if (primaryMode == null) primaryMode = "foreign";
                    }
                }
            }
        }

        // Phase 3: Safety ceilings & AES-128 implicit IV protection.
        int droppedCount = 0;
        double totalDuration = 0.0d;
        double droppedDuration = 0.0d;
        double currentRunDuration = 0.0d;
        double maxRunDuration = 0.0d;

        for (Segment seg : segments) {
            totalDuration += seg.duration;
            if (seg.dropReason != null) {
                // Dropping an encrypted segment without explicit IV shifts media sequence IVs!
                if (seg.encrypted && !seg.explicitIv) {
                    return FilterOutcome.aborted("encrypted-implicit-iv");
                }
                droppedCount++;
                droppedDuration += seg.duration;
                currentRunDuration += seg.duration;
                if (currentRunDuration > maxRunDuration) maxRunDuration = currentRunDuration;
            } else {
                currentRunDuration = 0.0d;
            }
        }

        if (droppedCount == 0) return FilterOutcome.none("no-evidence");
        if (droppedCount >= segments.size()) return FilterOutcome.aborted("all-segments-dropped");
        if (totalDuration > 0.0d && (droppedDuration / totalDuration) > rules.maxDropRatio()) {
            return FilterOutcome.aborted("drop-ratio-exceeded");
        }
        if (maxRunDuration > rules.maxContiguousDropSeconds()) {
            return FilterOutcome.aborted("contiguous-run-exceeded");
        }

        // Phase 4: Reconstruct playlist with clean splice DISCONTINUITY & KEY transitions.
        StringBuilder out = new StringBuilder(resolvedPlaylist.length());
        for (String h : headerLines) {
            out.append(h).append('\n');
        }
        String emittedKey = null;
        boolean emittedAnySegment = false;
        boolean gapSinceLastEmitted = false;
        for (Segment seg : segments) {
            if (seg.dropReason != null) {
                gapSinceLastEmitted = true;
                continue;
            }
            if (emittedAnySegment && (seg.discontinuityBefore || gapSinceLastEmitted)) {
                out.append("#EXT-X-DISCONTINUITY\n");
            }
            String desiredKey = seg.keyLine;
            if (!equalsNullable(emittedKey, desiredKey)) {
                if (desiredKey != null) {
                    out.append(desiredKey).append('\n');
                } else if (emittedKey != null) {
                    out.append("#EXT-X-KEY:METHOD=NONE\n");
                }
                emittedKey = desiredKey;
            }
            for (String tag : seg.leadingTags) {
                out.append(tag).append('\n');
            }
            out.append(seg.extinfLine).append('\n');
            out.append(seg.uri).append('\n');
            emittedAnySegment = true;
            gapSinceLastEmitted = false;
        }
        out.append("#EXT-X-ENDLIST");

        return FilterOutcome.cleaned(out.toString(), primaryMode == null ? "evidence" : primaryMode,
                droppedCount, droppedDuration);
    }

    private static boolean matchesAnyFingerprint(List<Segment> block, List<double[]> fingerprints, double tolerance) {
        int n = block.size();
        for (double[] fp : fingerprints) {
            if (fp.length != n) continue;
            boolean match = true;
            for (int i = 0; i < n; i++) {
                if (Math.abs(block.get(i).duration - fp[i]) > tolerance) {
                    match = false;
                    break;
                }
            }
            if (match) return true;
        }
        return false;
    }

    private static boolean matchesAdPath(String uri, Set<String> adPaths) {
        String path = extractPath(uri);
        if (path == null) return false;
        for (String adPath : adPaths) {
            if (path.startsWith(adPath) || path.contains(adPath)) return true;
        }
        return false;
    }

    private static String extractPath(String rawUri) {
        if (rawUri == null || rawUri.length() == 0) return null;
        try {
            URI u = new URI(rawUri);
            return u.getPath();
        } catch (Exception ignored) {
            String stripped = stripQuery(rawUri);
            int scheme = stripped.indexOf("://");
            if (scheme > 0) {
                int slash = stripped.indexOf('/', scheme + 3);
                return slash >= 0 ? stripped.substring(slash) : "/";
            }
            return stripped;
        }
    }

    private static String hostAndDirectory(String rawUri) {
        if (rawUri == null || rawUri.length() == 0) return null;
        try {
            URI u = new URI(rawUri);
            String host = u.getHost();
            String path = u.getPath();
            if (host == null || path == null) return null;
            int lastSlash = path.lastIndexOf('/');
            String dir = lastSlash >= 0 ? path.substring(0, lastSlash + 1) : "/";
            int port = u.getPort();
            return (port > 0 ? host.toLowerCase(Locale.US) + ":" + port : host.toLowerCase(Locale.US)) + dir;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String stripQuery(String uri) {
        int q = uri.indexOf('?');
        int hash = uri.indexOf('#');
        int end = uri.length();
        if (q >= 0 && q < end) end = q;
        if (hash >= 0 && hash < end) end = hash;
        return uri.substring(0, end);
    }

    private static double parseExtinf(String line) {
        Matcher m = EXTINF_DURATION.matcher(line);
        if (!m.find()) return -1.0d;
        try {
            return Double.parseDouble(m.group(1));
        } catch (NumberFormatException ignored) {
            return -1.0d;
        }
    }

    private static String parseKeyMethod(String line) {
        Matcher m = KEY_METHOD.matcher(line);
        return m.find() ? m.group(1).trim().toUpperCase(Locale.US) : "";
    }

    private static boolean equalsNullable(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }
}
