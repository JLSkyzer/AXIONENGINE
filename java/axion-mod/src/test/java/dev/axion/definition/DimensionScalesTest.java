package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.physics.DistanceScale;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-207 D5, CAP-113 : l'échelle des distances qu'un mod enregistre pour une dimension. */
class DimensionScalesTest {

    private static List<String> refus(String json) {
        return DimensionScales.load(VehicleSpecTest.source(Map.of("m:axion/dimensions/x.json", json))).refusals();
    }

    @Test
    @DisplayName("ADR-207 D5 : le fichier dimensions/<chemin>.json règle la dimension <ns>:<chemin>, défauts compris")
    void identifiantEtDefauts() {
        DimensionScales lues = DimensionScales.load(VehicleSpecTest.source(Map.of(
                "monmod:axion/dimensions/ciel.json", "{\"schema\": 1, \"scale\": 10}",
                "monmod:axion/dimensions/ile/haute.json",
                "{\"schema\": 1, \"scale\": 250, \"axes\": \"all\", \"near\": 8, \"far\": 40}")));
        assertEquals(DistanceScale.of(10), lues.scales().get("monmod:ciel"));
        assertEquals(new DistanceScale(250, DistanceScale.Axes.ALL, 8, 40), lues.scales().get("monmod:ile/haute"));
        assertTrue(lues.refusals().isEmpty(), lues.refusals().toString());
        assertTrue(DimensionScales.empty().scales().isEmpty());
    }

    @Test
    @DisplayName("ADR-211 D5 : au schéma 2, max_speed règle le plafond de vitesse, seul ou avec l'échelle")
    void plafondDeVitesse() {
        DimensionScales lues = DimensionScales.load(VehicleSpecTest.source(Map.of(
                "spacemod:axion/dimensions/orbit.json", "{\"schema\": 2, \"max_speed\": 30000}",
                "spacemod:axion/dimensions/deep.json",
                "{\"schema\": 2, \"scale\": 1000, \"axes\": \"all\", \"max_speed\": 100000}")));
        assertTrue(lues.refusals().isEmpty(), lues.refusals().toString());
        assertEquals(Map.of("spacemod:orbit", 30000.0, "spacemod:deep", 100000.0), lues.speedCaps());
        assertEquals(java.util.Set.of("spacemod:deep"), lues.scales().keySet(), "max_speed seul ne règle pas l'échelle");
    }

    @Test
    @DisplayName("T-469, ADR-212 D6 : au schéma 3, terrain dit qu'une dimension n'a pas de terrain, seul ou avec le reste")
    void terrain() {
        DimensionScales lues = DimensionScales.load(VehicleSpecTest.source(Map.of(
                "spacemod:axion/dimensions/orbit.json", "{\"schema\": 3, \"terrain\": \"none\"}",
                "spacemod:axion/dimensions/planet.json",
                "{\"schema\": 3, \"terrain\": \"normal\", \"max_speed\": 500}")));
        assertTrue(lues.refusals().isEmpty(), lues.refusals().toString());
        assertEquals(Map.of("spacemod:orbit", dev.axion.api.physics.DimensionTerrain.Terrain.NONE,
                "spacemod:planet", dev.axion.api.physics.DimensionTerrain.Terrain.NORMAL), lues.terrains());
        assertEquals(Map.of("spacemod:planet", 500.0), lues.speedCaps());
        assertTrue(lues.scales().isEmpty(), "terrain seul ne règle pas l'échelle");
    }

    @Test
    @DisplayName("R-580 : une faute refuse le fichier, nommé, et laisse les autres")
    void fautes() {
        DimensionScales lues = DimensionScales.load(VehicleSpecTest.source(
                Map.of("m:axion/dimensions/bon.json", "{\"schema\": 1, \"scale\": 4}",
                        "m:axion/dimensions/mauvais.json", "{")));
        assertEquals(DistanceScale.of(4), lues.scales().get("m:bon"));
        assertEquals(1, lues.refusals().size());
        assertTrue(lues.refusals().get(0).contains("mauvais.json"), lues.refusals().toString());
        for (String[] cas : new String[][] {
            {"{\"schema\": 4, \"scale\": 4}", "$.schema"},
            {"{\"schema\": 2, \"terrain\": \"none\"}", "$.terrain"},
            {"{\"schema\": 3, \"terrain\": \"vide\"}", "$.terrain"},
            {"{\"schema\": 3, \"terrain\": 0}", "$.terrain"},
            {"{\"schema\": 3}", "$.scale"},
            {"{\"schema\": 1, \"max_speed\": 900}", "$.max_speed"},
            {"{\"schema\": 2, \"max_speed\": 0}", "$.max_speed"},
            {"{\"schema\": 2, \"max_speed\": \"vite\"}", "$.max_speed"},
            {"{\"schema\": 2}", "$.scale"},
            {"{\"scale\": 4}", "$.schema"},
            {"{\"schema\": 1}", "$.scale"},
            {"{\"schema\": 1, \"scale\": 0.5}", "$.scale"},
            {"{\"schema\": 1, \"scale\": 20000}", "$.scale"},
            {"{\"schema\": 1, \"scale\": \"dix\"}", "$.scale"},
            {"{\"schema\": 1, \"scale\": 4, \"near\": 90}", "$.near"},
            {"{\"schema\": 1, \"scale\": 4, \"axes\": \"vertical\"}", "$.axes"},
            {"{\"schema\": 1, \"scale\": 4, \"couleur\": 1}", "$.couleur"},
        }) {
            List<String> refus = refus(cas[0]);
            assertEquals(1, refus.size(), cas[0]);
            assertTrue(refus.get(0).contains(cas[1]), cas[0] + " : " + refus);
        }
    }
}
