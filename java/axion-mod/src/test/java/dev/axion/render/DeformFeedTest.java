package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-246, C-68 : le pont qui confie au rendu les pages que le natif dépose dans {@code DEFORM_OUT}. */
class DeformFeedTest {

    private static final int HEADER = 32;

    /** Un natif d'essai : il dépose {@code payload} sous le schéma {@code schema}, et note ce qu'on lui rend. */
    private static final class FakeNative implements DeformFeed.Native {
        long pages;
        int code;
        byte[] payload = new byte[0];
        int schema = 2;
        int generation = 7;
        boolean acquirable = true;
        Long declaredLength;
        int acquires;
        final List<Integer> released = new ArrayList<>();

        @Override
        public int replay(long[] out) {
            out[0] = pages;
            return code;
        }

        @Override
        public ByteBuffer acquire() {
            acquires++;
            if (!acquirable) {
                return null;
            }
            ByteBuffer buffer = ByteBuffer.allocate(HEADER + payload.length + 16).order(ByteOrder.LITTLE_ENDIAN);
            buffer.putInt(8, generation);
            buffer.putInt(12, schema);
            buffer.putLong(16, declaredLength != null ? declaredLength : payload.length);
            buffer.put(HEADER, payload);
            return buffer;
        }

        @Override
        public void release(int generation) {
            released.add(generation);
        }
    }

    private static final class Collector implements DeformFeed.Sink {
        final List<byte[]> fed = new ArrayList<>();
        boolean accept = true;

        @Override
        public boolean feed(byte[] bytes, int offset, int length) {
            fed.add(Arrays.copyOfRange(bytes, offset, offset + length));
            return accept;
        }
    }

    @Test
    @DisplayName("T-1562 : les pages du schéma 2 sont copiées sans l'en-tête, confiées au rendu, et le tampon est rendu avec sa génération")
    void feedsThePages() {
        FakeNative natives = new FakeNative();
        natives.pages = 3;
        natives.payload = new byte[] {1, 2, 3, 4, 5, 6};
        Collector sink = new Collector();
        DeformFeed feed = new DeformFeed(natives, sink, 2);

        assertEquals(3, feed.pump());
        assertEquals(1, sink.fed.size());
        assertArrayEquals(new byte[] {1, 2, 3, 4, 5, 6}, sink.fed.get(0), "la charge, rien de l'en-tête ni de la marge");
        assertEquals(List.of(7), natives.released, "rendu avec la génération lue dans l'en-tête");
        assertEquals(3, feed.fed());
        assertEquals(0, feed.refused());
        assertEquals(0, feed.failed());
    }

    @Test
    @DisplayName("T-1562 : sans page, le tampon n'est pas pris ; un code d'erreur sans page se compte")
    void noPagesNoAcquire() {
        FakeNative natives = new FakeNative();
        Collector sink = new Collector();
        DeformFeed feed = new DeformFeed(natives, sink, 2);
        assertEquals(0, feed.pump());
        assertEquals(0, natives.acquires);
        assertEquals(0, feed.failed());
        natives.code = -3;
        assertEquals(0, feed.pump());
        assertEquals(1, feed.failed());
        assertEquals(0, natives.acquires);
        assertTrue(sink.fed.isEmpty());
    }

    @Test
    @DisplayName("T-1562 : un impact refusé n'empêche pas de lire les pages qui sont là")
    void aRefusedImpactStillServes() {
        FakeNative natives = new FakeNative();
        natives.pages = 1;
        natives.code = -5;
        natives.payload = new byte[] {9};
        Collector sink = new Collector();
        assertEquals(1, new DeformFeed(natives, sink, 2).pump());
        assertEquals(1, sink.fed.size());
    }

    @Test
    @DisplayName("T-1562 : un schéma que ce rendu ne lit pas est refusé sans être lu, et le tampon est rendu")
    void unknownSchemaIsRefused() {
        for (int other : new int[] {1, 3, 0}) {
            FakeNative natives = new FakeNative();
            natives.pages = 2;
            natives.schema = other;
            natives.payload = new byte[] {1, 2};
            Collector sink = new Collector();
            DeformFeed feed = new DeformFeed(natives, sink, 2);
            assertEquals(0, feed.pump(), "schéma " + other);
            assertTrue(sink.fed.isEmpty());
            assertEquals(1, feed.refused());
            assertEquals(List.of(7), natives.released);
        }
    }

    @Test
    @DisplayName("T-1562 : une longueur qui sort du tampon, un tampon qu'on n'obtient pas, des pages que le rendu refuse : rien n'est confié, tout se compte")
    void brokenInputs() {
        FakeNative lying = new FakeNative();
        lying.pages = 1;
        lying.payload = new byte[] {1};
        lying.declaredLength = 1000L;
        Collector sink = new Collector();
        DeformFeed feed = new DeformFeed(lying, sink, 2);
        assertEquals(0, feed.pump());
        assertEquals(1, feed.failed());
        assertEquals(List.of(7), lying.released);
        lying.declaredLength = -5L;
        assertEquals(0, feed.pump());
        assertEquals(2, feed.failed(), "une longueur négative aussi");
        lying.declaredLength = 0L;
        assertEquals(0, feed.pump());
        assertEquals(3, feed.failed(), "T-1620 : des pages annoncées dans un tampon vide aussi");
        assertEquals(0, feed.fed());

        FakeNative absent = new FakeNative();
        absent.pages = 1;
        absent.acquirable = false;
        DeformFeed none = new DeformFeed(absent, sink, 2);
        assertEquals(0, none.pump());
        assertEquals(1, none.failed());
        assertTrue(absent.released.isEmpty(), "rien à rendre : le tampon n'a pas été pris");

        FakeNative good = new FakeNative();
        good.pages = 4;
        good.payload = new byte[] {1, 2};
        sink.accept = false;
        DeformFeed refusing = new DeformFeed(good, sink, 2);
        assertEquals(0, refusing.pump());
        assertEquals(1, refusing.refused());
        assertEquals(0, refusing.fed());
        assertEquals(List.of(7), good.released);
    }
}
