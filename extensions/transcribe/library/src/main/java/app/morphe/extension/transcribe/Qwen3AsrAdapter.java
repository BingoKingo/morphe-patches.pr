/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import android.content.Context;

import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineQwen3AsrModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizerResult;
import com.k2fsa.sherpa.onnx.OfflineStream;

import androidx.annotation.Nullable;

import java.io.File;
import java.io.IOException;

/** Qwen3-ASR-0.6B int8: multilingual ASR with punctuation, the default offline lyrics model. */
final class Qwen3AsrAdapter implements AsrAdapter {

    private final OfflineRecognizer recognizer;
    /** English language name hint ("Chinese", "Korean", …), or null for auto detection. */
    @Nullable
    private final String languageName;
    @Nullable
    private String lastLanguage;

    Qwen3AsrAdapter(Context context, int numThreads, @Nullable String languageName)
            throws IOException {
        this.languageName = languageName;
        TranscribeModelPack pack = TranscribeModelPack.QWEN3_ASR_0_6B_INT8;
        File directory = TranscribeModelManager.getInstallDirectory(context, pack);
        for (String relative : pack.getRequiredFiles()) {
            if (!new File(directory, relative).isFile()) {
                throw new IOException("Qwen3 ASR is not installed: " + relative);
            }
        }
        OfflineQwen3AsrModelConfig qwen3 = OfflineQwen3AsrModelConfig.builder()
                .setConvFrontend(new File(directory, "conv_frontend.onnx").getAbsolutePath())
                .setEncoder(new File(directory, "encoder.int8.onnx").getAbsolutePath())
                .setDecoder(new File(directory, "decoder.int8.onnx").getAbsolutePath())
                .setTokenizer(new File(directory, "tokenizer").getAbsolutePath())
                .build();
        OfflineModelConfig model = OfflineModelConfig.builder()
                .setQwen3Asr(qwen3)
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
        return TranscribeModelPack.QWEN3_ASR_0_6B_INT8.getId();
    }

    @Override
    public String transcribe(float[] samples) {
        if (samples.length == 0) {
            return "";
        }
        OfflineStream stream = recognizer.createStream();
        try {
            // The sherpa Qwen3 stack reads this option as an English language name in the
            // prompt ("language Chinese"); auto runs leave it unset.
            if (languageName != null && !languageName.isEmpty()) {
                stream.setOption("language", languageName);
            }
            stream.acceptWaveform(samples, AudioDecoder.SAMPLE_RATE);
            recognizer.decode(stream);
            OfflineRecognizerResult result = recognizer.getResult(stream);
            // Pinned sherpa runtimes leave result.lang unset for Qwen3, so the hint we sent
            // is the most reliable language we have.
            String detected = result.getLang();
            lastLanguage = detected != null && !detected.isEmpty() ? detected : languageName;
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
    public void close() {
        recognizer.release();
    }
}
