/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import androidx.annotation.Nullable;

import java.util.Collection;
import java.util.Locale;

/**
 * A language a transcription model can be asked for, generated from its ISO code.
 *
 * <p>Supported sets live on the model packs ({@link TranscribeModelPack#getLanguageCodes()}),
 * so swapping the ASR model changes the offered languages without UI changes. Names are
 * derived from {@link Locale} data at runtime instead of a hand-kept name table: the English
 * name is what language-hinting ASR stacks expect in their prompts, and the self name
 * (for example "日本語") is what a language picker shows.
 */
public final class TranscriptionLanguage {

    /** Sent as the language selection when the model should detect the language itself. */
    public static final String AUTO = "auto";

    private final String code;
    private final String englishName;
    private final String displayName;

    private TranscriptionLanguage(String code, String englishName, String displayName) {
        this.code = code;
        this.englishName = englishName;
        this.displayName = displayName;
    }

    /** @return The descriptor for an ISO language code, with names derived from {@link Locale}. */
    public static TranscriptionLanguage fromCode(String code) {
        String normalized = normalizeCode(code);
        Locale locale = localeFor(normalized);
        String english = locale.getDisplayLanguage(Locale.ENGLISH);
        if (english == null || english.isEmpty() || english.equalsIgnoreCase(normalized)) {
            english = capitalize(normalized);
        }
        String self = locale.getDisplayLanguage(locale);
        if (self == null || self.isEmpty()) {
            self = english;
        }
        return new TranscriptionLanguage(normalized, english, self);
    }

    /**
     * Normalizes a reported or requested language to a primary ISO code: region/script
     * subtags are dropped ("zh-CN" becomes "zh", "en-US" becomes "en") and the handful of
     * names ASR stacks report instead of codes are mapped ("Chinese" and "cmn" become "zh",
     * "Cantonese" becomes "yue").
     */
    public static String normalizeCode(@Nullable String reported) {
        if (reported == null) {
            return "";
        }
        String value = reported.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        int dash = value.indexOf('-');
        if (dash > 0) {
            value = value.substring(0, dash);
        }
        switch (value) {
            case "cmn":
            case "chinese":
            case "mandarin":
                return "zh";
            case "english":
                return "en";
            case "cantonese":
                return "yue";
            default:
                return value;
        }
    }

    public static boolean isAuto(@Nullable String code) {
        return code == null || code.trim().isEmpty() || AUTO.equalsIgnoreCase(code.trim());
    }

    /**
     * Resolves a reported language (code, English name, or alias) against candidate codes.
     *
     * @return The matching candidate code, or null when none matches.
     */
    @Nullable
    public static String resolveCode(@Nullable String reported, Collection<String> candidates) {
        if (reported == null || reported.trim().isEmpty() || candidates == null) {
            return null;
        }
        String normalized = normalizeCode(reported);
        for (String candidate : candidates) {
            if (candidate != null && normalizeCode(candidate).equals(normalized)) {
                return normalizeCode(candidate);
            }
        }
        String trimmed = reported.trim();
        for (String candidate : candidates) {
            if (candidate != null
                    && fromCode(candidate).englishName.equalsIgnoreCase(trimmed)) {
                return normalizeCode(candidate);
            }
        }
        return null;
    }

    /**
     * Guesses which of the alignment catalog languages {@code text} is written in, by script.
     * Used only to pick between the forced aligners that exist; a wrong guess simply makes
     * the aligner find no lexicon words and the line keeping its line-level timing. Counting
     * and the kana/Hangul thresholds come from {@link ScriptCounts}, the same core the lyrics
     * script detection uses; only the catalog mapping below is transcription policy. Latin
     * scripts cannot be told apart by script alone, so Latin text falls back to English when
     * it is in the catalog.
     *
     * @return A catalog code for the text's script, or null when the catalog has none for it.
     */
    @Nullable
    public static String detectAlignmentCode(@Nullable String text,
                                              Collection<String> alignmentCodes) {
        if (text == null || text.isEmpty() || alignmentCodes == null) {
            return null;
        }
        int[] counts = ScriptCounts.count(text);
        long han = counts[ScriptCounts.Bucket.HAN.ordinal()];
        long kana = counts[ScriptCounts.Bucket.KANA.ordinal()];
        long hiragana = counts[ScriptCounts.HIRAGANA_INDEX];
        long hangul = counts[ScriptCounts.Bucket.HANGUL.ordinal()];
        long cyrillic = counts[ScriptCounts.Bucket.CYRILLIC.ordinal()];
        long arabic = counts[ScriptCounts.Bucket.ARABIC.ordinal()];
        long greek = counts[ScriptCounts.Bucket.GREEK.ordinal()];
        // The shared counter groups every Indic script into one bucket; only a Hindi
        // aligner would ever claim it from the catalog.
        long devanagari = counts[ScriptCounts.Bucket.INDIC.ordinal()];
        long thai = counts[ScriptCounts.Bucket.THAI.ordinal()];
        long latin = counts[ScriptCounts.Bucket.LATIN.ordinal()];
        if (hangul > 0 && hangul * 2 >= han + kana) {
            return containsCode(alignmentCodes, "ko") ? "ko" : null;
        }
        if (kana > 0 && (han == 0 || hiragana > 0
                || (kana >= ScriptCounts.MIN_KANA && kana * ScriptCounts.KANA_PER_HAN >= han))) {
            return containsCode(alignmentCodes, "ja") ? "ja" : null;
        }
        if (han > 0 && han >= latin) {
            return containsCode(alignmentCodes, "zh") ? "zh" : null;
        }
        if (thai > 0) {
            return containsCode(alignmentCodes, "th") ? "th" : null;
        }
        if (cyrillic > 0) {
            return containsCode(alignmentCodes, "ru") ? "ru" : null;
        }
        if (arabic > 0) {
            return containsCode(alignmentCodes, "ar") ? "ar" : null;
        }
        if (greek > 0) {
            return containsCode(alignmentCodes, "el") ? "el" : null;
        }
        if (devanagari > 0) {
            return containsCode(alignmentCodes, "hi") ? "hi" : null;
        }
        if (latin > 0) {
            return containsCode(alignmentCodes, "en") ? "en" : null;
        }
        if (han > 0) {
            return containsCode(alignmentCodes, "zh") ? "zh" : null;
        }
        return null;
    }

    private static boolean containsCode(Collection<String> codes, String code) {
        for (String candidate : codes) {
            if (candidate != null && normalizeCode(candidate).equals(code)) {
                return true;
            }
        }
        return false;
    }

    private static Locale localeFor(String code) {
        try {
            return new Locale.Builder().setLanguageTag(code).build();
        } catch (RuntimeException ex) {
            return new Locale(code);
        }
    }

    private static String capitalize(String value) {
        if (value.isEmpty()) {
            return value;
        }
        return Character.toUpperCase(value.charAt(0)) + value.substring(1);
    }

    /** @return The normalized lowercase ISO code. */
    public String getCode() {
        return code;
    }

    /** @return The English language name, for prompt-style language hints and matching. */
    public String getEnglishName() {
        return englishName;
    }

    /** @return The language's name in itself, for pickers. */
    public String getDisplayName() {
        return displayName;
    }

    @Override
    public String toString() {
        return code;
    }
}
