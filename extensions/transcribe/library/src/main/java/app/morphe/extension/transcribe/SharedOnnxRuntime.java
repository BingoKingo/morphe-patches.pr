/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import static app.morphe.extension.shared.StringRef.str;
import static app.morphe.extension.shared.settings.Setting.ImportExport;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Build;
import android.text.format.Formatter;

import androidx.annotation.Nullable;

import com.k2fsa.sherpa.onnx.LibraryLoader;
import com.sun.jna.Native;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.requests.Requester;
import app.morphe.extension.shared.settings.StringSetting;
import app.morphe.extension.shared.utils.AtomicFiles;
import app.morphe.extension.shared.utils.DaemonThreads;
import app.morphe.extension.shared.utils.Folders;

/** On-demand sherpa-onnx/JNA runtime: verified, extracted read-only, never packaged in the APK. */
public final class SharedOnnxRuntime {

    private static final String SHERPA_VERSION = "2.0.4";
    /**
     * Hugging Face commit of csukuangfj2/sherpa-onnx-libs whose android/aar AAR was built from
     * sherpa-onnx master after v2.0.4. It contains the Cohere Transcribe 2 changes (upstream
     * #4481, #4493, #4535) and TinyASR support (#4641) that no stable sherpa release includes yet.
     * The AAR keeps the upstream 2.0.4 file name, so the revision, not the version, identifies
     * the installed runtime. Move this pin and the Java bindings in libs.versions.toml to the
     * next stable sherpa tag.
     */
    private static final String SHERPA_REVISION =
            "ac26c2e670ebbc4955f0ae0e297bb4de947a0fe8";
    private static final String JNA_VERSION = "5.17.0";
    /** Install identity: changes with the pinned revision so stale libraries are never reused. */
    private static final String RUNTIME_ID =
            SHERPA_VERSION + "+hf." + SHERPA_REVISION.substring(0, 7);
    private static final String INSTALL_ID = "sherpa-onnx/" + RUNTIME_ID + "/jna/" + JNA_VERSION;

    /** Libraries loaded directly with {@link System#load}, in dependency order. */
    private static final List<String> DIRECT_LIBRARIES = Arrays.asList(
            "libonnxruntime.so",
            "libsherpa-onnx-jni.so",
            "libsherpa-onnx-c-api.so");
    /** Loaded by JNA through {@code jna.boot.library.path} on the first C API call. */
    private static final String JNA_DISPATCH_LIBRARY = "libjnidispatch.so";

    private static final Asset SHERPA_AAR = new Asset(
            "https://huggingface.co/csukuangfj2/sherpa-onnx-libs/resolve/" + SHERPA_REVISION
                    + "/android/aar/sherpa-onnx-" + SHERPA_VERSION + ".aar",
            "sherpa-onnx-" + SHERPA_VERSION + ".aar",
            68_201_489L,
            "89ec580ccf0e8efb3157be4582814f280f31a2b6df5c933fca163f2a9ab90819",
            DIRECT_LIBRARIES);
    private static final Asset JNA_AAR = new Asset(
            "https://repo1.maven.org/maven2/net/java/dev/jna/jna/" + JNA_VERSION
                    + "/jna-" + JNA_VERSION + ".aar",
            "jna-" + JNA_VERSION + ".aar",
            522_249L,
            "4dbeffffa665d97ad5aa7eee297531d3c841a86716ab7f774fd6956422b3cf38",
            Arrays.asList(JNA_DISPATCH_LIBRARY));

    private static final List<Asset> ASSETS = Arrays.asList(SHERPA_AAR, JNA_AAR);

    private static final String RUNTIME_DIRECTORY = "shared_onnx_runtime";

    private static final StringSetting INSTALLED_RUNTIME =
            new StringSetting("morphe_shared_onnx_runtime", "", false, ImportExport.EXCLUDE);

    private static final ExecutorService DOWNLOAD_EXECUTOR =
            DaemonThreads.newSingleThreadExecutor("shared-onnx-download");

    private static volatile boolean downloading;
    private static volatile boolean cancelRequested;
    private static volatile int downloadPercent = -1;
    private static volatile boolean downloadVerifying;
    private static volatile boolean downloadAutomatic;
    private static volatile boolean downloadPaused;
    @Nullable
    private static DownloadListener downloadListener;

    private static volatile boolean loaded;
    @Nullable
    private static volatile SherpaOnnxCApi cApi;

    private SharedOnnxRuntime() {
    }

    private static final class Asset {
        final String url;
        final String fileName;
        final long sizeBytes;
        final String sha256;
        final List<String> libraries;

        Asset(String url, String fileName, long sizeBytes, String sha256, List<String> libraries) {
            this.url = url;
            this.fileName = fileName;
            this.sizeBytes = sizeBytes;
            this.sha256 = sha256;
            this.libraries = libraries;
        }
    }

    public interface DownloadListener {
        void onProgress(int percent);

        void onVerifying();

        void onCompleted();

        /** @param message Error text to show, or null if the user canceled. */
        void onFailed(@Nullable String message);

        /** An automatic download stopped because the phone left its unmetered network. */
        void onPaused();
    }

    /** @return The ABI whose native libraries this phone can load, or null if unsupported. */
    @Nullable
    public static String getSupportedAbi() {
        String[] abis = Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP
                ? Build.SUPPORTED_ABIS : new String[]{Build.CPU_ABI};
        for (String abi : abis) {
            if (abi.equals("arm64-v8a") || abi.equals("armeabi-v7a")
                    || abi.equals("x86_64") || abi.equals("x86")) {
                return abi;
            }
        }
        return null;
    }

    /** @return If the runtime for this phone's ABI is downloaded and checked. */
    public static boolean isRuntimeInstalled(Context context) {
        if (!INSTALL_ID.equals(INSTALLED_RUNTIME.get())) {
            return false;
        }
        String abi = getSupportedAbi();
        if (abi == null) {
            return false;
        }
        File directory = getRuntimeDirectory(context, abi);
        for (Asset asset : ASSETS) {
            for (String library : asset.libraries) {
                if (!new File(directory, library).isFile()) {
                    Logger.printInfo(() -> "Downloaded library is missing: " + library);
                    INSTALLED_RUNTIME.save("");
                    return false;
                }
            }
        }
        return true;
    }

    public static boolean isDownloading() {
        return downloading;
    }

    public static int getDownloadPercent() {
        return downloadPercent;
    }

    public static boolean isDownloadVerifying() {
        return downloadVerifying;
    }

    /** @return Bytes downloaded by all runtime archives. */
    public static long getDownloadSizeBytes() {
        long total = 0;
        for (Asset asset : ASSETS) {
            total += asset.sizeBytes;
        }
        return total;
    }

    public static String formatSize(Context context, long bytes) {
        return Formatter.formatShortFileSize(context, bytes);
    }

    /**
     * @param automatic If the download stops when the phone leaves its unmetered network.
     * @param listener  Called on the main thread, also after the settings are closed.
     */
    public static void startDownload(Context context, boolean automatic, DownloadListener listener) {
        if (downloading) {
            return;
        }
        String abi = getSupportedAbi();
        if (abi == null) {
            return;
        }
        Context appContext = context.getApplicationContext();
        downloadListener = listener;
        downloading = true;
        cancelRequested = false;
        downloadPercent = 0;
        downloadVerifying = false;
        downloadAutomatic = automatic;
        downloadPaused = false;
        DOWNLOAD_EXECUTOR.execute(() -> runDownload(appContext, abi));
    }

    public static void cancelDownload() {
        if (downloading) {
            cancelRequested = true;
        }
    }

    @SuppressLint("UnsafeDynamicallyLoadedCode")
    public static synchronized boolean loadRuntime(Context context) {
        if (loaded) {
            return true;
        }
        String abi = getSupportedAbi();
        if (abi == null || !isRuntimeInstalled(context)) {
            return false;
        }
        File directory = getRuntimeDirectory(context, abi);
        try {
            // Prevent sherpa-onnx-jni's static initializer from calling System.loadLibrary.
            LibraryLoader.setAutoLoadEnabled(false);
            for (String library : DIRECT_LIBRARIES) {
                System.load(new File(directory, library).getPath());
            }
            // JNA loads libjnidispatch.so from here instead of extracting a bundled copy.
            System.setProperty("jna.boot.library.path", directory.getAbsolutePath());
            cApi = Native.load(new File(directory, "libsherpa-onnx-c-api.so").getPath(),
                    SherpaOnnxCApi.class);
            loaded = true;
            return true;
        } catch (LinkageError | SecurityException ex) {
            Logger.printException(() -> "Could not load sherpa-onnx native library", ex);
            return false;
        }
    }

    /** @return The C API of the loaded runtime, or null if the runtime is not loaded. */
    @Nullable
    public static synchronized SherpaOnnxCApi getCApi() {
        return cApi;
    }

    /**
     * The pinned post-v2.0.4 runtime (see {@link #SHERPA_REVISION}) includes Cohere Transcribe 2
     * support: v2 model detection, language auto detection, transcript_mode and the v2 feature
     * extraction fix. {@link #isRuntimeInstalled(Context)} gates this on the exact pinned build,
     * so an older downloaded runtime is re-downloaded before this is used.
     */
    public static boolean supportsCohereTranscribeV2() {
        return true;
    }

    /** Deletes the downloaded runtime. Libraries already loaded stay loaded until app restart. */
    public static void deleteRuntime(Context context) {
        INSTALLED_RUNTIME.save("");
        loaded = false;
        cApi = null;
        Context appContext = context.getApplicationContext();
        DOWNLOAD_EXECUTOR.execute(() -> {
            File root = new File(appContext.getNoBackupFilesDir(), RUNTIME_DIRECTORY);
            Folders.list(root).forEach(TranscribeDownloadUtils::deleteRecursively);
            for (Asset asset : ASSETS) {
                TranscribeDownloadUtils.deleteFile(new File(appContext.getNoBackupFilesDir(),
                        asset.fileName + AtomicFiles.PARTIAL_SUFFIX));
            }
        });
    }

    /** Versioned per-ABI path so a runtime upgrade never reuses old libraries by filename. */
    private static File getRuntimeDirectory(Context context, String abi) {
        File versioned = new File(new File(context.getNoBackupFilesDir(), RUNTIME_DIRECTORY),
                RUNTIME_ID + "-" + JNA_VERSION);
        return new File(versioned, abi);
    }

    private static void runDownload(Context context, String abi) {
        File directory = getRuntimeDirectory(context, abi);
        String failure;
        try {
            // Remove runtimes from older pinned versions once the new one is being installed.
            File root = new File(context.getNoBackupFilesDir(), RUNTIME_DIRECTORY);
            File versionDirectory = directory.getParentFile();
            for (File child : Folders.list(root)) {
                if (versionDirectory != null && !child.equals(versionDirectory)) {
                    TranscribeDownloadUtils.deleteRecursively(child);
                }
            }
            if (!directory.isDirectory() && !directory.mkdirs()) {
                throw new IOException("Could not create " + directory);
            }
            long completedBytes = 0;
            for (Asset asset : ASSETS) {
                if (cancelRequested) {
                    finishDownload(null);
                    return;
                }
                File partial = new File(context.getNoBackupFilesDir(),
                        asset.fileName + AtomicFiles.PARTIAL_SUFFIX);
                long downloaded = partial.length();
                if (downloaded > asset.sizeBytes) {
                    TranscribeDownloadUtils.deleteFile(partial);
                    downloaded = 0;
                }
                long remaining = asset.sizeBytes - downloaded;
                long needed = remaining + asset.sizeBytes
                        + TranscribeDownloadUtils.FREE_SPACE_RESERVE_BYTES;
                if (!TranscribeDownloadUtils.hasEnoughStorage(context, directory, needed)) {
                    finishDownload(String.format(Locale.getDefault(),
                            str("morphe_settings_assistant_model_no_space"),
                            formatSize(context, needed)));
                    return;
                }
                if (!downloadAsset(context, asset, directory, partial, downloaded, completedBytes)) {
                    finishDownload(cancelRequested || downloadPaused
                            ? null
                            : str("morphe_settings_assistant_model_download_failed"));
                    return;
                }
                completedBytes += asset.sizeBytes;
            }
            Logger.printInfo(() -> "Installed shared ONNX runtime " + INSTALL_ID + " (" + abi + ")");
            Utils.runOnMainThread(() -> INSTALLED_RUNTIME.save(INSTALL_ID));
            finishDownload("");
            return;
        } catch (IOException ex) {
            Logger.printInfo(() -> "Shared ONNX runtime download failed", ex);
            failure = cancelRequested ? null
                    : str("morphe_settings_assistant_model_download_failed");
        } catch (Exception ex) {
            Logger.printException(() -> "runDownload failure", ex);
            failure = cancelRequested ? null
                    : str("morphe_settings_assistant_model_download_failed");
        }
        finishDownload(failure);
    }

    private static boolean downloadAsset(Context context, Asset asset, File directory,
                                         File partial, long downloaded, long completedBytes)
            throws IOException {
        for (String library : asset.libraries) {
            if (new File(directory, library).isFile()) {
                continue;
            }
            downloadVerifying = false;
            int basePercent = (int) ((completedBytes + downloaded) * 100 / getDownloadSizeBytes());
            downloadPercent = basePercent;
            postDownloadEvent(listener -> listener.onProgress(basePercent));
            if (downloaded == asset.sizeBytes
                    || downloadRemaining(context, asset, partial, downloaded, completedBytes)) {
                if (cancelRequested) {
                    TranscribeDownloadUtils.deleteFile(partial);
                    return false;
                }
                downloadVerifying = true;
                postDownloadEvent(DownloadListener::onVerifying);
                String sha256 = TranscribeDownloadUtils.sha256(partial);
                if (cancelRequested) {
                    downloadVerifying = false;
                    TranscribeDownloadUtils.deleteFile(partial);
                    return false;
                }
                if (!asset.sha256.equalsIgnoreCase(sha256)) {
                    Logger.printException(() -> asset.fileName + " does not match its checksum: " + sha256);
                    TranscribeDownloadUtils.deleteFile(partial);
                    return false;
                }
                downloadVerifying = false;
                for (String extracted : asset.libraries) {
                    if (cancelRequested) {
                        deleteExtractedLibraries(directory, asset.libraries);
                        TranscribeDownloadUtils.deleteFile(partial);
                        return false;
                    }
                    extractLibrary(partial, "jni/" + getSupportedAbi() + "/" + extracted,
                            new File(directory, extracted), () -> cancelRequested);
                }
                if (cancelRequested) {
                    deleteExtractedLibraries(directory, asset.libraries);
                    TranscribeDownloadUtils.deleteFile(partial);
                    return false;
                }
                TranscribeDownloadUtils.deleteFile(partial);
            } else {
                return false;
            }
        }
        return true;
    }

    private static void deleteExtractedLibraries(File directory, List<String> libraries) {
        for (String library : libraries) {
            TranscribeDownloadUtils.deleteFile(new File(directory, library));
        }
    }

    private static boolean downloadRemaining(Context context, Asset asset, File partial,
                                             long downloaded, long completedBytes)
            throws IOException {
        HttpURLConnection connection = Requester.openConnection(asset.url);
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
                throw new IOException(asset.fileName + " download response code: " + code);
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
                    if (downloaded > asset.sizeBytes) {
                        throw new IOException(asset.fileName + " is larger than expected");
                    }
                    int percent = (int) ((completedBytes + downloaded) * 100
                            / getDownloadSizeBytes());
                    if (percent != downloadPercent) {
                        downloadPercent = percent;
                        postDownloadEvent(listener -> listener.onProgress(percent));
                    }
                }
            }
            if (downloaded != asset.sizeBytes) {
                throw new IOException(asset.fileName + " download ended early at " + downloaded);
            }
            return true;
        } finally {
            connection.disconnect();
        }
    }

    private static void extractLibrary(File archive, String entryName, File output,
                                       java.util.function.BooleanSupplier isCancelled)
            throws IOException {
        File partial = new File(output.getPath() + AtomicFiles.PARTIAL_SUFFIX);
        try (ZipFile zip = new ZipFile(archive)) {
            ZipEntry entry = zip.getEntry(entryName);
            if (entry == null) {
                throw new IOException(archive.getName() + " has no " + entryName);
            }
            try (InputStream in = zip.getInputStream(entry);
                 OutputStream out = new FileOutputStream(partial)) {
                TranscribeDownloadUtils.copy(in, out, isCancelled);
            }
        }
        if (isCancelled.getAsBoolean()) {
            TranscribeDownloadUtils.deleteFile(partial);
            throw new IOException("Extraction cancelled");
        }
        // Android 17+ refuses to load native libraries from writable files.
        if (!partial.setReadOnly()) {
            throw new IOException("Could not make " + partial + " read only");
        }
        if (!partial.renameTo(output)) {
            throw new IOException("Could not rename " + partial);
        }
    }

    private static void finishDownload(@Nullable String failure) {
        Utils.runOnMainThread(() -> {
            boolean paused = downloadPaused;
            downloading = false;
            downloadPercent = -1;
            downloadVerifying = false;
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
