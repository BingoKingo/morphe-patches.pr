/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to Morphe contributions.
 */

package app.morphe.extension.music.patches.originaltitles;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.lang.reflect.Field;
import java.util.Map;

public class ResponseTextRewriterTest {

    @Test
    public void rewritesMappedCurrentTrackNames() {
        ResponseTextRewriter rewriter = ResponseTextRewriter.getInstance();
        rewriter.clearMappings();
        rewriter.remember("Localized Title", "Original Title");
        rewriter.remember("Localized Artist", "Original Artist");
        rewriter.remember("Localized Album", "Original Album");

        assertEquals("Original Title", ResponseTextRewriter.rewriteText("Localized Title"));
        assertEquals("Original Artist", ResponseTextRewriter.rewriteText("Localized Artist"));
        assertEquals("Original Album", ResponseTextRewriter.rewriteText("Localized Album"));
        assertNull(ResponseTextRewriter.rewriteText("other text"));
    }

    @Test
    public void rewritesOnlyCompleteMappedText() {
        ResponseTextRewriter rewriter = ResponseTextRewriter.getInstance();
        rewriter.clearMappings();
        rewriter.remember("Localized Title", "Original Title");

        assertEquals("Original Title", ResponseTextRewriter.rewriteText("Localized Title"));
        assertNull(ResponseTextRewriter.rewriteText("Localized Title extra"));
        assertNull(ResponseTextRewriter.rewriteText("Localized"));
    }

    @Test
    public void doesNotRewriteOriginalNamesOrAmbiguousMappings() {
        ResponseTextRewriter rewriter = ResponseTextRewriter.getInstance();
        rewriter.clearMappings();
        rewriter.remember("Localized Name", "Original Name");
        rewriter.remember("Original Name", "Localized Name");
        rewriter.remember("Same Name", "First Original");
        rewriter.remember("Same Name", "Second Original");

        assertEquals("Original Name", ResponseTextRewriter.rewriteText("Localized Name"));
        assertNull(ResponseTextRewriter.rewriteText("Original Name"));
        assertNull(ResponseTextRewriter.rewriteText("Same Name"));
    }

    @Test
    public void rewritesCompositeSubtitleSegments() {
        ResponseTextRewriter rewriter = ResponseTextRewriter.getInstance();
        rewriter.clearMappings();
        rewriter.remember("Localized Artist", "Original Artist");
        rewriter.remember("Localized Album", "Original Album");

        assertEquals("Original Artist • Original Album • 3:45",
                ResponseTextRewriter.rewriteTextWithSegments(
                        "Localized Artist • Localized Album • 3:45"));
        assertEquals("Original Artist · Original Album",
                ResponseTextRewriter.rewriteTextWithSegments(
                        "Localized Artist · Localized Album"));
        assertNull(ResponseTextRewriter.rewriteTextWithSegments("Unrelated Artist • 3:45"));
    }

    @Test
    public void rewritesSubtitleWithCachedNamesAndNoGlobalMappings() throws Exception {
        ResponseTextRewriter rewriter = ResponseTextRewriter.getInstance();
        rewriter.clearMappings();
        String videoId = "abcdefghijk";
        ResponseTextRewriter.OriginalNames names = new ResponseTextRewriter.OriginalNames(
                "Original Title", "Original Artist", "Original Album");
        cacheLocalizedNames(rewriter, videoId, "Localized Title",
                "Localized Artist", "Localized Album");

        String subtitle = "Localized Artist • Localized Album • 3:45";
        assertEquals("Original Artist • Original Album • 3:45",
                ResponseTextRewriter.rewriteTextWithNames(subtitle, videoId, names));
        assertNull(ResponseTextRewriter.rewriteTextWithSegments(subtitle));
        assertNull(ResponseTextRewriter.rewriteTextWithNames(
                "Unrelated Artist • 3:45", videoId, names));
    }

    @SuppressWarnings("unchecked")
    private static void cacheLocalizedNames(ResponseTextRewriter rewriter, String videoId,
                                            String title, String artist, String album) throws Exception {
        Field titles = ResponseTextRewriter.class.getDeclaredField("localizedTitles");
        titles.setAccessible(true);
        ((Map<String, String>) titles.get(rewriter)).put(videoId, title);
        Field artists = ResponseTextRewriter.class.getDeclaredField("localizedArtists");
        artists.setAccessible(true);
        ((Map<String, String>) artists.get(rewriter)).put(videoId, artist);
        Field albums = ResponseTextRewriter.class.getDeclaredField("localizedAlbums");
        albums.setAccessible(true);
        ((Map<String, String>) albums.get(rewriter)).put(videoId, album);
    }
}
