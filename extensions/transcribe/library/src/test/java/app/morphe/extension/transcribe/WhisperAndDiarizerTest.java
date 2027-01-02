/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class WhisperAndDiarizerTest {

    @Test
    public void mergeTokenTimingsGroupsSubwordsIntoWords() {
        List<WordTiming> words = WhisperAsrAdapter.mergeTokenTimings(
                new String[]{"<|0.00|>", " Hel", "lo", " world", "!"},
                new float[]{0f, 0.1f, 0.3f, 0.6f, 0.9f}, 1500);
        assertEquals(2, words.size());
        assertEquals("Hello", words.get(0).getText());
        assertEquals(100, words.get(0).getStartMs());
        assertEquals(600, words.get(0).getEndMs());
        assertTrue(words.get(0).hasSpaceAfter());
        assertEquals("world!", words.get(1).getText());
        assertEquals(1500, words.get(1).getEndMs());
    }

    @Test
    public void mergeTokenTimingsKeepsCjkTokensSpaceFree() {
        List<WordTiming> words = WhisperAsrAdapter.mergeTokenTimings(
                new String[]{"你好", "世界"},
                new float[]{0f, 0.5f}, 1000);
        assertEquals(1, words.size());
        assertEquals("你好世界", words.get(0).getText());
        assertTrue(!words.get(0).hasSpaceAfter());
    }

    @Test
    public void mergeTokenTimingsHandlesMissingTimestamps() {
        assertTrue(WhisperAsrAdapter.mergeTokenTimings(null, null, 1000).isEmpty());
        assertTrue(WhisperAsrAdapter.mergeTokenTimings(
                new String[]{"hi"}, new float[0], 1000).isEmpty());
    }

    @Test
    public void assignAgentsLabelsLinesByDominantSpeaker() {
        List<SpeakerDiarizer.Segment> segments = List.of(
                new SpeakerDiarizer.Segment(0, 8000, 0),
                new SpeakerDiarizer.Segment(8000, 16000, 1));
        long[] starts = {0, 2000, 4000, 8000, 10000, 12000};
        long[] ends = {2000, 4000, 6000, 10000, 12000, 14000};
        assertArrayEquals(new int[]{0, 0, 0, 1, 1, 1},
                SpeakerDiarizer.assignAgents(segments, starts, ends));
    }

    @Test
    public void assignAgentsRejectsSingleSpeakerTracks() {
        List<SpeakerDiarizer.Segment> segments = List.of(
                new SpeakerDiarizer.Segment(0, 16000, 0));
        long[] starts = {0, 4000, 8000};
        long[] ends = {2000, 6000, 10000};
        assertArrayEquals(new int[]{-1, -1, -1},
                SpeakerDiarizer.assignAgents(segments, starts, ends));
    }

    @Test
    public void assignAgentsDropsStarsWithTooLittleSinging() {
        // Speaker 1 covers one short line only, so the whole labeling is withheld.
        List<SpeakerDiarizer.Segment> segments = List.of(
                new SpeakerDiarizer.Segment(0, 9000, 0),
                new SpeakerDiarizer.Segment(9000, 11000, 1));
        long[] starts = {0, 3000, 6000, 9000};
        long[] ends = {3000, 6000, 9000, 11000};
        assertArrayEquals(new int[]{-1, -1, -1, -1},
                SpeakerDiarizer.assignAgents(segments, starts, ends));
    }

    @Test
    public void assignAgentsRequiresHalfLineCoverage() {
        List<SpeakerDiarizer.Segment> segments = List.of(
                new SpeakerDiarizer.Segment(0, 2000, 0),
                new SpeakerDiarizer.Segment(2000, 4000, 1),
                new SpeakerDiarizer.Segment(4000, 6000, 0),
                new SpeakerDiarizer.Segment(6000, 8000, 1),
                new SpeakerDiarizer.Segment(8000, 12000, 0),
                new SpeakerDiarizer.Segment(12000, 16000, 1));
        // The middle line straddles both speakers 50/50 on a short line; the first
        // speaker by map order must not claim it on a tie below half coverage.
        long[] starts = {0, 2000, 4000, 6000, 8000, 12000};
        long[] ends = {2000, 4000, 6000, 8000, 12000, 16000};
        int[] assigned = SpeakerDiarizer.assignAgents(segments, starts, ends);
        assertEquals(0, assigned[0]);
        assertEquals(1, assigned[1]);
    }
}
