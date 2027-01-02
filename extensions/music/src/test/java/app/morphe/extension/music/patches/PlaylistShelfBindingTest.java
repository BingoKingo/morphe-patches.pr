/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.music.patches;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.google.protobuf.MessageLite;

import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import app.morphe.extension.music.settings.Settings;
import app.morphe.extension.shared.TestEnvironment;
import app.morphe.extension.shared.innertube.utils.ProtoWriter;

public class PlaylistShelfBindingTest {
    private static final String PLAYLIST = "PL1234567890";
    private static final int SHELF_ITEM_TAP = 5;
    private static final int WATCH_ENDPOINT = 48_687_757;
    private static final int WATCH_VIDEO_ID = 1;
    private static final int WATCH_PLAYLIST_ID = 2;
    private static final int WATCH_SET_VIDEO_ID = 13;

    @BeforeClass
    public static void bootstrap() {
        TestEnvironment.bootstrap();
    }

    @Before
    public void manualReplacementOff() {
        Settings.MANUAL_MUSIC_REPLACEMENT.save(false);
    }

    @Test
    public void playlistRowBytesResolveToAnEntry() {
        assertNotNull(PlaylistShelfBinding.entry(rowBytes(), "VL" + PLAYLIST));
    }

    @Test
    public void registerCachedRowWhileManualReplacementOffDoesNotWriteNull() {
        FakeItem item = new FakeItem(rowBytes());
        FakeOwner owner = new FakeOwner();
        owner.sources.add(item);
        owner.items.add(item);

        PlaylistShelfBinding.register(owner);

        assertTrue(owner.updates.isEmpty());
        assertSame(item, owner.items.get(0));
        assertSame(item, owner.sources.get(0));
        assertNotNull(owner.items.get(0));
    }

    @Test
    public void registerCachedWrapperRowWhileManualReplacementOffDoesNotWrapNull() {
        FakeItem item = new FakeItem(rowBytes());
        FakeWrapper wrapper = new FakeWrapper(item);
        FakeOwner owner = new FakeOwner();
        owner.sources.add(wrapper);
        owner.items.add(wrapper);

        PlaylistShelfBinding.register(owner);

        assertTrue(owner.updates.isEmpty());
        assertSame(wrapper, owner.items.get(0));
        assertSame(wrapper, owner.sources.get(0));
        assertNotNull(((FakeWrapper) owner.items.get(0)).row);
    }

    @Test
    public void batchAfterRegisterWhileManualReplacementOffKeepsOriginalRow() {
        FakeItem item = new FakeItem(rowBytes());
        FakeOwner owner = new FakeOwner();
        owner.sources.add(item);
        owner.items.add(item);
        PlaylistShelfBinding.register(owner);

        List<Object> rows = new ArrayList<>(List.of(item));
        List<Object> result = PlaylistShelfBinding.batch(rows, PLAYLIST);

        assertSame(item, result.get(0));
        assertNotNull(result.get(0));
    }

    private static byte[] rowBytes() {
        ProtoWriter watch = new ProtoWriter();
        watch.writeString(WATCH_VIDEO_ID, "video123456");
        watch.writeString(WATCH_PLAYLIST_ID, PLAYLIST);
        watch.writeString(WATCH_SET_VIDEO_ID, "set-123");

        ProtoWriter tap = new ProtoWriter();
        tap.writeMessage(WATCH_ENDPOINT, watch);

        ProtoWriter row = new ProtoWriter();
        row.writeMessage(SHELF_ITEM_TAP, tap);
        return row.toByteArray();
    }

    private static MessageLite message(byte[] bytes) {
        return (MessageLite) Proxy.newProxyInstance(PlaylistShelfBindingTest.class.getClassLoader(),
                new Class<?>[]{MessageLite.class}, (proxy, method, args) -> {
                    if ("toByteArray".equals(method.getName())) return bytes.clone();
                    Class<?> type = method.getReturnType();
                    if (type == boolean.class) return false;
                    if (type == int.class) return 0;
                    if (type == long.class) return 0L;
                    return null;
                });
    }

    private static final class FakeItem implements PlaylistShelfBinding.Item, PlaylistTagsPatch.MessageWrapper {
        private final byte[] bytes;
        private Object state;

        FakeItem(byte[] bytes) {
            this.bytes = bytes;
        }

        @Override
        public Object patch_shelfState() {
            return state;
        }

        @Override
        public void patch_shelfState(Object state) {
            this.state = state;
        }

        @Override
        public Object patch_parseShelf(byte[] bytes) {
            return new FakeItem(bytes);
        }

        @Override
        public MessageLite patch_getMessage() {
            return message(bytes);
        }
    }

    private static final class FakeWrapper implements PlaylistShelfBinding.Wrapper {
        private final Object row;

        FakeWrapper(Object row) {
            this.row = row;
        }

        @Override
        public Object patch_shelfRow() {
            return row;
        }

        @Override
        public Object patch_wrapShelf(Object row) {
            return new FakeWrapper(row);
        }
    }

    private static final class FakeOwner implements PlaylistShelfBinding.Owner {
        private final List<Object> sources = new ArrayList<>();
        private final List<Object> items = new ArrayList<>();
        private final List<Object> updates = new ArrayList<>();

        @Override
        public String patch_shelfPlaylist() {
            return PLAYLIST;
        }

        @Override
        public List<Object> patch_shelfSources() {
            return sources;
        }

        @Override
        public List<Object> patch_shelfItems() {
            return items;
        }

        @Override
        public void patch_updateShelf(int position, Object row) {
            updates.add(row);
            items.set(position, row);
        }
    }
}
