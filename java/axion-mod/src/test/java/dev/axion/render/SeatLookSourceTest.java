package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-208 D4, T-454 : les sources {@code seat.<n>.look_*}, connues ici ou reçues du serveur. */
class SeatLookSourceTest {

    private static final JsonObject ROOT = JsonParser.parseString("""
            { "schema": 14, "seats": [ { "name": "pilote" }, { "name": "tireur", "look": true } ] }
            """).getAsJsonObject();

    private static final SourceReader LECTEUR = new SourceReader(ROOT);

    private static ProceduralTracks.Frame trame() {
        return ProceduralTracks.Frame.ofWheels(List.of(), new double[0]);
    }

    private static double lire(ProceduralTracks.Frame trame, String source) {
        return LECTEUR.read(source, trame);
    }

    @Test
    @DisplayName("le regard connu de ce côté prime ; sinon la lecture reçue ; sinon il n'est pas connu")
    void connuPuisRecu() {
        ProceduralTracks.Frame vide = trame();
        assertEquals(Double.NaN, lire(vide, "seat.tireur.look_yaw"), "NaN, comme un siège qui manque à la trame");
        ProceduralTracks.Frame recue = vide.withMotion(() -> Motion.NONE,
                Map.of("seat.tireur.look_yaw", 1.25f, "seat.tireur.look_pitch", -0.5f));
        assertEquals(1.25, lire(recue, "seat.tireur.look_yaw"));
        assertEquals(-0.5, lire(recue, "seat.tireur.look_pitch"));
        ProceduralTracks.Frame connue = recue.withGazes(new float[] {Float.NaN, Float.NaN, 0.75f, 0.25f});
        assertEquals(0.75, lire(connue, "seat.tireur.look_yaw"));
        assertEquals(0.25, lire(connue, "seat.tireur.look_pitch"));
        ProceduralTracks.Frame inconnue = recue.withGazes(new float[] {Float.NaN, Float.NaN, Float.NaN, Float.NaN});
        assertEquals(1.25, lire(inconnue, "seat.tireur.look_yaw"));
    }

    @Test
    @DisplayName("les copies d'une trame gardent les regards")
    void copies() {
        ProceduralTracks.Frame connue = trame().withGazes(new float[] {Float.NaN, Float.NaN, 0.75f, 0.25f});
        for (ProceduralTracks.Frame copie : List.of(connue.from(1),
                connue.withParameters(() -> ProceduralTracks.ParameterValues.NONE),
                connue.withSensors(dev.axion.net.AssemblyState.SensorCounts.NONE),
                connue.withMotion(() -> Motion.NONE, Map.of()))) {
            assertEquals(0.75, lire(copie, "seat.tireur.look_yaw"));
        }
    }
}
