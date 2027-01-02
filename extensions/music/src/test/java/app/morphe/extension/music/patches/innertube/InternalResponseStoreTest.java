/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.music.patches.innertube;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.lang.reflect.Field;
import java.util.Map;

import org.junit.BeforeClass;
import org.junit.Test;

import app.morphe.extension.shared.TestEnvironment;
import app.morphe.extension.shared.innertube.utils.ProtoWriter;

public class InternalResponseStoreTest {
    private static final int PLAYER_VIDEO_DETAILS = 11;
    private static final int VIDEO_DETAILS_VIDEO_ID = 1;

    @BeforeClass
    public static void bootstrap() {
        TestEnvironment.bootstrap();
    }

    @Test
    public void capturePlayerResponseStoresResponseByVideoId() {
        byte[] response = playerResponseBytes("internal-store-video-1");

        InternalResponseStore.capturePlayerResponse(response);

        assertArrayEquals(response, InternalResponseStore.getPlayerResponseBytes("internal-store-video-1"));
    }

    @Test
    public void capturePlayerResponseIgnoresResponseWithoutVideoId() {
        ProtoWriter response = new ProtoWriter();
        response.writeString(PLAYER_VIDEO_DETAILS, "not-a-video-details-message");

        InternalResponseStore.capturePlayerResponse(response.toByteArray());

        assertNull(InternalResponseStore.getPlayerResponseBytes("not-a-video-details-message"));
    }

    @Test
    public void capturePlayerResponseIgnoresMalformedBytes() {
        InternalResponseStore.capturePlayerResponse(new byte[]{0x0f});

        assertNull(InternalResponseStore.getPlayerResponseBytes("malformed-video"));
    }

    @Test
    public void findLyricsBrowseIdFindsMplytEndpoint() {
        ProtoWriter browseEndpoint = new ProtoWriter().writeString(2, "MPLYtTestVideo");
        ProtoWriter response = new ProtoWriter().writeMessage(48687626, browseEndpoint);

        assertEquals("MPLYtTestVideo",
                InternalResponseStore.findLyricsBrowseId(response.toByteArray(), 0));
    }

    @Test
    public void findLyricsBrowseIdUsesTrackLyricsPageType() {
        ProtoWriter config = new ProtoWriter()
                .writeString(1, "MUSIC_PAGE_TYPE_TRACK_LYRICS");
        ProtoWriter browseEndpoint = new ProtoWriter()
                .writeString(2, "other-browse-id")
                .writeMessage(7, config);
        ProtoWriter response = new ProtoWriter().writeMessage(48687626, browseEndpoint);

        assertEquals("other-browse-id",
                InternalResponseStore.findLyricsBrowseId(response.toByteArray(), 0));
    }

    @Test
    public void findRawLyricsBrowseIdFindsAsciiToken() {
        ProtoWriter response = new ProtoWriter()
                .writeString(1, "prefix MPLYtRawBrowseId-1 suffix");

        assertEquals("MPLYtRawBrowseId-1",
                InternalResponseStore.findRawLyricsBrowseId(response.toByteArray()));
    }

    @Test
    public void captureWatchNextResponseKeepsRicherResponse() {
        String videoId = "internal-store-watch-next-rich";
        byte[] rich = watchNextBytes(videoId, 2000);
        byte[] small = watchNextBytes(videoId, 10);

        InternalResponseStore.captureWatchNextResponseBytes(rich);
        InternalResponseStore.captureWatchNextResponseBytes(small);

        assertArrayEquals(rich, InternalResponseStore.getWatchNextResponseBytes(videoId));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void captureLyricsElementKeepsLargestBuffer() throws Exception {
        String videoId = "internal-store-lyrics-largest";
        byte[] large = new byte[]{1, 2, 3};

        InternalResponseStore.captureLyricsElement(videoId, large);
        InternalResponseStore.captureLyricsElement(videoId, new byte[]{9});

        Field field = InternalResponseStore.class.getDeclaredField("lyricsElementBuffers");
        field.setAccessible(true);
        Map<String, byte[]> buffers = (Map<String, byte[]>) field.get(null);
        assertArrayEquals(large, buffers.get(videoId));
    }

    private static byte[] watchNextBytes(String videoId, int padding) {
        ProtoWriter endpoint = new ProtoWriter().writeString(1, videoId);
        ProtoWriter current = new ProtoWriter().writeMessage(48687757, endpoint);
        ProtoWriter response = new ProtoWriter().writeMessage(9, current);
        response.writeString(100, "x".repeat(padding));
        return response.toByteArray();
    }

    private static byte[] playerResponseBytes(String videoId) {
        ProtoWriter details = new ProtoWriter();
        details.writeString(VIDEO_DETAILS_VIDEO_ID, videoId);

        ProtoWriter response = new ProtoWriter();
        response.writeMessage(PLAYER_VIDEO_DETAILS, details);
        return response.toByteArray();
    }
}
