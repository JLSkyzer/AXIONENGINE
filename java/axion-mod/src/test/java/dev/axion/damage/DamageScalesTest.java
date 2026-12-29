package dev.axion.damage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-1504 : les trois multiplicateurs de dégâts d'une dimension, bornés, surchargés clé par clé (ADR-243 D4). */
class DamageScalesTest {

    @Test
    @DisplayName("T-1504 : une valeur hors de 0..16, négative ou non finie est refusée, bornes comprises admises")
    void lesBornes() {
        assertEquals(0f, new DamageScales(0f, 0f, 0f).deform());
        assertEquals(16f, new DamageScales(16f, 16f, 16f).tear());
        assertThrows(IllegalArgumentException.class, () -> new DamageScales(-0.01f, 1f, 1f));
        assertThrows(IllegalArgumentException.class, () -> new DamageScales(1f, 16.01f, 1f));
        assertThrows(IllegalArgumentException.class, () -> new DamageScales(1f, 1f, Float.NaN));
        assertThrows(IllegalArgumentException.class, () -> new DamageScales(Float.POSITIVE_INFINITY, 1f, 1f));
    }

    @Test
    @DisplayName("T-1504 : la surcharge d'une dimension ne remplace que les clés qu'elle dit")
    void laSurchargeCleParCle() {
        DamageScales global = new DamageScales(2f, 3f, 4f);
        assertSame(global, global.with(null));
        assertEquals(global, global.with(new DamageScales.Override(null, null, null)));
        assertEquals(new DamageScales(0f, 3f, 4f), global.with(new DamageScales.Override(0f, null, null)));
        assertEquals(new DamageScales(2f, 0.5f, 4f), global.with(new DamageScales.Override(null, 0.5f, null)));
        assertEquals(new DamageScales(2f, 3f, 16f), global.with(new DamageScales.Override(null, null, 16f)));
        assertThrows(IllegalArgumentException.class, () -> new DamageScales.Override(17f, null, null));
        assertTrue(new DamageScales.Override(null, null, null).isEmpty());
        assertFalse(new DamageScales.Override(null, 1f, null).isEmpty());
    }

    @Test
    @DisplayName("T-1504 : le neutre est 1, 1, 1 et rien d'autre")
    void leNeutre() {
        assertTrue(DamageScales.NEUTRAL.isNeutral());
        assertFalse(new DamageScales(1f, 1f, 0.99f).isNeutral());
        assertFalse(new DamageScales(0f, 1f, 1f).isNeutral());
    }

    @Test
    @DisplayName("T-1504 : on n'envoie au natif que ce qui change, et un retour au neutre s'envoie")
    void cePartAuNatif() {
        DamageScales.Sent sent = new DamageScales.Sent();
        assertFalse(sent.changed(7L, DamageScales.NEUTRAL), "le natif part du neutre : rien à dire");
        DamageScales fort = new DamageScales(2f, 1f, 1f);
        assertTrue(sent.changed(7L, fort));
        assertFalse(sent.changed(7L, fort), "déjà envoyé");
        assertTrue(sent.changed(8L, fort), "une autre dimension a son propre état");
        assertTrue(sent.changed(7L, DamageScales.NEUTRAL), "le retour au neutre doit repartir");
        assertFalse(sent.changed(7L, DamageScales.NEUTRAL));
        sent.reset();
        assertTrue(sent.changed(8L, fort), "une session neuve n'a rien reçu");
    }
}
