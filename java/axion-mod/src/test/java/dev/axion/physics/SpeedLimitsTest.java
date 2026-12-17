package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.api.physics.DimensionSpeedCap;
import dev.axion.api.physics.DistanceScaleSetting;
import dev.axion.api.physics.SpeedLimit;
import dev.axion.api.physics.SpeedLimit.Source;
import dev.axion.entity.ForcedSpeeds;
import java.util.Map;
import java.util.OptionalDouble;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** CAP-107, ADR-211 D1 à D5 : les quatre sources de la vitesse maximale, leur ordre, et le plafond qui borne tout. */
class SpeedLimitsTest {

    private static final SpeedLimits.Category JET = new SpeedLimits.Category("air", "jet");
    private static final SpeedLimits.Category AIR = new SpeedLimits.Category("air", null);

    private static SpeedLimit resolve(OptionalDouble declared, SpeedLimits.Category category,
            Map<String, Double> file, Map<String, Double> forced, double cap) {
        return SpeedLimits.resolve(declared, category, file, forced, cap);
    }

    @Test
    @DisplayName("R-180 : rien de déclaré, 300 m/s sous un plafond de 680")
    void defaut() {
        SpeedLimit limit = resolve(OptionalDouble.empty(), null, Map.of(), Map.of(), 680);
        assertEquals(new SpeedLimit(300, Source.DEFAULT, Map.of()), limit);
    }

    @Test
    @DisplayName("ADR-211 D1 : definition < fichier (type) < fichier (sous-type) < API ; chacune remplace la précédente")
    void ordreEntier() {
        OptionalDouble declared = OptionalDouble.of(250);
        Map<String, Double> typeOnly = Map.of("air", 900.0);
        Map<String, Double> both = Map.of("air", 900.0, "air/jet", 1200.0);
        double sky = 100_000;
        assertEquals(new SpeedLimit(250, Source.DEFINITION, Map.of()),
                resolve(declared, JET, Map.of(), Map.of(), sky));
        // Le fichier relève ce que la definition déclare : la source la plus forte remplace, même plus grande.
        assertEquals(new SpeedLimit(900, Source.CONFIG_TYPE, Map.of()),
                resolve(declared, JET, typeOnly, Map.of(), sky));
        assertEquals(new SpeedLimit(1200, Source.CONFIG_SUBTYPE, Map.of()),
                resolve(declared, JET, both, Map.of(), sky));
        assertEquals(new SpeedLimit(3400, Source.API, Map.of("missiles:booster", 3400.0)),
                resolve(declared, JET, both, Map.of("missiles:booster", 3400.0), sky));
        // L'API peut aussi abaisser.
        assertEquals(new SpeedLimit(40, Source.API, Map.of("rp:limiteur", 40.0)),
                resolve(declared, JET, both, Map.of("rp:limiteur", 40.0), sky));
    }

    @Test
    @DisplayName("ADR-211 D3 : une ligne de sous-type ne vaut que pour ce sous-type ; sans catégorie, pas de ligne")
    void lignesDuFichier() {
        Map<String, Double> file = Map.of("air/jet", 1200.0, "land", 90.0);
        assertEquals(Source.DEFAULT, resolve(OptionalDouble.empty(), AIR, file, Map.of(), 1e5).source());
        assertEquals(Source.DEFAULT, resolve(OptionalDouble.empty(), null, file, Map.of(), 1e5).source());
        assertEquals(90, resolve(OptionalDouble.empty(), new SpeedLimits.Category("land", "car"), file, Map.of(), 1e5)
                .metresPerSecond());
        // Un sous-type d'un autre type ne se confond pas.
        assertEquals(Source.DEFAULT,
                resolve(OptionalDouble.empty(), new SpeedLimits.Category("water", "jet"), file, Map.of(), 1e5)
                        .source());
    }

    @Test
    @DisplayName("ADR-211 D4 : plusieurs causes, la plus petite l'emporte, quel que soit l'ordre")
    void plusPetiteCause() {
        ForcedSpeeds forced = new ForcedSpeeds();
        forced.force("turbo:boost", 500);
        forced.force("rp:limiteur", 30);
        assertEquals(OptionalDouble.of(30), forced.lowest());
        forced.force("rp:limiteur", 800);
        assertEquals(OptionalDouble.of(500), forced.lowest(), "reposer une cause la remplace");
        forced.release("turbo:boost");
        assertEquals(OptionalDouble.of(800), forced.lowest());
        forced.release("rp:limiteur");
        assertEquals(OptionalDouble.empty(), forced.lowest());
        assertThrows(IllegalArgumentException.class, () -> forced.force("Pas Une Cause", 10));
        assertThrows(IllegalArgumentException.class, () -> forced.force("mod:x", 0));
        assertThrows(IllegalArgumentException.class, () -> forced.force("mod:x", Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> forced.force("mod:x", 3.0e8));
        assertTrue(forced.asMap().isEmpty(), "un refus ne pose rien");
    }

    @Test
    @DisplayName("ADR-211 D1 : une vitesse que le float du natif lit comme 0 est refusée")
    void positiveEnFloat() {
        org.junit.jupiter.api.Assertions.assertFalse(SpeedLimit.admits(1e-50), "1e-50 vaut 0 en float");
        assertTrue(SpeedLimit.admits(Float.MIN_VALUE), "le plus petit float positif");
        assertThrows(IllegalArgumentException.class, () -> new ForcedSpeeds().force("mod:x", 1e-50));
        assertThrows(IllegalArgumentException.class, () -> new SpeedCapTable().setApi("m:d", OptionalDouble.of(1e-50)));
    }

    @Test
    @DisplayName("ADR-211 D5 : le plafond de la dimension borne, il ne relève jamais")
    void plafond() {
        SpeedLimit borne = resolve(OptionalDouble.of(250), JET, Map.of(), Map.of("missiles:booster", 3400.0), 680);
        assertEquals(new SpeedLimit(680, Source.DIMENSION, Map.of("missiles:booster", 3400.0)), borne);
        SpeedLimit sous = resolve(OptionalDouble.of(250), JET, Map.of(), Map.of(), 680);
        assertEquals(new SpeedLimit(250, Source.DEFINITION, Map.of()), sous, "un plafond plus grand ne relève pas");
        assertEquals(Source.DEFINITION, resolve(OptionalDouble.of(680), JET, Map.of(), Map.of(), 680).source(),
                "à égalité, la source retenue garde la main");
    }

    @Test
    @DisplayName("ADR-211 D2 : la catégorie et la vitesse se lisent dans la definition")
    void lectureDeLaDefinition() {
        JsonObject root = JsonParser.parseString(
                "{\"category\": {\"type\": \"air\", \"subtype\": \"jet\"}, \"physics\": {\"max_speed\": 680}}")
                .getAsJsonObject();
        assertEquals(JET, SpeedLimits.category(root));
        assertEquals(OptionalDouble.of(680), SpeedLimits.declared(root));
        JsonObject bare = JsonParser.parseString("{\"physics\": {\"mass\": 3}}").getAsJsonObject();
        assertNull(SpeedLimits.category(bare));
        assertEquals(OptionalDouble.empty(), SpeedLimits.declared(bare));
        assertEquals(AIR, SpeedLimits.category(
                JsonParser.parseString("{\"category\": {\"type\": \"air\"}}").getAsJsonObject()));
    }

    @Test
    @DisplayName("ADR-211 D2 : un mot de catégorie, avec un espace de noms au besoin")
    void mots() {
        assertTrue(SpeedLimits.isWord("land"));
        assertTrue(SpeedLimits.isWord("mymod:hover_bike"));
        assertTrue(!SpeedLimits.isWord("Land"));
        assertTrue(!SpeedLimits.isWord("land/car"));
        assertTrue(!SpeedLimits.isWord(""));
        assertTrue(!SpeedLimits.isWord("a".repeat(33)));
    }

    @Test
    @DisplayName("ADR-211 D5 : le serveur l'emporte, puis l'API, puis le contenu ; sans rien, 680 m/s")
    void sourcesDuPlafond() {
        SpeedCapTable table = new SpeedCapTable();
        String space = "spacemod:orbit";
        assertEquals(DimensionSpeedCap.DEFAULT, table.cap(space));
        table.replace(DistanceScaleSetting.Source.CONTENT, Map.of(space, 30_000.0));
        assertEquals(new DimensionSpeedCap(30_000, DistanceScaleSetting.Source.CONTENT), table.cap(space));
        table.setApi(space, OptionalDouble.of(50_000));
        assertEquals(new DimensionSpeedCap(50_000, DistanceScaleSetting.Source.API), table.cap(space));
        table.replace(DistanceScaleSetting.Source.SERVER, Map.of(space, 8_000.0));
        assertEquals(new DimensionSpeedCap(8_000, DistanceScaleSetting.Source.SERVER), table.cap(space));
        assertEquals(3, table.layersOf(space).size());
        table.replace(DistanceScaleSetting.Source.SERVER, Map.of());
        table.setApi(space, OptionalDouble.empty());
        assertEquals(new DimensionSpeedCap(30_000, DistanceScaleSetting.Source.CONTENT), table.cap(space));
        long version = table.version();
        table.setApi(space, OptionalDouble.empty());
        assertEquals(version, table.version(), "retirer ce qui n'est pas posé ne change rien");
        assertThrows(IllegalArgumentException.class, () -> table.setApi(space, OptionalDouble.of(-1)));
    }
}
