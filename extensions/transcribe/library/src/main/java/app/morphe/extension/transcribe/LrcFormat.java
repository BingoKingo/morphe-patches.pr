/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import java.util.List;
import java.util.Locale;

/** Writes line-level LRC, or enhanced LRC when word timings are available. */
public final class LrcFormat {

    private LrcFormat() {
    }

    public static String formatTimestamp(long timestampMs) {
        return "[" + formatCentiseconds(timestampMs) + "]";
    }

    /** @return {@code mm:ss.xx} without the surrounding LRC brackets, for enhanced LRC tags. */
    private static String formatCentiseconds(long timestampMs) {
        long totalCentiseconds = Math.max(0, timestampMs) / 10;
        long centiseconds = totalCentiseconds % 100;
        long totalSeconds = totalCentiseconds / 100;
        long seconds = totalSeconds % 60;
        long minutes = totalSeconds / 60;
        return String.format(Locale.ROOT, "%02d:%02d.%02d", minutes, seconds, centiseconds);
    }

    /** @return Line-level or enhanced word-level LRC text, with an empty line dropped. */
    public static String format(List<LyricsLine> lines) {
        StringBuilder lrc = new StringBuilder();
        for (LyricsLine line : lines) {
            if (line.getText().isEmpty()) {
                continue;
            }
            lrc.append(formatTimestamp(line.getStartMs()));
            if (line.hasWords()) {
                appendEnhancedWords(lrc, line);
            } else {
                lrc.append(line.getText());
            }
            lrc.append('\n');
        }
        return lrc.toString();
    }

    private static void appendEnhancedWords(StringBuilder lrc, LyricsLine line) {
        List<WordTiming> words = line.getWords();
        WordTiming lastNonEmpty = null;
        for (WordTiming word : words) {
            if (word.getText().isEmpty()) {
                continue;
            }
            lrc.append('<')
                    .append(formatCentiseconds(word.getStartMs()))
                    .append('>')
                    .append(word.getText());
            if (word.hasSpaceAfter()) {
                lrc.append(' ');
            }
            lastNonEmpty = word;
        }
        if (lastNonEmpty == null) {
            lrc.append(line.getText());
            return;
        }
        long endMs = lastNonEmpty.getEndMs();
        if (endMs > lastNonEmpty.getStartMs()) {
            lrc.append('<').append(formatCentiseconds(endMs)).append('>');
        }
    }
}
