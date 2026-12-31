package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-1428 : le LOD de déformation (14.7, R-1250, R-1251, T-853) : l'écart de distance ne fait jamais disparaître un cabossage. */
class DeformLodTest {

    @Test
    @DisplayName("T-1428 : les seuils de 14.7 — 200, 80, 30, 10 px — font les bandes, et le niveau suit la bande")
    void bands() {
        // Aux seuils mêmes, 14.7 est sans équivoque : 200 ≥ taille > 80 est la bande de Q-3.
        assertEquals(0, DeformLod.target(200.5f));
        assertEquals(1, DeformLod.target(200.0f));
        assertEquals(1, DeformLod.target(80.5f));
        assertEquals(2, DeformLod.target(80.0f));
        assertEquals(2, DeformLod.target(30.5f));
        assertEquals(3, DeformLod.target(30.0f));
        assertEquals(3, DeformLod.target(10.5f));
        assertEquals(4, DeformLod.target(10.0f));
        assertEquals(0, DeformLod.target(500.0f));
        assertEquals(1, DeformLod.target(150.0f));
        assertEquals(2, DeformLod.target(50.0f));
        assertEquals(3, DeformLod.target(20.0f));
        assertEquals(4, DeformLod.target(5.0f));
        assertEquals(4, DeformLod.effective(4, 0), "de près : le niveau global");
        assertEquals(3, DeformLod.effective(4, 1));
        assertEquals(2, DeformLod.effective(4, 2));
        assertEquals(1, DeformLod.effective(4, 3));
        assertEquals(1, DeformLod.effective(4, 4), "de loin : jamais zéro, le plastique se montre à toute distance (R-1250)");
        assertEquals(0, DeformLod.effective(0, 2), "un niveau global nul ne se relève pas par la distance");
        assertEquals(1, DeformLod.effective(1, 0));
        assertEquals(1, DeformLod.effective(2, 3));
    }

    @Test
    @DisplayName("T-1428 : à toute distance de rendu, une assembly à champ garde au moins Q-1 (T-853)")
    void neverBelowQ1() {
        for (int global = 1; global <= 4; global++) {
            for (float px = 0.01f; px < 1000.0f; px *= 1.3f) {
                int level = DeformLod.effective(global, DeformLod.target(px));
                assertTrue(level >= 1, "global " + global + " à " + px + " px");
                assertTrue(level <= global);
            }
        }
    }

    @Test
    @DisplayName("T-1428 : l'hystérésis de 10 % : on ne franchit un seuil qu'au-delà, dans les deux sens (R-1251)")
    void hysteresis() {
        // Bande 1 (80-200 px) : on y reste entre 72 px (80 − 10 %) et 220 px (200 + 10 %).
        assertEquals(1, DeformLod.band(1, 79.0f), "sous le seuil, mais dans la marge");
        assertEquals(1, DeformLod.band(1, 72.5f));
        assertEquals(2, DeformLod.band(1, 71.0f), "au-delà de la marge");
        assertEquals(2, DeformLod.band(2, 85.0f), "au-dessus du seuil, mais dans la marge, de l'autre côté : 80 × 1,1 = 88");
        assertEquals(2, DeformLod.band(2, 87.0f));
        assertEquals(1, DeformLod.band(2, 89.0f));
        assertEquals(0, DeformLod.band(1, 221.0f));
        assertEquals(0, DeformLod.band(0, 199.0f), "la bande 0 ne se quitte qu'à 180 px");
        assertEquals(0, DeformLod.band(0, 181.0f));
        assertEquals(1, DeformLod.band(0, 179.0f));
        // Une assembly neuve n'a pas d'hystérésis.
        assertEquals(1, DeformLod.band(null, 150.0f));
        // Un saut de plusieurs bandes à la fois est suivi.
        assertEquals(4, DeformLod.band(0, 1.0f));
        assertEquals(0, DeformLod.band(4, 1000.0f));
    }

    @Test
    @DisplayName("T-1428 : une assembly qui oscille autour d'un seuil ne change pas de niveau à chaque image")
    void noFlicker() {
        DeformLod lod = new DeformLod();
        int changes = 0;
        int previous = lod.level(7, 4, 82.0f);
        lod.endFrame();
        for (int frame = 0; frame < 200; frame++) {
            float px = 80.0f + (frame % 2 == 0 ? 3.0f : -3.0f);
            int level = lod.level(7, 4, px);
            if (level != previous) {
                changes++;
            }
            previous = level;
            lod.endFrame();
        }
        assertEquals(0, changes);
    }

    @Test
    @DisplayName("T-1428 : l'état d'une assembly qu'une frame n'a pas vue est oublié, la suivante repart sans hystérésis")
    void forgetsUnseen() {
        DeformLod lod = new DeformLod();
        lod.level(1, 4, 150.0f);
        lod.level(2, 4, 150.0f);
        lod.endFrame();
        assertEquals(2, lod.tracked());
        lod.level(1, 4, 150.0f);
        lod.endFrame();
        assertEquals(1, lod.tracked());
        assertEquals(-1, lod.bandOf(2));
        assertEquals(1, lod.bandOf(1));
    }

    @Test
    @DisplayName("T-1644 : le plancher d'une definition relève la distance et le budget, jamais une déformation éteinte (R-1250)")
    void definitionFloor() {
        assertEquals(3, DeformLod.floored(1, 1, 3), "ni la distance ni le budget ne descendent sous le plancher");
        assertEquals(4, DeformLod.floored(4, 4, 2), "il ne plafonne rien");
        assertEquals(2, DeformLod.floored(2, 4, 0), "sans plancher");
        assertEquals(0, DeformLod.floored(0, 0, 4), "éteinte, elle le reste");
    }

    @Test
    @DisplayName("T-1428 : la taille apparente : le diamètre projeté sur la hauteur de la fenêtre ; dedans, l'infini")
    void projectedSize() {
        // 1080 px, fov 70° : focal = 1 / tan(35°) ; sphère de rayon 1 m à 10 m.
        float focal = (float) (1.0 / Math.tan(Math.toRadians(35.0)));
        assertEquals(1080.0f * 1.0f * focal / 10.0f, DeformLod.projectedPx(1080.0f, focal, 1.0f, 10.0f), 1e-3f);
        assertEquals(Float.POSITIVE_INFINITY, DeformLod.projectedPx(1080.0f, focal, 3.0f, 2.0f));
        assertEquals(Float.POSITIVE_INFINITY, DeformLod.projectedPx(1080.0f, focal, 3.0f, 3.0f));
    }
}
