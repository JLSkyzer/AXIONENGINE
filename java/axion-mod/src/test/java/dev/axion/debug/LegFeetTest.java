package dev.axion.debug;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-1000 — les traits de l'overlay {@code legs} (ADR-219 D9). */
class LegFeetTest {

    private static LegFeet.Foot pied(String nom, double x, double z, boolean porte) {
        return new LegFeet.Foot(nom, new double[] {x, 10.0, z}, porte);
    }

    private static final List<LegFeet.Foot> QUATRE = List.of(pied("av_g", -1, -1, true), pied("av_d", 1, -1, true),
            pied("ar_g", -1, 1, false), pied("ar_d", 1, 1, true));

    @Test
    @DisplayName("T-1000 : une croix de trois traits par pied, vert s'il porte, orange en l'air, relative à la caméra")
    void croix() {
        float[] portent = LegFeet.crosses(QUATRE, true, 0.5, 8.0, 0.0);
        float[] enLAir = LegFeet.crosses(QUATRE, false, 0.5, 8.0, 0.0);
        assertEquals(3 * 18, portent.length);
        assertEquals(18, enLAir.length);
        // le premier trait de la croix du pied av_g : horizontal selon x, centré sur le pied
        assertEquals(-1 - 0.5 - LegFeet.MARK, portent[0], 1e-6);
        assertEquals(10.0 - 8.0, portent[1], 1e-6);
        assertEquals(-1.0, portent[2], 1e-6);
        assertEquals(-1 - 0.5 + LegFeet.MARK, portent[3], 1e-6);
        // le pied en l'air, ar_g, est le seul de la liste orange
        assertEquals(-1 - 0.5 - LegFeet.MARK, enLAir[0], 1e-6);
        assertEquals(1.0, enLAir[2], 1e-6);
    }

    @Test
    @DisplayName("T-1000 : le polygone d'appui joint les pieds qui portent, dans l'ordre autour de leur centre")
    void polygone() {
        List<LegFeet.Foot> ordre = LegFeet.supportOrder(QUATRE);
        assertEquals(3, ordre.size(), "le pied en l'air n'y est pas");
        assertTrue(ordre.stream().noneMatch(pied -> pied.leg().equals("ar_g")));
        float[] traits = LegFeet.polygon(QUATRE, 0, 0, 0);
        assertEquals(3 * 6, traits.length, "trois pieds, trois arêtes, la dernière referme");
        for (int arete = 0; arete < 3; arete++) {
            int suivante = (arete + 1) % 3;
            for (int axe = 0; axe < 3; axe++) {
                assertEquals(traits[arete * 6 + 3 + axe], traits[suivante * 6 + axe], 1e-6, "chaque arête part d'où la précédente finit");
            }
        }
    }

    @Test
    @DisplayName("T-1000 : sous deux pieds qui portent, pas de polygone ; deux pieds, un trait ; aucun pied, rien")
    void bornes() {
        assertEquals(0, LegFeet.polygon(List.of(), 0, 0, 0).length);
        assertEquals(0, LegFeet.polygon(List.of(pied("a", 0, 0, true), pied("b", 1, 0, false)), 0, 0, 0).length);
        assertEquals(6, LegFeet.polygon(List.of(pied("a", 0, 0, true), pied("b", 1, 0, true)), 0, 0, 0).length);
        assertEquals(0, LegFeet.crosses(List.of(), true, 0, 0, 0).length);
    }
}
