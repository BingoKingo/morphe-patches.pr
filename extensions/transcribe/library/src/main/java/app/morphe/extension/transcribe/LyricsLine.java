/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import java.util.Collections;
import java.util.List;

/** One line-level lyric with its VAD speech segment bounds, in milliseconds. */
public final class LyricsLine {

    private final long startMs;
    private final long endMs;
    private final String text;
    private final List<WordTiming> words;

    public LyricsLine(long startMs, long endMs, String text) {
        this(startMs, endMs, text, Collections.emptyList());
    }

    public LyricsLine(long startMs, long endMs, String text, List<WordTiming> words) {
        this.startMs = Math.max(0, startMs);
        this.endMs = Math.max(this.startMs, endMs);
        this.text = text == null ? ""
                : text.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ').trim();
        this.words = words == null || words.isEmpty()
                ? Collections.emptyList()
                : Collections.unmodifiableList(words);
    }

    public long getStartMs() {
        return startMs;
    }

    public long getEndMs() {
        return endMs;
    }

    public String getText() {
        return text;
    }

    /** @return Aligned word timings, or an empty list for a line-level-only result. */
    public List<WordTiming> getWords() {
        return words;
    }

    public boolean hasWords() {
        return !words.isEmpty();
    }
}
