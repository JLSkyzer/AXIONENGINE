package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.physics.DimensionEnvironment;
import dev.axion.api.physics.DimensionEnvironment.Air;
import dev.axion.api.physics.DimensionEnvironment.Vector;
import dev.axion.api.physics.DistanceScale;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-214 D1, CAP-83 : l'environnement d'une dimension, dans le fichier d'un mod et dans celui du serveur. */
class DimensionEnvironmentSpecTest {

    private static DimensionScales lire(String json) {
        return DimensionScales.load(VehicleSpecTest.source(Map.of("m:axion/dimensions/x.json", json)));
    }

    @Test
    @DisplayName("ADR-214 D1 : environment se lit, champ par champ, l'air vide étant l'air standard avec l'altitude")
    void contenu() {
        DimensionScales lues = lire("{\"schema\": 1, \"environment\": {\"gravity\": [0, -3.7, 0], \"wind\": [3, 0,"
                + " -1.5], \"air\": {\"density\": 0.02, \"scale_height\": 11100}}}");
        assertTrue(lues.refusals().isEmpty(), lues.refusals().toString());
        assertEquals(new DimensionEnvironment(new Vector(0, -3.7, 0), new Vector(3, 0, -1.5),
                new Air(0.02, Air.DEFAULT_REFERENCE_Y, 11100, Air.DEFAULT_TEMPERATURE)), lues.environments().get("m:x"));
        assertNull(lues.scales().get("m:x"), "sans scale, aucune échelle");

        DimensionScales vide = lire("{\"schema\": 1, \"scale\": 4, \"environment\": {\"air\": {}}}");
        assertEquals(DistanceScale.of(4), vide.scales().get("m:x"));
        assertEquals(new DimensionEnvironment(null, null, Air.STANDARD), vide.environments().get("m:x"));
        assertTrue(lire("{\"schema\": 1, \"scale\": 4}").environments().isEmpty());

        // ADR-214 D2 : les rafales, vertical et seed par défaut à 0 ; une graine au-delà de 2³¹ garde ses 32 bits.
        DimensionScales rafales = lire("{\"schema\": 1, \"environment\": {\"gusts\": {\"amplitude\": 4,"
                + " \"length\": 48, \"period\": 6}}}");
        assertEquals(new DimensionEnvironment.Gusts(4, 48, 6, 0, 0), rafales.environments().get("m:x").gusts());
        DimensionScales graine = lire("{\"schema\": 1, \"environment\": {\"gusts\": {\"amplitude\": 4,"
                + " \"length\": 48, \"period\": 6, \"vertical\": 0.3, \"seed\": 4294967295}}}");
        assertEquals(-1, graine.environments().get("m:x").gusts().seed());
    }

    @Test
    @DisplayName("ADR-214 D3 : une faute de l'environnement refuse le fichier, au champ nommé")
    void fautesDuContenu() {
        for (String[] cas : new String[][] {
            {"{\"schema\": 1}", "$.scale"},
            {"{\"schema\": 1, \"environment\": {}, \"near\": 8}", "$.near"},
            {"{\"schema\": 1, \"environment\": []}", "$.environment"},
            {"{\"schema\": 1, \"environment\": {\"gusts\": {}}}", "$.environment.gusts.amplitude"},
            {"{\"schema\": 1, \"environment\": {\"gusts\": {\"amplitude\": 4, \"length\": 0, \"period\": 6}}}",
                "$.environment.gusts.length"},
            {"{\"schema\": 1, \"environment\": {\"gusts\": {\"amplitude\": 4, \"length\": 9, \"period\": 6,"
                + " \"seed\": -1}}}", "$.environment.gusts.seed"},
            {"{\"schema\": 1, \"environment\": {\"gusts\": {\"amplitude\": 4, \"length\": 9, \"period\": 6,"
                + " \"rafale\": 1}}}", "$.environment.gusts.rafale"},
            {"{\"schema\": 1, \"environment\": {\"orage\": {}}}", "$.environment.orage"},
            {"{\"schema\": 1, \"environment\": {\"wind\": [1, 2]}}", "$.environment.wind"},
            {"{\"schema\": 1, \"environment\": {\"wind\": [1, \"a\", 2]}}", "$.environment.wind[1]"},
            {"{\"schema\": 1, \"environment\": {\"wind\": [20000, 0, 0]}}", "$.environment.wind"},
            {"{\"schema\": 1, \"environment\": {\"gravity\": [0, -60, 0]}}", "$.environment.gravity"},
            {"{\"schema\": 1, \"environment\": {\"air\": {\"density\": -1}}}", "$.environment.air.density"},
            {"{\"schema\": 1, \"environment\": {\"air\": {\"density\": 20000}}}", "$.environment.air.density"},
            {"{\"schema\": 1, \"environment\": {\"air\": {\"scale_height\": 0}}}", "$.environment.air.scale_height"},
            {"{\"schema\": 1, \"environment\": {\"air\": {\"temperature\": 0}}}", "$.environment.air.temperature"},
            {"{\"schema\": 1, \"environment\": {\"air\": {\"humidite\": 1}}}", "$.environment.air.humidite"},
        }) {
            List<String> refus = lire(cas[0]).refusals();
            assertEquals(1, refus.size(), cas[0]);
            assertTrue(refus.get(0).contains(cas[1]), cas[0] + " : " + refus);
        }
    }

    @Test
    @DisplayName("ADR-214 D1 : [dimensions.\"x\".environment] du serveur, avec ou sans scale ; ses fautes nommées")
    void serveur() {
        ServerOverrides lu = ServerOverrides.parse("""
                [dimensions."monmod:ciel".environment]
                gravity = [0.0, -1.62, 0.0]
                wind = [5, 0, 0]
                [dimensions."monmod:ciel".environment.air]
                density = 0.5
                reference_y = 0
                [dimensions."minecraft:overworld"]
                scale = 10
                [dimensions."minecraft:overworld".environment]
                wind = [0, 0, -2.5]
                """);
        assertTrue(lu.refusals().isEmpty(), lu.refusals().toString());
        assertEquals(new DimensionEnvironment(new Vector(0, -1.62, 0), new Vector(5, 0, 0),
                new Air(0.5, 0, Air.DEFAULT_SCALE_HEIGHT, Air.DEFAULT_TEMPERATURE)), lu.environments().get("monmod:ciel"));
        assertNull(lu.dimensions().get("monmod:ciel"), "sans scale, aucune échelle");
        assertEquals(DistanceScale.of(10), lu.dimensions().get("minecraft:overworld"));
        assertEquals(new DimensionEnvironment(null, new Vector(0, 0, -2.5), null),
                lu.environments().get("minecraft:overworld"));

        ServerOverrides faux = ServerOverrides.parse("""
                [dimensions."m:a".environment]
                wind = [1, 2]
                [dimensions."m:b".environment.air]
                density = -3
                [dimensions."m:c"]
                near = 4
                """);
        assertTrue(faux.environments().isEmpty());
        assertEquals(3, faux.refusals().size(), faux.refusals().toString());
        for (String champ : List.of("dimensions.\"m:a\".environment.wind", "dimensions.\"m:b\".environment.air.density",
                "dimensions.\"m:c\"")) {
            assertTrue(faux.refusals().stream().anyMatch(refus -> refus.contains(champ)), champ + " : " + faux.refusals());
        }
        assertTrue(ServerOverrides.parse(ServerOverrides.template()).environments().isEmpty(), "le modèle est commenté");
    }
}
