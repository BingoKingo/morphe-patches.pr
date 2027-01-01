/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to Morphe contributions.
 */

package app.morphe.extension.music.patches.originaltitles;

import android.view.View;
import android.widget.TextView;

import androidx.annotation.Nullable;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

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
            view.setText(replaced);
        } catch (Exception ex) {
            Logger.printException(() -> "OriginalTitlesUi.rewrite failure", ex);
        }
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
