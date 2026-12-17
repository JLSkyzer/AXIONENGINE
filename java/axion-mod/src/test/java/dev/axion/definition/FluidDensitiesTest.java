package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-213 D3 : la densité qu'un mod enregistre pour un type de fluide. */
class FluidDensitiesTest {

    private static List<String> refus(String json) {
        return FluidDensities.load(VehicleSpecTest.source(Map.of("m:axion/fluids/x.json", json))).refusals();
    }

    @Test
    @DisplayName("ADR-213 D3 : le fichier fluids/<chemin>.json règle le type <ns>:<chemin>")
    void identifiant() {
        FluidDensities lues = FluidDensities.load(VehicleSpecTest.source(Map.of(
                "minecraft:axion/fluids/water.json", "{\"schema\": 1, \"density\": 1025}",
                "monmod:axion/fluids/gaz/leger.json", "{\"schema\": 1, \"density\": -2}")));
        assertEquals(Map.of("minecraft:water", 1025f, "monmod:gaz/leger", -2f), lues.densities());
        assertTrue(lues.refusals().isEmpty(), lues.refusals().toString());
        assertTrue(FluidDensities.empty().densities().isEmpty());
    }

    @Test
    @DisplayName("R-580 : une faute refuse le fichier, nommé, et laisse les autres")
    void fautes() {
        FluidDensities lues = FluidDensities.load(VehicleSpecTest.source(
                Map.of("m:axion/fluids/bon.json", "{\"schema\": 1, \"density\": 900}",
                        "m:axion/fluids/mauvais.json", "{")));
        assertEquals(Map.of("m:bon", 900f), lues.densities());
        assertEquals(1, lues.refusals().size());
        assertTrue(lues.refusals().get(0).contains("mauvais.json"), lues.refusals().toString());
        for (String[] cas : new String[][] {
            {"{\"schema\": 2, \"density\": 900}", "$.schema"},
            {"{\"density\": 900}", "$.schema"},
            {"{\"schema\": 1}", "$.density"},
            {"{\"schema\": 1, \"density\": \"lourde\"}", "$.density"},
            {"{\"schema\": 1, \"density\": 200000}", "$.density"},
            {"{\"schema\": 1, \"density\": 900, \"couleur\": 1}", "$.couleur"},
            {"[1]", "$"},
        }) {
            List<String> refus = refus(cas[0]);
            assertEquals(1, refus.size(), cas[0]);
            assertTrue(refus.get(0).contains(cas[1]), cas[0] + " : " + refus);
        }
    }
}
