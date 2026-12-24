/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import java.util.Collections;
import java.util.List;

/** Output of the offline lyrics transcription pipeline. */
public final class TranscriptionResult {

    /** How word-level alignment fared, so callers can say why lyrics stayed line-level. */
    public enum AlignmentState {
        /** Word timings were not requested. */
        NOT_REQUESTED,
        /** Every line got word timings. */
        ALIGNED,
        /** Some lines got word timings, the rest stayed line-level. */
        PARTIAL,
        /** An aligner exists for the language but its pack is not installed. */
        SKIPPED_PACK_NOT_INSTALLED,
        /** No aligner exists in the catalog for the language. */
        SKIPPED_UNSUPPORTED_LANGUAGE,
        /** An aligner ran but matched no words (for example sung text full of OOV words). */
        NO_WORDS_MATCHED
    }

    private final String presetId;
    private final String modelId;
    private final List<LyricsLine> lines;
    private final String lrc;
    private final AlignmentState alignmentState;
    /** Parallel to {@link #getLines()}: diarization agent id per line, or null when unknown. */
    private final List<String> lineAgentIds;

    public TranscriptionResult(String presetId, String modelId, List<LyricsLine> lines) {
        this(presetId, modelId, lines, AlignmentState.NOT_REQUESTED, Collections.emptyList());
    }

    public TranscriptionResult(String presetId, String modelId, List<LyricsLine> lines,
                               AlignmentState alignmentState) {
        this(presetId, modelId, lines, alignmentState, Collections.emptyList());
    }

    public TranscriptionResult(String presetId, String modelId, List<LyricsLine> lines,
                               AlignmentState alignmentState, List<String> lineAgentIds) {
        this.presetId = presetId;
        this.modelId = modelId;
        this.lines = Collections.unmodifiableList(lines);
        this.lrc = LrcFormat.format(lines);
        this.alignmentState = alignmentState;
        this.lineAgentIds = lineAgentIds == null || lineAgentIds.isEmpty()
                ? Collections.emptyList()
                : Collections.unmodifiableList(new java.util.ArrayList<>(lineAgentIds));
    }

    public String getPresetId() {
        return presetId;
    }

    /** @return The id of the ASR model that produced this result, for provenance. */
    public String getModelId() {
        return modelId;
    }

    public List<LyricsLine> getLines() {
        return lines;
    }

    public String getLrc() {
        return lrc;
    }

    /** @return How word-level alignment fared for {@link #getLines()}. */
    public AlignmentState getAlignmentState() {
        return alignmentState;
    }

    /** @return Diarization agent id per line (parallel to lines), empty when not run. */
    public java.util.List<String> getLineAgentIds() {
        return lineAgentIds;
    }
}
