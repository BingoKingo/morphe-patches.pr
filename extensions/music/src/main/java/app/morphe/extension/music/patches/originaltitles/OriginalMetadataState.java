/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to Morphe contributions.
 */

package app.morphe.extension.music.patches.originaltitles;

import androidx.annotation.Nullable;

/** Tracks the authoritative track id and rejects stale metadata from a previous track. */
public final class OriginalMetadataState {

    private static final int VIDEO_ID_LENGTH = 11;

    public record Replacement(
            String videoId,
            @Nullable String title,
            @Nullable String artist,
            @Nullable String album,
            @Nullable String videoTitle,
            @Nullable String videoDescription
    ) {
        public boolean hasReleaseNames() {
            return title != null || artist != null || album != null;
        }

        public boolean hasOriginalTitle() {
            return videoTitle != null || videoDescription != null;
        }
    }

    public record BrowseName(String browseId, String localizedName, String originalName,
                             String sourceVideoId) {
    }

    private volatile String currentVideoId = "";
    private volatile String requestedVideoId = "";
    private volatile String loadedForVideoId = "";
    private volatile Replacement current;
    private volatile int requestId;
    private volatile int generation;
    private volatile String shownTitle = "";
    private volatile String shownArtist = "";
    private volatile String shownAlbum = "";
    private volatile String lastMediaId = "";

    /** Returns the new request id, or -1 if no new load is needed. */
    public synchronized int onBinding(@Nullable String mediaId, @Nullable String globalVideoId,
                                      @Nullable String title, @Nullable String artist,
                                      @Nullable String album) {
        lastMediaId = mediaId == null ? "" : mediaId;
        String resolved = resolveBindingVideoId(lastMediaId, globalVideoId == null ? "" : globalVideoId);
        if (resolved.isEmpty()) return -1;
        if (resolved.equals(currentVideoId) && resolved.equals(requestedVideoId)
                && equals(shownTitle, title) && equals(shownArtist, artist) && equals(shownAlbum, album)) {
            return -1;
        }
        currentVideoId = resolved;
        requestedVideoId = resolved;
        shownTitle = title == null ? "" : title;
        shownArtist = artist == null ? "" : artist;
        shownAlbum = album == null ? "" : album;
        current = null;
        generation++;
        return ++requestId;
    }

    public synchronized boolean publish(int id, Replacement replacement) {
        if (id != requestId || !replacement.videoId().equals(currentVideoId)) return false;
        current = replacement;
        loadedForVideoId = currentVideoId;
        return true;
    }

    @Nullable
    public Replacement getReplacementFor(String videoId) {
        Replacement replacement = current;
        if (replacement == null || !videoId.equals(currentVideoId)
                || !replacement.videoId().equals(videoId)) {
            return null;
        }
        return replacement;
    }

    @Nullable
    public Replacement getCurrentReplacement() {
        String videoId = currentVideoId;
        return videoId.isEmpty() ? null : getReplacementFor(videoId);
    }

    public synchronized int invalidateAll() {
        loadedForVideoId = "";
        requestedVideoId = "";
        unconfirmedReset();
        current = null;
        return ++requestId;
    }

    private void unconfirmedReset() {
        generation++;
    }

    public boolean needsLoad(String globalVideoId) {
        return isVideoId(globalVideoId) && !globalVideoId.equals(loadedForVideoId);
    }

    public String getCurrentVideoId() {
        return currentVideoId;
    }

    public int getRequestId() {
        return requestId;
    }

    public String getLastMediaId() {
        return lastMediaId;
    }

    public String getShownTitle() {
        return shownTitle;
    }

    public String getShownArtist() {
        return shownArtist;
    }

    public String getShownAlbum() {
        return shownAlbum;
    }

    public static String resolveBindingVideoId(String mediaId, String globalVideoId) {
        if (isVideoId(mediaId)) return mediaId;
        return isVideoId(globalVideoId) ? globalVideoId : "";
    }

    public static boolean isVideoId(@Nullable String id) {
        if (id == null || id.length() != VIDEO_ID_LENGTH) return false;
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_')) {
                return false;
            }
        }
        return true;
    }

    private static boolean equals(String oldValue, @Nullable String newValue) {
        return oldValue.equals(newValue == null ? "" : newValue);
    }
}
