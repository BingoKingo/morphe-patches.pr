/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Build;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.function.BooleanSupplier;

/** Decodes supported Android audio codecs to 16 kHz mono float PCM. */
public final class AudioDecoder {

    public static final int SAMPLE_RATE = 16_000;
    /** Caps whole-audio PCM memory on long recordings. */
    private static final int MAX_AUDIO_SECONDS = 20 * 60;

    private AudioDecoder() {
    }

    /** @return 16 kHz mono float samples in [-1, 1]. */
    public static float[] decode(File audioFile, BooleanSupplier isCancelled) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        boolean codecStarted = false;
        try {
            extractor.setDataSource(audioFile.getAbsolutePath());
            int trackIndex = selectAudioTrack(extractor);
            if (trackIndex < 0) {
                throw new IOException("No audio track in " + audioFile.getName());
            }
            extractor.selectTrack(trackIndex);
            MediaFormat format = extractor.getTrackFormat(trackIndex);
            String mime = format.getString(MediaFormat.KEY_MIME);
            if (mime == null) {
                throw new IOException("Audio track has no MIME type");
            }
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(format, null, null, 0);
            codec.start();
            codecStarted = true;

            int channelCount = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            int sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            int encoding = outEncoding(format);
            PcmBuffer pcm = new PcmBuffer();

            ByteBuffer[] inputBuffers = codec.getInputBuffers();
            ByteBuffer[] outputBuffers = codec.getOutputBuffers();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean outputDone = false;
            while (!outputDone) {
                if (isCancelled != null && isCancelled.getAsBoolean()) {
                    return new float[0];
                }
                if (!inputDone) {
                    int inputIndex = codec.dequeueInputBuffer(10_000);
                    if (inputIndex >= 0) {
                        ByteBuffer input = getBuffer(inputBuffers, codec, inputIndex, true);
                        input.clear();
                        int size = extractor.readSampleData(input, 0);
                        if (size < 0) {
                            codec.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(inputIndex, 0, size,
                                    extractor.getSampleTime(), extractor.getSampleFlags());
                            extractor.advance();
                        }
                    }
                }
                int outputIndex = codec.dequeueOutputBuffer(info, 10_000);
                if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat outFormat = codec.getOutputFormat();
                    channelCount = outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    sampleRate = outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    encoding = outEncoding(outFormat);
                    outputBuffers = codec.getOutputBuffers();
                } else if (outputIndex == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) {
                    outputBuffers = codec.getOutputBuffers();
                } else if (outputIndex >= 0) {
                    ByteBuffer output = getBuffer(outputBuffers, codec, outputIndex, false);
                    output.position(info.offset);
                    output.limit(info.offset + info.size);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && info.size > 0) {
                        pcm.append(output, channelCount, sampleRate, encoding);
                    }
                    codec.releaseOutputBuffer(outputIndex, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true;
                    }
                }
            }
            return pcm.toMono16k();
        } catch (RuntimeException ex) {
            throw new IOException("Could not decode " + audioFile.getName(), ex);
        } finally {
            if (codec != null) {
                if (codecStarted) {
                    try {
                        codec.stop();
                    } catch (RuntimeException ignored) {
                        // Keep the original decode error.
                    }
                }
                codec.release();
            }
            extractor.release();
        }
    }

    private static int selectAudioTrack(MediaExtractor extractor) {
        for (int i = 0; i < extractor.getTrackCount(); i++) {
            String mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("audio/")) {
                return i;
            }
        }
        return -1;
    }

    private static ByteBuffer getBuffer(ByteBuffer[] legacy, MediaCodec codec, int index,
                                        boolean input) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            return input ? codec.getInputBuffer(index) : codec.getOutputBuffer(index);
        }
        ByteBuffer buffer = legacy[index];
        buffer.clear();
        return buffer;
    }

    private static int outEncoding(MediaFormat format) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return format.getInteger(MediaFormat.KEY_PCM_ENCODING,
                    android.media.AudioFormat.ENCODING_PCM_16BIT);
        }
        return android.media.AudioFormat.ENCODING_PCM_16BIT;
    }

    /** Accumulates decoded interleaved PCM and resamples it once at the end. */
    private static final class PcmBuffer {
        private float[] samples = new float[16_384];
        private int length;
        private int sourceSampleRate = SAMPLE_RATE;

        void append(ByteBuffer output, int channelCount, int sampleRate, int encoding)
                throws IOException {
            if (channelCount <= 0 || sampleRate <= 0) {
                return;
            }
            sourceSampleRate = sampleRate;
            ByteBuffer buffer = output.order(ByteOrder.LITTLE_ENDIAN);
            int frames = encoding == android.media.AudioFormat.ENCODING_PCM_FLOAT
                    ? buffer.remaining() / (channelCount * Float.BYTES)
                    : buffer.remaining() / (channelCount * Short.BYTES);
            if ((long) (length + frames) > (long) MAX_AUDIO_SECONDS * Math.max(sampleRate, SAMPLE_RATE)) {
                throw new IOException("Audio exceeds " + MAX_AUDIO_SECONDS / 60 + " minutes");
            }
            ensureCapacity(length + frames);
            for (int frame = 0; frame < frames; frame++) {
                float mono = 0;
                for (int channel = 0; channel < channelCount; channel++) {
                    float value = encoding == android.media.AudioFormat.ENCODING_PCM_FLOAT
                            ? buffer.getFloat()
                            : buffer.getShort() / 32768f;
                    mono += value;
                }
                samples[length++] = mono / channelCount;
            }
        }

        float[] toMono16k() {
            if (length == 0) {
                return new float[0];
            }
            if (sourceSampleRate == SAMPLE_RATE) {
                float[] result = new float[length];
                System.arraycopy(samples, 0, result, 0, length);
                return result;
            }
            float[] result = new float[Math.max(1,
                    (int) Math.round((double) length * SAMPLE_RATE / sourceSampleRate))];
            double step = (double) sourceSampleRate / SAMPLE_RATE;
            for (int i = 0; i < result.length; i++) {
                double position = i * step;
                int left = Math.min((int) position, Math.max(0, length - 1));
                int right = Math.min(left + 1, Math.max(0, length - 1));
                float fraction = (float) (position - left);
                result[i] = length == 0 ? 0
                        : samples[left] + (samples[right] - samples[left]) * fraction;
            }
            return result;
        }

        private void ensureCapacity(int required) {
            if (required <= samples.length) {
                return;
            }
            int newCapacity = Math.max(required, samples.length * 2);
            float[] expanded = new float[newCapacity];
            System.arraycopy(samples, 0, expanded, 0, length);
            samples = expanded;
        }
    }
}
