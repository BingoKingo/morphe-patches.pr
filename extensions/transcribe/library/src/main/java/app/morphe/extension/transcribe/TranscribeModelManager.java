/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import static app.morphe.extension.shared.StringRef.str;
import static app.morphe.extension.shared.settings.Setting.ImportExport;

import android.content.Context;

import androidx.annotation.Nullable;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.requests.Requester;
import app.morphe.extension.shared.settings.StringSetting;
import app.morphe.extension.shared.utils.AtomicFiles;
import app.morphe.extension.shared.utils.DaemonThreads;

/** Pinned, independently downloadable model packs; only the selected ASR is loaded per run. */
public final class TranscribeModelManager {

    private static final String MODELS_DIRECTORY = "onnx_models";
    private static final String DOWNLOADS_DIRECTORY = MODELS_DIRECTORY;

    /** The ASR used by the offline lyrics preset. Only one ASR model is loaded at a time. */
    private static final StringSetting SELECTED_ASR = new StringSetting(
            "morphe_transcribe_asr_model",
            TranscribeModelPack.QWEN3_ASR_0_6B_INT8.getId(),
            false,
            ImportExport.EXCLUDE);

    /** The vocal separator used before ASR. Only one separation model runs at a time. */
    private static final StringSetting SELECTED_SEPARATOR = new StringSetting(
            "morphe_transcribe_separator_model",
            TranscribeModelPack.SPLEETER_2STEMS_FP16.getId(),
            false,
            ImportExport.EXCLUDE);

    private static final ExecutorService DOWNLOAD_EXECUTOR =
            DaemonThreads.newSingleThreadExecutor("transcribe-model-download");

    private static volatile boolean downloading;
    @Nullable
    private static volatile TranscribeModelPack downloadingPack;
    private static volatile boolean cancelRequested;
    private static volatile int downloadPercent = -1;
    private static volatile boolean downloadVerifying;
    private static volatile boolean downloadExtracting;
    private static volatile boolean downloadAutomatic;
    private static volatile boolean downloadPaused;
    @Nullable
    private static DownloadListener downloadListener;

    private TranscribeModelManager() {
    }

    public interface DownloadListener {
        void onProgress(int percent);

        void onVerifying();

        void onExtracting();

        void onCompleted();

        /** @param message Error text to show, or null if the user canceled. */
        void onFailed(@Nullable String message);

        /** An automatic download stopped because the phone left its unmetered network. */
        void onPaused();
    }

    public static File getInstallDirectory(Context context, TranscribeModelPack pack) {
        return new File(new File(context.getNoBackupFilesDir(), MODELS_DIRECTORY), pack.getId());
    }

    /** @return The installed path of one file of a pack, relative to its install directory. */
    public static File getFile(Context context, TranscribeModelPack pack, String relativePath) {
        return new File(getInstallDirectory(context, pack), relativePath);
    }

    private static File getPartialFile(Context context, TranscribeModelPack pack) {
        return new File(new File(context.getNoBackupFilesDir(), DOWNLOADS_DIRECTORY),
                pack.getArchiveFileName() + AtomicFiles.PARTIAL_SUFFIX);
    }

    private static String dictionaryFileName(TranscribeModelPack pack) {
        String url = pack.getDictionaryUrl();
        int slash = url == null ? -1 : url.lastIndexOf('/');
        return slash < 0 ? url : url.substring(slash + 1);
    }

    private static File getDictionaryPartialFile(Context context, TranscribeModelPack pack) {
        return new File(new File(context.getNoBackupFilesDir(), DOWNLOADS_DIRECTORY),
                dictionaryFileName(pack) + AtomicFiles.PARTIAL_SUFFIX);
    }

    /** @return If every required file of the pack is installed. */
    public static boolean isPackInstalled(Context context, TranscribeModelPack pack) {
        for (String relativePath : pack.getRequiredFiles()) {
            if (!getFile(context, pack, relativePath).isFile()) {
                return false;
            }
        }
        return true;
    }

    /** @return The selected ASR pack, falling back to the default if the saved id is unknown. */
    public static TranscribeModelPack getSelectedAsrPack() {
        TranscribeModelPack pack = TranscribeModelPack.findAsrPack(SELECTED_ASR.get());
        return pack != null ? pack : TranscribeModelPack.QWEN3_ASR_0_6B_INT8;
    }

    public static void selectAsrPack(TranscribeModelPack pack) {
        if (pack.getKind() != TranscribeModelPack.Kind.ASR) {
            throw new IllegalArgumentException("Not an ASR pack: " + pack.getId());
        }
        SELECTED_ASR.save(pack.getId());
    }

    /** @return If the installed native runtime can run the given ASR pack. */
    public static boolean isAsrPackSupported(Context context, TranscribeModelPack pack) {
        if (pack.getKind() != TranscribeModelPack.Kind.ASR
                || !SharedOnnxRuntime.isRuntimeInstalled(context)) {
            return false;
        }
        if (pack == TranscribeModelPack.COHERE_TRANSCRIBE_2_NANO_INT8) {
            return SharedOnnxRuntime.supportsCohereTranscribeV2();
        }
        return true;
    }

    /** @return The selected separation pack, falling back to the default if the saved id is unknown. */
    public static TranscribeModelPack getSelectedSeparationPack() {
        TranscribeModelPack pack = TranscribeModelPack.findSeparationPack(SELECTED_SEPARATOR.get());
        return pack != null ? pack : TranscribeModelPack.SPLEETER_2STEMS_FP16;
    }

    public static void selectSeparationPack(TranscribeModelPack pack) {
        if (pack.getKind() != TranscribeModelPack.Kind.SEPARATION) {
            throw new IllegalArgumentException("Not a separation pack: " + pack.getId());
        }
        SELECTED_SEPARATOR.save(pack.getId());
    }

    /** @return If the installed native runtime can run the given separation pack. */
    public static boolean isSeparationPackSupported(Context context, TranscribeModelPack pack) {
        return pack.getKind() == TranscribeModelPack.Kind.SEPARATION
                && SharedOnnxRuntime.isRuntimeInstalled(context);
    }

    /**
     * @return The forced-aligner pack in the catalog for a reported language (code, English
     *         name, or alias), or null when no aligner exists for it. Unlike
     *         {@link #getAlignmentPack} this does not require the pack to be installed.
     */
    @Nullable
    public static TranscribeModelPack findAlignmentPack(@Nullable String language) {
        return TranscribeModelPack.findAlignmentPack(language);
    }

    /** @return The language codes that have a forced aligner in the catalog. */
    public static java.util.List<String> getAlignmentLanguageCodes() {
        return TranscribeModelPack.getAlignmentLanguageCodes();
    }

    /** @return If a forced aligner exists in the catalog for this language code. */
    public static boolean hasAlignmentPack(@Nullable String languageCode) {
        return TranscribeModelPack.hasAlignmentPack(languageCode);
    }

    /**
     * @return The installed forced-aligner pack for the language reported by ASR, or null when
     *         word-level alignment is not available for that language. Alignment packs are
     *         per language, not per ASR model, so any ASR adapter can reuse them.
     */
    @Nullable
    public static TranscribeModelPack getAlignmentPack(Context context, @Nullable String language) {
        TranscribeModelPack pack = findAlignmentPack(language);
        return pack != null && isPackInstalled(context, pack) ? pack : null;
    }

    /** @return If word-level alignment is ready for the given ASR language. */
    public static boolean isWordAlignmentReady(Context context, @Nullable String language) {
        return SharedOnnxRuntime.isRuntimeInstalled(context)
                && getAlignmentPack(context, language) != null;
    }

    /** @return If the ONNX runtime and all packs required by the offline lyrics preset are ready. */
    public static boolean isPipelineReady(Context context) {
        return SharedOnnxRuntime.isRuntimeInstalled(context) && getMissingPacks(context).isEmpty();
    }

    /** @return Shared components and the selected ASR that still need installation or a runtime update. */
    public static List<TranscribeModelPack> getMissingPacks(Context context) {
        List<TranscribeModelPack> missing = new ArrayList<>();
        for (TranscribeModelPack pack : TranscribePresets.getRequiredPacks()) {
            if (!isPackInstalled(context, pack)
                    || (pack.getKind() == TranscribeModelPack.Kind.ASR
                        && !isAsrPackSupported(context, pack))
                    || (pack.getKind() == TranscribeModelPack.Kind.SEPARATION
                        && !isSeparationPackSupported(context, pack))) {
                missing.add(pack);
            }
        }
        return missing;
    }

    public static boolean isDownloading() {
        return downloading;
    }

    @Nullable
    public static TranscribeModelPack getDownloadingPack() {
        return downloadingPack;
    }

    public static int getDownloadPercent() {
        return downloadPercent;
    }

    public static boolean isDownloadVerifying() {
        return downloadVerifying;
    }

    public static boolean isDownloadExtracting() {
        return downloadExtracting;
    }

    /**
     * @param automatic If the download pauses when the phone leaves an unmetered network.
     * @param listener  Called on the main thread, also after the settings screen is closed.
     */
    public static void startDownload(Context context, TranscribeModelPack pack, boolean automatic,
                                     DownloadListener listener) {
        if (downloading) {
            return;
        }
        Context appContext = context.getApplicationContext();
        downloadListener = listener;
        downloading = true;
        downloadingPack = pack;
        cancelRequested = false;
        downloadPercent = 0;
        downloadVerifying = false;
        downloadExtracting = false;
        downloadAutomatic = automatic;
        downloadPaused = false;
        DOWNLOAD_EXECUTOR.execute(() -> runDownload(appContext, pack));
    }

    public static void cancelDownload() {
        if (downloading) {
            cancelRequested = true;
        }
    }

    /** Deletes a pack and any partial download of it, waiting for an in-flight install to stop. */
    public static void deletePack(Context context, TranscribeModelPack pack) {
        Context appContext = context.getApplicationContext();
        if (downloadingPack == pack) {
            cancelRequested = true;
            // Runs after extraction so it cannot recreate the directory.
            DOWNLOAD_EXECUTOR.execute(() -> deletePackFiles(appContext, pack));
            return;
        }
        deletePackFiles(appContext, pack);
    }

    private static void deletePackFiles(Context context, TranscribeModelPack pack) {
        TranscribeDownloadUtils.deleteRecursively(getInstallDirectory(context, pack));
        TranscribeDownloadUtils.deleteFile(getPartialFile(context, pack));
        if (pack.isUpstreamPack()) {
            TranscribeDownloadUtils.deleteFile(getDictionaryPartialFile(context, pack));
        }
    }

    /** Deletes all downloaded packs and partial downloads. */
    public static void deleteAllModels(Context context) {
        cancelDownload();
        TranscribeDownloadUtils.deleteRecursively(
                new File(context.getNoBackupFilesDir(), MODELS_DIRECTORY));
    }

    private static void runDownload(Context context, TranscribeModelPack pack) {
        File installDirectory = getInstallDirectory(context, pack);
        File partial = getPartialFile(context, pack);
        String failure;
        try {
            File downloadsDirectory = partial.getParentFile();
            if (downloadsDirectory != null && !downloadsDirectory.isDirectory()
                    && !downloadsDirectory.mkdirs()) {
                throw new IOException("Could not create " + downloadsDirectory);
            }
            if (!installDirectory.isDirectory() && !installDirectory.mkdirs()) {
                throw new IOException("Could not create " + installDirectory);
            }
            long totalSize = pack.getTotalDownloadSizeBytes();
            long downloaded = isPackInstalled(context, pack) ? totalSize : partial.length();
            if (downloaded > pack.getSizeBytes()) {
                TranscribeDownloadUtils.deleteFile(partial);
                downloaded = 0;
            }
            long remaining = totalSize - downloaded;
            long needed = remaining + pack.getInstalledSizeBytes()
                    + TranscribeDownloadUtils.FREE_SPACE_RESERVE_BYTES;
            if (!TranscribeDownloadUtils.hasEnoughStorage(context, downloadsDirectory, needed)) {
                finishDownload(String.format(java.util.Locale.getDefault(),
                        str("morphe_settings_assistant_model_no_space"),
                        SharedOnnxRuntime.formatSize(context, needed)));
                return;
            }

            if (pack.isUpstreamPack()) {
                if (!runUpstreamDownload(context, pack, installDirectory)) {
                    finishDownload(cancelRequested || downloadPaused
                            ? null
                            : str("morphe_settings_assistant_model_download_failed"));
                    return;
                }
                Logger.printInfo(() -> "Installed transcription model " + pack.getId());
                finishDownload("");
                return;
            }

            if (pack.isMultiFile()) {
                if (!runMultiFileDownload(context, pack, installDirectory)) {
                    finishDownload(cancelRequested || downloadPaused
                            ? null
                            : str("morphe_settings_assistant_model_download_failed"));
                    return;
                }
                Logger.printInfo(() -> "Installed transcription model " + pack.getId());
                finishDownload("");
                return;
            }

            if (!isPackInstalled(context, pack)) {
                if (downloaded != pack.getSizeBytes()
                        && !downloadRemaining(context, pack.getUrl(), pack.getArchiveFileName(),
                            partial, downloaded, pack.getSizeBytes(), 0, pack.getSizeBytes())) {
                    finishDownload(cancelRequested || downloadPaused
                            ? null
                            : str("morphe_settings_assistant_model_download_failed"));
                    return;
                }
                if (cancelRequested) {
                    TranscribeDownloadUtils.deleteFile(partial);
                    finishDownload(null);
                    return;
                }
                downloadVerifying = true;
                postDownloadEvent(DownloadListener::onVerifying);
                String sha256 = TranscribeDownloadUtils.sha256(partial);
                if (cancelRequested) {
                    downloadVerifying = false;
                    TranscribeDownloadUtils.deleteFile(partial);
                    finishDownload(null);
                    return;
                }
                if (!pack.getSha256().equalsIgnoreCase(sha256)) {
                    Logger.printException(() -> pack.getArchiveFileName()
                            + " does not match its checksum: " + sha256);
                    TranscribeDownloadUtils.deleteFile(partial);
                    finishDownload(str("morphe_settings_assistant_model_download_failed"));
                    return;
                }
                downloadVerifying = false;
                downloadExtracting = true;
                postDownloadEvent(DownloadListener::onExtracting);
                installPack(partial, pack, installDirectory, () -> cancelRequested);
                if (cancelRequested) {
                    TranscribeDownloadUtils.deleteRecursively(installDirectory);
                    TranscribeDownloadUtils.deleteFile(partial);
                    finishDownload(null);
                    return;
                }
                TranscribeDownloadUtils.deleteFile(partial);
                downloadExtracting = false;
            }

            Logger.printInfo(() -> "Installed transcription model " + pack.getId());
            finishDownload("");
            return;
        } catch (IOException ex) {
            Logger.printInfo(() -> "Model download failed for " + pack.getId(), ex);
            failure = cancelRequested ? null
                    : str("morphe_settings_assistant_model_download_failed");
        } catch (Exception ex) {
            Logger.printException(() -> "runDownload failure for " + pack.getId(), ex);
            failure = cancelRequested ? null
                    : str("morphe_settings_assistant_model_download_failed");
        }
        finishDownload(failure);
    }

    /**
     * Downloads and installs an upstream aligner: the acoustic zip and its pronunciation
     * dictionary are fetched and verified separately (progress spans both), then assembled
     * into the installed layout with a generated lexicon.
     */
    private static boolean runUpstreamDownload(Context context, TranscribeModelPack pack,
                                               File installDirectory) throws IOException {
        if (isPackInstalled(context, pack)) {
            return true;
        }
        File acousticPartial = getPartialFile(context, pack);
        File dictionaryPartial = getDictionaryPartialFile(context, pack);
        long totalSize = pack.getTotalDownloadSizeBytes();
        if (!downloadAndVerify(context, pack.getUrl(), pack.getArchiveFileName(), acousticPartial,
                pack.getSizeBytes(), pack.getSha256(), 0, totalSize)) {
            return false;
        }
        if (!downloadAndVerify(context, pack.getDictionaryUrl(), dictionaryFileName(pack),
                dictionaryPartial, pack.getDictionarySizeBytes(), pack.getDictionarySha256(),
                pack.getSizeBytes(), totalSize)) {
            return false;
        }
        downloadExtracting = true;
        postDownloadEvent(DownloadListener::onExtracting);
        try {
            installUpstreamPack(acousticPartial, dictionaryPartial, pack, installDirectory,
                    () -> cancelRequested);
        } finally {
            downloadExtracting = false;
        }
        if (cancelRequested) {
            TranscribeDownloadUtils.deleteRecursively(installDirectory);
            TranscribeDownloadUtils.deleteFile(acousticPartial);
            TranscribeDownloadUtils.deleteFile(dictionaryPartial);
            return false;
        }
        TranscribeDownloadUtils.deleteFile(acousticPartial);
        TranscribeDownloadUtils.deleteFile(dictionaryPartial);
        return true;
    }

    /**
     * Downloads and installs a multi-file pack: each loose file is fetched and verified
     * separately (progress spans all of them) and renamed into place, so an interrupted run
     * resumes per file instead of starting over.
     */
    private static boolean runMultiFileDownload(Context context, TranscribeModelPack pack,
                                                File installDirectory) throws IOException {
        if (isPackInstalled(context, pack)) {
            return true;
        }
        long totalSize = pack.getTotalDownloadSizeBytes();
        long completedBytes = 0;
        for (TranscribeModelPack.FileEntry entry : pack.getFileEntries()) {
            File target = new File(installDirectory, entry.getFileName());
            if (target.isFile() && target.length() == entry.getSizeBytes()) {
                completedBytes += entry.getSizeBytes();
                continue;
            }
            File partial = new File(target.getPath() + AtomicFiles.PARTIAL_SUFFIX);
            if (!downloadAndVerify(context, entry.getUrl(), entry.getFileName(), partial,
                    entry.getSizeBytes(), entry.getSha256(), completedBytes, totalSize)) {
                return false;
            }
            if (cancelRequested) {
                TranscribeDownloadUtils.deleteFile(partial);
                return false;
            }
            if (target.exists()) {
                TranscribeDownloadUtils.deleteFile(target);
            }
            if (!partial.renameTo(target)) {
                throw new IOException("Could not rename " + partial);
            }
            completedBytes += entry.getSizeBytes();
        }
        return true;
    }

    /** Downloads one file to {@code partial} (resuming when possible) and checks its SHA-256. */
    private static boolean downloadAndVerify(Context context, String url, String fileName,
                                             File partial, long expectedSize,
                                             String expectedSha256, long percentBase,
                                             long percentTotal) throws IOException {
        long downloaded = partial.length();
        if (downloaded > expectedSize) {
            TranscribeDownloadUtils.deleteFile(partial);
            downloaded = 0;
        }
        if (downloaded != expectedSize
                && !downloadRemaining(context, url, fileName, partial, downloaded,
                    expectedSize, percentBase, percentTotal)) {
            return false;
        }
        if (cancelRequested) {
            TranscribeDownloadUtils.deleteFile(partial);
            return false;
        }
        downloadVerifying = true;
        postDownloadEvent(DownloadListener::onVerifying);
        String sha256 = TranscribeDownloadUtils.sha256(partial);
        downloadVerifying = false;
        if (cancelRequested) {
            TranscribeDownloadUtils.deleteFile(partial);
            return false;
        }
        if (!expectedSha256.equalsIgnoreCase(sha256)) {
            Logger.printException(() -> fileName + " does not match its checksum: " + sha256);
            TranscribeDownloadUtils.deleteFile(partial);
            return false;
        }
        return true;
    }

    /**
     * Assembles an upstream aligner install from its acoustic zip and dictionary: copies the
     * declared model files out of the zip's model directory and generates lexicon.txt.
     */
    static void installUpstreamPack(File acousticZip, File dictionary, TranscribeModelPack pack,
                                    File installDirectory, BooleanSupplier isCancelled)
            throws IOException {
        try (ZipFile zip = new ZipFile(acousticZip)) {
            String prefix = null;
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                String name = normalizeArchivePath(entries.nextElement().getName());
                if (name.equals("meta.json") || name.endsWith("/meta.json")) {
                    prefix = name.substring(0, name.length() - "meta.json".length());
                    break;
                }
            }
            if (prefix == null) {
                throw new IOException(acousticZip.getName() + " has no meta.json entry");
            }
            for (String relativePath : pack.getRequiredFiles()) {
                if (relativePath.equals("lexicon.txt")) {
                    continue;
                }
                if (isCancelled.getAsBoolean()) {
                    throw new IOException("Extraction cancelled");
                }
                ZipEntry entry = zip.getEntry(prefix + relativePath);
                if (entry == null) {
                    throw new IOException(acousticZip.getName()
                            + " is missing entries: " + relativePath);
                }
                File output = new File(installDirectory, relativePath);
                File parent = output.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                    throw new IOException("Could not create " + parent);
                }
                File partial = new File(output.getPath() + AtomicFiles.PARTIAL_SUFFIX);
                try (InputStream in = zip.getInputStream(entry);
                     OutputStream out = new FileOutputStream(partial)) {
                    TranscribeDownloadUtils.copy(in, out, isCancelled);
                }
                if (!partial.renameTo(output)) {
                    throw new IOException("Could not rename " + partial);
                }
            }
        }
        generateLexicon(dictionary, new File(installDirectory, "lexicon.txt"), isCancelled);
    }

    /**
     * Writes a sherpa lexicon ("word phone phone…") from an MFA pronunciation dictionary
     * ("word prob prob prob prob phone…"): comment lines are skipped, word keys are
     * lowercased to match the aligner's normalized input, and the leading numeric
     * probability columns are dropped.
     */
    static void generateLexicon(File dictionary, File output, BooleanSupplier isCancelled)
            throws IOException {
        File partial = new File(output.getPath() + AtomicFiles.PARTIAL_SUFFIX);
        try (BufferedReader in = Files.newBufferedReader(dictionary.toPath(),
                 StandardCharsets.UTF_8);
             BufferedWriter out = new BufferedWriter(
                     Files.newBufferedWriter(partial.toPath(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = in.readLine()) != null) {
                if (isCancelled.getAsBoolean()) {
                    throw new IOException("Extraction cancelled");
                }
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith(";;;")) {
                    continue;
                }
                String[] tokens = trimmed.split("\\s+");
                int index = 1;
                while (index < tokens.length && isNumericToken(tokens[index])) {
                    index++;
                }
                if (index >= tokens.length) {
                    continue;
                }
                out.write(tokens[0].toLowerCase(Locale.ROOT));
                for (int i = index; i < tokens.length; i++) {
                    out.write(' ');
                    out.write(tokens[i]);
                }
                out.newLine();
            }
        } catch (IOException ex) {
            TranscribeDownloadUtils.deleteFile(partial);
            throw ex;
        }
        if (!partial.renameTo(output)) {
            throw new IOException("Could not rename " + partial);
        }
    }

    private static boolean isNumericToken(String token) {
        try {
            Double.parseDouble(token);
            return true;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private static boolean downloadRemaining(Context context, String url, String fileName,
                                             File partial, long downloaded, long expectedSize,
                                             long percentBase, long percentTotal)
            throws IOException {
        HttpURLConnection connection = Requester.openConnection(url);
        try {
            connection.setConnectTimeout(TranscribeDownloadUtils.CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(TranscribeDownloadUtils.READ_TIMEOUT_MS);
            if (downloaded > 0) {
                connection.setRequestProperty("Range", "bytes=" + downloaded + "-");
            }
            int code = connection.getResponseCode();
            boolean append;
            if (code == HttpURLConnection.HTTP_PARTIAL && downloaded > 0) {
                append = true;
            } else if (code == HttpURLConnection.HTTP_OK) {
                append = false;
                downloaded = 0;
            } else {
                throw new IOException(fileName + " download response code: " + code);
            }

            try (InputStream in = connection.getInputStream();
                 OutputStream out = new FileOutputStream(partial, append)) {
                byte[] buffer = new byte[TranscribeDownloadUtils.DOWNLOAD_BUFFER_BYTES];
                long nextNetworkCheck = downloaded
                        + TranscribeDownloadUtils.NETWORK_CHECK_INTERVAL_BYTES;
                int read;
                while ((read = in.read(buffer)) != -1) {
                    if (cancelRequested) {
                        return false;
                    }
                    if (downloadAutomatic && downloaded >= nextNetworkCheck) {
                        nextNetworkCheck = downloaded
                                + TranscribeDownloadUtils.NETWORK_CHECK_INTERVAL_BYTES;
                        if (TranscribeDownloadUtils.isUnmeteredNetworkUnavailable(context)) {
                            Logger.printInfo(() -> "Network is metered, pausing the download");
                            downloadPaused = true;
                            out.write(buffer, 0, read);
                            return false;
                        }
                    }
                    out.write(buffer, 0, read);
                    downloaded += read;
                    if (downloaded > expectedSize) {
                        throw new IOException(fileName + " is larger than expected");
                    }
                    int percent = percentTotal > 0
                            ? (int) ((percentBase + downloaded) * 100 / percentTotal) : 0;
                    if (percent != downloadPercent) {
                        downloadPercent = percent;
                        postDownloadEvent(listener -> listener.onProgress(percent));
                    }
                }
            }
            if (downloaded != expectedSize) {
                throw new IOException(fileName + " download ended early at " + downloaded);
            }
            return true;
        } finally {
            connection.disconnect();
        }
    }

    /** Installs either a single ONNX file or the required entries of a tar.bz2 archive. */
    static void installPack(File archive, TranscribeModelPack pack, File installDirectory)
            throws IOException {
        installPack(archive, pack, installDirectory, () -> false);
    }

    static void installPack(File archive, TranscribeModelPack pack, File installDirectory,
                            BooleanSupplier isCancelled) throws IOException {
        if (!pack.isArchive()) {
            if (pack.getRequiredFiles().size() != 1) {
                throw new IOException("Single-file pack must declare exactly one file: " + pack.getId());
            }
            if (isCancelled.getAsBoolean()) {
                throw new IOException("Extraction cancelled");
            }
            File partial = new File(installDirectory,
                    pack.getRequiredFiles().get(0) + AtomicFiles.PARTIAL_SUFFIX);
            try (InputStream in = new FileInputStream(archive);
                 OutputStream out = new FileOutputStream(partial)) {
                TranscribeDownloadUtils.copy(in, out, isCancelled);
            }
            if (!partial.renameTo(new File(installDirectory, pack.getRequiredFiles().get(0)))) {
                throw new IOException("Could not rename " + partial);
            }
            return;
        }
        extractRequiredFiles(archive, pack, installDirectory, isCancelled);
    }

    /** Extracts only the declared files from a tar.bz2 archive, renaming each atomically. */
    static void extractRequiredFiles(File archive, TranscribeModelPack pack, File installDirectory)
            throws IOException {
        extractRequiredFiles(archive, pack, installDirectory, () -> false);
    }

    static void extractRequiredFiles(File archive, TranscribeModelPack pack, File installDirectory,
                                     BooleanSupplier isCancelled) throws IOException {
        Map<String, String> wanted = new HashMap<>();
        for (String relativePath : pack.getRequiredFiles()) {
            wanted.put(normalizeArchivePath(pack.getArchiveRoot() + relativePath), relativePath);
        }
        try (InputStream fileIn = new BufferedInputStream(new FileInputStream(archive));
             BZip2CompressorInputStream bz2 = new BZip2CompressorInputStream(fileIn, true);
             TarArchiveInputStream tar = new TarArchiveInputStream(bz2)) {
            TarArchiveEntry entry;
            while ((entry = tar.getNextTarEntry()) != null) {
                if (isCancelled.getAsBoolean()) {
                    throw new IOException("Extraction cancelled");
                }
                if (entry.isDirectory()) {
                    continue;
                }
                String relativePath = wanted.remove(normalizeArchivePath(entry.getName()));
                if (relativePath == null) {
                    continue;
                }
                File output = new File(installDirectory, relativePath);
                File parent = output.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                    throw new IOException("Could not create " + parent);
                }
                File partial = new File(output.getPath() + AtomicFiles.PARTIAL_SUFFIX);
                try (OutputStream out = new FileOutputStream(partial)) {
                    TranscribeDownloadUtils.copy(tar, out, isCancelled);
                }
                if (!partial.renameTo(output)) {
                    throw new IOException("Could not rename " + partial);
                }
            }
        }
        if (!wanted.isEmpty()) {
            throw new IOException(archive.getName() + " is missing entries: " + wanted.values());
        }
    }

    private static String normalizeArchivePath(String path) {
        String normalized = path.replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        while (normalized.contains("//")) {
            normalized = normalized.replace("//", "/");
        }
        return normalized;
    }

    private static void finishDownload(@Nullable String failure) {
        Utils.runOnMainThread(() -> {
            boolean paused = downloadPaused;
            downloading = false;
            downloadingPack = null;
            downloadPercent = -1;
            downloadVerifying = false;
            downloadExtracting = false;
            downloadAutomatic = false;
            downloadPaused = false;
            DownloadListener listener = downloadListener;
            downloadListener = null;
            if (listener == null) {
                return;
            }
            if (failure != null && failure.isEmpty()) {
                listener.onCompleted();
            } else if (paused) {
                listener.onPaused();
            } else {
                listener.onFailed(failure);
            }
        });
    }

    private static void postDownloadEvent(Consumer<DownloadListener> event) {
        Utils.runOnMainThread(() -> {
            DownloadListener listener = downloadListener;
            if (listener != null) {
                event.accept(listener);
            }
        });
    }
}
