/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

/** One aligned word (or Chinese character) with its start and end time in milliseconds. */
public final class WordTiming {

    private final long startMs;
    private final long endMs;
    private final String text;
    private final boolean spaceAfter;

    public WordTiming(long startMs, long endMs, String text, boolean spaceAfter) {
        this.startMs = Math.max(0, startMs);
        this.endMs = Math.max(this.startMs, endMs);
        this.text = text == null ? "" : text.trim();
        this.spaceAfter = spaceAfter;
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

    /** @return Whether the original line had whitespace after this word. */
    public boolean hasSpaceAfter() {
        return spaceAfter;
    }
}
