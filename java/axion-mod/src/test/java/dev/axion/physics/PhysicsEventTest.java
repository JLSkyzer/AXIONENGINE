package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;

/**
 * Épingle le décodage de {@link PhysicsEvent} sur la disposition figée de §10.7
 * (88 octets, little-endian, ADR-207 D3), matériaux {@code u16} lus non signés, point du monde en {@code double}.
 */
class PhysicsEventTest {

    @Test
    void tailleFigee() {
        assertEquals(88, PhysicsEvent.BYTES, "§10.7 (A110) fige PhysicsEvent à 88 octets");
    }

    @Test
    void decodeLitLesChampsAuxOffsetsFiges() {
        ByteBuffer buffer = ByteBuffer.allocate(PhysicsEvent.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        buffer.putInt(4); // kind @0
        buffer.putInt(10); // assemblyA.index @4
        buffer.putInt(1); // assemblyA.generation @8
        buffer.putInt(20); // assemblyB.index @12
        buffer.putInt(2); // assemblyB.generation @16
        buffer.putInt(5); // nodeA @20
        buffer.putInt(6); // nodeB @24
        buffer.putInt(0xCAFE); // data @28
        // ADR-207 D3 : un point du monde loin de l'origine, qu'un float ne porterait pas (pas de 0,0625 à 10⁶).
        buffer.putDouble(1_000_000.015625); // point.x @32
        buffer.putDouble(64.5); // point.y @40
        buffer.putDouble(-29_999_983.5); // point.z @48
        buffer.putFloat(0.0f); // normal.x @56
        buffer.putFloat(1.0f); // normal.y @60
        buffer.putFloat(0.0f); // normal.z @64
        buffer.putFloat(12.5f); // impulse @68
        buffer.putFloat(3.25f); // tangentImpulse @72
        buffer.putFloat(-4.5f); // relativeVelocity @76
        buffer.putFloat(8.0f); // effectiveMass @80
        buffer.putShort((short) 0xFFFF); // materialA @84 (non signé → 65535)
        buffer.putShort((short) 7); // materialB @86

        PhysicsEvent event = PhysicsEvent.decode(buffer, 0);

        assertEquals(4, event.kind());
        assertEquals(10, event.assemblyAIndex());
        assertEquals(1, event.assemblyAGeneration());
        assertEquals(20, event.assemblyBIndex());
        assertEquals(2, event.assemblyBGeneration());
        assertEquals(5, event.nodeA());
        assertEquals(6, event.nodeB());
        assertArrayEquals(new double[] {1_000_000.015625, 64.5, -29_999_983.5}, event.point(), 0.0);
        assertArrayEquals(new float[] {0.0f, 1.0f, 0.0f}, event.normal(), 0.0f);
        assertEquals(12.5f, event.impulse());
        assertEquals(3.25f, event.tangentImpulse());
        assertEquals(-4.5f, event.relativeVelocity());
        assertEquals(8.0f, event.effectiveMass());
        assertEquals(65535, event.materialA(), "u16 lu non signé");
        assertEquals(7, event.materialB());
        assertEquals(0xCAFE, event.data());
    }
}
