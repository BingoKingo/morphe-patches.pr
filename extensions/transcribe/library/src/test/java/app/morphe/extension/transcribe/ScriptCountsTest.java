/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ScriptCountsTest {

    private static int bucket(String text, ScriptCounts.Bucket bucket) {
        return ScriptCounts.count(text)[bucket.ordinal()];
    }

    @Test
    public void countsLettersByScript() {
        assertEquals(4, bucket("中文测试abc", ScriptCounts.Bucket.HAN));
        assertEquals(3, bucket("中文测试abc", ScriptCounts.Bucket.LATIN));
        assertEquals(5, bucket("こんにちは", ScriptCounts.Bucket.KANA));
        int[] counts = ScriptCounts.count("こんにちは");
        assertEquals(5, counts[ScriptCounts.HIRAGANA_INDEX]);
        assertEquals(4, bucket("사랑해요", ScriptCounts.Bucket.HANGUL));
        assertEquals(6, bucket("привет", ScriptCounts.Bucket.CYRILLIC));
        assertEquals(0, bucket("hello", ScriptCounts.Bucket.HAN));
    }

    @Test
    public void classifyHonoursKanaAndHangulThresholds() {
        // Hiragana settles Japanese even beside kanji.
        assertEquals(ScriptCounts.Bucket.KANA,
                ScriptCounts.classify(ScriptCounts.count("こんにちは世界")));
        // A little katakana in Han text is a loanword, so the line still reads Chinese.
        assertEquals(ScriptCounts.Bucket.HAN,
                ScriptCounts.classify(ScriptCounts.count("中文测试".repeat(8) + "カタカナ")));
        // Hangul must outweigh Han+kana.
        assertEquals(ScriptCounts.Bucket.HANGUL,
                ScriptCounts.classify(ScriptCounts.count("사랑한다는 말")));
        assertEquals(ScriptCounts.Bucket.HAN,
                ScriptCounts.classify(ScriptCounts.count("中文测试中文测试한글")));
        assertEquals(ScriptCounts.Bucket.HAN,
                ScriptCounts.classify(ScriptCounts.count("不要问你的国家")));
        assertEquals(ScriptCounts.Bucket.OTHER,
                ScriptCounts.classify(ScriptCounts.count("hello world")));
        assertEquals(ScriptCounts.Bucket.OTHER,
                ScriptCounts.classify(ScriptCounts.count("")));
    }

    @Test
    public void predicatesMatchBlocks() {
        assertTrue(ScriptCounts.isHan('中'));
        assertTrue(ScriptCounts.isKana('あ'));
        assertTrue(ScriptCounts.isHiragana('あ'));
        assertTrue(!ScriptCounts.isHiragana('ア'));
        assertTrue(ScriptCounts.isAnyHangul('한'));
        assertTrue(ScriptCounts.isLatin('V'));
        assertTrue(ScriptCounts.isLatin('ạ'));
        assertTrue(ScriptCounts.contains("abc", Character.UnicodeScript.LATIN));
        assertTrue(!ScriptCounts.contains("abc", Character.UnicodeScript.HAN));
    }
}
