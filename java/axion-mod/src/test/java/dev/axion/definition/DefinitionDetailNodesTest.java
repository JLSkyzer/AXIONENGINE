package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-192 D3, étape 10 de 19.12 : au schéma 11, {@code render.detail_nodes} nomme les nodes de détail et d'intérieur. */
class DefinitionDetailNodesTest {

    private static final String MODELE = "mymod:axion/models/pickup.glb";

    private static final String LOCATION = "mymod:axion/definitions/pickup.json";

    private static final String ANNOTEE = "{\"schema\": 11, \"asset\": \"mymod:models/pickup.glb\","
            + " \"kind\": \"rigid_object\", \"render\": {\"detail_nodes\": [\"volant\", \"sieges\"]}}";

    private static Definition lire(String json) throws DefinitionException {
        DefinitionRules rules = new DefinitionRules(true, Set.of(MODELE)::contains, false,
                CollisionGroupRegistry.empty(), PhysicsMaterials.empty(), TireProfiles.empty(), VehicleExtensions.NONE);
        return DefinitionRegistry.read(LOCATION, json.getBytes(StandardCharsets.UTF_8), rules);
    }

    @Test
    @DisplayName("Au schéma 11 la liste est lue ; au schéma 10, la clé est refusée")
    void auSchemaOnze() throws DefinitionException {
        lire(ANNOTEE);
        DefinitionException refus = assertThrows(DefinitionException.class,
                () -> lire(ANNOTEE.replace("\"schema\": 11", "\"schema\": 10")));
        assertEquals("$.render.detail_nodes", refus.path());
    }

    @Test
    @DisplayName("Chaque nom se résout contre les nodes de l'asset")
    void lesNomsSontDesNodesDeLAsset() {
        JsonObject root = JsonParser.parseString(ANNOTEE).getAsJsonObject();

        assertEquals(
                List.of(new DefinitionChecker.AssetReference(NameCategory.NODE, "volant", "$.render.detail_nodes[0]"),
                        new DefinitionChecker.AssetReference(NameCategory.NODE, "sieges", "$.render.detail_nodes[1]")),
                DefinitionChecker.assetReferences(root));
    }
}
