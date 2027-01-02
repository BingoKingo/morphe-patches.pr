/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

public class TranscribeModelPackTest {

    @Test
    public void everyPackHasPinnedMetadata() {
        assertEquals(41, TranscribeModelPack.ALL.size());
        Set<String> ids = new HashSet<>();
        for (TranscribeModelPack pack : TranscribeModelPack.ALL) {
            assertTrue("Duplicate id: " + pack.getId(), ids.add(pack.getId()));
            assertTrue(pack.getUrl().startsWith("https://"));
            assertTrue(pack.getSizeBytes() > 0);
            assertEquals(64, pack.getSha256().length());
            String expectedSuffix = pack.isUpstreamPack() ? ".zip"
                    : pack.isArchive() ? ".tar.bz2" : ".onnx";
            assertTrue(pack.getArchiveFileName().endsWith(expectedSuffix));
            assertFalse(pack.getRequiredFiles().isEmpty());
            assertTrue(pack.getInstalledSizeBytes() > 0);
            if (pack.isUpstreamPack()) {
                assertTrue(pack.getDictionaryUrl().startsWith("https://"));
                assertTrue(pack.getDictionarySizeBytes() > 0);
                assertEquals(64, pack.getDictionarySha256().length());
                assertEquals(pack.getSizeBytes() + pack.getDictionarySizeBytes(),
                        pack.getTotalDownloadSizeBytes());
            }
        }
    }

    @Test
    public void asrPacksAreIndependentAndSwitchable() {
        assertEquals(22, TranscribeModelPack.getAsrPacks().size());
        assertEquals(TranscribeModelPack.QWEN3_ASR_0_6B_INT8,
                TranscribeModelPack.getAsrPacks().get(0));
        assertEquals(TranscribeModelPack.COHERE_TRANSCRIBE_2_NANO_INT8,
                TranscribeModelPack.getAsrPacks().get(1));
        assertEquals(TranscribeModelPack.WHISPER_LARGE_V3_TURBO,
                TranscribeModelPack.getAsrPacks().get(2));
        assertEquals(TranscribeModelPack.SENSE_VOICE_INT8,
                TranscribeModelPack.getAsrPacks().get(3));
        assertEquals(TranscribeModelPack.PARAKEET_TDT_0_6B_V3_INT8,
                TranscribeModelPack.getAsrPacks().get(4));
        assertEquals(TranscribeModelPack.GIGAAM_MULTILINGUAL_V2,
                TranscribeModelPack.getAsrPacks().get(5));
        assertEquals(TranscribeModelPack.TINY_ASR_ZIPFORMER_EN_INT8,
                TranscribeModelPack.getAsrPacks().get(6));

        // Multilingual and per-language groups stay separate for the settings UI.
        assertEquals(6, TranscribeModelPack.getMultilingualAsrPacks().size());
        assertEquals(16, TranscribeModelPack.getTinyAsrPacks().size());
        assertTrue(TranscribeModelPack.getMultilingualAsrPacks().stream()
                .noneMatch(TranscribeModelPack.getTinyAsrPacks()::contains));
        for (TranscribeModelPack pack : TranscribeModelPack.getTinyAsrPacks()) {
            assertEquals(1, pack.getLanguageCodes().size());
            assertEquals(TranscribeModelPack.AsrEngine.TRANSDUCER_TINY_ASR,
                    pack.getAsrEngine());
            assertTrue(TranscribeModelPack.getAsrPacks().contains(pack));
        }
        assertEquals(TranscribeModelPack.AsrEngine.SENSE_VOICE,
                TranscribeModelPack.SENSE_VOICE_INT8.getAsrEngine());
        assertTrue(TranscribeModelPack.SENSE_VOICE_INT8.getLanguageCodes()
                .containsAll(java.util.Arrays.asList("zh", "en", "ja", "ko", "yue")));
        assertEquals(TranscribeModelPack.AsrEngine.TRANSDUCER_NEMO,
                TranscribeModelPack.PARAKEET_TDT_0_6B_V3_INT8.getAsrEngine());
        assertTrue(TranscribeModelPack.PARAKEET_TDT_0_6B_V3_INT8.getRequiredFiles()
                .contains("encoder.int8.weights"));
        assertTrue(TranscribeModelPack.PARAKEET_TDT_0_6B_V3_INT8.getRequiredFiles()
                .contains("ort.config"));
        assertEquals(25, TranscribeModelPack.PARAKEET_TDT_0_6B_V3_INT8
                .getLanguageCodes().size());
        assertEquals(21, TranscribeModelPack.GIGAAM_MULTILINGUAL_V2
                .getLanguageCodes().size());
        assertTrue(TranscribeModelPack.GIGAAM_MULTILINGUAL_V2.isMultiFile());
        assertEquals(4, TranscribeModelPack.GIGAAM_MULTILINGUAL_V2.getFileEntries().size());
        long gigaamBytes = 0;
        for (TranscribeModelPack.FileEntry entry :
                TranscribeModelPack.GIGAAM_MULTILINGUAL_V2.getFileEntries()) {
            gigaamBytes += entry.getSizeBytes();
            assertTrue(TranscribeModelPack.GIGAAM_MULTILINGUAL_V2.getRequiredFiles()
                    .contains(entry.getFileName()));
            assertEquals(64, entry.getSha256().length());
        }
        assertEquals(gigaamBytes,
                TranscribeModelPack.GIGAAM_MULTILINGUAL_V2.getTotalDownloadSizeBytes());
        assertEquals(TranscribeModelPack.Kind.SPEAKER_SEGMENTATION,
                TranscribeModelPack.PYANNOTE_SEGMENTATION_3_0.getKind());
        assertEquals(TranscribeModelPack.Kind.SPEAKER_EMBEDDING,
                TranscribeModelPack.SPEAKER_EMBEDDING_3DSPEAKER.getKind());
        assertFalse(TranscribeModelPack.COHERE_TRANSCRIBE_2_NANO_INT8.isBeta());
        assertFalse(TranscribeModelPack.QWEN3_ASR_0_6B_INT8.isBeta());

        for (TranscribeModelPack pack : TranscribeModelPack.getAsrPacks()) {
            assertEquals(pack, TranscribeModelPack.findAsrPack(pack.getId()));
            assertEquals(TranscribeModelPack.Kind.ASR, pack.getKind());
        }
        assertNull(TranscribeModelPack.findAsrPack("unknown"));
        assertNull(TranscribeModelPack.find("unknown"));
        assertNotNull(TranscribeModelPack.find(TranscribeModelPack.SILERO_VAD.getId()));
    }

    @Test
    public void separationPacksAreSelectableWithDeclaredStemPolarity() {
        assertEquals(3, TranscribeModelPack.getSeparationPacks().size());
        assertEquals(TranscribeModelPack.SPLEETER_2STEMS_FP16,
                TranscribeModelPack.getSeparationPacks().get(0));
        assertEquals(TranscribeModelPack.UVR_MDX_NET_INST_HQ_4,
                TranscribeModelPack.getSeparationPacks().get(1));
        assertEquals(TranscribeModelPack.KIM_INST_UVR,
                TranscribeModelPack.getSeparationPacks().get(2));

        // Spleeter's vocals model is stem 0; instrumental-primary UVR models predict the
        // accompaniment, so vocals are sherpa's residual stem 1.
        assertEquals(TranscribeModelPack.SeparationEngine.SPLEETER,
                TranscribeModelPack.SPLEETER_2STEMS_FP16.getSeparationEngine());
        assertEquals(0, TranscribeModelPack.SPLEETER_2STEMS_FP16.getVocalsStemIndex());
        assertFalse(TranscribeModelPack.SPLEETER_2STEMS_FP16.needsUvrMetadata());
        for (TranscribeModelPack pack : TranscribeModelPack.getSeparationPacks()) {
            assertEquals(TranscribeModelPack.Kind.SEPARATION, pack.getKind());
            assertEquals(pack, TranscribeModelPack.findSeparationPack(pack.getId()));
            assertEquals(pack, TranscribeModelPack.find(pack.getId()));
        }
        assertEquals(TranscribeModelPack.SeparationEngine.UVR,
                TranscribeModelPack.UVR_MDX_NET_INST_HQ_4.getSeparationEngine());
        assertEquals(1, TranscribeModelPack.UVR_MDX_NET_INST_HQ_4.getVocalsStemIndex());
        assertFalse(TranscribeModelPack.UVR_MDX_NET_INST_HQ_4.needsUvrMetadata());
        assertEquals(1, TranscribeModelPack.KIM_INST_UVR.getVocalsStemIndex());
        assertTrue(TranscribeModelPack.KIM_INST_UVR.needsUvrMetadata());
        assertNullSeparationPack();
    }

    private static void assertNullSeparationPack() {
        assertEquals(null, TranscribeModelPack.findSeparationPack("unknown"));
    }

    @Test
    public void sharedComponentsAreDeclaredOnce() {
        assertEquals(TranscribeModelPack.Kind.VAD, TranscribeModelPack.SILERO_VAD.getKind());
        assertEquals(TranscribeModelPack.Kind.SEPARATION,
                TranscribeModelPack.SPLEETER_2STEMS_FP16.getKind());
        assertTrue(TranscribeModelPack.SPLEETER_2STEMS_FP16.getRequiredFiles()
                .contains("vocals.fp16.onnx"));
        assertTrue(TranscribeModelPack.SILERO_VAD.getRequiredFiles()
                .contains("silero_vad.onnx"));
        assertEquals(13, TranscribeModelPack.getAlignmentPacks().size());
        for (TranscribeModelPack pack : TranscribeModelPack.getAlignmentPacks()) {
            assertEquals(TranscribeModelPack.Kind.ALIGNMENT, pack.getKind());
            assertTrue(pack.getRequiredFiles().contains("lexicon.txt"));
            assertTrue(pack.getRequiredFiles().contains("final.alimdl"));
            assertNotNull(pack.getLanguageCode());
            assertEquals(pack, TranscribeModelPack.find(pack.getId()));
        }
        // The original sherpa-hosted pair keeps its tar.bz2 form; the rest come from upstream.
        assertFalse(TranscribeModelPack.ENGLISH_MFA_V3_1_0.isUpstreamPack());
        assertFalse(TranscribeModelPack.ZH_LARGE_PINYIN.isUpstreamPack());
        assertTrue(TranscribeModelPack.GERMAN_MFA_V3_0_0.isUpstreamPack());
        assertTrue(TranscribeModelPack.SPANISH_MFA_V2_0_0.isUpstreamPack());
        assertFalse(TranscribeModelPack.SPANISH_MFA_V2_0_0.getRequiredFiles()
                .contains("phones.txt"));
    }
}
