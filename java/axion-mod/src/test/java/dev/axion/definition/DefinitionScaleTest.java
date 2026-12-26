package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-188 D6 : l'échelle d'une definition, ce qu'elle multiplie et ce qu'elle laisse. */
class DefinitionScaleTest {

    private static final String MODELE = "mymod:axion/models/pickup.glb";
    private static final DefinitionRules REGLES = new DefinitionRules(true, Set.of(MODELE)::contains);

    /** Chaque feuille numérique d'un schéma, par son chemin : {@code .} une clé, {@code []} un tableau, {@code {}} un dictionnaire. */
    private static void leaves(SchemaNode node, String path, Set<String> out) {
        if (node instanceof SchemaNode.Obj obj) {
            obj.fields().forEach((name, field) -> leaves(field.node(), path.isEmpty() ? name : path + "." + name, out));
        } else if (node instanceof SchemaNode.Arr arr) {
            leaves(arr.item(), path + "[]", out);
        } else if (node instanceof SchemaNode.Dict dict) {
            leaves(dict.value(), path + ".{}", out);
        } else if (node instanceof SchemaNode.Nullable nullable) {
            leaves(nullable.node(), path, out);
        } else if (node instanceof SchemaNode.Num) {
            out.add(path);
        }
        // Textes, booléens, valeurs libres : ni longueur ni autre grandeur que l'échelle toucherait.
    }

    @Test
    @DisplayName("Chaque nombre du schéma 9, des moteurs du schéma 15, des pattes du 17 et des roues"
            + " escamotables du 18 est classé : une"
            + " longueur, une surface, ce qui dépend du type, ou ce qui ne change pas")
    void chaqueNombreDuSchemaEstClasse() {
        Set<String> feuilles = new TreeSet<>();
        leaves(SchemaOne.rootOf(9), "", feuilles);
        // Le schéma 15 (ADR-216) ajoute aux moteurs leur vitesse maximale et leurs sources de consigne.
        Set<String> quinze = new TreeSet<>();
        leaves(SchemaOne.rootOf(15), "", quinze);
        quinze.stream().filter(chemin -> chemin.startsWith("joints[].motor.")).forEach(feuilles::add);
        // Le schéma 17 (ADR-219) ajoute les pattes d'un marcheur.
        Set<String> dixSept = new TreeSet<>();
        leaves(SchemaOne.rootOf(17), "", dixSept);
        dixSept.stream().filter(chemin -> chemin.startsWith("vehicle.legs.")).forEach(feuilles::add);
        // Le schéma 18 (CAP-100, ADR-228) ajoute les roues escamotables, et (ADR-229) le débit d'une réserve qui se vide dans l'assembly attachée.
        Set<String> dixHuit = new TreeSet<>();
        leaves(SchemaOne.rootOf(18), "", dixHuit);
        dixHuit.stream().filter(chemin -> chemin.startsWith("wheels[].retract.")).forEach(feuilles::add);
        dixHuit.stream().filter(chemin -> chemin.startsWith("energy.stores[].feed.")).forEach(feuilles::add);

        Set<String> classes = new TreeSet<>();
        List<String> doubles = new ArrayList<>();
        for (Set<String> ensemble : List.of(
                DefinitionScale.LENGTHS, DefinitionScale.AREAS, DefinitionScale.BY_KIND, DefinitionScale.UNSCALED)) {
            for (String chemin : ensemble) {
                if (!classes.add(chemin)) {
                    doubles.add(chemin);
                }
            }
        }

        Set<String> sansClasse = new TreeSet<>(feuilles);
        sansClasse.removeAll(classes);
        assertTrue(sansClasse.isEmpty(),
                "des nombres que l'échelle ne sait pas classer — une longueur, ou non ? : " + sansClasse);
        Set<String> inconnus = new TreeSet<>(classes);
        inconnus.removeAll(feuilles);
        assertTrue(inconnus.isEmpty(), "des chemins classés qui ne sont plus dans le schéma : " + inconnus);
        assertTrue(doubles.isEmpty(), "des chemins classés deux fois : " + doubles);
    }

    private static final String MECANISME = """
            "scale": SCALE,
            "physics": {"mass": 30.0, "center_of_mass": [0.0, 0.4, 0.0], "collides_with": ["world"]},
            "bodies": [{"name": "chassis", "root_node": "chassis", "mass": 10.0}],
            "joints": [
              {"name": "arbre", "type": "revolute", "a": "chassis", "b_node": "roue", "axis": [0, 0, 1],
               "anchor": [0.0, 1.0, 0.0], "limits": [-1.0, 1.0],
               "motor": {"target": 0.5, "stiffness": 50.0, "max_force": 100.0}, "break": {"force": 500.0}},
              {"name": "coulisse", "type": "prismatic", "a": "chassis", "b_node": "chariot", "axis": [1, 0, 0],
               "anchor": [1.0, 0.0, 0.0], "limits": [0.0, 0.8], "motor": {"target": 0.5, "stiffness": 80.0}},
              {"name": "libre", "type": "generic", "a": "chassis", "b_node": "rotule",
               "axes": [{"mode": "limited", "limits": [-0.5, 0.5]}, {"mode": "free"}, {"mode": "locked"},
                        {"mode": "limited", "limits": [-0.5, 0.5]}, {"mode": "free"}, {"mode": "locked"}]},
              {"name": "ressort", "type": "spring", "a": "chassis", "b_node": "bras",
               "rest_length": 0.4, "stiffness": 300.0, "damping": 20.0},
              {"name": "arbre_b", "type": "revolute", "a": "chassis", "b_node": "pignon", "axis": [0, 0, 1]}
            ],
            "couplings": [
              {"name": "cremaillere", "type": "rack", "joints": ["arbre", "coulisse"], "ratio": 0.25},
              {"name": "reducteur", "type": "gear", "joints": ["arbre", "arbre_b"], "ratio": 2.0}
            ],
            "tuning": {"ranges": {"coupling.cremaillere.ratio": {"min": 0.1, "max": 0.5}}},
            "wheels": [{"node": "roue", "radius": 0.3, "width": 0.2, "mass": 12.0,
                        "suspension": {"rest_length": 0.25, "max_travel": 0.15, "stiffness": 40000.0}}],
            "aero": {"drag_coefficient": 0.3, "frontal_area": 2.0, "surfaces": [{"node": "aile", "area": 0.5, "cl": 1.1}]},
            "seats": [{"name": "avant", "node": "siege", "exit_offsets": [[1.0, 0.0, 0.0], [-1.0, 0.0, 0.0]],
                       "occupant": {"scale": 1.2, "eye": [0.0, 0.5, 0.0]}}],
            "cameras": [{"name": "vue", "kind": "follow", "distance": 6.0, "height": 2.0, "fov": 70.0}],
            "sensors": [{"name": "zone", "node": "chassis", "shape": "box", "size": [1.0, 2.0, 3.0]}],
            "procedural": [
              {"node": "piston", "channel": "translation", "axis": "y", "source": "vehicle.speed",
               "scale": 0.02, "clamp": [0.0, 0.3]},
              {"node": "arbre", "channel": "rotation", "axis": "z", "source": "vehicle.speed", "scale": 0.02}
            ]
            """;

    private static JsonObject lire(String echelle) throws DefinitionException {
        String json = "{\"schema\": 9, \"asset\": \"mymod:models/pickup.glb\", \"kind\": \"vehicle\", "
                + MECANISME.replace("\"scale\": SCALE,", echelle.isEmpty() ? "" : "\"scale\": " + echelle + ",") + "}";
        return DefinitionRegistry.read(
                "mymod:axion/definitions/pickup.json", json.getBytes(StandardCharsets.UTF_8), REGLES).root();
    }

    private static double nombre(JsonObject racine, String... chemin) {
        com.google.gson.JsonElement element = racine;
        for (String clef : chemin) {
            element = element instanceof JsonArray liste
                    ? liste.get(Integer.parseInt(clef))
                    : ((JsonObject) element).get(clef);
        }
        return element.getAsDouble();
    }

    @Test
    @DisplayName("D6 : à l'échelle 0,5, les longueurs sont moitié, les surfaces au quart, le reste intact")
    void leMondeALEchelle() throws DefinitionException {
        JsonObject moitie = lire("0.5");

        assertEquals(0.2, nombre(moitie, "physics", "center_of_mass", "1"), 1e-12, "le centre de masse est une longueur");
        assertEquals(0.5, nombre(moitie, "joints", "0", "anchor", "1"), 1e-12, "l'ancrage d'un joint");
        assertEquals(0.15, nombre(moitie, "wheels", "0", "radius"), 1e-12);
        assertEquals(0.075, nombre(moitie, "wheels", "0", "suspension", "max_travel"), 1e-12);
        assertEquals(0.5, nombre(moitie, "aero", "frontal_area"), 1e-12, "2 m² à l'échelle 0,5 : 0,5 m²");
        assertEquals(0.125, nombre(moitie, "aero", "surfaces", "0", "area"), 1e-12);
        assertEquals(0.5, nombre(moitie, "seats", "0", "exit_offsets", "0", "0"), 1e-12, "la sortie d'un siège");
        assertEquals(3.0, nombre(moitie, "cameras", "0", "distance"), 1e-12);
        assertEquals(1.5, nombre(moitie, "sensors", "0", "size", "2"), 1e-12);
        assertEquals(0.2, nombre(moitie, "joints", "3", "rest_length"), 1e-12, "un ressort");

        // Ce qui est déclaré en unités physiques, ou qui n'est pas une longueur, reste ce qu'on a écrit.
        assertEquals(30.0, nombre(moitie, "physics", "mass"), "une masse déclarée ne change pas");
        assertEquals(10.0, nombre(moitie, "bodies", "0", "mass"));
        assertEquals(12.0, nombre(moitie, "wheels", "0", "mass"));
        assertEquals(40000.0, nombre(moitie, "wheels", "0", "suspension", "stiffness"));
        assertEquals(500.0, nombre(moitie, "joints", "0", "break", "force"));
        assertEquals(100.0, nombre(moitie, "joints", "0", "motor", "max_force"));
        assertEquals(50.0, nombre(moitie, "joints", "0", "motor", "stiffness"), "une raideur ne change pas");
        assertEquals(300.0, nombre(moitie, "joints", "3", "stiffness"));
        assertEquals(0.125, nombre(moitie, "couplings", "0", "ratio"), 1e-12, "le rayon d'un pignon est une longueur");
        assertEquals(0.05, nombre(moitie, "tuning", "ranges", "coupling.cremaillere.ratio", "min"), 1e-12,
                "et la plage de son paramètre le suit");
        assertEquals(0.25, nombre(moitie, "tuning", "ranges", "coupling.cremaillere.ratio", "max"), 1e-12);
        assertEquals(2.0, nombre(moitie, "couplings", "1", "ratio"), "le rapport d'un engrenage n'a pas d'unité");
        assertEquals(0.3, nombre(moitie, "aero", "drag_coefficient"));
        assertEquals(70.0, nombre(moitie, "cameras", "0", "fov"));
        assertEquals(1.2, nombre(moitie, "seats", "0", "occupant", "scale"), "l'échelle d'un occupant reste la sienne");
        assertEquals(0.5, nombre(moitie, "seats", "0", "occupant", "eye", "1"));
        assertEquals(0.5, nombre(moitie, "scale"), "le champ reste ce que l'auteur a écrit");
    }

    @Test
    @DisplayName("D6 : une limite est une longueur pour un joint prismatique, un angle pour un joint tournant ; un axe générique, de même")
    void lUniteDUneLimiteDependDuJoint() throws DefinitionException {
        JsonObject moitie = lire("0.5");
        assertEquals(1.0, nombre(moitie, "joints", "0", "limits", "1"), "un joint tournant : des radians");
        assertEquals(0.5, nombre(moitie, "joints", "0", "motor", "target"), "sa cible est un angle");
        assertEquals(0.4, nombre(moitie, "joints", "1", "limits", "1"), 1e-12, "un joint prismatique : des mètres");
        assertEquals(0.25, nombre(moitie, "joints", "1", "motor", "target"), 1e-12);
        assertEquals(80.0, nombre(moitie, "joints", "1", "motor", "stiffness"));
        assertEquals(0.25, nombre(moitie, "joints", "2", "axes", "0", "limits", "1"), 1e-12, "axe linéaire x");
        assertEquals(0.5, nombre(moitie, "joints", "2", "axes", "3", "limits", "1"), "axe angulaire x : des radians");
    }

    @Test
    @DisplayName("D6 : une piste procédurale de translation sort des mètres ; une rotation, non")
    void uneTranslationProceduraleSuitLEchelle() throws DefinitionException {
        JsonObject moitie = lire("0.5");
        assertEquals(0.01, nombre(moitie, "procedural", "0", "scale"), 1e-12);
        assertEquals(0.15, nombre(moitie, "procedural", "0", "clamp", "1"), 1e-12);
        assertEquals(0.02, nombre(moitie, "procedural", "1", "scale"), "une rotation reste en radians");

        JsonObject sansFacteur = lireSansFacteurDePiste();
        assertEquals(0.5, nombre(sansFacteur, "procedural", "0", "scale"), 1e-12,
                "sans facteur écrit, la courbe sort des mètres et reçoit l'échelle");
    }

    private static JsonObject lireSansFacteurDePiste() throws DefinitionException {
        String json = "{\"schema\": 9, \"asset\": \"mymod:models/pickup.glb\", \"kind\": \"articulated\", \"scale\": 0.5,"
                + " \"procedural\": [{\"node\": \"piston\", \"channel\": \"translation\", \"axis\": \"y\","
                + " \"source\": \"vehicle.speed\", \"map\": [[0, 0], [10, 1]]}]}";
        return DefinitionRegistry.read(
                "mymod:axion/definitions/pickup.json", json.getBytes(StandardCharsets.UTF_8), REGLES).root();
    }

    @Test
    @DisplayName("D6 : sans échelle, ou à 1, la definition ne bouge pas d'un octet ; l'empreinte est celle de ce que l'auteur a écrit")
    void sansEchelleRienNeChange() throws DefinitionException {
        JsonObject sans = lire("");
        JsonObject un = lire("1.0");
        assertEquals(0.3, nombre(sans, "wheels", "0", "radius"));
        assertEquals(0.3, nombre(un, "wheels", "0", "radius"));
        JsonObject authored = JsonParser.parseString("{\"a\": 1}").getAsJsonObject();
        assertSame(authored, DefinitionScale.apply(authored), "à 1, c'est le même document");

        String json = "{\"schema\": 9, \"asset\": \"mymod:models/pickup.glb\", \"kind\": \"vehicle\", "
                + MECANISME.replace("SCALE", "0.5") + "}";
        Definition moitie = DefinitionRegistry.read(
                "mymod:axion/definitions/pickup.json", json.getBytes(StandardCharsets.UTF_8), REGLES);
        assertEquals(CanonicalJson.sha256(JsonParser.parseString(json)), moitie.sha256(),
                "l'empreinte porte sur le texte de l'auteur, pas sur des mètres déjà multipliés");
        assertEquals(0.5, moitie.scale());
        assertEquals("mymod:axion/models/pickup.glb#scale=0.5", moitie.assetKey());
    }

    @Test
    @DisplayName("D6 : l'échelle est de 0,1 à 10 et n'existe qu'au schéma 9")
    void lesBornesDeLEchelle() {
        for (String hors : new String[] {"0.05", "11", "0", "\"1\""}) {
            DefinitionException refus = assertThrows(DefinitionException.class, () -> lire(hors), hors);
            assertEquals("$.scale", refus.path(), hors);
        }
        assertEquals("$.scale", assertThrows(DefinitionException.class, () -> {
            String json = "{\"schema\": 8, \"asset\": \"mymod:models/pickup.glb\", \"kind\": \"vehicle\", \"scale\": 0.5}";
            DefinitionRegistry.read(
                    "mymod:axion/definitions/pickup.json", json.getBytes(StandardCharsets.UTF_8), REGLES);
        }).path());
    }
}
