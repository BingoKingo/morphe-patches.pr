/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import android.content.Context;

import com.k2fsa.sherpa.onnx.SileroVadModelConfig;
import com.k2fsa.sherpa.onnx.SpeechSegment;
import com.k2fsa.sherpa.onnx.Vad;
import com.k2fsa.sherpa.onnx.VadModelConfig;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Splits isolated vocals into speech segments whose bounds become line-level LRC timestamps. */
public final class VadSegmenter {

    private static final int WINDOW_SIZE = 512;
    private static final int SAMPLE_RATE = AudioDecoder.SAMPLE_RATE;

    /** A speech segment holding its 16 kHz mono samples and timestamps in milliseconds. */
    public static final class Segment {
        private final long startMs;
        private final long endMs;
        private final float[] samples;

        Segment(long startMs, long endMs, float[] samples) {
            this.startMs = startMs;
            this.endMs = endMs;
            this.samples = samples;
        }

        public long getStartMs() {
            return startMs;
        }

        public long getEndMs() {
            return endMs;
        }

        public float[] getSamples() {
            return samples;
        }
    }

    private VadSegmenter() {
    }

    /** @return Speech segments of the given 16 kHz mono PCM. Caller must ensure the runtime is loaded. */
    public static List<Segment> segment(Context context, float[] samples) throws IOException {
        TranscribeModelPack pack = TranscribeModelPack.SILERO_VAD;
        File model = TranscribeModelManager.getFile(context, pack, "silero_vad.onnx");
        if (!model.isFile()) {
            throw new IOException("Silero VAD model is not installed");
        }
        SileroVadModelConfig silero = SileroVadModelConfig.builder()
                .setModel(model.getAbsolutePath())
                .setThreshold(0.5f)
                .setMinSilenceDuration(0.25f)
                .setMinSpeechDuration(0.5f)
                .setMaxSpeechDuration(15.0f)
                .setWindowSize(WINDOW_SIZE)
                .build();
        VadModelConfig config = VadModelConfig.builder()
                .setSileroVadModelConfig(silero)
                .setSampleRate(SAMPLE_RATE)
                .setNumThreads(1)
                .setDebug(false)
                .setProvider("cpu")
                .build();

        Vad vad = new Vad(config);
        List<Segment> segments = new ArrayList<>();
        try {
            for (int offset = 0; offset < samples.length; offset += WINDOW_SIZE) {
                int length = Math.min(WINDOW_SIZE, samples.length - offset);
                float[] window = new float[length];
                System.arraycopy(samples, offset, window, 0, length);
                vad.acceptWaveform(window);
                collectSegments(vad, segments);
            }
            vad.flush();
            collectSegments(vad, segments);
            return segments;
        } finally {
            vad.release();
        }
    }

    /** Must drain completed segments during feeding, not only after flush. */
    private static void collectSegments(Vad vad, List<Segment> segments) {
        while (!vad.empty()) {
            SpeechSegment speech = vad.front();
            vad.pop();
            if (speech == null) {
                continue;
            }
            float[] speechSamples = speech.getSamples();
            if (speechSamples == null || speechSamples.length == 0) {
                continue;
            }
            long startMs = speech.getStart() * 1000L / SAMPLE_RATE;
            long endMs = startMs + speechSamples.length * 1000L / SAMPLE_RATE;
            segments.add(new Segment(startMs, endMs, speechSamples));
        }
    }
}
