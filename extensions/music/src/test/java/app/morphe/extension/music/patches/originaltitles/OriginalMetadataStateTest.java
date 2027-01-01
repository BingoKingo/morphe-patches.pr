/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to Morphe contributions.
 */

package app.morphe.extension.music.patches.originaltitles;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class OriginalMetadataStateTest {

    @Test
    public void mediaIdWinsOverStalePlayerHook() {
        assertEquals("abcdefghijk",
                OriginalMetadataState.resolveBindingVideoId("abcdefghijk", "01234567890"));
        assertEquals("01234567890",
                OriginalMetadataState.resolveBindingVideoId("not-a-video-id", "01234567890"));
        assertEquals("", OriginalMetadataState.resolveBindingVideoId("short", ""));
    }

    @Test
    public void bindingChangesDropPreviousReplacementAndBumpRequest() {
        OriginalMetadataState state = new OriginalMetadataState();
        int first = state.onBinding("abcdefghijk", "01234567890", "First", "Artist A", "Album A");
        assertTrue(first > 0);
        OriginalMetadataState.Replacement firstReplacement =
                new OriginalMetadataState.Replacement("abcdefghijk", "曲", "歌手", "アルバム", null, null);
        assertTrue(state.publish(first, firstReplacement));
        assertEquals("曲", state.getReplacementFor("abcdefghijk").title());

        int second = state.onBinding("zyxwvutsrqp", "abcdefghijk", "Second", "Artist B", "Album B");
        assertTrue(second > first);
        assertNull(state.getCurrentReplacement());
        assertNull(state.getReplacementFor("abcdefghijk"));
        assertEquals("zyxwvutsrqp", state.getCurrentVideoId());
    }

    @Test
    public void stalePublishIsRejected() {
        OriginalMetadataState state = new OriginalMetadataState();
        int first = state.onBinding("abcdefghijk", "", "First", "Artist", "Album");
        int second = state.onBinding("01234567890", "", "Second", "Artist", "Album");
        assertTrue(second > first);

        OriginalMetadataState.Replacement stale =
                new OriginalMetadataState.Replacement("abcdefghijk", "Old", null, null, null, null);
        assertFalse(state.publish(first, stale));
        assertNull(state.getCurrentReplacement());

        OriginalMetadataState.Replacement mismatched =
                new OriginalMetadataState.Replacement("abcdefghijk", "Old", null, null, null, null);
        assertFalse(state.publish(second, mismatched));

        OriginalMetadataState.Replacement current =
                new OriginalMetadataState.Replacement("01234567890", "New", null, null, null, null);
        assertTrue(state.publish(second, current));
        assertEquals("New", state.getReplacementFor("01234567890").title());
    }

    @Test
    public void identicalBindingDoesNotReload() {
        OriginalMetadataState state = new OriginalMetadataState();
        int first = state.onBinding("abcdefghijk", "", "Title", "Artist", "Album");
        assertTrue(first > 0);
        assertEquals(-1, state.onBinding("abcdefghijk", "", "Title", "Artist", "Album"));
    }

    @Test
    public void invalidateAllDropsReplacementAndForcesReload() {
        OriginalMetadataState state = new OriginalMetadataState();
        int first = state.onBinding("abcdefghijk", "", "Title", "Artist", "Album");
        assertTrue(state.publish(first,
                new OriginalMetadataState.Replacement("abcdefghijk", "原名", null, null, null, null)));

        int reset = state.invalidateAll();
        assertTrue(reset > first);
        assertNull(state.getCurrentReplacement());
        assertTrue(state.needsLoad("abcdefghijk"));
    }
}
