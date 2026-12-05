package dev.axion.diag;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-192 D8 : {@code overlay.enabled} dit si l'overlay se montre, la touche des Contrôles le bascule (D11). */
class OverlayVisibilityTest {

    private final OverlayVisibility visibility = new OverlayVisibility();

    @Test
    @DisplayName("La touche bascule ce que l'option dit")
    void touche() {
        assertFalse(visibility.visible(false));
        visibility.toggle(false);
        assertTrue(visibility.visible(false));
        visibility.toggle(false);
        assertFalse(visibility.visible(false));
    }

    @Test
    @DisplayName("Une option changée reprend la main sur la touche")
    void option() {
        visibility.toggle(false);
        assertTrue(visibility.visible(true));
        visibility.toggle(true);
        assertFalse(visibility.visible(true));
        assertFalse(visibility.visible(false));
        assertTrue(visibility.visible(true));
    }
}
