/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import java.util.Arrays;
import java.util.List;

/** Presets fix the pipeline; the ASR and separation packs are chosen independently. */
public final class TranscribePresets {

    /** Manual offline fallback: decode → selected separator → Silero VAD → selected ASR → line-level LRC. */
    public static final String LYRICS_OFFLINE = "lyrics-offline";

    private TranscribePresets() {
    }

    /** @return The packs needed by the offline lyrics preset for the currently selected ASR and separator. */
    public static List<TranscribeModelPack> getRequiredPacks() {
        return Arrays.asList(
                TranscribeModelPack.SILERO_VAD,
                TranscribeModelManager.getSelectedSeparationPack(),
                TranscribeModelManager.getSelectedAsrPack());
    }

    /** @return If the ONNX runtime and all packs of the offline lyrics preset are installed. */
    public static boolean isLyricsOfflineReady(android.content.Context context) {
        return TranscribeModelManager.isPipelineReady(context);
    }
}
