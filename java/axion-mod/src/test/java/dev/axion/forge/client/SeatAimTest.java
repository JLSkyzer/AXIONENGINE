package dev.axion.forge.client;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.axion.definition.Seating;
import dev.axion.seat.Gaze;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-208, clôture : les regards que le conducteur prédit lit, le sien et ceux que le serveur a envoyés. */
class SeatAimTest {

    private static Seating.Seat siege(String nom, boolean regard) {
        return new Seating.Seat(nom, 0, false, List.of(), 0, List.of(), null, List.of(), regard);
    }

    private static final List<Seating.Seat> SIEGES =
            List.of(siege("pilote", true), siege("tireur", true), siege("radio", false));

    private static final Map<String, Float> RECUES = Map.of("seat.pilote.look_yaw", 3f, "seat.tireur.look_yaw", 1.25f,
            "seat.tireur.look_pitch", -0.5f);

    @Test
    @DisplayName("le regard du siège prédit est celui de son entrée ; celui d'un autre siège, la dernière lecture reçue")
    void sienEtRecus() {
        Gaze sien = Gaze.look(90, 45);
        assertArrayEquals(new float[] {sien.yawRadians(), sien.pitchRadians(), 1.25f, -0.5f, Float.NaN, Float.NaN},
                SeatAim.gazes(SIEGES, 0, sien, RECUES));
    }

    @Test
    @DisplayName("sans lecture reçue le regard d'un autre siège reste inconnu ; sans siège qui regarde, rien")
    void inconnus() {
        Gaze sien = Gaze.look(90, 45);
        assertArrayEquals(new float[] {Float.NaN, Float.NaN, sien.yawRadians(), sien.pitchRadians(), Float.NaN,
                Float.NaN}, SeatAim.gazes(SIEGES, 1, sien, Map.of()));
        assertEquals(0, SeatAim.gazes(SIEGES.subList(2, 3), 0, sien, RECUES).length);
    }
}
