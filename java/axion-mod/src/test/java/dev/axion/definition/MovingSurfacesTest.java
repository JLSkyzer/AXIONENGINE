package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-973 : les surfaces mobiles d'une definition (CAP-78, ADR-216 D5, D6) — leur forme au schéma 18, leurs refus nommés,
 * leur commande lue à une source, leur section du {@code DEFN} 11 au bit près, et les sources {@code surface.*} et
 * {@code joint.<nom>.command} que le schéma 18 déclare.
 */
class MovingSurfacesTest {

    private static final DefinitionRules RULES =
            new DefinitionRules(true, Set.of("mymod:axion/models/tapis.glb")::contains);

    /** Un tapis au schéma 18 : une bande que mène une variable, une rampe qui tourne toujours. */
    private static JsonObject tapis() {
        return JsonParser.parseString("""
                {
                  "schema": 18,
                  "asset": "mymod:models/tapis.glb",
                  "kind": "static",
                  "physics": { "collides_with": ["world"] },
                  "moving_surfaces": [
                    { "name": "bande", "node": "belt", "velocity": [0, 0, -2], "max_angle": 0.79,
                      "command": { "source": "var.marche", "scale": 0.5 } },
                    { "name": "rampe", "node": "ramp", "velocity": [1.5, 0, 0], "max_angle": 1.5707963267948966 } ],
                  "variables": {
                    "marche": { "type": "float", "min": -2, "max": 2, "replicate": "all" },
                    "secret": { "type": "float", "replicate": "none" }
                  },
                  "procedural": [
                    { "node": "belt", "channel": "translation", "axis": "z", "source": "surface.bande.travel" } ]
                }
                """).getAsJsonObject();
    }

    private static Definition read(JsonObject root) throws DefinitionException {
        return DefinitionRegistry.read("mymod:axion/definitions/tapis.json",
                root.toString().getBytes(StandardCharsets.UTF_8), RULES);
    }

    private static String refus(Consumer<JsonObject> mutation) {
        JsonObject root = tapis();
        mutation.accept(root);
        DefinitionException refus = assertThrows(DefinitionException.class, () -> read(root));
        return refus.path();
    }

    private static JsonObject surface(JsonObject root, int rank) {
        return root.getAsJsonArray("moving_surfaces").get(rank).getAsJsonObject();
    }

    private static JsonArray vecteur(double x, double y, double z) {
        JsonArray v = new JsonArray();
        v.add(x);
        v.add(y);
        v.add(z);
        return v;
    }

    @Test
    @DisplayName("T-973 : un tapis à deux surfaces se lit au schéma 18, dans l'ordre de la definition")
    void seLit() throws DefinitionException {
        Definition definition = assertDoesNotThrow(() -> read(tapis()));
        List<MovingSurfaces.Surface> surfaces = MovingSurfaces.of(definition.root());
        assertEquals(2, surfaces.size());
        assertEquals("bande", surfaces.get(0).name());
        assertEquals("belt", surfaces.get(0).node());
        assertArrayEquals(new float[] {0f, 0f, -2f}, surfaces.get(0).velocity());
        assertEquals(0.79, surfaces.get(0).maxAngle());
        assertEquals("var.marche", surfaces.get(0).command().source());
        assertEquals(0.5, surfaces.get(0).command().scale());
        assertNull(surfaces.get(1).command(), "sans source, la commande vaut 1");
        assertEquals(List.of("bande", "rampe"), MovingSurfaces.names(definition.root()));
        assertTrue(MovingSurfaces.declared(definition.root()));
    }

    @Test
    @DisplayName("T-973 : refus nommés — vitesse au-delà de 40, angle hors de ]0 ; π/2], nom en double, node absent,"
            + " plus de seize, champ inconnu, source inconnue, variable non répliquée, schéma 17")
    void refus() {
        assertEquals("$.moving_surfaces[0].velocity",
                refus(root -> surface(root, 0).add("velocity", vecteur(0, 30, -30))));
        assertEquals("$.moving_surfaces[0].velocity", refus(root -> surface(root, 0).add("velocity", new JsonArray())));
        assertEquals("$.moving_surfaces[0].max_angle", refus(root -> surface(root, 0).addProperty("max_angle", 0)));
        assertEquals("$.moving_surfaces[0].max_angle", refus(root -> surface(root, 0).addProperty("max_angle", 1.58)));
        assertEquals("$.moving_surfaces[1].name", refus(root -> surface(root, 1).addProperty("name", "bande")));
        assertEquals("$.moving_surfaces[0].node", refus(root -> surface(root, 0).remove("node")));
        assertEquals("$.moving_surfaces[0].vitesse", refus(root -> surface(root, 0).addProperty("vitesse", 1)));
        assertEquals("$.moving_surfaces", refus(root -> {
            JsonArray many = new JsonArray();
            for (int i = 0; i <= MovingSurfaces.MAX; i++) {
                JsonObject copy = surface(root, 1).deepCopy();
                copy.addProperty("name", "s" + i);
                many.add(copy);
            }
            root.add("moving_surfaces", many);
        }));
        assertEquals("$.moving_surfaces[0].command.source",
                refus(root -> surface(root, 0).getAsJsonObject("command").addProperty("source", "var.inconnue")));
        assertEquals("$.moving_surfaces[0].command.source",
                refus(root -> surface(root, 0).getAsJsonObject("command").addProperty("source", "var.secret")));
        assertEquals("$.procedural[0].source",
                refus(root -> root.getAsJsonArray("procedural").get(0).getAsJsonObject()
                        .addProperty("source", "surface.inconnue.travel")));
        assertEquals("$.moving_surfaces", refus(root -> root.addProperty("schema", 17)));
    }

    @Test
    @DisplayName("T-973 : la vitesse à la borne de 40 blocs/s est admise")
    void borne() {
        JsonObject root = tapis();
        surface(root, 0).add("velocity", vecteur(0, 0, MovingSurfaces.MAX_SPEED));
        assertDoesNotThrow(() -> read(root));
    }

    @Test
    @DisplayName("T-973 : joint.<nom>.command se déclare au schéma 18, pas au 17")
    void consigneDeJoint() {
        String document = """
                { "schema": %d, "asset": "mymod:models/tapis.glb", "kind": "articulated",
                  "physics": { "mass": 300.0, "collides_with": ["world"] },
                  "bodies": [ { "name": "base", "root_node": "base", "mass": 200.0 } ],
                  "joints": [ { "name": "bras", "type": "revolute", "a": "base", "b_node": "bras", "axis": [0, 0, 1],
                                "motor": { "speed": 0.0, "max_speed": 1.0, "max_force": 100.0 } } ],
                  "procedural": [ { "node": "aiguille", "channel": "rotation", "axis": "z",
                                    "source": "joint.bras.command" } ] }
                """;
        JsonObject dixHuit = JsonParser.parseString(document.formatted(18)).getAsJsonObject();
        JsonObject dixSept = JsonParser.parseString(document.formatted(17)).getAsJsonObject();
        assertDoesNotThrow(() -> read(dixHuit));
        DefinitionException refus = assertThrows(DefinitionException.class, () -> read(dixSept));
        assertEquals("$.procedural[0].source", refus.path());
    }

    @Test
    @DisplayName("T-973 : la commande vient de la source, à son échelle, bornée à [−1 ; 1] ; sans source 1 ; illisible,"
            + " la précédente tient")
    void commande() throws DefinitionException {
        List<MovingSurfaces.Surface> surfaces = MovingSurfaces.of(read(tapis()).root());
        List<String> ignorees = new ArrayList<>();
        float[] commandes = MovingSurfaces.commands(surfaces, null, () -> name -> 1.2, ignorees::add);
        assertArrayEquals(new float[] {0.6f, 1f}, commandes, "0,5 × 1,2 ; la rampe sans source");
        assertArrayEquals(new float[] {-1f, 1f},
                MovingSurfaces.commands(surfaces, commandes, () -> name -> -4.0, ignorees::add), "bornée");
        assertArrayEquals(new float[] {0.6f, 1f},
                MovingSurfaces.commands(surfaces, commandes, () -> name -> Double.NaN, ignorees::add),
                "non finie : la précédente");
        assertEquals(List.of("var.marche"), ignorees);
        assertEquals(-1.2, MovingSurfaces.speed(surfaces.get(0), -0.6f), 1e-6, "vitesse signée par la commande");
    }

    @Test
    @DisplayName("T-973 : la section des surfaces du DEFN 11 au bit près, à la fin, sous le drapeau MOVING_SURFACES")
    void defn() throws DefinitionException {
        Definition definition = read(tapis());
        List<DefinitionChecker.AssetReference> references = DefinitionChecker.assetReferences(definition.root());
        byte[] defn = DefinitionEncoder.encode(definition, true, CollisionGroupRegistry.empty(), name -> 7).bytes();
        ByteBuffer in = ByteBuffer.wrap(defn).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(14, DefinitionEncoder.VERSION);
        assertEquals(DefinitionEncoder.VERSION, in.getShort(4));
        assertEquals(DefinitionEncoder.FLAG_MOVING_SURFACES, in.getShort(6) & DefinitionEncoder.FLAG_MOVING_SURFACES);
        int at = defn.length - MovingSurfaces.HEADER_BYTES - 2 * MovingSurfaces.SURFACE_BYTES;
        assertEquals(2, in.getShort(at));
        assertEquals(0, in.getShort(at + 2));
        int belt = -1;
        int ramp = -1;
        for (int rank = 0; rank < references.size(); rank++) {
            if (references.get(rank).path().equals("$.moving_surfaces[0].node")) {
                belt = rank;
            }
            if (references.get(rank).path().equals("$.moving_surfaces[1].node")) {
                ramp = rank;
            }
        }
        at += MovingSurfaces.HEADER_BYTES;
        assertEquals(belt, in.getInt(at), "référence du node");
        assertEquals(0f, in.getFloat(at + 4));
        assertEquals(0f, in.getFloat(at + 8));
        assertEquals(-2f, in.getFloat(at + 12));
        assertEquals(0.79f, in.getFloat(at + 16));
        assertEquals(0, in.getInt(at + 20));
        at += MovingSurfaces.SURFACE_BYTES;
        assertEquals(ramp, in.getInt(at));
        assertEquals(1.5f, in.getFloat(at + 4));
        assertEquals((float) (Math.PI / 2), in.getFloat(at + 16));
        // Sans surface, ni drapeau ni section.
        JsonObject sans = tapis();
        sans.remove("moving_surfaces");
        sans.remove("procedural");
        Definition nue = read(sans);
        byte[] seul = DefinitionEncoder.encode(nue, true, CollisionGroupRegistry.empty(), name -> 7).bytes();
        assertFalse((ByteBuffer.wrap(seul).order(ByteOrder.LITTLE_ENDIAN).getShort(6)
                & DefinitionEncoder.FLAG_MOVING_SURFACES) != 0);
        assertEquals(defn.length - MovingSurfaces.HEADER_BYTES - 2 * MovingSurfaces.SURFACE_BYTES
                - (references.size() - DefinitionChecker.assetReferences(nue.root()).size())
                        * DefinitionEncoder.REFERENCE_BYTES, seul.length);
    }

    @Test
    @DisplayName("T-1015 : ground_contact: false — lu, écrit au drapeau de la surface, et refusé sans chenilles (ADR-217 D5)")
    void sansSol() {
        // Sans chenilles, la machine ne serait tenue par rien : refusé, au chemin du champ.
        assertEquals("$.moving_surfaces[0].ground_contact",
                refus(root -> surface(root, 0).addProperty("ground_contact", false)));
        // Vrai est le défaut et ne dit rien de plus.
        assertDoesNotThrow(() -> read(withGround(true)));
        // Lu et écrit : le drapeau 1 au dernier mot de la surface, 0 pour l'autre.
        JsonObject root = tapis();
        surface(root, 0).addProperty("ground_contact", false);
        List<MovingSurfaces.Surface> surfaces = MovingSurfaces.of(root);
        assertTrue(surfaces.get(0).groundFree());
        assertFalse(surfaces.get(1).groundFree());
        ByteBuffer out = ByteBuffer.allocate(MovingSurfaces.size(root)).order(ByteOrder.LITTLE_ENDIAN);
        MovingSurfaces.write(root, java.util.Map.of("$.moving_surfaces[0].node", 3, "$.moving_surfaces[1].node", 4), out);
        int at = MovingSurfaces.HEADER_BYTES;
        assertEquals(MovingSurfaces.FLAG_GROUND_FREE, out.getInt(at + 20));
        assertEquals(0, out.getInt(at + MovingSurfaces.SURFACE_BYTES + 20));
    }

    private static JsonObject withGround(boolean ground) {
        JsonObject root = tapis();
        surface(root, 0).addProperty("ground_contact", ground);
        return root;
    }
}
