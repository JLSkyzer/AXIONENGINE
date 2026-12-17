package dev.axion.seat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-208 D3, tranche 3 : ce que les paires de touches de tangage, roulis et lacet posent dans l'entrée. */
class VehicleAttitudeInputTest {

    @Test
    @DisplayName("une paire de touches vaut 1, -1, ou 0 quand les deux ou aucune sont tenues")
    void paire() {
        assertEquals(1f, VehicleInput.ofKeyPair(true, false));
        assertEquals(-1f, VehicleInput.ofKeyPair(false, true));
        assertEquals(Float.floatToRawIntBits(0f), Float.floatToRawIntBits(VehicleInput.ofKeyPair(true, true)));
        assertEquals(Float.floatToRawIntBits(0f), Float.floatToRawIntBits(VehicleInput.ofKeyPair(false, false)));
    }

    @Test
    @DisplayName("tangage, roulis et lacet rejoignent ce que le clavier de conduite commande, sans y toucher")
    void attitude() {
        VehicleInput clavier = VehicleInput.ofKeys(1f, -1f, true, (byte) 2, 0x8101);
        VehicleInput voulue = clavier.withAttitude(1f, -1f, 1f);
        assertEquals(new VehicleInput(1f, 0f, 1f, 0f, 1f, (byte) 2, 0x8101, 1f, -1f, 1f), voulue);
        assertSame(clavier, clavier.withAttitude(0f, 0f, 0f), "sans touche, la même entrée");
    }
}
