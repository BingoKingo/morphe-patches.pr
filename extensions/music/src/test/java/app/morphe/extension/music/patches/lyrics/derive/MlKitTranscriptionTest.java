/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.music.patches.lyrics.derive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import app.morphe.extension.assistant.LyricsSpeechBridge;
import app.morphe.extension.assistant.captions.CaptionWord;
import app.morphe.extension.transcribe.LyricsLine;

public class MlKitTranscriptionTest {

    @Test
    public void timedSegmentsBecomeLinesWithWordTimings() {
        List<LyricsSpeechBridge.Segment> segments = Arrays.asList(
                new LyricsSpeechBridge.Segment("hello world", Arrays.asList(
                        new CaptionWord("hello", 1000),
                        new CaptionWord("world", 1800))),
                new LyricsSpeechBridge.Segment("next line", Arrays.asList(
                        new CaptionWord("next", 5000),
                        new CaptionWord("line", 5600))));

        List<LyricsLine> lines = MlKitTranscription.toLines(segments, 10_000);

        assertEquals(2, lines.size());
        assertEquals(1000, lines.get(0).getStartMs());
        // A line ends where the next line's first word starts.
        assertEquals(5000, lines.get(0).getEndMs());
        assertEquals("hello world", lines.get(0).getText());
        assertEquals(2, lines.get(0).getWords().size());
        assertEquals(1000, lines.get(0).getWords().get(0).getStartMs());
        assertEquals(1800, lines.get(0).getWords().get(0).getEndMs());
        assertTrue(lines.get(0).getWords().get(0).hasSpaceAfter());
        assertFalse(lines.get(0).getWords().get(1).hasSpaceAfter());
        assertEquals(5000, lines.get(1).getStartMs());
        // The last line runs to the end of the audio.
        assertEquals(10_000, lines.get(1).getEndMs());
        assertEquals(5600, lines.get(1).getWords().get(1).getStartMs());
    }

    @Test
    public void untimedSegmentsAreSpreadProportionally() {
        List<LyricsSpeechBridge.Segment> segments = Arrays.asList(
                new LyricsSpeechBridge.Segment("ab", Collections.emptyList()),
                new LyricsSpeechBridge.Segment("cdef", Collections.emptyList()));

        List<LyricsLine> lines = MlKitTranscription.toLines(segments, 6000);

        assertEquals(2, lines.size());
        assertEquals(0, lines.get(0).getStartMs());
        // "ab" is 2 of 6 chars, so it covers the first third of the track.
        assertEquals(2000, lines.get(0).getEndMs());
        assertEquals(2000, lines.get(1).getStartMs());
        assertEquals(6000, lines.get(1).getEndMs());
        assertTrue(lines.get(0).getWords().isEmpty());
    }

    @Test
    public void emptySegmentsProduceNoLines() {
        assertTrue(MlKitTranscription.toLines(Collections.emptyList(), 1000).isEmpty());
        assertTrue(MlKitTranscription.toLines(null, 1000).isEmpty());
        assertTrue(MlKitTranscription.toLines(Arrays.asList(
                new LyricsSpeechBridge.Segment("  ", Collections.emptyList())), 1000).isEmpty());
    }

    @Test
    public void segmentTextFallsBackToJoinedWords() {
        List<LyricsLine> lines = MlKitTranscription.toLines(Collections.singletonList(
                new LyricsSpeechBridge.Segment("", Arrays.asList(
                        new CaptionWord("你好", 100),
                        new CaptionWord("世界", 600)))), 5000);

        assertEquals(1, lines.size());
        assertEquals("你好世界", lines.get(0).getText());
        assertFalse(lines.get(0).getWords().get(0).hasSpaceAfter());
    }

    @Test
    public void localeMappingCoversSupportedAndRejectsOthers() {
        assertEquals("cmn-Hans-CN", MlKitTranscription.toMlKitLocale("zh"));
        assertEquals("cmn-Hant-TW", MlKitTranscription.toMlKitLocale("zh-TW"));
        assertEquals("en-US", MlKitTranscription.toMlKitLocale("en"));
        assertEquals("ja-JP", MlKitTranscription.toMlKitLocale("ja"));
        assertEquals("ko-KR", MlKitTranscription.toMlKitLocale("ko"));
        assertEquals("ru-RU", MlKitTranscription.toMlKitLocale("ru"));
        // Cantonese has no ML Kit locale; it must not silently route to Mandarin.
        assertNull(MlKitTranscription.toMlKitLocale("yue"));
        assertNull(MlKitTranscription.toMlKitLocale("uk"));
        assertTrue(MlKitTranscription.supportsLanguage(null));
        assertTrue(MlKitTranscription.supportsLanguage("auto"));
        assertTrue(MlKitTranscription.supportsLanguage("de"));
        assertFalse(MlKitTranscription.supportsLanguage("yue"));
    }

    @Test
    public void pcmConversionClipsAndEncodesLittleEndian() {
        byte[] pcm = MlKitTranscription.toPcm16le(new float[]{0f, 1f, -1f, 0.5f, 2f});

        assertEquals(10, pcm.length);
        assertEquals(0, (short) ((pcm[1] << 8) | (pcm[0] & 0xFF)));
        assertEquals(32767, (short) ((pcm[3] << 8) | (pcm[2] & 0xFF)));
        assertEquals(-32767, (short) ((pcm[5] << 8) | (pcm[4] & 0xFF)));
        assertEquals(16384, (short) ((pcm[7] << 8) | (pcm[6] & 0xFF)));
        // Out-of-range samples clip instead of wrapping.
        assertEquals(32767, (short) ((pcm[9] << 8) | (pcm[8] & 0xFF)));
    }
}
