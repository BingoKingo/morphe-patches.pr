/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;

import java.util.Arrays;
import java.util.List;

/** Source-separation C API layouts; v2.0.4 Java bindings do not expose them. */
interface SherpaOnnxCApi extends Library {

    class SpleeterModelConfig extends Structure {
        public String vocals;
        public String accompaniment;

        public SpleeterModelConfig() {
            super();
        }

        public SpleeterModelConfig(String vocals, String accompaniment) {
            this.vocals = vocals;
            this.accompaniment = accompaniment;
        }

        @Override
        protected List<String> getFieldOrder() {
            return Arrays.asList("vocals", "accompaniment");
        }
    }

    class UvrModelConfig extends Structure {
        public String model;

        public UvrModelConfig() {
            super();
        }

        @Override
        protected List<String> getFieldOrder() {
            return Arrays.asList("model");
        }
    }

    class ModelConfig extends Structure {
        public SpleeterModelConfig spleeter;
        public UvrModelConfig uvr;
        public int num_threads;
        public int debug;
        public String provider;

        public ModelConfig() {
            super();
        }

        @Override
        protected List<String> getFieldOrder() {
            return Arrays.asList("spleeter", "uvr", "num_threads", "debug", "provider");
        }
    }

    class Config extends Structure {
        public ModelConfig model;

        public Config() {
            super();
        }

        @Override
        protected List<String> getFieldOrder() {
            return Arrays.asList("model");
        }
    }

    class Stem extends Structure {
        /** Points to an array of {@code num_channels} float arrays, each of length {@code n}. */
        public Pointer samples;
        public int num_channels;
        public int n;

        public Stem() {
            super();
        }

        public Stem(Pointer pointer) {
            super(pointer);
            read();
        }

        float[] getChannel(int channel) {
            if (channel < 0 || channel >= num_channels) {
                throw new IndexOutOfBoundsException("Channel " + channel);
            }
            Pointer channelPointer = samples.getPointer((long) channel * Native.POINTER_SIZE);
            return channelPointer.getFloatArray(0, n);
        }

        @Override
        protected List<String> getFieldOrder() {
            return Arrays.asList("samples", "num_channels", "n");
        }
    }

    class Output extends Structure {
        /** Points to an array of {@code num_stems} stems. */
        public Pointer stems;
        public int num_stems;
        public int sample_rate;

        public Output() {
            super();
        }

        Stem getStem(int index) {
            if (index < 0 || index >= num_stems) {
                throw new IndexOutOfBoundsException("Stem " + index);
            }
            return new Stem(stems.share((long) index * new Stem().size()));
        }

        @Override
        protected List<String> getFieldOrder() {
            return Arrays.asList("stems", "num_stems", "sample_rate");
        }
    }

    Pointer SherpaOnnxCreateOfflineSourceSeparation(Config config);

    void SherpaOnnxDestroyOfflineSourceSeparation(Pointer ss);

    int SherpaOnnxOfflineSourceSeparationGetOutputSampleRate(Pointer ss);

    int SherpaOnnxOfflineSourceSeparationGetNumberOfStems(Pointer ss);

    Output SherpaOnnxOfflineSourceSeparationProcess(
            Pointer ss, Pointer[] samples, int num_channels, int num_samples, int sample_rate);

    void SherpaOnnxDestroySourceSeparationOutput(Pointer output);
}
