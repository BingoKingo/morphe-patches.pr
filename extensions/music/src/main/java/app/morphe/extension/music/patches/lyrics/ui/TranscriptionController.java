/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.music.patches.lyrics.ui;

import static app.morphe.extension.shared.StringRef.str;

import android.content.Context;
import android.net.Uri;
import android.view.WindowManager;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import app.morphe.extension.music.patches.lyrics.LyricsManager;
import app.morphe.extension.music.patches.lyrics.derive.MlKitTranscription;
import app.morphe.extension.music.patches.lyrics.derive.OfflineTranscription;
import app.morphe.extension.music.patches.lyrics.derive.QuickLRCClient;
import app.morphe.extension.music.patches.lyrics.model.Lyrics;
import app.morphe.extension.music.patches.lyrics.model.TrackInfo;
import app.morphe.extension.music.settings.Settings;
import app.morphe.extension.music.shared.LocalMedia;
import app.morphe.extension.music.shared.VideoInformation;
import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.settings.preference.CustomDialogListPreference;
import app.morphe.extension.transcribe.TranscribeModelManager;
import app.morphe.extension.transcribe.TranscribeModelPack;
import app.morphe.extension.transcribe.TranscriptionLanguage;

/**
 * Owns transcription routing and runs: which route a track may take, asking for a language,
 * starting the on-device or QuickLRC run, and cancelling them. The lyrics panel only hosts
 * the views and the finished-lyrics state, and hears about progress through {@link Host}.
 */
final class TranscriptionController {

    /** What the panel needs to know when a run moves. */
    interface Host {
        /** Busy state changed; refresh the prompt and dialog button labels. */
        void onTranscriptionStateChanged();

        /** A run finished with lyrics to show or offer. */
        void onTranscriptionFinished(Lyrics result, TrackInfo track);

        /** The local pipeline reached a labelled stage (decoding, separating, …). */
        void onTranscriptionStage(String stage);

        /** Shows a transcription failure the way the panel shows its other errors. */
        void toastError(String message);
    }

    private final Host host;
    private int requestId;
    private boolean busy;

    TranscriptionController(Host host) {
        this.host = host;
    }

    boolean isBusy() {
        return busy;
    }

    /** @return If a run is in flight, by our flag or by either client's own bookkeeping. */
    boolean isRunning() {
        return busy || QuickLRCClient.isRunning() || OfflineTranscription.isRunning()
                || MlKitTranscription.isRunning();
    }

    /**
     * The one transcription route for this track. QuickLRC gates the whole feature; with the
     * on-device switch on, transcription always stays on this device (local files and online
     * audio alike) and never spends QuickLRC credits behind the user's back. With it off, only
     * the online QuickLRC request remains, and that needs a YouTube video id to ask about.
     * The sherpa packs are preferred; ML Kit is the final fallback when they are not installed.
     */
    boolean isLocalRoute(Context context) {
        if (!OfflineTranscription.isReady(context) && !MlKitTranscription.isRouteReady(context)) {
            return false;
        }
        return LocalMedia.isLocalUri(LyricsManager.getInstance().getCurrentMediaUri())
                || hasOnlineVideoId();
    }

    boolean canOfferQuickLrc() {
        return QuickLRCClient.isConfigured()
                && !Settings.LYRICS_LOCAL_TRANSCRIBE_ENABLED.get()
                && hasOnlineVideoId();
    }

    boolean canOffer(Context context) {
        return isLocalRoute(context) || canOfferQuickLrc();
    }

    private boolean hasOnlineVideoId() {
        if (LocalMedia.isLocalUri(LyricsManager.getInstance().getCurrentMediaUri())) {
            return false;
        }
        String videoId = VideoInformation.getVideoId();
        return videoId != null && !videoId.isEmpty();
    }

    /**
     * Entry point behind both affordances (the panel prompt and the search dialog button).
     * On the local route, lyrics that already have line timings are word-aligned in place
     * instead of being re-transcribed; only a track with nothing to show is transcribed
     * from its audio. Each asks for its own language list first. Existing lyrics text only
     * matters to the QuickLRC alignment request.
     *
     * @param alignTarget The current lyrics when they are line-timed and still have a
     *                    wordless line to align, else null.
     */
    void start(@Nullable String lyrics, @Nullable Lyrics alignTarget, Context context) {
        if (isLocalRoute(context)) {
            if (alignTarget != null && OfflineTranscription.isReady(context)) {
                showAlignmentLanguagePicker(context,
                        language -> startLocalAlign(alignTarget, language));
            } else {
                showLanguagePicker(context, this::startLocal);
            }
            return;
        }
        startQuickLrcFromEntry(lyrics);
    }

    /** Cancels any run and forgets its result, without telling the host. */
    void invalidate() {
        requestId++;
        busy = false;
        QuickLRCClient.cancel();
        OfflineTranscription.cancel();
        MlKitTranscription.cancel();
    }

    /** Cancels any run, optionally announcing it, and refreshes the host's labels. */
    void cancel(boolean announce) {
        invalidate();
        if (announce) {
            Utils.showToastShort(str("morphe_music_lyrics_transcribe_cancelled"));
        }
        host.onTranscriptionStateChanged();
    }

    /**
     * Asks which language to transcribe in. The list is generated from the selected model's
     * declared codes, so changing the ASR model changes the choices with no UI changes here.
     * Entries with a forced aligner in the catalog carry a "(w)" suffix.
     */
    private void showLanguagePicker(Context context, Consumer<String> onPicked) {
        TranscribeModelPack pack = TranscribeModelManager.getSelectedAsrPack();
        List<String> codes = pack.getLanguageCodes();
        // On the ML Kit fallback route, only languages ML Kit can recognize are offered.
        boolean mlKitRoute = !OfflineTranscription.isReady(context)
                && MlKitTranscription.isRouteReady(context);
        if (mlKitRoute) {
            List<String> supported = new ArrayList<>();
            for (String code : codes) {
                if (MlKitTranscription.supportsLanguage(code)) {
                    supported.add(code);
                }
            }
            codes = supported;
        }
        List<CharSequence> entries = new ArrayList<>(codes.size() + 1);
        List<CharSequence> values = new ArrayList<>(codes.size() + 1);
        entries.add(str("morphe_music_lyrics_transcribe_language_auto"));
        values.add(TranscriptionLanguage.AUTO);
        for (String code : codes) {
            String label = TranscriptionLanguage.fromCode(code).getDisplayName();
            if (TranscribeModelManager.hasAlignmentPack(code)) {
                label += " (w)";
            }
            entries.add(label);
            values.add(code);
        }
        try {
            CustomDialogListPreference.createListDialog(context,
                    str("morphe_music_lyrics_transcribe_language_title"),
                    entries.toArray(new CharSequence[0]),
                    values.toArray(new CharSequence[0]),
                    TranscriptionLanguage.AUTO,
                    index -> onPicked.accept(values.get(index).toString())).show();
        } catch (WindowManager.BadTokenException ex) {
            Logger.printDebug(() -> "Could not show transcription language picker", ex);
        }
    }

    /**
     * Asks which language to align in. Unlike transcription, alignment only exists for the
     * languages with a forced aligner in the catalog, so the list is exactly those packs'
     * languages — generated from the catalog, with no auto entry to guess from text.
     */
    private void showAlignmentLanguagePicker(Context context, Consumer<String> onPicked) {
        List<CharSequence> entries = new ArrayList<>();
        List<CharSequence> values = new ArrayList<>();
        for (TranscribeModelPack pack : TranscribeModelPack.getAlignmentPacks()) {
            String code = pack.getLanguageCode();
            if (code == null) {
                continue;
            }
            entries.add(TranscriptionLanguage.fromCode(code).getDisplayName());
            values.add(code);
        }
        if (values.isEmpty()) {
            Utils.showToastShort(str("morphe_music_lyrics_transcribe_local_unsupported"));
            return;
        }
        try {
            CustomDialogListPreference.createListDialog(context,
                    str("morphe_music_lyrics_transcribe_align_language_title"),
                    entries.toArray(new CharSequence[0]),
                    values.toArray(new CharSequence[0]),
                    values.get(0).toString(),
                    index -> onPicked.accept(values.get(index).toString())).show();
        } catch (WindowManager.BadTokenException ex) {
            Logger.printDebug(() -> "Could not show alignment language picker", ex);
        }
    }

    /** The callback both local runs report through; strict routing never retries online. */
    private OfflineTranscription.ResultCallback transcriptionCallback(TrackInfo track,
                                                                      int thisRequest) {
        return new OfflineTranscription.ResultCallback() {
            @Override
            public void onFinished(@Nullable Lyrics result, @Nullable String failure,
                                   boolean cancelled) {
                handle(result, failure, cancelled, null);
            }

            @Override
            public void onFinished(@Nullable Lyrics result, @Nullable String failure,
                                   boolean cancelled, @Nullable String notice) {
                handle(result, failure, cancelled, notice);
            }

            private void handle(@Nullable Lyrics result, @Nullable String failure,
                                boolean cancelled, @Nullable String notice) {
                if (thisRequest != requestId) {
                    return;
                }
                setBusy(false);
                if (cancelled) {
                    Utils.showToastShort(str("morphe_music_lyrics_transcribe_cancelled"));
                } else if (failure != null) {
                    Utils.showToastShort(str(failure));
                } else if (result == null) {
                    Utils.showToastShort(str("morphe_music_lyrics_transcribe_local_failed"));
                } else {
                    // The lyrics are usable line-level; say why words are missing, once.
                    if (notice != null) {
                        Utils.showToastShort(str(notice));
                    }
                    host.onTranscriptionFinished(result, track);
                }
            }
        };
    }

    private void startLocal(String languageCode) {
        TrackInfo track = LyricsManager.getInstance().getCurrentTrack();
        String videoId = VideoInformation.getVideoId();
        Uri mediaUri = LyricsManager.getInstance().getCurrentMediaUri();
        final boolean localFile = LocalMedia.isLocalUri(mediaUri);
        if (track == null || (!localFile && (videoId == null || videoId.isEmpty()))) {
            Utils.showToastShort(str("morphe_music_lyrics_transcribe_local_unsupported"));
            return;
        }

        QuickLRCClient.cancel();
        OfflineTranscription.cancel();
        MlKitTranscription.cancel();
        final int thisRequest = ++requestId;
        setBusy(true);

        Context appContext = Utils.getContext();
        if (appContext != null && OfflineTranscription.isReady(appContext)) {
            OfflineTranscription.start(
                    localFile ? null : videoId,
                    localFile ? mediaUri : null,
                    languageCode,
                    host::onTranscriptionStage,
                    transcriptionCallback(track, thisRequest));
        } else {
            MlKitTranscription.start(
                    localFile ? null : videoId,
                    localFile ? mediaUri : null,
                    languageCode,
                    host::onTranscriptionStage,
                    transcriptionCallback(track, thisRequest));
        }
    }

    /** Word-aligns the lyrics already on screen, keeping their text and line timings. */
    private void startLocalAlign(Lyrics target, String languageCode) {
        TrackInfo track = LyricsManager.getInstance().getCurrentTrack();
        String videoId = VideoInformation.getVideoId();
        Uri mediaUri = LyricsManager.getInstance().getCurrentMediaUri();
        final boolean localFile = LocalMedia.isLocalUri(mediaUri);
        if (track == null || (!localFile && (videoId == null || videoId.isEmpty()))) {
            Utils.showToastShort(str("morphe_music_lyrics_transcribe_local_unsupported"));
            return;
        }

        QuickLRCClient.cancel();
        OfflineTranscription.cancel();
        MlKitTranscription.cancel();
        final int thisRequest = ++requestId;
        setBusy(true);

        OfflineTranscription.startAlignment(
                localFile ? null : videoId,
                localFile ? mediaUri : null,
                target,
                languageCode,
                host::onTranscriptionStage,
                transcriptionCallback(track, thisRequest));
    }

    private void startQuickLrcFromEntry(@Nullable String lyrics) {
        TrackInfo track = LyricsManager.getInstance().getCurrentTrack();
        String videoId = VideoInformation.getVideoId();
        if (track == null || !hasOnlineVideoId()) {
            Utils.showToastShort(str("morphe_music_lyrics_transcribe_local_unsupported"));
            return;
        }
        if (!QuickLRCClient.isConfigured()) {
            return;
        }

        QuickLRCClient.cancel();
        OfflineTranscription.cancel();
        MlKitTranscription.cancel();
        final int thisRequest = ++requestId;

        startQuickLrc(track, lyrics, videoId, thisRequest);
    }

    private void startQuickLrc(TrackInfo track, @Nullable String lyrics,
                               String videoId, int thisRequest) {
        setBusy(true);
        QuickLRCClient.transcribe(videoId, lyrics == null ? "" : lyrics.trim(),
                () -> thisRequest == requestId,
                (result, failure) -> {
                    if (thisRequest != requestId) {
                        return;
                    }
                    setBusy(false);
                    if (failure != null) {
                        if (failure != QuickLRCClient.Failure.CANCELLED) {
                            host.toastError(str(failure == QuickLRCClient.Failure.OUT_OF_CREDITS
                                    ? "morphe_music_lyrics_transcribe_out_of_credits"
                                    : "morphe_music_lyrics_transcribe_failed"));
                        }
                        return;
                    }
                    if (result == null) {
                        host.toastError(str("morphe_music_lyrics_transcribe_failed"));
                        return;
                    }
                    host.onTranscriptionFinished(result, track);
                });
    }

    private void setBusy(boolean value) {
        busy = value;
        host.onTranscriptionStateChanged();
    }
}
