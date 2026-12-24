/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import android.annotation.SuppressLint;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.storage.StorageManager;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.utils.Folders;
import app.morphe.extension.shared.utils.HashUtils;
import app.morphe.extension.shared.utils.StreamUtils;

/** Checksum, storage and network helpers for runtime and model downloads. */
final class TranscribeDownloadUtils {

    static final int CONNECT_TIMEOUT_MS = 15_000;
    static final int READ_TIMEOUT_MS = 30_000;
    static final int DOWNLOAD_BUFFER_BYTES = 256 * 1024;
    static final long NETWORK_CHECK_INTERVAL_BYTES = 4L * 1024 * 1024;
    static final long FREE_SPACE_RESERVE_BYTES = 100L * 1024 * 1024;

    private TranscribeDownloadUtils() {
    }

    static String sha256(File file) throws IOException {
        MessageDigest digest = HashUtils.getDigest(HashUtils.SHA_256);
        try (InputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[DOWNLOAD_BUFFER_BYTES];
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return HashUtils.toHex(digest.digest());
    }

    static void copy(InputStream in, OutputStream out) throws IOException {
        StreamUtils.copy(in, out);
    }

    /** Checks cancellation between chunks. */
    static void copy(InputStream in, OutputStream out, BooleanSupplier isCancelled)
            throws IOException {
        byte[] buffer = new byte[DOWNLOAD_BUFFER_BYTES];
        int read;
        while ((read = in.read(buffer)) != -1) {
            if (isCancelled.getAsBoolean()) {
                throw new IOException("Extraction cancelled");
            }
            out.write(buffer, 0, read);
        }
    }

    static boolean hasEnoughStorage(Context context, File directory, long needed) {
        StorageManager storageManager = context.getSystemService(StorageManager.class);
        if (storageManager != null) {
            try {
                UUID storageUuid = storageManager.getUuidForPath(directory);
                if (storageManager.getAllocatableBytes(storageUuid) < needed) {
                    return false;
                }
                if (directory.getUsableSpace() < needed) {
                    storageManager.allocateBytes(storageUuid, needed);
                }
                return true;
            } catch (IOException ex) {
                Logger.printDebug(() -> "Could not allocate storage via StorageManager", ex);
            }
        }
        return directory.getUsableSpace() >= needed;
    }

    @SuppressLint("MissingPermission")
    static boolean isUnmeteredNetworkUnavailable(Context context) {
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        if (manager == null) {
            return true;
        }
        try {
            Network network = manager.getActiveNetwork();
            NetworkCapabilities capabilities = network != null
                    ? manager.getNetworkCapabilities(network)
                    : null;
            if (capabilities == null
                    || !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                return true;
            }
            boolean metered = !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                    && (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !capabilities.hasCapability(
                            NetworkCapabilities.NET_CAPABILITY_TEMPORARILY_NOT_METERED));
            boolean roaming = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                    && !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING);
            return metered || roaming;
        } catch (SecurityException ex) {
            Logger.printException(() -> "isUnmeteredNetworkUnavailable failure", ex);
            return true;
        }
    }

    static void deleteRecursively(File file) {
        if (!file.exists()) {
            return;
        }
        if (file.isDirectory()) {
            Folders.list(file).forEach(TranscribeDownloadUtils::deleteRecursively);
        }
        deleteFile(file);
    }

    static void deleteFile(File file) {
        if (file.exists() && !file.delete()) {
            Logger.printException(() -> "Could not delete " + file);
        }
    }
}
