/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import java.io.IOException;

/** Thrown when the user cancels an in-progress offline transcription. */
public final class TranscriptionCancelledException extends IOException {
    public TranscriptionCancelledException() {
        super("Transcription cancelled");
    }
}
