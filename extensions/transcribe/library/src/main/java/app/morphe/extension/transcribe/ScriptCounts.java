/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.transcribe;

import androidx.annotation.Nullable;

/**
 * Counts letters by script and classifies the dominant one. This is the shared core under
 * the music lyrics script detection and the transcription alignment-language guess, so
 * both readers count the same way; what each does with the verdict stays with them.
 *
 * <p>The counters are indexed by {@link Bucket}, with one extra slot for hiragana, which
 * decides the Japanese calls below: it is written for grammar and never for a loanword.
 */
public final class ScriptCounts {

    /** Kana below this in Han text is a loanword rather than Japanese. */
    public static final int MIN_KANA = 3;
    /** Kana at least this fraction of the Han count still reads as Japanese. */
    public static final int KANA_PER_HAN = 6;

    /** Index of the hiragana subcount, just past the bucket counts. */
    public static final int HIRAGANA_INDEX = Bucket.values().length;
    /** Length of every count array {@link #count} returns. */
    public static final int COUNTS = HIRAGANA_INDEX + 1;

    private ScriptCounts() {
    }

    /** The scripts letters are counted into. Order is the count-array order. */
    public enum Bucket {
        HAN,
        KANA,
        HANGUL,
        CYRILLIC,
        GEORGIAN,
        ARMENIAN,
        GREEK,
        HEBREW,
        ARABIC,
        ETHIOPIC,
        SYRIAC,
        THAI,
        INDIC,
        LATIN,
        OTHER
    }

    /** Counts the letters of one line by script bucket, plus the hiragana subcount. */
    public static int[] count(@Nullable CharSequence line) {
        int[] found = new int[COUNTS];
        if (line == null) {
            return found;
        }
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (isHan(c)) {
                found[Bucket.HAN.ordinal()]++;
            } else if (isKana(c)) {
                found[Bucket.KANA.ordinal()]++;
                if (isHiragana(c)) {
                    found[HIRAGANA_INDEX]++;
                }
            } else if (isHangul(c)) {
                found[Bucket.HANGUL.ordinal()]++;
            } else if (isThai(c)) {
                found[Bucket.THAI.ordinal()]++;
            } else if (isCyrillic(c)) {
                found[Bucket.CYRILLIC.ordinal()]++;
            } else if (isGeorgian(c)) {
                found[Bucket.GEORGIAN.ordinal()]++;
            } else if (isArmenian(c)) {
                found[Bucket.ARMENIAN.ordinal()]++;
            } else if (isGreek(c)) {
                found[Bucket.GREEK.ordinal()]++;
            } else if (isHebrew(c)) {
                found[Bucket.HEBREW.ordinal()]++;
            } else if (isArabic(c)) {
                found[Bucket.ARABIC.ordinal()]++;
            } else if (isEthiopic(c)) {
                found[Bucket.ETHIOPIC.ordinal()]++;
            } else if (isSyriac(c)) {
                found[Bucket.SYRIAC.ordinal()]++;
            } else if (isIndic(c)) {
                found[Bucket.INDIC.ordinal()]++;
            } else if (isLatin(c)) {
                found[Bucket.LATIN.ordinal()]++;
            } else if (Character.isLetter(c)) {
                found[Bucket.OTHER.ordinal()]++;
            }
        }
        return found;
    }

    /** Adds one line's counts into a running total. */
    public static void add(int[] total, int[] found) {
        for (int i = 0; i < found.length && i < total.length; i++) {
            total[i] += found[i];
        }
    }

    /**
     * The dominant script of counted text. Hangul and kana are settled against the Han
     * count first (Korean outweighs its Han+kana, hiragana settles Japanese even beside
     * kanji, katakana alone in Han text is a loanword); after that each remaining script
     * is a block of its own and wins on any count. Latin and everything else read OTHER.
     */
    public static Bucket classify(int[] found) {
        int han = found[Bucket.HAN.ordinal()];
        int kana = found[Bucket.KANA.ordinal()];
        int hangul = found[Bucket.HANGUL.ordinal()];
        if (hangul > 0 && hangul * 2 >= han + kana) {
            return Bucket.HANGUL;
        }
        if (kana > 0 && (han == 0 || found[HIRAGANA_INDEX] > 0
                || (kana >= MIN_KANA && kana * KANA_PER_HAN >= han))) {
            return Bucket.KANA;
        }
        if (han > 0) {
            return Bucket.HAN;
        }
        if (found[Bucket.THAI.ordinal()] > 0) {
            return Bucket.THAI;
        }
        if (found[Bucket.CYRILLIC.ordinal()] > 0) {
            return Bucket.CYRILLIC;
        }
        if (found[Bucket.GEORGIAN.ordinal()] > 0) {
            return Bucket.GEORGIAN;
        }
        if (found[Bucket.ARMENIAN.ordinal()] > 0) {
            return Bucket.ARMENIAN;
        }
        if (found[Bucket.GREEK.ordinal()] > 0) {
            return Bucket.GREEK;
        }
        if (found[Bucket.HEBREW.ordinal()] > 0) {
            return Bucket.HEBREW;
        }
        if (found[Bucket.ARABIC.ordinal()] > 0) {
            return Bucket.ARABIC;
        }
        if (found[Bucket.ETHIOPIC.ordinal()] > 0) {
            return Bucket.ETHIOPIC;
        }
        if (found[Bucket.SYRIAC.ordinal()] > 0) {
            return Bucket.SYRIAC;
        }
        return found[Bucket.INDIC.ordinal()] > 0 ? Bucket.INDIC : Bucket.OTHER;
    }

    /** Whether the text contains any code point of one of the given scripts. */
    public static boolean contains(@Nullable CharSequence text,
                                   Character.UnicodeScript... scripts) {
        if (text == null) {
            return false;
        }
        for (int i = 0; i < text.length(); ) {
            final int cp = Character.codePointAt(text, i);
            i += Character.charCount(cp);
            Character.UnicodeScript script = Character.UnicodeScript.of(cp);
            for (Character.UnicodeScript wanted : scripts) {
                if (script == wanted) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The blocks a modern lyric line is written with. */
    public static boolean isHan(char c) {
        return (c >= 0x4E00 && c <= 0x9FFF)
                || (c >= 0x3400 && c <= 0x4DBF)
                || (c >= 0xF900 && c <= 0xFAFF);
    }

    public static boolean isKana(char c) {
        return (c >= 0x3040 && c <= 0x309F)
                || (c >= 0x30A0 && c <= 0x30FF)
                || (c >= 0x31F0 && c <= 0x31FF);
    }

    public static boolean isHiragana(char c) {
        return (c >= 0x3041 && c <= 0x3096) || c == 0x309D || c == 0x309E;
    }

    public static boolean isHangul(char c) {
        return c >= 0xAC00 && c <= 0xD7A3;
    }

    /** Hangul syllables, jamo and compatibility jamo, which is every way Korean is spelled. */
    public static boolean isAnyHangul(char c) {
        return isHangul(c) || (c >= 0x1100 && c <= 0x11FF) || (c >= 0x3130 && c <= 0x318F);
    }

    public static boolean isGreek(char c) {
        return (c >= 0x0370 && c <= 0x03FF) || (c >= 0x1F00 && c <= 0x1FFF);
    }

    public static boolean isCyrillic(char c) {
        return (c >= 0x0400 && c <= 0x04FF) || (c >= 0x0500 && c <= 0x052F);
    }

    public static boolean isGeorgian(char c) {
        return (c >= 0x10A0 && c <= 0x10FF) || (c >= 0x1C90 && c <= 0x1CBF);
    }

    public static boolean isArmenian(char c) {
        return c >= 0x0530 && c <= 0x058F;
    }

    public static boolean isHebrew(char c) {
        return c >= 0x0590 && c <= 0x05FF;
    }

    public static boolean isArabic(char c) {
        return (c >= 0x0600 && c <= 0x06FF)
                || (c >= 0x0750 && c <= 0x077F)
                || (c >= 0x08A0 && c <= 0x08FF)
                || (c >= 0xFB50 && c <= 0xFDFF)
                || (c >= 0xFE70 && c <= 0xFEFF);
    }

    public static boolean isEthiopic(char c) {
        return (c >= 0x1200 && c <= 0x137F)
                || (c >= 0x1380 && c <= 0x139F)
                || (c >= 0x2D80 && c <= 0x2DDF)
                || (c >= 0xAB00 && c <= 0xAB2F);
    }

    public static boolean isSyriac(char c) {
        return c >= 0x0700 && c <= 0x074F;
    }

    /** The nine Indic scripts CLDR romanizes through InterIndic. */
    public static boolean isIndic(char c) {
        Character.UnicodeScript script = Character.UnicodeScript.of(c);
        return script == Character.UnicodeScript.DEVANAGARI
                || script == Character.UnicodeScript.BENGALI
                || script == Character.UnicodeScript.GUJARATI
                || script == Character.UnicodeScript.GURMUKHI
                || script == Character.UnicodeScript.KANNADA
                || script == Character.UnicodeScript.MALAYALAM
                || script == Character.UnicodeScript.ORIYA
                || script == Character.UnicodeScript.TAMIL
                || script == Character.UnicodeScript.TELUGU;
    }

    public static boolean isLatin(char c) {
        return (c >= 0x0041 && c <= 0x005A)
                || (c >= 0x0061 && c <= 0x007A)
                || (c >= 0x00C0 && c <= 0x024F)
                || (c >= 0x1E00 && c <= 0x1EFF)
                // Full-width spellings, which a Japanese lyric uses for a title.
                || (c >= 0xFF21 && c <= 0xFF3A)
                || (c >= 0xFF41 && c <= 0xFF5A);
    }

    public static boolean isThai(char c) {
        return c >= 0x0E00 && c <= 0x0E7F;
    }

    public static boolean isLao(char c) {
        return c >= 0x0E80 && c <= 0x0EFF;
    }

    public static boolean isMyanmar(char c) {
        return c >= 0x1000 && c <= 0x109F;
    }

    public static boolean isKhmer(char c) {
        return c >= 0x1780 && c <= 0x17FF;
    }

    public static boolean isTibetan(char c) {
        return c >= 0x0F00 && c <= 0x0FFF;
    }
}
