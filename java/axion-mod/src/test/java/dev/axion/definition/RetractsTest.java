package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.asset.Anatomy;
import dev.axion.net.Interpolation;
import dev.axion.physics.RetractSync;
import dev.axion.physics.SimCommandStream;
import dev.axion.physics.WheelReport;
import dev.axion.render.ProceduralTracks;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** CAP-100, ADR-228 : les roues escamotables d'une definition, leur commande, et ce qui part au natif. */
class RetractsTest {

    /** Le véhicule d'essai au schéma 18, ses roues avant escamotables : la gauche tourne, la droite glisse en charge. */
    private static JsonObject vehicule() {
        try {
            JsonObject root = JsonParser.parseString(Files.readString(Path.of(System.getProperty("axion.repo.dir"),
                    "content", "test", "axion", "definitions", "test", "vehicule.json"), StandardCharsets.UTF_8))
                    .getAsJsonObject();
            root.addProperty("schema", 18);
            root.add("variables", JsonParser.parseString("""
                    {"train": {"type": "float", "min": 0, "max": 1, "replicate": "all"},
                     "secret": {"type": "float", "replicate": "none"},
                     "siege": {"type": "float", "scope": "seat", "replicate": "all"}}"""));
            roue(root, 0).add("retract", JsonParser.parseString("""
                    {"node": "phares", "axis": [0, 0, 1], "angle": -1.5, "time": 4,
                     "command": {"source": "var.train"}}"""));
            roue(root, 1).add("retract", JsonParser.parseString("""
                    {"offset": [0, 0.25, 0], "time": 2, "under_load": "fold",
                     "command": {"source": "var.train", "scale": -1, "offset": 1}}"""));
            return root;
        } catch (IOException missing) {
            throw new java.io.UncheckedIOException(missing);
        }
    }

    private static JsonObject roue(JsonObject root, int rang) {
        return root.getAsJsonArray("wheels").get(rang).getAsJsonObject();
    }

    private static List<String> fautes(Consumer<JsonObject> mutation) {
        JsonObject root = vehicule();
        mutation.accept(root);
        return DefinitionChecker.check(root).stream().map(Object::toString).toList();
    }

    private static void refuse(String chemin, Consumer<JsonObject> mutation) {
        List<String> fautes = fautes(mutation);
        assertTrue(fautes.stream().anyMatch(faute -> faute.contains(chemin)), chemin + " attendu : " + fautes);
    }

    /** Trois nodes : la charnière tournée d'un quart de tour autour de Z, les deux roues droites. */
    private static Anatomy anatomie(int corpsDeLaCharniere) {
        float s = (float) Math.sqrt(0.5);
        return Anatomy.of(new int[] {-1, -1, -1}, new int[] {corpsDeLaCharniere, 0, 0}, new float[] {
            0f, 0.5f, -1f, 0f, 0f, s, s,
            -0.7f, 0.3f, -0.9f, 0f, 0f, 0f, 1f,
            0.7f, 0.3f, -0.9f, 0f, 0f, 0f, 1f}, new int[][] {{}, {}});
    }

    private static int[] resolus(JsonObject root) {
        List<DefinitionChecker.AssetReference> references = DefinitionChecker.assetReferences(root);
        int[] nodes = new int[references.size()];
        for (int i = 0; i < nodes.length; i++) {
            nodes[i] = switch (references.get(i).path()) {
                case "$.wheels[0].retract.node" -> 0;
                case "$.wheels[0].node" -> 1;
                case "$.wheels[1].node" -> 2;
                default -> -1;
            };
        }
        return nodes;
    }

    @Test
    @DisplayName("CAP-100 : l'escamotage se lit au schéma 18, dans le repère du corps qui porte la roue")
    void seLit() {
        JsonObject root = vehicule();
        assertEquals(List.of(), fautes(sans -> { }));
        List<String> ecartees = new ArrayList<>();
        List<Retracts.Retract> lus = Retracts.of(root, resolus(root), anatomie(0), (at, message) -> ecartees.add(at));
        assertEquals(List.of(), ecartees);
        assertEquals(2, lus.size(), "les roues arrière n'en déclarent pas");
        Retracts.Retract tourne = lus.get(0);
        assertEquals(0, tourne.wheel());
        assertArrayEquals(new float[] {0f, 0.5f, -1f}, tourne.pivot(), "la charnière est son node");
        assertArrayEquals(new float[] {0f, 0f, 1f}, tourne.axis(), 1.0e-6f, "l'axe Z ne bouge pas en tournant autour de Z");
        assertEquals(-1.5f, tourne.angle());
        assertEquals(4f, tourne.time());
        assertFalse(tourne.underLoad(), "hold par défaut");
        Retracts.Retract glisse = lus.get(1);
        assertEquals(1, glisse.wheel());
        assertArrayEquals(new float[] {0.7f, 0.3f, -0.9f}, glisse.pivot(), "sans charnière, le node de la roue");
        assertArrayEquals(new float[] {1f, 0f, 0f}, glisse.axis());
        assertArrayEquals(new float[] {0f, 0.25f, 0f}, glisse.offset());
        assertTrue(glisse.underLoad());
        // Le glissement et l'axe suivent la rotation de la charnière : +Y du node devient −X du corps.
        roue(root, 0).getAsJsonObject("retract").add("offset", JsonParser.parseString("[0, 2, 0]"));
        assertArrayEquals(new float[] {-2f, 0f, 0f},
                Retracts.of(root, resolus(root), anatomie(0), (at, message) -> { }).get(0).offset(), 1.0e-5f);
    }

    @Test
    @DisplayName("CAP-100 : une charnière portée par un autre corps que la roue écarte la roue, et se dit")
    void autreCorps() {
        JsonObject root = vehicule();
        List<String> ecartees = new ArrayList<>();
        List<Retracts.Retract> lus = Retracts.of(root, resolus(root), anatomie(1), (at, message) -> ecartees.add(at));
        assertEquals(List.of("$.wheels[0].retract.node"), ecartees);
        assertEquals(1, lus.size());
        assertEquals(1, lus.get(0).wheel());
    }

    @Test
    @DisplayName("CAP-100 : chaque faute d'un escamotage est refusée à son chemin")
    void refus() {
        refuse("$.wheels[0].retract", root -> root.addProperty("schema", 17));
        refuse("$.wheels[0].retract", root -> roue(root, 0).getAsJsonObject("retract").addProperty("angle", 0));
        refuse("$.wheels[0].retract.node", root -> roue(root, 0).getAsJsonObject("retract").remove("node"));
        refuse("$.wheels[0].retract.axis", root -> roue(root, 0).getAsJsonObject("retract")
                .add("axis", JsonParser.parseString("[0, 0, 0.0001]")));
        refuse("$.wheels[0].retract.angle", root -> roue(root, 0).getAsJsonObject("retract").addProperty("angle", 3.2));
        refuse("$.wheels[0].retract", root -> roue(root, 0).getAsJsonObject("retract").remove("time"));
        refuse("$.wheels[0].retract.time",
                root -> roue(root, 0).getAsJsonObject("retract").addProperty("time", 0.04));
        refuse("$.wheels[1].retract.offset", root -> roue(root, 1).getAsJsonObject("retract")
                .add("offset", JsonParser.parseString("[0, 1025, 0]")));
        refuse("$.wheels[1].retract.under_load",
                root -> roue(root, 1).getAsJsonObject("retract").addProperty("under_load", "plie"));
        refuse("$.wheels[0].retract.command", root -> roue(root, 0).getAsJsonObject("retract").remove("command"));
        refuse("$.wheels[0].retract.command.source", root -> commande(root).addProperty("source", "var.secret"));
        refuse("$.wheels[0].retract.command.source", root -> commande(root).addProperty("source", "var.siege"));
        assertEquals(List.of(), fautes(root -> commande(root).addProperty("source", "var.siege.conducteur")));
        assertEquals(List.of(), fautes(root -> roue(root, 1).getAsJsonObject("retract")
                .add("offset", JsonParser.parseString("[0, -1024, 0]"))));
    }

    private static JsonObject commande(JsonObject root) {
        return roue(root, 0).getAsJsonObject("retract").getAsJsonObject("command");
    }

    @Test
    @DisplayName("CAP-100 : la commande d'une roue est bornée à [0 ; 1], et une source illisible garde la précédente")
    void commandes() {
        List<JointMotors.Link> liens = Retracts.commands(vehicule());
        assertEquals(4, liens.size(), "une par roue");
        assertNull(liens.get(2));
        assertArrayEquals(new float[] {0.25f, 0.75f, 0f, 0f},
                Retracts.commands(liens, null, () -> nom -> 0.25, nom -> { }));
        assertArrayEquals(new float[] {1f, 0f, 0f, 0f}, Retracts.commands(liens, null, () -> nom -> 9, nom -> { }));
        assertArrayEquals(new float[] {0f, 1f, 0f, 0f}, Retracts.commands(liens, null, () -> nom -> -9, nom -> { }));
        List<String> tues = new ArrayList<>();
        assertArrayEquals(new float[] {0.5f, 0.125f, 0f, 0f}, Retracts.commands(liens,
                new float[] {0.5f, 0.125f, 0f, 0f}, () -> nom -> Double.NaN, tues::add));
        assertEquals(List.of("var.train", "var.train"), tues);
        assertArrayEquals(new float[4], Retracts.commands(liens, null, () -> nom -> {
            throw new IllegalStateException(nom);
        }, nom -> { }));
        JsonObject sans = vehicule();
        roue(sans, 0).remove("retract");
        roue(sans, 1).remove("retract");
        assertEquals(List.of(), Retracts.commands(sans), "sans roue escamotable, rien à lire");
    }

    private static int constante(String source, String type, String nom) {
        var trouve = java.util.regex.Pattern.compile("impl " + type + " \\{[^}]*?pub const " + nom + ": usize = (\\d+);")
                .matcher(source);
        assertTrue(trouve.find(), type + "::" + nom);
        return Integer.parseInt(trouve.group(1));
    }

    private static String rust(String... chemin) throws IOException {
        return Files.readString(Path.of(System.getProperty("axion.crates.dir"), chemin), StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("CAP-100 : SET_WHEEL_RETRACTS et SET_RETRACTIONS, à la disposition du natif")
    void octets() throws IOException {
        Retracts.Retract jambe = new Retracts.Retract(3, new float[] {1f, 2f, 3f}, new float[] {4f, 5f, 6f}, 0.5f,
                new float[] {7f, 8f, 9f}, 2.5f, true);
        ByteBuffer b = ByteBuffer.wrap(new SimCommandStream().setWheelRetracts(7, 1, List.of(jambe)).toBytes())
                .order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(SimCommandStream.OP_SET_WHEEL_RETRACTS, b.getInt(8));
        assertEquals(12 + 48, b.getInt(12));
        assertEquals(7, b.getInt(16));
        assertEquals(1, b.getInt(20));
        assertEquals(1, b.getShort(24));
        assertEquals(3, b.getShort(28));
        assertEquals(1, b.getShort(30), "under_load");
        float[] attendu = {1f, 2f, 3f, 4f, 5f, 6f, 0.5f, 7f, 8f, 9f, 2.5f};
        for (int i = 0; i < attendu.length; i++) {
            assertEquals(attendu[i], b.getFloat(32 + 4 * i), "champ " + i);
        }
        ByteBuffer c = ByteBuffer.wrap(new SimCommandStream()
                .setRetractions(7, 1, new float[] {1f, 0.25f}, new float[] {0.5f, 0f}).toBytes()).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(SimCommandStream.OP_SET_RETRACTIONS, c.getInt(8));
        assertEquals(12 + 2 * 8, c.getInt(12));
        assertEquals(2, c.getShort(24));
        assertEquals(1f, c.getFloat(28), "la commande d'abord");
        assertEquals(0.5f, c.getFloat(32), "puis la position");
        assertEquals(0.25f, c.getFloat(36));
        ByteBuffer d = ByteBuffer.wrap(new SimCommandStream().setRetractions(7, 1, new float[] {1f}, null).toBytes())
                .order(ByteOrder.LITTLE_ENDIAN);
        assertTrue(Float.isNaN(d.getFloat(32)), "sans position à rendre, NaN : le natif garde la sienne");
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().setRetractions(7, 1, new float[33], null));
        assertThrows(IllegalArgumentException.class,
                () -> new SimCommandStream().setRetractions(7, 1, new float[2], new float[1]));

        String commandes = rust("ax-model", "src", "dm", "commands.rs");
        assertTrue(commandes.contains("pub const SET_WHEEL_RETRACTS: u32 = " + SimCommandStream.OP_SET_WHEEL_RETRACTS + ";"));
        assertTrue(commandes.contains("pub const SET_RETRACTIONS: u32 = " + SimCommandStream.OP_SET_RETRACTIONS + ";"));
        assertEquals(SimCommandStream.SET_WHEEL_RETRACTS_BYTES, constante(commandes, "SetWheelRetracts", "BYTES"));
        assertEquals(SimCommandStream.WHEEL_RETRACT_BYTES, constante(commandes, "WheelRetractEntry", "BYTES"));
        assertEquals(SimCommandStream.SET_RETRACTIONS_BYTES, constante(commandes, "SetRetractions", "BYTES"));
        assertEquals(SimCommandStream.RETRACTION_ENTRY_BYTES, constante(commandes, "SetRetractions", "ENTRY_BYTES"));
        String loi = rust("ax-vehicle", "src", "retract.rs");
        assertTrue(loi.contains("MIN_TIME: f32 = 0.05;") && Retracts.MIN_TIME == 0.05);
        assertTrue(loi.contains("MAX_TIME: f32 = 600.0;") && Retracts.MAX_TIME == 600.0);
        assertTrue(loi.contains("MAX_LENGTH: f32 = 1024.0;") && Retracts.MAX_LENGTH == 1024.0);
        assertTrue(loi.contains("MIN_AXIS: f32 = 1.0e-3;") && Retracts.MIN_AXIS == 1.0e-3);
    }

    @Test
    @DisplayName("CAP-100 : ce qui ne change pas ne repart pas ; un corps neuf reçoit sa géométrie et ses positions")
    void envois() {
        JsonObject root = vehicule();
        List<Retracts.Retract> lus = Retracts.of(root, resolus(root), anatomie(0), (at, message) -> { });
        RetractSync sync = new RetractSync();
        SimCommandStream out = new SimCommandStream();
        assertFalse(sync.geometry(out, 3, 1, List.of()), "aucune roue escamotable : rien ne part");
        assertFalse(sync.commands(out, 3, 1, new float[0], null));
        assertTrue(sync.geometry(out, 3, 1, lus));
        assertFalse(sync.geometry(out, 3, 1, lus));
        assertFalse(sync.commands(out, 3, 1, new float[4], null), "un corps neuf naît roues sorties");
        assertNull(sync.last(3));
        float[] range = {1f, 0f, 0f, 0f};
        assertTrue(sync.commands(out, 3, 1, range, null));
        assertFalse(sync.commands(out, 3, 1, range, null));
        assertArrayEquals(range, sync.last(3));
        assertTrue(sync.commands(out, 3, 1, range, new float[] {1f, 0f, 0f, 0f}), "une position à rendre part toujours");
        assertTrue(sync.commands(out, 3, 1, new float[4], null));
        sync.invalidate();
        assertTrue(sync.commands(out, 3, 1, new float[4], null), "après une restauration, une fois, même à zéro");
        assertFalse(sync.commands(out, 3, 1, new float[4], null));
        assertFalse(sync.geometry(out, 3, 1, lus), "l'état restauré ne touche pas à la géométrie");
        sync.forget(3);
        assertTrue(sync.geometry(out, 3, 1, lus), "un corps refait la reçoit");
        assertNull(sync.last(3));
        assertTrue(sync.geometry(out, 3, 1, List.of()), "une definition rechargée sans train le retire");
        sync.clear();
        assertFalse(sync.commands(out, 3, 1, new float[4], null));
    }

    @Test
    @DisplayName("CAP-100 : wheel.<n>.retraction se lit au schéma 18 et s'offre aux définitions qui ont une roue escamotable")
    void source() {
        JsonObject root = vehicule();
        JsonObject piste = JsonParser.parseString("""
                {"node": "phares", "channel": "rotation", "axis": "x",
                 "source": "wheel.roue_avant_gauche.retraction", "scale": 2}""").getAsJsonObject();
        root.getAsJsonArray("procedural").add(piste);
        assertEquals(List.of(), DefinitionChecker.check(root).stream().map(Object::toString).toList());
        assertTrue(ProceduralTracks.available(root).contains("wheel.roue_avant_gauche.retraction"));
        JsonObject vieux = vehicule();
        roue(vieux, 0).remove("retract");
        roue(vieux, 1).remove("retract");
        assertFalse(ProceduralTracks.available(vieux).contains("wheel.roue_avant_gauche.retraction"));
        vieux.addProperty("schema", 17);
        vieux.getAsJsonArray("procedural").add(piste);
        assertFalse(DefinitionChecker.check(vieux).isEmpty(), "au schéma 17, la source est inconnue");

        var lecteur = new dev.axion.render.SourceReader(root);
        var trame = ProceduralTracks.Frame.ofWheels(
                List.of(new Interpolation.WheelPose(0f, 0f, 0f, false, 0f, 0.625f)), new double[1]);
        assertNotNull(trame);
        assertEquals(0.625, lecteur.at(() -> trame).applyAsDouble("wheel.roue_avant_gauche.retraction"), 1e-9);
    }

    @Test
    @DisplayName("CAP-100 : le pas de la position est celui du natif, ses bouts exacts et eux seuls")
    void pas() throws IOException {
        assertEquals(0, WheelReport.retractionSteps(0f));
        assertEquals(0, WheelReport.retractionSteps(Float.NaN));
        assertEquals(1, WheelReport.retractionSteps(1.0e-7f));
        assertEquals(32768, WheelReport.retractionSteps(0.5f));
        assertEquals(65534, WheelReport.retractionSteps(0.9999999f));
        assertEquals(65535, WheelReport.retractionSteps(1f));
        assertTrue(rust("ax-model", "src", "dm", "vehicle.rs").contains("quantize_retraction(0.5), 32768)"));
    }
}
