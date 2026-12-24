/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.music.patches.lyrics.derive;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import app.morphe.extension.music.patches.lyrics.model.Lyrics;
import app.morphe.extension.music.patches.lyrics.model.LyricsLine;
import app.morphe.extension.music.patches.lyrics.model.Word;
import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.utils.AtomicFiles;

/**
 * Lossless companion to a generated LRC cache file. LRC carries text and timings, but not
 * credits, writers, agent names, duet/background styling, section labels, readings or
 * translations; reloading a cached transcription or alignment through LRC alone drops all
 * of those. This sidecar stores everything LRC cannot say, keyed to the LRC's own SHA-256
 * and its filtered line list, and is only applied when both still match exactly.
 */
final class GeneratedLyricsSidecar {

    private static final int VERSION = 1;
    private static final String SUFFIX = ".attrs.json";

    private GeneratedLyricsSidecar() {
    }

    /** The sidecar file sitting next to a generated {@code .lrc} cache file. */
    static File fileFor(File lrcFile) {
        String name = lrcFile.getName();
        String base = name.endsWith(".lrc") ? name.substring(0, name.length() - 4) : name;
        return new File(lrcFile.getParentFile(), base + SUFFIX);
    }

    /**
     * The lines the LRC cache actually contains: the generator drops empty text, and the
     * parser drops empty and lone-note lines again on the way back, so sidecar entries
     * follow the same filter to stay index-aligned with a reload.
     */
    static List<LyricsLine> filteredLines(List<LyricsLine> lines) {
        List<LyricsLine> filtered = new ArrayList<>();
        for (LyricsLine line : lines) {
            String text = line.text() == null ? "" : line.text().trim();
            if (text.isEmpty() || "♪".equals(text) || "♫".equals(text)) {
                continue;
            }
            filtered.add(line);
        }
        return filtered;
    }

    /**
     * Writes the sidecar for {@code lyrics} next to its LRC text. Best-effort: a failed
     * write only loses the extra fidelity, never the cached lyrics themselves.
     */
    static void write(File sidecarFile, Lyrics lyrics, String lrc) {
        try {
            JSONObject root = new JSONObject();
            root.put("v", VERSION);
            root.put("sha", sha256(lrc.getBytes(StandardCharsets.UTF_8)));
            root.put("provider", lyrics.providerName() == null
                    ? JSONObject.NULL : lyrics.providerName());
            root.put("synced", lyrics.synced());
            putNullable(root, "sourceUrl", lyrics.sourceUrl());
            putNullable(root, "about", lyrics.about());
            putNullable(root, "songwriters", stringList(lyrics.songwriters()));
            putNullable(root, "credits", stringList(lyrics.credits()));
            putNullable(root, "agentNames",
                    lyrics.agentNames() == null ? null
                            : new JSONObject(lyrics.agentNames()));
            putNullable(root, "romanization", lineList(lyrics.romanization()));
            putNullable(root, "translations", lineMap(lyrics.translations()));
            putNullable(root, "romanizations", lineMap(lyrics.romanizations()));
            JSONArray lines = new JSONArray();
            for (LyricsLine line : filteredLines(lyrics.lines())) {
                lines.put(lineToJson(line));
            }
            root.put("lines", lines);

            File parent = sidecarFile.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                return;
            }
            File partial = new File(sidecarFile.getPath() + AtomicFiles.PARTIAL_SUFFIX);
            try (OutputStream out = new FileOutputStream(partial)) {
                out.write(root.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (!partial.renameTo(sidecarFile)) {
                Logger.printDebug(() -> "Could not rename generated lyrics sidecar");
            }
        } catch (Exception ex) {
            Logger.printDebug(() -> "Could not write generated lyrics sidecar", ex);
        }
    }

    /**
     * Rebuilds the full lyrics from the sidecar when it provably belongs to {@code lrcFile}:
     * its recorded SHA-256 must match the file, and its lines must match the parsed lines
     * one-to-one in count and text. Anything else returns null and the caller keeps the
     * plain LRC parse.
     */
    @Nullable
    static Lyrics read(File sidecarFile, File lrcFile, List<LyricsLine> parsedLines) {
        if (!sidecarFile.isFile()) {
            return null;
        }
        try {
            byte[] lrcBytes = Files.readAllBytes(lrcFile.toPath());
            String sha = sha256(lrcBytes);
            JSONObject root = new JSONObject(
                    new String(Files.readAllBytes(sidecarFile.toPath()), StandardCharsets.UTF_8));
            if (root.optInt("v", -1) != VERSION || !sha.equalsIgnoreCase(root.optString("sha"))) {
                return null;
            }
            JSONArray lines = root.optJSONArray("lines");
            if (lines == null || lines.length() != parsedLines.size()) {
                return null;
            }
            List<LyricsLine> restored = new ArrayList<>(lines.length());
            for (int i = 0; i < lines.length(); i++) {
                JSONObject snapshot = lines.getJSONObject(i);
                String text = snapshot.optString("t", "");
                if (!text.trim().equals(parsedLines.get(i).text().trim())) {
                    return null;
                }
                restored.add(lineFromJson(snapshot));
            }
            return new Lyrics(restored,
                    optStringOrNull(root, "provider"),
                    root.optBoolean("synced", true),
                    lineListOrNull(root.optJSONArray("romanization")),
                    lineMapOrNull(root.opt("translations")),
                    lineMapOrNull(root.opt("romanizations")),
                    stringListOrNull(root.optJSONArray("songwriters")),
                    stringListOrNull(root.optJSONArray("credits")),
                    new String(lrcBytes, StandardCharsets.UTF_8), "lrc",
                    optStringOrNull(root, "sourceUrl"),
                    optStringOrNull(root, "about"),
                    agentNamesOrNull(root.opt("agentNames")));
        } catch (Exception ex) {
            Logger.printDebug(() -> "Could not read generated lyrics sidecar", ex);
            return null;
        }
    }

    private static JSONObject lineToJson(LyricsLine line) throws JSONException {
        JSONObject json = new JSONObject();
        json.put("t", line.text() == null ? "" : line.text());
        json.put("s", line.startTimeMs());
        json.put("e", line.endTimeMs());
        putNullable(json, "a", line.agentId());
        json.put("d", line.isDuet() ? 1 : 0);
        json.put("b", line.isBG() ? 1 : 0);
        putNullable(json, "p", line.songPart());
        JSONArray words = new JSONArray();
        for (Word word : line.words()) {
            JSONObject wordJson = new JSONObject();
            wordJson.put("t", word.text() == null ? "" : word.text());
            wordJson.put("s", word.startMs());
            wordJson.put("e", word.endMs());
            putNullable(wordJson, "r", word.romaji());
            putNullable(wordJson, "rb", word.ruby());
            wordJson.put("sp", word.endsWithSpace() ? 1 : 0);
            words.put(wordJson);
        }
        json.put("w", words);
        return json;
    }

    private static LyricsLine lineFromJson(JSONObject json) throws JSONException {
        JSONArray wordsJson = json.optJSONArray("w");
        List<Word> words = new ArrayList<>();
        if (wordsJson != null) {
            for (int i = 0; i < wordsJson.length(); i++) {
                JSONObject wordJson = wordsJson.getJSONObject(i);
                words.add(new Word(wordJson.optLong("s"), wordJson.optLong("e"),
                        wordJson.optString("t", ""), optStringOrNull(wordJson, "r"),
                        wordJson.optInt("sp", 0) != 0, optStringOrNull(wordJson, "rb")));
            }
        }
        return new LyricsLine(json.optLong("s"), json.optLong("e"), json.optString("t", ""),
                words, optStringOrNull(json, "a"), json.optInt("d", 0) != 0,
                json.optInt("b", 0) != 0, optStringOrNull(json, "p"));
    }

    @Nullable
    private static JSONArray lineList(@Nullable List<LyricsLine> lines) throws JSONException {
        if (lines == null) {
            return null;
        }
        JSONArray array = new JSONArray();
        for (LyricsLine line : lines) {
            array.put(lineToJson(line));
        }
        return array;
    }

    @Nullable
    private static JSONObject lineMap(@Nullable Map<String, List<LyricsLine>> map)
            throws JSONException {
        if (map == null) {
            return null;
        }
        JSONObject json = new JSONObject();
        for (Map.Entry<String, List<LyricsLine>> entry : map.entrySet()) {
            JSONArray array = lineList(entry.getValue());
            json.put(entry.getKey(), array == null ? JSONObject.NULL : array);
        }
        return json;
    }

    @Nullable
    private static List<LyricsLine> lineListOrNull(@Nullable Object value)
            throws JSONException {
        if (!(value instanceof JSONArray)) {
            return null;
        }
        JSONArray array = (JSONArray) value;
        List<LyricsLine> lines = new ArrayList<>(array.length());
        for (int i = 0; i < array.length(); i++) {
            lines.add(lineFromJson(array.getJSONObject(i)));
        }
        return lines;
    }

    @Nullable
    private static Map<String, List<LyricsLine>> lineMapOrNull(@Nullable Object value)
            throws JSONException {
        if (!(value instanceof JSONObject)) {
            return null;
        }
        JSONObject json = (JSONObject) value;
        Map<String, List<LyricsLine>> map = new LinkedHashMap<>();
        java.util.Iterator<String> keys = json.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            List<LyricsLine> lines = lineListOrNull(json.opt(key));
            map.put(key, lines == null ? Collections.emptyList() : lines);
        }
        return map;
    }

    @Nullable
    private static JSONArray stringList(@Nullable List<String> values) throws JSONException {
        if (values == null) {
            return null;
        }
        JSONArray array = new JSONArray();
        for (String value : values) {
            array.put(value == null ? JSONObject.NULL : value);
        }
        return array;
    }

    @Nullable
    private static List<String> stringListOrNull(@Nullable JSONArray array)
            throws JSONException {
        if (array == null) {
            return null;
        }
        List<String> values = new ArrayList<>(array.length());
        for (int i = 0; i < array.length(); i++) {
            values.add(array.isNull(i) ? null : array.optString(i));
        }
        return values;
    }

    @Nullable
    private static Map<String, String> agentNamesOrNull(@Nullable Object value)
            throws JSONException {
        if (!(value instanceof JSONObject)) {
            return null;
        }
        JSONObject json = (JSONObject) value;
        Map<String, String> names = new LinkedHashMap<>();
        java.util.Iterator<String> keys = json.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            names.put(key, json.isNull(key) ? null : json.optString(key));
        }
        return names;
    }

    private static void putNullable(JSONObject json, String key, @Nullable Object value)
            throws JSONException {
        json.put(key, value == null ? JSONObject.NULL : value);
    }

    @Nullable
    private static String optStringOrNull(JSONObject json, String key) {
        return !json.has(key) || json.isNull(key) ? null : json.optString(key);
    }

    private static String sha256(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
