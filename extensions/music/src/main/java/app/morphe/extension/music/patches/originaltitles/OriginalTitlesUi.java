/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to Morphe contributions.
 */

package app.morphe.extension.music.patches.originaltitles;

import android.text.SpannableString;
import android.text.Spanned;
import android.view.View;
import android.widget.TextView;

import androidx.annotation.Nullable;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import app.morphe.extension.music.patches.lyrics.session.MiniplayerLyrics;
import app.morphe.extension.music.settings.Settings;
import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.ResourceType;
import app.morphe.extension.shared.ResourceUtils;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.ui.AfterTextChanged;

/** Rewrites the visible title and artist texts when their original metadata is known. */
@SuppressWarnings("unused")
public final class OriginalTitlesUi {

    private static final Map<TextView, Target> targets = new WeakHashMap<>();
    private static final List<WeakReference<OriginalTitlesView>> playerViews = new ArrayList<>();

    private record Target(boolean title, boolean miniplayer) {
    }

    private OriginalTitlesUi() {
    }

    public static void register(@Nullable TextView view, boolean title, boolean miniplayer) {
        if (view == null) return;
        synchronized (targets) {
            if (targets.containsKey(view)) return;
            targets.put(view, new Target(title, miniplayer));
        }
        view.addTextChangedListener((AfterTextChanged) text -> rewrite(view));
        rewrite(view);
    }

    static void addPlayerView(OriginalTitlesView view) {
        synchronized (playerViews) {
            playerViews.removeIf(ref -> ref.get() == null);
            playerViews.add(new WeakReference<>(view));
        }
    }

    public static void refreshAll() {
        List<TextView> copy;
        synchronized (targets) {
            copy = new ArrayList<>(targets.keySet());
        }
        for (TextView view : copy) rewrite(view);
    }

    private static void rewrite(TextView view) {
        try {
            if (!Settings.RESTORE_ORIGINAL_RELEASE_NAMES.get()
                    && !Settings.RESTORE_ORIGINAL_TITLES.get()) {
                return;
            }
            Target target;
            synchronized (targets) {
                target = targets.get(view);
            }
            if (target == null) return;
            if (target.miniplayer() && MiniplayerLyrics.isMirrored()) return;
            CharSequence current = view.getText();
            if (current == null || current.length() == 0) return;
            String text = current.toString();
            String replaced = target.title()
                    ? ResponseTextRewriter.rewriteTextWithSegments(text)
                    : ResponseTextRewriter.rewriteText(text);
            if (replaced == null || replaced.equals(text)) return;
            // Avoid notifying the watcher recursively while setting the replacement.
            synchronized (targets) {
                if (!targets.containsKey(view)) return;
            }
            view.setText(withPreservedSpans(current, replaced));
        } catch (Exception ex) {
            Logger.printException(() -> "OriginalTitlesUi.rewrite failure", ex);
        }
    }

    private static final Pattern SPAN_SEGMENT_SEPARATOR =
            Pattern.compile("\\s*(?:[\\u2022\\u00b7,/]|&)\\s*");

    /**
     * Replaces the text without dropping its spans. {@code setText(String)} would turn the
     * spanned artist line into plain text and lose the clickable artist links, so every span
     * (most importantly {@code ClickableSpan}s) is remapped onto the replacement text.
     */
    private static CharSequence withPreservedSpans(CharSequence current, String replaced) {
        if (!(current instanceof Spanned spanned) || replaced.isEmpty()) {
            return replaced;
        }
        Object[] spans = spanned.getSpans(0, current.length(), Object.class);
        if (spans.length == 0) return replaced;
        Arrays.sort(spans, Comparator.comparingInt(
                span -> spanned.getSpanStart(span)));
        SpannableString result = new SpannableString(replaced);
        int cursor = 0;
        for (Object span : spans) {
            int start = spanned.getSpanStart(span);
            int end = spanned.getSpanEnd(span);
            if (start < 0 || end <= start) continue;
            int[] range = mapSpanRange(current.toString(), replaced, start, end, cursor);
            if (range[1] <= range[0]) continue;
            result.setSpan(span, range[0], range[1], spanned.getSpanFlags(span));
            cursor = Math.max(cursor, range[1]);
        }
        return result;
    }

    private static int[] mapSpanRange(String text, String replaced, int start, int end, int cursor) {
        if (start == 0 && end == text.length()) {
            return new int[]{0, replaced.length()};
        }
        String spanText = text.substring(start, end);
        int leading = leadingWhitespace(spanText);
        int trailing = trailingWhitespace(spanText);
        String trimmed = spanText.substring(leading, spanText.length() - trailing);
        if (!trimmed.isEmpty()) {
            String candidate = ResponseTextRewriter.rewriteText(trimmed);
            if (candidate == null) {
                candidate = ResponseTextRewriter.rewriteTextWithSegments(trimmed);
            }
            if (candidate != null) {
                int index = replaced.indexOf(candidate, Math.max(0, cursor));
                if (index < 0) index = replaced.indexOf(candidate);
                if (index >= 0) {
                    return new int[]{index + leading, index + candidate.length() + leading};
                }
            }
            int index = replaced.indexOf(trimmed, Math.max(0, cursor));
            if (index < 0) index = replaced.indexOf(trimmed);
            if (index >= 0) {
                return new int[]{index, index + trimmed.length()};
            }
        }
        List<int[]> oldSegments = segmentRanges(text);
        List<int[]> newSegments = segmentRanges(replaced);
        if (!oldSegments.isEmpty() && oldSegments.size() == newSegments.size()) {
            int first = -1;
            int last = -1;
            for (int i = 0; i < oldSegments.size(); i++) {
                int[] segment = oldSegments.get(i);
                if (segment[1] < start || segment[0] > end) continue;
                if (first < 0) first = i;
                last = i;
            }
            if (first >= 0) {
                int[] firstSegment = oldSegments.get(first);
                int[] newFirstSegment = newSegments.get(first);
                int[] lastSegment = oldSegments.get(last);
                int[] newLastSegment = newSegments.get(last);
                int newStart = start <= firstSegment[0]
                        ? newFirstSegment[0]
                        : newFirstSegment[0] + Math.min(start - firstSegment[0],
                                newFirstSegment[1] - newFirstSegment[0]);
                int newEnd = end >= lastSegment[1]
                        ? newLastSegment[1]
                        : newLastSegment[0] + Math.min(end - lastSegment[0],
                                newLastSegment[1] - newLastSegment[0]);
                newStart = clamp(newStart, 0, replaced.length());
                newEnd = clamp(newEnd, newStart, replaced.length());
                if (newEnd == newStart && newStart < replaced.length()) {
                    newEnd = newStart + 1;
                }
                return new int[]{newStart, newEnd};
            }
        }
        int newStart = text.isEmpty() ? 0
                : clamp((int) Math.round((double) start / text.length() * replaced.length()),
                        0, replaced.length());
        int newEnd = text.isEmpty() ? 0
                : clamp((int) Math.round((double) end / text.length() * replaced.length()),
                        newStart, replaced.length());
        if (newEnd == newStart && newStart < replaced.length()) newEnd = newStart + 1;
        return new int[]{newStart, newEnd};
    }

    private static List<int[]> segmentRanges(String text) {
        List<int[]> segments = new ArrayList<>();
        Matcher matcher = SPAN_SEGMENT_SEPARATOR.matcher(text);
        int last = 0;
        while (matcher.find()) {
            if (matcher.start() >= last) segments.add(new int[]{last, matcher.start()});
            last = matcher.end();
        }
        segments.add(new int[]{last, text.length()});
        return segments;
    }

    private static int leadingWhitespace(String text) {
        int index = 0;
        while (index < text.length() && Character.isWhitespace(text.charAt(index))) index++;
        return index;
    }

    private static int trailingWhitespace(String text) {
        int index = text.length();
        while (index > 0 && Character.isWhitespace(text.charAt(index - 1))) index--;
        return index;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    /** Injection point for the miniplayer constructor. */
    public static void onMiniplayerViewCreated(@Nullable View root) {
        try {
            if (root == null) return;
            int titleId = ResourceUtils.getIdentifier(ResourceType.ID, "mini_player_title");
            int subtitleId = ResourceUtils.getIdentifier(ResourceType.ID, "mini_player_subtitle");
            View title = titleId == 0 ? null : root.findViewById(titleId);
            View subtitle = subtitleId == 0 ? null : root.findViewById(subtitleId);
            if (title instanceof TextView) register((TextView) title, true, true);
            if (subtitle instanceof TextView) register((TextView) subtitle, true, true);
            Logger.printDebug(() -> "OriginalTitlesUi attached to miniplayer");
        } catch (Exception ex) {
            Logger.printException(() -> "onMiniplayerViewCreated failure", ex);
        }
    }

    /** Injection point for the main player title/artist container. */
    public static void onPlayerViewAttached(@Nullable View title, @Nullable View artist) {
        if (title instanceof TextView) register((TextView) title, true, false);
        if (artist instanceof TextView) register((TextView) artist, false, false);
        if (title != null || artist != null) {
            Logger.printDebug(() -> "OriginalTitlesUi attached to player title/artist");
        }
    }
}
