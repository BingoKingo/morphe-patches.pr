/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream;
import android.content.Context;

import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import app.morphe.extension.shared.TestEnvironment;
import app.morphe.extension.shared.Utils;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public class TranscribeModelManagerTest {

    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    @BeforeClass
    public static void bootstrap() {
        TestEnvironment.bootstrap();
    }

    @Test
    public void extractRequiredFilesSkipsExtrasAndCreatesDirectories() throws IOException {
        final String root = TranscribeModelPack.SPLEETER_2STEMS_FP16.getArchiveRoot();
        File archive = temporaryFolder.newFile("spleeter.tar.bz2");
        byte[] vocals = "vocals-model".getBytes(StandardCharsets.UTF_8);
        byte[] accompaniment = "accompaniment-model".getBytes(StandardCharsets.UTF_8);

        try (OutputStream fileOut = new FileOutputStream(archive);
             BZip2CompressorOutputStream bz2 = new BZip2CompressorOutputStream(fileOut);
             TarArchiveOutputStream tar = new TarArchiveOutputStream(bz2)) {
            writeEntry(tar, root, new byte[0]);
            writeEntry(tar, root + "README.md", "docs".getBytes(StandardCharsets.UTF_8));
            writeEntry(tar, root + "vocals.fp16.onnx", vocals);
            writeEntry(tar, root + "accompaniment.fp16.onnx", accompaniment);
            tar.finish();
        }

        File installDirectory = temporaryFolder.newFolder("install");
        TranscribeModelManager.extractRequiredFiles(
                archive, TranscribeModelPack.SPLEETER_2STEMS_FP16, installDirectory);

        assertArrayEquals(vocals,
                Files.readAllBytes(new File(installDirectory, "vocals.fp16.onnx").toPath()));
        assertArrayEquals(accompaniment,
                Files.readAllBytes(new File(installDirectory, "accompaniment.fp16.onnx").toPath()));
        assertFalse(new File(installDirectory, "README.md").exists());
    }

    @Test(expected = IOException.class)
    public void extractRequiredFilesFailsWhenEntryIsMissing() throws IOException {
        final String root = TranscribeModelPack.SPLEETER_2STEMS_FP16.getArchiveRoot();
        File archive = temporaryFolder.newFile("incomplete.tar.bz2");
        try (OutputStream fileOut = new FileOutputStream(archive);
             BZip2CompressorOutputStream bz2 = new BZip2CompressorOutputStream(fileOut);
             TarArchiveOutputStream tar = new TarArchiveOutputStream(bz2)) {
            writeEntry(tar, root + "vocals.fp16.onnx", "vocals".getBytes(StandardCharsets.UTF_8));
            tar.finish();
        }
        TranscribeModelManager.extractRequiredFiles(
                archive, TranscribeModelPack.SPLEETER_2STEMS_FP16, temporaryFolder.newFolder("install"));
    }

    @Test
    public void installSingleFilePack() throws IOException {
        byte[] vadModel = "silero-vad".getBytes(StandardCharsets.UTF_8);
        File archive = temporaryFolder.newFile("silero_vad.onnx");
        Files.write(archive.toPath(), vadModel);
        File installDirectory = temporaryFolder.newFolder("vad");
        TranscribeModelManager.installPack(
                archive, TranscribeModelPack.SILERO_VAD, installDirectory);
        assertArrayEquals(vadModel,
                Files.readAllBytes(new File(installDirectory, "silero_vad.onnx").toPath()));
    }

    @Test
    public void formatLineLevelLrc() {
        assertEquals("[00:00.00]", LrcFormat.formatTimestamp(0));
        assertEquals("[00:12.34]", LrcFormat.formatTimestamp(12_345));
        assertEquals("[03:01.05]", LrcFormat.formatTimestamp(181_050));
        assertEquals(
                "[00:01.00]First line\n[01:02.03]Second line\n",
                LrcFormat.format(java.util.Arrays.asList(
                        new LyricsLine(1000, 3000, " First line "),
                        new LyricsLine(62_030, 65_000, "Second line"),
                        new LyricsLine(70_000, 72_000, ""))));
    }

    @Test
    public void extractForcedAlignmentPackFiles() throws IOException {
        TranscribeModelPack pack = TranscribeModelPack.ENGLISH_MFA_V3_1_0;
        String root = pack.getArchiveRoot();
        File archive = temporaryFolder.newFile("mfa.tar.bz2");
        try (OutputStream fileOut = new FileOutputStream(archive);
             BZip2CompressorOutputStream bz2 = new BZip2CompressorOutputStream(fileOut);
             TarArchiveOutputStream tar = new TarArchiveOutputStream(bz2)) {
            for (String required : pack.getRequiredFiles()) {
                writeEntry(tar, root + required, required.getBytes(StandardCharsets.UTF_8));
            }
            writeEntry(tar, root + "README.md", "docs".getBytes(StandardCharsets.UTF_8));
            tar.finish();
        }
        File installDirectory = temporaryFolder.newFolder("mfa-install");
        TranscribeModelManager.extractRequiredFiles(archive, pack, installDirectory);
        for (String required : pack.getRequiredFiles()) {
            assertTrue("Missing " + required, new File(installDirectory, required).isFile());
        }
        assertFalse(new File(installDirectory, "README.md").exists());
        assertArrayEquals("lexicon.txt".getBytes(StandardCharsets.UTF_8),
                Files.readAllBytes(new File(installDirectory, "lexicon.txt").toPath()));
    }

    @Test
    public void extractRequiredFilesStopsWhenCancelled() throws IOException {
        final String root = TranscribeModelPack.SPLEETER_2STEMS_FP16.getArchiveRoot();
        File archive = temporaryFolder.newFile("cancelled.tar.bz2");
        try (OutputStream fileOut = new FileOutputStream(archive);
             BZip2CompressorOutputStream bz2 = new BZip2CompressorOutputStream(fileOut);
             TarArchiveOutputStream tar = new TarArchiveOutputStream(bz2)) {
            writeEntry(tar, root + "vocals.fp16.onnx", "vocals".getBytes(StandardCharsets.UTF_8));
            writeEntry(tar, root + "accompaniment.fp16.onnx", "accompaniment".getBytes(StandardCharsets.UTF_8));
            tar.finish();
        }
        try {
            TranscribeModelManager.extractRequiredFiles(
                    archive, TranscribeModelPack.SPLEETER_2STEMS_FP16,
                    temporaryFolder.newFolder("cancelled-install"), () -> true);
            org.junit.Assert.fail("Expected extraction to stop when cancelled");
        } catch (IOException expected) {
            assertEquals("Extraction cancelled", expected.getMessage());
        }
    }

    @Test
    public void lrcSanitizesEmbeddedNewlines() {
        assertEquals(
                "[00:01.00]First line second line\n",
                LrcFormat.format(java.util.Collections.singletonList(
                        new LyricsLine(1000, 3000, "First line\r\nsecond line"))));
    }

    @Test
    public void enhancedLrcWritesWordTimestamps() {
        LyricsLine line = new LyricsLine(1000, 3000, "hello world",
                java.util.Arrays.asList(
                        new WordTiming(1000, 1800, "hello", true),
                        new WordTiming(1800, 3000, "world", false)));
        assertEquals(
                "[00:01.00]<00:01.00>hello <00:01.80>world<00:03.00>\n",
                LrcFormat.format(java.util.Collections.singletonList(line)));
    }

    @Test
    public void packInstallStateAndAsrSelection() throws IOException {
        Context context = Utils.getContext();
        TranscribeModelPack pack = TranscribeModelPack.SILERO_VAD;
        File installDirectory = TranscribeModelManager.getInstallDirectory(context, pack);
        TranscribeDownloadUtils.deleteRecursively(installDirectory);

        assertFalse(TranscribeModelManager.isPackInstalled(context, pack));
        installDirectory.mkdirs();
        Files.write(new File(installDirectory, "silero_vad.onnx").toPath(), new byte[]{1, 2, 3});
        assertTrue(TranscribeModelManager.isPackInstalled(context, pack));

        assertEquals(TranscribeModelPack.QWEN3_ASR_0_6B_INT8,
                TranscribeModelManager.getSelectedAsrPack());
        assertFalse(TranscribeModelManager.isAsrPackSupported(
                context, TranscribeModelPack.COHERE_TRANSCRIBE_2_NANO_INT8));
        TranscribeModelManager.deletePack(context, pack);
        assertFalse(TranscribeModelManager.isPackInstalled(context, pack));
    }

    @Test
    public void generateLexiconStripsProbabilitiesAndLowercases() throws IOException {
        File dictionary = temporaryFolder.newFile("test.dict");
        Files.write(dictionary.toPath(), (
                ";;; comment line\n"
                + "Hello\t0.99\t0.1\t1.0\t1.0\th ə l oː\n"
                + "hello\t0.01\t0.2\t1.0\t1.0\th ɛ l oː\n"
                + "world 1 0.0 0.0 0.0 w ɜː l d\n"
                + "lonely\n"
                + "\n").getBytes(StandardCharsets.UTF_8));
        File output = new File(temporaryFolder.newFolder("lexicon-out"), "lexicon.txt");

        TranscribeModelManager.generateLexicon(dictionary, output, () -> false);

        assertEquals("hello h ə l oː\nhello h ɛ l oː\nworld w ɜː l d\n",
                new String(Files.readAllBytes(output.toPath()), StandardCharsets.UTF_8));
    }

    @Test
    public void installUpstreamPackExtractsModelAndGeneratesLexicon() throws IOException {
        TranscribeModelPack pack = TranscribeModelPack.GERMAN_MFA_V3_0_0;
        File zipFile = temporaryFolder.newFile("german_mfa.zip");
        try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(
                new FileOutputStream(zipFile))) {
            for (String required : pack.getRequiredFiles()) {
                if (required.equals("lexicon.txt")) {
                    continue;
                }
                zip.putNextEntry(new java.util.zip.ZipEntry("german_mfa/" + required));
                zip.write(("content:" + required).getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
            zip.putNextEntry(new java.util.zip.ZipEntry("german_mfa/final.mdl"));
            zip.write("not-installed".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        File dictionary = temporaryFolder.newFile("german_mfa.dict");
        Files.write(dictionary.toPath(),
                "hallo\t0.99\t0.1\t1.0\t1.0\th a l oː\n".getBytes(StandardCharsets.UTF_8));
        File installDirectory = temporaryFolder.newFolder("upstream-install");

        TranscribeModelManager.installUpstreamPack(zipFile, dictionary, pack, installDirectory,
                () -> false);

        for (String required : pack.getRequiredFiles()) {
            assertTrue("Missing " + required,
                    new File(installDirectory, required).isFile());
        }
        assertFalse(new File(installDirectory, "final.mdl").exists());
        assertEquals("hallo h a l oː\n",
                new String(Files.readAllBytes(
                        new File(installDirectory, "lexicon.txt").toPath()),
                        StandardCharsets.UTF_8));
    }

    private static void writeEntry(TarArchiveOutputStream tar, String name, byte[] content)
            throws IOException {
        TarArchiveEntry entry = new TarArchiveEntry(name);
        entry.setSize(content.length);
        tar.putArchiveEntry(entry);
        if (content.length > 0) {
            tar.write(content);
        }
        tar.closeArchiveEntry();
    }
}
