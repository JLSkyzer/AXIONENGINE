package dev.axion.debug;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.bridge.NativeBridge;
import dev.axion.debug.DebugOverlays.Overlay;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** C-67 — R-800, R-2280, ADR-121 : état des overlays de debug côté client. */
class DebugOverlaysTest {

    /** La liste du §31.4, dans son ordre : le rang d'un overlay y est son bit (ADR-121). */
    private static final List<String> PARAGRAPHE_31_4 = List.of(
            "colliders", "aabb", "bodies", "contacts", "normals", "joints", "limits", "raycasts",
            "wheels", "suspension", "bones", "nodes", "pivots", "sockets", "damage_zones",
            "subzones", "impacts", "deform_lattice", "deform_heat", "strain", "structure", "parts",
            "wear", "decals", "lod", "culling", "occluders", "occlusion_buffer", "shadow_map",
            "probe", "world_tiles", "center_of_mass", "network", "budgets", "quality", "sensors", "seats", "supports",
            "forces", "clusters", "trajectory", "rails", "legs");

    @Test
    @DisplayName("R-800 : tous les overlays sont éteints par défaut, le masque est vide")
    void eteintsParDefaut() {
        DebugOverlays overlays = new DebugOverlays();
        assertEquals(0L, overlays.mask());
        for (Overlay overlay : Overlay.values()) {
            assertFalse(overlays.isOn(overlay), overlay.commandName());
        }
    }

    @Test
    @DisplayName("R-2280 : un overlay s'allume et s'éteint, deux fois de suite sans effet de plus")
    void allumerEteindre() {
        DebugOverlays overlays = new DebugOverlays();
        overlays.set(Overlay.COLLIDERS, true);
        overlays.set(Overlay.COLLIDERS, true);
        assertTrue(overlays.isOn(Overlay.COLLIDERS));
        assertEquals(Overlay.COLLIDERS.bit(), overlays.mask());

        overlays.set(Overlay.COLLIDERS, false);
        overlays.set(Overlay.COLLIDERS, false);
        assertFalse(overlays.isOn(Overlay.COLLIDERS));
        assertEquals(0L, overlays.mask());
    }

    @Test
    @DisplayName("ADR-121 : le bit d'un overlay est le rang de son nom au §31.4")
    void bitAuRangDuParagraphe() {
        assertEquals(43, PARAGRAPHE_31_4.size(), "43 overlays : le masque de 64 bits suffit");
        for (Overlay overlay : Overlay.values()) {
            int rang = PARAGRAPHE_31_4.indexOf(overlay.commandName());
            assertTrue(rang >= 0, overlay.commandName() + " n'est pas un overlay du §31.4");
            assertEquals(1L << rang, overlay.bit(), overlay.commandName());
        }
    }

    @Test
    @DisplayName("A1 d'ADR-121 : chaque overlay porte le bit que le natif attend, et son rang le retrouve")
    void collidersCommeLeNatif() {
        assertEquals(NativeBridge.OVERLAY_COLLIDERS, Overlay.COLLIDERS.bit());
        assertEquals(NativeBridge.OVERLAY_AABB, Overlay.AABB.bit());
        assertEquals(NativeBridge.OVERLAY_BODIES, Overlay.BODIES.bit());
        assertEquals(NativeBridge.OVERLAY_CONTACTS, Overlay.CONTACTS.bit());
        assertEquals(NativeBridge.OVERLAY_NORMALS, Overlay.NORMALS.bit());
        assertEquals(NativeBridge.OVERLAY_WORLD_TILES, Overlay.WORLD_TILES.bit());
        assertEquals(NativeBridge.OVERLAY_CENTER_OF_MASS, Overlay.CENTER_OF_MASS.bit());
        assertEquals(NativeBridge.OVERLAY_JOINTS, Overlay.JOINTS.bit());
        assertEquals(NativeBridge.OVERLAY_LIMITS, Overlay.LIMITS.bit());
        assertEquals(NativeBridge.OVERLAY_BONES, Overlay.BONES.bit());
        assertEquals(NativeBridge.OVERLAY_NODES, Overlay.NODES.bit());
        assertEquals(NativeBridge.OVERLAY_PIVOTS, Overlay.PIVOTS.bit());
        assertEquals(NativeBridge.OVERLAY_DEFORM_LATTICE, Overlay.DEFORM_LATTICE.bit());
        assertEquals(NativeBridge.OVERLAY_DEFORM_HEAT, Overlay.DEFORM_HEAT.bit());
        assertEquals(NativeBridge.OVERLAY_STRAIN, Overlay.STRAIN.bit());
        assertEquals(15, sourcedBy(DebugOverlays.Source.PHYSICS),
                "les six overlays de M3, colliders, joints et limits de C-34 (ADR-151 D7), les trois des roues (ADR-159), et les"
                        + " trois de la déformation (ADR-249)");
        assertEquals(List.of(Overlay.BONES, Overlay.NODES, Overlay.PIVOTS), java.util.Arrays.stream(Overlay.values())
                        .filter(overlay -> overlay.source() == DebugOverlays.Source.RENDER).toList(),
                "bones, nodes et pivots, du contexte de rendu (ADR-155, tranche 6b)");
        assertEquals(List.of(Overlay.SOCKETS, Overlay.SENSORS, Overlay.SEATS, Overlay.SUPPORTS, Overlay.FORCES,
                        Overlay.CLUSTERS, Overlay.TRAJECTORY, Overlay.RAILS, Overlay.LEGS, Overlay.DAMAGE_ZONES, Overlay.SUBZONES,
                        Overlay.IMPACTS, Overlay.PARTS, Overlay.NETWORK, Overlay.LOD, Overlay.CULLING),
                java.util.Arrays.stream(Overlay.values())
                        .filter(overlay -> overlay.source() == DebugOverlays.Source.JAVA).toList(),
                "sockets (ADR-171), sensors (ADR-174), seats (ADR-177), supports (ADR-178), forces (ADR-204 D10), clusters (ADR-207 D6), trajectory (ADR-212 D8), rails (ADR-218 D10), legs (ADR-219 D9), damage_zones, subzones, impacts, parts (ADR-249), network, lod et"
                        + " culling, en Java seul, venus en"
                        + " M4 avec C-51 et"
                        + " C-64 (ADR-146 §1, ADR-154)");
        assertEquals(34, Overlay.values().length);
        assertEquals(Overlay.RAILS, Overlay.ofRank(41), "rails, rang 41 au 31.4 (ADR-218 D10)");
        assertEquals(Overlay.LEGS, Overlay.ofRank(42), "legs, rang 42 au 31.4 (ADR-219 D9)");
        assertEquals(Overlay.TRAJECTORY, Overlay.ofRank(40), "trajectory, rang 40 au 31.4 (ADR-212 D8)");
        assertEquals(Overlay.FORCES, Overlay.ofRank(38), "forces, rang 38 au 31.4 (ADR-204 D10)");
        assertEquals(Overlay.CLUSTERS, Overlay.ofRank(39), "clusters, rang 39 au 31.4 (ADR-207 D6)");
        for (Overlay overlay : Overlay.values()) {
            assertEquals(overlay, Overlay.ofRank(overlay.rank()), overlay.commandName());
        }
        assertEquals(Overlay.JOINTS, Overlay.ofRank(5));
        assertEquals(Overlay.LIMITS, Overlay.ofRank(6));
        assertEquals(Overlay.BONES, Overlay.ofRank(10));
        assertEquals(Overlay.RAYCASTS, Overlay.ofRank(7));
        assertEquals(Overlay.SOCKETS, Overlay.ofRank(13), "sockets, rang 13 au 31.4 (ADR-171)");
    }

    @Test
    @DisplayName("ADR-155, tranche 6b : chaque masque ne porte que les overlays de sa source")
    void unMasqueParSource() {
        DebugOverlays overlays = new DebugOverlays();
        for (Overlay overlay : Overlay.values()) {
            overlays.set(overlay, true);
        }
        assertEquals(NativeBridge.OVERLAY_BONES | NativeBridge.OVERLAY_NODES | NativeBridge.OVERLAY_PIVOTS,
                overlays.renderMask());
        assertEquals(0L, overlays.nativeMask() & overlays.renderMask(), "aucun overlay n'a deux sources");
        assertEquals(0L, overlays.nativeMask() & (NativeBridge.OVERLAY_BONES | (1L << 32)),
                "ni bones ni network ne partent à la physique");
        overlays.set(Overlay.BONES, false);
        assertEquals(NativeBridge.OVERLAY_NODES | NativeBridge.OVERLAY_PIVOTS, overlays.renderMask());
    }

    private static long sourcedBy(DebugOverlays.Source source) {
        return java.util.Arrays.stream(Overlay.values()).filter(overlay -> overlay.source() == source).count();
    }
}
