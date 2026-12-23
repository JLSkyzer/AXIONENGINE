package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.net.LegsMessage;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-1001 — le niveau de détail de la pose des pattes (ADR-219 D10) : le rythme baisse avec la distance, la pose reste exacte. */
class LegPoseLodTest {

    @Test
    @DisplayName("T-1001 : l'intervalle croît par paliers avec la distance, de zéro (chaque image) à un tick (le serveur)")
    void intervalle() {
        assertEquals(0.0, LegPoseLod.interval(0.0));
        assertEquals(0.0, LegPoseLod.interval(LegPoseLod.NEAR - 0.01));
        assertEquals(0.25, LegPoseLod.interval(LegPoseLod.NEAR));
        assertEquals(0.5, LegPoseLod.interval(LegPoseLod.MID));
        assertEquals(1.0, LegPoseLod.interval(LegPoseLod.FAR));
        assertEquals(1.0, LegPoseLod.interval(1.0e6));
        assertEquals(0.0, LegPoseLod.interval(Double.NaN), "une distance inconnue se repose à chaque image");
    }

    @Test
    @DisplayName("T-1001 : une pose gardée se refait quand elle est trop vieille, jamais calculée ou venue du futur")
    void due() {
        assertTrue(LegPoseLod.due(Double.NaN, 10.0, 100.0), "jamais calculée");
        assertTrue(LegPoseLod.due(10.0, 10.0, 5.0), "près : à chaque image");
        assertFalse(LegPoseLod.due(10.0, 10.2, 100.0), "loin : gardée un tick");
        assertTrue(LegPoseLod.due(10.0, 11.0, 100.0));
        assertFalse(LegPoseLod.due(10.0, 10.1, 40.0));
        assertTrue(LegPoseLod.due(10.0, 10.25, 40.0));
        assertTrue(LegPoseLod.due(12.0, 10.0, 100.0), "le rendu a reculé");
    }

    @Test
    @DisplayName("T-1001 : la pose gardée est celle qu'on refait : merge(posed) rend exactement merge(chaînes, pattes)")
    void gardeeEgaleRefaite() {
        LegPoses.Chain chaine = new LegPoses.Chain(new int[] {1, 2, 3},
                new float[][] {{0f, 1f, 0f}, {0f, 0.5f, 0f}, {0f, 0f, 0f}},
                new float[][] {{0f, 0f, 0f, 1f}, {0f, 0f, 0f, 1f}, {0f, 0f, 0f, 1f}});
        LegsMessage.Leg patte = new LegsMessage.Leg(0, 0, 0f, 0, new float[] {0f, 1f, 0f, 0.2f, 0.5f, 0f, 0f, 0f, 0f});
        var directe = LegPoses.merge(null, List.of(chaine), List.of(patte));
        var gardee = LegPoses.merge(null, LegPoses.posed(List.of(chaine), List.of(patte)));
        assertEquals(directe.nodes().length, gardee.nodes().length);
        assertTrue(java.util.Arrays.equals(directe.nodes(), gardee.nodes()));
        assertTrue(java.util.Arrays.equals(directe.deltas(), gardee.deltas()));
        assertEquals(null, LegPoses.merge(null, java.util.Map.of()), "sans nodes menés, les pistes telles quelles");
    }
}
