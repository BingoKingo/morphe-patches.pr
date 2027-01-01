/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.music.patches.lyrics.romanizers;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import java.util.Arrays;
import java.util.List;

import org.junit.Test;

public class ReadingAlignerTest {

    @Test
    public void rejectsPackedReadingWithoutGuidesInsteadOfGuessing() {
        assertNull(ReadingAligner.align(
                "Toomawari",
                new String[]{"遠", "回", "り", "し", "て", "で", "も"},
                new boolean[7],
                null));
    }

    @Test
    public void splitsPackedReadingWhenEveryGuideConfirmsIt() {
        List<String> guides = List.of("too", "mawa", "ri", "shi", "te", "de", "mo");
        String[] words = {"遠", "回", "り", "し", "て", "で", "も"};

        ReadingAligner.Result result = ReadingAligner.align(
                "Toomawari shite demo", words, new boolean[7], guides);

        assertNotNull(result);
        assertArrayEquals(new String[]{"Too", "mawa", "ri", "shi", "te", "de", "mo"},
                result.chunks());
        assertArrayEquals(new boolean[]{false, false, true, false, true, false, false},
                result.trailingSpaces());
    }

    @Test
    public void alignsSpacedTokensWithoutGuidesAndKeepsOriginalSlice() {
        ReadingAligner.Result result = ReadingAligner.align(
                "kagi ri no",
                new String[]{"限", "り", "の"},
                new boolean[3],
                null);

        assertNotNull(result);
        assertArrayEquals(new String[]{"kagi", "ri", "no"}, result.chunks());
        assertArrayEquals(new boolean[]{true, true, false}, result.trailingSpaces());
        assertEquals(1.0, result.confidence(), 1e-9);
    }

    @Test
    public void splitsMandarinPackedReadingWithTonePreserved() {
        ReadingAligner.Result result = ReadingAligner.align(
                "nǐhǎo",
                new String[]{"你", "好"},
                new boolean[2],
                List.of("nǐ", "hǎo"));

        assertNotNull(result);
        assertArrayEquals(new String[]{"nǐ", "hǎo"}, result.chunks());
    }

    @Test
    public void splitsMandarinPackedReadingByKnownPinyinSyllablesWithoutGuides() {
        ReadingAligner.Result result = ReadingAligner.align(
                "nǐhǎo",
                new String[]{"你", "好"},
                new boolean[2],
                null);
        assertNotNull(result);
        assertArrayEquals(new String[]{"nǐ", "hǎo"}, result.chunks());
    }

    @Test
    public void rejectsReadingThatIsActuallyOriginalScript() {
        assertNull(ReadingAligner.align(
                "你好",
                new String[]{"你", "好"},
                new boolean[2],
                List.of("你", "好")));
    }

    @Test
    public void leavesLatinSlotsEmptyAndRequiresTheirTokenWhenPresent() {
        ReadingAligner.Result result = ReadingAligner.align(
                "kana ab",
                new String[]{"カナ", "ab"},
                new boolean[]{false, true},
                List.of("kana", "ab"));

        assertNotNull(result);
        assertArrayEquals(new String[]{"kana", ""}, result.chunks());
    }

    @Test
    public void preservesSurrogatePairAndWhitespaceInChunk() {
        String reading = "𠮷 ri ";
        ReadingAligner.Result result = ReadingAligner.align(
                reading,
                new String[]{"𠮷", "り"},
                new boolean[2],
                null);

        assertNotNull(result);
        assertEquals("𠮷", result.chunks()[0]);
        assertEquals("ri", result.chunks()[1]);
        assertEquals(true, result.trailingSpaces()[1]);
        for (String chunk : result.chunks()) {
            for (int i = 0; i < chunk.length(); i++) {
                char c = chunk.charAt(i);
                if (Character.isHighSurrogate(c)) {
                    assertEquals(true, i + 1 < chunk.length()
                            && Character.isLowSurrogate(chunk.charAt(i + 1)));
                }
            }
        }
    }

    @Test
    public void rejectsGuideThatDoesNotFit() {
        assertNull(ReadingAligner.align(
                "kagi",
                new String[]{"限"},
                new boolean[1],
                List.of("zzzz")));
    }

    @Test
    public void handlesMissingWordsAndEmptyInputAsNull() {
        assertNull(ReadingAligner.align(null, new String[]{"あ"}, new boolean[1], null));
        assertNull(ReadingAligner.align("", new String[]{"あ"}, new boolean[1], null));
        assertNull(ReadingAligner.align("a", new String[0], new boolean[0], null));
    }

    @Test
    public void normalizesTonesWithoutChangingDisplayedText() {
        assertEquals("nihao", ReadingAligner.normalizeForMatch("Nǐ Hǎo"));
        assertEquals("lü", ReadingAligner.normalizeForMatch("Lǚ"));
        assertEquals("lu", ReadingAligner.normalizeForMatch("Lu"));
    }

    @Test
    public void capsOversizedReading() {
        char[] reading = new char[16385];
        Arrays.fill(reading, 'a');
        assertNull(ReadingAligner.align(new String(reading),
                new String[]{"あ"}, new boolean[1], null));
    }
}
