package dev.axion.debug;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Les overlays de la déformation et du dommage, côté Java : T-1727 à T-1734 (ADR-249). */
class DeformOverlaysTest {

    /** Le bloc de `impact_golden.rs` (T-1730), octet à octet. */
    private static final byte[] GOLDEN = {
        2, 1, 2, 1, -84, 2, -1, 15, -128, 8, -8, 10, 0, 0, 0, 0, 0, -96, -116, 71, 107, 110, 78, -52, 76, 61, -52, 76, 61, 4, 2, 1, -84, 2, -128, 4, -1, 31, 0, -1, 127, 0, 0, -128, -1, 127, 0, 0, 0, -64, 63, 107, 110, 78, -52, 76, 61, -52, 76, 61,
    };

    @Test
    void t1727_les_plages_en_repere_de_part_se_rangent_par_assembly() {
        ByteBuffer out = ByteBuffer.allocate(16 + 32 + 24).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(1).putInt(1).putInt(0).putInt(0);
        out.putInt(7).putInt(1).putInt(17).putInt(DebugGeometry.FRAME_PART).putInt(0).putInt(1)
                .putInt(DeformColors.ANCHORED | 3 << 8).putInt(0);
        out.putFloat(1f).putFloat(0f).putFloat(0f).putFloat(2f).putFloat(0f).putFloat(0f);
        DebugGeometry geometry = DebugGeometry.parse(out.array(), 0, 0, 0);

        assertTrue(geometry.bodyRangesOf(7, 1).isEmpty());
        assertTrue(geometry.originRanges().isEmpty());
        assertTrue(geometry.partRangesOf(8, 1).isEmpty());
        DebugGeometry.Range range = geometry.partRangesOf(7, 1).get(0);
        assertEquals(3, DeformColors.region(range.flags()));
        assertEquals(DeformColors.ANCHOR, DeformColors.lattice(range.flags()));
    }

    @Test
    void t1728_les_niveaux_vont_du_bleu_au_rouge_et_la_dechirure_se_distingue() {
        for (int level = 1; level <= 7; level++) {
            int before = DeformColors.level(level - 1);
            int now = DeformColors.level(level);
            assertTrue(now >> 16 >= before >> 16 || (now & 0xFF) <= (before & 0xFF), "niveau " + level);
        }
        assertTrue((DeformColors.level(0) & 0xFF) > (DeformColors.level(0) >> 16), "0 est bleu");
        assertTrue((DeformColors.level(7) >> 16) > (DeformColors.level(7) & 0xFF), "7 est rouge");
        // La région ne change pas la couleur.
        assertEquals(DeformColors.level(5), DeformColors.level(5 | 9 << 8));
        assertEquals(DeformColors.TORN_COLOR, DeformColors.strain(DeformColors.TORN));
        assertEquals(DeformColors.level(2), DeformColors.strain(2));
        assertEquals(DeformColors.DISPLACEMENT, DeformColors.lattice(DeformColors.MOVED));
        assertEquals(DeformColors.LATTICE, DeformColors.lattice(0));
    }

    private static ImpactTrail.Impact impact(long born, float energy) {
        return new ImpactTrail.Impact("minecraft:overworld", 0, ImpactTrail.WORLD, 0, 0, 0, 0, 1, 0, energy, born);
    }

    @Test
    void t1729_les_impacts_durent_trois_secondes_au_plus_256_et_rien_eteint() {
        ImpactTrail trail = new ImpactTrail();
        trail.add(impact(0, 1f));
        assertTrue(trail.alive(0).isEmpty(), "éteint, rien ne se garde");

        trail.enable(true);
        trail.add(impact(1_000, 1f));
        assertEquals(1, trail.alive(1_000 + ImpactTrail.TTL_NANOS - 1).size());
        assertTrue(trail.alive(1_000 + ImpactTrail.TTL_NANOS).isEmpty());
        assertEquals(3, ImpactTrail.TTL_SECONDS);

        for (int i = 0; i < ImpactTrail.MAX + 10; i++) {
            trail.add(impact(10_000, i));
        }
        List<ImpactTrail.Impact> kept = trail.alive(10_000);
        assertEquals(256, kept.size());
        assertEquals(10f, kept.get(0).energy(), "les plus anciens partent");

        trail.enable(false);
        trail.enable(true);
        assertTrue(trail.alive(10_000).isEmpty(), "éteindre jette");

        assertEquals(ImpactTrail.LENGTH_MIN, ImpactTrail.length(0), 1e-9);
        assertEquals(ImpactTrail.LENGTH_FULL, ImpactTrail.length(1e9), 1e-9);
        assertEquals(ImpactTrail.LENGTH_FULL, ImpactTrail.length(ImpactTrail.ENERGY_FULL), 1e-9);
        assertTrue(ImpactTrail.length(1_000) < ImpactTrail.length(10_000));
    }

    @Test
    void t1730_le_bloc_du_reseau_se_lit_comme_le_noyau() {
        List<ImpactBlocks.Hit> hits = ImpactBlocks.read(GOLDEN);
        assertEquals(2, hits.size());
        ImpactBlocks.Hit first = hits.get(0);
        assertEquals(2, first.region());
        assertArrayEquals(new float[] {-1.0f, 0.5f, 700 / 1024.0f}, new float[] {first.x(), first.y(), first.z()});
        assertArrayEquals(new float[] {0f, 0f, 1f}, new float[] {first.nx(), first.ny(), first.nz()}, 1e-6f);
        assertEquals(72_000f, first.deformEnergy(), 4f);
        ImpactBlocks.Hit second = hits.get(1);
        assertArrayEquals(new float[] {0.25f, -2.0f, 0f}, new float[] {second.x(), second.y(), second.z()});
        assertArrayEquals(new float[] {1f, 0f, 0f}, new float[] {second.nx(), second.ny(), second.nz()}, 1e-6f);
        assertEquals(1.5f, second.deformEnergy(), 1e-3f);

        // Illisible : rien, jamais une exception.
        assertTrue(ImpactBlocks.read(new byte[0]).isEmpty());
        assertTrue(ImpactBlocks.read(java.util.Arrays.copyOf(GOLDEN, GOLDEN.length - 1)).isEmpty());
        assertTrue(ImpactBlocks.read(java.util.Arrays.copyOf(GOLDEN, GOLDEN.length + 1)).isEmpty());
    }

    /** Racine 0 ; part A au node 1 (enfant 2) ; part B au node 3, sous la part A. */
    private static final int[] PARENTS = {-1, 0, 1, 2};
    private static final int[] ROOTS = {1, 3};

    @Test
    void t1731_une_part_tient_ses_nodes_jusqu_a_la_part_suivante_et_sa_boite_les_couvre() {
        assertEquals(-1, DebugBoxes.owner(0, PARENTS, ROOTS));
        assertEquals(0, DebugBoxes.owner(1, PARENTS, ROOTS));
        assertEquals(0, DebugBoxes.owner(2, PARENTS, ROOTS));
        assertEquals(1, DebugBoxes.owner(3, PARENTS, ROOTS));
        assertEquals(-1, DebugBoxes.owner(-1, PARENTS, ROOTS));

        double[] box = DebugBoxes.empty();
        assertTrue(DebugBoxes.isEmpty(box));
        // Une emprise unité, doublée en x et décalée de (10, 0, 0).
        float[] model = {2, 0, 0, 0, 1, 0, 0, 0, 1, 10, 0, 0};
        DebugBoxes.include(box, new float[] {0, 0, 0, 1, 1, 1}, model);
        assertArrayEquals(new double[] {10, 0, 0, 12, 1, 1}, box);
        DebugBoxes.include(box, Double.NaN, 0, 0);
        double[] other = DebugBoxes.empty();
        DebugBoxes.include(other, -1, 5, 0);
        DebugBoxes.merge(box, other);
        assertArrayEquals(new double[] {-1, 0, 0, 12, 5, 1}, box);
        DebugBoxes.merge(box, DebugBoxes.empty());
        assertArrayEquals(new double[] {-1, 0, 0, 12, 5, 1}, box);
    }

    @Test
    void t1732_les_zones_couvrent_un_node_une_part_ou_leurs_enfants_et_s_ecrivent_en_douze_aretes() {
        assertTrue(DebugBoxes.under(3, 1, PARENTS));
        assertTrue(DebugBoxes.under(1, 1, PARENTS));
        assertFalse(DebugBoxes.under(1, 3, PARENTS));
        assertFalse(DebugBoxes.under(1, -1, PARENTS));
        List<DebugBoxes.Zone> zones = List.of(new DebugBoxes.Zone("mere", -1, -1, -1),
                new DebugBoxes.Zone("a", 1, -1, 0), new DebugBoxes.Zone("b", -1, 1, 0));
        assertEquals(List.of(1, 2), DebugBoxes.children(zones, 0));
        assertTrue(zones.get(0).bare());
        assertFalse(zones.get(2).bare());

        float[] corners = DebugBoxes.corners(new float[] {1, 2, 3}, new float[] {1, 2, 3},
                new float[] {1, 0, 0, 0, 1, 0, 0, 0, 1});
        assertArrayEquals(DebugBoxes.cornersOf(new double[] {0, 0, 0, 2, 4, 6}), corners);
        float[] edges = DebugBoxes.edges(corners);
        assertEquals(72, edges.length);
        for (int at = 0; at < edges.length; at += 6) {
            int changed = 0;
            for (int c = 0; c < 3; c++) {
                changed += edges[at + c] != edges[at + 3 + c] ? 1 : 0;
            }
            assertEquals(1, changed, "une arête suit un axe");
        }
    }

    @Test
    void t1733_la_couleur_dit_l_etape_et_la_zone() {
        List<Integer> stages = new java.util.ArrayList<>();
        for (int stage = 0; stage < dev.axion.definition.Damage.STAGES.size(); stage++) {
            stages.add(DebugBoxes.stageColor(stage));
        }
        assertEquals(stages.size(), new java.util.HashSet<>(stages).size(), "une couleur par étape");
        assertEquals(DebugBoxes.stageColor(99), DebugBoxes.stageColor(dev.axion.definition.Damage.STAGES.size() - 1));
        assertFalse(DebugBoxes.zoneColor(0) == DebugBoxes.zoneColor(1));
        assertEquals(DebugBoxes.zoneColor(0), DebugBoxes.zoneColor(8));
    }

    @Test
    void t1734_les_overlays_du_jalon_m6_existent_a_leur_rang() {
        // Table d'ADR-146 §1, ligne M6.
        java.util.Map<String, Integer> expected = java.util.Map.of("damage_zones", 14, "subzones", 15, "impacts", 16,
                "deform_lattice", 17, "deform_heat", 18, "strain", 19, "parts", 21);
        expected.forEach((name, rank) -> {
            DebugOverlays.Overlay overlay = DebugOverlays.Overlay.ofRank(rank);
            assertTrue(overlay != null, name);
            assertEquals(name, overlay.commandName());
        });
        DebugOverlays overlays = new DebugOverlays();
        overlays.set(DebugOverlays.Overlay.DEFORM_HEAT, true);
        overlays.set(DebugOverlays.Overlay.PARTS, true);
        assertEquals(1L << 18, overlays.nativeMask(), "seuls les overlays natifs partent au natif");
    }
}
