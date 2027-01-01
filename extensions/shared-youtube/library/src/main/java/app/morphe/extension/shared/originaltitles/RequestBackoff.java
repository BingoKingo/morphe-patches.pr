/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to Morphe contributions.
 */

package app.morphe.extension.shared.originaltitles;

import androidx.annotation.Nullable;

import java.net.HttpURLConnection;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.requests.Requester;

/** Pauses original text requests after temporary server errors, honoring Retry-After. */
public final class RequestBackoff {

    private static final long PAUSE_MILLISECONDS = 30_000;
    private static final long MAX_PAUSE_MILLISECONDS = 10 * 60_000L;

    private static volatile long pausedUntil = 0;

    private RequestBackoff() {
    }

    public static boolean isPaused() {
        return System.currentTimeMillis() < pausedUntil;
    }

    public static long pauseRemainingMilliseconds() {
        return Math.max(0, pausedUntil - System.currentTimeMillis());
    }

    public static boolean isTemporaryError(int responseCode) {
        return responseCode == Requester.HTTP_STATUS_CODE_TOO_MANY_REQUESTS
                || (responseCode >= 500 && responseCode < 600);
    }

    public static void onTemporaryError(HttpURLConnection connection, int responseCode) {
        final long now = System.currentTimeMillis();
        if (now < pausedUntil) return;

        long pause = PAUSE_MILLISECONDS;
        String retryAfter = connection.getHeaderField("Retry-After");
        if (retryAfter != null) {
            try {
                pause = Math.min(Long.parseLong(retryAfter.trim()) * 1000, MAX_PAUSE_MILLISECONDS);
            } catch (NumberFormatException ex) {
                Logger.printDebug(() -> "Invalid Retry-After: " + retryAfter);
            }
        }
        final long finalPause = Math.max(PAUSE_MILLISECONDS, Math.min(pause, MAX_PAUSE_MILLISECONDS));
        pausedUntil = now + finalPause;
        Logger.printInfo(() -> "Pausing original text requests for " + finalPause + " ms, code: " + responseCode);
    }

    public static void pause(long milliseconds) {
        final long now = System.currentTimeMillis();
        if (now < pausedUntil) return;
        pausedUntil = now + Math.min(milliseconds, MAX_PAUSE_MILLISECONDS);
    }

    public static void clear() {
        pausedUntil = 0;
    }
}
