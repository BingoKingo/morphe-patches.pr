/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to Morphe contributions.
 */

package app.morphe.extension.music.patches.innertube;

import androidx.annotation.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.originaltitles.OriginalVideoRequest.OriginalVideo;

/**
 * Keeps the player and watch-next responses the app receives, so other features can reuse them
 * instead of making the same YouTube requests again.
 */
@SuppressWarnings("unused")
public final class InternalResponseStore {

    private static final int MAX_ENTRIES = 48;
    private static final int MAX_DEPTH = 12;
    private static final int WATCH_NEXT_CURRENT_VIDEO_ENDPOINT = 9;
    private static final int NAVIGATION_WATCH_ENDPOINT = 48687757;
    private static final int NAVIGATION_BROWSE_ENDPOINT = 48687626;
    private static final int WATCH_ENDPOINT_VIDEO_ID = 1;
    private static final int BROWSE_ENDPOINT_BROWSE_ID = 2;
    private static final int PLAYER_VIDEO_DETAILS = 11;
    private static final int VIDEO_DETAILS_VIDEO_ID = 1;
    private static final String LYRICS_BROWSE_PREFIX = "MPLYt";
    private static final String LYRICS_PAGE_TYPE = "MUSIC_PAGE_TYPE_TRACK_LYRICS";

    private static final Map<String, byte[]> playerResponses =
            Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, byte[]> eldest) {
                    return size() > MAX_ENTRIES;
                }
            });
    private static final Map<String, byte[]> watchNextResponses =
            Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, byte[]> eldest) {
                    return size() > MAX_ENTRIES;
                }
            });
    private static final Map<String, String> lyricsBrowseIds =
            Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > MAX_ENTRIES;
                }
            });
    private static final Map<String, byte[]> lyricsElementBuffers =
            Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, byte[]> eldest) {
                    return size() > MAX_ENTRIES;
                }
            });
    private static final Map<String, InternalLyrics> internalLyricsCache =
            Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, InternalLyrics> eldest) {
                    return size() > MAX_ENTRIES;
                }
            });

    public record CaptionTrackData(String baseUrl, String languageCode, String vssId,
                                   String kind, boolean isTranslatable) {
    }

    public record CaptionsData(List<CaptionTrackData> tracks) {
    }

    public record TimedLine(String text, long startMs, long endMs) {
    }

    public record InternalLyrics(List<TimedLine> lines, boolean synced,
                                 @Nullable String sourceMessage) {
    }

    private record Field(int number, int wireType, int start, int valueStart, int end, long varint) {
        boolean isMessage() {
            return wireType == 2;
        }
    }

    private InternalResponseStore() {
    }

    /** Filled by the patch with the WatchNextResponse serialization of the app's proto class. */
    @Nullable
    public static byte[] serializeMessage(@Nullable Object message) {
        return null;
    }

    /** Filled by the patch with the PlayerResponse serialization of the app's proto class. */
    @Nullable
    public static byte[] serializePlayerResponse(@Nullable Object message) {
        return null;
    }

    /** Injection point for raw player response bytes parsed by the app. */
    public static void capturePlayerResponse(@Nullable byte[] response) {
        storePlayerResponse(response);
    }

    /** Injection point for a player response proto held by the app's player response model. */
    public static void capturePlayerResponseObject(@Nullable Object response) {
        if (response == null) {
            Logger.printDebug(() -> "Ignored null internal player response object");
            return;
        }
        try {
            storePlayerResponse(serializePlayerResponse(response));
        } catch (Exception ex) {
            Logger.printDebug(() -> "Could not serialize internal player response", ex);
        }
    }

    private static void storePlayerResponse(@Nullable byte[] response) {
        if (response == null || response.length == 0) {
            Logger.printDebug(() -> "Ignored empty internal player response");
            return;
        }
        try {
            String videoId = playerVideoId(response);
            if (videoId.isEmpty()) {
                Logger.printDebug(() -> "Internal player response has no video id ("
                        + response.length + " bytes)");
                return;
            }
            byte[] existing = playerResponses.get(videoId);
            if (existing != null && Arrays.equals(existing, response)) return;
            playerResponses.put(videoId, response);
            Logger.printDebug(() -> "Internal player response captured for " + videoId
                    + " (" + response.length + " bytes)");
        } catch (Exception ex) {
            Logger.printDebug(() -> "Could not capture internal player response", ex);
        }
    }

    /** Injection point for the WatchNextResponse before the app builds its model. */
    public static void captureWatchNextResponse(@Nullable Object response) {
        if (response == null) {
            Logger.printDebug(() -> "Ignored null internal watch-next response");
            return;
        }
        try {
            captureWatchNextResponseBytes(serializeMessage(response));
        } catch (Exception ex) {
            Logger.printDebug(() -> "Could not capture internal watch-next response", ex);
        }
    }

    static void captureWatchNextResponseBytes(@Nullable byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            Logger.printDebug(() -> "Ignored empty internal watch-next response");
            return;
        }
        try {
            String videoId = watchNextVideoId(bytes);
            if (videoId.isEmpty()) {
                Logger.printDebug(() -> "Internal watch-next response has no video id ("
                        + bytes.length + " bytes)");
                return;
            }
            byte[] existing = watchNextResponses.get(videoId);
            if (existing != null) {
                if (Arrays.equals(existing, bytes)) return;
                boolean existingHasLyrics = hasLyricsIndicators(existing);
                boolean newHasLyrics = hasLyricsIndicators(bytes);
                if (!newHasLyrics
                        && (existingHasLyrics || existing.length > bytes.length * 2)) {
                    Logger.printDebug(() -> "Keeping richer internal watch-next response for "
                            + videoId + " (existing=" + existing.length
                            + ", incoming=" + bytes.length + ")");
                    return;
                }
            }
            watchNextResponses.put(videoId, bytes);
            lyricsBrowseIds.remove(videoId);
            internalLyricsCache.remove(videoId);
            Logger.printDebug(() -> "Internal watch-next response captured for " + videoId
                    + " (" + bytes.length + " bytes)");
        } catch (Exception ex) {
            Logger.printDebug(() -> "Could not capture internal watch-next response", ex);
        }
    }

    @Nullable
    public static byte[] getPlayerResponseBytes(@Nullable String videoId) {
        if (videoId == null || videoId.isEmpty()) {
            Logger.printDebug(() -> "Internal player response requested without a video id");
            return null;
        }
        byte[] response = playerResponses.get(videoId);
        if (response == null) {
            Logger.printDebug(() -> "No internal player response cached for " + videoId);
        }
        return response;
    }

    @Nullable
    public static byte[] getWatchNextResponseBytes(@Nullable String videoId) {
        if (videoId == null || videoId.isEmpty()) {
            Logger.printDebug(() -> "Internal watch-next response requested without a video id");
            return null;
        }
        byte[] response = watchNextResponses.get(videoId);
        if (response == null) {
            Logger.printDebug(() -> "No internal watch-next response cached for " + videoId);
        }
        return response;
    }

    @Nullable
    public static OriginalVideo getOriginalVideo(@Nullable String videoId,
                                                 @Nullable String localizedTitle) {
        byte[] response = getPlayerResponseBytes(videoId);
        if (response == null) return null;
        try {
            app.morphe.extension.shared.innertube.PlayerResponseOuterClass.PlayerResponse player =
                    app.morphe.extension.shared.innertube.PlayerResponseOuterClass.PlayerResponse
                            .parseFrom(response);
            if (!player.hasVideoDetails()) {
                Logger.printDebug(() -> "Internal player response has no video details for " + videoId);
                return null;
            }
            app.morphe.extension.shared.innertube.PlayerResponseOuterClass.VideoDetails details =
                    player.getVideoDetails();
            String title = details.getTitle();
            String author = details.getOwnerChannelName();
            String description = details.getShortDescription();
            if (title == null || title.isEmpty()) {
                Logger.printDebug(() -> "Internal player response has no title for " + videoId);
                return null;
            }
            if (title.equals(localizedTitle)) {
                Logger.printDebug(() -> "Internal title matches displayed title for " + videoId);
                return null;
            }
            final String resolvedAuthor = author.isEmpty() ? null : author;
            final String resolvedDescription = description.isEmpty() ? null : description;
            Logger.printDebug(() -> "Reusing internal player metadata for " + videoId
                    + ": titleLength=" + title.length()
                    + " authorLength=" + (resolvedAuthor == null ? 0 : resolvedAuthor.length())
                    + " descriptionLength=" + (resolvedDescription == null ? 0 : resolvedDescription.length()));
            return new OriginalVideo(videoId, title, resolvedAuthor, resolvedDescription);
        } catch (Exception ex) {
            Logger.printDebug(() -> "Could not parse internal player metadata for " + videoId, ex);
            return null;
        }
    }

    @Nullable
    public static CaptionsData getCaptions(@Nullable String videoId) {
        byte[] response = getPlayerResponseBytes(videoId);
        if (response == null) return null;
        try {
            app.morphe.extension.shared.innertube.PlayerResponseOuterClass.PlayerResponse player =
                    app.morphe.extension.shared.innertube.PlayerResponseOuterClass.PlayerResponse
                            .parseFrom(response);
            if (!player.hasCaptions()) {
                Logger.printDebug(() -> "Internal player response has no captions for " + videoId);
                return null;
            }
            List<app.morphe.extension.shared.innertube.PlayerResponseOuterClass.CaptionTrack> tracks =
                    player.getCaptions().getPlayerCaptionsTracklistRenderer().getCaptionTracksList();
            if (tracks.isEmpty()) {
                Logger.printDebug(() -> "Internal player response has empty caption tracks for " + videoId);
                return null;
            }
            List<CaptionTrackData> result = new ArrayList<>(tracks.size());
            for (app.morphe.extension.shared.innertube.PlayerResponseOuterClass.CaptionTrack track : tracks) {
                String baseUrl = track.getBaseUrl();
                if (baseUrl.isEmpty()) continue;
                result.add(new CaptionTrackData(baseUrl, track.getLanguageCode(),
                        track.getVssId(), track.getKind(),
                        !track.hasIsTranslatable() || track.getIsTranslatable()));
            }
            if (result.isEmpty()) {
                Logger.printDebug(() -> "Internal captions have no usable base URLs for " + videoId
                        + ": tracks=" + tracks.size());
                return null;
            }
            Logger.printDebug(() -> "Reusing internal captions for " + videoId
                    + ": tracks=" + result.size());
            return new CaptionsData(result);
        } catch (Exception ex) {
            Logger.printDebug(() -> "Could not parse internal captions for " + videoId, ex);
            return null;
        }
    }

    @Nullable
    public static String getLyricsBrowseId(@Nullable String videoId) {
        if (videoId == null || videoId.isEmpty()) {
            Logger.printDebug(() -> "Internal lyrics browse id requested without a video id");
            return null;
        }
        String cached = lyricsBrowseIds.get(videoId);
        if (cached != null) return cached;
        byte[] response = getWatchNextResponseBytes(videoId);
        if (response == null) return null;
        try {
            String browseId = findLyricsBrowseId(response, 0);
            final boolean rawFallback;
            if (browseId == null) {
                browseId = findRawLyricsBrowseId(response);
                rawFallback = browseId != null;
            } else {
                rawFallback = false;
            }
            if (browseId != null) {
                final String foundBrowseId = browseId;
                lyricsBrowseIds.put(videoId, foundBrowseId);
                Logger.printDebug(() -> (rawFallback
                        ? "Reusing raw internal lyrics browse id for "
                        : "Reusing internal lyrics browse id for ")
                        + videoId + ": " + foundBrowseId);
            } else {
                final boolean hasMplyt = indexOfAscii(response, LYRICS_BROWSE_PREFIX) >= 0;
                final boolean hasPageType = indexOfAscii(response, LYRICS_PAGE_TYPE) >= 0;
                Logger.printDebug(() -> "No internal lyrics browse id found for " + videoId
                        + " (watch-next bytes=" + response.length
                        + ", hasMplyt=" + hasMplyt
                        + ", hasLyricsPageType=" + hasPageType + ")");
            }
            return browseId;
        } catch (Exception ex) {
            Logger.printDebug(() -> "Could not parse internal watch-next response for " + videoId, ex);
            return null;
        }
    }

    @Nullable
    static String findLyricsBrowseId(byte[] message, int depth) {
        if (depth > MAX_DEPTH) return null;
        List<Field> fields;
        try {
            fields = parse(message);
        } catch (Exception ex) {
            return null;
        }
        for (Field field : fields) {
            if (!field.isMessage()) continue;
            byte[] nested = value(message, field);
            if (field.number == NAVIGATION_BROWSE_ENDPOINT) {
                try {
                    String browseId = stringField(nested, BROWSE_ENDPOINT_BROWSE_ID);
                    if (!browseId.isEmpty()
                            && (browseId.startsWith(LYRICS_BROWSE_PREFIX)
                            || indexOfAscii(nested, LYRICS_PAGE_TYPE) >= 0)) {
                        return browseId;
                    }
                } catch (Exception ignored) {
                    // Not a navigation endpoint message; keep searching the other fields.
                }
            }
            try {
                String found = findLyricsBrowseId(nested, depth + 1);
                if (found != null) return found;
            } catch (Exception ignored) {
                // Plain strings and other non-message fields land here; they must not abort
                // the search for the lyrics tab deeper in the response.
            }
        }
        return null;
    }

    @Nullable
    static String findRawLyricsBrowseId(@Nullable byte[] response) {
        if (response == null) return null;
        int start = indexOfAscii(response, LYRICS_BROWSE_PREFIX);
        if (start < 0) return null;
        int end = start + LYRICS_BROWSE_PREFIX.length();
        while (end < response.length && end - start < 128) {
            char c = (char) (response[end] & 0xFF);
            boolean browseIdChar = (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '-' || c == '_';
            if (!browseIdChar) break;
            end++;
        }
        if (end == start + LYRICS_BROWSE_PREFIX.length()) return null;
        return new String(response, start, end - start, StandardCharsets.UTF_8);
    }

    private static boolean hasLyricsIndicators(byte[] response) {
        return indexOfAscii(response, LYRICS_BROWSE_PREFIX) >= 0
                || indexOfAscii(response, LYRICS_PAGE_TYPE) >= 0;
    }

    private static int indexOfAscii(byte[] data, String value) {
        final int limit = data.length - value.length();
        for (int i = 0; i <= limit; i++) {
            int j = 0;
            while (j < value.length() && data[i + j] == (byte) value.charAt(j)) {
                j++;
            }
            if (j == value.length()) return i;
        }
        return -1;
    }

    /** Captures the timed-lyrics element buffer seen while the app builds its lyrics panel. */
    public static void captureLyricsElement(@Nullable String videoId, @Nullable byte[] buffer) {
        if (videoId == null || videoId.isEmpty() || buffer == null || buffer.length == 0) {
            Logger.printDebug(() -> "Ignored internal lyrics element capture: videoId=" + videoId
                    + ", bufferBytes=" + (buffer == null ? 0 : buffer.length));
            return;
        }
        try {
            byte[] existing = lyricsElementBuffers.get(videoId);
            if (existing != null && existing.length >= buffer.length) {
                Logger.printDebug(() -> "Keeping larger internal lyrics element for " + videoId
                        + " (existing=" + existing.length
                        + ", incoming=" + buffer.length + ")");
                return;
            }
            byte[] copy = Arrays.copyOf(buffer, buffer.length);
            lyricsElementBuffers.put(videoId, copy);
            internalLyricsCache.remove(videoId);
            Logger.printDebug(() -> "Internal lyrics element captured for " + videoId
                    + " (" + copy.length + " bytes)");
        } catch (Exception ex) {
            Logger.printDebug(() -> "Could not capture internal lyrics element", ex);
        }
    }

    @Nullable
    public static InternalLyrics getInternalLyrics(@Nullable String videoId) {
        if (videoId == null || videoId.isEmpty()) {
            Logger.printDebug(() -> "Internal timed lyrics requested without a video id");
            return null;
        }
        InternalLyrics cached = internalLyricsCache.get(videoId);
        if (cached != null) return cached;
        byte[] element = lyricsElementBuffers.get(videoId);
        InternalLyrics result = findTimedLyrics(element);
        byte[] watchNext = null;
        if (result == null) {
            watchNext = getWatchNextResponseBytes(videoId);
            result = findTimedLyrics(watchNext);
        }
        if (result != null && !result.lines().isEmpty()) {
            final InternalLyrics found = result;
            internalLyricsCache.put(videoId, found);
            Logger.printDebug(() -> "Reusing internal lyrics for " + videoId
                    + ": lines=" + found.lines().size() + " synced=" + found.synced());
        } else {
            final int elementBytes = element == null ? 0 : element.length;
            final int watchNextBytes = watchNext == null ? 0 : watchNext.length;
            Logger.printDebug(() -> "No internal timed lyrics for " + videoId
                    + " (elementBytes=" + elementBytes
                    + ", watchNextBytes=" + watchNextBytes + ")");
        }
        return result;
    }

    private record Node(byte[] bytes, int depth) {
    }

    @Nullable
    private static InternalLyrics findTimedLyrics(@Nullable byte[] root) {
        if (root == null || root.length == 0) return null;
        ArrayDeque<Node> queue = new ArrayDeque<>();
        queue.add(new Node(root, 0));
        InternalLyrics best = null;
        int bestScore = -1;
        int visited = 0;
        while (!queue.isEmpty() && visited++ < 10000) {
            Node node = queue.removeFirst();
            List<Field> fields = tryParse(node.bytes());
            if (fields == null) continue;
            String source = sourceMessage(node.bytes(), fields);
            Map<Integer, List<byte[]>> groups = new LinkedHashMap<>();
            for (Field field : fields) {
                if (!field.isMessage()) continue;
                byte[] child = value(node.bytes(), field);
                groups.computeIfAbsent(field.number, ignored -> new ArrayList<>()).add(child);
                if (node.depth() < MAX_DEPTH && child.length >= 2) {
                    queue.addLast(new Node(child, node.depth() + 1));
                }
            }
            for (List<byte[]> entries : groups.values()) {
                if (entries.size() < 3) continue;
                InternalLyrics candidate = parseTimedGroup(entries, source, true);
                if (candidate == null && source != null) {
                    candidate = parseTimedGroup(entries, source, false);
                }
                if (candidate == null) continue;
                int score = candidate.lines().size() * 10 + (candidate.synced() ? 5 : 0);
                if (score > bestScore) {
                    bestScore = score;
                    best = candidate;
                }
            }
        }
        return best;
    }

    @Nullable
    private static InternalLyrics parseTimedGroup(List<byte[]> entries, @Nullable String source,
                                                  boolean requireCue) {
        List<TimedLine> lines = new ArrayList<>(entries.size());
        long lastStart = -1;
        boolean allCued = true;
        for (byte[] entry : entries) {
            List<Field> fields = tryParse(entry);
            if (fields == null) return null;
            String text = null;
            long[] cue = null;
            for (Field field : fields) {
                if (!field.isMessage()) continue;
                byte[] child = value(entry, field);
                String printable = asPrintableText(child);
                if (printable != null && text == null) {
                    text = printable;
                    continue;
                }
                long[] parsedCue = parseCue(child);
                if (parsedCue != null && cue == null) cue = parsedCue;
            }
            if (text == null) return null;
            String trimmed = text.trim();
            if (trimmed.isEmpty() || trimmed.length() > 500) return null;
            long start = -1;
            long end = -1;
            if (cue != null) {
                start = cue[0];
                end = cue[1];
                if (start < 0 || end < start || end - start > 600_000 || start < lastStart) {
                    return null;
                }
                lastStart = start;
            } else {
                if (requireCue) return null;
                allCued = false;
            }
            lines.add(new TimedLine(trimmed, start, end));
        }
        if (lines.size() < 3) return null;
        return new InternalLyrics(List.copyOf(lines), requireCue && allCued, source);
    }

    @Nullable
    private static long[] parseCue(byte[] bytes) {
        List<Field> fields = tryParse(bytes);
        if (fields == null) return null;
        List<Long> varints = new ArrayList<>(2);
        List<Long> numbers = new ArrayList<>(2);
        for (Field field : fields) {
            if (field.wireType == 0) {
                varints.add(field.varint);
            } else if (field.isMessage()) {
                String text = asPrintableText(value(bytes, field));
                if (text != null) {
                    try {
                        numbers.add(Long.parseLong(text.trim()));
                    } catch (NumberFormatException ignored) {
                        // Not a numeric cue bound.
                    }
                }
            }
        }
        List<Long> values = varints.size() >= 2 ? varints : numbers;
        if (values.size() < 2) return null;
        long start = values.get(0);
        long end = values.get(1);
        if (start < 0 || end < start || end - start > 600_000) return null;
        return new long[]{start, end};
    }

    @Nullable
    private static String sourceMessage(byte[] message, List<Field> fields) {
        for (Field field : fields) {
            if (!field.isMessage()) continue;
            String text = asPrintableText(value(message, field));
            if (text != null && text.trim().startsWith("Source:")) {
                return text.trim();
            }
        }
        return null;
    }

    @Nullable
    private static String asPrintableText(byte[] bytes) {
        if (bytes.length == 0 || bytes.length > 8192) return null;
        String text = new String(bytes, StandardCharsets.UTF_8);
        if (text.indexOf('\uFFFD') >= 0) return null;
        boolean hasLetterOrDigit = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x20 && c != '\n' && c != '\r' && c != '\t') return null;
            if (Character.isLetterOrDigit(c)) hasLetterOrDigit = true;
        }
        return hasLetterOrDigit ? text : null;
    }

    @Nullable
    private static List<Field> tryParse(byte[] data) {
        if (data == null) return null;
        try {
            return parse(data);
        } catch (Exception ex) {
            return null;
        }
    }

    private static String watchNextVideoId(byte[] response) {
        byte[] endpoint = bytesField(response, WATCH_NEXT_CURRENT_VIDEO_ENDPOINT);
        byte[] watchEndpoint = bytesField(endpoint, NAVIGATION_WATCH_ENDPOINT);
        return stringField(watchEndpoint, WATCH_ENDPOINT_VIDEO_ID);
    }

    private static String playerVideoId(byte[] response) {
        String videoId = stringField(bytesField(response, PLAYER_VIDEO_DETAILS),
                VIDEO_DETAILS_VIDEO_ID);
        if (!videoId.isEmpty()) return videoId;
        try {
            return app.morphe.extension.shared.innertube.PlayerResponseOuterClass.PlayerResponse
                    .parseFrom(response).getVideoDetails().getVideoId();
        } catch (Exception ex) {
            Logger.printDebug(() -> "Could not parse internal player response video id "
                    + "with generated proto", ex);
            return "";
        }
    }

    @Nullable
    private static byte[] bytesField(@Nullable byte[] message, int number) {
        if (message == null) return null;
        for (Field field : parse(message)) {
            if (field.number == number && field.isMessage()) return value(message, field);
        }
        return null;
    }

    private static String stringField(@Nullable byte[] message, int number) {
        byte[] value = bytesField(message, number);
        return value == null ? "" : new String(value, StandardCharsets.UTF_8);
    }

    private static byte[] value(byte[] data, Field field) {
        byte[] value = new byte[field.end - field.valueStart];
        System.arraycopy(data, field.valueStart, value, 0, value.length);
        return value;
    }

    private static List<Field> parse(byte[] data) {
        List<Field> fields = new ArrayList<>();
        int[] position = {0};
        final int end = data.length;
        while (position[0] < end) {
            final int start = position[0];
            long key = readVarint(data, position, end);
            int number = (int) (key >>> 3);
            int wireType = (int) (key & 7);
            if (number <= 0) throw new IllegalArgumentException("Invalid protobuf field");
            switch (wireType) {
                case 0 -> {
                    int valueStart = position[0];
                    long value = readVarint(data, position, end);
                    fields.add(new Field(number, wireType, start, valueStart, position[0], value));
                }
                case 1 -> skip(data, position, end, 8);
                case 2 -> {
                    long length = readVarint(data, position, end);
                    int valueStart = position[0];
                    if (length < 0 || length > end - valueStart) {
                        throw new IllegalArgumentException("Truncated protobuf field");
                    }
                    position[0] = valueStart + (int) length;
                    fields.add(new Field(number, wireType, start, valueStart, position[0], 0));
                }
                case 5 -> skip(data, position, end, 4);
                default -> throw new IllegalArgumentException("Unsupported protobuf wire type");
            }
        }
        return fields;
    }

    private static void skip(byte[] data, int[] position, int end, int length) {
        if (length > end - position[0]) throw new IllegalArgumentException("Truncated protobuf field");
        position[0] += length;
    }

    private static long readVarint(byte[] data, int[] position, int end) {
        long result = 0;
        for (int shift = 0; shift < 64; shift += 7) {
            if (position[0] >= end) throw new IllegalArgumentException("Truncated protobuf varint");
            int b = data[position[0]++] & 0xFF;
            result |= (long) (b & 0x7F) << shift;
            if ((b & 0x80) == 0) return result;
        }
        throw new IllegalArgumentException("Malformed protobuf varint");
    }
}
