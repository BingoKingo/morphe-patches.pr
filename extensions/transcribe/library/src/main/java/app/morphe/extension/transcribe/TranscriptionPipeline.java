/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import android.content.Context;

import androidx.annotation.Nullable;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import app.morphe.extension.shared.Logger;

/** Line-level ASR first, then optional per-line word alignment; alignment never changes the text. */
public final class TranscriptionPipeline {

    // Intra-op threads for separation and ASR, bounded so it stays useful but not costly
    // on small phones; both stacks run one model instance per run regardless.
    private static final int DEFAULT_NUM_THREADS =
            Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors()));

    private TranscriptionPipeline() {
    }

    /** @param stageCallback Optional callback for stage labels shown in the lyrics panel. */
    public static TranscriptionResult transcribeFile(Context context, File audioFile,
                                                     BooleanSupplier isCancelled,
                                                     Consumer<String> stageCallback)
            throws IOException, TranscriptionCancelledException {
        return transcribeFile(context, audioFile, isCancelled, stageCallback, true);
    }

    /**
     * @param wordLevel Whether aligned word timings should be added after line-level ASR when a
     *                  matching forced-alignment pack is installed.
     */
    public static TranscriptionResult transcribeFile(Context context, File audioFile,
                                                     BooleanSupplier isCancelled,
                                                     Consumer<String> stageCallback,
                                                     boolean wordLevel)
            throws IOException, TranscriptionCancelledException {
        return transcribeFile(context, audioFile, isCancelled, stageCallback, wordLevel, null);
    }

    /**
     * @param languageCode ISO code to hint the ASR model with, or null/auto to let it detect.
     *                     The hint also decides the forced aligner when one exists for it.
     */
    public static TranscriptionResult transcribeFile(Context context, File audioFile,
                                                     BooleanSupplier isCancelled,
                                                     Consumer<String> stageCallback,
                                                     boolean wordLevel,
                                                     @Nullable String languageCode)
            throws IOException, TranscriptionCancelledException {
        return transcribeFile(context, audioFile, isCancelled, stageCallback, wordLevel,
                languageCode, false);
    }

    /**
     * @param diarize If speaker roles should be identified on the separated vocals and
     *                returned per line; failures degrade to no labels, never to no lyrics.
     */
    public static TranscriptionResult transcribeFile(Context context, File audioFile,
                                                     BooleanSupplier isCancelled,
                                                     Consumer<String> stageCallback,
                                                     boolean wordLevel,
                                                     @Nullable String languageCode,
                                                     boolean diarize)
            throws IOException, TranscriptionCancelledException {
        if (isCancelled.getAsBoolean()) {
            throw new TranscriptionCancelledException();
        }
        if (!SharedOnnxRuntime.loadRuntime(context)) {
            throw new IOException("Shared ONNX runtime is not installed");
        }
        final TranscribeModelPack asrPack = TranscribeModelManager.getSelectedAsrPack();
        if (!TranscribeModelManager.isPipelineReady(context)
                || !TranscribeModelManager.isAsrPackSupported(context, asrPack)) {
            throw new IOException("Transcription model packs are not installed");
        }
        Consumer<String> stages = stageCallback != null ? stageCallback : ignored -> { };
        long totalStart = System.nanoTime();
        TranscribeModelPack separatorPack = TranscribeModelManager.getSelectedSeparationPack();
        stages.accept("decoding");
        long stageStart = System.nanoTime();
        float[] pcm16k = AudioDecoder.decode(audioFile, isCancelled);
        logStage("decoding", stageStart);
        if (isCancelled.getAsBoolean()) {
            throw new TranscriptionCancelledException();
        }

        stages.accept("separating");
        stageStart = System.nanoTime();
        float[] vocals16k;
        try (VocalSeparator separator = VocalSeparator.create(context,
                separatorPack, DEFAULT_NUM_THREADS)) {
            vocals16k = separator.separateVocals(pcm16k, isCancelled);
        }
        logStage("separating[" + separatorPack.getId() + "]", stageStart);
        if (isCancelled.getAsBoolean()) {
            throw new TranscriptionCancelledException();
        }

        stages.accept("detecting");
        stageStart = System.nanoTime();
        List<VadSegmenter.Segment> segments = VadSegmenter.segment(context, vocals16k);
        logStage("detecting", stageStart);
        if (isCancelled.getAsBoolean()) {
            throw new TranscriptionCancelledException();
        }
        // Pure music and silence are a valid empty result, not a user cancellation.
        if (segments.isEmpty()) {
            return new TranscriptionResult(
                    TranscribePresets.LYRICS_OFFLINE, asrPack.getId(), new ArrayList<>());
        }

        String hintCode = TranscriptionLanguage.isAuto(languageCode) ? null
                : TranscriptionLanguage.normalizeCode(languageCode);

        stages.accept("transcribing");
        stageStart = System.nanoTime();
        List<LyricsLine> lines = new ArrayList<>(segments.size());
        List<VadSegmenter.Segment> lineSegments = new ArrayList<>(segments.size());
        String detectedLanguage = null;
        try (AsrAdapter asr = AsrAdapters.create(context, asrPack, DEFAULT_NUM_THREADS,
                hintCode)) {
            for (VadSegmenter.Segment segment : segments) {
                if (isCancelled.getAsBoolean()) {
                    throw new TranscriptionCancelledException();
                }
                String text = asr.transcribe(segment.getSamples());
                if (!text.isEmpty()) {
                    // Stacks that report their own word timings (Whisper token timestamps)
                    // keep them; offset from segment-relative to track time.
                    List<WordTiming> nativeWords = wordLevel
                            ? offsetTimings(asr.getLastWordTimings(), segment.getStartMs())
                            : java.util.Collections.emptyList();
                    lines.add(nativeWords.isEmpty()
                            ? new LyricsLine(segment.getStartMs(), segment.getEndMs(), text)
                            : new LyricsLine(segment.getStartMs(), segment.getEndMs(), text,
                                    nativeWords));
                    lineSegments.add(segment);
                    if (detectedLanguage == null) {
                        String reported = asr.getLanguage();
                        if (reported != null && !reported.isEmpty()
                                && !TranscriptionLanguage.AUTO.equalsIgnoreCase(reported)) {
                            detectedLanguage = reported;
                        }
                    }
                }
            }
        }
        logStage("transcribing[" + asrPack.getId() + "]", stageStart);
        if (isCancelled.getAsBoolean()) {
            throw new TranscriptionCancelledException();
        }
        // The explicit hint wins; otherwise trust the adapter's detection, and only then
        // fall back to the transcript's script because some stacks never report a language.
        String alignmentLanguage = hintCode != null ? hintCode : detectedLanguage;
        if (alignmentLanguage == null && wordLevel && !lines.isEmpty()) {
            alignmentLanguage = TranscriptionLanguage.detectAlignmentCode(
                    joinLines(lines), TranscribeModelManager.getAlignmentLanguageCodes());
        }
        stageStart = System.nanoTime();
        AlignmentOutcome outcome = alignWords(context, lines, lineSegments, alignmentLanguage,
                wordLevel, isCancelled, stages);
        logStage("aligning", stageStart);
        if (isCancelled.getAsBoolean()) {
            throw new TranscriptionCancelledException();
        }
        stageStart = System.nanoTime();
        List<String> agentIds = diarize
                ? assignAgentIds(context, vocals16k, outcome.lines(), isCancelled, stages)
                : java.util.Collections.emptyList();
        logStage("diarizing", stageStart);
        logStage("total[audio=" + (vocals16k.length / 16000) + "s threads="
                + DEFAULT_NUM_THREADS + "]", totalStart);
        return new TranscriptionResult(TranscribePresets.LYRICS_OFFLINE, asrPack.getId(),
                outcome.lines(), outcome.state(), agentIds);
    }

    /**
     * Word-aligns lyrics that already have line timings, without running ASR: the existing
     * text and line bounds stay untouched, only word timings inside each line are added.
     *
     * @param languageCode Alignment language code from the picker, or null/auto to guess
     *                     from the transcript's script.
     */
    public static TranscriptionResult alignFile(Context context, File audioFile,
                                                List<LyricsLine> lines,
                                                @Nullable String languageCode,
                                                BooleanSupplier isCancelled,
                                                Consumer<String> stageCallback)
            throws IOException, TranscriptionCancelledException {
        return alignFile(context, audioFile, lines, languageCode, isCancelled, stageCallback,
                false);
    }

    /**
     * @param diarize If speaker roles should be identified and returned per line.
     */
    public static TranscriptionResult alignFile(Context context, File audioFile,
                                                List<LyricsLine> lines,
                                                @Nullable String languageCode,
                                                BooleanSupplier isCancelled,
                                                Consumer<String> stageCallback,
                                                boolean diarize)
            throws IOException, TranscriptionCancelledException {
        if (isCancelled.getAsBoolean()) {
            throw new TranscriptionCancelledException();
        }
        if (!SharedOnnxRuntime.loadRuntime(context)) {
            throw new IOException("Shared ONNX runtime is not installed");
        }
        String code = TranscriptionLanguage.isAuto(languageCode) ? null
                : TranscriptionLanguage.normalizeCode(languageCode);
        if (code == null) {
            code = TranscriptionLanguage.detectAlignmentCode(joinLines(lines),
                    TranscribeModelManager.getAlignmentLanguageCodes());
        }
        TranscribeModelPack alignmentPack = code == null ? null
                : TranscribeModelManager.findAlignmentPack(code);
        if (alignmentPack == null) {
            throw new IOException("No forced aligner for language " + languageCode);
        }
        if (!TranscribeModelManager.isPackInstalled(context, alignmentPack)) {
            throw new IOException("Alignment pack is not installed: " + alignmentPack.getId());
        }

        Consumer<String> stages = stageCallback != null ? stageCallback : ignored -> { };
        long totalStart = System.nanoTime();
        stages.accept("decoding");
        long stageStart = System.nanoTime();
        float[] pcm16k = AudioDecoder.decode(audioFile, isCancelled);
        logStage("decoding", stageStart);
        if (isCancelled.getAsBoolean()) {
            throw new TranscriptionCancelledException();
        }

        stages.accept("separating");
        stageStart = System.nanoTime();
        float[] vocals16k;
        try (VocalSeparator separator = VocalSeparator.create(context,
                TranscribeModelManager.getSelectedSeparationPack(), DEFAULT_NUM_THREADS)) {
            vocals16k = separator.separateVocals(pcm16k, isCancelled);
        }
        logStage("separating", stageStart);
        if (isCancelled.getAsBoolean()) {
            throw new TranscriptionCancelledException();
        }

        stages.accept("aligning");
        stageStart = System.nanoTime();
        List<LyricsLine> aligned = new ArrayList<>(lines.size());
        int alignedCount = 0;
        int attemptedCount = 0;
        try (MfaForcedAligner aligner = MfaForcedAligner.create(context, alignmentPack)) {
            for (LyricsLine line : lines) {
                if (isCancelled.getAsBoolean()) {
                    throw new TranscriptionCancelledException();
                }
                if (line.hasWords()) {
                    alignedCount++;
                    aligned.add(line);
                    continue;
                }
                if (line.getText().isEmpty()) {
                    aligned.add(line);
                    continue;
                }
                attemptedCount++;
                int[] bounds = sliceBounds(line.getStartMs(), line.getEndMs(), vocals16k.length);
                if (bounds[1] <= bounds[0]) {
                    aligned.add(line);
                    continue;
                }
                float[] segment = java.util.Arrays.copyOfRange(vocals16k, bounds[0], bounds[1]);
                List<WordTiming> words = aligner.align(segment, line.getText(),
                        line.getStartMs());
                if (!words.isEmpty()) {
                    alignedCount++;
                }
                aligned.add(words.isEmpty() ? line : new LyricsLine(
                        line.getStartMs(), line.getEndMs(), line.getText(), words));
            }
        }
        logStage("aligning", stageStart);
        if (isCancelled.getAsBoolean()) {
            throw new TranscriptionCancelledException();
        }
        stageStart = System.nanoTime();
        List<String> agentIds = diarize
                ? assignAgentIds(context, vocals16k, aligned, isCancelled, stages)
                : java.util.Collections.emptyList();
        logStage("diarizing", stageStart);
        logStage("total(align-only)[audio=" + (vocals16k.length / 16000) + "s threads="
                + DEFAULT_NUM_THREADS + "]", totalStart);
        return new TranscriptionResult(TranscribePresets.LYRICS_OFFLINE,
                alignmentPack.getId(), aligned,
                alignmentState(true, true, true, alignedCount, attemptedCount), agentIds);
    }

    /** Logs one pipeline stage's wall time so on-device logs show which stage dominates. */
    private static void logStage(String stage, long startNanos) {
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        Logger.printInfo(() -> "[transcribe timing] " + stage + ": " + elapsedMs + " ms");
    }

    /** Sample-index bounds of a line inside 16 kHz audio, clamped to the audio length. */
    static int[] sliceBounds(long startMs, long endMs, int sampleCount) {
        long from = Math.max(0, startMs) * AudioDecoder.SAMPLE_RATE / 1000;
        long to = Math.max(0, endMs) * AudioDecoder.SAMPLE_RATE / 1000;
        int fromIndex = (int) Math.min(from, sampleCount);
        int toIndex = (int) Math.min(to, sampleCount);
        return new int[]{fromIndex, Math.max(fromIndex, toIndex)};
    }

    /** Shifts segment-relative word timings to track time. */
    static List<WordTiming> offsetTimings(List<WordTiming> relative, long offsetMs) {
        if (relative == null || relative.isEmpty()) {
            return java.util.Collections.emptyList();
        }
        List<WordTiming> offset = new ArrayList<>(relative.size());
        for (WordTiming timing : relative) {
            offset.add(new WordTiming(timing.getStartMs() + offsetMs,
                    timing.getEndMs() + offsetMs, timing.getText(),
                    timing.hasSpaceAfter()));
        }
        return offset;
    }

    /**
     * Runs diarization over the separated vocals and labels each line with its dominant
     * speaker ("v1", "v2", …), or null per line. Any failure degrades to no labels: role
     * identification must never cost the lyrics.
     */
    private static List<String> assignAgentIds(Context context, float[] vocals16k,
                                               List<LyricsLine> lines,
                                               BooleanSupplier isCancelled,
                                               Consumer<String> stages) {
        List<String> ids = new ArrayList<>(java.util.Collections.nCopies(lines.size(), null));
        if (lines.isEmpty() || isCancelled.getAsBoolean()) {
            return ids;
        }
        stages.accept("diarizing");
        try (SpeakerDiarizer diarizer = SpeakerDiarizer.create(context, DEFAULT_NUM_THREADS)) {
            long[] starts = new long[lines.size()];
            long[] ends = new long[lines.size()];
            for (int i = 0; i < lines.size(); i++) {
                starts[i] = lines.get(i).getStartMs();
                ends[i] = lines.get(i).getEndMs();
            }
            int[] assigned = SpeakerDiarizer.assignAgents(diarizer.diarize(vocals16k),
                    starts, ends);
            for (int i = 0; i < assigned.length; i++) {
                if (assigned[i] >= 0) {
                    ids.set(i, "v" + (assigned[i] + 1));
                }
            }
        } catch (Exception ex) {
            Logger.printInfo(() -> "Speaker diarization skipped", ex);
            return new ArrayList<>(java.util.Collections.nCopies(lines.size(), null));
        }
        return ids;
    }

    private record AlignmentOutcome(List<LyricsLine> lines,
                                    TranscriptionResult.AlignmentState state) {
    }

    /**
     * Maps what alignment had available and achieved to the state the UI explains.
     *
     * @param alignedLines Lines that ended up with word timings (including pre-aligned ones).
     * @param attemptedLines Lines the aligner was actually asked to align.
     */
    static TranscriptionResult.AlignmentState alignmentState(boolean wordLevel,
                                                             boolean catalogPack,
                                                             boolean packInstalled,
                                                             int alignedLines,
                                                             int attemptedLines) {
        if (!wordLevel || attemptedLines <= 0 && alignedLines <= 0) {
            return TranscriptionResult.AlignmentState.NOT_REQUESTED;
        }
        if (!catalogPack) {
            return TranscriptionResult.AlignmentState.SKIPPED_UNSUPPORTED_LANGUAGE;
        }
        if (!packInstalled) {
            return TranscriptionResult.AlignmentState.SKIPPED_PACK_NOT_INSTALLED;
        }
        if (alignedLines <= 0) {
            return TranscriptionResult.AlignmentState.NO_WORDS_MATCHED;
        }
        return alignedLines >= attemptedLines
                ? TranscriptionResult.AlignmentState.ALIGNED
                : TranscriptionResult.AlignmentState.PARTIAL;
    }

    /** Aligns words per line without changing ASR text. */
    private static AlignmentOutcome alignWords(Context context, List<LyricsLine> lines,
                                               List<VadSegmenter.Segment> segments,
                                               @Nullable String language, boolean wordLevel,
                                               BooleanSupplier isCancelled,
                                               Consumer<String> stages)
            throws IOException, TranscriptionCancelledException {
        if (!wordLevel || lines.isEmpty()) {
            return new AlignmentOutcome(lines,
                    TranscriptionResult.AlignmentState.NOT_REQUESTED);
        }
        TranscribeModelPack catalogPack = TranscribeModelManager.findAlignmentPack(language);
        TranscribeModelPack alignmentPack = TranscribeModelManager.getAlignmentPack(
                context, language);
        if (alignmentPack == null) {
            if (catalogPack != null) {
                Logger.printInfo(() -> "Word alignment skipped: pack not installed for "
                        + language + " (" + catalogPack.getId() + ")");
            } else {
                Logger.printInfo(() -> "Word alignment skipped: no aligner for language "
                        + language);
            }
            return new AlignmentOutcome(lines, alignmentState(true, catalogPack != null,
                    false, 0, lines.size()));
        }
        stages.accept("aligning");
        List<LyricsLine> aligned = new ArrayList<>(lines.size());
        int alignedCount = 0;
        int attemptedCount = 0;
        try (MfaForcedAligner aligner = MfaForcedAligner.create(context, alignmentPack)) {
            for (int i = 0; i < lines.size(); i++) {
                if (isCancelled.getAsBoolean()) {
                    throw new TranscriptionCancelledException();
                }
                LyricsLine line = lines.get(i);
                // Lines that already carry word timings (native ASR timestamps) keep them.
                if (line.hasWords()) {
                    alignedCount++;
                    aligned.add(line);
                    continue;
                }
                attemptedCount++;
                VadSegmenter.Segment segment = segments.get(i);
                List<WordTiming> words = aligner.align(
                        segment.getSamples(), line.getText(), segment.getStartMs());
                if (!words.isEmpty()) {
                    alignedCount++;
                }
                aligned.add(words.isEmpty() ? line : new LyricsLine(
                        line.getStartMs(), line.getEndMs(), line.getText(), words));
            }
        }
        return new AlignmentOutcome(aligned, alignmentState(true, true, true,
                alignedCount, attemptedCount));
    }

    private static String joinLines(List<LyricsLine> lines) {
        StringBuilder joined = new StringBuilder();
        for (LyricsLine line : lines) {
            if (joined.length() > 0) {
                joined.append(' ');
            }
            joined.append(line.getText());
        }
        return joined.toString();
    }
}
