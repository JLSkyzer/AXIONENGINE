package dev.axion.forge.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.debug.DebugBoxes;
import dev.axion.debug.DebugOverlays;
import dev.axion.debug.DeformColors;
import org.junit.jupiter.api.Test;

/** Le tracé des overlays d'ADR-249 côté renderer : T-1735. */
class DebugDeformRendererTest {

    @Test
    void t1735_chaque_overlay_a_sa_couleur_et_sa_legende_et_les_assets_ne_se_demandent_que_pour_ceux_qui_s_y_placent() {
        for (DebugOverlays.Overlay overlay : DebugOverlays.Overlay.values()) {
            assertFalse(DebugOverlayRenderer.legendOf(overlay).isEmpty(), overlay.name());
        }
        assertEquals(DeformColors.level(6), DebugOverlayRenderer.colorOf(DebugOverlays.Overlay.DEFORM_HEAT, 6));
        assertEquals(DeformColors.TORN_COLOR,
                DebugOverlayRenderer.colorOf(DebugOverlays.Overlay.STRAIN, DeformColors.TORN));
        assertEquals(DeformColors.ANCHOR,
                DebugOverlayRenderer.colorOf(DebugOverlays.Overlay.DEFORM_LATTICE, DeformColors.ANCHORED));
        assertEquals(DebugBoxes.stageColor(3), DebugOverlayRenderer.colorOf(DebugOverlays.Overlay.PARTS, 3));

        DebugOverlays overlays = new DebugOverlays();
        assertFalse(DebugDamageDraw.needsAssets(overlays));
        overlays.set(DebugOverlays.Overlay.COLLIDERS, true);
        overlays.set(DebugOverlays.Overlay.NETWORK, true);
        assertFalse(DebugDamageDraw.needsAssets(overlays));
        overlays.set(DebugOverlays.Overlay.SUBZONES, true);
        assertTrue(DebugDamageDraw.needsAssets(overlays));
    }
}
