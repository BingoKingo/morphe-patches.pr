/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.music.patches.lyrics.derive;

import android.content.Context;
import android.net.Uri;

import androidx.annotation.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import app.morphe.extension.assistant.LyricsSpeechBridge;
import app.morphe.extension.assistant.captions.CaptionEngine;
import app.morphe.extension.assistant.captions.CaptionWord;
import app.morphe.extension.music.patches.lyrics.LyricsManager;
import app.morphe.extension.music.patches.lyrics.model.Lyrics;
import app.morphe.extension.music.patches.lyrics.model.TrackInfo;
import app.morphe.extension.music.settings.Settings;
import app.morphe.extension.music.shared.LocalMedia;
import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.utils.DaemonThreads;
import app.morphe.extension.transcribe.AudioDecoder;
import app.morphe.extension.transcribe.LrcFormat;
import app.morphe.extension.transcribe.LyricsLine;
import app.morphe.extension.transcribe.SharedOnnxRuntime;
import app.morphe.extension.transcribe.TranscribeModelManager;
import app.morphe.extension.transcribe.TranscribeModelPack;
import app.morphe.extension.transcribe.TranscriptionCancelledException;
import app.morphe.extension.transcribe.TranscriptionLanguage;
import app.morphe.extension.transcribe.VocalSeparator;
import app.morphe.extension.transcribe.WordTiming;

/**
 * Final lyrics fallback: ML Kit Gemini Nano speech when the sherpa packs are not installed.
 * The chain is QuickLRC (cloud) → on-device sherpa packs → this route. It needs no downloads
 * of its own beyond the ML Kit model, which the user downloads explicitly in the models
 * settings; where ML Kit is unavailable (no AICore/Play Services, e.g. MicroG builds) the
 * route simply never reports ready and the previous behavior is unchanged.
 */
public final class MlKitTranscription {

    /** Cache/model id for results produced by this route. */
    public static final String MODEL_ID = "mlkit-gemini-nano-speech";

    private static final ExecutorService EXECUTOR =
            DaemonThreads.newSingleThreadExecutor("lyrics-mlkit-transcribe");
    private static final ExecutorService STATUS_EXECUTOR =
            DaemonThreads.newSingleThreadExecutor("lyrics-mlkit-status");

    private static final AtomicLong ACTIVE_RUN = new AtomicLong(-1);
    private static final AtomicLong NEXT_RUN_ID = new AtomicLong();
    @Nullable
    private static volatile Future<?> activeFuture;
    private static volatile boolean cancelRequested;

    private static final ConcurrentHashMap<String, CaptionEngine.Availability> STATUS =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Long> STATUS_AT = new ConcurrentHashMap<>();
    private static final AtomicBoolean CHECKING = new AtomicBoolean(false);
    private static final AtomicBoolean DOWNLOADING = new AtomicBoolean(false);
    private static final long STATUS_FRESH_MS = 30_000L;

    private MlKitTranscription() {
    }

    /**
     * @return If the ML Kit route may be offered: the feature gates pass, the sherpa route does
     * not (it stays preferred), and the speech model for the device locale is downloaded.
     * Triggers an asynchronous availability refresh; never blocks the caller.
     */
    public static boolean isRouteReady(Context context) {
        if (!QuickLRCClient.isConfigured()
                || !Settings.LYRICS_LOCAL_TRANSCRIBE_ENABLED.get()
                || OfflineTranscription.isReady(context)) {
            return false;
        }
        String locale = toMlKitLocale(null);
        if (locale == null) {
            return false;
        }
        refreshAvailabilityAsync(context, locale);
        return cachedStatus(locale) == CaptionEngine.Availability.READY;
    }

    /** @return The cached availability for a locale, or null if it has not been checked yet. */
    @Nullable
    public static CaptionEngine.Availability cachedStatus(String locale) {
        return STATUS.get(locale);
    }

    public static boolean isDownloading() {
        return DOWNLOADING.get();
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
    }

    /** Refreshes the cached availability off the caller thread; safe to call on the main thread. */
    public static void refreshAvailabilityAsync(Context context, String locale) {
        if (locale == null) {
            return;
        }
        Long at = STATUS_AT.get(locale);
        if (at != null && System.currentTimeMillis() - at < STATUS_FRESH_MS) {
            return;
        }
        if (!CHECKING.compareAndSet(false, true)) {
            return;
        }
        Context appContext = context.getApplicationContext();
        STATUS_EXECUTOR.execute(() -> {
            try {
                CaptionEngine.Availability availability =
                        LyricsSpeechBridge.checkStatusBlocking(appContext, locale);
                STATUS.put(locale, availability);
                STATUS_AT.put(locale, System.currentTimeMillis());
            } finally {
                CHECKING.set(false);
            }
        });
    }

    /** Downloads the speech model for the locale in the background, then runs {@code onDone} on the main thread. */
    public static void downloadAsync(Context context, String locale, Runnable onDone) {
        if (locale == null || !DOWNLOADING.compareAndSet(false, true)) {
            return;
        }
        Context appContext = context.getApplicationContext();
        STATUS_EXECUTOR.execute(() -> {
            boolean ok;
            try {
                ok = LyricsSpeechBridge.downloadBlocking(appContext, locale);
            } finally {
                DOWNLOADING.set(false);
            }
            STATUS.put(locale, ok ? CaptionEngine.Availability.READY
                    : CaptionEngine.Availability.NEEDS_DOWNLOAD);
            STATUS_AT.put(locale, System.currentTimeMillis());
            Utils.runOnMainThread(onDone);
        });
    }

    /** Starts an ML Kit transcription run; results are delivered on the main thread. */
    public static synchronized void start(@Nullable String videoId, @Nullable Uri localUri,
                                          @Nullable String languageCode,
                                          @Nullable Consumer<String> onStage,
                                          OfflineTranscription.ResultCallback callback) {
        if (ACTIVE_RUN.get() != -1) {
            return;
        }
        String locale = toMlKitLocale(languageCode);
        if (!QuickLRCClient.isConfigured() || locale == null) {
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
        final TrackInfo startTrack = LyricsManager.getInstance().getCurrentTrack();
        final BooleanSupplier isCancelled = () -> cancelRequested
                || Thread.currentThread().isInterrupted()
                || ACTIVE_RUN.get() != runId;
        Consumer<String> stages = onStage != null ? onStage : ignored -> { };

        Future<?> task = EXECUTOR.submit(() -> {
            File audioFile = new File(context.getCacheDir(),
                    "mlkit-transcribe-" + UUID.randomUUID() + ".audio");
            try {
                if (isCancelled.getAsBoolean()) {
                    completeRun(runId, callback, null, null, true);
                    return;
                }
                stages.accept("decoding");
                OfflineTranscription.acquireAudio(context, local, uri, id, audioFile, isCancelled);
                float[] pcm16k = AudioDecoder.decode(audioFile, isCancelled);
                if (isCancelled.getAsBoolean()) {
                    completeRun(runId, callback, null, null, true);
                    return;
                }
                stages.accept("separating");
                float[] vocals16k = separateIfAvailable(context, pcm16k, isCancelled);
                if (isCancelled.getAsBoolean()) {
                    completeRun(runId, callback, null, null, true);
                    return;
                }
                stages.accept("transcribing");
                List<LyricsSpeechBridge.Segment> segments = LyricsSpeechBridge
                        .transcribeBlocking(context, locale, toPcm16le(vocals16k), isCancelled);
                if (isCancelled.getAsBoolean()) {
                    completeRun(runId, callback, null, null, true);
                    return;
                }
                if (segments == null) {
                    Logger.printInfo(() -> "ML Kit lyrics transcription failed");
                    completeRun(runId, callback, null,
                            "morphe_music_lyrics_transcribe_local_failed", false);
                    return;
                }
                long durationMs = vocals16k.length * 1000L / AudioDecoder.SAMPLE_RATE;
                List<LyricsLine> lines = toLines(segments, durationMs);
                if (lines.isEmpty()) {
                    completeRun(runId, callback, null,
                            "morphe_music_lyrics_transcribe_no_vocals", false);
                    return;
                }
                String lrc = LrcFormat.format(lines);
                Lyrics lyrics = OfflineTranscription.toLyrics(lrc, MODEL_ID);
                if (lyrics == null) {
                    completeRun(runId, callback, null,
                            "morphe_music_lyrics_transcribe_local_failed", false);
                    return;
                }
                OfflineTranscription.cacheTranscribed(lyrics, startTrack, id);
                completeRun(runId, callback, lyrics, null, false);
            } catch (TranscriptionCancelledException ex) {
                completeRun(runId, callback, null, null, true);
            } catch (Exception ex) {
                Logger.printInfo(() -> "ML Kit lyrics transcription failed", ex);
                completeRun(runId, callback, null,
                        "morphe_music_lyrics_transcribe_local_failed", false);
            } finally {
                Utils.deleteQuietly(audioFile);
                if (ACTIVE_RUN.get() != runId) {
                    activeFuture = null;
                }
            }
        });
        if (ACTIVE_RUN.get() == runId) {
            activeFuture = task;
        }
    }

    private static void completeRun(long runId, OfflineTranscription.ResultCallback callback,
                                    @Nullable Lyrics lyrics, @Nullable String failure,
                                    boolean cancelled) {
        if (ACTIVE_RUN.compareAndSet(runId, -1)) {
            Utils.runOnMainThread(() -> callback.onFinished(lyrics, failure, cancelled));
        }
    }

    /**
     * Separates vocals when the selected separation pack and runtime are installed; otherwise
     * (and on any separation failure) the mix is transcribed as-is: this route exists precisely
     * for setups where sherpa pieces are missing.
     */
    private static float[] separateIfAvailable(Context context, float[] pcm16k,
                                               BooleanSupplier isCancelled) {
        try {
            TranscribeModelPack separator = TranscribeModelManager.getSelectedSeparationPack();
            if (!SharedOnnxRuntime.isRuntimeInstalled(context)
                    || !TranscribeModelManager.isPackInstalled(context, separator)
                    || !SharedOnnxRuntime.loadRuntime(context)) {
                return pcm16k;
            }
            int numThreads = Math.max(2, Math.min(4,
                    Runtime.getRuntime().availableProcessors()));
            try (VocalSeparator vocalSeparator = VocalSeparator.create(
                    context, separator, numThreads)) {
                float[] vocals = vocalSeparator.separateVocals(pcm16k, isCancelled);
                return vocals != null && vocals.length > 0 ? vocals : pcm16k;
            }
        } catch (Exception ex) {
            Logger.printInfo(() -> "ML Kit route: separation unavailable, using mix", ex);
            return pcm16k;
        }
    }

    /** @return The segment for a picked/sherpa language code as an ML Kit locale, or null if unsupported. */
    @Nullable
    static String toMlKitLocale(@Nullable String languageCode) {
        String raw = TranscriptionLanguage.isAuto(languageCode)
                ? Locale.getDefault().toLanguageTag()
                : languageCode;
        if (raw == null) {
            return null;
        }
        String lowered = raw.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        boolean traditionalChinese = lowered.contains("tw") || lowered.contains("hk")
                || lowered.contains("hant") || lowered.contains("mo");
        String code = TranscriptionLanguage.normalizeCode(raw);
        switch (code) {
            case "zh":
                return traditionalChinese ? "cmn-Hant-TW" : "cmn-Hans-CN";
            case "en":
                return "en-US";
            case "ar":
                return "ar-SA";
            case "de":
                return "de-DE";
            case "da":
                return "da-DK";
            case "es":
                return "es-ES";
            case "fr":
                return "fr-FR";
            case "hi":
                return "hi-IN";
            case "id":
                return "id-ID";
            case "it":
                return "it-IT";
            case "ja":
                return "ja-JP";
            case "ko":
                return "ko-KR";
            case "nl":
                return "nl-NL";
            case "pl":
                return "pl-PL";
            case "pt":
                return "pt-PT";
            case "ru":
                return "ru-RU";
            case "sv":
                return "sv-SE";
            case "th":
                return "th-TH";
            case "tr":
                return "tr-TR";
            case "vi":
                return "vi-VN";
            default:
                return null;
        }
    }

    /** @return The ML Kit locale for the device language (auto), or null if unsupported. */
    @Nullable
    public static String deviceLocale() {
        return toMlKitLocale(null);
    }

    /** @return If the picked language can be routed to ML Kit (auto always can). */
    public static boolean supportsLanguage(@Nullable String languageCode) {
        return TranscriptionLanguage.isAuto(languageCode) || toMlKitLocale(languageCode) != null;
    }

    static byte[] toPcm16le(float[] samples) {
        byte[] bytes = new byte[samples.length * 2];
        for (int i = 0; i < samples.length; i++) {
            double scaled = Math.max(-1.0, Math.min(1.0, samples[i])) * 32767.0;
            int value = (int) Math.round(scaled);
            bytes[i * 2] = (byte) (value & 0xFF);
            bytes[i * 2 + 1] = (byte) ((value >> 8) & 0xFF);
        }
        return bytes;
    }

    /**
     * Groups finalized segments into lyric lines. With word timings, a line runs from its first
     * word to the next line's first word; without any, lines are spread over the track in
     * proportion to their text length.
     */
    static List<LyricsLine> toLines(List<LyricsSpeechBridge.Segment> segments, long durationMs) {
        List<LyricsSpeechBridge.Segment> usable = new ArrayList<>();
        if (segments != null) {
            for (LyricsSpeechBridge.Segment segment : segments) {
                if (segment != null
                        && (!segment.text.trim().isEmpty() || !segment.words.isEmpty())) {
                    usable.add(segment);
                }
            }
        }
        List<LyricsLine> lines = new ArrayList<>(usable.size());
        if (usable.isEmpty()) {
            return lines;
        }
        boolean timed = false;
        for (LyricsSpeechBridge.Segment segment : usable) {
            if (!segment.words.isEmpty()) {
                timed = true;
                break;
            }
        }
        if (!timed) {
            long totalChars = 0;
            for (LyricsSpeechBridge.Segment segment : usable) {
                totalChars += Math.max(1, segmentText(segment).length());
            }
            long cursor = 0;
            for (int i = 0; i < usable.size(); i++) {
                String text = segmentText(usable.get(i));
                long span;
                if (durationMs > 0 && totalChars > 0) {
                    span = i == usable.size() - 1
                            ? Math.max(1, durationMs - cursor)
                            : Math.max(1, durationMs * Math.max(1, text.length()) / totalChars);
                } else {
                    span = 4000L;
                }
                lines.add(new LyricsLine(cursor, cursor + span, text));
                cursor += span;
            }
            return lines;
        }
        for (int i = 0; i < usable.size(); i++) {
            LyricsSpeechBridge.Segment segment = usable.get(i);
            long start = firstWordTimestamp(segment);
            if (start < 0) {
                start = lines.isEmpty() ? 0 : lines.get(lines.size() - 1).getEndMs();
            }
            long end;
            long nextStart = i + 1 < usable.size()
                    ? firstWordTimestamp(usable.get(i + 1)) : -1;
            if (nextStart >= start) {
                end = nextStart;
            } else if (durationMs > start) {
                end = durationMs;
            } else {
                long lastWord = lastWordTimestamp(segment);
                end = (lastWord >= start ? lastWord : start) + 800L;
            }
            end = Math.max(end, start + 1);
            lines.add(new LyricsLine(start, end, segmentText(segment),
                    toWordTimings(segment, end)));
        }
        return lines;
    }

    private static List<WordTiming> toWordTimings(LyricsSpeechBridge.Segment segment, long lineEnd) {
        List<WordTiming> timings = new ArrayList<>(segment.words.size());
        for (int i = 0; i < segment.words.size(); i++) {
            CaptionWord word = segment.words.get(i);
            String text = word.getText() == null ? "" : word.getText().trim();
            if (text.isEmpty()) {
                continue;
            }
            long end = i + 1 < segment.words.size()
                    ? segment.words.get(i + 1).getTimestampMs()
                    : lineEnd;
            boolean spaceAfter = i + 1 < segment.words.size()
                    && needsSpaceBetween(text, segment.words.get(i + 1).getText());
            timings.add(new WordTiming(word.getTimestampMs(), end, text, spaceAfter));
        }
        return timings;
    }

    private static String segmentText(LyricsSpeechBridge.Segment segment) {
        if (segment.text != null && !segment.text.trim().isEmpty()) {
            return segment.text.trim();
        }
        StringBuilder joined = new StringBuilder();
        for (CaptionWord word : segment.words) {
            String text = word.getText() == null ? "" : word.getText().trim();
            if (text.isEmpty()) {
                continue;
            }
            if (joined.length() > 0 && needsSpaceBetween(
                    String.valueOf(joined.charAt(joined.length() - 1)), text)) {
                joined.append(' ');
            }
            joined.append(text);
        }
        return joined.toString().trim();
    }

    private static boolean needsSpaceBetween(String previousWord, @Nullable String nextWord) {
        if (previousWord == null || previousWord.isEmpty()
                || nextWord == null || nextWord.isEmpty()) {
            return false;
        }
        char previous = previousWord.charAt(previousWord.length() - 1);
        char next = nextWord.charAt(0);
        return previous < 128 && next < 128
                && Character.isLetterOrDigit(previous) && Character.isLetterOrDigit(next);
    }

    private static long firstWordTimestamp(LyricsSpeechBridge.Segment segment) {
        return segment.words.isEmpty() ? -1 : segment.words.get(0).getTimestampMs();
    }

    private static long lastWordTimestamp(LyricsSpeechBridge.Segment segment) {
        return segment.words.isEmpty() ? -1
                : segment.words.get(segment.words.size() - 1).getTimestampMs();
    }
}
