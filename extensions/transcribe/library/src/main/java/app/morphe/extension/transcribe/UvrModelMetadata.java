/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import app.morphe.extension.shared.utils.AtomicFiles;

/**
 * Injects the metadata sherpa-onnx's UVR reader requires into a raw UVR (MDX-Net) ONNX file.
 *
 * <p>sherpa-onnx reads {@code metadata_props} (field 14 of the ONNX {@code ModelProto}) and
 * aborts when {@code model_type} is not {@code "UVR"} or a dimension is missing, so the raw
 * files from the UVR model repo cannot be loaded directly. The conversion upstream does this
 * with Python; here the same fields are appended with a minimal protobuf wire writer: every
 * top-level field is copied verbatim (streamed, so the 66 MB payload is never held in memory)
 * except existing {@code metadata_props}, which are dropped and replaced by the new entries.
 * Appending/replacing a repeated field is valid proto3 wire format for {@code ModelProto}.
 */
final class UvrModelMetadata {

    /** Field number of {@code metadata_props} in ONNX {@code ModelProto}. */
    private static final int METADATA_FIELD = 14;
    private static final int COPY_BUFFER_BYTES = 64 * 1024;

    private UvrModelMetadata() {
    }

    /** The metadata sherpa-onnx expects for Kim Inst, mirroring its own conversion script. */
    static LinkedHashMap<String, String> kimInstMetadata() {
        LinkedHashMap<String, String> metadata = new LinkedHashMap<>();
        metadata.put("model_type", "UVR");
        metadata.put("model_name", "Kim_Inst");
        metadata.put("sample_rate", "44100");
        metadata.put("comment", "Downloaded from "
                + "https://github.com/TRvlvr/model_repo/releases; "
                + "sherpa metadata injected on-device by Morphe");
        // dim_f/dim_t/dim_c are the graph input shape [batch, 4, 3072, 256]; n_fft is 2 * dim_f,
        // exactly as sherpa's conversion script derives it.
        metadata.put("n_fft", "6144");
        metadata.put("center", "1");
        metadata.put("window_type", "hann");
        metadata.put("win_length", "6144");
        metadata.put("hop_length", "1024");
        metadata.put("dim_t", "256");
        metadata.put("dim_f", "3072");
        metadata.put("dim_c", "4");
        metadata.put("stems", "2");
        return metadata;
    }

    /** Converts {@code rawModel} to {@code outputModel} atomically, replacing any existing output. */
    static void convert(File rawModel, File outputModel, Map<String, String> metadata)
            throws IOException {
        File partial = new File(outputModel.getPath() + AtomicFiles.PARTIAL_SUFFIX);
        try (InputStream in = new BufferedInputStream(new FileInputStream(rawModel));
             OutputStream out = new BufferedOutputStream(new FileOutputStream(partial))) {
            convert(in, out, metadata);
        } catch (IOException ex) {
            TranscribeDownloadUtils.deleteFile(partial);
            throw ex;
        }
        if (!partial.renameTo(outputModel)) {
            TranscribeDownloadUtils.deleteFile(partial);
            throw new IOException("Could not rename converted UVR model");
        }
    }

    /**
     * Copies a {@code ModelProto} from {@code in} to {@code out}, drops existing metadata_props
     * and appends the given ones. Neither stream is closed.
     */
    static void convert(InputStream in, OutputStream out, Map<String, String> metadata)
            throws IOException {
        byte[] buffer = new byte[COPY_BUFFER_BYTES];
        ByteArrayOutputStream header = new ByteArrayOutputStream();
        int read;
        while ((read = in.read()) != -1) {
            // Re-read the tag as a varint, keeping its raw bytes for verbatim copying.
            header.reset();
            header.write(read);
            long tag = readUnsignedVarint(in, header, read);
            int fieldNumber = (int) (tag >>> 3);
            int wireType = (int) (tag & 0x7);
            boolean skip = fieldNumber == METADATA_FIELD;
            switch (wireType) {
                case 0: { // varint
                    ByteArrayOutputStream valueHeader = new ByteArrayOutputStream();
                    readUnsignedVarint(in, valueHeader);
                    if (!skip) {
                        out.write(header.toByteArray());
                        out.write(valueHeader.toByteArray());
                    }
                    break;
                }
                case 1: // 64-bit
                    if (!skip) {
                        out.write(header.toByteArray());
                    }
                    copyBytes(in, out, 8, skip, buffer);
                    break;
                case 2: { // length-delimited
                    ByteArrayOutputStream lengthHeader = new ByteArrayOutputStream();
                    long length = readUnsignedVarint(in, lengthHeader);
                    if (!skip) {
                        out.write(header.toByteArray());
                        out.write(lengthHeader.toByteArray());
                    }
                    copyBytes(in, out, length, skip, buffer);
                    break;
                }
                case 5: // 32-bit
                    if (!skip) {
                        out.write(header.toByteArray());
                    }
                    copyBytes(in, out, 4, skip, buffer);
                    break;
                default:
                    throw new IOException("Unsupported protobuf wire type: " + wireType);
            }
        }
        for (Map.Entry<String, String> entry : metadata.entrySet()) {
            byte[] body = encodeEntry(entry.getKey(), entry.getValue());
            writeUnsignedVarint(out, ((long) METADATA_FIELD << 3) | 2);
            writeUnsignedVarint(out, body.length);
            out.write(body);
        }
        out.flush();
    }

    /** Copies (or discards, when {@code skip}) exactly {@code length} payload bytes; callers write the field header first. */
    private static void copyBytes(InputStream in, OutputStream out, long length, boolean skip,
                                  byte[] buffer) throws IOException {
        long remaining = length;
        while (remaining > 0) {
            int wanted = (int) Math.min(buffer.length, remaining);
            int read = in.read(buffer, 0, wanted);
            if (read == -1) {
                throw new IOException("Truncated ONNX model");
            }
            if (!skip) {
                out.write(buffer, 0, read);
            }
            remaining -= read;
        }
    }

    private static byte[] encodeEntry(String key, String value) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        byte[] keyBytes = key.getBytes(StandardCharsets.UTF_8);
        writeUnsignedVarint(body, (1L << 3) | 2);
        writeUnsignedVarint(body, keyBytes.length);
        body.write(keyBytes);
        byte[] valueBytes = value.getBytes(StandardCharsets.UTF_8);
        writeUnsignedVarint(body, (2L << 3) | 2);
        writeUnsignedVarint(body, valueBytes.length);
        body.write(valueBytes);
        return body.toByteArray();
    }

    private static long readUnsignedVarint(InputStream in, ByteArrayOutputStream rawCapture)
            throws IOException {
        int first = in.read();
        if (first == -1) {
            throw new IOException("Truncated ONNX model");
        }
        rawCapture.write(first);
        return readUnsignedVarint(in, rawCapture, first);
    }

    private static long readUnsignedVarint(InputStream in, ByteArrayOutputStream rawCapture,
                                           int firstByte) throws IOException {
        long result = firstByte & 0x7F;
        int shift = 7;
        int next = firstByte;
        while ((next & 0x80) != 0) {
            next = in.read();
            if (next == -1) {
                throw new IOException("Truncated ONNX model");
            }
            rawCapture.write(next);
            result |= (long) (next & 0x7F) << shift;
            shift += 7;
            if (shift > 63) {
                throw new IOException("Invalid varint in ONNX model");
            }
        }
        return result;
    }

    private static void writeUnsignedVarint(OutputStream out, long value) throws IOException {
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
}
