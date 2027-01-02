/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** A pinned component with fixed URL, size, SHA-256 and required archive entries. */
public final class TranscribeModelPack {

    /** Role in the pipeline. At most one ASR pack is loaded at a time. */
    public enum Kind {
        VAD,
        SEPARATION,
        ASR,
        ALIGNMENT,
        SPEAKER_SEGMENTATION,
        SPEAKER_EMBEDDING
    }

    /** How a separation pack is driven through the sherpa-onnx C API. */
    public enum SeparationEngine {
        /** Two ONNX models (vocals + accompaniment) in one archive. */
        SPLEETER,
        /** One MDX-Net ONNX model; sherpa derives the other stem from the mix. */
        UVR
    }

    /** How an ASR pack is driven; null for packs dispatched by identity (Qwen3/Cohere/Whisper). */
    public enum AsrEngine {
        /** Single CTC model file with token timestamps (SenseVoice). */
        SENSE_VOICE,
        /** NeMo transducer (Parakeet, GigaAM): model_type nemo_transducer. */
        TRANSDUCER_NEMO,
        /** TinyASR Zipformer/Zapformer transducer: encoder metadata model_type tiny_asr. */
        TRANSDUCER_TINY_ASR
    }

    /** One loose file of a multi-file pack, downloaded and verified individually. */
    public static final class FileEntry {
        private final String fileName;
        private final String url;
        private final long sizeBytes;
        private final String sha256;

        public FileEntry(String fileName, String url, long sizeBytes, String sha256) {
            this.fileName = fileName;
            this.url = url;
            this.sizeBytes = sizeBytes;
            this.sha256 = sha256;
        }

        public String getFileName() {
            return fileName;
        }

        public String getUrl() {
            return url;
        }

        public long getSizeBytes() {
            return sizeBytes;
        }

        public String getSha256() {
            return sha256;
        }
    }

    private static final String ASR_MODELS =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/";
    private static final String SEPARATION_MODELS =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/source-separation-models/";

    /**
     * Languages Qwen3-ASR-0.6B can be hinted with, per its model card. The language picker and
     * adapters derive everything else (English prompt names, display names) from these codes.
     */
    private static final List<String> QWEN3_LANGUAGE_CODES = Arrays.asList(
            "zh", "en", "yue", "ar", "de", "fr", "es", "pt", "id", "it",
            "ko", "ru", "th", "vi", "ja", "tr", "hi", "ms", "nl", "sv",
            "da", "fi", "pl", "cs", "fil", "fa", "el", "hu", "mk", "ro");

    /** Languages Cohere Transcribe 2 Nano accepts, per its model card (14 codes). */
    private static final List<String> COHERE_LANGUAGE_CODES = Arrays.asList(
            "ar", "de", "el", "en", "es", "fr", "it", "ja", "ko", "nl", "pl", "pt", "vi", "zh");

    /** Languages SenseVoice accepts as hints (sherpa-valid values, plus auto). */
    private static final List<String> SENSE_VOICE_LANGUAGE_CODES = Arrays.asList(
            "zh", "en", "ja", "ko", "yue");

    /** The 25 European languages Parakeet TDT 0.6B v3 detects, per the upstream conversion docs. */
    private static final List<String> PARAKEET_V3_LANGUAGE_CODES = Arrays.asList(
            "bg", "hr", "cs", "da", "nl", "en", "et", "fi", "fr", "de", "el", "hu", "it", "lv",
            "lt", "mt", "pl", "pt", "ro", "sk", "sl", "es", "sv", "ru", "uk");

    /** The 21 languages GigaAM Multilingual-v2 covers, per the upstream model card. */
    private static final List<String> GIGAAM_MULTILINGUAL_LANGUAGE_CODES = Arrays.asList(
            "ru", "en", "kk", "ky", "uz", "be", "fr", "es", "ba", "ka", "hy", "ro", "tk", "az",
            "tg", "de", "it", "nl", "pl", "pt", "tt");

    /** Silero VAD v4, shared by all ASR models for line-level timestamps. */
    public static final TranscribeModelPack SILERO_VAD = new TranscribeModelPack(
            "silero-vad",
            Kind.VAD,
            ASR_MODELS + "silero_vad.onnx",
            643_854L,
            "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6",
            700_000L,
            "",
            Collections.singletonList("silero_vad.onnx"),
            false);

    /**
     * Spleeter 2-stem fp16, MIT, vocals + accompaniment. The default separator: sherpa returns
     * vocals as stem 0 for its dedicated vocals model.
     */
    public static final TranscribeModelPack SPLEETER_2STEMS_FP16 = new TranscribeModelPack(
            "spleeter-2stems-fp16",
            Kind.SEPARATION,
            SEPARATION_MODELS + "sherpa-onnx-spleeter-2stems-fp16.tar.bz2",
            35_271_738L,
            "d54561979bd2e08a51e7dbd99ac36bb47564e089eefd403636dbca93e811bba2",
            40_000_000L,
            "sherpa-onnx-spleeter-2stems-fp16/",
            Arrays.asList("vocals.fp16.onnx", "accompaniment.fp16.onnx"),
            SeparationEngine.SPLEETER, 0, false);

    /**
     * UVR-MDX-NET Inst HQ 4 (UVR core developers Anjok07/aufr33, MIT), as converted for sherpa-onnx
     * (metadata added upstream). It predicts the instrumental stem, so sherpa's stem 0 is the
     * accompaniment and the vocals are its residual stem 1. Much slower than Spleeter on CPU.
     */
    public static final TranscribeModelPack UVR_MDX_NET_INST_HQ_4 = new TranscribeModelPack(
            "uvr-mdx-net-inst-hq-4",
            Kind.SEPARATION,
            SEPARATION_MODELS + "UVR-MDX-NET-Inst_HQ_4.onnx",
            59_074_650L,
            "af6de857b80f3ea7c4fd7b0380e7138f5ecf91da3e5f140c463b5aa6d927636f",
            60_000_000L,
            "",
            Collections.singletonList("UVR-MDX-NET-Inst_HQ_4.onnx"),
            SeparationEngine.UVR, 1, false);

    /**
     * Kim Inst (Kimberley Jensen, distributed by the UVR model repo): an MDX-Net model that
     * predicts the instrumental stem, so vocals are sherpa's residual stem 1. Unlike the sherpa
     * release files above, the upstream file carries no sherpa metadata, so
     * {@link VocalSeparator} injects it on first use (see {@link UvrModelMetadata}).
     *
     * <p>The SP-UVR / VR-Arch weights from the same repo are deliberately not offered: they ship
     * as PyTorch .pth checkpoints with no ONNX export, which neither sherpa-onnx nor this app can
     * load. Revisit if sherpa-onnx gains VR-Arch support.
     */
    public static final TranscribeModelPack KIM_INST_UVR = new TranscribeModelPack(
            "kim-inst-uvr",
            Kind.SEPARATION,
            "https://github.com/TRvlvr/model_repo/releases/download/all_public_uvr_models/Kim_Inst.onnx",
            66_759_214L,
            "86b1940e7122fbdd2beadc65507cbff6c352d79012a8a7e60d56db98532af5f7",
            67_000_000L,
            "",
            Collections.singletonList("Kim_Inst.onnx"),
            SeparationEngine.UVR, 1, true);

    /** Default ASR: multilingual, punctuation-capable, ~0.6B int8. */
    public static final TranscribeModelPack QWEN3_ASR_0_6B_INT8 = new TranscribeModelPack(
            "qwen3-asr-0.6b-int8",
            Kind.ASR,
            ASR_MODELS + "sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25.tar.bz2",
            878_702_423L,
            "393f8a14e2f5fb96746aaab342997a40641001fbd5bf9592a080a8329178ee96",
            1_000_000_000L,
            "sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25/",
            Arrays.asList(
                    "conv_frontend.onnx",
                    "encoder.int8.onnx",
                    "decoder.int8.onnx",
                    "tokenizer/vocab.json",
                    "tokenizer/tokenizer_config.json",
                    "tokenizer/merges.txt"),
            false,
            QWEN3_LANGUAGE_CODES,
            null);

    /**
     * Optional ASR: Cohere Transcribe 2 Nano int8 (450M, 14 languages).
     * Requires a sherpa-onnx runtime with v2 support (see SharedOnnxRuntime).
     */
    public static final TranscribeModelPack COHERE_TRANSCRIBE_2_NANO_INT8 = new TranscribeModelPack(
            "cohere-transcribe-2.0-nano-int8",
            Kind.ASR,
            ASR_MODELS + "sherpa-onnx-cohere-transcribe-2.0-nano-int8.tar.bz2",
            515_904_224L,
            "9ebcb7a6e2717f685111d515e39e872bc54e9c2bd45c2b16a52e8b619b9cafb3",
            700_000_000L,
            "sherpa-onnx-cohere-transcribe-2.0-nano-int8/",
            Arrays.asList(
                    "cohere-encoder.int8.onnx",
                    "cohere-decoder.int8.onnx",
                    "tokens.txt"),
            false,
            COHERE_LANGUAGE_CODES,
            null);

    /**
     * Optional ASR: Whisper large-v3-turbo int8 (fp16-sized download, multilingual).
     * Unlike Qwen3/Cohere it reports token timestamps, so its lines can carry native word
     * timings. The declared hint codes are the Qwen set Whisper also accepts (fil is sent
     * as tl by the adapter); auto detection covers the rest.
     */
    public static final TranscribeModelPack WHISPER_LARGE_V3_TURBO = new TranscribeModelPack(
            "whisper-large-v3-turbo",
            Kind.ASR,
            ASR_MODELS + "sherpa-onnx-whisper-turbo.tar.bz2",
            563_790_207L,
            "b11acbbcd660b44a8e0df33724feb5aaa709cf65668f2823d59f656312544f22",
            1_100_000_000L,
            "sherpa-onnx-whisper-turbo/",
            Arrays.asList(
                    "turbo-encoder.int8.onnx",
                    "turbo-decoder.int8.onnx",
                    "turbo-tokens.txt"),
            false,
            QWEN3_LANGUAGE_CODES,
            null);

    /**
     * Optional ASR: SenseVoiceSmall int8 (CTC, fast, token timestamps). The 2024 export is used
     * because it still reports punctuation with ITN and recognizes Korean reliably; the 2025
     * Cantonese fine-tune dropped punctuation and misdetects Korean as Cantonese.
     */
    public static final TranscribeModelPack SENSE_VOICE_INT8 = new TranscribeModelPack(
            "sense-voice-int8-2024-07-17",
            Kind.ASR,
            ASR_MODELS + "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2",
            163_002_883L,
            "7d1efa2138a65b0b488df37f8b89e3d91a60676e416f515b952358d83dfd347e",
            180_000_000L,
            "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17/",
            Arrays.asList("model.int8.onnx", "tokens.txt"),
            SENSE_VOICE_LANGUAGE_CODES,
            AsrEngine.SENSE_VOICE);

    /**
     * Optional ASR: NVIDIA Parakeet TDT 0.6B v3 int8 (25 European languages, auto-detected).
     * The encoder uses ONNX external data, so encoder.int8.weights must stay next to the graph,
     * and the shipped ort.config (weight prepacking off) is passed through the CPU provider.
     */
    public static final TranscribeModelPack PARAKEET_TDT_0_6B_V3_INT8 = new TranscribeModelPack(
            "parakeet-tdt-0.6b-v3-int8",
            Kind.ASR,
            ASR_MODELS + "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2",
            488_140_948L,
            "45894326b0394a80b928be7f80dad937e94275acd0ebbd8de356c95f4d539f9d",
            660_000_000L,
            "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/",
            Arrays.asList(
                    "encoder.int8.onnx",
                    "encoder.int8.weights",
                    "decoder.int8.onnx",
                    "joiner.int8.onnx",
                    "tokens.txt",
                    "ort.config"),
            PARAKEET_V3_LANGUAGE_CODES,
            AsrEngine.TRANSDUCER_NEMO);

    /**
     * Optional ASR: GigaAM Multilingual-v2 RNN-T e2e (SaluteDevices, MIT) in the sherpa-onnx
     * NeMo layout, auto language baked into the encoder. Community export pinned by Hugging Face
     * revision because upstream publishes it as loose files, not one archive: int8 encoder with
     * embedded weights, fp32 decoder/joiner, e2e tokens. Ships as a multi-file pack.
     */
    public static final TranscribeModelPack GIGAAM_MULTILINGUAL_V2 = new TranscribeModelPack(
            "gigaam-multilingual-v2",
            Kind.ASR,
            "https://huggingface.co/Gramjr/GigaAM-Multilingual-v2-sherpa-onnx/resolve/"
                    + "6e65549410d0638bb58e03bdb19a282a0f5de644/encoder.int8.onnx",
            778_007_002L,
            "585ae4b58d7b6b3a9da7c6752f67202b34cbf404135cfa07df824de23b392b48",
            800_000_000L,
            "",
            Arrays.asList("encoder.int8.onnx", "decoder.onnx", "joiner.onnx", "tokens.txt"),
            GIGAAM_MULTILINGUAL_LANGUAGE_CODES,
            AsrEngine.TRANSDUCER_NEMO,
            Arrays.asList(
                    new FileEntry("encoder.int8.onnx",
                            "https://huggingface.co/Gramjr/GigaAM-Multilingual-v2-sherpa-onnx/resolve/"
                                    + "6e65549410d0638bb58e03bdb19a282a0f5de644/encoder.int8.onnx",
                            778_007_002L,
                            "585ae4b58d7b6b3a9da7c6752f67202b34cbf404135cfa07df824de23b392b48"),
                    new FileEntry("decoder.onnx",
                            "https://huggingface.co/Gramjr/GigaAM-Multilingual-v2-sherpa-onnx/resolve/"
                                    + "6e65549410d0638bb58e03bdb19a282a0f5de644/decoder.onnx",
                            8_442_691L,
                            "b8485b15e2fa8b77b7d025549ca2a800bc7feacf4fb6dcc364ada2aa34e95a83"),
                    new FileEntry("joiner.onnx",
                            "https://huggingface.co/Gramjr/GigaAM-Multilingual-v2-sherpa-onnx/resolve/"
                                    + "6e65549410d0638bb58e03bdb19a282a0f5de644/joiner.onnx",
                            6_895_177L,
                            "1f395c76684655825f62a5f0e08d1edb1c6066333b0f64b730958f3b682506fc"),
                    new FileEntry("tokens.txt",
                            "https://huggingface.co/Gramjr/GigaAM-Multilingual-v2-sherpa-onnx/resolve/"
                                    + "6e65549410d0638bb58e03bdb19a282a0f5de644/tokens.txt",
                            40_401L,
                            "0d6873073f5ba056dcd2ecd57654f27ff84c2474c7b399b6d39a9dfecdf533f1")));

    /** One TinyASR single-language Zipformer/Zapformer transducer pack (TelegramMessenger, Apache-2.0). */
    private static TranscribeModelPack tinyAsrPack(String archiveBase, String languageCode,
                                                   long sizeBytes, String sha256) {
        return new TranscribeModelPack(
                archiveBase,
                Kind.ASR,
                ASR_MODELS + archiveBase + ".tar.bz2",
                sizeBytes,
                sha256,
                80_000_000L,
                archiveBase + "/",
                Arrays.asList("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx",
                        "tokens.txt"),
                Collections.singletonList(languageCode),
                AsrEngine.TRANSDUCER_TINY_ASR);
    }

    public static final TranscribeModelPack TINY_ASR_ZIPFORMER_EN_INT8 = tinyAsrPack(
            "sherpa-onnx-tiny-asr-zipformer-en-int8", "en", 54_934_673L,
            "b7c21c751167aa720904cf85a12addfc7ee5b0e4b8a0daffe07f636ccc5b65f9");

    public static final TranscribeModelPack TINY_ASR_ZIPFORMER_DE_INT8 = tinyAsrPack(
            "sherpa-onnx-tiny-asr-zipformer-de-int8", "de", 56_849_334L,
            "a7abd4f5f5b1c18c1ec2a53aadd622f329732b38aaea19774f311743802faa06");

    public static final TranscribeModelPack TINY_ASR_ZIPFORMER_FR_INT8 = tinyAsrPack(
            "sherpa-onnx-tiny-asr-zipformer-fr-int8", "fr", 56_672_428L,
            "336f41e313ce9c7a2647b44ab05eb2b1affc791972c0c034ca0b09b44693fc87");

    public static final TranscribeModelPack TINY_ASR_ZIPFORMER_ES_INT8 = tinyAsrPack(
            "sherpa-onnx-tiny-asr-zipformer-es-int8", "es", 55_129_623L,
            "1060e3b8b7e87c93ef4a12eae51d80bee2857f14d7dfa60d42d09abb04d7fbb9");

    public static final TranscribeModelPack TINY_ASR_ZIPFORMER_IT_INT8 = tinyAsrPack(
            "sherpa-onnx-tiny-asr-zipformer-it-int8", "it", 55_031_735L,
            "6fca5b1f25ec0c435dae602e58cc4bd4bac461087ca565eabab0d805adf9e70c");

    public static final TranscribeModelPack TINY_ASR_ZIPFORMER_PT_INT8 = tinyAsrPack(
            "sherpa-onnx-tiny-asr-zipformer-pt-int8", "pt", 55_190_090L,
            "5c9b916c7081a720f115c7e704001b58b91770cf669d5e9f195fffde8ce84795");

    public static final TranscribeModelPack TINY_ASR_ZIPFORMER_ZH_HANS_INT8 = tinyAsrPack(
            "sherpa-onnx-tiny-asr-zipformer-zh-hans-int8", "zh", 65_884_636L,
            "3321bf5671475cd73d71a677f80b9ba44154fbe2439e3a8a6406e91e261bf1ed");

    public static final TranscribeModelPack TINY_ASR_ZIPFORMER_ZH_HANT_INT8 = tinyAsrPack(
            "sherpa-onnx-tiny-asr-zipformer-zh-hant-int8", "zh", 65_884_700L,
            "55b508d0594070cb1a259b2784b29a40e5c452eda290531f02d7e81b2a12d66d");

    public static final TranscribeModelPack TINY_ASR_ZAPFORMER_JA_INT8 = tinyAsrPack(
            "sherpa-onnx-tiny-asr-zapformer-ja-int8", "ja", 67_232_845L,
            "97155b8e2f48bddef40c5cb549dd97fa1c45592e3b57b72a9c7f3fff7aafaead");

    public static final TranscribeModelPack TINY_ASR_ZAPFORMER_KO_INT8 = tinyAsrPack(
            "sherpa-onnx-tiny-asr-zapformer-ko-int8", "ko", 66_690_660L,
            "11e52e20c585ae8622572f19b7b77280504cb8c769a9b72fbdf5e501a425c4ec");

    public static final TranscribeModelPack TINY_ASR_ZAPFORMER_TH_INT8 = tinyAsrPack(
            "sherpa-onnx-tiny-asr-zapformer-th-int8", "th", 65_546_564L,
            "0f490433ae29fda1e9dfe6b5cf7831e30ef3f104fd0e4de6aeee0b4446b2bcf8");

    public static final TranscribeModelPack TINY_ASR_ZAPFORMER_LO_INT8 = tinyAsrPack(
            "sherpa-onnx-tiny-asr-zapformer-lo-int8", "lo", 65_548_184L,
            "3c2a09f004171a07ad2e6ef9f9e1480c27af5241ae52ea4b7524610a9cec2677");

    public static final TranscribeModelPack TINY_ASR_ZAPFORMER_KY_INT8 = tinyAsrPack(
            "sherpa-onnx-tiny-asr-zapformer-ky-int8", "ky", 66_400_469L,
            "45a882033c3ac1456aca9654f7f4c462b543259aec44de446f915c8ec23c45c4");

    public static final TranscribeModelPack TINY_ASR_ZAPFORMER_LT_INT8 = tinyAsrPack(
            "sherpa-onnx-tiny-asr-zapformer-lt-int8", "lt", 65_504_165L,
            "bb46d5509df58ed9784d4154375a0bf1c68de4a99f0e8cbf88761e632f70009f");

    public static final TranscribeModelPack TINY_ASR_ZAPFORMER_KK_INT8 = tinyAsrPack(
            "sherpa-onnx-tiny-asr-zapformer-kk-int8", "kk", 66_504_619L,
            "10452cdb7d572629f5ec61de6821712272edbec3fc6649e8a1528ea15ab76734");

    public static final TranscribeModelPack TINY_ASR_ZAPFORMER_LV_INT8 = tinyAsrPack(
            "sherpa-onnx-tiny-asr-zapformer-lv-int8", "lv", 65_609_856L,
            "ad57db795b385a8394b849982c374c1ba993fbef1c91853350a6bd04bf94148b");
    private static final String FA_MODELS =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/fa-models/";

    /** Optional word-level aligner for English (MFA v3.1.0 core dictionary). */
    public static final TranscribeModelPack ENGLISH_MFA_V3_1_0 = new TranscribeModelPack(
            "english-mfa-v3.1.0",
            Kind.ALIGNMENT,
            FA_MODELS + "english-mfa-v3.1.0.tar.bz2",
            47_559_669L,
            "945eb4c4a7e620c10ec26d85976b8c9a4221c5d739e01260893acecc0fa81f1f",
            120_000_000L,
            "english-mfa-v3.1.0/",
            Arrays.asList("meta.json", "final.alimdl", "tree", "lda.mat", "phones.txt",
                    "lexicon.txt"),
            false,
            Collections.emptyList(),
            "en");

    /** Optional word/character-level aligner for Mandarin Chinese. */
    public static final TranscribeModelPack ZH_LARGE_PINYIN = new TranscribeModelPack(
            "zh-large-pinyin",
            Kind.ALIGNMENT,
            FA_MODELS + "zh-large-pinyin.tar.bz2",
            32_230_603L,
            "bd2d0d58eb847cb640f7d757354f136f0675beca111a9accc6259c71d4e7e4f5",
            90_000_000L,
            "zh-large-pinyin/",
            Arrays.asList("meta.json", "final.alimdl", "tree", "lda.mat", "phones.txt",
                    "lexicon.txt"),
            false,
            Collections.emptyList(),
            "zh");

    /** Optional word-level aligner for de (german_mfa v3.0.0, CC BY 4.0). */
    public static final TranscribeModelPack GERMAN_MFA_V3_0_0 = new TranscribeModelPack(
            "german-mfa-v3.0.0",
            Kind.ALIGNMENT,
            "https://github.com/MontrealCorpusTools/mfa-models/releases/download/acoustic-german_mfa-v3.0.0/german_mfa.zip",
            91_908_802L,
            "9a9e0f032f0e1ff2014ed42da60f2c88efb8a9a122c3da09adc2de30e4c48322",
            59_000_000L,
            "",
            Arrays.asList("meta.json", "final.alimdl", "tree", "lda.mat", "phones.txt", "lexicon.txt"),
            false,
            Collections.emptyList(),
            "de",
            "https://github.com/MontrealCorpusTools/mfa-models/releases/download/dictionary-german_mfa-v3.0.0/german_mfa.dict",
            8_273_112L,
            "a73c24711fd29fa20e09ec133ff850a52a2759d1d79c362b4c20f12db2ff251c");

    /** Optional word-level aligner for fr (french_mfa v3.0.0, CC BY 4.0). */
    public static final TranscribeModelPack FRENCH_MFA_V3_0_0 = new TranscribeModelPack(
            "french-mfa-v3.0.0",
            Kind.ALIGNMENT,
            "https://github.com/MontrealCorpusTools/mfa-models/releases/download/acoustic-french_mfa-v3.0.0/french_mfa.zip",
            91_784_172L,
            "37163d109c89706d447ed582a0f8902a1212ea68e09004b876f5fc02a711226a",
            55_000_000L,
            "",
            Arrays.asList("meta.json", "final.alimdl", "tree", "lda.mat", "phones.txt", "lexicon.txt"),
            false,
            Collections.emptyList(),
            "fr",
            "https://github.com/MontrealCorpusTools/mfa-models/releases/download/dictionary-french_mfa-v3.0.0/french_mfa.dict",
            4_583_435L,
            "e28e20fceb4141221df9de6abb8fd96f26ed57f1a5a9429a9380905b0b4616d7");

    /** Optional word-level aligner for es (spanish_mfa v2.0.0, CC BY 4.0). */
    public static final TranscribeModelPack SPANISH_MFA_V2_0_0 = new TranscribeModelPack(
            "spanish-mfa-v2.0.0",
            Kind.ALIGNMENT,
            "https://github.com/MontrealCorpusTools/mfa-models/releases/download/acoustic-spanish_mfa-v2.0.0/spanish_mfa.zip",
            91_885_337L,
            "23999860cad5d8749c41bad1f274af74a9062960002ea0327fda58a11585a383",
            56_000_000L,
            "",
            Arrays.asList("meta.json", "final.alimdl", "tree", "lda.mat", "lexicon.txt"),
            false,
            Collections.emptyList(),
            "es",
            "https://github.com/MontrealCorpusTools/mfa-models/releases/download/dictionary-spanish_mfa-v2.0.0/spanish_mfa.dict",
            4_200_216L,
            "0c8891d62cae8a178af6220ba874f69cf22751af2bdf5f00f0c4a75449c1fd93");

    /** Optional word-level aligner for pt (portuguese_mfa v2.0.0, CC BY 4.0). */
    public static final TranscribeModelPack PORTUGUESE_MFA_V2_0_0 = new TranscribeModelPack(
            "portuguese-mfa-v2.0.0",
            Kind.ALIGNMENT,
            "https://github.com/MontrealCorpusTools/mfa-models/releases/download/acoustic-portuguese_mfa-v2.0.0/portuguese_mfa.zip",
            91_669_096L,
            "d5e5156d25f38b254add200ac3fa000e7e13c0993a32934ef28a1c1bb1a9e7ca",
            57_000_000L,
            "",
            Arrays.asList("meta.json", "final.alimdl", "tree", "lda.mat", "lexicon.txt"),
            false,
            Collections.emptyList(),
            "pt",
            "https://github.com/MontrealCorpusTools/mfa-models/releases/download/dictionary-portuguese_mfa-v2.0.0/portuguese_mfa.dict",
            5_642_250L,
            "643663441e715ace16d75f50c8cc5c2a3dbb257d079b7a38d7e1feaf2e194eb3");

    /** Optional word-level aligner for ko (korean_mfa v3.0.0, CC BY 4.0). */
    public static final TranscribeModelPack KOREAN_MFA_V3_0_0 = new TranscribeModelPack(
            "korean-mfa-v3.0.0",
            Kind.ALIGNMENT,
            "https://github.com/MontrealCorpusTools/mfa-models/releases/download/acoustic-korean_mfa-v3.0.0/korean_mfa.zip",
            61_574_295L,
            "46f7a73ab46828c679562b160e0577beecfb4a9a827efe5ab392aee947451a4d",
            36_000_000L,
            "",
            Arrays.asList("meta.json", "final.alimdl", "tree", "lda.mat", "phones.txt", "lexicon.txt"),
            false,
            Collections.emptyList(),
            "ko",
            "https://github.com/MontrealCorpusTools/mfa-models/releases/download/dictionary-korean_mfa-v3.0.0/korean_mfa.dict",
            937_903L,
            "75683f4dc2a7dd95295a068206d248a30bd2f4f2231fd4449210c91d1e78150b");

    /** Optional word-level aligner for pl (polish_mfa v2.0.0, CC BY 4.0). */
    public static final TranscribeModelPack POLISH_MFA_V2_0_0 = new TranscribeModelPack(
            "polish-mfa-v2.0.0",
            Kind.ALIGNMENT,
            "https://github.com/MontrealCorpusTools/mfa-models/releases/download/acoustic-polish_mfa-v2.0.0/polish_mfa.zip",
            91_800_844L,
            "15f2fcdf9cd1f4e61b25db8163662dba3748de4121adbd5c38d08e1ddd5665ef",
            58_000_000L,
            "",
            Arrays.asList("meta.json", "final.alimdl", "tree", "lda.mat", "lexicon.txt"),
            false,
            Collections.emptyList(),
            "pl",
            "https://github.com/MontrealCorpusTools/mfa-models/releases/download/dictionary-polish_mfa-v2.0.0/polish_mfa.dict",
            6_546_848L,
            "0c9cc5c0df3da7c76f6f68bd0c9bbb166c1396f15766b3aed39647205bcad713");

    /** Optional word-level aligner for vi (vietnamese_mfa v3.0.0, CC BY 4.0). */
    public static final TranscribeModelPack VIETNAMESE_MFA_V3_0_0 = new TranscribeModelPack(
            "vietnamese-mfa-v3.0.0",
            Kind.ALIGNMENT,
            "https://github.com/MontrealCorpusTools/mfa-models/releases/download/acoustic-vietnamese_mfa-v3.0.0/vietnamese_mfa.zip",
            61_700_659L,
            "7b1e4667dbf3621683322c7fa6451345d3fef8013460e0c5a41a8eefea56e409",
            35_000_000L,
            "",
            Arrays.asList("meta.json", "final.alimdl", "tree", "lda.mat", "phones.txt", "lexicon.txt"),
            false,
            Collections.emptyList(),
            "vi",
            "https://github.com/MontrealCorpusTools/mfa-models/releases/download/dictionary-vietnamese_mfa-v3.0.0/vietnamese_mfa.dict",
            138_575L,
            "2cc49f7108054fa57c54319110a68d0f8c2f828d3e8e83ea56bcb2b958963778");

    /** Optional word-level aligner for ru (russian_mfa v3.1.0, CC BY 4.0). */
    public static final TranscribeModelPack RUSSIAN_MFA_V3_1_0 = new TranscribeModelPack(
            "russian-mfa-v3.1.0",
            Kind.ALIGNMENT,
            "https://github.com/MontrealCorpusTools/mfa-models/releases/download/acoustic-russian_mfa-v3.1.0/russian_mfa.zip",
            91_909_566L,
            "bf2cdc58f3ce2cd15ee2ef1f33a56f3c901b28707b3c3fd896129050c03b3bf4",
            76_000_000L,
            "",
            Arrays.asList("meta.json", "final.alimdl", "tree", "lda.mat", "phones.txt", "lexicon.txt"),
            false,
            Collections.emptyList(),
            "ru",
            "https://github.com/MontrealCorpusTools/mfa-models/releases/download/dictionary-russian_mfa-v3.1.0/russian_mfa.dict",
            24_951_088L,
            "f225655b9d835b73fbf510baf8283b78c5cf2d3303306005f733854670ff707f");

    /** Optional word-level aligner for cs (czech_mfa v2.0.0, CC BY 4.0). */
    public static final TranscribeModelPack CZECH_MFA_V2_0_0 = new TranscribeModelPack(
            "czech-mfa-v2.0.0",
            Kind.ALIGNMENT,
            "https://github.com/MontrealCorpusTools/mfa-models/releases/download/acoustic-czech_mfa-v2.0.0/czech_mfa.zip",
            91_756_084L,
            "cf1d79ea2045c7adcf97b7c8c98d02c150dd70f6bcf63cab0bcb964dbec58381",
            56_000_000L,
            "",
            Arrays.asList("meta.json", "final.alimdl", "tree", "lda.mat", "lexicon.txt"),
            false,
            Collections.emptyList(),
            "cs",
            "https://github.com/MontrealCorpusTools/mfa-models/releases/download/dictionary-czech_mfa-v2.0.0/czech_mfa.dict",
            4_401_600L,
            "04d3971ab7db3c55cb1a552998a833d9e5267fbb94deb9ab86a8c7c216ac30b9");

    /** Optional word-level aligner for sv (swedish_mfa v3.0.0, CC BY 4.0). */
    public static final TranscribeModelPack SWEDISH_MFA_V3_0_0 = new TranscribeModelPack(
            "swedish-mfa-v3.0.0",
            Kind.ALIGNMENT,
            "https://github.com/MontrealCorpusTools/mfa-models/releases/download/acoustic-swedish_mfa-v3.0.0/swedish_mfa.zip",
            92_043_988L,
            "0f48dd1beea35c3b41888bfc4e728c5e8fb654833d51a6fb85ce4ea8fa4db487",
            54_000_000L,
            "",
            Arrays.asList("meta.json", "final.alimdl", "tree", "lda.mat", "phones.txt", "lexicon.txt"),
            false,
            Collections.emptyList(),
            "sv",
            "https://github.com/MontrealCorpusTools/mfa-models/releases/download/dictionary-swedish_mfa-v3.0.0/swedish_mfa.dict",
            3_038_197L,
            "85bb9f77410354ecd97e9b1173b4b21dee6047184a5f5da9018f25efb23f6c3e");

    /** Optional word-level aligner for tr (turkish_mfa v3.0.0, CC BY 4.0). */
    public static final TranscribeModelPack TURKISH_MFA_V3_0_0 = new TranscribeModelPack(
            "turkish-mfa-v3.0.0",
            Kind.ALIGNMENT,
            "https://github.com/MontrealCorpusTools/mfa-models/releases/download/acoustic-turkish_mfa-v3.0.0/turkish_mfa.zip",
            61_522_528L,
            "78f5126b89dcbc2cc3c7f029195786d9423af35e0fbc0c5fa9fd522201fdcce0",
            37_000_000L,
            "",
            Arrays.asList("meta.json", "final.alimdl", "tree", "lda.mat", "phones.txt", "lexicon.txt"),
            false,
            Collections.emptyList(),
            "tr",
            "https://github.com/MontrealCorpusTools/mfa-models/releases/download/dictionary-turkish_mfa-v3.0.0/turkish_mfa.dict",
            2_617_889L,
            "24fdb09c77d8a7e2fd9fb7f2e0668ab10c8144d4c2bb8713a592246d3f350876");

    /** Optional speaker segmentation for diarization: pyannote-segmentation-3.0 (MIT). */
    public static final TranscribeModelPack PYANNOTE_SEGMENTATION_3_0 = new TranscribeModelPack(
            "pyannote-segmentation-3.0",
            Kind.SPEAKER_SEGMENTATION,
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-segmentation-models/sherpa-onnx-pyannote-segmentation-3-0.tar.bz2",
            6_958_444L,
            "24615ee884c897d9d2ba09bb4d30da6bb1b15e685065962db5b02e76e4996488",
            3_000_000L,
            "sherpa-onnx-pyannote-segmentation-3-0/",
            Collections.singletonList("model.int8.onnx"),
            false);

    /** Optional speaker embedding model for diarization: 3D-Speaker ERes2Net base (Apache-2.0). */
    public static final TranscribeModelPack SPEAKER_EMBEDDING_3DSPEAKER = new TranscribeModelPack(
            "3dspeaker-eres2net-base",
            Kind.SPEAKER_EMBEDDING,
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_eres2net_base_sv_zh-cn_3dspeaker_16k.onnx",
            39_593_762L,
            "f1ee61be04000b50392a63442e5dd9feaea7e81dddd494d3647cf1c3d88a1498",
            42_000_000L,
            "",
            Collections.singletonList("3dspeaker_speech_eres2net_base_sv_zh-cn_3dspeaker_16k.onnx"),
            false);

    /** All built-in packs, in download order (shared components first). */
    public static final List<TranscribeModelPack> ALL = Collections.unmodifiableList(Arrays.asList(
            SILERO_VAD,
            SPLEETER_2STEMS_FP16,
            UVR_MDX_NET_INST_HQ_4,
            KIM_INST_UVR,
            QWEN3_ASR_0_6B_INT8,
            COHERE_TRANSCRIBE_2_NANO_INT8,
            ENGLISH_MFA_V3_1_0,
            ZH_LARGE_PINYIN,
            GERMAN_MFA_V3_0_0,
            FRENCH_MFA_V3_0_0,
            SPANISH_MFA_V2_0_0,
            PORTUGUESE_MFA_V2_0_0,
            KOREAN_MFA_V3_0_0,
            POLISH_MFA_V2_0_0,
            VIETNAMESE_MFA_V3_0_0,
            RUSSIAN_MFA_V3_1_0,
            CZECH_MFA_V2_0_0,
            SWEDISH_MFA_V3_0_0,
            TURKISH_MFA_V3_0_0,
            WHISPER_LARGE_V3_TURBO,
            SENSE_VOICE_INT8,
            PARAKEET_TDT_0_6B_V3_INT8,
            GIGAAM_MULTILINGUAL_V2,
            TINY_ASR_ZIPFORMER_EN_INT8,
            TINY_ASR_ZIPFORMER_DE_INT8,
            TINY_ASR_ZIPFORMER_FR_INT8,
            TINY_ASR_ZIPFORMER_ES_INT8,
            TINY_ASR_ZIPFORMER_IT_INT8,
            TINY_ASR_ZIPFORMER_PT_INT8,
            TINY_ASR_ZIPFORMER_ZH_HANS_INT8,
            TINY_ASR_ZIPFORMER_ZH_HANT_INT8,
            TINY_ASR_ZAPFORMER_JA_INT8,
            TINY_ASR_ZAPFORMER_KO_INT8,
            TINY_ASR_ZAPFORMER_TH_INT8,
            TINY_ASR_ZAPFORMER_LO_INT8,
            TINY_ASR_ZAPFORMER_KY_INT8,
            TINY_ASR_ZAPFORMER_LT_INT8,
            TINY_ASR_ZAPFORMER_KK_INT8,
            TINY_ASR_ZAPFORMER_LV_INT8,
            PYANNOTE_SEGMENTATION_3_0,
            SPEAKER_EMBEDDING_3DSPEAKER));

    private static final List<TranscribeModelPack> TINY_ASR_PACKS = Collections.unmodifiableList(
            Arrays.asList(
                    TINY_ASR_ZIPFORMER_EN_INT8, TINY_ASR_ZIPFORMER_DE_INT8,
                    TINY_ASR_ZIPFORMER_FR_INT8, TINY_ASR_ZIPFORMER_ES_INT8,
                    TINY_ASR_ZIPFORMER_IT_INT8, TINY_ASR_ZIPFORMER_PT_INT8,
                    TINY_ASR_ZIPFORMER_ZH_HANS_INT8, TINY_ASR_ZIPFORMER_ZH_HANT_INT8,
                    TINY_ASR_ZAPFORMER_JA_INT8, TINY_ASR_ZAPFORMER_KO_INT8,
                    TINY_ASR_ZAPFORMER_TH_INT8, TINY_ASR_ZAPFORMER_LO_INT8,
                    TINY_ASR_ZAPFORMER_KY_INT8, TINY_ASR_ZAPFORMER_LT_INT8,
                    TINY_ASR_ZAPFORMER_KK_INT8, TINY_ASR_ZAPFORMER_LV_INT8));

    private static final List<TranscribeModelPack> ASR_PACKS = Collections.unmodifiableList(
            Arrays.asList(QWEN3_ASR_0_6B_INT8, COHERE_TRANSCRIBE_2_NANO_INT8,
                    WHISPER_LARGE_V3_TURBO, SENSE_VOICE_INT8, PARAKEET_TDT_0_6B_V3_INT8,
                    GIGAAM_MULTILINGUAL_V2, TINY_ASR_ZIPFORMER_EN_INT8,
                    TINY_ASR_ZIPFORMER_DE_INT8, TINY_ASR_ZIPFORMER_FR_INT8,
                    TINY_ASR_ZIPFORMER_ES_INT8, TINY_ASR_ZIPFORMER_IT_INT8,
                    TINY_ASR_ZIPFORMER_PT_INT8, TINY_ASR_ZIPFORMER_ZH_HANS_INT8,
                    TINY_ASR_ZIPFORMER_ZH_HANT_INT8, TINY_ASR_ZAPFORMER_JA_INT8,
                    TINY_ASR_ZAPFORMER_KO_INT8, TINY_ASR_ZAPFORMER_TH_INT8,
                    TINY_ASR_ZAPFORMER_LO_INT8, TINY_ASR_ZAPFORMER_KY_INT8,
                    TINY_ASR_ZAPFORMER_LT_INT8, TINY_ASR_ZAPFORMER_KK_INT8,
                    TINY_ASR_ZAPFORMER_LV_INT8));

    private static final List<TranscribeModelPack> SEPARATION_PACKS = Collections.unmodifiableList(
            Arrays.asList(SPLEETER_2STEMS_FP16, UVR_MDX_NET_INST_HQ_4, KIM_INST_UVR));

    private final String id;
    private final Kind kind;
    private final String url;
    private final long sizeBytes;
    private final String sha256;
    private final long installedSizeBytes;
    private final String archiveRoot;
    private final List<String> requiredFiles;
    private final boolean beta;
    /** ISO codes an ASR pack can be hinted with; empty for non-ASR packs. */
    private final List<String> languageCodes;
    /** The single language an alignment pack aligns; null for non-alignment packs. */
    private final String languageCode;
    /**
     * Dictionary download for aligners packaged straight from the upstream Montreal Forced
     * Aligner release (acoustic zip in {@link #url} plus this pronunciation dictionary);
     * null for packs that ship as one archive whose contents are already complete.
     */
    private final String dictionaryUrl;
    private final long dictionarySizeBytes;
    private final String dictionarySha256;
    /** Engine for separation packs; null for other kinds. */
    private final SeparationEngine separationEngine;
    /**
     * Index of the vocals stem in the sherpa-onnx separation output. Instrumental-primary UVR
     * models predict the accompaniment, so their vocals are the residual stem 1.
     */
    private final int vocalsStemIndex;
    /** If a UVR pack's downloaded file lacks sherpa metadata and needs it injected (Kim Inst). */
    private final boolean uvrNeedsMetadata;
    /** Engine for ASR packs dispatched by engine; null for packs dispatched by identity. */
    private final AsrEngine asrEngine;
    /** Loose files downloaded individually (multi-file packs); empty for archive/single-file packs. */
    private final List<FileEntry> fileEntries;

    private TranscribeModelPack(String id, Kind kind, String url, long sizeBytes, String sha256,
                                long installedSizeBytes, String archiveRoot,
                                List<String> requiredFiles, boolean beta) {
        this(id, kind, url, sizeBytes, sha256, installedSizeBytes, archiveRoot,
                requiredFiles, beta, Collections.emptyList(), null);
    }

    private TranscribeModelPack(String id, Kind kind, String url, long sizeBytes, String sha256,
                                long installedSizeBytes, String archiveRoot,
                                List<String> requiredFiles, SeparationEngine separationEngine,
                                int vocalsStemIndex, boolean uvrNeedsMetadata) {
        this(id, kind, url, sizeBytes, sha256, installedSizeBytes, archiveRoot,
                requiredFiles, false, Collections.emptyList(), null,
                null, 0L, null, separationEngine, vocalsStemIndex, uvrNeedsMetadata,
                null, Collections.<FileEntry>emptyList());
    }

    private TranscribeModelPack(String id, Kind kind, String url, long sizeBytes, String sha256,
                                long installedSizeBytes, String archiveRoot,
                                List<String> requiredFiles, List<String> languageCodes,
                                AsrEngine asrEngine) {
        this(id, kind, url, sizeBytes, sha256, installedSizeBytes, archiveRoot,
                requiredFiles, false, languageCodes, null,
                null, 0L, null, null, 0, false, asrEngine, Collections.<FileEntry>emptyList());
    }

    private TranscribeModelPack(String id, Kind kind, String url, long sizeBytes, String sha256,
                                long installedSizeBytes, String archiveRoot,
                                List<String> requiredFiles, List<String> languageCodes,
                                AsrEngine asrEngine, List<FileEntry> fileEntries) {
        this(id, kind, url, sizeBytes, sha256, installedSizeBytes, archiveRoot,
                requiredFiles, false, languageCodes, null,
                null, 0L, null, null, 0, false, asrEngine, fileEntries);
    }

    private TranscribeModelPack(String id, Kind kind, String url, long sizeBytes, String sha256,
                                long installedSizeBytes, String archiveRoot,
                                List<String> requiredFiles, boolean beta,
                                List<String> languageCodes, String languageCode) {
        this(id, kind, url, sizeBytes, sha256, installedSizeBytes, archiveRoot,
                requiredFiles, beta, languageCodes, languageCode, null, 0L, null,
                null, 0, false, null, Collections.<FileEntry>emptyList());
    }

    private TranscribeModelPack(String id, Kind kind, String url, long sizeBytes, String sha256,
                                long installedSizeBytes, String archiveRoot,
                                List<String> requiredFiles, boolean beta,
                                List<String> languageCodes, String languageCode,
                                String dictionaryUrl, long dictionarySizeBytes,
                                String dictionarySha256) {
        this(id, kind, url, sizeBytes, sha256, installedSizeBytes, archiveRoot,
                requiredFiles, beta, languageCodes, languageCode,
                dictionaryUrl, dictionarySizeBytes, dictionarySha256,
                null, 0, false, null, Collections.<FileEntry>emptyList());
    }

    private TranscribeModelPack(String id, Kind kind, String url, long sizeBytes, String sha256,
                                long installedSizeBytes, String archiveRoot,
                                List<String> requiredFiles, boolean beta,
                                List<String> languageCodes, String languageCode,
                                String dictionaryUrl, long dictionarySizeBytes,
                                String dictionarySha256, SeparationEngine separationEngine,
                                int vocalsStemIndex, boolean uvrNeedsMetadata,
                                AsrEngine asrEngine, List<FileEntry> fileEntries) {
        this.id = id;
        this.kind = kind;
        this.url = url;
        this.sizeBytes = sizeBytes;
        this.sha256 = sha256;
        this.installedSizeBytes = installedSizeBytes;
        this.archiveRoot = archiveRoot;
        this.requiredFiles = Collections.unmodifiableList(requiredFiles);
        this.beta = beta;
        this.languageCodes = Collections.unmodifiableList(new ArrayList<>(languageCodes));
        this.languageCode = languageCode;
        this.dictionaryUrl = dictionaryUrl;
        this.dictionarySizeBytes = dictionarySizeBytes;
        this.dictionarySha256 = dictionarySha256;
        this.separationEngine = separationEngine;
        this.vocalsStemIndex = vocalsStemIndex;
        this.uvrNeedsMetadata = uvrNeedsMetadata;
        this.asrEngine = asrEngine;
        this.fileEntries = fileEntries == null
                ? Collections.<FileEntry>emptyList()
                : Collections.unmodifiableList(new ArrayList<>(fileEntries));
    }

    public String getId() {
        return id;
    }

    public Kind getKind() {
        return kind;
    }

    public String getUrl() {
        return url;
    }

    public String getArchiveFileName() {
        int slash = url.lastIndexOf('/');
        return slash < 0 ? url : url.substring(slash + 1);
    }

    public long getSizeBytes() {
        return sizeBytes;
    }

    public String getSha256() {
        return sha256;
    }

    /** @return If this pack is assembled from an upstream acoustic zip plus a dictionary. */
    public boolean isUpstreamPack() {
        return dictionaryUrl != null;
    }

    /** @return The pronunciation dictionary URL for upstream packs, else null. */
    public String getDictionaryUrl() {
        return dictionaryUrl;
    }

    public long getDictionarySizeBytes() {
        return dictionarySizeBytes;
    }

    public String getDictionarySha256() {
        return dictionarySha256;
    }

    /** @return Total download size across the acoustic archive and dictionary, if any. */
    public long getTotalDownloadSizeBytes() {
        if (!fileEntries.isEmpty()) {
            long total = dictionarySizeBytes;
            for (FileEntry entry : fileEntries) {
                total += entry.sizeBytes;
            }
            return total;
        }
        return sizeBytes + dictionarySizeBytes;
    }

    /** @return How an ASR pack is driven; null for packs dispatched by identity. */
    @androidx.annotation.Nullable
    public AsrEngine getAsrEngine() {
        return asrEngine;
    }

    /** @return Loose files downloaded individually; empty unless this is a multi-file pack. */
    public List<FileEntry> getFileEntries() {
        return fileEntries;
    }

    /** @return If this pack downloads several loose files instead of one archive or file. */
    public boolean isMultiFile() {
        return !fileEntries.isEmpty();
    }

    /** Upper bound on the space the installed files use, used for free-space checks. */
    public long getInstalledSizeBytes() {
        return installedSizeBytes;
    }

    /** Prefix inside the tar.bz2 archive, empty for a single file. */
    public String getArchiveRoot() {
        return archiveRoot;
    }

    /** Paths relative to {@link #getArchiveRoot()} that must be extracted and present. */
    public List<String> getRequiredFiles() {
        return requiredFiles;
    }

    public boolean isBeta() {
        return beta;
    }

    /** @return How a separation pack is driven; null for non-separation packs. */
    @androidx.annotation.Nullable
    public SeparationEngine getSeparationEngine() {
        return separationEngine;
    }

    /** @return Index of the vocals stem in the separation output; meaningful only for separation packs. */
    public int getVocalsStemIndex() {
        return vocalsStemIndex;
    }

    /** @return If a UVR pack's file needs sherpa metadata injected on-device before use. */
    public boolean needsUvrMetadata() {
        return uvrNeedsMetadata;
    }

    /**
     * @return ISO language codes this ASR pack accepts as hints; empty for other kinds.
     *         The language picker is generated from this list, so a new pack only has to
     *         declare its codes here.
     */
    public List<String> getLanguageCodes() {
        return languageCodes;
    }

    /** @return The language code an alignment pack aligns, or null for other kinds. */
    public String getLanguageCode() {
        return languageCode;
    }

    public boolean isArchive() {
        return !requiredFiles.isEmpty() && !archiveRoot.isEmpty();
    }

    private static final List<TranscribeModelPack> ALIGNMENT_PACKS = Collections.unmodifiableList(
            Arrays.asList(ENGLISH_MFA_V3_1_0, ZH_LARGE_PINYIN, GERMAN_MFA_V3_0_0,
                    FRENCH_MFA_V3_0_0, SPANISH_MFA_V2_0_0, PORTUGUESE_MFA_V2_0_0,
                    KOREAN_MFA_V3_0_0, POLISH_MFA_V2_0_0, VIETNAMESE_MFA_V3_0_0,
                    RUSSIAN_MFA_V3_1_0, CZECH_MFA_V2_0_0, SWEDISH_MFA_V3_0_0,
                    TURKISH_MFA_V3_0_0));

    /** @return The ASR packs offered to the user, default first. */
    public static List<TranscribeModelPack> getAsrPacks() {
        return ASR_PACKS;
    }

    /** @return The multilingual ASR packs, excluding the per-language TinyASR packs. */
    public static List<TranscribeModelPack> getMultilingualAsrPacks() {
        List<TranscribeModelPack> packs = new ArrayList<>();
        for (TranscribeModelPack pack : ASR_PACKS) {
            if (!TINY_ASR_PACKS.contains(pack)) {
                packs.add(pack);
            }
        }
        return Collections.unmodifiableList(packs);
    }

    /** @return The separation packs offered to the user, default first. */
    public static List<TranscribeModelPack> getSeparationPacks() {
        return SEPARATION_PACKS;
    }

    /** @return The single-language TinyASR packs offered to the user. */
    public static List<TranscribeModelPack> getTinyAsrPacks() {
        return TINY_ASR_PACKS;
    }

    /** @return The separation pack for an id, or null if unknown. */
    @androidx.annotation.Nullable
    public static TranscribeModelPack findSeparationPack(String id) {
        for (TranscribeModelPack pack : SEPARATION_PACKS) {
            if (pack.id.equals(id)) {
                return pack;
            }
        }
        return null;
    }

    /** @return Optional language-specific forced aligners for word-level timestamps. */
    public static List<TranscribeModelPack> getAlignmentPacks() {
        return ALIGNMENT_PACKS;
    }

    /** @return The language codes that have a forced aligner in the catalog. */
    public static List<String> getAlignmentLanguageCodes() {
        List<String> codes = new ArrayList<>();
        for (TranscribeModelPack pack : ALIGNMENT_PACKS) {
            if (pack.languageCode != null) {
                codes.add(pack.languageCode);
            }
        }
        return Collections.unmodifiableList(codes);
    }

    /**
     * @return The catalog aligner for a reported language (code, English name, or alias),
     *         regardless of whether it is installed yet, or null when none exists.
     */
    public static TranscribeModelPack findAlignmentPack(String language) {
        String code = TranscriptionLanguage.resolveCode(language, getAlignmentLanguageCodes());
        if (code == null) {
            return null;
        }
        for (TranscribeModelPack pack : ALIGNMENT_PACKS) {
            if (code.equals(pack.languageCode)) {
                return pack;
            }
        }
        return null;
    }

    /** @return If a forced aligner exists in the catalog for this language code. */
    public static boolean hasAlignmentPack(String languageCode) {
        return findAlignmentPack(languageCode) != null;
    }

    /** @return The pack for an ASR id, or null if unknown. */
    public static TranscribeModelPack findAsrPack(String id) {
        for (TranscribeModelPack pack : ASR_PACKS) {
            if (pack.id.equals(id)) {
                return pack;
            }
        }
        return null;
    }

    public static TranscribeModelPack find(String id) {
        for (TranscribeModelPack pack : ALL) {
            if (pack.id.equals(id)) {
                return pack;
            }
        }
        return null;
    }
}
