package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * ADR-218, tranche 3 : les voies d'un modèle au schéma 17 — {@code rail_tracks}, leurs sections, {@code rail_switches} —,
 * leurs refus nommés, leur lecture et leur géométrie depuis les nodes de l'asset (T-499).
 */
class ModelRailsTest {

    private static final String MODELE = "mymod:axion/models/module.glb";
    private static final DefinitionRules REGLES = new DefinitionRules(true, Set.of(MODELE)::contains);

    private static final String TRONC = "{\"name\": \"tronc\", \"points\": [\"p0\", \"p1\", \"p2\"],"
            + " \"sections\": [{\"name\": \"chaine\", \"from\": \"p0\", \"to\": \"p1\", \"kind\": \"lift\","
            + " \"speed\": 3, \"force\": 40000, \"command\": \"var.chaine\"},"
            + " {\"name\": \"frein\", \"from\": \"p2\", \"to\": \"p1\", \"kind\": \"brake\", \"speed\": 1,"
            + " \"force\": 20000}]}";
    private static final String GAUCHE = "{\"name\": \"gauche\", \"points\": [\"p2\", \"g1\"]}";
    private static final String DROITE = "{\"name\": \"droite\", \"points\": [\"p2\", \"d1\"]}";
    private static final String AIGUILLE = "{\"name\": \"aiguille\", \"track\": \"tronc\", \"end\": \"end\","
            + " \"branches\": [\"gauche\", \"droite\"]}";

    private static String module(int schema, String tracks, String switches) {
        return "{\"schema\": " + schema + ", \"asset\": \"mymod:models/module.glb\", \"kind\": \"rigid_object\","
                + " \"variables\": {\"chaine\": {\"type\": \"float\", \"default\": 0}},"
                + " \"rail_tracks\": [" + tracks + "]"
                + (switches == null ? "" : ", \"rail_switches\": [" + switches + "]") + "}";
    }

    private static Definition lire(String json) throws DefinitionException {
        return DefinitionRegistry.read("mymod:axion/definitions/module.json", json.getBytes(StandardCharsets.UTF_8),
                REGLES);
    }

    private static DefinitionException refus(String json) {
        return assertThrows(DefinitionException.class, () -> lire(json));
    }

    @Test
    @DisplayName("ADR-218 D2 : au schéma 17 toute assembly déclare des voies et des aiguillages ; au 16, inconnus")
    void schema() throws DefinitionException {
        Definition module = lire(module(17, TRONC + ", " + GAUCHE + ", " + DROITE, AIGUILLE));
        ModelRails rails = ModelRails.of(module.root());
        assertEquals(3, rails.tracks().size());
        ModelRails.Track tronc = rails.tracks().get(0);
        assertEquals(List.of("p0", "p1", "p2"), tronc.points());
        assertFalse(tronc.closed());
        assertEquals(new ModelRails.Section("chaine", 0, 1, ModelRails.LIFT, 3f, 40000f, "var.chaine"),
                tronc.sections().get(0));
        assertEquals(new ModelRails.Section("frein", 2, 1, ModelRails.BRAKE, 1f, 20000f, null),
                tronc.sections().get(1));
        assertEquals(new ModelRails.Switch("aiguille", 0, true, List.of(1, 2), null), rails.switches().get(0));
        assertTrue(ModelRails.of(lire(module(17, GAUCHE, null)).root()).switches().isEmpty());
        assertEquals("$.rail_tracks", refus(module(16, GAUCHE, null)).path());
    }

    @Test
    @DisplayName("ADR-218 D2, D6 : les refus d'une voie, d'une section et d'un aiguillage se nomment")
    void refusNommes() {
        assertEquals("$.rail_tracks[0].points",
                refus(module(17, "{\"name\": \"courte\", \"points\": [\"p0\"]}", null)).path());
        assertEquals("$.rail_tracks[0].points",
                refus(module(17, "{\"name\": \"double\", \"points\": [\"p0\", \"p1\", \"p0\"]}", null)).path());
        assertEquals("$.rail_tracks[0].sections[1].to",
                refus(module(17, TRONC.replace("\"to\": \"p1\", \"kind\": \"brake\"",
                        "\"to\": \"x9\", \"kind\": \"brake\""), null)).path());
        assertEquals("$.rail_tracks[0].sections[0].to",
                refus(module(17, TRONC.replace("\"to\": \"p1\", \"kind\": \"lift\"",
                        "\"to\": \"p0\", \"kind\": \"lift\""), null)).path());
        assertEquals("$.rail_tracks[0].sections[0].kind",
                refus(module(17, TRONC.replace("\"lift\"", "\"loop\""), null)).path());
        assertEquals("$.rail_tracks[0].sections[0].force",
                refus(module(17, TRONC.replace("\"force\": 40000", "\"force\": 0"), null)).path());
        assertEquals("$.rail_switches[0].branches[0]",
                refus(module(17, TRONC + ", " + GAUCHE + ", " + DROITE,
                        AIGUILLE.replace("[\"gauche\", \"droite\"]", "[\"tronc\", \"droite\"]"))).path());
        assertTrue(refus(module(17, TRONC + ", " + GAUCHE + ", " + DROITE,
                AIGUILLE.replace("\"gauche\", \"droite\"", "\"gauche\", \"nulle\""))).path()
                .startsWith("$.rail_switches[0].branches[1]"));
        assertEquals("$.rail_switches[1].end",
                refus(module(17, TRONC + ", " + GAUCHE + ", " + DROITE,
                        AIGUILLE + ", " + AIGUILLE.replace("\"aiguille\"", "\"autre\""))).path());
        assertEquals("$.rail_switches[0].track",
                refus(module(17, TRONC.replace("\"points\"", "\"closed\": true, \"points\"") + ", " + GAUCHE + ", "
                        + DROITE, AIGUILLE)).path());
        assertEquals("$.rail_switches[0].branches",
                refus(module(17, TRONC + ", " + GAUCHE, AIGUILLE.replace(", \"droite\"", ""))).path());
    }

    @Test
    @DisplayName("ADR-218 D6 : une commande met en marche au-dessus de 0,5 et choisit la branche arrondie, bornée")
    void commandes() {
        assertTrue(ModelRails.active(1));
        assertFalse(ModelRails.active(0.5));
        assertFalse(ModelRails.active(Double.NaN));
        assertEquals(0, ModelRails.branch(-3, 2));
        assertEquals(1, ModelRails.branch(0.6, 2));
        assertEquals(1, ModelRails.branch(7, 2));
        assertEquals(0, ModelRails.branch(Double.POSITIVE_INFINITY, 3));
    }

    @Test
    @DisplayName("ADR-218 D2 : chaque point est un node — sa position au corps, son −Z la tangente, son +Y le haut")
    void geometrie() {
        ModelRails.Track voie = new ModelRails.Track("v", List.of("a", "b"), false, List.of());
        List<String> noms = List.of("racine", "a", "b", "ailleurs");
        // b tourné d'un quart de tour autour de +Y : son −Z regarde vers −X.
        float s = (float) Math.sqrt(0.5);
        float[][] rotations = {{0, 0, 0, 1}, {0, 0, 0, 1}, {0, s, 0, s}, {0, 0, 0, 1}};
        float[][] positions = {{0, 0, 0}, {1, 2, 3}, {4, 5, 6}, {0, 0, 0}};
        int[] corps = {0, 1, 1, 0};
        ModelRails.Geometry geometrie = ModelRails.geometry(voie, noms, n -> corps[n], n -> positions[n],
                n -> rotations[n]);
        assertEquals(1, geometrie.body());
        assertArrayEquals(new float[] {1, 2, 3, 0, 0, -1, 0, 1, 0}, geometrie.ends().get(0), 1e-6f);
        assertArrayEquals(new float[] {4, 5, 6, -1, 0, 0, 0, 1, 0}, geometrie.ends().get(1), 1e-6f);
        // Un point sur un autre corps, ou absent de l'asset : pas de voie.
        assertNull(ModelRails.geometry(new ModelRails.Track("v", List.of("a", "ailleurs"), false, List.of()), noms,
                n -> corps[n], n -> positions[n], n -> rotations[n]));
        assertNull(ModelRails.geometry(new ModelRails.Track("v", List.of("a", "x"), false, List.of()), noms,
                n -> corps[n], n -> positions[n], n -> rotations[n]));
    }
}
