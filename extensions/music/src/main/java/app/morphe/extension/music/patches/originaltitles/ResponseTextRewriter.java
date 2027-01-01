/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to Morphe contributions.
 */

package app.morphe.extension.music.patches.originaltitles;

import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import app.morphe.extension.music.settings.Settings;
import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.originaltitles.OriginalVideoRequest;
import app.morphe.extension.shared.originaltitles.OriginalVideoRequest.OriginalVideo;
import app.morphe.extension.shared.originaltitles.RequestBackoff;

/**
 * Rewrites localized metadata of the current track to its original-language names.
 */
public final class ResponseTextRewriter {

    private static final int MAX_CANDIDATE_LENGTH = 200;
    private static final long PREFETCH_PACING_MILLISECONDS = 120;
    private static final Pattern SUBTITLE_SEPARATOR = Pattern.compile("\\s*[\\u2022\\u00b7]\\s*");

    private static final ResponseTextRewriter INSTANCE = new ResponseTextRewriter();

    private final Map<String, String> mappings =
            Collections.synchronizedMap(Utils.createSizeRestrictedMap(1000));
    private final Set<String> originalValues =
            Collections.newSetFromMap(Utils.createSizeRestrictedMap(1000));
    private final Set<String> ambiguousMappings =
            Collections.newSetFromMap(Utils.createSizeRestrictedMap(500));
    private final Map<String, String> localizedTitles =
            Collections.synchronizedMap(Utils.createSizeRestrictedMap(500));
    private final Map<String, String> localizedArtists =
            Collections.synchronizedMap(Utils.createSizeRestrictedMap(500));
    private final Map<String, String> localizedAlbums =
            Collections.synchronizedMap(Utils.createSizeRestrictedMap(500));
    private final Map<String, OriginalNames> originalByVideoId =
            Collections.synchronizedMap(Utils.createSizeRestrictedMap(500));
    private final Set<String> queuedVideoIds = ConcurrentHashMap.newKeySet();
    private final BlockingQueue<String> prefetchQueue = new LinkedBlockingQueue<>();
    private final Set<Runnable> mappingListeners = ConcurrentHashMap.newKeySet();
    private static final int MAX_DIAGNOSTIC_LOGS_PER_CATEGORY = 24;
    private static final long DIAGNOSTIC_SUMMARY_INTERVAL_MILLISECONDS = 15_000;
    private static final Set<String> loggedDiagnostics =
            Collections.newSetFromMap(Utils.createSizeRestrictedMap(1000));
    private static final Map<String, Integer> diagnosticTotals =
            Collections.synchronizedMap(new LinkedHashMap<>());
    private static final Map<String, Integer> diagnosticLogs =
            Collections.synchronizedMap(new LinkedHashMap<>());
    private static boolean prefetchWorkerStarted;
    private static volatile long lastDiagnosticSummary;

    public record OriginalNames(@Nullable String title, @Nullable String artist,
                                @Nullable String album) {
        public boolean hasNames() {
            return title != null || artist != null || album != null;
        }
    }

    ResponseTextRewriter() {
    }

    public static ResponseTextRewriter getInstance() {
        return INSTANCE;
    }

    public static boolean isEnabled() {
        return Settings.RESTORE_ORIGINAL_RELEASE_NAMES.get() || Settings.RESTORE_ORIGINAL_TITLES.get();
    }

    private static void diagnostic(String category, String key, Supplier<String> message) {
        final int total = diagnosticTotals.merge(category, 1, Integer::sum);
        final int logged = diagnosticLogs.getOrDefault(category, 0);
        if (logged < MAX_DIAGNOSTIC_LOGS_PER_CATEGORY && loggedDiagnostics.add(category + "|" + key)) {
            diagnosticLogs.put(category, logged + 1);
            final int sequence = logged + 1;
            try {
                Logger.printDebug(() -> "OrigTitles " + category + " #" + sequence
                        + " (total " + total + "): " + message.get());
            } catch (Exception ex) {
                Logger.printException(() -> "OrigTitles diagnostic failure", ex);
            }
        }
        final long now = System.currentTimeMillis();
        if (now - lastDiagnosticSummary >= DIAGNOSTIC_SUMMARY_INTERVAL_MILLISECONDS) {
            lastDiagnosticSummary = now;
            Logger.printDebug(() -> "OrigTitles diagnostic totals: "
                    + new LinkedHashMap<>(diagnosticTotals));
        }
    }

    private static String preview(@Nullable String text) {
        if (text == null) return "null";
        String singleLine = text.replace('\n', ' ').replace('\r', ' ');
        return singleLine.length() <= 100 ? singleLine : singleLine.substring(0, 100) + "...";
    }

    public static void addMappingListener(Runnable listener) {
        INSTANCE.mappingListeners.add(listener);
    }

    public void remember(String localized, String original) {
        if (localized == null || original == null || localized.isEmpty() || original.isEmpty()) {
            return;
        }
        final String key = localized.trim();
        final String value = original.trim();
        if (key.isEmpty() || value.isEmpty() || key.equals(value)
                || !isPlausibleName(key) || !isPlausibleName(value)) {
            return;
        }
        if (ambiguousMappings.contains(key) || originalValues.contains(key)) {
            return;
        }
        String existing = mappings.get(key);
        if (existing != null && !existing.equals(value)) {
            mappings.remove(key);
            ambiguousMappings.add(key);
            Logger.printDebug(() -> "Ambiguous original mapping dropped for: " + key);
            notifyMappingListeners();
            return;
        }
        if (existing != null) {
            return;
        }
        mappings.put(key, value);
        originalValues.add(value);
        final int size = mappings.size();
        diagnostic("mapping", key,
                () -> "remember: " + preview(key) + " -> " + preview(value) + " size=" + size);
        notifyMappingListeners();
    }

    private static void notifyMappingListeners() {
        for (Runnable listener : INSTANCE.mappingListeners) {
            try {
                listener.run();
            } catch (Exception ex) {
                Logger.printException(() -> "Mapping listener failure", ex);
            }
        }
    }

    public void clearMappings() {
        mappings.clear();
        originalValues.clear();
        ambiguousMappings.clear();
        localizedTitles.clear();
        localizedArtists.clear();
        localizedAlbums.clear();
        originalByVideoId.clear();
        prefetchQueue.clear();
        queuedVideoIds.clear();
        notifyMappingListeners();
    }

    /** Seeds localized-to-original candidates from the app's current MediaSession metadata. */
    public static void seedFromMediaSession(@Nullable String videoId, @Nullable String shownTitle,
                                            @Nullable String shownArtist, @Nullable String shownAlbum) {
        if (!isEnabled() || !OriginalMetadataState.isVideoId(videoId)) return;
        if (shownTitle != null && !shownTitle.trim().isEmpty()) {
            INSTANCE.localizedTitles.put(videoId, shownTitle.trim());
        }
        if (shownArtist != null && !shownArtist.trim().isEmpty()) {
            INSTANCE.localizedArtists.put(videoId, shownArtist.trim());
        }
        if (shownAlbum != null && !shownAlbum.trim().isEmpty()) {
            INSTANCE.localizedAlbums.put(videoId, shownAlbum.trim());
        }
        diagnostic("seed-media", videoId, () -> "seedFromMediaSession " + videoId
                + " title=" + preview(shownTitle) + " artist=" + preview(shownArtist)
                + " album=" + preview(shownAlbum));
        INSTANCE.schedulePrefetch(videoId);
    }

    @Nullable
    public static String getLocalizedTitle(@Nullable String videoId) {
        return videoId == null ? null : INSTANCE.localizedTitles.get(videoId);
    }

    /** Ensures the original metadata for the current track is fetched. */
    public static void ensureOriginalFetched(@Nullable String videoId) {
        if (videoId != null && OriginalMetadataState.isVideoId(videoId)
                && INSTANCE.getOriginalNames(videoId) == null) {
            INSTANCE.schedulePrefetch(videoId);
        }
    }

    @Nullable
    public OriginalNames getOriginalNames(@Nullable String videoId) {
        if (videoId == null || !OriginalMetadataState.isVideoId(videoId)) return null;
        OriginalNames cached = originalByVideoId.get(videoId);
        if (cached != null && cached.hasNames()) return cached;
        OriginalVideo video = OriginalVideoRequest.getIfFetched(videoId);
        if (video == null) return null;
        OriginalNames names = normalize(video, Settings.RESTORE_ORIGINAL_RELEASE_NAMES.get());
        if (names.hasNames()) {
            INSTANCE.originalByVideoId.put(videoId, names);
            notifyMappingListeners();
            return names;
        }
        return null;
    }

    @Nullable
    public static String rewriteText(@Nullable String text) {
        return INSTANCE.lookup(text);
    }

    @Nullable
    public static String rewriteTextWithSegments(@Nullable String text) {
        return INSTANCE.rewriteWholeOrSegments(text);
    }

    @Nullable
    public static String rewriteTextWithNames(@Nullable String text, @Nullable String videoId,
                                              @Nullable OriginalNames names) {
        return INSTANCE.rewriteTextWithNamesInternal(text, videoId, names);
    }

    @Nullable
    private String rewriteWholeOrSegments(@Nullable String text) {
        if (text == null) return null;
        final String exact = lookup(text);
        if (exact != null) return exact;
        return rewriteSegments(text, null, null);
    }

    @Nullable
    private String rewriteTextWithNamesInternal(@Nullable String text, @Nullable String videoId,
                                                @Nullable OriginalNames names) {
        if (text == null) return null;
        final String exact = lookup(text);
        if (exact != null) return exact;
        return rewriteSegments(text, videoId, names);
    }

    @Nullable
    private String rewriteSegments(String text, @Nullable String videoId,
                                   @Nullable OriginalNames names) {
        Matcher matcher = SUBTITLE_SEPARATOR.matcher(text);
        StringBuilder builder = new StringBuilder();
        int last = 0;
        boolean changed = false;
        while (matcher.find()) {
            final String segment = text.substring(last, matcher.start());
            final String replacement = rewriteSegment(segment, videoId, names);
            changed |= !replacement.equals(segment);
            builder.append(replacement).append(matcher.group());
            last = matcher.end();
        }
        final String tail = text.substring(last);
        final String tailReplacement = rewriteSegment(tail, videoId, names);
        changed |= !tailReplacement.equals(tail);
        builder.append(tailReplacement);
        return changed ? builder.toString() : null;
    }

    private String rewriteSegment(String segment, @Nullable String videoId,
                                  @Nullable OriginalNames names) {
        final String trimmed = segment.trim();
        if (trimmed.isEmpty()) return segment;
        String replacement = lookup(trimmed);
        if (replacement == null && videoId != null && names != null) {
            final String localizedArtist = localizedArtists.get(videoId);
            final String localizedAlbum = localizedAlbums.get(videoId);
            if (localizedArtist != null && trimmed.equals(localizedArtist) && names.artist() != null) {
                replacement = names.artist();
            } else if (localizedAlbum != null && trimmed.equals(localizedAlbum)
                    && names.album() != null) {
                replacement = names.album();
            }
        }
        if (replacement == null || replacement.equals(trimmed)) return segment;
        final int leading = leadingWhitespace(segment);
        final int trailing = trailingWhitespace(segment);
        return segment.substring(0, leading) + replacement
                + segment.substring(trailing);
    }

    private static int leadingWhitespace(String text) {
        int index = 0;
        while (index < text.length() && Character.isWhitespace(text.charAt(index))) index++;
        return index;
    }

    private static int trailingWhitespace(String text) {
        int index = text.length();
        while (index > 0 && Character.isWhitespace(text.charAt(index - 1))) index--;
        return index;
    }

    @Nullable
    private String lookup(@Nullable String text) {
        if (text == null) return null;
        String trimmed = text.trim();
        if (trimmed.isEmpty() || originalValues.contains(trimmed)
                || ambiguousMappings.contains(trimmed)) {
            return null;
        }
        String original = mappings.get(trimmed);
        return original == null || original.equals(trimmed) ? null : original;
    }

    private boolean schedulePrefetch(String videoId) {
        if (videoId == null || !OriginalMetadataState.isVideoId(videoId)
                || RequestBackoff.isPaused() || !queuedVideoIds.add(videoId)) {
            return false;
        }
        final String loggedTitle = localizedTitles.get(videoId);
        final int queueSize = prefetchQueue.size();
        diagnostic("prefetch-queue", videoId,
                () -> "schedulePrefetch " + videoId + " title=" + preview(loggedTitle)
                        + " queueSize=" + queueSize);
        prefetchQueue.offer(videoId);
        startPrefetchWorker();
        return true;
    }

    private static synchronized void startPrefetchWorker() {
        if (prefetchWorkerStarted) return;
        prefetchWorkerStarted = true;
        Utils.runOnBackgroundThread(() -> {
            while (true) {
                String videoId = null;
                try {
                    videoId = INSTANCE.prefetchQueue.take();
                    if (RequestBackoff.isPaused()) {
                        INSTANCE.prefetchQueue.offer(videoId);
                        videoId = null;
                        Thread.sleep(Math.min(RequestBackoff.pauseRemainingMilliseconds() + 100,
                                1000));
                        continue;
                    }
                    INSTANCE.prefetchMapping(videoId);
                    Thread.sleep(PREFETCH_PACING_MILLISECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (Exception ex) {
                    Logger.printDebug(() -> "Original prefetch worker failure");
                } finally {
                    if (videoId != null) INSTANCE.queuedVideoIds.remove(videoId);
                }
            }
        });
    }

    private void prefetchMapping(String videoId) {
        pairWithOriginal(videoId, localizedTitles.get(videoId),
                localizedArtists.get(videoId), localizedAlbums.get(videoId));
    }

    private void pairWithOriginal(String videoId, @Nullable String localizedTitle,
                                  @Nullable String localizedArtist, @Nullable String localizedAlbum) {
        try {
            if (localizedTitle == null) localizedTitle = localizedTitles.get(videoId);
            if (localizedArtist == null) localizedArtist = localizedArtists.get(videoId);
            if (localizedAlbum == null) localizedAlbum = localizedAlbums.get(videoId);

            final boolean releaseNames = Settings.RESTORE_ORIGINAL_RELEASE_NAMES.get();
            OriginalVideo original = releaseNames
                    ? OriginalVideoRequest.fetch(videoId).get()
                    : OriginalVideoRequest.fetchTitleOnly(videoId).get();
            OriginalNames names = normalize(original, releaseNames);
            if (!names.hasNames()) return;

            originalByVideoId.put(videoId, names);
            final String loggedVideo = videoId;
            final String loggedLocalizedTitle = localizedTitle;
            final String loggedLocalizedArtist = localizedArtist;
            final String loggedLocalizedAlbum = localizedAlbum;
            final OriginalNames loggedNames = names;
            diagnostic("original-pair", videoId,
                    () -> "Original pair " + loggedVideo
                            + ": title=" + preview(loggedLocalizedTitle) + " -> " + preview(loggedNames.title())
                            + ", artist=" + preview(loggedLocalizedArtist) + " -> " + preview(loggedNames.artist())
                            + ", album=" + preview(loggedLocalizedAlbum) + " -> " + preview(loggedNames.album()));

            if (localizedTitle != null) {
                remember(localizedTitle, names.title());
            }
            if (localizedArtist != null && names.artist() != null) {
                remember(localizedArtist, names.artist());
                String[] localizedArtists = localizedArtist.split("\\s*,\\s*");
                String[] originalArtists = names.artist().split("\\s*,\\s*");
                if (localizedArtists.length == originalArtists.length && localizedArtists.length > 1) {
                    for (int i = 0; i < localizedArtists.length; i++) {
                        remember(localizedArtists[i], originalArtists[i]);
                    }
                }
            }
            if (localizedAlbum != null && names.album() != null) {
                remember(localizedAlbum, names.album());
            }
            final int mappingsSize = mappings.size();
            diagnostic("prefetch-done", videoId,
                    () -> "prefetchMapping finished " + videoId + " mappingsSize=" + mappingsSize
                            + " cachedRows=" + originalByVideoId.size());
            notifyMappingListeners();
        } catch (Exception ex) {
            final String loggedVideo = videoId;
            diagnostic("prefetch-failure", videoId,
                    () -> "Could not prefetch original metadata for " + loggedVideo);
        }
    }

    private static OriginalNames normalize(OriginalVideo original, boolean releaseNames) {
        String originalTitle = original.title();
        String originalArtist = original.author();
        String originalAlbum = null;
        if (releaseNames && original.description() != null) {
            ArtTrackMetadata artTrack = ArtTrackMetadata.parse(
                    original.videoId(), original.title(), original.description());
            if (artTrack != null) {
                originalTitle = artTrack.title();
                originalArtist = String.join(", ", artTrack.artists());
                originalAlbum = artTrack.album();
            }
        }
        if (originalTitle != null) {
            final int dash = originalTitle.lastIndexOf(" - ");
            if (dash > 0 && dash < originalTitle.length() - 3) {
                originalArtist = originalTitle.substring(0, dash).trim();
                originalTitle = originalTitle.substring(dash + 3).trim();
            }
        }
        if (originalArtist != null) {
            final int suffix = originalArtist.toLowerCase(Locale.ROOT).lastIndexOf(" - topic");
            if (suffix > 0) originalArtist = originalArtist.substring(0, suffix).trim();
        }
        return new OriginalNames(originalTitle, originalArtist, originalAlbum);
    }

    private static boolean isPlausibleName(String text) {
        if (text == null || text.isEmpty() || text.length() > MAX_CANDIDATE_LENGTH) return false;
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http") || lower.startsWith("/") || lower.contains("/vi/")) return false;
        if (lower.matches("[0-9:\\s.,/+-]+")) return false;
        if (lower.contains("panel_header") || lower.contains("theme|")
                || lower.startsWith("rdamv") || lower.equals("waeb")
                || lower.contains("播放次数") || lower.contains("views")) {
            return false;
        }
        if (OriginalMetadataState.isVideoId(text)) return false;
        return !COMMON_LABELS.contains(lower);
    }

    private static final Set<String> COMMON_LABELS = Set.of(
            "play", "shuffle", "more", "add to queue", "add to playlist", "download",
            "share", "like", "dislike", "subscribe", "up next", "next",
            "songs", "albums", "artists", "playlists", "search", "home", "library",
            "listens", "popular", "new releases", "recommended", "similar songs",
            "watch playlist", "radio", "mix", "queue", "lyrics", "credits",
            "play all", "shuffle all", "pause", "resume", "cancel", "done", "ok",
            "playlist", "album", "song", "artist", "single", "downloads", "history",
            "歌曲合辑", "全部播放", "随机播放", "播放全部", "播放", "合集", "专辑", "单曲",
            "歌手", "歌单", "已下载", "最近播放", "热门", "新发行", "推荐", "探索", "首页", "资料库");

}
