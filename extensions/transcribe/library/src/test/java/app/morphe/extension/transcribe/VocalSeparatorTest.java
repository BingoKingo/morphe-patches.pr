/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

import com.sun.jna.Native;
import com.sun.jna.Structure;

import org.junit.Test;

public class VocalSeparatorTest {

    @Test
    public void jnaStructuresMatchCApiLayoutOn64Bit() {
        boolean is64Bit;
        try {
            is64Bit = Native.POINTER_SIZE == 8;
        } catch (UnsatisfiedLinkError ex) {
            // The desktop JNA dispatch library cannot load on Android (Termux) hosts.
            assumeTrue(false);
            return;
        }
        assumeTrue(is64Bit);
        assertEquals(16, new SherpaOnnxCApi.SpleeterModelConfig().size());
        assertEquals(8, new SherpaOnnxCApi.UvrModelConfig().size());
        assertEquals(40, new SherpaOnnxCApi.ModelConfig().size());
        assertEquals(40, new SherpaOnnxCApi.Config().size());
        assertEquals(16, new SherpaOnnxCApi.Stem().size());
        assertEquals(16, new SherpaOnnxCApi.Output().size());
    }

    @Test
    public void resampleLinearPreservesConstantSignalAndLength() {
        float[] input = new float[160];
        java.util.Arrays.fill(input, 0.5f);
        float[] up = VocalSeparator.resampleLinear(input, 16_000, 44_100);
        assertEquals(441, up.length);
        assertArrayEquals(input, VocalSeparator.resampleLinear(up, 44_100, 16_000), 0.001f);
        assertArrayEquals(input, VocalSeparator.resampleLinear(input, 16_000, 16_000), 0f);
        assertEquals(0, VocalSeparator.resampleLinear(new float[0], 44_100, 16_000).length);
    }
}
