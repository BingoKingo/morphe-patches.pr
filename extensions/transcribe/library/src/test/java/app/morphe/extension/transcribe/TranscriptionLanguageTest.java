/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class TranscriptionLanguageTest {

    private static final List<String> CATALOG = Arrays.asList("en", "zh");

    @Test
    public void packLanguageCodesAreUniqueLowercaseCodes() {
        assertEquals(30, TranscribeModelPack.QWEN3_ASR_0_6B_INT8.getLanguageCodes().size());
        assertEquals(14, TranscribeModelPack.COHERE_TRANSCRIBE_2_NANO_INT8.getLanguageCodes()
                .size());
        for (TranscribeModelPack pack : TranscribeModelPack.getAsrPacks()) {
            Set<String> seen = new HashSet<>();
            for (String code : pack.getLanguageCodes()) {
                assertTrue(seen.add(code));
                assertEquals(code, code.toLowerCase(java.util.Locale.ROOT));
                assertFalse(TranscriptionLanguage.fromCode(code).getEnglishName().isEmpty());
                assertFalse(TranscriptionLanguage.fromCode(code).getDisplayName().isEmpty());
            }
        }
        assertTrue(TranscribeModelPack.SILERO_VAD.getLanguageCodes().isEmpty());
        assertTrue(TranscribeModelPack.ENGLISH_MFA_V3_1_0.getLanguageCodes().isEmpty());
    }

    @Test
    public void namesAreGeneratedFromTheCode() {
        assertEquals("chinese",
                TranscriptionLanguage.fromCode("zh").getEnglishName().toLowerCase(java.util.Locale.ROOT));
        assertEquals("english",
                TranscriptionLanguage.fromCode("en").getEnglishName().toLowerCase(java.util.Locale.ROOT));
        assertEquals("日本語", TranscriptionLanguage.fromCode("ja").getDisplayName());
        assertNotEquals(TranscriptionLanguage.fromCode("fil").getEnglishName(), "fil");
    }

    @Test
    public void normalizeCodeStripsRegionAndMapsAliases() {
        assertEquals("zh", TranscriptionLanguage.normalizeCode("zh-CN"));
        assertEquals("en", TranscriptionLanguage.normalizeCode("EN_us"));
        assertEquals("zh", TranscriptionLanguage.normalizeCode("cmn"));
        assertEquals("zh", TranscriptionLanguage.normalizeCode("Chinese"));
        assertEquals("en", TranscriptionLanguage.normalizeCode("English"));
        assertEquals("yue", TranscriptionLanguage.normalizeCode("Cantonese"));
        assertEquals("", TranscriptionLanguage.normalizeCode(null));
        assertTrue(TranscriptionLanguage.isAuto(null));
        assertTrue(TranscriptionLanguage.isAuto("auto"));
        assertFalse(TranscriptionLanguage.isAuto("zh"));
    }

    @Test
    public void resolveCodeMatchesCodesNamesAndAliases() {
        assertEquals("zh", TranscriptionLanguage.resolveCode("Chinese", CATALOG));
        assertEquals("zh", TranscriptionLanguage.resolveCode("cmn", CATALOG));
        assertEquals("en", TranscriptionLanguage.resolveCode("en-US", CATALOG));
        assertEquals("ja", TranscriptionLanguage.resolveCode("Japanese",
                Arrays.asList("en", "ja")));
        // Cantonese has no Mandarin aligner to reuse.
        assertNull(TranscriptionLanguage.resolveCode("yue", CATALOG));
        assertNull(TranscriptionLanguage.resolveCode("de", CATALOG));
        assertNull(TranscriptionLanguage.resolveCode(null, CATALOG));
    }

    @Test
    public void detectAlignmentCodeFollowsTheScript() {
        assertEquals("zh", TranscriptionLanguage.detectAlignmentCode(
                "不要问你的国家能为你做什么", CATALOG));
        assertEquals("en", TranscriptionLanguage.detectAlignmentCode(
                "ask not what your country can do for you", CATALOG));
        // Kana is neither Han nor Latin, and no Japanese aligner is in the catalog.
        assertNull(TranscriptionLanguage.detectAlignmentCode("こんにちは世界", CATALOG));
        assertNull(TranscriptionLanguage.detectAlignmentCode("", CATALOG));
        assertNull(TranscriptionLanguage.detectAlignmentCode(null, CATALOG));
        // Hangul and kana resolve to their own catalog entries when those exist, and
        // Japanese text must not claim the zh pack through its kanji.
        List<String> wideCatalog = Arrays.asList("en", "zh", "ko", "ru");
        assertEquals("ko", TranscriptionLanguage.detectAlignmentCode(
                "사랑한다는 말 한 번 못 해봤어", wideCatalog));
        assertEquals("ru", TranscriptionLanguage.detectAlignmentCode(
                "не спрашивай что твоя страна может", wideCatalog));
        assertNull(TranscriptionLanguage.detectAlignmentCode("사랑한다는 말", CATALOG));
        assertEquals("ja", TranscriptionLanguage.detectAlignmentCode("こんにちは世界",
                Arrays.asList("en", "zh", "ja")));
    }

    @Test
    public void alignmentCatalogIsDrivenByPackLanguageCodes() {
        assertEquals("en", TranscribeModelPack.ENGLISH_MFA_V3_1_0.getLanguageCode());
        assertEquals("zh", TranscribeModelPack.ZH_LARGE_PINYIN.getLanguageCode());
        assertEquals(TranscribeModelPack.ZH_LARGE_PINYIN,
                TranscribeModelPack.findAlignmentPack("Chinese"));
        assertEquals(TranscribeModelPack.ENGLISH_MFA_V3_1_0,
                TranscribeModelPack.findAlignmentPack("en-US"));
        assertTrue(TranscribeModelPack.hasAlignmentPack("en"));
        assertTrue(TranscribeModelPack.hasAlignmentPack("zh"));
        assertTrue(TranscribeModelPack.hasAlignmentPack("de"));
        assertTrue(TranscribeModelPack.hasAlignmentPack("ko"));
        assertFalse(TranscribeModelPack.hasAlignmentPack("yue"));
        assertFalse(TranscribeModelPack.hasAlignmentPack("it"));
    }
}
