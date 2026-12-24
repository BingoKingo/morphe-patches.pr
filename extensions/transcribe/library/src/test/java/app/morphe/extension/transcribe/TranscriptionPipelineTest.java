/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class TranscriptionPipelineTest {

    @Test
    public void sliceBoundsConvertMsToSamples() {
        // 16 kHz: 1000 ms is 16000 samples.
        assertArrayEquals(new int[]{0, 16_000},
                TranscriptionPipeline.sliceBounds(0, 1000, 100_000));
        assertArrayEquals(new int[]{16_000, 32_000},
                TranscriptionPipeline.sliceBounds(1000, 2000, 100_000));
    }

    @Test
    public void alignmentStateExplainsFallbacks() {
        assertEquals(TranscriptionResult.AlignmentState.NOT_REQUESTED,
                TranscriptionPipeline.alignmentState(false, true, true, 5, 5));
        assertEquals(TranscriptionResult.AlignmentState.SKIPPED_UNSUPPORTED_LANGUAGE,
                TranscriptionPipeline.alignmentState(true, false, false, 0, 5));
        assertEquals(TranscriptionResult.AlignmentState.SKIPPED_PACK_NOT_INSTALLED,
                TranscriptionPipeline.alignmentState(true, true, false, 0, 5));
        assertEquals(TranscriptionResult.AlignmentState.NO_WORDS_MATCHED,
                TranscriptionPipeline.alignmentState(true, true, true, 0, 5));
        assertEquals(TranscriptionResult.AlignmentState.PARTIAL,
                TranscriptionPipeline.alignmentState(true, true, true, 2, 5));
        assertEquals(TranscriptionResult.AlignmentState.ALIGNED,
                TranscriptionPipeline.alignmentState(true, true, true, 5, 5));
    }

    @Test
    public void sliceBoundsClampToAudioAndKeepOrder() {
        assertArrayEquals(new int[]{0, 100},
                TranscriptionPipeline.sliceBounds(-500, 999_999, 100));
        assertArrayEquals(new int[]{50, 50},
                TranscriptionPipeline.sliceBounds(10_000, 5_000, 50));
        assertArrayEquals(new int[]{0, 0},
                TranscriptionPipeline.sliceBounds(0, 0, 0));
    }
}
