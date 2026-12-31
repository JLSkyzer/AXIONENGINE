package dev.axion.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Set;
import org.junit.jupiter.api.Test;

/** T-1721 : l'overlay {@code network} dit les écarts de champ que l'instantané du serveur corrige, et eux seuls (§31.4). */
class FieldDivergencesTest {

    private static byte[] champ(long... rangsEtEmpreintes) {
        DeformFixtures champ = new DeformFixtures();
        for (int i = 0; i + 2 < rangsEtEmpreintes.length; i += 3) {
            champ.region(7, (int) rangsEtEmpreintes[i], rangsEtEmpreintes[i + 1], rangsEtEmpreintes[i + 2], 0);
        }
        byte[] bloc = champ.digests(7);
        return bloc == null ? new byte[0] : bloc;
    }

    @Test
    void t1721_une_region_au_meme_impact_et_a_une_autre_empreinte_est_un_ecart() {
        FieldDivergences ecarts = new FieldDivergences();
        assertEquals(1, ecarts.compare(7, champ(0, 3, 0xAA, 2, 9, 0xBC), champ(0, 3, 0xAA, 2, 9, 0xBB)));
        assertEquals(new FieldDivergences.View(1, new java.util.TreeSet<>(Set.of(2))), ecarts.of(7));
        assertNull(ecarts.of(8), "un autre engin n'a rien");
    }

    @Test
    void t1721_une_region_manquante_ou_en_retard_n_en_est_pas_un() {
        FieldDivergences ecarts = new FieldDivergences();
        assertEquals(0, ecarts.compare(7, champ(0, 3, 0xAA), champ(0, 3, 0xAA, 2, 9, 0xBB)), "il lui manquait la région 2");
        assertEquals(0, ecarts.compare(7, champ(2, 8, 0xBC), champ(2, 9, 0xBB)), "il était en retard d'un impact");
        assertEquals(0, ecarts.compare(7, champ(2, 9, 0xBB), champ()), "le serveur l'a remise à plat");
        assertEquals(0, ecarts.compare(7, null, champ(2, 9, 0xBB)), "son champ vient de naître");
        assertEquals(0, ecarts.compare(7, champ(2, 9, 0xBB), null));
        assertNull(ecarts.of(7));
    }

    @Test
    void t1721_les_ecarts_s_ajoutent_puis_s_oublient() {
        FieldDivergences ecarts = new FieldDivergences();
        assertEquals(1, ecarts.compare(7, champ(5, 1, 0x1), champ(5, 1, 0x2)));
        assertEquals(2, ecarts.compare(7, champ(2, 4, 0x1, 5, 2, 0x1), champ(2, 4, 0x2, 5, 2, 0x2)));
        assertEquals(new FieldDivergences.View(3, new java.util.TreeSet<>(Set.of(2, 5))), ecarts.of(7));
        ecarts.compare(8, champ(0, 1, 0x1), champ(0, 1, 0x2));
        ecarts.forget(7);
        assertNull(ecarts.of(7));
        assertEquals(1, ecarts.of(8).count());
        ecarts.clear();
        assertNull(ecarts.of(8));
    }

    @Test
    void t1721_un_bloc_illisible_ne_conclut_rien() {
        FieldDivergences ecarts = new FieldDivergences();
        assertEquals(0, ecarts.compare(7, new byte[] {2, 0}, champ(2, 9, 0xBB)));
        assertNull(ecarts.of(7));
    }
}
