package dev.axion.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-213 D3 : les densités de fluide sur le fil, et la file du joueur. */
class FluidDensitiesNetTest {

    @Test
    @DisplayName("S2C_FluidDensities : relu à l'identique, octets lus à la main")
    void allerRetour() throws MalformedPacketException {
        FluidDensitiesMessage message = new FluidDensitiesMessage(Map.of("minecraft:lava", 3100f, "monmod:gaz", -2f));
        byte[] octets = message.encode();
        assertEquals(MessageKinds.FLUID_DENSITIES, octets[0]);
        // Genre, compte u16, puis triées : « minecraft:lava » d'abord.
        WireReader lecteur = new WireReader(octets);
        lecteur.u8();
        assertEquals(2, lecteur.u16());
        assertEquals("minecraft:lava", lecteur.utf8(256));
        assertEquals(3100f, lecteur.f32());
        assertEquals(message, FluidDensitiesMessage.decode(octets));
        assertEquals(new FluidDensitiesMessage(Map.of()), FluidDensitiesMessage.decode(
                new FluidDensitiesMessage(Map.of()).encode()));
    }

    @Test
    @DisplayName("R-1650 : genre, identifiant, densité, doublon, octets de trop sont refusés")
    void refus() {
        assertThrows(IllegalArgumentException.class, () -> new FluidDensitiesMessage(Map.of("pas un id", 1f)));
        assertThrows(IllegalArgumentException.class, () -> new FluidDensitiesMessage(Map.of("m:x", Float.NaN)));
        List<byte[]> fautes = new ArrayList<>();
        fautes.add(new WireWriter().u8(MessageKinds.DIMENSION_SCALE).u16(0).toByteArray());
        fautes.add(new WireWriter().u8(MessageKinds.FLUID_DENSITIES).u16(1).utf8("Pas:Valide").f32(1f).toByteArray());
        fautes.add(new WireWriter().u8(MessageKinds.FLUID_DENSITIES).u16(1).utf8("m:x").f32(Float.NaN).toByteArray());
        fautes.add(new WireWriter().u8(MessageKinds.FLUID_DENSITIES).u16(1).utf8("m:x").f32(1e9f).toByteArray());
        fautes.add(new WireWriter().u8(MessageKinds.FLUID_DENSITIES).u16(2).utf8("m:x").f32(1f).utf8("m:x").f32(2f)
                .toByteArray());
        fautes.add(new WireWriter().u8(MessageKinds.FLUID_DENSITIES).u16(0).u8(0).toByteArray());
        fautes.add(new WireWriter().u8(MessageKinds.FLUID_DENSITIES).u16(FluidDensitiesMessage.MAX_ENTRIES + 1)
                .toByteArray());
        for (byte[] faute : fautes) {
            assertThrows(MalformedPacketException.class, () -> FluidDensitiesMessage.decode(faute));
        }
    }

    @Test
    @DisplayName("PlayerSync : un message au changement seulement, aucun à un joueur qui n'a rien à apprendre")
    void fileDuJoueur() throws MalformedPacketException {
        PlayerSync joueur = new PlayerSync(new SnapshotSender(10, 32_768), 1000);
        joueur.fluidDensities(Map.of());
        assertTrue(joueur.fluidDensityFrames(1).isEmpty(), "aucune densité réglée, rien à dire");
        joueur.fluidDensities(Map.of("minecraft:lava", 3100f));
        List<byte[]> trames = joueur.fluidDensityFrames(2);
        assertEquals(1, trames.size());
        assertTrue(joueur.fluidDensityFrames(3).isEmpty(), "parti une fois");
        joueur.fluidDensities(Map.of("minecraft:lava", 3100f));
        assertTrue(joueur.fluidDensityFrames(4).isEmpty(), "inchangé");
        // Retirées : le joueur l'apprend, par un message vide.
        joueur.fluidDensities(Map.of());
        assertEquals(1, joueur.fluidDensityFrames(5).size());
    }

    @Test
    @DisplayName("PlayerSync : sans débit, le message attend sans se perdre, remplacé par le plus récent")
    void debit() throws MalformedPacketException {
        PlayerSync joueur = new PlayerSync(new SnapshotSender(10, 1), 1000);
        joueur.fluidDensities(Map.of("minecraft:lava", 3100f));
        assertEquals(1, joueur.fluidDensityFrames(1).size(), "le premier passe, quitte à creuser le débit");
        joueur.fluidDensities(Map.of("minecraft:lava", 3200f));
        assertTrue(joueur.fluidDensityFrames(2).isEmpty(), "plus de débit : il attend");
        joueur.fluidDensities(Map.of("minecraft:lava", 3300f));
        assertTrue(joueur.fluidDensityFrames(3).isEmpty(), "il attend toujours");
    }
}
