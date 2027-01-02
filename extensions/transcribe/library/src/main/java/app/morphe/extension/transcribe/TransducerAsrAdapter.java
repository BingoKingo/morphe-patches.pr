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
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig;

import androidx.annotation.Nullable;

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.List;

/**
 * Shared offline transducer adapter for the NeMo-transducer packs (Parakeet v3, GigaAM
 * Multilingual-v2) and the single-language TinyASR Zipformer/Zapformer packs. Language is
 * auto-detected by these models themselves, so no hint is passed. Encoder/decoder/joiner file
 * names are taken from the pack's required files by prefix, since exports differ
 * (int8 vs fp32 decoder/joiner, external encoder weights for Parakeet).
 */
final class TransducerAsrAdapter implements AsrAdapter {

    private final TranscribeModelPack pack;
    private final OfflineRecognizer recognizer;
    @Nullable
    private String lastLanguage;
    private List<WordTiming> lastWordTimings = Collections.emptyList();

    TransducerAsrAdapter(Context context, TranscribeModelPack pack, int numThreads)
            throws IOException {
        this.pack = pack;
        File directory = TranscribeModelManager.getInstallDirectory(context, pack);
        for (String relative : pack.getRequiredFiles()) {
            if (!new File(directory, relative).isFile()) {
                throw new IOException("Transducer model is not installed: " + relative);
            }
        }
        OfflineTransducerModelConfig transducer = OfflineTransducerModelConfig.builder()
                .setEncoder(requiredFile(directory, pack, "encoder").getAbsolutePath())
                .setDecoder(requiredFile(directory, pack, "decoder").getAbsolutePath())
                .setJoiner(requiredFile(directory, pack, "joiner").getAbsolutePath())
                .build();
        // Parakeet ships an ort.config disabling ORT weight prepacking for its
        // external-data encoder; sherpa forwards provider config files after "cpu:".
        File ortConfig = new File(directory, "ort.config");
        String provider = ortConfig.isFile() ? "cpu:" + ortConfig.getAbsolutePath() : "cpu";
        OfflineModelConfig model = OfflineModelConfig.builder()
                .setTransducer(transducer)
                .setTokens(new File(directory, "tokens.txt").getAbsolutePath())
                .setModelType(pack.getAsrEngine() == TranscribeModelPack.AsrEngine.TRANSDUCER_TINY_ASR
                        ? "tiny_asr" : "nemo_transducer")
                .setNumThreads(numThreads)
                .setProvider(provider)
                .setDebug(false)
                .build();
        OfflineRecognizerConfig config = OfflineRecognizerConfig.builder()
                .setOfflineModelConfig(model)
                .setDecodingMethod("greedy_search")
                .build();
        recognizer = new OfflineRecognizer(config);
    }

    private static File requiredFile(File directory, TranscribeModelPack pack, String prefix)
            throws IOException {
        for (String relative : pack.getRequiredFiles()) {
            String name = new File(relative).getName();
            if (name.startsWith(prefix) && name.endsWith(".onnx")) {
                return new File(directory, relative);
            }
        }
        throw new IOException("Transducer pack has no " + prefix + " model: " + pack.getId());
    }

    @Override
    public String getModelId() {
        return pack.getId();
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
