/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import android.content.Context;

import com.k2fsa.sherpa.onnx.FastClusteringConfig;
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarization;
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationConfig;
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationSegment;
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationModelConfig;
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationPyannoteModelConfig;
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Speaker diarization over separated vocals, via sherpa's pyannote segmentation plus a
 * speaker embedding extractor. Only per-line speaker assignment is offered: lyrics are
 * line-grained, so word-level assignment would buy nothing the display can show.
 */
final class SpeakerDiarizer implements AutoCloseable {

    /** One diarization segment: who sang between start and end, in milliseconds. */
    record Segment(long startMs, long endMs, int speaker) {
    }

    // Assignment gates: a singer needs at least this many lines and this much sung time
    // before the track as a whole gets role labels at all.
    private static final int MIN_SPEAKER_LINES = 2;
    private static final long MIN_SPEAKER_MS = 6_000;
    private static final long MIN_OVERLAP_MS = 400;

    private final OfflineSpeakerDiarization diarization;

    private SpeakerDiarizer(OfflineSpeakerDiarization diarization) {
        this.diarization = diarization;
    }

    static SpeakerDiarizer create(Context context, int numThreads) throws IOException {
        File segmentationFile = new File(
                TranscribeModelManager.getInstallDirectory(context,
                        TranscribeModelPack.PYANNOTE_SEGMENTATION_3_0),
                "model.int8.onnx");
        if (!segmentationFile.isFile()) {
            throw new IOException("Speaker segmentation model is not installed");
        }
        File embeddingFile = new File(
                TranscribeModelManager.getInstallDirectory(context,
                        TranscribeModelPack.SPEAKER_EMBEDDING_3DSPEAKER),
                "3dspeaker_speech_eres2net_base_sv_zh-cn_3dspeaker_16k.onnx");
        if (!embeddingFile.isFile()) {
            throw new IOException("Speaker embedding model is not installed");
        }
        OfflineSpeakerSegmentationPyannoteModelConfig pyannote =
                OfflineSpeakerSegmentationPyannoteModelConfig.builder()
                        .setModel(segmentationFile.getAbsolutePath())
                        .setWindowShiftRatio(0.1f)
                        .build();
        OfflineSpeakerSegmentationModelConfig segmentation =
                OfflineSpeakerSegmentationModelConfig.builder()
                        .setPyannote(pyannote)
                        .setNumThreads(numThreads)
                        .build();
        SpeakerEmbeddingExtractorConfig embedding =
                SpeakerEmbeddingExtractorConfig.builder()
                        .setModel(embeddingFile.getAbsolutePath())
                        .setNumThreads(numThreads)
                        .build();
        FastClusteringConfig clustering = FastClusteringConfig.builder()
                .setNumClusters(-1)
                .setThreshold(0.5f)
                .build();
        OfflineSpeakerDiarizationConfig config = OfflineSpeakerDiarizationConfig.builder()
                .setSegmentation(segmentation)
                .setEmbedding(embedding)
                .setClustering(clustering)
                .setMinDurationOn(0.3f)
                .setMinDurationOff(0.5f)
                .build();
        return new SpeakerDiarizer(new OfflineSpeakerDiarization(config));
    }

    /** Runs diarization over 16 kHz mono vocals. */
    List<Segment> diarize(float[] samples16k) {
        OfflineSpeakerDiarizationSegment[] result = diarization.process(samples16k);
        List<Segment> segments = new ArrayList<>();
        if (result != null) {
            for (OfflineSpeakerDiarizationSegment segment : result) {
                segments.add(new Segment(Math.round(segment.getStart() * 1000f),
                        Math.round(segment.getEnd() * 1000f), segment.getSpeaker()));
            }
        }
        return segments;
    }

    /**
     * Assigns each line the speaker covering most of it. Returns -1 where no speaker
     * covers at least half the line (400ms minimum), and -1 everywhere unless at least
     * two speakers each keep at least {@link #MIN_SPEAKER_LINES} lines and
     * {@link #MIN_SPEAKER_MS} of sung time — a guessed duet is worse than none.
     */
    static int[] assignAgents(List<Segment> segments, long[] startsMs, long[] endsMs) {
        int[] assigned = new int[startsMs.length];
        Arrays.fill(assigned, -1);
        if (segments == null || segments.isEmpty()) {
            return assigned;
        }
        for (int i = 0; i < startsMs.length; i++) {
            long duration = Math.max(0, endsMs[i] - startsMs[i]);
            Map<Integer, Long> overlapBySpeaker = new HashMap<>();
            for (Segment segment : segments) {
                long overlap = Math.min(endsMs[i], segment.endMs())
                        - Math.max(startsMs[i], segment.startMs());
                if (overlap > 0) {
                    overlapBySpeaker.merge(segment.speaker(), overlap, Long::sum);
                }
            }
            int bestSpeaker = -1;
            long bestOverlap = 0;
            for (Map.Entry<Integer, Long> entry : overlapBySpeaker.entrySet()) {
                if (entry.getValue() > bestOverlap) {
                    bestOverlap = entry.getValue();
                    bestSpeaker = entry.getKey();
                }
            }
            if (bestSpeaker >= 0 && bestOverlap >= MIN_OVERLAP_MS
                    && bestOverlap * 2 >= duration) {
                assigned[i] = bestSpeaker;
            }
        }
        Map<Integer, int[]> stats = new HashMap<>();
        for (int i = 0; i < assigned.length; i++) {
            if (assigned[i] < 0) {
                continue;
            }
            int[] stat = stats.computeIfAbsent(assigned[i], speaker -> new int[2]);
            stat[0]++;
            stat[1] += (int) Math.min(Integer.MAX_VALUE, Math.max(0, endsMs[i] - startsMs[i]));
        }
        Set<Integer> kept = new HashSet<>();
        for (Map.Entry<Integer, int[]> entry : stats.entrySet()) {
            if (entry.getValue()[0] >= MIN_SPEAKER_LINES
                    && entry.getValue()[1] >= MIN_SPEAKER_MS) {
                kept.add(entry.getKey());
            }
        }
        if (kept.size() < 2) {
            Arrays.fill(assigned, -1);
            return assigned;
        }
        for (int i = 0; i < assigned.length; i++) {
            if (!kept.contains(assigned[i])) {
                assigned[i] = -1;
            }
        }
        return assigned;
    }

    @Override
    public void close() {
        diarization.release();
    }
}
