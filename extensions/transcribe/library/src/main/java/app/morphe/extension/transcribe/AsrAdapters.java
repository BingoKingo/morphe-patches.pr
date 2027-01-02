/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import android.content.Context;

import java.io.IOException;

/** Factory for the selected ASR adapter. Extend here to add another on-device ASR model. */
public final class AsrAdapters {

    private AsrAdapters() {
    }

    public static AsrAdapter create(Context context, TranscribeModelPack pack, int numThreads)
            throws IOException {
        return create(context, pack, numThreads, null);
    }

    /**
     * @param languageCode ISO code to hint, or null/auto for model-side detection. Each adapter
     *                     converts the code to the form its stack expects: Qwen prompts take the
     *                     English language name, Cohere takes the code itself, SenseVoice takes
     *                     one of its five codes (auto otherwise), and the transducer packs
     *                     detect the language themselves. TinyASR packs are single-language, so
     *                     the hint (and the pack's own code) does not change decoding.
     */
    public static AsrAdapter create(Context context, TranscribeModelPack pack, int numThreads,
                                    @androidx.annotation.Nullable String languageCode)
            throws IOException {
        String code = TranscriptionLanguage.isAuto(languageCode)
                ? null : TranscriptionLanguage.normalizeCode(languageCode);
        if (pack == TranscribeModelPack.QWEN3_ASR_0_6B_INT8) {
            String englishName = code == null ? null
                    : TranscriptionLanguage.fromCode(code).getEnglishName();
            return new Qwen3AsrAdapter(context, numThreads, englishName);
        }
        if (pack == TranscribeModelPack.COHERE_TRANSCRIBE_2_NANO_INT8) {
            return new CohereTranscribeV2Adapter(context, numThreads,
                    code == null ? "auto" : code);
        }
        if (pack == TranscribeModelPack.WHISPER_LARGE_V3_TURBO) {
            // Whisper prompt codes mostly match ISO, except Filipino, which is tl there.
            String whisperCode = null;
            if (code != null) {
                String mapped = "fil".equals(code) ? "tl" : code;
                whisperCode = pack.getLanguageCodes().contains(code) ? mapped : null;
            }
            return new WhisperAsrAdapter(context, numThreads, whisperCode);
        }
        if (pack.getAsrEngine() == TranscribeModelPack.AsrEngine.SENSE_VOICE) {
            String senseVoiceCode = code != null && pack.getLanguageCodes().contains(code)
                    ? code : null;
            return new SenseVoiceAsrAdapter(context, numThreads, senseVoiceCode);
        }
        if (pack.getAsrEngine() == TranscribeModelPack.AsrEngine.TRANSDUCER_NEMO
                || pack.getAsrEngine() == TranscribeModelPack.AsrEngine.TRANSDUCER_TINY_ASR) {
            return new TransducerAsrAdapter(context, pack, numThreads);
        }
        throw new IOException("Unsupported ASR model: " + pack.getId());
    }

    public static AsrAdapter createSelected(Context context, int numThreads) throws IOException {
        return create(context, TranscribeModelManager.getSelectedAsrPack(), numThreads);
    }
}
