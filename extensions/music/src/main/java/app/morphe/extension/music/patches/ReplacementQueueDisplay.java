/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches/pull/6279
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.music.patches;

import static app.morphe.extension.music.patches.PlaylistDisplay.append;
import static app.morphe.extension.music.patches.PlaylistDisplay.without;

import androidx.annotation.Nullable;

import app.morphe.extension.music.patches.PlaylistTagsProto.Entry;
import app.morphe.extension.music.patches.ReplacementMappings.Selection;
import app.morphe.extension.shared.Logger;

/**
 * Shows queue items of replaced tracks as their replacement, until the queue plays the replacement.
 */
public final class ReplacementQueueDisplay {
    /**
     * Queue item.
     */
    public interface Item {
        Object patch_queueRenderer();

        @Nullable
        Object patch_queueDisplayState();

        void patch_queueDisplayState(@Nullable Object state);

        Object patch_parseQueueRenderer(byte[] bytes);
    }

    /**
     * Title, short byline, thumbnails, length and long byline of a queue renderer.
     */
    private static final int[] METADATA_FIELDS = {1, 2, 3, 4, 12};
    private static final int RENDERER_NAVIGATION = 7;

    private record State(Object source, @Nullable Entry entry, @Nullable Selection selection,
                         boolean manualEnabled, long manualVersion, Object display) {
    }

    private ReplacementQueueDisplay() {
    }

    /**
     * Injection point.
     * Called when a queue item gets its renderer.
     */
    public static void prepare(Item item) {
        display(item, item.patch_queueRenderer());
    }

    /**
     * Injection point.
     * Called when a queue row binds its item.
     *
     * @return The renderer to show.
     */
    public static Object display(Object row, @Nullable Object source) {
        if (!(row instanceof Item item) || source == null) return source;
        final boolean manualEnabled = ManualSongReplacementPatch.enabled();
        if (!manualEnabled && item.patch_queueDisplayState() == null) return source;

        final long manualVersion = manualEnabled ? ReplacementMappings.version : -1;
        State old = item.patch_queueDisplayState() instanceof State state && state.source == source ? state : null;
        if (old != null
                && old.manualEnabled == manualEnabled
                && old.manualVersion == manualVersion) return old.display;

        Entry entry = old == null ? null : old.entry;
        Selection selection = null;
        Object display = source;
        try {
            if (manualEnabled) {
                byte[] bytes = null;
                if (entry == null) {
                    bytes = PlaylistTagsPatch.serialize(source);
                    // Only the item's own command, never the tracks of its menu.
                    entry = bytes == null ? null : PlaylistTagsProto.entry(
                            new ProtoMessage(bytes).messageField(RENDERER_NAVIGATION).serializedBytes());
                }
                if (!ReplacementMappings.isEmpty()) {
                    selection = entry == null ? null : ReplacementMappings.selection(entry.video());
                }
                if (selection != null) {
                    if (bytes == null) bytes = PlaylistTagsPatch.serialize(source);
                    if (bytes != null) {
                        byte[] rendered = render(bytes, selection.renderer());
                        if (rendered != bytes) {
                            Object parsed = item.patch_parseQueueRenderer(rendered);
                            if (parsed != null) display = parsed;
                        }
                    }
                }
            }
        } catch (Exception ex) {
            Logger.printException(() -> "display failure", ex);
            display = source;
            selection = null;
        }
        item.patch_queueDisplayState(new State(source, entry, selection,
                manualEnabled, manualVersion, display));
        return display;
    }

    /**
     * @return The source renderer with the metadata of the target. The command still plays the source.
     */
    private static byte[] render(byte[] source, byte[] target) {
        var metadata = new ProtoMessage(target);
        byte[] result = without(source, METADATA_FIELDS);
        for (int field : METADATA_FIELDS) {
            byte[] value = metadata.messageField(field).serializedBytes();
            if (value.length != 0) result = append(result, field, value);
        }
        return result;
    }
}
