package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.render.DeformMorphs;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** R-1261, ADR-239 D8, ADR-246 : le format des morph targets, ouvert au schéma 22. */
class DeformMorphTargetsTest {

    private static JsonObject vehicule(int schema) {
        try {
            JsonObject root = JsonParser.parseString(Files.readString(Path.of(System.getProperty("axion.repo.dir"),
                    "content", "test", "axion", "definitions", "test", "vehicule.json"), StandardCharsets.UTF_8))
                    .getAsJsonObject();
            root.addProperty("schema", schema);
            root.add("deformation", JsonParser.parseString("""
                    {"extras": {"morphs": [
                      {"target": "dent_hood", "driven_by": "region.hood.max_strain", "map": [[0, 0], [0.02, 1]]},
                      {"target": "bend_door", "driven_by": "region.door.mean_disp", "map": [[0, 0], [0.1, 0.5], [0.3, 2]]}
                    ]}}"""));
            return root;
        } catch (IOException missing) {
            throw new java.io.UncheckedIOException(missing);
        }
    }

    private static JsonArray morphs(JsonObject root) {
        return root.getAsJsonObject("deformation").getAsJsonObject("extras").getAsJsonArray("morphs");
    }

    private static JsonObject morph(JsonObject root, int rank) {
        return morphs(root).get(rank).getAsJsonObject();
    }

    private static List<String> faults(int schema, Consumer<JsonObject> mutation) {
        JsonObject root = vehicule(schema);
        mutation.accept(root);
        return DefinitionChecker.check(root).stream().map(Object::toString).toList();
    }

    private static void refuses(String path, Consumer<JsonObject> mutation) {
        List<String> faults = faults(22, mutation);
        assertTrue(faults.stream().anyMatch(fault -> fault.contains(path)), path + " attendu : " + faults);
    }

    @Test
    @DisplayName("T-1561 : le schéma 22 est connu ; deux cibles bien formées sont acceptées, lues dans l'ordre du document")
    void readsAtSchemaTwentyTwo() {
        JsonObject root = vehicule(22);
        assertEquals(List.of(), DefinitionChecker.check(root).stream().map(Object::toString).toList());
        List<DeformMorphs.Declared> declared = DeformMorphTargets.of(root);
        assertEquals(2, declared.size());
        assertEquals("dent_hood", declared.get(0).target());
        assertEquals("region.hood.max_strain", declared.get(0).source());
        assertEquals(List.of(0.0, 0.02), List.of(declared.get(0).mapX()[0], declared.get(0).mapX()[1]));
        assertEquals(1.0, declared.get(0).mapY()[1]);
        assertEquals(3, declared.get(1).mapX().length);
        // La courbe se tient entre 0 et 1 à l'usage (R-1261) : 2 à l'abscisse 0.3 vaut 1.
        assertEquals(1.0f, DeformMorphs.weight(declared.get(1), 0.5f));
        assertEquals(0.25f, DeformMorphs.weight(declared.get(1), 0.05f), 1.0e-6f);
        assertEquals(2, DeformMorphs.select(declared, 8).size());
        assertEquals("dent_hood", DeformMorphs.select(declared, 1).get(0).target(), "les premières déclarées sont gardées");
    }

    @Test
    @DisplayName("T-1561 : les schémas d'avant le 22 lisent les cibles sans les juger, et n'en rendent aucune")
    void olderSchemasAreUnchanged() {
        for (int schema : new int[] {18, 17, 10}) {
            JsonObject root = vehicule(schema);
            morph(root, 0).addProperty("driven_by", "region:hood.max_strain");
            morph(root, 1).remove("map");
            assertEquals(List.of(), DefinitionChecker.check(root).stream().map(Object::toString).toList(), "schéma " + schema);
            assertEquals(List.of(), DeformMorphTargets.of(root), "schéma " + schema);
        }
    }

    @Test
    @DisplayName("T-1561 : chaque faute d'une cible est refusée à son chemin")
    void refusals() {
        refuses("$.deformation.extras.morphs[0].target", root -> morph(root, 0).remove("target"));
        refuses("$.deformation.extras.morphs[0].driven_by", root -> morph(root, 0).remove("driven_by"));
        refuses("$.deformation.extras.morphs[0].map", root -> morph(root, 0).remove("map"));
        refuses("$.deformation.extras.morphs[1].target", root -> morph(root, 1).addProperty("target", "dent_hood"));
        refuses("$.deformation.extras.morphs[0].target", root -> morph(root, 0).addProperty("target", ""));
        refuses("$.deformation.extras.morphs[0].target", root -> morph(root, 0).addProperty("target", "x".repeat(65)));
        // Une source du champ, rien d'autre.
        refuses("$.deformation.extras.morphs[0].driven_by", root -> morph(root, 0).addProperty("driven_by", "rpm"));
        refuses("$.deformation.extras.morphs[0].driven_by",
                root -> morph(root, 0).addProperty("driven_by", "part.hood.health"));
        refuses("$.deformation.extras.morphs[0].driven_by",
                root -> morph(root, 0).addProperty("driven_by", "region.hood.nonsense"));
        refuses("$.deformation.extras.morphs[0].driven_by",
                root -> morph(root, 0).addProperty("driven_by", "deform.door.version"));
        // L'énergie n'existe pas côté client (A402), et la faute le dit.
        List<String> energy = faults(22, root -> morph(root, 0).addProperty("driven_by", "region.hood.energy"));
        assertTrue(energy.stream().anyMatch(fault -> fault.contains("energy") && fault.contains("côté client")), energy.toString());
        // La courbe : deux points au moins, des abscisses strictement croissantes, des nombres finis.
        refuses("$.deformation.extras.morphs[0].map", root -> morph(root, 0).add("map", JsonParser.parseString("[[0, 0]]")));
        refuses("$.deformation.extras.morphs[0].map[1]",
                root -> morph(root, 0).add("map", JsonParser.parseString("[[0, 0], [0, 1]]")));
        refuses("$.deformation.extras.morphs[0].map[2]",
                root -> morph(root, 0).add("map", JsonParser.parseString("[[0, 0], [1, 1], [0.5, 1]]")));
        refuses("$.deformation.extras.morphs[0].map",
                root -> morph(root, 0).add("map", JsonParser.parseString("[[0, 0, 1], [1, 1]]")));
        refuses("$.deformation.extras.morphs[0].map",
                root -> morph(root, 0).add("map", JsonParser.parseString("[[0, \"a\"], [1, 1]]")));
        // Plafond de ce que la definition peut déclarer.
        refuses("$.deformation.extras.morphs", root -> {
            JsonArray many = new JsonArray();
            for (int i = 0; i <= DeformMorphTargets.MAX; i++) {
                JsonObject one = morph(root, 0).deepCopy();
                one.addProperty("target", "t" + i);
                many.add(one);
            }
            root.getAsJsonObject("deformation").getAsJsonObject("extras").add("morphs", many);
        });
    }

    @Test
    @DisplayName("T-1561 : 64 cibles tiennent ; le plafond que le rendu charge (render.max_morph_targets_per_asset) est ailleurs")
    void sixtyFourTargetsFit() {
        JsonObject root = vehicule(22);
        JsonArray many = new JsonArray();
        for (int i = 0; i < DeformMorphTargets.MAX; i++) {
            JsonObject one = morph(root, 0).deepCopy();
            one.addProperty("target", "t" + i);
            many.add(one);
        }
        root.getAsJsonObject("deformation").getAsJsonObject("extras").add("morphs", many);
        assertEquals(List.of(), DefinitionChecker.check(root).stream().map(Object::toString).toList());
        assertEquals(DeformMorphTargets.MAX, DeformMorphTargets.of(root).size());
        assertEquals(8, DeformMorphs.select(DeformMorphTargets.of(root), 8).size());
    }

    @Test
    @DisplayName("T-1561 : sans morphs, rien ; l'énumération d'une source se juge par famille")
    void sourceFamilies() {
        JsonObject root = vehicule(22);
        root.remove("deformation");
        assertEquals(List.of(), DeformMorphTargets.of(root));
        assertNull(DeformMorphTargets.sourceProblem("region.panel.mean_disp"));
        assertNull(DeformMorphTargets.sourceProblem("region.panel.version"));
        assertNull(DeformMorphTargets.sourceProblem("deform.door.max_strain"));
        assertFalse(DeformMorphTargets.sourceProblem("deform.door.version") == null);
        assertFalse(DeformMorphTargets.sourceProblem("region.panel") == null);
        assertFalse(DeformMorphTargets.sourceProblem("region.panel.max_disp.x") == null);
    }
}
