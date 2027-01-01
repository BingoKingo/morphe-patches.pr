/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to Morphe contributions.
 */

package app.morphe.extension.shared.originaltitles;

import android.os.Build;

import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.requests.Requester;
import app.morphe.extension.shared.requests.UrlEncoding;
import app.morphe.extension.shared.spoof.ClientType;

/** Fetches original-language title, author and description for a video. */
public final class OriginalVideoRequest {

    private static final String ANDROID_PLAYER_URL =
            "https://youtubei.googleapis.com/youtubei/v1/player?prettyPrint=false";
    private static final String WEB_PLAYER_URL =
            "https://www.youtube.com/youtubei/v1/player?prettyPrint=false";
    private static final String OEMBED_URL = "https://www.youtube.com/oembed?format=json&url=";
    private static final String WATCH_URL = "https://www.youtube.com/watch?v=";
    private static final String CLIENT_NAME = "MWEB";
    private static final String CLIENT_VERSION = "2.20250101.00.00";
    private static final String USER_AGENT = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";
    private static final int TIMEOUT_MILLISECONDS = 5000;
    private static final int CACHE_SIZE = 500;

    private static final Map<String, CompletableFuture<OriginalVideo>> cache =
            Collections.synchronizedMap(Utils.createSizeRestrictedMap(CACHE_SIZE));

    /** Supplies metadata captured from the app's own player responses, when available. */
    public interface InternalMetadataProvider {
        @Nullable OriginalVideo get(String videoId);
    }

    private static volatile InternalMetadataProvider internalMetadataProvider;

    public static void setInternalMetadataProvider(@Nullable InternalMetadataProvider provider) {
        internalMetadataProvider = provider;
    }

    @Nullable
    private static OriginalVideo getInternalVideo(String videoId) {
        try {
            InternalMetadataProvider provider = internalMetadataProvider;
            return provider == null ? null : provider.get(videoId);
        } catch (Exception ex) {
            Logger.printDebug(() -> "Could not read internal metadata for " + videoId, ex);
            return null;
        }
    }

    public record OriginalVideo(
            String videoId,
            @Nullable String title,
            @Nullable String author,
            @Nullable String description
    ) {
        public boolean hasMetadata() {
            return title != null || description != null;
        }
    }

    private OriginalVideoRequest() {
    }

    /** Fetches only the oEmbed title and author, skipping the bot-checked player endpoints. */
    public static CompletableFuture<OriginalVideo> fetchTitleOnly(String videoId) {
        synchronized (cache) {
            CompletableFuture<OriginalVideo> request = cache.get(videoId);
            if (request == null || (request.isCompletedExceptionally() && !RequestBackoff.isPaused())) {
                request = CompletableFuture.supplyAsync(
                        () -> fetchOEmbed(videoId), Utils::runOnBackgroundThread);
                cache.put(videoId, request);
            }
            return request;
        }
    }

    @Nullable
    private static OriginalVideo fetchOEmbed(String videoId) {
        try {
            OriginalVideo internal = getInternalVideo(videoId);
            if (internal != null && internal.title() != null) {
                Logger.printDebug(() -> "Using internal original title for " + videoId);
                return new OriginalVideo(videoId, internal.title(), internal.author(), null);
            }
            String response = get(OEMBED_URL + UrlEncoding.encode(WATCH_URL + videoId));
            if (response == null) throw new IOException("No oEmbed response for " + videoId);
            JSONObject json = new JSONObject(response);
            String title = json.optString("title");
            String author = json.optString("author_name");
            if (title.isEmpty()) throw new IOException("No oEmbed title for " + videoId);
            if (author.isEmpty()) author = null;
            final int authorLength = author == null ? 0 : author.length();
            Logger.printDebug(() -> "Original oEmbed (title only) of " + videoId
                    + ": titleLength=" + title.length() + " authorLength=" + authorLength);
            return new OriginalVideo(videoId, title, author, null);
        } catch (IOException | JSONException ex) {
            Logger.printInfo(() -> "Could not fetch oEmbed title of: " + videoId, ex);
            throw new RuntimeException(ex);
        }
    }

    public static CompletableFuture<OriginalVideo> fetch(String videoId) {
        synchronized (cache) {
            CompletableFuture<OriginalVideo> request = cache.get(videoId);
            if (request == null || (request.isCompletedExceptionally() && !RequestBackoff.isPaused())) {
                request = CompletableFuture.supplyAsync(
                        () -> fetchVideo(videoId), Utils::runOnBackgroundThread);
                cache.put(videoId, request);
            }
            return request;
        }
    }

    @Nullable
    public static OriginalVideo getIfFetched(String videoId) {
        CompletableFuture<OriginalVideo> request = cache.get(videoId);
        return request != null && request.isDone() && !request.isCompletedExceptionally()
                ? request.getNow(null)
                : null;
    }

    public static void remove(String videoId) {
        cache.remove(videoId);
    }

    public static void retryFailedNow() {
        synchronized (cache) {
            cache.entrySet().removeIf(entry ->
                    entry.getValue().isCompletedExceptionally() || entry.getValue().getNow(null) == null);
        }
        RequestBackoff.clear();
    }

    @Nullable
    private static OriginalVideo fetchVideo(String videoId) {
        try {
            OriginalVideo internal = getInternalVideo(videoId);
            if (internal != null && internal.title() != null
                    && internal.author() != null && internal.description() != null) {
                Logger.printDebug(() -> "Using internal original metadata for " + videoId);
                return internal;
            }
            String oEmbedTitle = null;
            String oEmbedAuthor = null;
            String oEmbedResponse = get(OEMBED_URL + UrlEncoding.encode(WATCH_URL + videoId));
            if (oEmbedResponse != null) {
                JSONObject json = new JSONObject(oEmbedResponse);
                oEmbedTitle = json.optString("title");
                oEmbedAuthor = json.optString("author_name");
                if (oEmbedTitle.isEmpty()) oEmbedTitle = null;
                if (oEmbedAuthor.isEmpty()) oEmbedAuthor = null;
                final int titleLength = oEmbedTitle == null ? 0 : oEmbedTitle.length();
                final int authorLength = oEmbedAuthor == null ? 0 : oEmbedAuthor.length();
                Logger.printDebug(() -> "Original oEmbed of " + videoId
                        + ": titleLength=" + titleLength + " authorLength=" + authorLength);
            }

            String playerTitle = null;
            String playerAuthor = null;
            String description = null;
            boolean botCheck = false;
            if (!RequestBackoff.isPaused()) {
                for (PlayerClient client : PLAYER_CLIENTS) {
                    if (RequestBackoff.isPaused()) break;
                    PlayerResult result = requestPlayer(videoId, client);
                    if (result.videoDetails != null) {
                        playerTitle = result.videoDetails.optString("title");
                        playerAuthor = result.videoDetails.optString("author");
                        description = result.videoDetails.optString("shortDescription");
                        if (playerTitle.isEmpty()) playerTitle = null;
                        if (playerAuthor.isEmpty()) playerAuthor = null;
                        if (description.isEmpty()) description = null;
                        final int titleLength = playerTitle == null ? 0 : playerTitle.length();
                        final int authorLength = playerAuthor == null ? 0 : playerAuthor.length();
                        final int descriptionLength = description == null ? 0 : description.length();
                        Logger.printDebug(() -> "Original player (" + client.name() + ") of " + videoId
                                + ": titleLength=" + titleLength + " authorLength=" + authorLength
                                + " descriptionLength=" + descriptionLength);
                        break;
                    }
                    if (result.botCheck) botCheck = true;
                }
            }
            if (description == null) {
                description = fetchWatchDescription(videoId);
            }
            if (botCheck && description == null) {
                Logger.printInfo(() -> "Original video of " + videoId
                        + ": player bot check, watch description unavailable");
            }

            String title = oEmbedTitle != null ? oEmbedTitle : playerTitle;
            String author = oEmbedAuthor != null ? oEmbedAuthor : playerAuthor;
            if (internal != null) {
                if (title == null) title = internal.title();
                if (author == null) author = internal.author();
                if (description == null) description = internal.description();
            }
            if (title == null && description == null) {
                throw new IOException("No original metadata for " + videoId);
            }
            return new OriginalVideo(videoId, title, author, description);
        } catch (IOException | JSONException ex) {
            Logger.printInfo(() -> "Could not fetch original video: " + videoId, ex);
            throw new RuntimeException(ex);
        } catch (Exception ex) {
            Logger.printException(() -> "fetchVideo failure", ex);
            throw new RuntimeException(ex);
        }
    }

    /** Reads the Art Track description from the watch page player response. */
    @Nullable
    private static String fetchWatchDescription(String videoId) {
        try {
            String html = get(WATCH_URL + videoId + "&hl=en&gl=US");
            if (html == null) return null;
            final String marker = "ytInitialPlayerResponse";
            int markerIndex = html.indexOf(marker);
            if (markerIndex < 0) return null;
            int start = html.indexOf('{', markerIndex + marker.length());
            if (start < 0 || start - markerIndex > 100) return null;
            int end = findJsonEnd(html, start);
            if (end < 0) return null;
            JSONObject videoDetails = new JSONObject(html.substring(start, end + 1))
                    .optJSONObject("videoDetails");
            String description = videoDetails == null ? "" : videoDetails.optString("shortDescription");
            if (description.isEmpty()) return null;
            Logger.printDebug(() -> "Original watch description of " + videoId
                    + ": length=" + description.length());
            return description;
        } catch (JSONException | IOException ex) {
            Logger.printDebug(() -> "Could not read original watch description of " + videoId);
            return null;
        }
    }

    private static int findJsonEnd(String text, int start) {
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = start; i < text.length() && i < start + 2_000_000; i++) {
            char c = text.charAt(i);
            if (inString) {
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') inString = false;
                continue;
            }
            if (c == '"') inString = true;
            else if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    @Nullable
    private static String get(String url) throws IOException {
        HttpURLConnection connection = Requester.openConnection(url);
        connection.setConnectTimeout(TIMEOUT_MILLISECONDS);
        connection.setReadTimeout(TIMEOUT_MILLISECONDS);
        try {
            int code = connection.getResponseCode();
            if (code == Requester.HTTP_STATUS_CODE_SUCCESS) {
                return Requester.parseStringAndDisconnect(connection);
            }
            connection.disconnect();
            if (RequestBackoff.isTemporaryError(code)) {
                RequestBackoff.onTemporaryError(connection, code);
            }
            Logger.printInfo(() -> "oEmbed request failed: " + code);
            return null;
        } catch (IOException ex) {
            connection.disconnect();
            throw ex;
        }
    }

    private record PlayerClient(String name, String clientName, String clientVersion,
                                String userAgent, String url, int clientId, boolean androidDevice) {
    }

    private record PlayerResult(@Nullable JSONObject videoDetails, boolean botCheck) {
    }

    private static final PlayerClient[] PLAYER_CLIENTS = {
            new PlayerClient("ANDROID", "ANDROID", ClientType.ANDROID.clientVersion,
                    ClientType.ANDROID.getUserAgent(), ANDROID_PLAYER_URL, 3, true),
            new PlayerClient("ANDROID_VR_SABR", ClientType.ANDROID_VR_SABR.clientName,
                    ClientType.ANDROID_VR_SABR.clientVersion,
                    ClientType.ANDROID_VR_SABR.getUserAgent(), ANDROID_PLAYER_URL,
                    ClientType.ANDROID_VR_SABR.id, true),
            new PlayerClient("MWEB", CLIENT_NAME, CLIENT_VERSION,
                    USER_AGENT, WEB_PLAYER_URL, 2, false),
    };

    private static PlayerResult requestPlayer(String videoId, PlayerClient client)
            throws IOException, JSONException {
        HttpURLConnection connection = openPlayerConnection(videoId, client);
        int code = connection.getResponseCode();
        if (code == Requester.HTTP_STATUS_CODE_SUCCESS) {
            JSONObject response = Requester.parseJSONObject(connection);
            JSONObject videoDetails = response.optJSONObject("videoDetails");
            if (videoDetails == null) {
                JSONObject status = response.optJSONObject("playabilityStatus");
                String statusName = status == null ? "none" : status.optString("status");
                Logger.printInfo(() -> "Original player (" + client.name() + ") of " + videoId
                        + " has no videoDetails: status=" + statusName);
                if ("LOGIN_REQUIRED".equals(statusName)) {
                    return new PlayerResult(null, true);
                }
            }
            return new PlayerResult(videoDetails, false);
        }
        connection.disconnect();
        if (RequestBackoff.isTemporaryError(code)) {
            RequestBackoff.onTemporaryError(connection, code);
        }
        Logger.printInfo(() -> "Original player (" + client.name() + ") request failed for "
                + videoId + ": " + code);
        return new PlayerResult(null, false);
    }

    private static HttpURLConnection openPlayerConnection(String videoId, PlayerClient client)
            throws IOException, JSONException {
        JSONObject contextClient = new JSONObject()
                .put("clientName", client.clientName())
                .put("clientVersion", client.clientVersion())
                .put("hl", "en")
                .put("gl", "US");
        if (client.androidDevice()) {
            contextClient.put("androidSdkVersion", Build.VERSION.SDK_INT)
                    .put("osName", "Android")
                    .put("osVersion", Build.VERSION.RELEASE)
                    .put("deviceMake", Build.MANUFACTURER)
                    .put("deviceModel", Build.MODEL);
        }
        JSONObject body = new JSONObject()
                .put("context", new JSONObject().put("client", contextClient))
                .put("contentCheckOk", true)
                .put("racyCheckOk", true)
                .put("videoId", videoId)
                .put("fields", "videoDetails.title,videoDetails.author,videoDetails.shortDescription");

        HttpURLConnection connection = Requester.openConnection(client.url());
        connection.setConnectTimeout(TIMEOUT_MILLISECONDS);
        connection.setReadTimeout(TIMEOUT_MILLISECONDS);
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "application/json");
        connection.setRequestProperty("User-Agent", client.userAgent());
        connection.setRequestProperty("X-YouTube-Client-Name", String.valueOf(client.clientId()));
        connection.setRequestProperty("X-YouTube-Client-Version", client.clientVersion());
        connection.setRequestProperty("X-GOOG-API-FORMAT-VERSION", "2");
        Requester.writeBody(connection, body.toString().getBytes(StandardCharsets.UTF_8));
        return connection;
    }
}
