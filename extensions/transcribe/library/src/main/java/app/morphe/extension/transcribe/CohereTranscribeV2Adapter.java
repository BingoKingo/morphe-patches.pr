/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import android.content.Context;

import com.k2fsa.sherpa.onnx.OfflineCohereTranscribeModelConfig;
import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizerResult;
import com.k2fsa.sherpa.onnx.OfflineStream;

import androidx.annotation.Nullable;

import java.io.File;
import java.io.IOException;

/** Cohere Transcribe 2 adapter; requires the pinned runtime with v2 options (see SharedOnnxRuntime). */
final class CohereTranscribeV2Adapter implements AsrAdapter {

    private final OfflineRecognizer recognizer;
    private final String language;
    @Nullable
    private String lastLanguage;

    CohereTranscribeV2Adapter(Context context, int numThreads, String language) throws IOException {
        if (!SharedOnnxRuntime.supportsCohereTranscribeV2()) {
            throw new IOException("Cohere Transcribe 2 requires a newer sherpa-onnx runtime");
        }
        this.language = language == null || language.isEmpty() ? "auto" : language;
        TranscribeModelPack pack = TranscribeModelPack.COHERE_TRANSCRIBE_2_NANO_INT8;
        File directory = TranscribeModelManager.getInstallDirectory(context, pack);
        for (String relative : pack.getRequiredFiles()) {
            if (!new File(directory, relative).isFile()) {
                throw new IOException("Cohere Transcribe 2 is not installed: " + relative);
            }
        }
        OfflineCohereTranscribeModelConfig cohere = OfflineCohereTranscribeModelConfig.builder()
                .setEncoder(new File(directory, "cohere-encoder.int8.onnx").getAbsolutePath())
                .setDecoder(new File(directory, "cohere-decoder.int8.onnx").getAbsolutePath())
                .build();
        OfflineModelConfig model = OfflineModelConfig.builder()
                .setCohereTranscribe(cohere)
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
        return TranscribeModelPack.COHERE_TRANSCRIBE_2_NANO_INT8.getId();
    }

    @Override
    public String transcribe(float[] samples) {
        if (samples.length == 0) {
            return "";
        }
        OfflineStream stream = recognizer.createStream();
        try {
            stream.setOption("language", language);
            stream.setOption("transcript_mode", "verbatim");
            stream.acceptWaveform(samples, AudioDecoder.SAMPLE_RATE);
            recognizer.decode(stream);
            OfflineRecognizerResult result = recognizer.getResult(stream);
            lastLanguage = result.getLang();
            return result.getText().trim();
        } finally {
            stream.release();
        }
    }

    @Override
    @Nullable
    public String getLanguage() {
        return lastLanguage != null && !lastLanguage.isEmpty() ? lastLanguage : language;
    }

    @Override
    public void close() {
        recognizer.release();
    }
}
