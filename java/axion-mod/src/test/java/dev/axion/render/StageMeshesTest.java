package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-1641 (A419, T-851, R-1232, R-1243) : le mesh d'une part à son étape de dommage, et la part qui disparaît détruite. */
class StageMeshesTest {

    /** 0 la caisse ; 1 la porte et ses trois variantes ; 5 le capot, son mesh et sa variante détruite ; 8 un verrou sur le capot. */
    private static final List<String> NODES = List.of("caisse", "porte", "porte_saine", "porte_tordue", "porte_pliee",
            "capot", "capot_sain", "capot_plie", "verrou");
    private static final int[] PARENTS = {-1, 0, 1, 1, 1, 0, 5, 5, 5};

    private static final String PORTE = """
            {"name": "porte", "root_node": "porte", "health": 100,
             "meshes": {"intact": "porte_saine", "damaged": "porte_tordue", "destroyed": "porte_pliee"}}""";

    private static JsonObject definition(int schema, String extra, String... parts) {
        return JsonParser.parseString("{\"schema\": " + schema + extra + ", \"parts\": [{\"name\": \"abstraite\"}, "
                + String.join(", ", parts) + "]}").getAsJsonObject();
    }

    /** Une région sur la part de l'asset dont la racine est ce node. */
    private static DeformGeometry region(int root) {
        List<DeformTestGeometry.Node> nodes = new ArrayList<>();
        for (int parent : PARENTS) {
            nodes.add(DeformTestGeometry.node(parent, 0, 0, 0));
        }
        return DeformGeometry.parse(DeformTestGeometry.defm(List.of(DeformTestGeometry.region("tole", 0, 3, 0, 0, 0, 1))),
                DeformTestGeometry.strc(new String[] {"tole"}, new int[] {root}), DeformTestGeometry.nodes(nodes));
    }

    private static StageMeshes of(JsonObject root, DeformGeometry geometry) {
        return StageMeshes.of(root, NODES, PARENTS, geometry, note -> assertTrue(false, note));
    }

    private static Set<String> hidden(StageMeshes meshes, int stage, int level) {
        boolean[] mask = meshes.hidden(rank -> stage, level);
        Set<String> names = new TreeSet<>();
        for (int node = 0; mask != null && node < mask.length; node++) {
            if (mask[node]) {
                names.add(NODES.get(node));
            }
        }
        return names;
    }

    private static final Set<String> SAINE = Set.of("porte_tordue", "porte_pliee");
    private static final Set<String> TORDUE = Set.of("porte_saine", "porte_pliee");
    private static final Set<String> PLIEE = Set.of("porte_saine", "porte_tordue");

    @Test
    @DisplayName("T-1641 : à Q-0, trois meshes selon l'étape ; dès Q-1 le champ montre le dommage, seule la destruction change le mesh")
    void parEtape() {
        StageMeshes meshes = of(definition(22, "", PORTE), region(1));
        List<Set<String>> atQ0 = List.of(SAINE, SAINE, TORDUE, TORDUE, PLIEE, PLIEE);
        List<Set<String>> shown = List.of(SAINE, SAINE, SAINE, SAINE, PLIEE, PLIEE);
        for (int stage = 0; stage < 6; stage++) {
            assertEquals(atQ0.get(stage), hidden(meshes, stage, 0), "Q-0, étape " + stage);
            for (int level = 1; level <= 4; level++) {
                assertEquals(shown.get(stage), hidden(meshes, stage, level), "Q-" + level + ", étape " + stage);
            }
        }
    }

    @Test
    @DisplayName("T-1641 : une part que le champ ne peut pas montrer prend ses variantes à tout niveau")
    void sansChamp() {
        assertEquals(TORDUE, hidden(of(definition(22, "", PORTE), null), 2, 4), "aucune région dans l'asset");
        assertEquals(TORDUE, hidden(of(definition(22, "", PORTE, "{\"name\": \"capot\", \"root_node\": \"capot\"}"), region(5)), 2, 4),
                "la région est au capot");
        assertEquals(SAINE, hidden(of(definition(22, "", PORTE), region(3)), 2, 4), "une région plus bas que la racine est à la part");
        assertEquals(TORDUE, hidden(of(definition(22, ", \"deformation\": {\"enabled\": false}", PORTE), region(1)), 2, 4));
        assertEquals(TORDUE, hidden(of(definition(22, "", PORTE.replace("\"health\"", "\"flags\": [\"no_deform\"], \"health\"")),
                region(1)), 2, 4));
    }

    @Test
    @DisplayName("T-1641 : une variante non déclarée cède à la moins abîmée ; sans intact, elle s'ajoute à la part")
    void replis() {
        StageMeshes sansPliee = of(definition(22, "", PORTE.replace("\"porte_pliee\"", "null")), region(1));
        assertEquals(Set.of("porte_saine"), hidden(sansPliee, 4, 0), "détruite, elle garde l'abîmée");
        assertEquals(Set.of("porte_tordue"), hidden(sansPliee, 4, 2), "le champ montre son dommage : l'intacte se déforme");
        StageMeshes sansTordue = of(definition(22, "", PORTE.replace("\"damaged\": \"porte_tordue\", ", "")), region(1));
        assertEquals(Set.of("porte_pliee"), hidden(sansTordue, 3, 0), "abîmée, elle reste intacte");
        StageMeshes ajoutee = of(definition(22, "", PORTE.replace("\"intact\": \"porte_saine\", ", "")), region(1));
        assertEquals(Set.of("porte_pliee"), hidden(ajoutee, 2, 0));
        assertNull(StageMeshes.of(definition(22, "", "{\"name\": \"porte\", \"root_node\": \"porte\","
                + " \"meshes\": {\"intact\": \"porte_saine\"}}"), NODES, PARENTS, null, note -> {}), "rien ne la remplace jamais");
    }

    @Test
    @DisplayName("T-1641 : hide_when_destroyed cache la racine de la part dès sa destruction, à tout schéma et à tout niveau")
    void disparait() {
        String capot = "{\"name\": \"capot\", \"root_node\": \"capot\", \"health\": 50, \"flags\": [\"hide_when_destroyed\"]}";
        for (int schema : new int[] {1, 22}) {
            StageMeshes meshes = of(definition(schema, "", capot), region(5));
            assertNotNull(meshes);
            for (int level = 0; level <= 4; level++) {
                assertEquals(Set.of(), hidden(meshes, 3, level));
                assertEquals(Set.of("capot"), hidden(meshes, 4, level));
                assertEquals(Set.of("capot"), hidden(meshes, 5, level));
            }
        }
    }

    @Test
    @DisplayName("T-1641 : avant le schéma 22, meshes ne s'exécute pas ; sans rien qui dépende d'une étape, rien n'est lu")
    void rienADire() {
        assertFalse(StageMeshes.declared(definition(21, "", PORTE)));
        assertNull(of(definition(21, "", PORTE), region(1)));
        assertTrue(StageMeshes.declared(definition(22, "", PORTE)));
        assertFalse(StageMeshes.declared(new JsonObject()));
        assertNull(of(definition(1, "", "{\"name\": \"capot\", \"root_node\": \"capot\", \"flags\": [\"hide_when_destroyed\"]}"),
                region(5)).hidden(rank -> 0, 0), "intacte, elle ne cache rien : aucune apparence n'est à refaire");
    }

    @Test
    @DisplayName("T-1641 : une part au rang du DEFN, chacune à son étape")
    void parPart() {
        String capot = "{\"name\": \"capot\", \"root_node\": \"capot\", \"health\": 50,"
                + " \"meshes\": {\"intact\": \"capot_sain\", \"destroyed\": \"capot_plie\"}}";
        StageMeshes meshes = of(definition(22, "", PORTE, capot), null);
        boolean[] mask = meshes.hidden(rank -> rank == 1 ? 4 : 0, 0);
        assertTrue(mask[6] && !mask[7], "le capot, second du DEFN, est détruit : l'abstraite n'y compte pas");
        assertTrue(mask[3] && mask[4] && !mask[2], "la porte est intacte");
    }

    @Test
    @DisplayName("T-1641 : une variante sous un node que son choix cache ne se verrait jamais : c'est dit")
    void notes() {
        List<String> notes = new ArrayList<>();
        String capot = "{\"name\": \"capot\", \"root_node\": \"capot\", \"health\": 50, \"flags\": [\"hide_when_destroyed\"],"
                + " \"meshes\": {\"intact\": \"capot\", \"damaged\": \"verrou\", \"destroyed\": \"capot_plie\"}}";
        assertNotNull(StageMeshes.of(definition(22, "", capot), NODES, PARENTS, null, notes::add));
        assertEquals(3, notes.size(), notes.toString());
        assertTrue(notes.stream().allMatch(note -> note.startsWith("part « capot »")), notes.toString());
    }
}
