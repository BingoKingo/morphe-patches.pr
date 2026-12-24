/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.music.patches.lyrics.derive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import app.morphe.extension.music.patches.lyrics.LyricsTestEnv;
import app.morphe.extension.music.patches.lyrics.model.Lyrics;
import app.morphe.extension.music.patches.lyrics.model.LyricsLine;
import app.morphe.extension.music.patches.lyrics.model.Word;

public class OfflineTranscriptionTest {

    @Before
    public void setUp() {
        LyricsTestEnv.bootstrap();
    }

    @Test
    public void providerNameUsesTranscriptionPrefix() {
        assertTrue(OfflineTranscription.isProviderName("Transcription (via Qwen3 ASR 0.6B)"));
        assertTrue(OfflineTranscription.isProviderName(
                OfflineTranscription.PROVIDER_PREFIX + "anything)"));
        assertFalse(OfflineTranscription.isProviderName("QuickLRC"));
        assertFalse(OfflineTranscription.isProviderName("Offline (qwen3-asr-0.6b-int8)"));
        assertFalse(OfflineTranscription.isProviderName(null));
    }

    @Test
    public void variantKeySeparatesLanguageAndWordLevel() {
        String base = "dQw4w9WgXcQ";
        assertEquals(base + "-v2-w-auto", OfflineTranscription.variantKey(base, true, null));
        assertEquals(base + "-v2-w-auto", OfflineTranscription.variantKey(base, true, "auto"));
        assertEquals(base + "-v2-l-zh", OfflineTranscription.variantKey(base, false, "zh-CN"));
        assertEquals(base + "-v2-w-yue", OfflineTranscription.variantKey(base, true, "yue"));
        assertNotEquals(OfflineTranscription.variantKey(base, true, "zh"),
                OfflineTranscription.variantKey(base, false, "zh"));
        assertNotEquals(OfflineTranscription.variantKey(base, true, "zh"),
                OfflineTranscription.variantKey(base, true, "en"));
    }

    @Test
    public void mergeAlignedKeepsOriginalAttributesAndWordedLines() {
        LyricsLine wordless = new LyricsLine(1000, 3000, "hello world",
                Collections.emptyList(), "v1", true, true, "Chorus");
        LyricsLine worded = new LyricsLine(3000, 5000, "second line",
                List.of(new Word(3000, 4000, "second", "sekundo", true),
                        new Word(4000, 5000, "line", null, false)),
                null, false, false, null);
        Lyrics original = new Lyrics(List.of(wordless, worded), "Provider", true,
                null, null, null, List.of("Writer"), List.of("credit line"), "raw", "ttml",
                "https://example.com/song", "about text", Map.of("v1", "Singer"));

        List<app.morphe.extension.transcribe.LyricsLine> aligned = List.of(
                new app.morphe.extension.transcribe.LyricsLine(1000, 3000, "hello world",
                        List.of(new app.morphe.extension.transcribe.WordTiming(
                                        1000, 2000, "hello", true),
                                new app.morphe.extension.transcribe.WordTiming(
                                        2000, 3000, "world", false))),
                // The aligner "found" different timings for the already-worded line; the
                // original (with its romaji) must win untouched.
                new app.morphe.extension.transcribe.LyricsLine(3000, 5000, "second line",
                        List.of(new app.morphe.extension.transcribe.WordTiming(
                                3000, 5000, "second line", false))));

        Lyrics merged = OfflineTranscription.mergeAligned(original, aligned,
                "english-mfa-v3.1.0", "[00:01.00]<00:01.00>hello <00:02.00>world<00:03.00>\n",
                java.util.Collections.nCopies(2, null));

        assertTrue(OfflineTranscription.isProviderName(merged.providerName()));
        assertEquals(List.of("Writer"), merged.songwriters());
        assertEquals(List.of("credit line"), merged.credits());
        assertEquals("https://example.com/song", merged.sourceUrl());
        assertEquals(Map.of("v1", "Singer"), merged.agentNames());

        LyricsLine first = merged.lines().get(0);
        assertEquals("v1", first.agentId());
        assertTrue(first.isDuet());
        assertTrue(first.isBG());
        assertEquals("Chorus", first.songPart());
        assertEquals(1000, first.startTimeMs());
        assertEquals(2, first.words().size());
        assertEquals(1000, first.words().get(0).startMs());
        assertEquals(3000, first.words().get(1).endMs());
        assertEquals("hello", first.words().get(0).text());
        assertTrue(first.words().get(0).endsWithSpace());

        assertSame(worded, merged.lines().get(1));
        assertEquals("sekundo", merged.lines().get(1).words().get(0).romaji());
    }

    @Test
    public void mergeAlignedFillsMissingAgentsOnly() {
        LyricsLine first = new LyricsLine(0, 2000, "hello world",
                Collections.emptyList(), null, false, false, null);
        LyricsLine second = new LyricsLine(2000, 4000, "second line",
                List.of(new Word(2000, 3000, "second", "sekundo", true),
                        new Word(3000, 4000, "line", null, false)),
                "original", false, false, null);
        Lyrics original = new Lyrics(List.of(first, second), "Provider", true,
                null, null, null, null, null, null, null, null, null,
                Map.of("original", "Lead"));
        List<app.morphe.extension.transcribe.LyricsLine> aligned = List.of(
                new app.morphe.extension.transcribe.LyricsLine(0, 2000, "hello world",
                        List.of(new app.morphe.extension.transcribe.WordTiming(
                                0, 1000, "hello", true))),
                new app.morphe.extension.transcribe.LyricsLine(2000, 4000, "second line",
                        List.of(new app.morphe.extension.transcribe.WordTiming(
                                2000, 4000, "second line", false))));

        Lyrics merged = OfflineTranscription.mergeAligned(original, aligned,
                "english-mfa-v3.1.0", "lrc", java.util.Arrays.asList("v1", "v2"));

        assertEquals("v1", merged.lines().get(0).agentId());
        // TTML convention: odd agents lead, even agents are the duet side.
        assertFalse(merged.lines().get(0).isDuet());
        assertEquals(1, merged.lines().get(0).words().size());
        // Already-tagged and already-worded line keeps its own agent and readings.
        assertEquals("original", merged.lines().get(1).agentId());
        assertFalse(merged.lines().get(1).isDuet());
        assertEquals("sekundo", merged.lines().get(1).words().get(0).romaji());
        // Diarization adds ids only, never invented display names.
        assertEquals(Map.of("original", "Lead"), merged.agentNames());
    }
}
