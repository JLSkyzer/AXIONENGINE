package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.net.AssemblyState;
import dev.axion.net.Interpolation;
import dev.axion.physics.TrackReport;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * ADR-217 D6 : les sources {@code track.<n>.*} et {@code road_wheel.<node>.compression} — au serveur et au client qui
 * prédit, le rapport du natif ; chez un passager, la lecture que le serveur envoie pour ce que la definition affiche.
 */
class TrackSourcesTest {

    private static final JsonObject CHAR = JsonParser.parseString("""
            {"schema": 18, "asset": "t:char", "kind": "vehicle",
             "vehicle": {"tracks": {"steering": {"mode": "differential", "max_torque": 1000},
               "list": [
                 {"name": "gauche", "inertia": 100,
                  "sprocket": {"node": "bg", "radius": 0.4}, "idler": {"node": "tg", "radius": 0.3},
                  "road_wheels": [{"node": "g1", "radius": 0.3}, {"node": "g2", "radius": 0.3}]},
                 {"name": "droite", "inertia": 100,
                  "sprocket": {"node": "bd", "radius": 0.4}, "idler": {"node": "td", "radius": 0.3},
                  "road_wheels": [{"node": "d1", "radius": 0.3}, {"node": "d2", "radius": 0.3}]}]}},
             "dashboard": {"gauges": [{"name": "bande", "kind": "bar", "source": "track.gauche.speed",
                                       "min": -10, "max": 10}]}}
            """).getAsJsonObject();

    private static ProceduralTracks.Frame trame(Motion motion, Map<String, Float> recues) {
        return new ProceduralTracks.Frame(List.of(), new double[0], Interpolation.VehiclePose.NONE,
                AssemblyState.VariableValues.NONE, new boolean[0], 0.0, 0f, 15f, 0f).withMotion(() -> motion, recues);
    }

    private static TrackReport rapport(int rang, float vitesse, double chemin, float... compression) {
        float[] galets = new float[TrackReport.MAX_ROAD_WHEELS];
        System.arraycopy(compression, 0, galets, 0, compression.length);
        return new TrackReport(1, 1, rang, rang == 0 ? TrackReport.ON_GROUND : 0, vitesse, 0.05f, 0.02f, 19_800f, 0.75f,
                chemin, galets);
    }

    @Test
    @DisplayName("ADR-217 D6 : au serveur, le rapport du natif ; une chenille sans rapport n'a pas de valeur")
    void auServeur() {
        SourceReader lecteur = new SourceReader(CHAR);
        Motion motion = Motion.NONE.withTracks(List.of(rapport(0, 3.5f, 12_345.678_9, 0.25f, -0.5f),
                rapport(1, -1f, 7.0, 0.1f, 0.2f)));
        ProceduralTracks.Frame trame = trame(motion, Map.of());
        assertEquals(3.5, lecteur.read("track.gauche.speed", trame), 1e-6);
        assertEquals(-1.0, lecteur.read("track.droite.speed", trame), 1e-6);
        assertEquals(12_345.678_9, lecteur.read("track.gauche.travel", trame), 5e-3, "f32 : le millimètre à 12 km");
        assertEquals(1.0, lecteur.read("track.gauche.on_ground", trame));
        assertEquals(0.0, lecteur.read("track.droite.on_ground", trame));
        assertEquals(0.05, lecteur.read("track.gauche.slip", trame), 1e-6);
        assertEquals(0.02, lecteur.read("track.gauche.slip_lateral", trame), 1e-6);
        assertEquals(19_800.0, lecteur.read("track.gauche.load", trame), 1e-3);
        assertEquals(0.25, lecteur.read("road_wheel.g1.compression", trame), 1e-6);
        assertEquals(-0.5, lecteur.read("road_wheel.g2.compression", trame), 1e-6);
        assertEquals(0.1, lecteur.read("road_wheel.d1.compression", trame), 1e-6);
        assertEquals(0.2, lecteur.read("road_wheel.d2.compression", trame), 1e-6);
        assertTrue(Double.isNaN(lecteur.read("track.gauche.speed", trame(Motion.NONE, Map.of()))), "sans rapport");
    }

    @Test
    @DisplayName("ADR-217 D6 : une chenille ou un galet que la definition n'a pas n'est pas une source")
    void inconnue() {
        SourceReader lecteur = new SourceReader(CHAR);
        for (String source : List.of("track.centre.speed", "track.gauche.vitesse", "road_wheel.g9.compression",
                "road_wheel.g1.speed", "track.gauche")) {
            org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                    () -> lecteur.read(source, trame(Motion.NONE, Map.of())), source);
        }
    }

    @Test
    @DisplayName("ADR-217 D6 : chez un passager, ce que la definition affiche se réplique et se relit à son nom")
    void chezUnPassager() {
        List<String> repliquees = ProceduralTracks.replicated(CHAR);
        assertTrue(repliquees.contains("track.gauche.speed"), repliquees.toString());
        // Les pistes que la déclaration des chenilles fait naître (ADR-217 D6) lisent leurs sources chez le passager.
        assertTrue(repliquees.contains("track.gauche.travel") && repliquees.contains("road_wheel.g1.compression"),
                repliquees.toString());
        SourceReader lecteur = new SourceReader(CHAR);
        ProceduralTracks.Frame passager = trame(Motion.NONE, Map.of("track.gauche.speed", 4.25f));
        assertEquals(4.25, lecteur.read("track.gauche.speed", passager), 1e-6,
                "la lecture reçue du serveur, que le passager ne calcule pas");
        List<String> disponibles = ProceduralTracks.available(CHAR);
        assertTrue(disponibles.contains("track.droite.slip_lateral"), disponibles.toString());
        assertTrue(disponibles.contains("road_wheel.d2.compression"), disponibles.toString());
    }
}
