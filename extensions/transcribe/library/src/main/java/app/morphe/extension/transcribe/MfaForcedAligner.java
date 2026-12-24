/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import android.content.Context;

import com.k2fsa.sherpa.onnx.AlignmentInterval;
import com.k2fsa.sherpa.onnx.AlignmentTier;
import com.k2fsa.sherpa.onnx.ForcedAligner;
import com.k2fsa.sherpa.onnx.ForcedAlignerConfig;
import com.k2fsa.sherpa.onnx.ForcedAlignmentResult;
import com.k2fsa.sherpa.onnx.OfflineStream;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import app.morphe.extension.shared.Logger;

/** Aligns word timings inside each line after ASR, using a pinned MFA model. */
final class MfaForcedAligner implements AutoCloseable {

    private static final float MS_PER_SECOND = 1000f;

    private final ForcedAligner aligner;
    private boolean closed;

    private MfaForcedAligner(ForcedAligner aligner) {
        this.aligner = aligner;
    }

    static MfaForcedAligner create(Context context, TranscribeModelPack pack) throws IOException {
        if (pack.getKind() != TranscribeModelPack.Kind.ALIGNMENT) {
            throw new IOException("Not a forced-alignment pack: " + pack.getId());
        }
        File directory = TranscribeModelManager.getInstallDirectory(context, pack);
        for (String relative : pack.getRequiredFiles()) {
            if (!new File(directory, relative).isFile()) {
                throw new IOException("Forced alignment model is not installed: " + relative);
            }
        }
        ForcedAlignerConfig config = new ForcedAlignerConfig();
        config.modelDir = directory.getAbsolutePath();
        config.lexicon = new File(directory, "lexicon.txt").getAbsolutePath();
        config.debug = false;
        return new MfaForcedAligner(new ForcedAligner(config));
    }

    /**
     * @param samples     16 kHz mono samples of one VAD speech segment.
     * @param text        The line-level transcript of that segment.
     * @param offsetMs    Start time of the segment in the full track, in milliseconds.
     * @return Word timings in track time, or an empty list when alignment finds no words.
     */
    List<WordTiming> align(float[] samples, String text, long offsetMs) {
        if (closed || samples.length == 0 || text.trim().isEmpty()) {
            return Collections.emptyList();
        }
        List<AlignmentInterval> intervals = compute(samples, text);
        if (intervals.isEmpty()) {
            intervals = compute(samples, normalizeAlignmentText(text));
        }
        return toWordTimings(intervals, text, offsetMs);
    }

    private List<AlignmentInterval> compute(float[] samples, String text) {
        OfflineStream stream = aligner.createStream();
        try {
            stream.acceptWaveform(samples, AudioDecoder.SAMPLE_RATE);
            ForcedAlignmentResult result = aligner.compute(stream, text);
            if (result == null || result.getTiers() == null) {
                return Collections.emptyList();
            }
            for (AlignmentTier tier : result.getTiers()) {
                if (tier != null && "words".equalsIgnoreCase(tier.getName())
                        && tier.getIntervals() != null) {
                    return tier.getIntervals();
                }
            }
            return Collections.emptyList();
        } catch (RuntimeException ex) {
            Logger.printDebug(() -> "Forced alignment failed for line: " + text, ex);
            return Collections.emptyList();
        } finally {
            stream.release();
        }
    }

    /** Pure helper: converts aligner word intervals into absolute-track word timings. */
    static List<WordTiming> toWordTimings(List<AlignmentInterval> intervals, String lineText,
                                          long offsetMs) {
        List<WordTiming> words = new ArrayList<>(intervals.size());
        int cursor = 0;
        for (int i = 0; i < intervals.size(); i++) {
            AlignmentInterval interval = intervals.get(i);
            if (interval == null) {
                continue;
            }
            String text = interval.getText() == null ? "" : interval.getText().trim();
            if (text.isEmpty()) {
                continue;
            }
            int found = lineText.indexOf(text, cursor);
            boolean spaceAfter;
            if (found >= 0) {
                int after = found + text.length();
                spaceAfter = after < lineText.length()
                        && Character.isWhitespace(lineText.charAt(after));
                cursor = after;
            } else {
                spaceAfter = i + 1 < intervals.size()
                        && intervals.get(i + 1) != null
                        && interval.getEnd() < intervals.get(i + 1).getStart();
            }
            long startMs = offsetMs + Math.round(interval.getStart() * MS_PER_SECOND);
            long endMs = offsetMs + Math.round(interval.getEnd() * MS_PER_SECOND);
            words.add(new WordTiming(startMs, endMs, text, spaceAfter));
        }
        return words;
    }

    /** Strips punctuation absent from MFA lexicons. */
    static String normalizeAlignmentText(String text) {
        StringBuilder out = new StringBuilder(text.length());
        boolean pendingSpace = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                if (pendingSpace && out.length() > 0) {
                    out.append(' ');
                }
                pendingSpace = false;
                out.append(Character.toLowerCase(c));
            } else if (Character.isWhitespace(c)) {
                pendingSpace = true;
            }
        }
        return out.toString().trim();
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        aligner.release();
    }
}
