package dev.axion.forge;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

import org.junit.jupiter.api.Test;

/** T-1614 : le terrain non chargé d'un client se construit sans la configuration du serveur, qu'un client distant n'a pas (A414). */
class UnloadedTerrainTest {

    @Test
    void leTerrainDuClientNeDemandeRienAuServeur() {
        assertDoesNotThrow(() -> UnloadedTerrain.ofClient(dimension -> false, 4));
    }
}
