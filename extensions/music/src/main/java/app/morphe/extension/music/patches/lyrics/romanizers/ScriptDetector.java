/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches/pull/3750
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.music.patches.lyrics.romanizers;

import androidx.annotation.Nullable;

import app.morphe.extension.shared.Utils;
import app.morphe.extension.transcribe.ScriptCounts;

import java.util.List;

/**
 * Decides which script a line is written in, since a romanizer is only correct for one of them
 * and the wrong one reads as a translation of something else. Lines are judged on their own:
 * a song mixes scripts, which is what a verdict for the whole song gets wrong.
 *
 * <p>Counting and classifying live in {@link ScriptCounts} (the shared transcribe layer),
 * so the alignment-language guessing there counts the same way; this class keeps the
 * {@link Script} verdicts the romanizers branch on.
 */
public final class ScriptDetector {

    private ScriptDetector() {
    }

    @Nullable
    public static Script detect(String line) {
        if (line == null) return null;
        return toScript(ScriptCounts.classify(ScriptCounts.count(line)));
    }

    public static Script detect(List<String> lines) {
        int[] total = new int[ScriptCounts.COUNTS];
        for (String line : lines) {
            if (line == null) continue;
            ScriptCounts.add(total, ScriptCounts.count(line));
        }
        return toScript(ScriptCounts.classify(total));
    }

    private static Script toScript(ScriptCounts.Bucket bucket) {
        return switch (bucket) {
            case HAN -> Script.HAN;
            case KANA -> Script.JAPANESE;
            case HANGUL -> Script.KOREAN;
            case CYRILLIC -> Script.CYRILLIC;
            case GEORGIAN -> Script.GEORGIAN;
            case ARMENIAN -> Script.ARMENIAN;
            case GREEK -> Script.GREEK;
            case HEBREW -> Script.HEBREW;
            case ARABIC -> Script.ARABIC;
            case ETHIOPIC -> Script.ETHIOPIC;
            case SYRIAC -> Script.SYRIAC;
            case THAI -> Script.THAI;
            case INDIC -> Script.INDIC;
            default -> Script.OTHER;
        };
    }

    public static boolean contains(@Nullable CharSequence text, Character.UnicodeScript... scripts) {
        return ScriptCounts.contains(text, scripts);
    }

    public static boolean containsKana(@Nullable CharSequence text) {
        return contains(text, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA);
    }

    public static boolean containsCjk(@Nullable CharSequence text) {
        return contains(text, Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA,
                Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL);
    }

    @SuppressWarnings("BooleanMethodIsAlwaysInverted")
    public static boolean containsUnspaced(@Nullable CharSequence text) {
        return containsCjk(text)
                || contains(text, Character.UnicodeScript.THAI, Character.UnicodeScript.LAO,
                Character.UnicodeScript.MYANMAR, Character.UnicodeScript.KHMER,
                Character.UnicodeScript.TIBETAN);
    }

    public static boolean containsRtl(@Nullable CharSequence text) {
        return contains(text, Character.UnicodeScript.ARABIC, Character.UnicodeScript.HEBREW);
    }

    /**
     * Checks if a line predominantly consists of RTL characters (Arabic, Hebrew, Persian, etc.).
     * Requires RTL characters to meet or exceed LTR characters, avoiding false positives from stray symbols.
     */
    public static boolean isLineRtl(@Nullable CharSequence text) {
        if (Utils.isEmpty(text)) {
            return false;
        }
        int rtlCount = 0;
        int ltrCount = 0;
        final int len = text.length();
        for (int i = 0; i < len; ) {
            int cp = Character.codePointAt(text, i);
            i += Character.charCount(cp);
            byte dir = Character.getDirectionality(cp);
            if (dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT || dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC) {
                rtlCount++;
            } else if (dir == Character.DIRECTIONALITY_LEFT_TO_RIGHT) {
                ltrCount++;
            }
        }
        return rtlCount > 0 && rtlCount >= ltrCount;
    }

    /** The blocks a modern lyric line is written with. */
    public static boolean isHan(char c) {
        return ScriptCounts.isHan(c);
    }

    public static boolean isKana(char c) {
        return ScriptCounts.isKana(c);
    }

    static boolean isHangul(char c) {
        return ScriptCounts.isHangul(c);
    }

    /** A code point written as a syllable of its own: Han, Hangul or kana. */
    public static boolean isCjkCodePoint(int cp) {
        return cp <= Character.MAX_VALUE
                && (isHan((char) cp) || isKana((char) cp) || isHangul((char) cp));
    }

    /**
     * Han or kana only, since Hangul is written with spaces between its words and so a space
     * between two Hangul syllables must never be read as display noise.
     */
    public static boolean isHanOrKana(int cp) {
        return cp <= Character.MAX_VALUE && (isHan((char) cp) || isKana((char) cp));
    }

    public static boolean containsHanOrKana(String text) {
        for (int i = 0, length = text.length(); i < length; i++) {
            if (isHanOrKana(text.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    /**
     * A code point of a script written without spaces between words, so a word can end right
     * before or after it. Thai, Lao, Myanmar, Khmer and Tibetan letters are not syllables of their
     * own, unlike {@link #isCjkCodePoint}.
     */
    public static boolean isUnspacedCodePoint(int cp) {
        if (isCjkCodePoint(cp)) return true;
        if (cp > Character.MAX_VALUE) return false;
        final char c = (char) cp;
        return isThai(c) || isLao(c) || isMyanmar(c) || isKhmer(c) || isTibetan(c);
    }

    /** Hangul syllables, jamo and compatibility jamo, which is every way Korean is spelled. */
    public static boolean isAnyHangul(char c) {
        return ScriptCounts.isAnyHangul(c);
    }

    static boolean isHiragana(char c) {
        return ScriptCounts.isHiragana(c);
    }

    public static boolean isGreek(char c) {
        return ScriptCounts.isGreek(c);
    }

    static boolean isCyrillic(char c) {
        return ScriptCounts.isCyrillic(c);
    }

    public static boolean isGeorgian(char c) {
        return ScriptCounts.isGeorgian(c);
    }

    public static boolean isArmenian(char c) {
        return ScriptCounts.isArmenian(c);
    }

    public static boolean isHebrew(char c) {
        return ScriptCounts.isHebrew(c);
    }

    static boolean isArabic(char c) {
        return ScriptCounts.isArabic(c);
    }

    static boolean isEthiopic(char c) {
        return ScriptCounts.isEthiopic(c);
    }

    static boolean isSyriac(char c) {
        return ScriptCounts.isSyriac(c);
    }

    /** The nine Indic scripts CLDR romanizes through InterIndic. */
    static boolean isIndic(char c) {
        return ScriptCounts.isIndic(c);
    }

    public static boolean isLatin(char c) {
        return ScriptCounts.isLatin(c);
    }

    public static boolean isThai(char c) {
        return ScriptCounts.isThai(c);
    }

    public static boolean isLao(char c) {
        return ScriptCounts.isLao(c);
    }

    public static boolean isMyanmar(char c) {
        return ScriptCounts.isMyanmar(c);
    }

    public static boolean isKhmer(char c) {
        return ScriptCounts.isKhmer(c);
    }

    public static boolean isTibetan(char c) {
        return ScriptCounts.isTibetan(c);
    }

    public enum Script {
        /** Han with too little kana to be Japanese, which is how Chinese reads. */
        HAN,
        JAPANESE,
        KOREAN,
        CYRILLIC,
        GEORGIAN,
        ARMENIAN,
        GREEK,
        HEBREW,
        ARABIC,
        ETHIOPIC,
        SYRIAC,
        /** Thai script, written without spaces between words: dictionary segmentation + RTGS. */
        THAI,
        /** Indic scripts romanized through the CLDR InterIndic chain. */
        INDIC,
        /** Latin script, digits or punctuation only: nothing here needs a romanizer. */
        OTHER
    }
}
