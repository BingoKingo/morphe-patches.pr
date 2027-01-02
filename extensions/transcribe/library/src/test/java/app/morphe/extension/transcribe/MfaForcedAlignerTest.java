/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.k2fsa.sherpa.onnx.AlignmentInterval;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class MfaForcedAlignerTest {

    @Test
    public void wordTimingsAreOffsetIntoTrackTimeAndPreserveSpaces() {
        List<AlignmentInterval> intervals = Arrays.asList(
                new AlignmentInterval(0.10f, 0.40f, "hello"),
                new AlignmentInterval(0.40f, 0.80f, "world"));
        List<WordTiming> words = MfaForcedAligner.toWordTimings(
                intervals, "hello world", 12_000L);
        assertEquals(2, words.size());
        assertEquals(12_100L, words.get(0).getStartMs());
        assertEquals(12_400L, words.get(0).getEndMs());
        assertTrue(words.get(0).hasSpaceAfter());
        assertEquals("world", words.get(1).getText());
        assertEquals(12_800L, words.get(1).getEndMs());
        assertFalse(words.get(1).hasSpaceAfter());
    }

    @Test
    public void chineseIntervalsHaveNoSpacesAndNoWhitespaceIsAdded() {
        List<AlignmentInterval> intervals = Arrays.asList(
                new AlignmentInterval(0.00f, 0.20f, "你"),
                new AlignmentInterval(0.20f, 0.50f, "好"));
        List<WordTiming> words = MfaForcedAligner.toWordTimings(intervals, "你好", 0L);
        assertEquals(2, words.size());
        assertFalse(words.get(0).hasSpaceAfter());
        assertEquals("好", words.get(1).getText());
        assertEquals(
                "[00:00.00]<00:00.00>你<00:00.20>好<00:00.50>\n",
                LrcFormat.format(Collections.singletonList(
                        new LyricsLine(0, 500, "你好", words))));
    }

    @Test
    public void normalizationStripsPunctuationAndKeepsCjk() {
        assertEquals("hello world 你好",
                MfaForcedAligner.normalizeAlignmentText("Hello, world! 你好。"));
    }
}
