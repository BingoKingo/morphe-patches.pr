/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches/pull/6988
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.assistant.captions;

/** One recognized word and its start offset from the start of the recognition session. */
public final class CaptionWord {

    private final String text;
    private final long timestampMs;

    public CaptionWord(String text, long timestampMs) {
        this.text = text == null ? "" : text;
        this.timestampMs = Math.max(0, timestampMs);
    }

    public String getText() {
        return text;
    }

    /** @return Milliseconds from the start of the recognition session. */
    public long getTimestampMs() {
        return timestampMs;
    }
}
