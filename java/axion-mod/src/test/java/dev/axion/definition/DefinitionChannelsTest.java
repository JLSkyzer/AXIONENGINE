package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.asset.AssetSource;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-190 D2 : une piste procédurale nomme le canal d'un mod. */
class DefinitionChannelsTest {

    private static final String MODELE = "mymod:axion/models/pickup.glb";

    private static final String LOCATION = "mymod:axion/definitions/pickup.json";

    private static String definition(int schema, String channel, String extra) {
        return "{\"schema\": " + schema + ", \"asset\": \"mymod:models/pickup.glb\", \"kind\": \"articulated\","
                + " \"bodies\": [{\"name\": \"b\", \"root_node\": \"b\"}],"
                + " \"procedural\": [{\"node\": \"n\", \"channel\": \"" + channel + "\"" + extra
                + ", \"source\": \"time.seconds\"}]}";
    }

    private static final VehicleExtensions GARAGE = VehicleExtensions.NONE.withAddonChannels(Map.of(
            "garage:fumee", new VehicleExtensions.ChannelEntry("garage:fumee", "garage", output -> { })));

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
    @DisplayName("D2 : au schéma 10, une piste nomme le canal d'un mod, sans axe, avec les réglages d'une piste")
    void nommeeParUnePiste() throws DefinitionException {
        lire(definition(10, "garage:fumee", ", \"scale\": 2, \"smoothing\": 0.5, \"gate\": \"time.seconds\""), GARAGE);
    }

    @Test
    @DisplayName("D2 : un axe ou un canal que rien n'enregistre refusent la definition, à leur chemin")
    void refusAuChemin() {
        DefinitionException axe = assertThrows(DefinitionException.class,
                () -> lire(definition(10, "garage:fumee", ", \"axis\": \"x\""), GARAGE));
        assertEquals("$.procedural[0].axis", axe.path());
        DefinitionException absent = assertThrows(DefinitionException.class,
                () -> lire(definition(10, "garage:absent", ""), GARAGE));
        assertEquals("$.procedural[0].channel", absent.path());
        assertTrue(absent.getMessage().contains("garage:absent") && absent.getMessage().contains("aucun mod"),
                absent.getMessage());
    }

    @Test
    @DisplayName("D2 : avant le schéma 10, un canal à deux-points reste hors de la liste fermée")
    void avantLeSchemaDix() {
        DefinitionException refus = assertThrows(DefinitionException.class,
                () -> lire(definition(9, "garage:fumee", ""), GARAGE));
        assertEquals("$.procedural[0].channel", refus.path());
    }

    @Test
    @DisplayName("D2, R-1640 : le mod d'un canal nommé est exigé des joueurs")
    void leModEstExige() {
        DefinitionRegistry registry = charger(definition(10, "garage:fumee", ""), GARAGE);
        assertEquals(List.of("garage"), List.copyOf(registry.controllerOwners()));
    }

    @Test
    @DisplayName("CAP-42 : hors jeu, un canal d'addon est dit non vérifié, sans refus")
    void horsJeuAvertit() {
        DefinitionRegistry registry = charger(definition(10, "garage:fumee", ""), VehicleExtensions.withoutCode());
        assertEquals(1, registry.size(), registry.refusals().toString());
        assertTrue(registry.warnings().stream().anyMatch(ligne -> ligne.contains("$.procedural[0].channel")
                && ligne.contains("garage:fumee") && ligne.contains("non vérifié")), registry.warnings().toString());
    }

    @Test
    @DisplayName("R-1783 : le schéma publié 10 admet <mod>:<nom> comme canal, pas le 9")
    void leSchemaPublie() {
        JsonObject dix = canal(SchemaExport.render(10));
        assertEquals(2, dix.getAsJsonArray("anyOf").size(), dix::toString);
        assertTrue(dix.toString().contains("\"enum\":[\"rotation\"") && dix.toString().contains("pattern"),
                dix::toString);
        assertTrue(canal(SchemaExport.render(9)).has("enum"));
    }

    private static JsonObject canal(String schema) {
        return JsonParser.parseString(schema).getAsJsonObject().getAsJsonObject("properties")
                .getAsJsonObject("procedural").getAsJsonObject("items").getAsJsonObject("properties")
                .getAsJsonObject("channel");
    }
}
