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

/**
 * Runs the selected vocal-separation pack (Spleeter or UVR) via the sherpa-onnx C API in
 * bounded chunks to cap memory.
 *
 * <p>Stem polarity differs per model: Spleeter's dedicated vocals model puts vocals at stem 0,
 * while instrumental-primary UVR models (Inst HQ 4, Kim Inst) predict the accompaniment, so
 * sherpa labels their output stem 0 and the vocals are the residual stem 1. The pack declares
 * which stem holds the vocals ({@link TranscribeModelPack#getVocalsStemIndex()}).
 */
public final class VocalSeparator implements AutoCloseable {

    private static final int INPUT_SAMPLE_RATE = 16_000;
    private static final int CHUNK_SECONDS = 20;
    /** Converted file name for UVR packs whose download lacks sherpa metadata. */
    private static final String SHERPA_MODEL_FILE = "model.sherpa.onnx";

    @Nullable
    private final SherpaOnnxCApi api;
    @Nullable
    private final Pointer handle;
    private final int outputSampleRate;
    private final int vocalsStem;
    private boolean closed;

    private VocalSeparator(SherpaOnnxCApi api, Pointer handle, int outputSampleRate,
                           int vocalsStem) {
        this.api = api;
        this.handle = handle;
        this.outputSampleRate = outputSampleRate;
        this.vocalsStem = vocalsStem;
    }

    /** @return If the shared runtime and the selected separation pack are ready. */
    public static boolean isAvailable(Context context) {
        return SharedOnnxRuntime.getCApi() != null
                && SharedOnnxRuntime.isRuntimeInstalled(context)
                && TranscribeModelManager.isPackInstalled(context,
                        TranscribeModelManager.getSelectedSeparationPack());
    }

    /** Creates a separator for the currently selected separation pack. */
    public static VocalSeparator create(Context context, int numThreads) throws IOException {
        return create(context, TranscribeModelManager.getSelectedSeparationPack(), numThreads);
    }

    public static VocalSeparator create(Context context, TranscribeModelPack pack,
                                        int numThreads) throws IOException {
        SherpaOnnxCApi api = SharedOnnxRuntime.getCApi();
        if (api == null || !SharedOnnxRuntime.loadRuntime(context)) {
            throw new IOException("Shared ONNX runtime is not loaded");
        }
        if (pack.getKind() != TranscribeModelPack.Kind.SEPARATION
                || pack.getSeparationEngine() == null) {
            throw new IOException("Not a vocal separation pack: " + pack.getId());
        }

        SherpaOnnxCApi.Config config = new SherpaOnnxCApi.Config();
        config.model = new SherpaOnnxCApi.ModelConfig();
        switch (pack.getSeparationEngine()) {
            case SPLEETER: {
                File vocals = TranscribeModelManager.getFile(context, pack, "vocals.fp16.onnx");
                File accompaniment = TranscribeModelManager.getFile(
                        context, pack, "accompaniment.fp16.onnx");
                if (!vocals.isFile() || !accompaniment.isFile()) {
                    throw new IOException("Spleeter model is not installed");
                }
                config.model.spleeter = new SherpaOnnxCApi.SpleeterModelConfig(
                        vocals.getAbsolutePath(), accompaniment.getAbsolutePath());
                config.model.uvr = new SherpaOnnxCApi.UvrModelConfig();
                break;
            }
            case UVR: {
                File model = resolveUvrModelFile(context, pack);
                config.model.spleeter = new SherpaOnnxCApi.SpleeterModelConfig();
                config.model.uvr = new SherpaOnnxCApi.UvrModelConfig();
                config.model.uvr.model = model.getAbsolutePath();
                break;
            }
            default:
                throw new IOException("Unsupported separation engine: "
                        + pack.getSeparationEngine());
        }
        config.model.num_threads = numThreads;
        config.model.debug = 0;
        config.model.provider = "cpu";
        config.write();

        Pointer handle = api.SherpaOnnxCreateOfflineSourceSeparation(config);
        if (handle == null) {
            throw new IOException("Could not create the vocal separator for " + pack.getId());
        }
        int sampleRate = api.SherpaOnnxOfflineSourceSeparationGetOutputSampleRate(handle);
        if (sampleRate <= 0) {
            api.SherpaOnnxDestroyOfflineSourceSeparation(handle);
            throw new IOException("Separator reported an invalid sample rate: " + sampleRate);
        }
        return new VocalSeparator(api, handle, sampleRate, pack.getVocalsStemIndex());
    }

    /**
     * Returns the UVR model file to load. Packs whose download already carries sherpa metadata
     * (the sherpa release files) are used as installed; Kim Inst's raw file is converted once by
     * injecting the metadata upstream adds, then cached next to it.
     */
    private static File resolveUvrModelFile(Context context, TranscribeModelPack pack)
            throws IOException {
        File raw = TranscribeModelManager.getFile(
                context, pack, pack.getRequiredFiles().get(0));
        if (!raw.isFile()) {
            throw new IOException("UVR model is not installed: " + pack.getId());
        }
        if (!pack.needsUvrMetadata()) {
            return raw;
        }
        File converted = TranscribeModelManager.getFile(context, pack, SHERPA_MODEL_FILE);
        synchronized (VocalSeparator.class) {
            if (!converted.isFile()) {
                UvrModelMetadata.convert(raw, converted, UvrModelMetadata.kimInstMetadata());
            }
        }
        return converted;
    }

    /** @return The isolated vocals as 16 kHz mono float PCM. */
    public float[] separateVocals(float[] mono16k) throws IOException {
        return separateVocals(mono16k, () -> false);
    }

    /** @return The isolated vocals as 16 kHz mono float PCM, checking cancellation per chunk. */
    public float[] separateVocals(float[] mono16k, BooleanSupplier isCancelled) throws IOException {
        if (api == null || handle == null) {
            throw new IOException("Vocal separator is closed");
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
            // Both engines accept mono input and reuse channel 0's STFT for channel 1
            // internally, so pass one channel instead of duplicating it here: passing the
            // same signal twice only repeats the STFT/iSTFT work in native code.
            try (Memory ch0 = new Memory((long) channel.length * Float.BYTES)) {
                ch0.write(0, channel, 0, channel.length);
                output = api.SherpaOnnxOfflineSourceSeparationProcess(
                        handle, new Pointer[]{ch0}, 1, channel.length, outputSampleRate);
            }
            if (output == null) {
                throw new IOException("Vocal separation failed on chunk "
                        + (start / inputChunkSamples));
            }
            try {
                if (output.num_stems <= vocalsStem) {
                    throw new IOException("Separator returned fewer stems than expected");
                }
                float[] vocalChunk = output.getStem(vocalsStem).getChannel(0);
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
