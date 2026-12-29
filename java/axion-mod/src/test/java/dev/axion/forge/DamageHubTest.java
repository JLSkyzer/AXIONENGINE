package dev.axion.forge;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-1510 : le facteur qu'un écouteur rend pour les chocs physiques est borné avant d'aller au natif (ADR-243 D3). */
class DamageHubTest {

    @Test
    @DisplayName("T-1510 : un facteur hors de [0, 1] est ramené à la borne, un facteur non fini ne change rien")
    void clamp() {
        assertEquals(0f, DamageHub.clamp(0f));
        assertEquals(0.5f, DamageHub.clamp(0.5f));
        assertEquals(1f, DamageHub.clamp(1f));
        assertEquals(1f, DamageHub.clamp(7f), "un écouteur n'aggrave pas");
        assertEquals(0f, DamageHub.clamp(-3f));
        assertEquals(1f, DamageHub.clamp(Float.NaN), "NaN ne refuse rien");
        assertEquals(1f, DamageHub.clamp(Float.POSITIVE_INFINITY));
        assertEquals(1f, DamageHub.clamp(Float.NEGATIVE_INFINITY));
    }
}
