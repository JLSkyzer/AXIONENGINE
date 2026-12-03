package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import dev.axion.asset.AssetSource;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-190 D1 : une definition nomme les sources des mods partout où une source de l'A.4 se nomme. */
class DefinitionSourcesTest {

    private static final String MODELE = "mymod:axion/models/pickup.glb";

    private static final String LOCATION = "mymod:axion/definitions/pickup.json";

    private static final String CORPS = "\"asset\": \"mymod:models/pickup.glb\", \"kind\": \"articulated\"";

    private static String definition(int schema, String source, String gate) {
        return "{\"schema\": " + schema + ", " + CORPS + ", \"bodies\": [{\"name\": \"b\", \"root_node\": \"b\"}],"
                + " \"seats\": [{\"name\": \"c\", \"node\": \"s\", \"role\": \"driver\"}],"
                + " \"procedural\": [{\"node\": \"n\", \"channel\": \"rotation\", \"axis\": \"x\", \"source\": \""
                + source + "\", \"gate\": \"" + gate + "\"}],"
                + " \"dashboard\": {\"gauges\": [{\"name\": \"g\", \"kind\": \"text\", \"source\": \"" + source
                + "\"}]},"
                + " \"animations\": {\"a\": {\"clip\": \"k\", \"layer\": 1, \"weight_source\": \"" + source + "\"}}}";
    }

    private static final VehicleExtensions GARAGE = VehicleExtensions.NONE.withAddonSources(Map.of(
            "garage:usure", new VehicleExtensions.SourceEntry("garage:usure", "garage", view -> 0.5)));

    private static DefinitionRules regles(VehicleExtensions extensions) {
        return new DefinitionRules(true, Set.of(MODELE)::contains, false, CollisionGroupRegistry.empty(),
                PhysicsMaterials.empty(), TireProfiles.empty(), extensions);
    }

    private static Definition lire(String json, VehicleExtensions extensions) throws DefinitionException {
        return DefinitionRegistry.read(LOCATION, json.getBytes(StandardCharsets.UTF_8), regles(extensions));
    }

    private static DefinitionRegistry charger(String json, VehicleExtensions extensions) {
        return DefinitionRegistry.load(new AssetSource() {
            @Override
            public List<String> list() {
                return List.of(LOCATION);
            }

            @Override
            public byte[] read(String path) {
                return json.getBytes(StandardCharsets.UTF_8);
            }
        }, regles(extensions));
    }

    @Test
    @DisplayName("D1 : au schéma 10, la source d'un mod se nomme dans une piste, sa porte, une jauge et un poids")
    void nommeePartout() throws DefinitionException {
        lire(definition(10, "garage:usure", "garage:usure"), GARAGE);
    }

    @Test
    @DisplayName("D1 : une source que rien n'enregistre refuse la definition, à son chemin")
    void inconnueRefusee() {
        DefinitionException refus = assertThrows(DefinitionException.class,
                () -> lire(definition(10, "vehicle.speed", "garage:absente"), GARAGE));
        assertEquals("$.procedural[0].gate", refus.path());
        assertTrue(refus.getMessage().contains("garage:absente") && refus.getMessage().contains("aucun mod"),
                refus.getMessage());
        DefinitionException forme = assertThrows(DefinitionException.class,
                () -> lire(definition(10, "Garage:Usure", "vehicle.speed"), GARAGE));
        assertEquals("$.procedural[0].source", forme.path());
    }

    @Test
    @DisplayName("D1 : avant le schéma 10, un nom à deux-points reste hors de l'ANNEXE A.4")
    void avantLeSchemaDix() {
        DefinitionException refus = assertThrows(DefinitionException.class,
                () -> lire(definition(9, "garage:usure", "vehicle.speed"), GARAGE));
        assertTrue(refus.getMessage().contains("ANNEXE A.4"), refus.getMessage());
    }

    @Test
    @DisplayName("D1, R-1640 : le mod d'une source nommée est exigé des joueurs")
    void leModEstExige() {
        DefinitionRegistry registry = charger(definition(10, "garage:usure", "vehicle.speed"), GARAGE);
        assertEquals(List.of("garage"), List.copyOf(registry.controllerOwners()));
    }

    @Test
    @DisplayName("CAP-42 : hors jeu, une source d'addon est dite non vérifiée, sans refus")
    void horsJeuAvertit() {
        DefinitionRegistry registry = charger(definition(10, "garage:usure", "vehicle.speed"),
                VehicleExtensions.withoutCode());
        assertEquals(1, registry.size(), registry.refusals().toString());
        assertTrue(registry.warnings().stream().anyMatch(ligne -> ligne.contains("$.procedural[0].source")
                && ligne.contains("garage:usure") && ligne.contains("non vérifiée")), registry.warnings().toString());
    }

    @Test
    @DisplayName("R-1783 : le schéma publié 10 admet <mod>:<nom> comme source, pas le 9")
    void leSchemaPublie() {
        String dix = SchemaExport.sourcePattern(10);
        assertTrue("garage:usure".matches(dix), dix);
        assertTrue(!"garage:usure".matches(SchemaExport.sourcePattern(9)));
        assertTrue("vehicle.speed".matches(dix));
        JsonParser.parseString(SchemaExport.render(10));
    }
}
