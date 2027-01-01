/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to Morphe contributions.
 */

package app.morphe.extension.music.patches.originaltitles;

import android.media.MediaMetadata;
import android.os.Build;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;

import androidx.annotation.Nullable;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import app.morphe.extension.music.patches.innertube.InternalResponseStore;
import app.morphe.extension.music.settings.Settings;
import app.morphe.extension.music.patches.lyrics.session.LyricsNotificationRefresh;
import app.morphe.extension.music.shared.VideoInformation;
import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.patches.MediaSessionPatch;
import app.morphe.extension.shared.originaltitles.OriginalVideoRequest;
import app.morphe.extension.shared.requests.NetworkReconnect;

/** Transforms current MediaSession metadata to show original-language release names. */
public final class OriginalMetadataManager {

    private static final OriginalMetadataManager INSTANCE = new OriginalMetadataManager();

    private final OriginalMetadataState state = new OriginalMetadataState();
    private static volatile MediaMetadata lastAppMetadata;
    private static volatile String lastAppMetadataVideoId = "";
    private static volatile WeakReference<MediaSession> lastSession = new WeakReference<>(null);
    private static volatile long lastRefreshTime;
    private static volatile long lastNotificationRefreshTime;
    private static final int MAX_DIAGNOSTIC_LOGS_PER_CATEGORY = 24;
    private static final Set<String> loggedDiagnostics =
            Collections.newSetFromMap(Utils.createSizeRestrictedMap(500));
    private static final Map<String, Integer> diagnosticTotals =
            Collections.synchronizedMap(new LinkedHashMap<>());
    private static final Map<String, Integer> diagnosticLogs =
            Collections.synchronizedMap(new LinkedHashMap<>());

    private OriginalMetadataManager() {
        VideoInformation.addVideoIdListener(OriginalMetadataManager::onVideoIdChanged);
        NetworkReconnect.runWhenOnline(OriginalMetadataManager::onReconnected);
        ResponseTextRewriter.addMappingListener(OriginalMetadataManager::onMappingReady);
        OriginalVideoRequest.setInternalMetadataProvider(videoId ->
                InternalResponseStore.getOriginalVideo(videoId,
                        ResponseTextRewriter.getLocalizedTitle(videoId)));
        Logger.printDebug(() -> "Original titles registered internal response metadata provider");
    }

    public static OriginalMetadataState getState() {
        return INSTANCE.state;
    }

    /** Injection point before the app calls {@code MediaSession.setMetadata}. */
    public static MediaMetadata transformMetadata(MediaSession session,
                                                  @Nullable MediaMetadata metadata) {
        try {
            if (metadata == null) return null;
            MediaSessionPatch.onSetMetadata(session, metadata);
            if (session != null) lastSession = new WeakReference<>(session);
            onSetMetadata(metadata);
            final String videoId = INSTANCE.state.getCurrentVideoId();
            lastAppMetadata = metadata;
            lastAppMetadataVideoId = videoId;
            if (!videoId.isEmpty()) {
                ResponseTextRewriter.ensureOriginalFetched(videoId);
            }
            MediaMetadata replacement = buildReplacementMetadata(metadata, videoId);
            if (replacement != metadata) {
                Utils.runOnBackgroundThread(() -> {
                    try {
                        Thread.sleep(400);
                        refreshNotification(session, replacement);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                });
            }
            return replacement;
        } catch (Exception ex) {
            Logger.printException(() -> "transformMetadata failure", ex);
            return metadata;
        }
    }

    /** Injection point before MediaSession.setMetadata; reads only, never re-pushes metadata. */
    public static void onSetMetadata(MediaMetadata metadata) {
        try {
            if (metadata == null) return;
            String mediaId = metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_ID);
            String title = metadata.getString(MediaMetadata.METADATA_KEY_TITLE);
            String artist = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST);
            String album = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM);
            String resolved = OriginalMetadataState.resolveBindingVideoId(
                    mediaId == null ? "" : mediaId, VideoInformation.getVideoId());
            INSTANCE.state.onBinding(mediaId, VideoInformation.getVideoId(), title, artist, album);
            ResponseTextRewriter.seedFromMediaSession(resolved, title, artist, album);
        } catch (Exception ex) {
            Logger.printException(() -> "onSetMetadata failure", ex);
        }
    }

    private static MediaMetadata buildReplacementMetadata(MediaMetadata metadata, String videoId) {
        if (!isEnabled()) return metadata;
        ResponseTextRewriter.OriginalNames names =
                videoId.isEmpty() ? null : ResponseTextRewriter.getInstance().getOriginalNames(videoId);

        String title = metadata.getString(MediaMetadata.METADATA_KEY_TITLE);
        String displayTitle = metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
        String artist = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST);
        String displaySubtitle = metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
        String album = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM);
        String description = metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION);

        String newTitle = replaceTitle(title, names);
        String newDisplayTitle = replaceTitle(displayTitle, names);
        String newArtist = replaceArtist(artist, names);
        String newDisplaySubtitle = replaceSubtitle(displaySubtitle,
                videoId.isEmpty() ? null : videoId, names);
        String newAlbum = replaceAlbum(album, names);
        String newDescription = ResponseTextRewriter.rewriteText(description);

        if (equals(title, newTitle) && equals(displayTitle, newDisplayTitle)
                && equals(artist, newArtist) && equals(displaySubtitle, newDisplaySubtitle)
                && equals(album, newAlbum) && equals(description, newDescription)) {
            return metadata;
        }
        MediaMetadata.Builder builder = new MediaMetadata.Builder(metadata);
        if (newTitle != null) builder.putString(MediaMetadata.METADATA_KEY_TITLE, newTitle);
        if (newDisplayTitle != null) {
            builder.putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, newDisplayTitle);
        }
        if (newArtist != null) builder.putString(MediaMetadata.METADATA_KEY_ARTIST, newArtist);
        if (newDisplaySubtitle != null) {
            builder.putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, newDisplaySubtitle);
        }
        if (newAlbum != null) builder.putString(MediaMetadata.METADATA_KEY_ALBUM, newAlbum);
        if (newDescription != null) {
            builder.putString(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION, newDescription);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setBitmapDimensionLimit(Integer.MAX_VALUE);
        }
        return builder.build();
    }

    @Nullable
    private static String replaceTitle(@Nullable String localized,
                                       @Nullable ResponseTextRewriter.OriginalNames names) {
        if (localized == null || localized.isEmpty()) return null;
        if (names != null && names.title() != null && !names.title().equals(localized)) {
            return names.title();
        }
        return ResponseTextRewriter.rewriteText(localized);
    }

    @Nullable
    private static String replaceArtist(@Nullable String localized,
                                        @Nullable ResponseTextRewriter.OriginalNames names) {
        if (localized == null || localized.isEmpty()) return null;
        if (names != null && names.artist() != null && !isAlbumArtistOnly(localized, names.artist())) {
            if (!names.artist().equals(localized)) return names.artist();
        }
        return ResponseTextRewriter.rewriteText(localized);
    }

    @Nullable
    private static String replaceSubtitle(@Nullable String localized, @Nullable String videoId,
                                          @Nullable ResponseTextRewriter.OriginalNames names) {
        if (localized == null || localized.isEmpty()) return null;
        String rewritten = ResponseTextRewriter.rewriteTextWithNames(localized, videoId, names);
        if (rewritten != null) return rewritten;
        if (localized.contains("•") || localized.contains("·")) return null;
        return replaceArtist(localized, names);
    }

    private static boolean isAlbumArtistOnly(String localized, String originalArtist) {
        return localized.length() < 3 && originalArtist.length() > 20;
    }

    @Nullable
    private static String replaceAlbum(@Nullable String localized,
                                       @Nullable ResponseTextRewriter.OriginalNames names) {
        if (localized == null || localized.isEmpty()) return null;
        if (names != null && names.album() != null && !names.album().equals(localized)) {
            return names.album();
        }
        return ResponseTextRewriter.rewriteText(localized);
    }

    private static void onMappingReady() {
        final long now = System.currentTimeMillis();
        if (now - lastRefreshTime < 250) return;
        lastRefreshTime = now;
        diagnostic("mapping-listener", String.valueOf(now / 1000),
                () -> "onMappingReady refreshShownSession scheduled");
        Utils.runOnBackgroundThread(OriginalMetadataManager::refreshShownSession);
        Utils.runOnMainThread(OriginalTitlesUi::refreshAll);
    }

    private static void refreshShownSession() {
        try {
            MediaSession session = lastSession.get();
            if (session == null) session = MediaSessionPatch.getSession();
            if (session == null || !isEnabled()) return;
            refreshCurrentMetadata(session);
        } catch (Exception ex) {
            Logger.printException(() -> "refreshShownSession failure", ex);
        }
    }

    private static void refreshCurrentMetadata(MediaSession session) {
        MediaMetadata appMetadata = lastAppMetadata;
        if (appMetadata == null) return;
        String videoId = lastAppMetadataVideoId;
        if (videoId.isEmpty() || !videoId.equals(INSTANCE.state.getCurrentVideoId())) return;
        MediaController controller = session.getController();
        if (controller == null) return;
        MediaMetadata shown = controller.getMetadata();
        if (shown == null) return;
        if (!sameShownTrack(shown, appMetadata)) return;
        MediaMetadata desired = buildReplacementMetadata(appMetadata, videoId);
        if (desired == appMetadata) return;
        if (equals(shown.getString(MediaMetadata.METADATA_KEY_TITLE),
                desired.getString(MediaMetadata.METADATA_KEY_TITLE))
                && equals(shown.getString(MediaMetadata.METADATA_KEY_ARTIST),
                desired.getString(MediaMetadata.METADATA_KEY_ARTIST))
                && equals(shown.getString(MediaMetadata.METADATA_KEY_ALBUM),
                desired.getString(MediaMetadata.METADATA_KEY_ALBUM))) {
            refreshNotification(session, desired);
            return;
        }
        session.setMetadata(desired);
        refreshNotification(session, desired);
    }

    private static void refreshNotification(MediaSession session, MediaMetadata metadata) {
        if (Settings.LYRICS_ENABLED.get() && Settings.LYRICS_MEDIASESSION.get()) return;
        final long now = System.currentTimeMillis();
        if (now - lastNotificationRefreshTime < 250) return;
        lastNotificationRefreshTime = now;
        String title = metadata.getString(MediaMetadata.METADATA_KEY_TITLE);
        String artist = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST);
        if (title != null) {
            Logger.printDebug(() -> "OriginalTitles refreshing notification title=" + title);
            LyricsNotificationRefresh.refresh(session, title, artist);
        }
    }

    /** Injection point before MediaSession.setPlaybackState, used to re-apply the title. */
    public static void onSetPlaybackState(@Nullable PlaybackState state) {
        try {
            if (state == null || !isEnabled()) return;
            Utils.runOnBackgroundThread(() -> {
                try {
                    Thread.sleep(150);
                    refreshShownSession();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                } catch (Exception ex) {
                    Logger.printDebug(() -> "onSetPlaybackState refresh failure", ex);
                }
            });
        } catch (Exception ex) {
            Logger.printDebug(() -> "onSetPlaybackState failure", ex);
        }
    }

    private static boolean sameShownTrack(MediaMetadata shown, MediaMetadata appMetadata) {
        return equals(shown.getString(MediaMetadata.METADATA_KEY_TITLE),
                appMetadata.getString(MediaMetadata.METADATA_KEY_TITLE))
                || equals(shown.getString(MediaMetadata.METADATA_KEY_TITLE),
                ResponseTextRewriter.rewriteText(appMetadata.getString(
                        MediaMetadata.METADATA_KEY_TITLE)));
    }

    private static boolean isEnabled() {
        return Settings.RESTORE_ORIGINAL_RELEASE_NAMES.get()
                || Settings.RESTORE_ORIGINAL_TITLES.get();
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
    }

    private static boolean equals(@Nullable String first, @Nullable String second) {
        return first == null ? second == null : first.equals(second);
    }

    /** Injection point called when the player hook reports a new video id. */
    public static void onVideoIdChanged(String videoId) {
        try {
            INSTANCE.handleVideoIdChange(videoId);
        } catch (Exception ex) {
            Logger.printException(() -> "onVideoIdChanged failure", ex);
        }
    }

    public static void reloadAfterSettingsChange() {
        try {
            INSTANCE.state.invalidateAll();
            ResponseTextRewriter.getInstance().clearMappings();
            lastAppMetadata = null;
        } catch (Exception ex) {
            Logger.printException(() -> "reloadAfterSettingsChange failure", ex);
        }
    }

    private void handleVideoIdChange(String videoId) {
        state.onBinding("", videoId, null, null, null);
    }

    private static void onReconnected() {
        OriginalVideoRequest.retryFailedNow();
    }
}
