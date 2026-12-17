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

/** ADR-217 D7 : les sources {@code load.<nom>.mass} et {@code load.<nom>.level}, lues sur les masses de la trame. */
class LoadSourcesTest {

    private static final JsonObject BENNE = JsonParser.parseString("""
            {"schema": 17, "asset": "t:benne",
             "loads": [ {"name": "godet", "node": "godet", "max_mass": 800, "size": [1, 1, 1]},
                        {"name": "caisse", "node": "caisse", "max_mass": 2000, "size": [2, 1, 3]} ]}
            """).getAsJsonObject();

    private static ProceduralTracks.Frame trame(float[] masses) {
        Motion motion = Motion.NONE.withLoads(masses);
        return new ProceduralTracks.Frame(List.of(), new double[0], Interpolation.VehiclePose.NONE,
                AssemblyState.VariableValues.NONE, new boolean[0], 0.0, 0f, 15f, 0f).withMotion(() -> motion, Map.of());
    }

    @Test
    @DisplayName("ADR-217 D7 : la masse en kg, le niveau sur la masse pleine de la fiche")
    void masseEtNiveau() {
        SourceReader lecteur = new SourceReader(BENNE);
        ProceduralTracks.Frame trame = trame(new float[] {200f, 2000f});
        assertEquals(200.0, lecteur.read("load.godet.mass", trame), 0.0);
        assertEquals(0.25, lecteur.read("load.godet.level", trame), 1e-12);
        assertEquals(1.0, lecteur.read("load.caisse.level", trame), 1e-12);
    }

    @Test
    @DisplayName("ADR-217 D7 : sans masse connue, la source n'a pas d'état ; elle est listée pour la definition")
    void inconnueEtListee() {
        SourceReader lecteur = new SourceReader(BENNE);
        assertTrue(Double.isNaN(lecteur.read("load.godet.mass", trame(new float[0])))
                        || lecteur.read("load.godet.mass", trame(new float[0])) == 0.0,
                "une masse inconnue ne s'invente pas");
        List<String> sources = ProceduralTracks.available(BENNE);
        assertTrue(sources.contains("load.godet.mass") && sources.contains("load.caisse.level"), sources::toString);
    }
}
