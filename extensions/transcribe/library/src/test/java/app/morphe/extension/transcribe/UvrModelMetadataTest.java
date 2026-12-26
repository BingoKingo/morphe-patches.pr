/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class UvrModelMetadataTest {

    @Test
    public void convertDropsOldMetadataAndPreservesOtherFields() throws IOException {
        byte[] input = modelProto(
                varintField(1, 150),
                lengthField(7, "graph-bytes"),
                lengthField(14, entry("stale", "old-value")),
                fixed32Field(20, new byte[]{1, 2, 3, 4}),
                fixed64Field(21, new byte[]{1, 2, 3, 4, 5, 6, 7, 8}),
                varintField(2, 3));
        LinkedHashMap<String, String> metadata = new LinkedHashMap<>();
        metadata.put("model_type", "UVR");
        metadata.put("dim_f", "3072");

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        UvrModelMetadata.convert(new ByteArrayInputStream(input), out, metadata);

        List<Field> fields = parse(out.toByteArray());
        // Non-metadata fields keep their payloads and relative order.
        assertEquals(1, count(fields, 1));
        List<Field> kept = new ArrayList<>();
        for (Field field : fields) {
            if (field.number != 14) {
                kept.add(field);
            }
        }
        assertArrayEquals(new byte[]{0x08, (byte) 0x96, 0x01},
                concat(kept.get(0).raw));
        assertArrayEquals("graph-bytes".getBytes(StandardCharsets.UTF_8), kept.get(1).payload);
        assertArrayEquals(new byte[]{1, 2, 3, 4}, kept.get(2).payload);
        assertArrayEquals(new byte[]{1, 2, 3, 4, 5, 6, 7, 8}, kept.get(3).payload);
        assertEquals(5, kept.size());

        List<Field> injected = fieldsOf(fields, 14);
        assertEquals(2, injected.size());
        assertEquals("model_type", entryValue(injected.get(0).payload, 1));
        assertEquals("UVR", entryValue(injected.get(0).payload, 2));
        assertEquals("dim_f", entryValue(injected.get(1).payload, 1));
        assertEquals("3072", entryValue(injected.get(1).payload, 2));
    }

    @Test
    public void kimMetadataMatchesSherpaConversion() {
        Map<String, String> metadata = UvrModelMetadata.kimInstMetadata();
        assertEquals(13, metadata.size());
        assertEquals("UVR", metadata.get("model_type"));
        assertEquals("Kim_Inst", metadata.get("model_name"));
        assertEquals("44100", metadata.get("sample_rate"));
        assertEquals("6144", metadata.get("n_fft"));
        assertEquals("6144", metadata.get("win_length"));
        assertEquals("1024", metadata.get("hop_length"));
        assertEquals("3072", metadata.get("dim_f"));
        assertEquals("256", metadata.get("dim_t"));
        assertEquals("4", metadata.get("dim_c"));
        assertEquals("2", metadata.get("stems"));
    }

    @Test
    public void convertRejectsTruncatedInput() {
        byte[] truncated = lengthField(7, "graph");
        try {
            UvrModelMetadata.convert(new ByteArrayInputStream(truncated),
                    new ByteArrayOutputStream(), UvrModelMetadata.kimInstMetadata());
            // Drop the last payload byte: rebuild a header promising 5 bytes with only 4.
            byte[] bad = new byte[]{(byte) 0x3A, 0x05, 'g', 'r', 'a', 'p'};
            UvrModelMetadata.convert(new ByteArrayInputStream(bad),
                    new ByteArrayOutputStream(), UvrModelMetadata.kimInstMetadata());
            fail("Expected truncated model to be rejected");
        } catch (IOException expected) {
            // First convert consumed the valid input; the second must fail.
        }
    }

    private static byte[] modelProto(byte[]... fields) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] field : fields) {
            out.write(field, 0, field.length);
        }
        return out.toByteArray();
    }

    private static byte[] varintField(int number, long value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarint(out, ((long) number << 3) | 0);
        writeVarint(out, value);
        return out.toByteArray();
    }

    private static byte[] lengthField(int number, byte[] payload) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarint(out, ((long) number << 3) | 2);
        writeVarint(out, payload.length);
        out.write(payload, 0, payload.length);
        return out.toByteArray();
    }

    private static byte[] lengthField(int number, String payload) {
        return lengthField(number, payload.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] fixed32Field(int number, byte[] payload) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarint(out, ((long) number << 3) | 5);
        out.write(payload, 0, payload.length);
        return out.toByteArray();
    }

    private static byte[] fixed64Field(int number, byte[] payload) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarint(out, ((long) number << 3) | 1);
        out.write(payload, 0, payload.length);
        return out.toByteArray();
    }

    private static byte[] entry(String key, String value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] keyBytes = key.getBytes(StandardCharsets.UTF_8);
        writeVarint(out, (1L << 3) | 2);
        writeVarint(out, keyBytes.length);
        out.write(keyBytes, 0, keyBytes.length);
        byte[] valueBytes = value.getBytes(StandardCharsets.UTF_8);
        writeVarint(out, (2L << 3) | 2);
        writeVarint(out, valueBytes.length);
        out.write(valueBytes, 0, valueBytes.length);
        return out.toByteArray();
    }

    private static String entryValue(byte[] entry, int fieldNumber) {
        for (Field field : parse(entry)) {
            if (field.number == fieldNumber) {
                return new String(field.payload, StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        long remaining = value;
        while (true) {
            int bits = (int) (remaining & 0x7F);
            remaining >>>= 7;
            if (remaining == 0) {
                out.write(bits);
                return;
            }
            out.write(bits | 0x80);
        }
    }

    private static final class Field {
        final int number;
        final byte[] payload;
        final byte[] raw;

        Field(int number, byte[] payload, byte[] raw) {
            this.number = number;
            this.payload = payload;
            this.raw = raw;
        }
    }

    private static List<Field> parse(byte[] data) {
        List<Field> fields = new ArrayList<>();
        int[] pos = {0};
        while (pos[0] < data.length) {
            int start = pos[0];
            long tag = readVarint(data, pos);
            int number = (int) (tag >>> 3);
            int wireType = (int) (tag & 0x7);
            byte[] payload;
            if (wireType == 0) {
                int valueStart = pos[0];
                readVarint(data, pos);
                payload = java.util.Arrays.copyOfRange(data, valueStart, pos[0]);
            } else if (wireType == 2) {
                long length = readVarint(data, pos);
                payload = java.util.Arrays.copyOfRange(data, pos[0], pos[0] + (int) length);
                pos[0] += (int) length;
            } else if (wireType == 5) {
                payload = java.util.Arrays.copyOfRange(data, pos[0], pos[0] + 4);
                pos[0] += 4;
            } else if (wireType == 1) {
                payload = java.util.Arrays.copyOfRange(data, pos[0], pos[0] + 8);
                pos[0] += 8;
            } else {
                throw new IllegalArgumentException("wire type " + wireType);
            }
            fields.add(new Field(number, payload,
                    java.util.Arrays.copyOfRange(data, start, pos[0])));
        }
        return fields;
    }

    private static long readVarint(byte[] data, int[] pos) {
        long result = 0;
        int shift = 0;
        int current;
        do {
            current = data[pos[0]++];
            result |= (long) (current & 0x7F) << shift;
            shift += 7;
        } while ((current & 0x80) != 0);
        return result;
    }

    private static int count(List<Field> fields, int number) {
        int count = 0;
        for (Field field : fields) {
            if (field.number == number) {
                count++;
            }
        }
        return count;
    }

    private static List<Field> fieldsOf(List<Field> fields, int number) {
        List<Field> result = new ArrayList<>();
        for (Field field : fields) {
            if (field.number == number) {
                result.add(field);
            }
        }
        return result;
    }

    private static byte[] concat(byte[] data) {
        return data;
    }
}
