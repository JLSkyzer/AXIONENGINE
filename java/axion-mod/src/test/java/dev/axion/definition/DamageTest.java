package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.definition.Seating.NodeAction;
import dev.axion.definition.Seating.NodeActionKind;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-236 D3, D6, D12 (T-1378) : la santé, les seuils, les zones, les actions d'étape, la cause et les règles de CAP-21. */
class DamageTest {

    private static final DefinitionRules RULES =
            new DefinitionRules(true, Set.of("mymod:axion/models/voiture.glb")::contains);

    private static JsonObject voiture() {
        return JsonParser.parseString("""
                {
                  "schema": 19,
                  "asset": "mymod:models/voiture.glb",
                  "kind": "rigid_object",
                  "physics": { "mass": 1200.0, "collides_with": ["world"] },
                  "parts": [
                    { "name": "capot", "root_node": "capot", "material": "axion:steel", "health": 100.0,
                      "propagation": 0.5, "stages": { "scratched": 0.9, "damaged": 0.6, "heavy": 0.3 } },
                    { "name": "toit", "root_node": "toit", "material": "axion:steel", "health": 50.0 },
                    { "name": "decor", "material": "axion:steel" } ],
                  "damage_zones": [
                    { "name": "avant" },
                    { "name": "pare_chocs", "node": "capot", "parent": "avant", "multiplier": 1.5 } ],
                  "damage": {
                    "entities": { "hurt": true, "push": false, "multiplier": 0.5 },
                    "occupants": { "multiplier": 1.0, "threshold_speed": 6.0 },
                    "parameters": { "capot": { "max_speed": { "DAMAGED": 0.8, "DESTROYED": 0.0 } } } },
                  "on_part_stage": {
                    "capot": {
                      "DAMAGED": { "hide_node": "capot", "emit_event": "froisse" },
                      "HEAVY": { "swap_mesh": { "node": "capot", "with": "capot_abime" } },
                      "INTACT": { "show_node": "capot" } } }
                }
                """).getAsJsonObject();
    }

    private static Definition read(JsonObject root) throws DefinitionException {
        return DefinitionRegistry.read("mymod:axion/definitions/voiture.json",
                root.toString().getBytes(StandardCharsets.UTF_8), RULES);
    }

    private static String refus(Consumer<JsonObject> mutation) {
        JsonObject root = voiture();
        mutation.accept(root);
        DefinitionException refus = assertThrows(DefinitionException.class, () -> read(root));
        return refus.path() + " " + refus.getMessage();
    }

    @Test
    @DisplayName("T-1378 : une voiture au schéma 19 déclare santé, seuils, zones, règles et actions, et se lit")
    void seLit() throws DefinitionException {
        Definition definition = read(voiture());
        JsonObject parts = definition.root();
        JsonObject capot = parts.getAsJsonArray("parts").get(0).getAsJsonObject();
        assertEquals(100f, Damage.health(capot));
        assertEquals(0.5f, Damage.propagation(capot));
        assertEquals(new Damage.Stages(0.9f, 0.6f, 0.3f), Damage.stages(capot));
        JsonObject toit = parts.getAsJsonArray("parts").get(1).getAsJsonObject();
        assertEquals(Damage.Stages.DEFAULT, Damage.stages(toit), "sans seuils : ceux par défaut");
        assertEquals(0f, Damage.propagation(toit), "rien ne se propage qu'on n'ait déclaré");
        assertEquals(List.of("capot", "toit"), Damage.partNames(parts), "une part sans root_node n'a pas de rang au DEFN");
        assertEquals(new Damage.EntityRule(true, false, 0.5), Damage.entities(parts));
        assertEquals(new Damage.OccupantRule(1.0, 6.0), Damage.occupants(parts));
    }

    @Test
    @DisplayName("T-1378 : sans règle, les entités suivent le serveur et les occupants ne souffrent pas (CAP-21)")
    void sansRegle() throws DefinitionException {
        JsonObject root = voiture();
        root.remove("damage");
        JsonObject sans = read(root).root();
        assertNull(Damage.entities(sans), "sans règle : les réglages du serveur");
        // L'exécuteur des chocs lit la règle sans la tester : jamais null (la simulation s'arrêtait sur une NPE).
        assertEquals(new Damage.EntityRule(null, null, 1.0), Damage.entitiesOrDefault(sans));
        assertNull(Damage.occupants(sans), "déclaré, jamais par défaut");
        assertTrue(Damage.parameterFactors(sans).isEmpty());
    }

    @Test
    @DisplayName("T-1744 : au schéma 22, une part remplace la règle de son assembly, champ par champ (CAP-21)")
    void reglesParPart() throws DefinitionException {
        JsonObject root = voiture();
        root.addProperty("schema", 22);
        com.google.gson.JsonArray parts = root.getAsJsonArray("parts");
        parts.get(0).getAsJsonObject().add("damage", JsonParser.parseString(
                "{ \"entities\": { \"push\": true }, \"occupants\": { \"multiplier\": 3.0 } }"));
        JsonObject lue = read(root).root();
        assertEquals(List.of(new Damage.EntityRule(true, true, 0.5), new Damage.EntityRule(true, false, 0.5)),
                Damage.partEntities(lue), "le capot pousse, le toit suit la voiture ; decor, sans root_node, n'a pas de rang");
        assertEquals(List.of(new Damage.OccupantRule(3.0, 6.0), new Damage.OccupantRule(1.0, 6.0)),
                Damage.partOccupants(lue));

        // Sans règle d'assembly, une part seule déclare la sienne ; les autres laissent le serveur, et leurs occupants tranquilles.
        root.remove("damage");
        parts.get(0).getAsJsonObject().add("damage", JsonParser.parseString(
                "{ \"entities\": { \"hurt\": false, \"multiplier\": 2 }, \"occupants\": {} }"));
        lue = read(root).root();
        assertEquals(List.of(new Damage.EntityRule(false, null, 2.0), new Damage.EntityRule(null, null, 1.0)),
                Damage.partEntities(lue));
        assertEquals(java.util.Arrays.asList(new Damage.OccupantRule(1.0, 0.0), null), Damage.partOccupants(lue));

        // Une part sans node racine ne porte aucun collider : sa règle se refuse, nommée.
        parts.get(2).getAsJsonObject().add("damage", new JsonObject());
        DefinitionException refus = assertThrows(DefinitionException.class, () -> read(root));
        assertEquals("$.parts[2].damage", refus.path());
        // Avant le schéma 22, la clé n'existe pas.
        assertTrue(refus(ancienne -> ancienne.getAsJsonArray("parts").get(0).getAsJsonObject()
                .add("damage", new JsonObject())).startsWith("$.parts[0]"));
    }

    @Test
    @DisplayName("T-1378 : la cause axion:damage — le facteur de la plus haute étape déclarée que la part a atteinte (CAP-39)")
    void facteurs() throws DefinitionException {
        Map<Integer, Double> factors = Damage.parameterFactors(read(voiture()).root()).get("capot").get("max_speed");
        assertEquals(1.0, Damage.factor(factors, 0), "avant la première étape déclarée : rien");
        assertEquals(1.0, Damage.factor(factors, 1));
        assertEquals(0.8, Damage.factor(factors, 2));
        assertEquals(0.8, Damage.factor(factors, 3), "HEAVY n'est pas déclarée : celle d'en dessous tient");
        assertEquals(0.0, Damage.factor(factors, 4));
    }

    @Test
    @DisplayName("T-1378 : les seuils décroissent ; les zones restent dans leurs bornes ; la région seule se lit")
    void fautes() {
        assertTrue(refus(root -> root.getAsJsonArray("parts").get(0).getAsJsonObject().getAsJsonObject("stages")
                .addProperty("heavy", 0.7)).startsWith("$.parts[0].stages"));
        assertTrue(refus(root -> root.getAsJsonArray("damage_zones").get(1).getAsJsonObject()
                .addProperty("multiplier", 101)).startsWith("$.damage_zones[1].multiplier"));
        // La région seule n'est pas refusée à la lecture : l'asset la dit, à la compilation native (T-1361).
        JsonObject region = voiture();
        region.getAsJsonArray("damage_zones").add(JsonParser.parseString("{ \"name\": \"seule\", \"region\": \"pli\" }"));
        assertDoesNotThrow(() -> read(region));
        // Neuf niveaux de parents : au plus huit.
        String chaine = refus(root -> {
            var zones = root.getAsJsonArray("damage_zones");
            zones.add(JsonParser.parseString("{ \"name\": \"z0\", \"node\": \"capot\" }"));
            for (int i = 1; i <= 9; i++) {
                zones.add(JsonParser.parseString("{ \"name\": \"z" + i + "\", \"node\": \"capot\", \"parent\": \"z"
                        + (i - 1) + "\" }"));
            }
        });
        assertTrue(chaine.contains("niveaux de parents"), chaine);
    }

    @Test
    @DisplayName("T-1378 : break_joint, detach_part et spawn_debris sont refusés au schéma 19, nommés (R-1170, M7)")
    void actionsDeM7() {
        for (String action : List.of("break_joint", "detach_part", "spawn_debris")) {
            String message = refus(root -> root.getAsJsonObject("on_part_stage").getAsJsonObject("capot")
                    .getAsJsonObject("DAMAGED").addProperty(action, "x"));
            assertTrue(message.startsWith("$.on_part_stage.capot.DAMAGED." + action), message);
            assertTrue(message.contains("M7"), message);
        }
        assertTrue(refus(root -> root.getAsJsonObject("on_part_stage").getAsJsonObject("capot")
                .getAsJsonObject("DAMAGED").addProperty("fait_du_cafe", 1)).contains("fait_du_cafe"),
                "une action hors de la liste fermée est un champ inconnu");
    }

    private static Map<String, Integer> nodes() {
        return Map.of("$.on_part_stage.capot.DAMAGED.hide_node", 4, "$.on_part_stage.capot.HEAVY.swap_mesh.node", 4,
                "$.on_part_stage.capot.HEAVY.swap_mesh.with", 9, "$.on_part_stage.capot.INTACT.show_node", 4);
    }

    @Test
    @DisplayName("T-1378 : entrer dans une étape joue ses actions ; l'aggravation joue celles qu'elle franchit, dans l'ordre")
    void actions() throws DefinitionException {
        JsonObject root = read(voiture()).root();
        PartStageActions compiled = PartStageActions.of(root, nodes(), Variables.of(root), Map.of());
        assertFalse(compiled.isEmpty());
        assertEquals("capot", compiled.partName(0));
        assertEquals("toit", compiled.partName(1));
        assertNull(compiled.partName(2));
        // De INTACT à DAMAGED : cacher, puis l'événement (l'ordre de la table, pas celui du document).
        List<NodeAction> damaged = compiled.entering(0, 0, 2);
        assertEquals(2, damaged.size());
        assertEquals(NodeActionKind.EMIT, damaged.get(0).kind(), "emit_event avant hide_node : l'ordre est fixe (C-16)");
        assertEquals(NodeActionKind.HIDE, damaged.get(1).kind());
        // De INTACT à DESTROYED en un coup : DAMAGED puis HEAVY, chacune jouée.
        List<NodeAction> grave = compiled.entering(0, 0, 4);
        assertEquals(List.of(NodeActionKind.EMIT, NodeActionKind.HIDE, NodeActionKind.SWAP),
                grave.stream().map(NodeAction::kind).toList());
        assertEquals(9, grave.get(2).with());
        assertEquals("capot_abime", grave.get(2).withName());
        // Une réparation ne joue que l'étape où la part se retrouve : INTACT rend ce que DAMAGED avait caché.
        List<NodeAction> repare = compiled.entering(0, 3, 0);
        assertEquals(List.of(NodeActionKind.SHOW), repare.stream().map(NodeAction::kind).toList());
        assertTrue(compiled.entering(0, 2, 2).isEmpty(), "pas de changement, pas d'action");
        assertTrue(compiled.entering(1, 0, 4).isEmpty(), "une part sans action");
        assertTrue(compiled.entering(7, 0, 4).isEmpty(), "un rang hors de la table");
        assertTrue(compiled.entering(-1, 0, 4).isEmpty());
    }

    @Test
    @DisplayName("T-1378 : les nodes que les étapes touchent se sauvegardent par nom, comme ceux des interactions")
    void nomsDeNodes() throws DefinitionException {
        JsonObject root = read(voiture()).root();
        Seating seating = new Seating(List.of(), List.of(), List.of(), Variables.NONE, VehicleViews.NONE,
                VehicleDashboard.NONE, SocketTable.NONE, new int[0],
                PartStageActions.of(root, nodes(), Variables.of(root), Map.of()));
        assertEquals(Map.of("capot", 4, "capot_abime", 9), seating.actionNodes());
        assertEquals(Map.of("capot_abime", 9), seating.swapTargets());
        assertTrue(PartStageActions.NONE.all().isEmpty());
        assertEquals(PartStageActions.NONE, Seating.NONE.stages());
    }
}
