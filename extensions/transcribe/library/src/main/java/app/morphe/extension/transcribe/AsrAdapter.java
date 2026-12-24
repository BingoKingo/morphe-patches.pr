/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import androidx.annotation.Nullable;

import java.io.IOException;
import java.util.Collections;
import java.util.List;

/** Pluggable offline ASR backend. Only one adapter is loaded per transcription run. */
public interface AsrAdapter extends AutoCloseable {

    /** @return The pinned model id recorded on the generated LRC. */
    String getModelId();

    /** @return The language detected for the most recent segment, or null when unknown. */
    @Nullable
    default String getLanguage() {
        return null;
    }

    /** @param samples 16 kHz mono float PCM of one VAD speech segment. */
    String transcribe(float[] samples) throws IOException;

    /**
     * @return Word timings for the most recent segment, relative to the segment start, or
     *         empty when this stack reports no timings of its own. Callers offset them by
     *         the segment start.
     */
    default List<WordTiming> getLastWordTimings() {
        return Collections.emptyList();
    }

    @Override
    void close();
}
