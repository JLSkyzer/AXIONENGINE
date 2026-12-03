package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.asset.GeometryTransfer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-192 D3 : le flux des sommets que le backend natif skinne au CPU. */
class SkinStreamTest {

    private static final int VERTEX = GeometryTransfer.VERTEX_BYTES;

    private static CpuSkinning skin() {
        return new CpuSkinning(CpuSkinningTest.PALETTE);
    }

    private static byte[] bytes(ByteBuffer data, int firstVertex, int vertices) {
        byte[] bytes = new byte[vertices * VERTEX];
        data.get(data.position() + firstVertex * VERTEX, bytes);
        return bytes;
    }

    @Test
    @DisplayName("Chaque mesh d'une instance entre une fois ; son premier sommet dans le flux revient à chaque dessin")
    void chaqueMeshDUneInstanceUneFois() {
        GeometryTransfer geometry = CpuSkinningTest.geometry();
        SkinStream stream = new SkinStream();
        CpuSkinning first = skin();
        CpuSkinning second = skin();
        assertTrue(stream.isEmpty());

        assertEquals(0, stream.add(first, geometry, 1));
        assertEquals(3, stream.add(first, geometry, 0));
        assertEquals(0, stream.add(first, geometry, 1));
        assertEquals(6, stream.add(second, geometry, 1), "une autre instance a ses sommets");

        assertFalse(stream.isEmpty());
        ByteBuffer data = stream.data();
        assertTrue(data.isDirect(), "LWJGL ne lit que la mémoire directe");
        assertEquals(ByteOrder.LITTLE_ENDIAN, data.order());
        assertEquals(9 * VERTEX, data.remaining());
        assertArrayEquals(first.vertexBlock(geometry, 1), bytes(data, 0, 3));
        assertArrayEquals(first.vertexBlock(geometry, 0), bytes(data, 3, 3));
        assertArrayEquals(second.vertexBlock(geometry, 1), bytes(data, 6, 3));
    }

    @Test
    @DisplayName("Une passe repart d'un flux vide ; il grandit tant qu'il le faut")
    void videPuisGrandit() {
        GeometryTransfer geometry = CpuSkinningTest.geometry();
        SkinStream stream = new SkinStream();
        CpuSkinning kept = skin();
        stream.add(kept, geometry, 0);

        stream.reset();

        assertTrue(stream.isEmpty());
        assertEquals(0, stream.data().remaining());
        for (int rank = 0; rank < 200; rank++) {
            assertEquals(rank * 3, stream.add(skin(), geometry, 1));
        }
        assertEquals(600, stream.add(kept, geometry, 0), "reset a oublié ce qu'il tenait");
        assertEquals(603 * VERTEX, stream.data().remaining());
        assertArrayEquals(kept.vertexBlock(geometry, 0), bytes(stream.data(), 600, 3));
    }
}
