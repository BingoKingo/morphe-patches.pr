/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.music.patches.lyrics.derive;

import static app.morphe.extension.shared.StringRef.str;

import android.content.Context;
import android.net.Uri;

import androidx.annotation.Nullable;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import app.morphe.extension.music.patches.lyrics.LyricsManager;
import app.morphe.extension.music.patches.lyrics.LyricsMatch;
import app.morphe.extension.music.patches.lyrics.model.Lyrics;
import app.morphe.extension.music.patches.lyrics.model.LyricsLine;
import app.morphe.extension.music.patches.lyrics.model.TrackInfo;
import app.morphe.extension.music.patches.lyrics.parsers.LRCParser;
import app.morphe.extension.music.patches.lyrics.storage.LyricsCache;
import app.morphe.extension.music.settings.Settings;
import app.morphe.extension.music.shared.LocalMedia;
import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.innertube.PlayerResponseOuterClass.Format;
import app.morphe.extension.shared.innertube.PlayerResponseOuterClass.PlayerResponse;
import app.morphe.extension.shared.patches.AudioTrackTags;
import app.morphe.extension.shared.patches.BaseInAppDownloadsPatch;
import app.morphe.extension.shared.requests.Requester;
import app.morphe.extension.shared.spoof.requests.StreamingDataRequest;
import app.morphe.extension.shared.utils.DaemonThreads;
import app.morphe.extension.transcribe.TranscribeModelManager;
import app.morphe.extension.transcribe.TranscribeModelPack;
import app.morphe.extension.transcribe.TranscriptionCancelledException;
import app.morphe.extension.transcribe.TranscriptionPipeline;
import app.morphe.extension.transcribe.TranscriptionResult;

/** Manual offline lyrics fallback; local URI needs no network, online tracks fetch one audio stream. */
public final class OfflineTranscription {

    /** Prefix of the provider name shown in the lyrics footer for on-device results. */
    public static final String PROVIDER_PREFIX = "Transcription (via ";

    private static final ExecutorService EXECUTOR =
            DaemonThreads.newSingleThreadExecutor("lyrics-offline-transcribe");
    private static final int MAX_AUDIO_BITRATE = 192_000;
    private static final int COPY_BUFFER_BYTES = 256 * 1024;

    private static final AtomicLong ACTIVE_RUN = new AtomicLong(-1);
    private static final AtomicLong NEXT_RUN_ID = new AtomicLong();
    @Nullable
    private static volatile Future<?> activeFuture;
    @Nullable
    private static volatile HttpURLConnection activeConnection;
    private static volatile boolean cancelRequested;

    public interface ResultCallback {
        /** @param failure Null on success, or a string resource name for an error toast. */
        void onFinished(@Nullable Lyrics lyrics, @Nullable String failure, boolean cancelled);

        /**
         * @param notice Null, or a string resource name for a toast shown alongside a
         *               successful (line-level) result, e.g. why alignment was skipped.
         */
        default void onFinished(@Nullable Lyrics lyrics, @Nullable String failure,
                                boolean cancelled, @Nullable String notice) {
            onFinished(lyrics, failure, cancelled);
        }
    }

    private OfflineTranscription() {
    }

    /**
     * @return If on-device transcription may run: QuickLRC itself is on (it gates the whole
     * transcription feature), the user enabled the on-device route, and every required
     * model is installed.
     */
    public static boolean isReady(Context context) {
        return QuickLRCClient.isConfigured()
                && Settings.LYRICS_LOCAL_TRANSCRIBE_ENABLED.get()
                && TranscribeModelManager.isPipelineReady(context);
    }

    /** @return If {@code providerName} names lyrics produced by on-device transcription. */
    public static boolean isProviderName(@Nullable String providerName) {
        return providerName != null && providerName.startsWith(PROVIDER_PREFIX);
    }

    public static boolean isRunning() {
        return ACTIVE_RUN.get() != -1;
    }

    public static void cancel() {
        cancelRequested = true;
        ACTIVE_RUN.set(-1);
        Future<?> task = activeFuture;
        if (task != null) {
            task.cancel(true);
        }
        HttpURLConnection connection = activeConnection;
        if (connection != null) {
            connection.disconnect();
        }
    }

    /** Starts a transcription run; results are delivered on the main thread. */
    public static synchronized void start(@Nullable String videoId, @Nullable Uri localUri,
                                          @Nullable Consumer<String> onStage,
                                          ResultCallback callback) {
        start(videoId, localUri, null, onStage, callback);
    }

    /**
     * Starts a transcription run hinted at one language.
     *
     * @param languageCode ISO code from the picker, or null/auto for model-side detection.
     */
    public static synchronized void start(@Nullable String videoId, @Nullable Uri localUri,
                                          @Nullable String languageCode,
                                          @Nullable Consumer<String> onStage,
                                          ResultCallback callback) {
        if (ACTIVE_RUN.get() != -1) {
            return;
        }
        if (!QuickLRCClient.isConfigured()) {
            Utils.runOnMainThread(() -> callback.onFinished(null,
                    "morphe_music_lyrics_transcribe_local_failed", false));
            return;
        }
        final long runId = NEXT_RUN_ID.incrementAndGet();
        ACTIVE_RUN.set(runId);
        cancelRequested = false;
        final Context context = Utils.getContext();
        final String id = videoId;
        final Uri uri = localUri;
        final boolean local = LocalMedia.isLocalUri(uri);
        // Word alignment and diarization are pack-driven, not toggles: always attempted,
        // and each degrades gracefully when its packs are not downloaded.
        final String language = languageCode;
        final TrackInfo startTrack = LyricsManager.getInstance().getCurrentTrack();
        final BooleanSupplier isCancelled = () -> cancelRequested
                || Thread.currentThread().isInterrupted()
                || ACTIVE_RUN.get() != runId;

        Future<?> task = EXECUTOR.submit(() -> {
            File audioFile = new File(context.getCacheDir(),
                    "offline-transcribe-" + UUID.randomUUID() + ".audio");
            try {
                if (isCancelled.getAsBoolean()) {
                    completeRun(runId, callback, null, null, true);
                    return;
                }
                acquireAudio(context, local, uri, id, audioFile, isCancelled);
                if (isCancelled.getAsBoolean()) {
                    completeRun(runId, callback, null, null, true);
                    return;
                }
                TranscriptionResult result = TranscriptionPipeline.transcribeFile(
                        context, audioFile, isCancelled,
                        stage -> {
                            if (onStage != null && !isCancelled.getAsBoolean()) {
                                Utils.runOnMainThread(() -> onStage.accept(stage));
                            }
                        },
                        true, language, true);
                if (isCancelled.getAsBoolean()) {
                    completeRun(runId, callback, null, null, true);
                    return;
                }
                if (result.getLines().isEmpty()) {
                    completeRun(runId, callback, null,
                            "morphe_music_lyrics_transcribe_no_vocals", false);
                    return;
                }
                Lyrics lyrics = toLyrics(result.getLrc(), result.getModelId());
                if (lyrics != null) {
                    lyrics = applyAgentLabels(lyrics, result);
                }
                if (lyrics == null) {
                    completeRun(runId, callback, null,
                            "morphe_music_lyrics_transcribe_local_failed", false);
                    return;
                }
                cacheTranscribed(lyrics, startTrack, id);
                completeRun(runId, callback, lyrics, null, false, alignmentNotice(result));
            } catch (TranscriptionCancelledException ex) {
                completeRun(runId, callback, null, null, true);
            } catch (Exception ex) {
                Logger.printInfo(() -> "Offline lyrics transcription failed", ex);
                completeRun(runId, callback, null,
                        "morphe_music_lyrics_transcribe_local_failed", false);
            } finally {
                Utils.deleteQuietly(audioFile);
                activeConnection = null;
                if (ACTIVE_RUN.get() != runId) {
                    activeFuture = null;
                }
            }
        });
        if (ACTIVE_RUN.get() == runId) {
            activeFuture = task;
        }
    }

    /**
     * Word-aligns lyrics that already have line timings, without re-transcribing them: the
     * given lyrics' text, bounds and per-line attributes are kept and only word timings
     * inside each wordless line are added.
     *
     * @param original     The existing line-timed lyrics to align in place.
     * @param languageCode Alignment language from the picker, or null/auto to guess by script.
     */
    public static synchronized void startAlignment(@Nullable String videoId,
                                                   @Nullable Uri localUri,
                                                   Lyrics original,
                                                   @Nullable String languageCode,
                                                   @Nullable Consumer<String> onStage,
                                                   ResultCallback callback) {
        if (ACTIVE_RUN.get() != -1) {
            return;
        }
        if (!QuickLRCClient.isConfigured()) {
            Utils.runOnMainThread(() -> callback.onFinished(null,
                    "morphe_music_lyrics_transcribe_align_failed", false));
            return;
        }
        final long runId = NEXT_RUN_ID.incrementAndGet();
        ACTIVE_RUN.set(runId);
        cancelRequested = false;
        final Context context = Utils.getContext();
        final String id = videoId;
        final Uri uri = localUri;
        final boolean local = LocalMedia.isLocalUri(uri);
        final TrackInfo startTrack = LyricsManager.getInstance().getCurrentTrack();
        final List<LyricsLine> originalLines = original.lines();
        final List<app.morphe.extension.transcribe.LyricsLine> alignLines = new java.util.ArrayList<>();
        for (LyricsLine line : originalLines) {
            List<app.morphe.extension.transcribe.WordTiming> carried = new java.util.ArrayList<>();
            for (app.morphe.extension.music.patches.lyrics.model.Word word : line.words()) {
                carried.add(new app.morphe.extension.transcribe.WordTiming(
                        word.startMs(), word.endMs(), word.text(), word.endsWithSpace()));
            }
            alignLines.add(new app.morphe.extension.transcribe.LyricsLine(
                    Math.max(0, line.startTimeMs()), Math.max(0, line.endTimeMs()),
                    line.text(), carried));
        }
        final BooleanSupplier isCancelled = () -> cancelRequested
                || Thread.currentThread().isInterrupted()
                || ACTIVE_RUN.get() != runId;

        Future<?> task = EXECUTOR.submit(() -> {
            File audioFile = new File(context.getCacheDir(),
                    "offline-align-" + UUID.randomUUID() + ".audio");
            try {
                if (isCancelled.getAsBoolean()) {
                    completeRun(runId, callback, null, null, true);
                    return;
                }
                acquireAudio(context, local, uri, id, audioFile, isCancelled);
                if (isCancelled.getAsBoolean()) {
                    completeRun(runId, callback, null, null, true);
                    return;
                }
                TranscriptionResult result = TranscriptionPipeline.alignFile(
                        context, audioFile, alignLines, languageCode, isCancelled,
                        stage -> {
                            if (onStage != null && !isCancelled.getAsBoolean()) {
                                Utils.runOnMainThread(() -> onStage.accept(stage));
                            }
                        },
                        true);
                if (isCancelled.getAsBoolean()) {
                    completeRun(runId, callback, null, null, true);
                    return;
                }
                boolean anyNewWords = false;
                List<app.morphe.extension.transcribe.LyricsLine> resultLines = result.getLines();
                for (int i = 0; i < originalLines.size() && i < resultLines.size(); i++) {
                    if (!originalLines.get(i).hasWords() && resultLines.get(i).hasWords()) {
                        anyNewWords = true;
                        break;
                    }
                }
                Lyrics lyrics = anyNewWords
                        ? mergeAligned(original, resultLines, result.getModelId(),
                                result.getLrc(), result.getLineAgentIds())
                        : null;
                if (lyrics == null) {
                    completeRun(runId, callback, null,
                            "morphe_music_lyrics_transcribe_align_failed", false);
                    return;
                }
                cacheTranscribed(lyrics, startTrack, id);
                completeRun(runId, callback, lyrics, null, false, alignmentNotice(result));
            } catch (TranscriptionCancelledException ex) {
                completeRun(runId, callback, null, null, true);
            } catch (Exception ex) {
                Logger.printInfo(() -> "Offline lyrics alignment failed", ex);
                completeRun(runId, callback, null,
                        "morphe_music_lyrics_transcribe_align_failed", false);
            } finally {
                Utils.deleteQuietly(audioFile);
                activeConnection = null;
                if (ACTIVE_RUN.get() != runId) {
                    activeFuture = null;
                }
            }
        });
        if (ACTIVE_RUN.get() == runId) {
            activeFuture = task;
        }
    }

    private static void completeRun(long runId, ResultCallback callback, @Nullable Lyrics lyrics,
                                    @Nullable String failure, boolean cancelled) {
        completeRun(runId, callback, lyrics, failure, cancelled, null);
    }

    private static void completeRun(long runId, ResultCallback callback, @Nullable Lyrics lyrics,
                                    @Nullable String failure, boolean cancelled,
                                    @Nullable String notice) {
        if (ACTIVE_RUN.compareAndSet(runId, -1)) {
            Utils.runOnMainThread(() -> callback.onFinished(lyrics, failure, cancelled, notice));
        }
    }

    /** @return Why alignment was skipped, as a toast resource name, or null when it ran. */
    @Nullable
    private static String alignmentNotice(TranscriptionResult result) {
        return switch (result.getAlignmentState()) {
            case SKIPPED_PACK_NOT_INSTALLED ->
                    "morphe_music_lyrics_transcribe_align_pack_missing";
            case SKIPPED_UNSUPPORTED_LANGUAGE ->
                    "morphe_music_lyrics_transcribe_align_unsupported";
            case NO_WORDS_MATCHED ->
                    "morphe_music_lyrics_transcribe_align_no_words";
            default -> null;
        };
    }

    /**
     * @return Lyrics an earlier transcription produced for this track, from the normal lyrics
     * cache, or null if none exists. The selected ASR model wins over other producers.
     */
    @Nullable
    public static Lyrics loadTranscribed(TrackInfo track, @Nullable String videoId) {
        if (track == null) {
            return null;
        }
        java.util.LinkedHashSet<String> modelIds = new java.util.LinkedHashSet<>();
        modelIds.add(TranscribeModelManager.getSelectedAsrPack().getId());
        for (TranscribeModelPack pack : TranscribeModelPack.getAsrPacks()) {
            modelIds.add(pack.getId());
        }
        modelIds.add(MlKitTranscription.MODEL_ID);
        for (TranscribeModelPack pack : TranscribeModelPack.getAlignmentPacks()) {
            modelIds.add(pack.getId());
        }
        for (String modelId : modelIds) {
            String source = PROVIDER_PREFIX + displayModelName(modelId) + ")";
            Lyrics lyrics = LyricsCache.get(track, source, videoId);
            if (lyrics != null && lyrics != Lyrics.NOT_FOUND && !lyrics.isEmpty()) {
                return lyrics;
            }
        }
        return null;
    }

    /**
     * Caches a finished transcription like any fetched lyrics, so replaying the track needs no
     * second run. Skipped when the user moved to another track while the run was going.
     */
    static void cacheTranscribed(@Nullable Lyrics lyrics, @Nullable TrackInfo startTrack,
                                 @Nullable String videoId) {
        try {
            if (lyrics == null || startTrack == null) {
                return;
            }
            TrackInfo current = LyricsManager.getInstance().getCurrentTrack();
            if (current == null || !startTrack.cacheKey().equals(current.cacheKey())) {
                return;
            }
            LyricsCache.put(startTrack, LyricsMatch.cacheSourceFor(lyrics), lyrics, videoId);
        } catch (Throwable ex) {
            Logger.printDebug(() -> "Could not cache transcribed lyrics: " + ex);
        }
    }

    /**
     * Merges aligned word timings back onto the lyrics they were aligned from: lines the
     * aligner added words to keep every original attribute (agent, duet, background vocal,
     * section, existing readings), and lines it skipped keep the original object entirely,
     * so an existing word timing — romaji and ruby included — is never replaced by a poorer
     * re-alignment.
     */
    static Lyrics mergeAligned(Lyrics original,
                               List<app.morphe.extension.transcribe.LyricsLine> aligned,
                               String modelId, @Nullable String lrc,
                               @Nullable List<String> agentIds) {
        List<LyricsLine> originals = original.lines();
        // Diarization labels are TTML-style agents (v1, v2, …): ids only, no invented
        // display names — panel tags appear only for names the lyrics already carry.
        boolean diarizedDuet = distinctAgents(agentIds) >= 2;
        List<LyricsLine> merged = new java.util.ArrayList<>(originals.size());
        for (int i = 0; i < originals.size(); i++) {
            LyricsLine line = originals.get(i);
            String label = diarizedDuet && agentIds != null && i < agentIds.size()
                    ? agentIds.get(i) : null;
            app.morphe.extension.transcribe.LyricsLine alignedLine =
                    i < aligned.size() ? aligned.get(i) : null;
            if (line.hasWords() || alignedLine == null || !alignedLine.hasWords()) {
                merged.add(label != null && line.agentId() == null
                        ? withAgent(line, label) : line);
                continue;
            }
            List<app.morphe.extension.music.patches.lyrics.model.Word> words =
                    new java.util.ArrayList<>();
            for (app.morphe.extension.transcribe.WordTiming timing : alignedLine.getWords()) {
                words.add(new app.morphe.extension.music.patches.lyrics.model.Word(
                        timing.getStartMs(), timing.getEndMs(), timing.getText(), null,
                        timing.hasSpaceAfter()));
            }
            merged.add(new LyricsLine(line.startTimeMs(), line.endTimeMs(), line.text(), words,
                    line.agentId() != null ? line.agentId() : label,
                    line.isDuet() || isDuetAgentLabel(label), line.isBG(), line.songPart()));
        }
        String provider = PROVIDER_PREFIX + displayModelName(modelId) + ")";
        return new Lyrics(merged, provider, original.synced(), original.romanization(),
                original.translations(), original.romanizations(), original.songwriters(),
                original.credits(), lrc, "lrc", original.sourceUrl(), original.about(),
                original.agentNames());
    }

    /** Applies diarization labels to freshly transcribed lyrics (no originals to protect). */
    private static Lyrics applyAgentLabels(Lyrics parsed, TranscriptionResult result) {
        List<String> agentIds = result.getLineAgentIds();
        if (agentIds.isEmpty() || agentIds.size() != parsed.lines().size()
                || distinctAgents(agentIds) < 2) {
            return parsed;
        }
        List<LyricsLine> lines = new java.util.ArrayList<>(parsed.lines().size());
        for (int i = 0; i < parsed.lines().size(); i++) {
            LyricsLine line = parsed.lines().get(i);
            String label = agentIds.get(i);
            if (label == null) {
                lines.add(line);
                continue;
            }
            lines.add(new LyricsLine(line.startTimeMs(), line.endTimeMs(), line.text(),
                    line.words(), line.agentId() != null ? line.agentId() : label,
                    line.isDuet() || isDuetAgentLabel(label), line.isBG(), line.songPart()));
        }
        return new Lyrics(lines, parsed.providerName(), parsed.synced(),
                parsed.romanization(), parsed.translations(), parsed.romanizations(),
                parsed.songwriters(), parsed.credits(), parsed.rawFormat(), parsed.formatType(),
                parsed.sourceUrl(), parsed.about(), parsed.agentNames());
    }

    private static LyricsLine withAgent(LyricsLine line, String agentId) {
        return new LyricsLine(line.startTimeMs(), line.endTimeMs(), line.text(), line.words(),
                agentId, line.isDuet() || isDuetAgentLabel(agentId),
                line.isBG(), line.songPart());
    }

    private static int distinctAgents(@Nullable List<String> agentIds) {
        if (agentIds == null) {
            return 0;
        }
        java.util.Set<String> distinct = new java.util.HashSet<>();
        for (String agentId : agentIds) {
            if (agentId != null) {
                distinct.add(agentId);
            }
        }
        return distinct.size();
    }

    /**
     * Whether a TTML-style agent id sits on the duet side, following the convention the
     * TTML parser derives: even-numbered agents (v2, v4, …) are the duet side, odd ones
     * lead, and centered group agents (v1000/v2000) are never duet lines.
     */
    private static boolean isDuetAgentLabel(@Nullable String agentId) {
        if (agentId == null || LyricsLine.isCenteredAgentId(agentId)) {
            return false;
        }
        int end = agentId.length();
        while (end > 0 && Character.isDigit(agentId.charAt(end - 1))) {
            end--;
        }
        if (end == agentId.length()) {
            return false;
        }
        try {
            return Integer.parseInt(agentId.substring(end)) % 2 == 0;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    @Nullable
    static Lyrics toLyrics(String lrc, String modelId) {
        List<LyricsLine> lines = LRCParser.parseSynced(lrc);
        if (lines.isEmpty()) {
            return null;
        }
        String provider = PROVIDER_PREFIX + displayModelName(modelId) + ")";
        return new Lyrics(lines, provider, true, null, null, null, null, lrc, "lrc", null);
    }

    /** @return The footer label for a model id, falling back to the raw id for unknown packs. */
    static String displayModelName(String modelId) {
        TranscribeModelPack pack = TranscribeModelPack.find(modelId);
        String key = null;
        if (MlKitTranscription.MODEL_ID.equals(modelId)) {
            key = "morphe_music_lyrics_model_mlkit_speech";
        } else if (pack == TranscribeModelPack.SENSE_VOICE_INT8) {
            key = "morphe_music_lyrics_model_sense_voice";
        } else if (pack == TranscribeModelPack.PARAKEET_TDT_0_6B_V3_INT8) {
            key = "morphe_music_lyrics_model_parakeet_v3";
        } else if (pack == TranscribeModelPack.GIGAAM_MULTILINGUAL_V2) {
            key = "morphe_music_lyrics_model_gigaam_ml";
        } else if (pack != null && TranscribeModelPack.getTinyAsrPacks().contains(pack)) {
            key = "morphe_music_lyrics_model_tiny_asr";
        } else if (pack == TranscribeModelPack.QWEN3_ASR_0_6B_INT8) {
            key = "morphe_music_lyrics_model_qwen3";
        } else if (pack == TranscribeModelPack.COHERE_TRANSCRIBE_2_NANO_INT8) {
            key = "morphe_music_lyrics_model_cohere";
        } else if (pack != null && pack.getKind() == TranscribeModelPack.Kind.ALIGNMENT) {
            key = "morphe_music_lyrics_model_align_" + pack.getLanguageCode();
        }
        if (key == null) {
            return modelId;
        }
        try {
            String label = str(key);
            return label != null && !label.isEmpty() ? label : modelId;
        } catch (RuntimeException ex) {
            // Resources unavailable (e.g. unit tests): the raw id still names the model.
            return modelId;
        }
    }

    /** Fetches the track's audio into {@code output}: a local copy, or one online stream. */
    static void acquireAudio(Context context, boolean local, @Nullable Uri uri,
                                     @Nullable String videoId, File output,
                                     BooleanSupplier isCancelled) throws IOException {
        if (local && uri != null) {
            copyLocalAudio(context, uri, output, isCancelled);
        } else if (videoId != null && !videoId.isEmpty()) {
            fetchOnlineAudio(videoId, output, isCancelled);
        } else {
            throw new IOException("No playable audio source");
        }
    }

    /** Copies a local track URI without using the network. */
    private static void copyLocalAudio(Context context, Uri uri, File output,
                                       BooleanSupplier isCancelled) throws IOException {
        try (InputStream in = context.getContentResolver().openInputStream(uri);
             OutputStream out = new FileOutputStream(output)) {
            if (in == null) {
                throw new IOException("Could not open local audio: " + uri);
            }
            copy(in, out, isCancelled);
        }
    }

    /** Fetches one audio-only stream; encrypted in-app offline files are not readable. */
    private static void fetchOnlineAudio(String videoId, File output, BooleanSupplier isCancelled)
            throws IOException {
        if (isCancelled.getAsBoolean()) {
            throw new TranscriptionCancelledException();
        }
        StreamingDataRequest.StreamData data = BaseInAppDownloadsPatch.fetchDownloadStreams(videoId);
        if (data == null) {
            throw new IOException("No streaming data for " + videoId);
        }
        if (isCancelled.getAsBoolean()) {
            throw new TranscriptionCancelledException();
        }
        PlayerResponse response = PlayerResponse.parseFrom(data.streamingData());
        Format chosen = null;
        for (Format format : response.getStreamingData().getAdaptiveFormatsList()) {
            if (!format.getMimeType().startsWith("audio/") || format.getUrl().isEmpty()
                    || format.getContentLength() <= 0
                    || AudioTrackTags.isStableVolume(format)) {
                continue;
            }
            chosen = betterAudioFormat(chosen, format);
        }
        if (chosen == null) {
            throw new IOException("No playable audio stream for " + videoId);
        }
        HttpURLConnection connection = Requester.openConnection(chosen.getUrl());
        activeConnection = connection;
        try {
            connection.setConnectTimeout(15_000);
            connection.setReadTimeout(30_000);
            String userAgent = data.client().getUserAgent();
            if (!userAgent.isEmpty()) {
                connection.setRequestProperty("User-Agent", userAgent);
            }
            int code = connection.getResponseCode();
            if (isCancelled.getAsBoolean()) {
                throw new TranscriptionCancelledException();
            }
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException("Audio stream returned HTTP " + code);
            }
            try (InputStream in = connection.getInputStream();
                 OutputStream out = new FileOutputStream(output)) {
                copy(in, out, isCancelled);
            }
        } finally {
            activeConnection = null;
            connection.disconnect();
        }
    }

    /** Caps bitrate to balance ASR quality and data use. */
    private static Format betterAudioFormat(@Nullable Format current, Format candidate) {
        if (current == null) {
            return candidate;
        }
        boolean currentOver = current.getBitrate() > MAX_AUDIO_BITRATE;
        boolean candidateOver = candidate.getBitrate() > MAX_AUDIO_BITRATE;
        if (currentOver != candidateOver) {
            return candidateOver ? current : candidate;
        }
        if (currentOver) {
            return candidate.getBitrate() < current.getBitrate() ? candidate : current;
        }
        return candidate.getBitrate() > current.getBitrate() ? candidate : current;
    }

    private static void copy(InputStream in, OutputStream out, BooleanSupplier isCancelled)
            throws IOException {
        byte[] buffer = new byte[COPY_BUFFER_BYTES];
        int read;
        while ((read = in.read(buffer)) != -1) {
            if (isCancelled.getAsBoolean()) {
                throw new TranscriptionCancelledException();
            }
            out.write(buffer, 0, read);
        }
        if (isCancelled.getAsBoolean()) {
            throw new TranscriptionCancelledException();
        }
    }
}
