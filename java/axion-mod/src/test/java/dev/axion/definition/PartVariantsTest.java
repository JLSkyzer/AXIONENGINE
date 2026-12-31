package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-1640 (A419, R-595, R-1232, R-1250, R-1275) : ce qu'une definition dit de sa casse, jugé et écrit au {@code DEFN} 17. */
class PartVariantsTest {

    private static final DefinitionRules RULES =
            new DefinitionRules(true, Set.of("mymod:axion/models/barriere.glb")::contains);

    /** Une barrière : une part sans racine (hors du DEFN), une lisse à étapes, un poteau. */
    private static JsonObject barriere(int schema) {
        return JsonParser.parseString("""
                {
                  "schema": %d,
                  "asset": "mymod:models/barriere.glb",
                  "kind": "static",
                  "physics": { "collides_with": ["world"] },
                  "parts": [ { "name": "abstraite" },
                             { "name": "lisse", "root_node": "lisse", "health": 100.0, "deform_regions": ["lisse"],
                               "flags": ["hide_when_destroyed"],
                               "meshes": { "intact": "lisse_droite", "damaged": "lisse_tordue", "destroyed": null },
                               "collider_variants": { "HEAVY": "choc_lourd", "DAMAGED": "choc" } },
                             { "name": "poteau", "root_node": "poteau", "health": 50.0, "deform_regions": ["poteau"],
                               "flags": ["no_deform"] } ]
                }
                """.formatted(schema)).getAsJsonObject();
    }

    private static JsonObject part(JsonObject root, int index) {
        return root.getAsJsonArray("parts").get(index).getAsJsonObject();
    }

    private static Definition read(JsonObject root) throws DefinitionException {
        return DefinitionRegistry.read("mymod:axion/definitions/barriere.json",
                root.toString().getBytes(StandardCharsets.UTF_8), RULES);
    }

    private static DefinitionEncoder.Encoded encode(JsonObject root) throws DefinitionException {
        return DefinitionEncoder.encode(read(root), true, CollisionGroupRegistry.empty(), name -> 7);
    }

    private static ByteBuffer wrap(DefinitionEncoder.Encoded encoded) {
        return ByteBuffer.wrap(encoded.bytes()).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static int[] partFlags(JsonObject root) throws DefinitionException {
        DefinitionEncoder.Encoded encoded = encode(root);
        ByteBuffer in = wrap(encoded);
        int at = DefinitionEncoder.HEADER_BYTES + encoded.references().size() * DefinitionEncoder.REFERENCE_BYTES;
        return new int[] {in.getShort(at + 6), in.getShort(at + DefinitionEncoder.PART_BYTES + 6)};
    }

    private static List<String> warnings(JsonObject root) {
        List<String> lines = new ArrayList<>();
        PartVariants.warn(root, (path, reason) -> lines.add(path + " : " + reason));
        return lines;
    }

    private static String refus(Consumer<JsonObject> mutation) {
        JsonObject root = barriere(22);
        mutation.accept(root);
        return assertThrows(DefinitionException.class, () -> read(root)).path();
    }

    @Test
    @DisplayName("T-1640 : le DEFN 17 finit par VARIANTS : le node, la part à son rang du DEFN, l'étape, par étape croissante")
    void section() throws DefinitionException {
        DefinitionEncoder.Encoded encoded = encode(barriere(22));
        ByteBuffer in = wrap(encoded);
        assertEquals(DefinitionEncoder.FLAG_VARIANTS, in.getShort(6) & DefinitionEncoder.FLAG_VARIANTS);
        int at = encoded.bytes().length - PartVariants.size(2);
        assertEquals(2, in.getShort(at), "deux rechanges");
        assertEquals(0, in.getShort(at + 2), "réservé");
        String[] nodes = {"choc", "choc_lourd"};
        for (int entry = 0; entry < 2; entry++) {
            int from = at + PartVariants.HEADER_BYTES + entry * PartVariants.ENTRY_BYTES;
            DefinitionChecker.AssetReference reference = encoded.references().get(in.getInt(from));
            assertEquals(nodes[entry], reference.name());
            assertEquals(NameCategory.NODE, reference.category());
            assertEquals(0, in.getShort(from + 4), "la lisse est la première part du DEFN : l'abstraite n'y est pas");
            assertEquals(2 + entry, in.get(from + 6), "DAMAGED, puis HEAVY, quel que soit l'ordre du document");
            assertEquals(0, in.get(from + 7));
        }
        assertEquals(List.of(0), java.util.Arrays.stream(PartVariants.parts(barriere(22))).boxed().toList());
    }

    @Test
    @DisplayName("T-1640 : no_deform rend la part rigide, enabled: false éteint la definition entière ; un autre schéma aussi")
    void drapeaux() throws DefinitionException {
        for (int schema : new int[] {1, 22}) {
            JsonObject root = barriere(schema);
            if (schema == 1) {
                part(root, 1).remove("meshes");
                part(root, 1).remove("collider_variants");
            }
            assertEquals(DefinitionEncoder.PART_DEFORMABLE, partFlags(root)[0], "schéma " + schema);
            assertEquals(DefinitionEncoder.PART_RIGID, partFlags(root)[1], "une région déclarée ne l'emporte pas");
            assertEquals(0, wrap(encode(root)).getShort(6) & DefinitionEncoder.FLAG_NO_DEFORMATION);
            root.add("deformation", JsonParser.parseString("{\"enabled\": false}"));
            assertEquals(0, partFlags(root)[0] & DefinitionEncoder.PART_DEFORMABLE);
            assertEquals(DefinitionEncoder.FLAG_NO_DEFORMATION,
                    wrap(encode(root)).getShort(6) & DefinitionEncoder.FLAG_NO_DEFORMATION);
        }
        JsonObject suivie = barriere(22);
        assertTrue(Follow.requested(suivie));
        part(suivie, 1).getAsJsonArray("flags").add("no_deform");
        assertFalse(Follow.requested(suivie), "aucune part ne bouge : il n'y a rien à suivre");
    }

    @Test
    @DisplayName("T-1640 : avant le schéma 22, meshes et collider_variants se lisent sans s'exécuter, et l'avertissement le dit")
    void avantLeSchemaVingtDeux() throws DefinitionException {
        JsonObject root = barriere(21);
        DefinitionEncoder.Encoded encoded = encode(root);
        assertEquals(0, wrap(encoded).getShort(6) & DefinitionEncoder.FLAG_VARIANTS);
        assertTrue(encoded.references().stream().noneMatch(reference -> reference.path().contains("collider_variants")
                || reference.path().contains("meshes")), "le natif n'y cherche aucun node");
        assertEquals(0, PartVariants.parts(root).length);
        List<String> lines = warnings(root);
        assertEquals(2, lines.size(), lines.toString());
        assertTrue(lines.get(0).startsWith("$.parts[1].meshes : le schéma 22"), lines.get(0));
        assertTrue(lines.get(1).startsWith("$.parts[1].collider_variants : le schéma 22"), lines.get(1));
        assertEquals(List.of(), warnings(barriere(22)));
    }

    @Test
    @DisplayName("T-1640 : une étape sans collider de rechange possible, un nom qui n'en est pas une, une part sans racine : refusés")
    void refus() {
        assertEquals("$.parts[1].collider_variants.INTACT", refus(root ->
                part(root, 1).getAsJsonObject("collider_variants").addProperty("INTACT", "choc")));
        assertEquals("$.parts[1].collider_variants.DETACHED", refus(root ->
                part(root, 1).getAsJsonObject("collider_variants").addProperty("DETACHED", "choc")));
        assertEquals("$.parts[0].collider_variants", refus(root ->
                part(root, 0).add("collider_variants", JsonParser.parseString("{\"HEAVY\": \"choc\"}"))));
        assertEquals("$.parts[0].meshes", refus(root ->
                part(root, 0).add("meshes", JsonParser.parseString("{\"damaged\": \"lisse_tordue\"}"))));
    }

    @Test
    @DisplayName("T-1640 : une part sans santé ne change jamais d'étape : ce qui en dépend est dit sans effet")
    void sansSante() throws DefinitionException {
        JsonObject root = barriere(22);
        part(root, 1).remove("health");
        read(root);
        List<String> lines = warnings(root);
        assertEquals(1, lines.size(), lines.toString());
        assertTrue(lines.get(0).startsWith("$.parts[1] : ") && lines.get(0).contains("health"), lines.get(0));
    }

    @Test
    @DisplayName("T-1640 : min_quality est un plancher de niveau, off et l'absence n'en sont pas un")
    void plancher() {
        String[] levels = {"off", "low", "medium", "high", "ultra"};
        for (int rank = 0; rank < levels.length; rank++) {
            JsonObject root = barriere(22);
            JsonObject deformation = new JsonObject();
            deformation.addProperty("min_quality", levels[rank]);
            root.add("deformation", deformation);
            assertEquals(rank, DeformRules.floor(root), levels[rank]);
        }
        assertEquals(0, DeformRules.floor(barriere(22)));
        JsonObject sans = barriere(22);
        sans.add("deformation", new JsonObject());
        assertEquals(0, DeformRules.floor(sans));
        assertTrue(DeformRules.enabled(sans));
        sans.add("parts", new JsonArray());
        assertEquals(0, PartVariants.parts(sans).length);
    }

    @Test
    @DisplayName("T-1640 : les drapeaux et les tailles sont ceux du natif")
    void commeLeNatif() throws IOException {
        String definition = rust("definition.rs");
        assertTrue(definition.contains("pub const NO_DEFORMATION: u16 = 1 << 7;"), "NO_DEFORMATION");
        assertEquals(1 << 7, DefinitionEncoder.FLAG_NO_DEFORMATION);
        assertTrue(definition.contains("pub const VARIANTS: u16 = 1 << 8;"), "VARIANTS");
        assertEquals(1 << 8, DefinitionEncoder.FLAG_VARIANTS);
        assertTrue(definition.contains("pub const RIGID: u16 = 1 << 1;"), "RIGID");
        assertEquals(1 << 1, DefinitionEncoder.PART_RIGID);
        String damage = rust("damage.rs");
        for (String stage : PartVariants.COLLIDER_STAGES) {
            assertTrue(damage.contains("pub const " + stage + ": u8 = " + Damage.STAGES.indexOf(stage) + ";"), stage);
        }
    }

    private static String rust(String file) throws IOException {
        return Files.readString(Path.of(System.getProperty("axion.crates.dir"), "ax-model", "src", "dm", file));
    }
}
