/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import android.content.Context;

import androidx.annotation.Nullable;

import com.sun.jna.Memory;
import com.sun.jna.Pointer;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.function.BooleanSupplier;

/** Runs Spleeter 2-stem fp16 via the sherpa-onnx C API in bounded chunks to cap memory. */
public final class SpleeterSeparator implements AutoCloseable {

    private static final int INPUT_SAMPLE_RATE = 16_000;
    private static final int CHUNK_SECONDS = 20;
    /** Spleeter 2-stem returns vocals at index 0 and accompaniment at index 1. */
    private static final int VOCALS_STEM = 0;

    @Nullable
    private final SherpaOnnxCApi api;
    @Nullable
    private final Pointer handle;
    private final int outputSampleRate;
    private boolean closed;

    private SpleeterSeparator(SherpaOnnxCApi api, Pointer handle, int outputSampleRate) {
        this.api = api;
        this.handle = handle;
        this.outputSampleRate = outputSampleRate;
    }

    /** @return If the shared runtime and the Spleeter pack are ready for vocal separation. */
    public static boolean isAvailable(Context context) {
        return SharedOnnxRuntime.getCApi() != null
                && SharedOnnxRuntime.isRuntimeInstalled(context)
                && TranscribeModelManager.isPackInstalled(
                        context, TranscribeModelPack.SPLEETER_2STEMS_FP16);
    }

    public static SpleeterSeparator create(Context context, int numThreads) throws IOException {
        SherpaOnnxCApi api = SharedOnnxRuntime.getCApi();
        if (api == null || !SharedOnnxRuntime.loadRuntime(context)) {
            throw new IOException("Shared ONNX runtime is not loaded");
        }
        TranscribeModelPack pack = TranscribeModelPack.SPLEETER_2STEMS_FP16;
        File vocals = TranscribeModelManager.getFile(context, pack, "vocals.fp16.onnx");
        File accompaniment = TranscribeModelManager.getFile(context, pack, "accompaniment.fp16.onnx");
        if (!vocals.isFile() || !accompaniment.isFile()) {
            throw new IOException("Spleeter model is not installed");
        }

        SherpaOnnxCApi.Config config = new SherpaOnnxCApi.Config();
        config.model = new SherpaOnnxCApi.ModelConfig();
        config.model.spleeter = new SherpaOnnxCApi.SpleeterModelConfig(
                vocals.getAbsolutePath(), accompaniment.getAbsolutePath());
        config.model.uvr = new SherpaOnnxCApi.UvrModelConfig();
        config.model.num_threads = numThreads;
        config.model.debug = 0;
        config.model.provider = "cpu";
        config.write();

        Pointer handle = api.SherpaOnnxCreateOfflineSourceSeparation(config);
        if (handle == null) {
            throw new IOException("Could not create the Spleeter separator");
        }
        int sampleRate = api.SherpaOnnxOfflineSourceSeparationGetOutputSampleRate(handle);
        if (sampleRate <= 0) {
            api.SherpaOnnxDestroyOfflineSourceSeparation(handle);
            throw new IOException("Spleeter reported an invalid sample rate: " + sampleRate);
        }
        return new SpleeterSeparator(api, handle, sampleRate);
    }

    /** @return The isolated vocals as 16 kHz mono float PCM. */
    public float[] separateVocals(float[] mono16k) throws IOException {
        return separateVocals(mono16k, () -> false);
    }

    /** @return The isolated vocals as 16 kHz mono float PCM, checking cancellation per chunk. */
    public float[] separateVocals(float[] mono16k, BooleanSupplier isCancelled) throws IOException {
        if (api == null || handle == null) {
            throw new IOException("Spleeter separator is closed");
        }
        if (mono16k.length == 0) {
            return new float[0];
        }
        BooleanSupplier cancelled = isCancelled != null ? isCancelled : () -> false;
        // Resample per chunk to avoid a whole 44.1 kHz copy in memory.
        int inputChunkSamples = CHUNK_SECONDS * INPUT_SAMPLE_RATE;
        float[] vocals = new float[mono16k.length];

        for (int start = 0; start < mono16k.length; start += inputChunkSamples) {
            if (cancelled.getAsBoolean()) {
                return new float[0];
            }
            int length = Math.min(inputChunkSamples, mono16k.length - start);
            float[] channel = resampleLinear(
                    Arrays.copyOfRange(mono16k, start, start + length),
                    INPUT_SAMPLE_RATE, outputSampleRate);

            SherpaOnnxCApi.Output output;
            try (Memory ch0 = new Memory((long) channel.length * Float.BYTES);
                 Memory ch1 = new Memory((long) channel.length * Float.BYTES)) {
                ch0.write(0, channel, 0, channel.length);
                ch1.write(0, channel, 0, channel.length);
                output = api.SherpaOnnxOfflineSourceSeparationProcess(
                        handle, new Pointer[]{ch0, ch1}, 2, channel.length, outputSampleRate);
            }
            if (output == null) {
                throw new IOException("Spleeter failed on chunk "
                        + (start / inputChunkSamples));
            }
            try {
                if (output.num_stems <= VOCALS_STEM) {
                    throw new IOException("Spleeter returned fewer stems than expected");
                }
                float[] vocalChunk = output.getStem(VOCALS_STEM).getChannel(0);
                float[] resampled = resampleLinear(
                        vocalChunk, outputSampleRate, INPUT_SAMPLE_RATE, length);
                System.arraycopy(resampled, 0, vocals, start, length);
            } finally {
                api.SherpaOnnxDestroySourceSeparationOutput(output.getPointer());
            }
        }
        return vocals;
    }

    /** Linear resampling is sufficient for the 8 kHz speech band sent to the ASR models. */
    static float[] resampleLinear(float[] input, int fromRate, int toRate) {
        if (fromRate == toRate || input.length == 0) {
            return input;
        }
        int outputLength = Math.max(1, (int) Math.round((double) input.length * toRate / fromRate));
        return resampleLinear(input, fromRate, toRate, outputLength);
    }

    private static float[] resampleLinear(float[] input, int fromRate, int toRate,
                                          int outputLength) {
        float[] output = new float[outputLength];
        if (input.length == 0) {
            return output;
        }
        double step = (double) fromRate / toRate;
        for (int i = 0; i < outputLength; i++) {
            double position = i * step;
            int left = Math.min((int) position, input.length - 1);
            int right = Math.min(left + 1, input.length - 1);
            float fraction = (float) (position - left);
            output[i] = input[left] + (input[right] - input[left]) * fraction;
        }
        return output;
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (api != null && handle != null) {
            api.SherpaOnnxDestroyOfflineSourceSeparation(handle);
        }
    }
}
