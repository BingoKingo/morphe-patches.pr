/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import android.content.Context;

import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizerResult;
import com.k2fsa.sherpa.onnx.OfflineStream;
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig;

import androidx.annotation.Nullable;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Whisper large-v3-turbo int8: multilingual ASR whose decoder reports token timestamps. */
final class WhisperAsrAdapter implements AsrAdapter {

    private final OfflineRecognizer recognizer;
    @Nullable
    private String lastLanguage;
    private List<WordTiming> lastWordTimings = Collections.emptyList();

    WhisperAsrAdapter(Context context, int numThreads, @Nullable String languageCode)
            throws IOException {
        TranscribeModelPack pack = TranscribeModelPack.WHISPER_LARGE_V3_TURBO;
        File directory = TranscribeModelManager.getInstallDirectory(context, pack);
        for (String relative : pack.getRequiredFiles()) {
            if (!new File(directory, relative).isFile()) {
                throw new IOException("Whisper is not installed: " + relative);
            }
        }
        OfflineWhisperModelConfig whisper = OfflineWhisperModelConfig.builder()
                .setEncoder(new File(directory, "turbo-encoder.int8.onnx").getAbsolutePath())
                .setDecoder(new File(directory, "turbo-decoder.int8.onnx").getAbsolutePath())
                .setLanguage(languageCode == null ? "" : languageCode)
                .setTask("transcribe")
                .setEnableTokenTimestamps(true)
                .build();
        OfflineModelConfig model = OfflineModelConfig.builder()
                .setWhisper(whisper)
                .setTokens(new File(directory, "turbo-tokens.txt").getAbsolutePath())
                .setNumThreads(numThreads)
                .setProvider("cpu")
                .setDebug(false)
                .build();
        OfflineRecognizerConfig config = OfflineRecognizerConfig.builder()
                .setOfflineModelConfig(model)
                .setDecodingMethod("greedy_search")
                .build();
        recognizer = new OfflineRecognizer(config);
    }

    @Override
    public String getModelId() {
        return TranscribeModelPack.WHISPER_LARGE_V3_TURBO.getId();
    }

    @Override
    public String transcribe(float[] samples) {
        if (samples.length == 0) {
            lastWordTimings = Collections.emptyList();
            return "";
        }
        OfflineStream stream = recognizer.createStream();
        try {
            stream.acceptWaveform(samples, AudioDecoder.SAMPLE_RATE);
            recognizer.decode(stream);
            OfflineRecognizerResult result = recognizer.getResult(stream);
            lastLanguage = result.getLang();
            long durationMs = samples.length * 1000L / AudioDecoder.SAMPLE_RATE;
            lastWordTimings = mergeTokenTimings(result.getTokens(), result.getTimestamps(),
                    durationMs);
            return result.getText().trim();
        } finally {
            stream.release();
        }
    }

    @Override
    @Nullable
    public String getLanguage() {
        return lastLanguage;
    }

    @Override
    public List<WordTiming> getLastWordTimings() {
        return lastWordTimings;
    }

    /**
     * Merges decoder token timestamps into words: a token starting a new word (leading
     * space or the Ġ byte marker) closes the previous word at its own timestamp, and the
     * last word ends at the segment end. Special tokens are skipped. Pure for testing.
     */
    static List<WordTiming> mergeTokenTimings(@Nullable String[] tokens,
                                              @Nullable float[] timestampsSec,
                                              long segmentDurationMs) {
        if (tokens == null || timestampsSec == null
                || tokens.length == 0 || timestampsSec.length == 0) {
            return Collections.emptyList();
        }
        int count = Math.min(tokens.length, timestampsSec.length);
        List<WordTiming> words = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        long currentStartMs = -1;
        for (int i = 0; i < count; i++) {
            String token = tokens[i] == null ? "" : tokens[i];
            if (token.isEmpty() || token.startsWith("<|")) {
                continue;
            }
            long tsMs = Math.round(timestampsSec[i] * 1000f);
            boolean boundary = false;
            String piece = token;
            if (piece.startsWith("Ġ")) {
                boundary = true;
                piece = piece.substring(1);
            } else if (piece.charAt(0) == ' ' || piece.charAt(0) == '\n'
                    || piece.charAt(0) == '\t') {
                boundary = true;
                piece = piece.trim();
            }
            if (piece.isEmpty()) {
                continue;
            }
            if (boundary && current.length() > 0) {
                addWord(words, current, currentStartMs, tsMs);
                current.setLength(0);
            }
            if (current.length() == 0) {
                currentStartMs = tsMs;
            }
            current.append(piece);
        }
        if (current.length() > 0) {
            addWord(words, current, currentStartMs,
                    Math.max(segmentDurationMs, currentStartMs));
        }
        // Enhanced LRC writes the space after a word from this flag; Latin words need it
        // between them, CJK words are written without spaces and must not gain any.
        List<WordTiming> spaced = new ArrayList<>(words.size());
        for (int i = 0; i < words.size(); i++) {
            WordTiming word = words.get(i);
            boolean spaceAfter = i < words.size() - 1 && !endsWithCjk(word.getText());
            spaced.add(spaceAfter == word.hasSpaceAfter() ? word
                    : new WordTiming(word.getStartMs(), word.getEndMs(), word.getText(),
                            spaceAfter));
        }
        return spaced;
    }

    private static boolean endsWithCjk(String text) {
        if (text.isEmpty()) {
            return false;
        }
        char last = text.charAt(text.length() - 1);
        return ScriptCounts.isHan(last) || ScriptCounts.isKana(last)
                || ScriptCounts.isAnyHangul(last);
    }

    private static void addWord(List<WordTiming> words, StringBuilder text,
                                long startMs, long endMs) {
        String word = text.toString().trim();
        if (!word.isEmpty() && startMs >= 0) {
            words.add(new WordTiming(startMs, Math.max(endMs, startMs), word, false));
        }
    }

    @Override
    public void close() {
        recognizer.release();
    }
}
