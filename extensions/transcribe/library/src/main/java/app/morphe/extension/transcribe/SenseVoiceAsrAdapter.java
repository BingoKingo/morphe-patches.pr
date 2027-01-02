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
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig;
import com.k2fsa.sherpa.onnx.OfflineStream;

import androidx.annotation.Nullable;

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.List;

/**
 * SenseVoiceSmall int8: fast CTC ASR for Chinese/English/Japanese/Korean/Cantonese with token
 * timestamps. Inverse text normalization is on, which also yields punctuation on this export.
 */
final class SenseVoiceAsrAdapter implements AsrAdapter {

    private final OfflineRecognizer recognizer;
    @Nullable
    private String lastLanguage;
    private List<WordTiming> lastWordTimings = Collections.emptyList();

    SenseVoiceAsrAdapter(Context context, int numThreads, @Nullable String languageCode)
            throws IOException {
        TranscribeModelPack pack = TranscribeModelPack.SENSE_VOICE_INT8;
        File directory = TranscribeModelManager.getInstallDirectory(context, pack);
        for (String relative : pack.getRequiredFiles()) {
            if (!new File(directory, relative).isFile()) {
                throw new IOException("SenseVoice is not installed: " + relative);
            }
        }
        OfflineSenseVoiceModelConfig senseVoice = OfflineSenseVoiceModelConfig.builder()
                .setModel(new File(directory, "model.int8.onnx").getAbsolutePath())
                .setLanguage(languageCode == null ? "auto" : languageCode)
                .setInverseTextNormalization(true)
                .build();
        OfflineModelConfig model = OfflineModelConfig.builder()
                .setSenseVoice(senseVoice)
                .setTokens(new File(directory, "tokens.txt").getAbsolutePath())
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
        return TranscribeModelPack.SENSE_VOICE_INT8.getId();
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
            lastLanguage = stripLangTag(result.getLang());
            long durationMs = samples.length * 1000L / AudioDecoder.SAMPLE_RATE;
            lastWordTimings = WhisperAsrAdapter.mergeTokenTimings(
                    result.getTokens(), result.getTimestamps(), durationMs);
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

    /** SenseVoice reports tags like {@code <|zh|>} instead of a bare code. */
    @Nullable
    private static String stripLangTag(@Nullable String lang) {
        if (lang == null) {
            return null;
        }
        String value = lang.trim().replace("<|", "").replace("|>", "").trim();
        return value.isEmpty() ? null : value;
    }

    @Override
    public void close() {
        recognizer.release();
    }
}
