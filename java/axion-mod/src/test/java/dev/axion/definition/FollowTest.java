package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** CAP-124, R-932, ADR-242 : ce que la tôle emporte, et les joints qu'une animation mène, jugés et écrits au {@code DEFN} 16. */
class FollowTest {

    private static final DefinitionRules RULES =
            new DefinitionRules(true, Set.of("mymod:axion/models/pelle.glb")::contains);

    /** Une pelle au schéma 21 : une tôle déformable, des sockets, une roue, un joint qu'une animation mène. */
    private static JsonObject pelle(int schema) {
        return JsonParser.parseString("""
                {
                  "schema": %d,
                  "asset": "mymod:models/pelle.glb",
                  "kind": "articulated",
                  "physics": { "mass": 3000.0, "collides_with": ["world"] },
                  "bodies": [ { "name": "base", "root_node": "base", "mass": 2000.0 } ],
                  "parts": [ { "name": "capot", "root_node": "capot", "material": "axion:steel", "mass": 60.0,
                               "deform_regions": ["capot"] },
                             { "name": "bras", "root_node": "bras", "material": "axion:steel", "mass": 200.0 } ],
                  "joints": [ { "name": "fleche", "type": "revolute", "a": "base", "b_node": "bras", "axis": [0, 0, 1],
                                "limits": [-0.5, 1.2],
                                "motor": { "target": 0.0, "stiffness": 50000.0, "damping": 5000.0,
                                           "max_force": 20000.0, "max_speed": 0.5 } } ],
                  "sockets": [ { "name": "attelage", "accepts": ["rigid"] },
                              { "name": "crochet", "node": "crochet", "accepts": ["rigid"] } ],
                  "animations": { "lever": { "clip": "lever", "drives_joint": "fleche" } }
                }
                """.formatted(schema)).getAsJsonObject();
    }

    private static Definition read(JsonObject root) throws DefinitionException {
        return DefinitionRegistry.read("mymod:axion/definitions/pelle.json",
                root.toString().getBytes(StandardCharsets.UTF_8), RULES);
    }

    private static DefinitionEncoder.Encoded encode(JsonObject root) throws DefinitionException {
        return DefinitionEncoder.encode(read(root), true, CollisionGroupRegistry.empty(), name -> 7);
    }

    private static String refus(Consumer<JsonObject> mutation) {
        JsonObject root = pelle(21);
        mutation.accept(root);
        return assertThrows(DefinitionException.class, () -> read(root)).path();
    }

    private static JsonObject follow(JsonObject root) {
        JsonObject deformation = new JsonObject();
        JsonObject follow = new JsonObject();
        deformation.add("follow", follow);
        root.add("deformation", deformation);
        return follow;
    }

    @Test
    @DisplayName("T-1494 : le schéma 21 lit deformation.follow ; le 19 refuse la clé, qu'il ne connaît pas")
    void schemaVingtEtUn() throws DefinitionException {
        JsonObject root = pelle(21);
        JsonObject follow = follow(root);
        follow.add("nodes", JsonParser.parseString("[\"poignee\"]"));
        follow.add("drag", JsonParser.parseString("{\"gain\": 0.5, \"max\": 0.8}"));
        assertEquals(List.of(), DefinitionChecker.check(root).stream().map(Object::toString).toList());
        read(root);

        JsonObject old = pelle(19);
        old.remove("animations");
        follow(old);
        assertEquals("$.deformation.follow", assertThrows(DefinitionException.class, () -> read(old)).path());
    }

    @Test
    @DisplayName("T-1494 : le DEFN 16 porte FOLLOW : les sockets, le node ajouté, dans l'ordre des références, et les drapeaux")
    void sectionSuivi() throws DefinitionException {
        JsonObject root = pelle(21);
        JsonObject follow = follow(root);
        follow.add("nodes", JsonParser.parseString("[\"poignee\"]"));
        follow.add("drag", JsonParser.parseString("{\"gain\": 0.5, \"max\": 0.8}"));
        follow.addProperty("surfaces", false);
        DefinitionEncoder.Encoded encoded = encode(root);
        ByteBuffer in = ByteBuffer.wrap(encoded.bytes()).order(ByteOrder.LITTLE_ENDIAN);
        int flags = in.getShort(6);
        assertEquals(DefinitionEncoder.FLAG_FOLLOW | DefinitionEncoder.FLAG_JOINT_DRIVES, flags & 0x60);

        List<String> paths = encoded.references().stream().map(DefinitionChecker.AssetReference::path).toList();
        List<Integer> nodes = Follow.nodes(encoded.references());
        // L'ordre est celui de la liste des références (le nom d'un socket sans node s'y range après ceux qui nomment un node) :
        // il est le même à chaque lecture, et le natif n'en demande pas d'autre.
        assertEquals(List.of("$.sockets[1].node", "$.deformation.follow.nodes[0]", "$.sockets[0].name"),
                nodes.stream().map(paths::get).toList());
        assertEquals(nodes.stream().sorted().toList(), nodes, "les rangs des références vont croissants");

        // La section est à la fin : FOLLOW (16 o + 4 par node), puis JOINT_DRIVES (4 o + 4 par joint).
        int end = encoded.bytes().length;
        int drives = end - Follow.drivesSize(1);
        int start = drives - Follow.size(nodes.size());
        assertEquals(nodes.size(), in.getShort(start), "nodes");
        assertEquals(Follow.FLAG_WHEELS | Follow.FLAG_THRUSTERS | Follow.FLAG_DRAG, in.getShort(start + 2),
                "roues, propulseurs, traînée ; pas de surfaces");
        assertEquals(0.5f, in.getFloat(start + 4), "gain");
        assertEquals(0.8f, in.getFloat(start + 8), "plafond");
        assertEquals(0, in.getInt(start + 12), "réservé");
        for (int i = 0; i < nodes.size(); i++) {
            assertEquals(nodes.get(i), in.getInt(start + Follow.HEADER_BYTES + 4 * i));
        }
        assertEquals(1, in.getShort(drives), "joints menés");
        assertEquals(0, in.getShort(drives + 4), "le joint de rang 0");
    }

    @Test
    @DisplayName("T-1494 : sans suivi demandé — schéma 19, opt-out, aucune part déformable —, aucune section FOLLOW")
    void sansSection() throws DefinitionException {
        JsonObject old = pelle(19);
        old.remove("animations");
        ByteBuffer in = ByteBuffer.wrap(encode(old).bytes()).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(0, in.getShort(6) & (DefinitionEncoder.FLAG_FOLLOW | DefinitionEncoder.FLAG_JOINT_DRIVES));

        JsonObject off = pelle(21);
        follow(off).addProperty("enabled", false);
        assertEquals(0, ByteBuffer.wrap(encode(off).bytes()).order(ByteOrder.LITTLE_ENDIAN).getShort(6)
                & DefinitionEncoder.FLAG_FOLLOW, "deformation.follow.enabled: false");

        JsonObject inert = pelle(21);
        inert.getAsJsonArray("parts").get(0).getAsJsonObject().remove("deform_regions");
        assertEquals(0, ByteBuffer.wrap(encode(inert).bytes()).order(ByteOrder.LITTLE_ENDIAN).getShort(6)
                & DefinitionEncoder.FLAG_FOLLOW, "rien ne bouge sans région");
        assertFalse(Follow.requested(inert));
        assertTrue(Follow.requested(pelle(21)));
    }

    @Test
    @DisplayName("T-1494 : avant le schéma 21, drives_joint se lit sans s'exécuter : aucune section JOINT_DRIVES")
    void joinsMenesAvantLeSchemaVingtEtUn() throws DefinitionException {
        JsonObject old = pelle(19);
        assertEquals(0, ByteBuffer.wrap(encode(old).bytes()).order(ByteOrder.LITTLE_ENDIAN).getShort(6)
                & DefinitionEncoder.FLAG_JOINT_DRIVES);
        assertEquals(List.of(), Follow.drives(old));
        assertEquals(List.of(0), Follow.drives(pelle(21)));
    }

    @Test
    @DisplayName("T-1494 : un joint mené sans servo en position, ou ni revolute ni prismatique, est refusé avec son chemin")
    void jointMeneRefuse() {
        // Un moteur en vitesse, sans cible : le joint n'a pas de servo en position.
        assertEquals("$.animations.lever.drives_joint", refus(root -> {
            JsonObject motor = root.getAsJsonArray("joints").get(0).getAsJsonObject().getAsJsonObject("motor");
            motor.remove("target");
            motor.addProperty("speed", 0.3);
        }));
        assertEquals("$.animations.lever.drives_joint", refus(root -> root.getAsJsonArray("joints").get(0)
                .getAsJsonObject().remove("motor")));
    }

    @Test
    @DisplayName("T-1494 : un plafond de traînée sans gain, un node nommé deux fois, sont refusés")
    void suiviRefuse() {
        assertEquals("$.deformation.follow.drag.max", refus(root -> follow(root)
                .add("drag", JsonParser.parseString("{\"max\": 0.5}"))));
        assertEquals("$.deformation.follow.nodes[1]", refus(root -> follow(root)
                .add("nodes", JsonParser.parseString("[\"a\", \"a\"]"))));
        assertEquals("$.deformation.follow.drag.gain", refus(root -> follow(root)
                .add("drag", JsonParser.parseString("{\"gain\": 9.0}"))));
    }

    @Test
    @DisplayName("T-1497 : une definition sans la section n'a ni node suivi, ni traînée, ni drapeau — et le répète sans lever")
    void definitionSansLaSection() throws DefinitionException {
        JsonObject root = pelle(21);
        root.remove("animations");
        assertEquals(0, Follow.flags(root) & Follow.FLAG_DRAG, "pas de gain, pas de traînée");
        assertEquals(0f, Follow.dragGain(root));
        assertEquals(0f, Follow.dragMax(root));
        assertEquals(List.of(), Follow.drives(root));
        assertEquals(Follow.FLAG_WHEELS | Follow.FLAG_THRUSTERS | Follow.FLAG_SURFACES, Follow.flags(root),
                "sans section, roues, propulseurs et surfaces suivent par défaut");
        assertEquals(new int[0].length, Follow.partNodes(new JsonObject(), new int[0]).length);
        read(root);
    }

    @Test
    @DisplayName("T-1494 : partNodes rend le node de chaque part du DEFN, au rang des parts qui ont un root_node")
    void noeudsDesParts() throws DefinitionException {
        JsonObject root = pelle(21);
        root.getAsJsonArray("parts").get(0).getAsJsonObject().remove("root_node");
        DefinitionEncoder.Encoded encoded = encode(root);
        int[] referenceNodes = new int[encoded.references().size()];
        for (int i = 0; i < referenceNodes.length; i++) {
            referenceNodes[i] = 100 + i;
        }
        int[] nodes = Follow.partNodes(root, referenceNodes);
        assertEquals(1, nodes.length, "la part sans root_node n'est pas au DEFN");
        List<String> paths = encoded.references().stream().map(DefinitionChecker.AssetReference::path).toList();
        assertEquals(100 + paths.indexOf("$.parts[1].root_node"), nodes[0]);
    }
}
