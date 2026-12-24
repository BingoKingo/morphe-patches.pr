/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.music.patches.lyrics.derive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import app.morphe.extension.music.patches.lyrics.LyricsTestEnv;
import app.morphe.extension.music.patches.lyrics.model.Lyrics;
import app.morphe.extension.music.patches.lyrics.model.LyricsLine;
import app.morphe.extension.music.patches.lyrics.model.Word;

public class GeneratedLyricsSidecarTest {

    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Before
    public void setUp() {
        LyricsTestEnv.bootstrap();
    }

    private static final String LRC =
            "[00:01.00]<00:01.00>hello <00:02.00>world<00:03.00>\n"
            + "[00:03.00]second line\n";

    private static Lyrics fullLyrics() {
        LyricsLine duet = new LyricsLine(1000, 3000, "hello world",
                List.of(new Word(1000, 2000, "hello", "hola", true, "ruby1"),
                        new Word(2000, 3000, "world", null, false)),
                "v1", true, false, "Verse");
        LyricsLine plain = new LyricsLine(3000, 4567, "second line",
                Collections.emptyList(), null, false, true, null);
        LyricsLine empty = new LyricsLine(5000, 6000, "", Collections.emptyList(),
                null, false, false, null);
        LyricsLine note = new LyricsLine(6000, 7000, "♪", Collections.emptyList(),
                null, false, false, null);
        LyricsLine romanized = new LyricsLine(1000, 3000, "hola mundo",
                Collections.emptyList(), null, false, false, null);
        return new Lyrics(List.of(duet, empty, plain, note), "Transcription (via test)",
                true, List.of(romanized),
                Map.of("es", List.of(romanized)), null,
                List.of("Writer One", "Writer Two"), List.of("Written by Someone"),
                LRC, "lrc", "https://example.com/song", "About the song",
                Map.of("v1", "Singer One"));
    }

    private static List<LyricsLine> parsedCounterparts() {
        // What an LRC reload produces: same texts, every attribute stripped.
        return List.of(
                new LyricsLine(1000, 3000, "hello world", Collections.emptyList(),
                        null, false, false, null),
                new LyricsLine(3000, 4567, "second line", Collections.emptyList(),
                        null, false, false, null));
    }

    @Test
    public void filteredLinesDropEmptyAndNoteLines() {
        assertEquals(2, GeneratedLyricsSidecar.filteredLines(fullLyrics().lines()).size());
    }

    @Test
    public void roundTripPreservesEveryField() throws Exception {
        File directory = temporaryFolder.newFolder("cache");
        File lrcFile = new File(directory, "song-v2-w-zh.lrc");
        Files.write(lrcFile.toPath(), LRC.getBytes(StandardCharsets.UTF_8));
        File sidecarFile = GeneratedLyricsSidecar.fileFor(lrcFile);
        assertEquals(new File(directory, "song-v2-w-zh.attrs.json"), sidecarFile);

        GeneratedLyricsSidecar.write(sidecarFile, fullLyrics(), LRC);
        Lyrics restored = GeneratedLyricsSidecar.read(sidecarFile, lrcFile,
                parsedCounterparts());

        org.junit.Assert.assertNotNull(restored);
        assertEquals("Transcription (via test)", restored.providerName());
        assertTrue(restored.synced());
        assertEquals(List.of("Writer One", "Writer Two"), restored.songwriters());
        assertEquals(List.of("Written by Someone"), restored.credits());
        assertEquals("https://example.com/song", restored.sourceUrl());
        assertEquals("About the song", restored.about());
        assertEquals(Map.of("v1", "Singer One"), restored.agentNames());
        assertEquals(LRC, restored.rawFormat());
        assertEquals("hola mundo", restored.romanization().get(0).text());
        assertEquals("hola mundo", restored.translations().get("es").get(0).text());

        assertEquals(2, restored.lines().size());
        LyricsLine first = restored.lines().get(0);
        assertEquals("v1", first.agentId());
        assertTrue(first.isDuet());
        assertEquals("Verse", first.songPart());
        assertEquals(2, first.words().size());
        assertEquals("hola", first.words().get(0).romaji());
        assertEquals("ruby1", first.words().get(0).ruby());
        assertEquals(4567, restored.lines().get(1).endTimeMs());
        assertTrue(restored.lines().get(1).isBG());
    }

    @Test
    public void mismatchedSidecarFallsBackToNull() throws Exception {
        File directory = temporaryFolder.newFolder("cache2");
        File lrcFile = new File(directory, "song.lrc");
        Files.write(lrcFile.toPath(), LRC.getBytes(StandardCharsets.UTF_8));
        File sidecarFile = GeneratedLyricsSidecar.fileFor(lrcFile);
        GeneratedLyricsSidecar.write(sidecarFile, fullLyrics(), LRC);

        // LRC changed after the sidecar was written: SHA no longer matches.
        Files.write(lrcFile.toPath(), "[00:09.00]changed\n".getBytes(StandardCharsets.UTF_8));
        assertNull(GeneratedLyricsSidecar.read(sidecarFile, lrcFile, parsedCounterparts()));

        // Restored LRC, but the parsed line count moved on.
        Files.write(lrcFile.toPath(), LRC.getBytes(StandardCharsets.UTF_8));
        assertNull(GeneratedLyricsSidecar.read(sidecarFile, lrcFile,
                List.of(parsedCounterparts().get(0))));

        // Same count, different text.
        assertNull(GeneratedLyricsSidecar.read(sidecarFile, lrcFile, List.of(
                new LyricsLine(1000, 3000, "different", Collections.emptyList(),
                        null, false, false, null),
                parsedCounterparts().get(1))));

        // No sidecar at all.
        assertNull(GeneratedLyricsSidecar.read(new File(directory, "missing.attrs.json"),
                lrcFile, parsedCounterparts()));
    }
}
