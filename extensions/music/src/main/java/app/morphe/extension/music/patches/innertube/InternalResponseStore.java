/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to Morphe contributions.
 */

package app.morphe.extension.music.patches.innertube;

import androidx.annotation.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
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

    public record CaptionTrackData(String baseUrl, String languageCode, String vssId,
                                   String kind, boolean isTranslatable) {
    }

    public record CaptionsData(List<CaptionTrackData> tracks) {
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

    /** Injection point for raw player response bytes parsed by the app. */
    public static void capturePlayerResponse(@Nullable byte[] response) {
        if (response == null || response.length == 0) return;
        try {
            String videoId = playerVideoId(response);
            if (videoId.isEmpty()) return;
            playerResponses.put(videoId, response);
            Logger.printDebug(() -> "Internal player response captured for " + videoId
                    + " (" + response.length + " bytes)");
        } catch (Exception ex) {
            Logger.printDebug(() -> "Could not capture internal player response", ex);
        }
    }

    /** Injection point for the WatchNextResponse before the app builds its model. */
    public static void captureWatchNextResponse(@Nullable Object response) {
        if (response == null) return;
        try {
            byte[] bytes = serializeMessage(response);
            if (bytes == null || bytes.length == 0) return;
            String videoId = watchNextVideoId(bytes);
            if (videoId.isEmpty()) return;
            watchNextResponses.put(videoId, bytes);
            lyricsBrowseIds.remove(videoId);
            Logger.printDebug(() -> "Internal watch-next response captured for " + videoId
                    + " (" + bytes.length + " bytes)");
        } catch (Exception ex) {
            Logger.printDebug(() -> "Could not capture internal watch-next response", ex);
        }
    }

    @Nullable
    public static byte[] getPlayerResponseBytes(@Nullable String videoId) {
        if (videoId == null || videoId.isEmpty()) return null;
        return playerResponses.get(videoId);
    }

    @Nullable
    public static byte[] getWatchNextResponseBytes(@Nullable String videoId) {
        if (videoId == null || videoId.isEmpty()) return null;
        return watchNextResponses.get(videoId);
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
            if (!player.hasVideoDetails()) return null;
            app.morphe.extension.shared.innertube.PlayerResponseOuterClass.VideoDetails details =
                    player.getVideoDetails();
            String title = details.getTitle();
            String author = details.getOwnerChannelName();
            String description = details.getShortDescription();
            if (title == null || title.isEmpty()) return null;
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
            if (!player.hasCaptions()) return null;
            List<app.morphe.extension.shared.innertube.PlayerResponseOuterClass.CaptionTrack> tracks =
                    player.getCaptions().getPlayerCaptionsTracklistRenderer().getCaptionTracksList();
            if (tracks.isEmpty()) return null;
            List<CaptionTrackData> result = new ArrayList<>(tracks.size());
            for (app.morphe.extension.shared.innertube.PlayerResponseOuterClass.CaptionTrack track : tracks) {
                String baseUrl = track.getBaseUrl();
                if (baseUrl.isEmpty()) continue;
                result.add(new CaptionTrackData(baseUrl, track.getLanguageCode(),
                        track.getVssId(), track.getKind(),
                        !track.hasIsTranslatable() || track.getIsTranslatable()));
            }
            if (result.isEmpty()) return null;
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
        if (videoId == null || videoId.isEmpty()) return null;
        String cached = lyricsBrowseIds.get(videoId);
        if (cached != null) return cached;
        byte[] response = getWatchNextResponseBytes(videoId);
        if (response == null) return null;
        try {
            String browseId = findLyricsBrowseId(response, 0);
            if (browseId != null) {
                lyricsBrowseIds.put(videoId, browseId);
                Logger.printDebug(() -> "Reusing internal lyrics browse id for " + videoId
                        + ": " + browseId);
            }
            return browseId;
        } catch (Exception ex) {
            Logger.printDebug(() -> "Could not parse internal watch-next response for " + videoId, ex);
            return null;
        }
    }

    @Nullable
    private static String findLyricsBrowseId(byte[] message, int depth) {
        if (depth > MAX_DEPTH) return null;
        for (Field field : parse(message)) {
            if (!field.isMessage()) continue;
            if (field.number == NAVIGATION_BROWSE_ENDPOINT) {
                byte[] endpoint = value(message, field);
                String browseId = stringField(endpoint, BROWSE_ENDPOINT_BROWSE_ID);
                if (browseId.startsWith(LYRICS_BROWSE_PREFIX)) return browseId;
            }
            byte[] nested = value(message, field);
            String found = findLyricsBrowseId(nested, depth + 1);
            if (found != null) return found;
        }
        return null;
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
