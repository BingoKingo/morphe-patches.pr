/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.music.patches.lyrics.romanizers;

import androidx.annotation.Nullable;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;

/**
 * Aligns a provider's reading to the written slots of a line without inventing boundaries.
 *
 * <p>The reading is treated as a stream of language-sized reading atoms. Space is only a weak
 * hint: atoms may be grouped into one slot or one token may be split across slots, but only when
 * the slot's known reading guide confirms the split. A slot without a guide may only consume one
 * whole token or one atom, so an unverifiable packed reading is rejected instead of guessed.
 *
 * <p>The returned chunks are slices of the original reading. The aligner does not use settings,
 * dictionaries, caches, threads or I/O; callers supply any guides they already have.
 */
public final class ReadingAligner {

    private static final int MAX_SLOTS = 512;
    private static final int MAX_TOKENS = 1024;
    private static final int MAX_ATOMS = 2048;
    private static final int MAX_READING_CHARS = 16384;
    private static final int MAX_CELLS = 1_000_000;
    private static final int MAX_ATOMS_PER_GROUP = 64;
    private static final double UNREACHABLE = 1e9;
    private static final double EPSILON = 1e-9;

    private ReadingAligner() {
    }

    /**
     * The chunks for each written slot, or empty for punctuation and Latin slots, plus a coarse
     * confidence in [0, 1]. The array has one entry per supplied word.
     */
    public record Result(String[] chunks, boolean[] trailingSpaces, double confidence) {
    }

    /**
     * @param reading    the provider's whole-line reading
     * @param ownWords   the written words/syllables, in order
     * @param isLatinWord which slots are already Latin and therefore need no displayed reading
     * @param guides     the expected reading of each slot where known, or null/empty
     * @return null when the reading cannot be aligned without guessing
     */
    @Nullable
    public static Result align(@Nullable String reading,
                               @Nullable String[] ownWords,
                               @Nullable boolean[] isLatinWord,
                               @Nullable List<String> guides) {
        if (reading == null || reading.isEmpty()
                || ownWords == null || ownWords.length == 0
                || ownWords.length > MAX_SLOTS
                || reading.length() > MAX_READING_CHARS) {
            return null;
        }

        List<Token> tokens = tokenize(reading);
        if (tokens == null || tokens.isEmpty()) {
            return null;
        }

        boolean[] latin = latinFlags(ownWords, isLatinWord);
        List<Slot> slots = buildSlots(ownWords, latin, guides);
        if (slots.isEmpty()) {
            return null;
        }

        boolean[] tokenMatchesLatin = new boolean[tokens.size()];
        boolean anyLatin = false;
        for (Slot slot : slots) {
            if (slot.latin) {
                anyLatin = true;
                break;
            }
        }
        if (anyLatin) {
            for (int t = 0; t < tokens.size(); t++) {
                String tokenNorm = normalizeForMatch(tokens.get(t).raw);
                for (Slot slot : slots) {
                    if (slot.latin && !slot.wordNorm.isEmpty() && slot.wordNorm.equals(tokenNorm)) {
                        tokenMatchesLatin[t] = true;
                        break;
                    }
                }
            }
        }

        List<Result> accepted = new ArrayList<>();
        for (Profile profile : candidateProfiles(ownWords)) {
            List<Atom> atoms = atomize(reading, tokens, profile, tokenMatchesLatin);
            if (atoms == null || atoms.isEmpty()) {
                continue;
            }
            Result result = alignWithProfile(reading, tokens, slots, atoms, ownWords.length);
            if (result != null) {
                accepted.add(result);
            }
        }

        if (accepted.isEmpty()) {
            return null;
        }
        Result first = accepted.get(0);
        for (int i = 1; i < accepted.size(); i++) {
            if (!sameChunks(first.chunks(), accepted.get(i).chunks())
                    || !java.util.Arrays.equals(first.trailingSpaces(), accepted.get(i).trailingSpaces())) {
                return null;
            }
        }
        return first;
    }

    private static boolean[] latinFlags(String[] ownWords, @Nullable boolean[] supplied) {
        boolean[] latin = new boolean[ownWords.length];
        if (supplied != null && supplied.length == ownWords.length) {
            System.arraycopy(supplied, 0, latin, 0, supplied.length);
            return latin;
        }
        for (int i = 0; i < ownWords.length; i++) {
            latin[i] = isLatinWord(ownWords[i]);
        }
        return latin;
    }

    private static boolean sameChunks(String[] a, String[] b) {
        if (a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) {
            if (!a[i].equals(b[i])) return false;
        }
        return true;
    }

    private enum Profile {
        JAPANESE, KOREAN, MANDARIN, GENERIC
    }

    private static List<Profile> candidateProfiles(String[] ownWords) {
        boolean kana = false;
        boolean hangul = false;
        boolean han = false;
        for (String word : ownWords) {
            if (word == null) continue;
            for (int i = 0; i < word.length(); ) {
                int cp = word.codePointAt(i);
                i += Character.charCount(cp);
                Character.UnicodeScript script = Character.UnicodeScript.of(cp);
                if (script == Character.UnicodeScript.HIRAGANA
                        || script == Character.UnicodeScript.KATAKANA) {
                    kana = true;
                } else if (script == Character.UnicodeScript.HANGUL) {
                    hangul = true;
                } else if (script == Character.UnicodeScript.HAN) {
                    han = true;
                }
            }
        }
        if (kana) return List.of(Profile.JAPANESE);
        if (hangul) return List.of(Profile.KOREAN);
        if (han) return List.of(Profile.MANDARIN);
        return List.of(Profile.GENERIC);
    }

    private static final class Token {
        final int start;
        final int end;
        final String raw;
        final boolean hasSpaceAfter;

        Token(int start, int end, String raw, boolean hasSpaceAfter) {
            this.start = start;
            this.end = end;
            this.raw = raw;
            this.hasSpaceAfter = hasSpaceAfter;
        }
    }

    @Nullable
    private static List<Token> tokenize(String reading) {
        List<Token> tokens = new ArrayList<>();
        int at = 0;
        while (at < reading.length()) {
            int cp = reading.codePointAt(at);
            if (isSeparator(cp)) {
                at += Character.charCount(cp);
                continue;
            }
            int start = at;
            while (at < reading.length()) {
                cp = reading.codePointAt(at);
                if (isSeparator(cp)) break;
                at += Character.charCount(cp);
            }
            int end = at;
            String raw = reading.substring(start, end);
            if (!hasSpokenChar(raw)) {
                continue;
            }
            boolean spaceAfter = at < reading.length()
                    && isSeparator(reading.codePointAt(at));
            tokens.add(new Token(start, end, raw, spaceAfter));
            if (tokens.size() > MAX_TOKENS) {
                return null;
            }
        }
        return tokens;
    }

    private static final class Slot {
        final int wordIndex;
        final boolean latin;
        final String wordNorm;
        final String guideNorm;
        final int units;

        Slot(int wordIndex, boolean latin, String wordNorm, String guideNorm, int units) {
            this.wordIndex = wordIndex;
            this.latin = latin;
            this.wordNorm = wordNorm;
            this.guideNorm = guideNorm;
            this.units = units;
        }
    }

    private static List<Slot> buildSlots(String[] ownWords, boolean[] latin, @Nullable List<String> guides) {
        List<Slot> slots = new ArrayList<>();
        for (int i = 0; i < ownWords.length; i++) {
            String word = ownWords[i];
            if (word == null || !hasSpokenChar(word)) {
                continue;
            }
            String guide = guides != null && i < guides.size() && guides.get(i) != null
                    ? guides.get(i) : "";
            String guideNorm = normalizeForMatch(guide);
            if (!isLatinReadingGuide(guideNorm)) {
                guideNorm = "";
            }
            slots.add(new Slot(i, latin[i], normalizeForMatch(word), guideNorm,
                    spokenCodePointCount(word)));
        }
        return slots;
    }

    private static final class Atom {
        final int start;
        final int end;
        final int tokenIndex;
        final boolean firstInToken;
        final boolean lastInToken;
        final boolean tokenMatchesLatin;
        final String norm;
        final int weight;

        Atom(int start, int end, int tokenIndex, boolean firstInToken, boolean lastInToken,
             boolean tokenMatchesLatin, String norm, int weight) {
            this.start = start;
            this.end = end;
            this.tokenIndex = tokenIndex;
            this.firstInToken = firstInToken;
            this.lastInToken = lastInToken;
            this.tokenMatchesLatin = tokenMatchesLatin;
            this.norm = norm;
            this.weight = weight;
        }
    }

    @Nullable
    private static List<Atom> atomize(String reading, List<Token> tokens, Profile profile,
                                      boolean[] tokenMatchesLatin) {
        List<Atom> atoms = new ArrayList<>();
        for (int t = 0; t < tokens.size(); t++) {
            Token token = tokens.get(t);
            int coreStart = token.start;
            int coreEnd = token.end;
            while (coreStart < coreEnd) {
                int cp = reading.codePointAt(coreStart);
                if (hasSpokenCodePoint(cp)) break;
                coreStart += Character.charCount(cp);
            }
            while (coreEnd > coreStart) {
                int cp = reading.codePointBefore(coreEnd);
                if (hasSpokenCodePoint(cp) || isMark(cp)) break;
                coreEnd -= Character.charCount(cp);
            }
            if (coreStart >= coreEnd) {
                continue;
            }
            String core = reading.substring(coreStart, coreEnd);
            List<String> segments = segment(core, profile);
            if (segments.isEmpty() || !join(segments).equals(core)) {
                segments = List.of(core);
            }

            int cursor = coreStart;
            for (int i = 0; i < segments.size(); i++) {
                String segment = segments.get(i);
                if (segment.isEmpty()) continue;
                if (cursor + segment.length() > coreEnd
                        || !reading.regionMatches(cursor, segment, 0, segment.length())) {
                    segments = List.of(core);
                    break;
                }
                cursor += segment.length();
            }
            if (cursor != coreEnd && segments.size() > 0) {
                // A segmenter that changed the text is not usable for lossless offsets.
                segments = List.of(core);
            }

            int segmentCursor = coreStart;
            for (int i = 0; i < segments.size(); i++) {
                String segment = segments.get(i);
                int segStart = i == 0 ? token.start : segmentCursor;
                int segEnd = i == segments.size() - 1 ? token.end : segmentCursor + segment.length();
                String norm = normalizeForMatch(segment);
                if (norm.isEmpty()) {
                    segmentCursor += segment.length();
                    continue;
                }
                atoms.add(new Atom(segStart, segEnd, t, i == 0, i == segments.size() - 1,
                        tokenMatchesLatin[t], norm,
                        profile == Profile.JAPANESE ? japaneseWeight(norm) : 1));
                if (atoms.size() > MAX_ATOMS) {
                    return null;
                }
                segmentCursor += segment.length();
            }
        }
        return atoms;
    }

    private static List<String> segment(String core, Profile profile) {
        return switch (profile) {
            case JAPANESE -> JapaneseMoraSplitter.splitMorasRaw(core);
            case KOREAN -> KoreanReadingAligner.segmentKoreanRomanSyllables(core);
            case MANDARIN -> LocalRomanizer.splitPinyin(core);
            case GENERIC -> List.of(core);
        };
    }

    private static boolean isLatinReadingGuide(String normalizedGuide) {
        if (normalizedGuide.isEmpty()) return false;
        for (int i = 0; i < normalizedGuide.length(); ) {
            int cp = normalizedGuide.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isDigit(cp)) continue;
            if (cp == 'ü') continue;
            if (Character.UnicodeScript.of(cp) != Character.UnicodeScript.LATIN) return false;
        }
        return true;
    }

    private static String join(List<String> parts) {
        StringBuilder out = new StringBuilder();
        for (String part : parts) {
            if (part != null) out.append(part);
        }
        return out.toString();
    }

    @Nullable
    private static Result alignWithProfile(String reading, List<Token> tokens, List<Slot> slots,
                                           List<Atom> atoms, int wordCount) {
        final int slotCount = slots.size();
        final int atomCount = atoms.size();
        if (slotCount == 0 || atomCount == 0
                || (long) (slotCount + 1) * (atomCount + 1) > MAX_CELLS) {
            return null;
        }

        double[][] cost = new double[slotCount + 1][atomCount + 1];
        int[][] previousAtom = new int[slotCount + 1][atomCount + 1];
        boolean[][] ambiguous = new boolean[slotCount + 1][atomCount + 1];
        for (int s = 0; s <= slotCount; s++) {
            for (int a = 0; a <= atomCount; a++) {
                cost[s][a] = UNREACHABLE;
                previousAtom[s][a] = -1;
            }
        }
        cost[0][0] = 0.0;
        boolean[] internalTrusted = internalTrustedCuts(slots, atoms);

        boolean[] tokenAnchored = new boolean[tokens.size()];
        for (int i = 0; i < internalTrusted.length; i++) {
            if (internalTrusted[i] && i > 0 && i < atoms.size()
                    && atoms.get(i - 1).tokenIndex == atoms.get(i).tokenIndex) {
                tokenAnchored[atoms.get(i).tokenIndex] = true;
            }
        }

        for (int s = 0; s < slotCount; s++) {
            Slot slot = slots.get(s);
            for (int a = 0; a <= atomCount; a++) {
                double base = cost[s][a];
                if (base >= UNREACHABLE * 0.5) continue;

                if (slot.latin) {
                    update(cost, previousAtom, ambiguous, s + 1, a, base, a,
                            ambiguous[s][a]);
                }

                if (slot.guideNorm.isEmpty()) {
                    if (a >= atomCount) continue;
                    int maxB;
                    if (atoms.get(a).firstInToken) {
                        maxB = Math.min(atomCount, a + MAX_ATOMS_PER_GROUP);
                    } else {
                        maxB = Math.min(atomCount, tokenEnd(atoms, a));
                    }
                    StringBuilder range = new StringBuilder();
                    for (int b = a + 1; b <= maxB; b++) {
                        range.append(atoms.get(b - 1).norm);
                        double transition = transitionCost(slot, atoms, a, b, range.toString(),
                                tokens, internalTrusted, tokenAnchored);
                        if (transition >= UNREACHABLE * 0.5) continue;
                        update(cost, previousAtom, ambiguous, s + 1, b,
                                base + transition, a, ambiguous[s][a]);
                    }
                    continue;
                }

                final int guideLength = slot.guideNorm.length();
                int maxB = Math.min(atomCount, a + Math.min(MAX_ATOMS_PER_GROUP,
                        Math.max(2, guideLength + 4)));
                StringBuilder range = new StringBuilder();
                for (int b = a + 1; b <= maxB; b++) {
                    range.append(atoms.get(b - 1).norm);
                    double transition = transitionCost(slot, atoms, a, b, range.toString(),
                            tokens, internalTrusted, tokenAnchored);
                    if (transition >= UNREACHABLE * 0.5) continue;
                    update(cost, previousAtom, ambiguous, s + 1, b,
                            base + transition, a, ambiguous[s][a]);
                }
            }
        }

        if (cost[slotCount][atomCount] >= UNREACHABLE * 0.5) {
            return null;
        }
        if (ambiguous[slotCount][atomCount]) {
            return null;
        }

        int[][] ranges = new int[slotCount][];
        int s = slotCount;
        int a = atomCount;
        while (s > 0) {
            int prev = previousAtom[s][a];
            if (prev < 0) return null;
            ranges[s - 1] = new int[]{prev, a};
            a = prev;
            s--;
        }
        if (a != 0) return null;

        String[] chunks = new String[wordCount];
        boolean[] trailingSpaces = new boolean[wordCount];
        for (int i = 0; i < chunks.length; i++) chunks[i] = "";
        double totalGuideChars = 0;
        double totalEdit = 0;
        for (int slotIndex = 0; slotIndex < slotCount; slotIndex++) {
            Slot slot = slots.get(slotIndex);
            int[] range = ranges[slotIndex];
            if (range == null || range[1] <= range[0]) {
                if (!slot.latin) return null;
                continue;
            }
            if (slot.latin) {
                String rangeNorm = rangeNorm(atoms, range[0], range[1]);
                if (!rangeNorm.equals(slot.wordNorm)) return null;
                continue;
            }
            String raw = reading.substring(atoms.get(range[0]).start, atoms.get(range[1] - 1).end);
            raw = stripWhitespace(raw);
            if (raw.isEmpty()) return null;
            String norm = rangeNorm(atoms, range[0], range[1]);
            if (!slot.guideNorm.isEmpty()) {
                int edits = levenshtein(norm, slot.guideNorm);
                if (edits > allowedEdits(slot.guideNorm)) return null;
                totalEdit += edits;
                totalGuideChars += slot.guideNorm.length();
            }
            if (!slot.guideNorm.isEmpty()) {
                // A guide without a matching normalized shape has already been rejected above.
            }
            if (atoms.get(range[1] - 1).lastInToken) {
                Token token = tokens.get(atoms.get(range[1] - 1).tokenIndex);
                if (token.hasSpaceAfter) {
                    trailingSpaces[slot.wordIndex] = true;
                }
            }
            chunks[slot.wordIndex] = raw;
        }

        if (totalGuideChars > 0) {
            double maxTotalEdits = Math.max(1.0, Math.floor(totalGuideChars / 5.0));
            if (totalEdit > maxTotalEdits) return null;
        }
        double confidence = totalGuideChars == 0
                ? 1.0
                : clamp01(1.0 - totalEdit / totalGuideChars);
        return new Result(chunks, trailingSpaces, confidence);
    }

    private static void update(double[][] cost, int[][] previousAtom, boolean[][] ambiguous,
                               int s, int a, double candidate, int prevAtom,
                               boolean inheritedAmbiguous) {
        double current = cost[s][a];
        if (candidate + EPSILON < current) {
            cost[s][a] = candidate;
            previousAtom[s][a] = prevAtom;
            ambiguous[s][a] = inheritedAmbiguous;
        } else if (Math.abs(candidate - current) <= EPSILON) {
            ambiguous[s][a] = true;
        }
    }

    private static double transitionCost(Slot slot, List<Atom> atoms, int from, int to,
                                         String rangeNorm, List<Token> tokens,
                                         boolean[] internalTrusted, boolean[] tokenAnchored) {
        if (rangeNorm.isEmpty() || from >= to) return UNREACHABLE;
        if (slot.latin) {
            return rangeNorm.equals(slot.wordNorm) ? 0.0 : UNREACHABLE;
        }
        for (int i = from; i < to; i++) {
            if (atoms.get(i).tokenMatchesLatin) {
                return UNREACHABLE;
            }
        }
        if (!slot.guideNorm.isEmpty()) {
            int edits = levenshtein(rangeNorm, slot.guideNorm);
            if (edits > allowedEdits(slot.guideNorm)) {
                return UNREACHABLE;
            }
            return edits;
        }
        if (to == from + 1) {
            return 0.0;
        }
        if (isWholeSingleToken(atoms, from, to)) {
            return 0.0;
        }
        if (atoms.get(from).firstInToken && atoms.get(to - 1).lastInToken && to - from > 1) {
            int weight = 0;
            for (int i = from; i < to; i++) weight += atoms.get(i).weight;
            double difference = weight - slot.units;
            return 0.01 * difference * difference;
        }
        // A token with an anchored split can have its remaining unguided segment distributed
        // across slots using its reading weight (for example a kanji stem before ruby okurigana).
        if (atoms.get(from).tokenIndex == atoms.get(to - 1).tokenIndex) {
            int token = atoms.get(from).tokenIndex;
            if (tokenAnchored[token]) {
                if (from > 0 && atoms.get(from - 1).tokenIndex == token && internalTrusted[from]) {
                    // Starts at an anchored cut.
                }
                boolean crossesAnchor = false;
                for (int cut = from + 1; cut < to; cut++) {
                    if (internalTrusted[cut]) {
                        crossesAnchor = true;
                        break;
                    }
                }
                boolean startsAtAnchor = from == 0
                        || atoms.get(from - 1).tokenIndex != token
                        || internalTrusted[from];
                boolean endsAtAnchor = to == atoms.size()
                        || atoms.get(to).tokenIndex != token
                        || internalTrusted[to];
                if (!crossesAnchor && (startsAtAnchor || endsAtAnchor)) {
                    int weight = 0;
                    for (int i = from; i < to; i++) weight += atoms.get(i).weight;
                    double difference = weight - slot.units;
                    return 0.01 * difference * difference;
                }
            }
        }
        return UNREACHABLE;
    }

    private static boolean[] internalTrustedCuts(List<Slot> slots, List<Atom> atoms) {
        boolean[] trusted = new boolean[atoms.size() + 1];
        int at = 0;
        while (at < atoms.size()) {
            int token = atoms.get(at).tokenIndex;
            int end = at;
            while (end < atoms.size() && atoms.get(end).tokenIndex == token) end++;
            if (end - at > 1) {
                StringBuilder prefix = new StringBuilder();
                for (int cut = at + 1; cut < end; cut++) {
                    prefix.append(atoms.get(cut - 1).norm);
                    String prefixNorm = prefix.toString();
                    StringBuilder suffix = new StringBuilder();
                    for (int i = cut; i < end; i++) suffix.append(atoms.get(i).norm);
                    String suffixNorm = suffix.toString();
                    for (Slot slot : slots) {
                        if (slot.latin || slot.guideNorm.isEmpty()) continue;
                        int allowed = allowedEdits(slot.guideNorm);
                        if (levenshtein(prefixNorm, slot.guideNorm) <= allowed
                                || levenshtein(suffixNorm, slot.guideNorm) <= allowed) {
                            trusted[cut] = true;
                            break;
                        }
                    }
                }
            }
            at = end;
        }
        return trusted;
    }

    private static int japaneseWeight(String norm) {
        int vowels = 0;
        for (int i = 0; i < norm.length(); i++) {
            char c = norm.charAt(i);
            if (c == 'a' || c == 'e' || c == 'i' || c == 'o' || c == 'u') {
                vowels++;
            }
        }
        return Math.max(1, vowels);
    }

    private static int spokenCodePointCount(String text) {
        int count = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (hasSpokenCodePoint(cp)) count++;
        }
        return Math.max(1, count);
    }

    private static int tokenEnd(List<Atom> atoms, int from) {
        int token = atoms.get(from).tokenIndex;
        int end = from;
        while (end < atoms.size() && atoms.get(end).tokenIndex == token) end++;
        return end;
    }

    private static boolean isWholeSingleToken(List<Atom> atoms, int from, int to) {
        return from < to
                && atoms.get(from).firstInToken
                && atoms.get(to - 1).lastInToken
                && atoms.get(from).tokenIndex == atoms.get(to - 1).tokenIndex;
    }

    private static String rangeNorm(List<Atom> atoms, int from, int to) {
        StringBuilder out = new StringBuilder();
        for (int i = from; i < to; i++) {
            out.append(atoms.get(i).norm);
        }
        return out.toString();
    }

    private static int allowedEdits(String guideNorm) {
        int len = guideNorm.length();
        if (len <= 2) return 0;
        if (len <= 6) return 1;
        return 2;
    }

    private static double clamp01(double value) {
        return Math.max(0.0, Math.min(1.0, value));
    }

    /** The normalized comparison form, without changing the text used for output. */
    static String normalizeForMatch(@Nullable String text) {
        if (text == null || text.isEmpty()) return "";
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (isMark(cp)) continue;
            if (cp == 'ü' || cp == 'Ü') {
                out.append('ü');
                continue;
            }
            if (cp == 'ǖ' || cp == 'ǘ' || cp == 'ǚ' || cp == 'ǜ') {
                out.append('ü');
                continue;
            }
            Character.UnicodeScript script = Character.UnicodeScript.of(cp);
            if (script == Character.UnicodeScript.LATIN) {
                String decomposed = Normalizer.normalize(new String(Character.toChars(cp)),
                        Normalizer.Form.NFD);
                for (int j = 0; j < decomposed.length(); ) {
                    int dcp = decomposed.codePointAt(j);
                    j += Character.charCount(dcp);
                    if (isMark(dcp)) continue;
                    if (Character.isLetterOrDigit(dcp)) {
                        out.appendCodePoint(Character.toLowerCase(dcp));
                    }
                }
            } else if (Character.isLetterOrDigit(cp)) {
                out.appendCodePoint(Character.toLowerCase(cp));
            }
        }
        return out.toString();
    }

    private static int levenshtein(String a, String b) {
        int n = a.length();
        int m = b.length();
        if (n == 0) return m;
        if (m == 0) return n;
        int[] previous = new int[m + 1];
        int[] current = new int[m + 1];
        for (int j = 0; j <= m; j++) previous[j] = j;
        for (int i = 1; i <= n; i++) {
            current[0] = i;
            char ca = a.charAt(i - 1);
            for (int j = 1; j <= m; j++) {
                int substitution = ca == b.charAt(j - 1) ? 0 : 1;
                current[j] = Math.min(Math.min(current[j - 1] + 1, previous[j] + 1),
                        previous[j - 1] + substitution);
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[m];
    }

    private static String stripWhitespace(String text) {
        int start = 0;
        int end = text.length();
        while (start < end) {
            int cp = text.codePointAt(start);
            if (!isSeparator(cp)) break;
            start += Character.charCount(cp);
        }
        while (end > start) {
            int cp = text.codePointBefore(end);
            if (!isSeparator(cp)) break;
            end -= Character.charCount(cp);
        }
        return text.substring(start, end);
    }

    private static boolean isSeparator(int cp) {
        return Character.isWhitespace(cp) || Character.isSpaceChar(cp);
    }

    private static boolean isMark(int cp) {
        int type = Character.getType(cp);
        return type == Character.NON_SPACING_MARK
                || type == Character.COMBINING_SPACING_MARK
                || type == Character.ENCLOSING_MARK;
    }

    private static boolean hasSpokenChar(@Nullable String text) {
        if (text == null || text.isEmpty()) return false;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (hasSpokenCodePoint(cp)) return true;
        }
        return false;
    }

    private static boolean hasSpokenCodePoint(int cp) {
        return Character.isLetterOrDigit(cp);
    }

    private static boolean isLatinWord(@Nullable String word) {
        if (word == null || word.isEmpty()) return false;
        boolean hasLetter = false;
        for (int i = 0; i < word.length(); ) {
            int cp = word.codePointAt(i);
            i += Character.charCount(cp);
            int type = Character.getType(cp);
            if (type == Character.DASH_PUNCTUATION || type == Character.START_PUNCTUATION
                    || type == Character.END_PUNCTUATION || type == Character.CONNECTOR_PUNCTUATION
                    || type == Character.OTHER_PUNCTUATION || type == Character.MATH_SYMBOL
                    || type == Character.CURRENCY_SYMBOL || type == Character.MODIFIER_SYMBOL
                    || type == Character.OTHER_SYMBOL || isSeparator(cp) || isMark(cp)) {
                continue;
            }
            if (Character.isLetter(cp)) {
                hasLetter = true;
                Character.UnicodeScript script = Character.UnicodeScript.of(cp);
                if (script != Character.UnicodeScript.LATIN
                        && script != Character.UnicodeScript.COMMON
                        && script != Character.UnicodeScript.INHERITED) {
                    return false;
                }
            } else if (Character.isDigit(cp)) {
                hasLetter = true;
            } else {
                return false;
            }
        }
        return hasLetter;
    }
}
