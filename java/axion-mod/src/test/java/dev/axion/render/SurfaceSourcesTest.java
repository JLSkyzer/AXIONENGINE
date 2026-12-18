package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.net.AssemblyState;
import dev.axion.net.Interpolation;
import dev.axion.physics.SurfaceReport;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * ADR-214 D4 : les sources {@code surface.<n>.*} — au serveur et au client qui prédit, le rapport du natif ; chez un
 * passager, la lecture que le serveur envoie pour ce que la definition affiche.
 */
class SurfaceSourcesTest {

    private static final JsonObject AVION = JsonParser.parseString("""
            {"schema": 18, "asset": "t:avion", "kind": "vehicle",
             "aero": {"surfaces": [
               {"name": "aile", "node": "aile", "area": 4,
                "foil": {"cl_alpha": 5.5, "stall_angle": 14, "cd0": 0.02},
                "control": {"input": "roll", "rate": 60, "max_deflection": 10}}]},
             "dashboard": {"gauges": [{"name": "incidence", "kind": "bar", "source": "surface.aile.alpha",
                                       "min": -0.5, "max": 0.5}]}}
            """).getAsJsonObject();

    private static ProceduralTracks.Frame trame(Motion motion, Map<String, Float> recues) {
        return new ProceduralTracks.Frame(List.of(), new double[0], Interpolation.VehiclePose.NONE,
                AssemblyState.VariableValues.NONE, new boolean[0], 0.0, 0f, 15f, 0f).withMotion(() -> motion, recues);
    }

    @Test
    @DisplayName("ADR-214 D4 : au serveur, le rapport du natif ; une surface sans rapport n'a pas de valeur")
    void auServeur() {
        SourceReader lecteur = new SourceReader(AVION);
        Motion motion = Motion.NONE.withSurfaces(List.of(new SurfaceReport(3, 1, 0, SurfaceReport.STALLED, 0.12f,
                0.3f, 1500f)));
        ProceduralTracks.Frame trame = trame(motion, Map.of());
        assertEquals(0.12, lecteur.read("surface.aile.deflection", trame), 1e-6);
        assertEquals(0.3, lecteur.read("surface.aile.alpha", trame), 1e-6);
        assertEquals(1500.0, lecteur.read("surface.aile.lift", trame), 1e-3);
        assertEquals(1.0, lecteur.read("surface.aile.stalled", trame));
        assertTrue(Double.isNaN(lecteur.read("surface.aile.alpha", trame(Motion.NONE, Map.of()))), "sans rapport");
    }

    @Test
    @DisplayName("ADR-214 D4 : chez un passager, ce que la definition affiche se réplique et se relit à son nom")
    void chezUnPassager() {
        assertEquals(List.of("surface.aile.alpha"), ProceduralTracks.replicated(AVION));
        SourceReader lecteur = new SourceReader(AVION);
        ProceduralTracks.Frame passager = trame(Motion.NONE, Map.of("surface.aile.alpha", 0.25f));
        assertEquals(0.25, lecteur.read("surface.aile.alpha", passager), 1e-6,
                "la lecture reçue du serveur, que le passager ne calcule pas");
        assertTrue(Arrays.asList(ProceduralTracks.available(AVION).toArray()).contains("surface.aile.stalled"));
    }
}
