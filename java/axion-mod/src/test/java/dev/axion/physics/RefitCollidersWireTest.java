package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-1644 (A419, R-1275) : {@code REFIT_COLLIDERS} porte l'étape d'une part, aux octets que le natif lit. */
class RefitCollidersWireTest {

    private static ByteBuffer command(int part, int stage, boolean flat) {
        return ByteBuffer.wrap(new SimCommandStream().refitColliders(7, 3, part, stage, flat).toBytes())
                .order(ByteOrder.LITTLE_ENDIAN);
    }

    @Test
    @DisplayName("T-1644 : REFIT_COLLIDERS — handle, part, étape, drapeaux — et ses refus avant le natif")
    void octets() {
        ByteBuffer in = command(5, 3, false);
        assertEquals(8 + 8 + 16, in.capacity(), "une commande se complète à 8 octets, sa taille dite reste la vraie");
        assertEquals(161, in.getInt(8), "opcode");
        assertEquals(SimCommandStream.REFIT_COLLIDERS_BYTES, in.getInt(12), "payload_len");
        assertEquals(7, in.getInt(16));
        assertEquals(3, in.getInt(20));
        assertEquals(5, in.getShort(24));
        assertEquals(3, in.get(26), "HEAVY");
        assertEquals(SimCommandStream.REFIT_STAGED, in.get(27));
        assertEquals(SimCommandStream.REFIT_STAGED | SimCommandStream.REFIT_FLAT, command(5, 3, true).get(27));
        for (int[] wrong : new int[][] {{-1, 0}, {0xFFFF, 0}, {0, -1}, {0, 256}}) {
            assertThrows(IllegalArgumentException.class, () -> command(wrong[0], wrong[1], false));
        }
    }

    @Test
    @DisplayName("T-1644 : l'opcode, la taille et les drapeaux sont ceux du natif")
    void commeLeNatif() throws IOException {
        String commands = Files.readString(
                Path.of(System.getProperty("axion.crates.dir"), "ax-model", "src", "dm", "commands.rs"));
        assertTrue(commands.contains("pub const REFIT_COLLIDERS: u32 = " + SimCommandStream.OP_REFIT_COLLIDERS + ";"));
        String own = commands.substring(commands.indexOf("impl RefitColliders {"));
        assertTrue(own.substring(0, own.indexOf('}')).contains(
                "pub const BYTES: usize = " + SimCommandStream.REFIT_COLLIDERS_BYTES + ";"));
        assertTrue(commands.contains("pub const STAGED: u8 = 1 << 0;"));
        assertEquals(1, SimCommandStream.REFIT_STAGED);
        assertTrue(commands.contains("pub const FLAT: u8 = 1 << 1;"));
        assertEquals(1 << 1, SimCommandStream.REFIT_FLAT);
    }
}
