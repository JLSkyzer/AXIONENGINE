package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * ADR-204 D1, R-1096, T-336 (part de la tranche 1) : au schéma 12, {@code kind} fait le véhicule et un bloc que le
 * moteur n'exécute pas est refusé et nommé ; aux schémas 1 à 11, il est accepté, inchangé, et nommé.
 */
class VehicleKindTest {

    private static final String MODELE = "mymod:axion/models/pickup.glb";
    private static final DefinitionRules REGLES = new DefinitionRules(true, Set.of(MODELE)::contains);

    private static final String ROUE = "\"wheels\": [{\"node\": \"a\", \"radius\": 0.3, \"powered\": true}]";
    private static final String MOTEUR = "\"engine\": {\"torque_curve\": [[0, 0], [1000, 180]]}";

    private static String definition(int schema, String kind, String corps) {
        return "{\"schema\": " + schema + ", \"asset\": \"mymod:models/pickup.glb\", \"kind\": \"" + kind + "\""
                + (corps.isEmpty() ? "" : ", " + corps) + "}";
    }

    private static JsonObject document(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    /** {@return chaque faute, par son chemin} Un chemin fautif deux fois joint ses deux messages. */
    private static Map<String, String> fautes(String json) {
        Map<String, String> found = new TreeMap<>();
        for (DefinitionChecker.Issue issue : DefinitionChecker.check(document(json))) {
            found.merge(issue.path(), issue.message(), (first, second) -> first + " | " + second);
        }
        return found;
    }

    private static Map<String, String> fautes(String kind, String corps) {
        return fautes(definition(12, kind, corps));
    }

    private static final String NON_SIMULE = "ne simule pas encore de véhicule sans roue";
    private static final String PAS_UN_VEHICULE = "seul un véhicule";
    private static final String SUR_DES_ROUES = "agit sur des roues ; la definition n'en déclare pas";

    private static void attendu(Map<String, String> fautes, Map<String, String> chemins) {
        assertEquals(chemins.keySet(), fautes.keySet(), fautes::toString);
        chemins.forEach((chemin, extrait) -> assertTrue(fautes.get(chemin).contains(extrait),
                () -> chemin + " : « " + fautes.get(chemin) + " » ne dit pas « " + extrait + " »"));
    }

    @Test
    @DisplayName("ADR-204 D1 : au schéma 12 un véhicule à roues garde ses blocs, sans faute")
    void vehiculeARoues() throws DefinitionException {
        String corps = ROUE + ", \"powertrain\": {" + MOTEUR + ", \"differential\": {\"type\": \"open\"},"
                + " \"drive_wheels\": [\"a\"], \"traction_control\": {\"enabled\": true}},"
                + " \"steering\": {\"max_angle\": 0.5}, \"brakes\": {\"max_torque_front\": 100},"
                + " \"aero\": {\"drag_coefficient\": 0.3}";
        assertEquals(Map.of(), fautes("vehicle", corps));
        DefinitionRegistry.read("mymod:axion/definitions/pickup.json",
                definition(12, "vehicle", corps).getBytes(StandardCharsets.UTF_8), REGLES);
    }

    @Test
    @DisplayName("ADR-204 D1 : des roues sur ce qui n'est pas un véhicule restent refusées au schéma 12")
    void rouesSurUnObjet() {
        attendu(fautes("rigid_object", ROUE), Map.of("$.wheels", "kind « vehicle »"));
    }

    @Test
    @DisplayName("T-336 : ce qui n'est pas un véhicule ne déclare ni motopropulseur, ni énergie, ni aérodynamique,"
            + " ni contrôleur")
    void blocsSansVehicule() {
        attendu(fautes("rigid_object", "\"powertrain\": {" + MOTEUR + "}"), Map.of("$.powertrain", PAS_UN_VEHICULE));
        attendu(fautes("rigid_object", "\"energy\": {\"stores\": [{\"name\": \"cuve\", \"capacity\": 1}]}"),
                Map.of("$.energy", PAS_UN_VEHICULE));
        attendu(fautes("static", "\"energy\": {}"), Map.of("$.energy", PAS_UN_VEHICULE));
        attendu(fautes("rigid_object", "\"aero\": {\"drag_coefficient\": 0.3}"), Map.of("$.aero", PAS_UN_VEHICULE));
        attendu(fautes("articulated", "\"vehicle\": {\"controllers\": [\"mymod:abs\"]}"),
                Map.of("$.vehicle.controllers", PAS_UN_VEHICULE));
        // Toutes les fautes d'un seul coup, et une liste de contrôleurs vide ne déclare rien.
        Map<String, String> ensemble = new LinkedHashMap<>();
        ensemble.put("$.powertrain", PAS_UN_VEHICULE);
        ensemble.put("$.aero", PAS_UN_VEHICULE);
        ensemble.put("$.steering", SUR_DES_ROUES);
        ensemble.put("$.brakes", SUR_DES_ROUES);
        attendu(fautes("rigid_object", "\"powertrain\": {" + MOTEUR + "}, \"aero\": {}, \"steering\": {},"
                + " \"brakes\": {}, \"vehicle\": {\"controllers\": []}"), ensemble);
        // Hors d'un véhicule, le bloc entier est la faute : ses clés ne s'ajoutent pas.
        attendu(fautes("rigid_object", "\"powertrain\": {" + MOTEUR + ", \"differential\": {}}"),
                Map.of("$.powertrain", PAS_UN_VEHICULE));
        assertEquals(Map.of(), fautes("rigid_object", "\"physics\": {\"mass\": 2}"), "un objet sans bloc charge");
    }

    @Test
    @DisplayName("T-336 : un véhicule sans roue refuse, un par un, ce qui agit sur des roues")
    void blocsDeRouesSansRoue() {
        Map<String, String> direction = Map.of("$.steering", SUR_DES_ROUES, "$.kind", NON_SIMULE);
        attendu(fautes("vehicle", "\"steering\": {}"), direction);
        attendu(fautes("vehicle", "\"brakes\": {}"), Map.of("$.brakes", SUR_DES_ROUES, "$.kind", NON_SIMULE));

        Map<String, String> ensemble = new LinkedHashMap<>();
        ensemble.put("$.powertrain", "entraîne au moins une roue");
        ensemble.put("$.powertrain.differential", SUR_DES_ROUES);
        ensemble.put("$.powertrain.drive_wheels", SUR_DES_ROUES);
        ensemble.put("$.powertrain.traction_control", SUR_DES_ROUES);
        ensemble.put("$.kind", NON_SIMULE);
        attendu(fautes("vehicle", "\"powertrain\": {" + MOTEUR + ", \"differential\": {},"
                + " \"drive_wheels\": [], \"traction_control\": {}}"), ensemble);
        attendu(fautes("vehicle", "\"powertrain\": {" + MOTEUR + "}"),
                Map.of("$.powertrain", "entraîne au moins une roue", "$.kind", NON_SIMULE));
    }

    @Test
    @DisplayName("ADR-204 D1 : au schéma 12, kind fait le véhicule — sans roue, il est refusé tant que le moteur ne le"
            + " simule pas, et ses réserves et son aérodynamique ne sont plus refusées pour elles-mêmes")
    void vehiculeSansRoue() {
        attendu(fautes("vehicle", ""), Map.of("$.kind", NON_SIMULE));
        attendu(fautes("vehicle", "\"physics\": {\"mass\": 100}, \"aero\": {\"drag_coefficient\": 0.3},"
                + " \"energy\": {\"stores\": [{\"name\": \"cuve\", \"capacity\": 40}]},"
                + " \"vehicle\": {\"controllers\": [\"mymod:abs\"]}"), Map.of("$.kind", NON_SIMULE));
        // Ce qui est permis reste jugé.
        attendu(fautes("vehicle", "\"energy\": {\"stores\": [{\"name\": \"cuve\", \"capacity\": 0}]}"),
                Map.of("$.energy.stores[0].capacity", "capacité", "$.kind", NON_SIMULE));
        attendu(fautes("vehicle", "\"aero\": {\"drag_coefficient\": -1}"),
                Map.of("$.aero.drag_coefficient", "positif", "$.kind", NON_SIMULE));
        attendu(fautes("vehicle", "\"energy\": {\"fuel\": {\"capacity\": 1, \"consumption\": [[0, 1]]}}"),
                Map.of("$.energy", "nourrit un groupe motopropulseur", "$.kind", NON_SIMULE));
    }

    @Test
    @DisplayName("ADR-204 D2, tranche 1 : propulsion n'est pas encore au schéma 12 — nommée, jamais ignorée")
    void propulsionPasEncoreAuSchema() {
        Map<String, String> fautes = fautes("vehicle", ROUE + ", \"propulsion\": {\"thrusters\": []}");
        attendu(fautes, Map.of("$.propulsion", "clé inconnue du schéma 12"));
    }

    @Test
    @DisplayName("R-1096 : avant le schéma 12, au moins une roue fait le véhicule ; à partir de lui, kind")
    void quiEstUnVehicule() {
        for (int schema : new int[] {1, 11}) {
            assertFalse(VehicleSpec.declared(document(definition(schema, "vehicle", ""))), "schéma " + schema);
            assertTrue(VehicleSpec.declared(document(definition(schema, "vehicle", ROUE))), "schéma " + schema);
        }
        assertTrue(VehicleSpec.declared(document(definition(12, "vehicle", ""))));
        assertTrue(VehicleSpec.declared(document(definition(12, "vehicle", ROUE))));
        assertFalse(VehicleSpec.declared(document(definition(12, "rigid_object", ""))));
        assertFalse(VehicleSpec.declared(document(definition(12, "rigid_object", ROUE))));
    }

    @Test
    @DisplayName("ADR-204 D9 : un véhicule à roues a les mêmes octets de DEFN au schéma 11 et au schéma 12")
    void memesOctets() throws DefinitionException {
        String corps = ROUE + ", \"powertrain\": {" + MOTEUR + "}, \"aero\": {\"drag_coefficient\": 0.3}";
        assertArrayEquals(octets(11, corps), octets(12, corps));
    }

    private static byte[] octets(int schema, String corps) throws DefinitionException {
        Definition definition = DefinitionRegistry.read("mymod:axion/definitions/pickup.json",
                definition(schema, "vehicle", corps).getBytes(StandardCharsets.UTF_8), REGLES);
        return DefinitionEncoder.encode(definition, true, CollisionGroupRegistry.empty(), nom -> 0,
                TireProfiles.empty()).bytes();
    }

    @Test
    @DisplayName("T-336 : aux schémas 1 à 11, un bloc d'une definition sans roue est accepté, et chacun est nommé")
    void avertissementsAvantLeSchemaDouze() {
        Map<String, String> fichiers = new LinkedHashMap<>();
        fichiers.put("mymod:axion/definitions/ancien.json", definition(1, "vehicle", "\"powertrain\": {" + MOTEUR
                + "}, \"steering\": {}, \"brakes\": {}, \"aero\": {}"));
        fichiers.put("mymod:axion/definitions/onze.json", definition(11, "rigid_object",
                "\"powertrain\": {" + MOTEUR + "}, \"energy\": {\"fuel\": {\"capacity\": 1}}"));
        fichiers.put("mymod:axion/definitions/nue.json", definition(11, "vehicle", ""));
        fichiers.put("mymod:axion/definitions/roulante.json", definition(11, "vehicle", ROUE
                + ", \"steering\": {}, \"aero\": {}"));
        DefinitionRegistry registry = DefinitionRegistry.load(VehicleSpecTest.source(fichiers), REGLES);

        assertEquals(List.of(), registry.refusals());
        assertEquals(4, registry.size());
        assertEquals(List.of("$.powertrain", "$.steering", "$.brakes", "$.aero"),
                chemins(registry.ignoredBlocks("mymod:ancien")));
        assertEquals(List.of("$.powertrain", "$.energy"), chemins(registry.ignoredBlocks("mymod:onze")));
        assertEquals(List.of(), registry.ignoredBlocks("mymod:nue"));
        assertEquals(List.of(), registry.ignoredBlocks("mymod:roulante"));
        assertEquals(List.of(), registry.ignoredBlocks("mymod:absente"));
        assertEquals(6, registry.ignoredBlocks().size());
        assertTrue(registry.warnings().containsAll(registry.ignoredBlocks()), registry.warnings()::toString);
        assertEquals("mymod:axion/definitions/ancien.json — $.powertrain : bloc ignoré, la definition ne déclare pas"
                + " de roue et n'est donc pas un véhicule au schéma 1 ; il est sans effet (ADR-204)",
                registry.ignoredBlocks("mymod:ancien").get(0));
        assertTrue(registry.ignoredBlocks("mymod:onze").get(0).contains("au schéma 11"));
        // Au schéma 12 rien n'est ignoré : ce qui ne s'exécute pas est refusé.
        assertEquals(List.of(), VehicleSpec.ignoredBlocks(document(definition(12, "vehicle", "\"aero\": {}"))));

        // Une definition que la compilation refuse emporte ses lignes.
        TreeMap<String, String> refus = new TreeMap<>(Map.of("mymod:ancien", "refusée à la compilation"));
        DefinitionRegistry reste = registry.without(refus);
        assertEquals(List.of(), reste.ignoredBlocks("mymod:ancien"));
        assertEquals(2, reste.ignoredBlocks().size());
        assertTrue(reste.warnings().containsAll(reste.ignoredBlocks()), reste.warnings()::toString);
        assertTrue(reste.warnings().stream().noneMatch(ligne -> ligne.contains("/ancien.json")),
                reste.warnings()::toString);
    }

    private static List<String> chemins(List<String> lignes) {
        return lignes.stream().map(ligne -> ligne.substring(ligne.indexOf("$."), ligne.indexOf(" : "))).toList();
    }

    @Test
    @DisplayName("R-1970 : avant le schéma 12, les réserves d'une definition sans roue restent refusées")
    void reservesSansRoueAvantLeSchemaDouze() {
        for (String kind : List.of("vehicle", "rigid_object")) {
            attendu(fautes(definition(11, kind, "\"energy\": {\"stores\": [{\"name\": \"cuve\", \"capacity\": 1}]}")),
                    Map.of("$.energy.stores", "la definition déclare des roues"));
        }
    }

    @Test
    @DisplayName("R-1780 : le schéma 12 est lu, le 13 ne l'est pas")
    void versions() {
        assertEquals(Map.of(), fautes("rigid_object", ""));
        DefinitionException inconnu = org.junit.jupiter.api.Assertions.assertThrows(DefinitionException.class,
                () -> DefinitionRegistry.read("mymod:axion/definitions/pickup.json",
                        definition(13, "rigid_object", "").getBytes(StandardCharsets.UTF_8), REGLES));
        assertEquals(DefinitionException.UNKNOWN_SCHEMA, inconnu.code());
        assertEquals(12, DefinitionRegistry.SCHEMA_TWELVE);
    }
}
