package dev.axion.entity;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** CAP-124, ADR-242 D3 : le bloc de {@code axion_follow_read}, tel que Java le décode. */
class FollowBlockTest {

    private static ByteBuffer block(int nodes, int ruptures, float drag, int flags) {
        int length = FollowBlock.HEADER_BYTES + nodes * FollowBlock.NODE_BYTES + ruptures * FollowBlock.RUPTURE_BYTES;
        ByteBuffer out = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(7).putShort((short) nodes).putShort((short) ruptures).putFloat(drag).putInt(flags);
        return out;
    }

    @Test
    @DisplayName("T-1495 : le bloc se décode : version, nodes et décalages, ruptures, traînée")
    void decode() {
        ByteBuffer out = block(2, 1, 1.25f, 0);
        out.putInt(12).putFloat(0.1f).putFloat(-0.2f).putFloat(0.3f);
        out.putInt(30).putFloat(0f).putFloat(0f).putFloat(0.05f);
        out.putShort((short) 4).putShort((short) 2).put((byte) 1).put(new byte[3]).putInt(9).putFloat(500f);
        FollowBlock read = FollowBlock.decode(out.array(), out.capacity());

        assertEquals(7, read.version());
        assertFalse(read.unchanged());
        assertArrayEquals(new int[] {12, 30}, read.nodes());
        assertArrayEquals(new float[] {0.1f, -0.2f, 0.3f}, read.offset(12));
        assertArrayEquals(new float[3], read.offset(99), "un node qui ne suit pas ne bouge pas");
        assertEquals(Math.sqrt(0.01 + 0.04 + 0.09), read.misalignment(12), 1.0e-6);
        assertEquals(0f, read.misalignment(99));
        assertEquals(1.25f, read.dragScale());
        assertEquals(1, read.ruptures().size());
        FollowBlock.Rupture rupture = read.ruptures().get(0);
        assertEquals(4, rupture.region());
        assertEquals(2, rupture.part());
        assertEquals(FollowBlock.Cause.OVERLOAD, rupture.cause());
        assertEquals(9, rupture.torn());
        assertEquals(500f, rupture.energy());
        assertTrue(read.ruptured(2));
        assertFalse(read.ruptured(3));
    }

    @Test
    @DisplayName("T-1495 : un bloc « inchangé » se réduit à son en-tête ; il en porte la version")
    void unchanged() {
        ByteBuffer out = block(0, 0, 1f, 1);
        FollowBlock read = FollowBlock.decode(out.array(), out.capacity());
        assertTrue(read.unchanged());
        assertEquals(7, read.version());
        assertEquals(0, read.nodes().length);
    }

    @Test
    @DisplayName("T-1495 : un bloc tronqué, incohérent ou d'une forme inconnue est refusé, jamais lu à moitié")
    void refused() {
        ByteBuffer ok = block(1, 0, 1f, 0);
        ok.putInt(1).putFloat(0f).putFloat(0f).putFloat(0f);
        byte[] bytes = ok.array();
        assertNull(FollowBlock.decode(bytes, FollowBlock.HEADER_BYTES - 1), "moins que l'en-tête");
        assertNull(FollowBlock.decode(bytes, bytes.length - 1), "un node tronqué");
        assertNull(FollowBlock.decode(bytes, bytes.length + 1), "plus que le tampon");
        ByteBuffer drag = block(0, 0, 0.5f, 0);
        assertNull(FollowBlock.decode(drag.array(), drag.capacity()), "une traînée sous 1");
        ByteBuffer nan = block(0, 0, Float.NaN, 0);
        assertNull(FollowBlock.decode(nan.array(), nan.capacity()), "une traînée non finie");
        ByteBuffer flag = block(0, 0, 1f, 2);
        assertNull(FollowBlock.decode(flag.array(), flag.capacity()), "un drapeau inconnu");
        ByteBuffer shift = block(1, 0, 1f, 0);
        shift.putInt(1).putFloat(Float.POSITIVE_INFINITY).putFloat(0f).putFloat(0f);
        assertNull(FollowBlock.decode(shift.array(), shift.capacity()), "un décalage infini");
        ByteBuffer cause = block(0, 1, 1f, 0);
        cause.putShort((short) 0).putShort((short) 0).put((byte) 2).put(new byte[3]).putInt(0).putFloat(0f);
        assertNull(FollowBlock.decode(cause.array(), cause.capacity()), "une cause inconnue");
        ByteBuffer unchanged = block(1, 0, 1f, 1);
        unchanged.putInt(1).putFloat(0f).putFloat(0f).putFloat(0f);
        assertNull(FollowBlock.decode(unchanged.array(), unchanged.capacity()), "« inchangé » qui porte des nodes");
    }

    @Test
    @DisplayName("T-1495 : le bloc ne change plus après coup : les tableaux et la liste sont des copies")
    void immutable() {
        ByteBuffer out = block(1, 0, 1f, 0);
        out.putInt(5).putFloat(1f).putFloat(2f).putFloat(3f);
        FollowBlock read = FollowBlock.decode(out.array(), out.capacity());
        read.nodes()[0] = 99;
        read.offsets()[0] = 99f;
        assertArrayEquals(new int[] {5}, read.nodes());
        assertEquals(1f, read.offset(5)[0]);
        assertEquals(FollowBlock.MAX_BYTES, 16 + 256 * 16 + 64 * 16);
        assertEquals(0, FollowBlock.NONE.version());
        assertEquals(1f, FollowBlock.NONE.dragScale());
    }
}
