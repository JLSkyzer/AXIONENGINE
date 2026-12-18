package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.net.AssemblyState;
import dev.axion.net.Interpolation;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-973, ADR-216 D5 : les sources {@code surface.<nom>.speed} et {@code .travel}, lues sur la trame. */
class MovingSurfaceSourcesTest {

    private static final JsonObject TAPIS = JsonParser.parseString("""
            {"schema": 18, "asset": "t:tapis",
             "moving_surfaces": [ {"name": "bande", "node": "belt", "velocity": [0, 0, -2], "max_angle": 0.79},
                                  {"name": "rampe", "node": "ramp", "velocity": [3, 0, 4], "max_angle": 1.0} ]}
            """).getAsJsonObject();

    private static ProceduralTracks.Frame trame(double[] surfaces) {
        Motion motion = Motion.NONE.withMovingSurfaces(surfaces);
        return new ProceduralTracks.Frame(List.of(), new double[0], Interpolation.VehiclePose.NONE,
                AssemblyState.VariableValues.NONE, new boolean[0], 0.0, 0f, 15f, 0f).withMotion(() -> motion, Map.of());
    }

    @Test
    @DisplayName("T-973 : la vitesse commandée et le parcours de chaque surface, dans l'ordre de la definition")
    void vitesseEtParcours() {
        SourceReader lecteur = new SourceReader(TAPIS);
        ProceduralTracks.Frame trame = trame(new double[] {-1.0, 12.5, 5.0, -3.0});
        assertEquals(-1.0, lecteur.read("surface.bande.speed", trame), 0.0);
        assertEquals(12.5, lecteur.read("surface.bande.travel", trame), 0.0);
        assertEquals(5.0, lecteur.read("surface.rampe.speed", trame), 0.0);
        assertEquals(-3.0, lecteur.read("surface.rampe.travel", trame), 0.0);
    }

    @Test
    @DisplayName("T-973 : inconnue, pas d'état ; listée pour la definition")
    void inconnueEtListee() {
        SourceReader lecteur = new SourceReader(TAPIS);
        double lu = lecteur.read("surface.bande.speed", trame(new double[0]));
        assertTrue(Double.isNaN(lu) || lu == 0.0, "une vitesse inconnue ne s'invente pas : " + lu);
        List<String> sources = ProceduralTracks.available(TAPIS);
        assertTrue(sources.contains("surface.bande.speed") && sources.contains("surface.rampe.travel"),
                sources::toString);
    }

    @Test
    @DisplayName("T-973 : la vitesse d'une surface est sa norme signée par la commande")
    void vitesseCommandee() {
        List<dev.axion.definition.MovingSurfaces.Surface> surfaces = dev.axion.definition.MovingSurfaces.of(TAPIS);
        assertEquals(-2.5, dev.axion.definition.MovingSurfaces.speed(surfaces.get(1), -0.5f), 1e-6);
    }
}
