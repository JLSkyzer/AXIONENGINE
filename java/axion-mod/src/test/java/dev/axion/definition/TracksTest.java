package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-345, ADR-217 D1, D4 : {@code vehicle.tracks} au schéma 17, ses refus et sa section de {@code DEFN}. */
class TracksTest {

    private static final DefinitionRules RULES =
            new DefinitionRules(true, Set.of("mymod:axion/models/char.glb")::contains);

    /** Un engin sans roue, deux chenilles de trois galets, freins sur les barbotins. */
    private static JsonObject engin() {
        return JsonParser.parseString("""
                {
                  "schema": 17,
                  "asset": "mymod:models/char.glb",
                  "kind": "vehicle",
                  "physics": { "mass": 4000.0, "collides_with": ["world"] },
                  "powertrain": {
                    "engine": { "torque_curve": [[0, 600], [3000, 600], [9000, 200]], "idle_rpm": 800, "max_rpm": 9000 }
                  },
                  "brakes": { "max_torque_front": 6000, "max_torque_rear": 6000, "handbrake_torque": 6000 },
                  "vehicle": { "tracks": {
                    "steering": { "mode": "differential", "max_torque": 6000, "pivot": true, "pivot_speed": 1.0 },
                    "list": [
                      { "name": "gauche", "sprocket": { "node": "barbotin_g", "radius": 0.3 },
                        "idler": { "node": "tendeur_g", "radius": 0.3 },
                        "road_wheels": [ { "node": "galet_g1", "radius": 0.25 }, { "node": "galet_g2", "radius": 0.25,
                                           "suspension": { "stiffness": 40 } }, { "node": "galet_g3", "radius": 0.25 } ],
                        "inertia": 20, "samples_per_gap": 2 },
                      { "name": "droite", "sprocket": { "node": "barbotin_d", "radius": 0.3 },
                        "idler": { "node": "tendeur_d", "radius": 0.3 },
                        "road_wheels": [ { "node": "galet_d1", "radius": 0.25 }, { "node": "galet_d2", "radius": 0.25 } ],
                        "inertia": 20, "driven": false }
                    ] } }
                }
                """).getAsJsonObject();
    }

    private static Definition read(JsonObject root) throws DefinitionException {
        return DefinitionRegistry.read("mymod:axion/definitions/char.json",
                root.toString().getBytes(StandardCharsets.UTF_8), RULES);
    }

    private static String refus(Consumer<JsonObject> mutation) {
        JsonObject root = engin();
        mutation.accept(root);
        return assertThrows(DefinitionException.class, () -> read(root)).path();
    }

    private static JsonObject chenille(JsonObject root, int rank) {
        return root.getAsJsonObject("vehicle").getAsJsonObject("tracks").getAsJsonArray("list").get(rank)
                .getAsJsonObject();
    }

    @Test
    @DisplayName("ADR-217 D1 : un engin à chenilles se lit, sans roue, ses freins sur les barbotins")
    void seLit() throws DefinitionException {
        Definition definition = read(engin());
        assertEquals(java.util.List.of("gauche", "droite"), Tracks.names(definition.root()));
    }

    @Test
    @DisplayName("ADR-217 D1 : refus nommés — un galet, neuf chenilles, nom en double, inertie nulle, kind, schéma 16")
    void refus() {
        assertEquals("$.vehicle.tracks.list[1].road_wheels", refus(root ->
                chenille(root, 1).getAsJsonArray("road_wheels").remove(1)));
        assertEquals("$.vehicle.tracks.list[0].idler", refus(root -> chenille(root, 0).remove("idler")));
        assertEquals("$.vehicle.tracks.list[1].name", refus(root -> chenille(root, 1).addProperty("name", "gauche")));
        assertEquals("$.vehicle.tracks.list[0].inertia", refus(root -> chenille(root, 0).addProperty("inertia", 0)));
        assertEquals("$.vehicle.tracks.list[0].samples_per_gap",
                refus(root -> chenille(root, 0).addProperty("samples_per_gap", 5)));
        assertEquals("$.vehicle.tracks", refus(root -> {
            root.addProperty("kind", "machine");
            root.remove("powertrain");
            root.remove("brakes");
        }));
        assertEquals("$.vehicle.tracks", refus(root -> root.addProperty("schema", 16)));
        assertEquals("$.vehicle.tracks.list[0].band", refus(root -> chenille(root, 0).add("band", new JsonObject())),
                "la bande dessinée vient avec le rendu, pas avant");
    }

    @Test
    @DisplayName("ADR-217 D6, schéma 18 : la bande dessinée (band, return_rollers) et les canaux texture_u et texture_v")
    void laBandeDessinee() throws DefinitionException {
        JsonObject root = engin();
        root.addProperty("schema", 18);
        JsonObject bande = new JsonObject();
        bande.addProperty("node", "chenille_g");
        bande.addProperty("repeat", 0.657);
        bande.addProperty("axis", "v");
        bande.addProperty("reverse", true);
        chenille(root, 0).add("band", bande);
        com.google.gson.JsonArray rouleaux = new com.google.gson.JsonArray();
        JsonObject rouleau = new JsonObject();
        rouleau.addProperty("node", "rouleau_g1");
        rouleau.addProperty("radius", 0.11);
        rouleaux.add(rouleau);
        chenille(root, 0).add("return_rollers", rouleaux);
        read(root);

        // Un canal texture_v se déclare au schéma 18, sans axe, et pas avant.
        JsonObject piste = new JsonObject();
        piste.addProperty("node", "chenille_d");
        piste.addProperty("channel", "texture_v");
        piste.addProperty("source", "vehicle.speed");
        com.google.gson.JsonArray pistes = new com.google.gson.JsonArray();
        pistes.add(piste);
        root.add("procedural", pistes);
        read(root);
        piste.addProperty("axis", "x");
        assertEquals("$.procedural[0].axis", assertThrows(DefinitionException.class, () -> read(root)).path(),
                "texture_v ne prend aucun axe");
        piste.remove("axis");

        // Refus nommés : un tour de texture nul, un axe inconnu.
        assertEquals("$.vehicle.tracks.list[0].band.repeat", refus(r -> {
            r.addProperty("schema", 18);
            bande.addProperty("repeat", 0);
            chenille(r, 0).add("band", bande);
        }));
        bande.addProperty("repeat", 0.657);
        assertEquals("$.vehicle.tracks.list[0].band.axis", refus(r -> {
            r.addProperty("schema", 18);
            bande.addProperty("axis", "w");
            chenille(r, 0).add("band", bande);
        }));
        bande.addProperty("axis", "v");
        assertEquals("$.vehicle.tracks.list[0].return_rollers", refus(r -> {
            r.addProperty("schema", 17);
            chenille(r, 0).add("return_rollers", rouleaux);
        }), "au schéma 17, un rouleau de retour n'est lu de personne");
        assertEquals("$.procedural[0].channel", refus(r -> {
            r.addProperty("schema", 17);
            r.add("procedural", pistes);
        }), "texture_v est du schéma 18");
    }

    @Test
    @DisplayName("A305, schéma 18 : les maillons (band.link, pitch, distances) et la course du tendeur, et leurs refus")
    void lesMaillons() throws DefinitionException {
        JsonObject root = engin();
        root.addProperty("schema", 18);
        JsonObject bande = new JsonObject();
        bande.addProperty("node", "chenille_g");
        bande.addProperty("repeat", 0.657);
        bande.addProperty("link", "maillon_g");
        bande.addProperty("pitch", 0.2);
        bande.addProperty("link_distance", 24);
        bande.addProperty("scroll_distance", 64);
        chenille(root, 0).add("band", bande);
        chenille(root, 0).getAsJsonObject("idler").addProperty("travel", 0.12);
        read(root);

        assertEquals("$.vehicle.tracks.list[0].band.pitch", refus(r -> {
            r.addProperty("schema", 18);
            JsonObject b = bande.deepCopy();
            b.remove("pitch");
            chenille(r, 0).add("band", b);
        }), "un maillon sans pas");
        assertEquals("$.vehicle.tracks.list[0].band.link", refus(r -> {
            r.addProperty("schema", 18);
            JsonObject b = bande.deepCopy();
            b.remove("link");
            chenille(r, 0).add("band", b);
        }), "un pas sans maillon");
        assertEquals("$.vehicle.tracks.list[0].band.link", refus(r -> {
            r.addProperty("schema", 18);
            JsonObject b = bande.deepCopy();
            b.addProperty("link", "chenille_g");
            chenille(r, 0).add("band", b);
        }), "le maillon n'est pas la bande");
        assertEquals("$.vehicle.tracks.list[0].band.scroll_distance", refus(r -> {
            r.addProperty("schema", 18);
            JsonObject b = bande.deepCopy();
            b.addProperty("scroll_distance", 10);
            chenille(r, 0).add("band", b);
        }), "la bande qui défile prend la suite des maillons");
        assertEquals("$.vehicle.tracks.list[0].band.link_distance", refus(r -> {
            r.addProperty("schema", 18);
            JsonObject b = bande.deepCopy();
            b.remove("link");
            b.remove("pitch");
            b.remove("scroll_distance");
            chenille(r, 0).add("band", b);
        }), "une distance de maillon sans maillon");
        assertEquals("$.vehicle.tracks.list[0].idler.travel", refus(r -> {
            r.addProperty("schema", 18);
            JsonObject idler = chenille(r, 0).getAsJsonObject("idler");
            idler.addProperty("travel", -0.1);
        }), "une course négative");
    }

    @Test
    @DisplayName("ADR-217 : DEFN 10, drapeau TRACKS, la section après le véhicule, à la disposition du natif")
    void section() throws Exception {
        DefinitionEncoder.Encoded encoded = DefinitionEncoder.encode(read(engin()), true,
                CollisionGroupRegistry.empty(), name -> 7);
        ByteBuffer in = ByteBuffer.wrap(encoded.bytes()).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(14, DefinitionEncoder.VERSION);
        assertEquals(DefinitionEncoder.VERSION, in.getShort(4));
        assertEquals(DefinitionEncoder.FLAG_VEHICLE | DefinitionEncoder.FLAG_TRACKS, in.getShort(6));
        int taille = Tracks.HEADER_BYTES + 2 * Tracks.TRACK_BYTES + 5 * Tracks.ROAD_WHEEL_BYTES;
        int at = encoded.bytes().length - taille;
        assertEquals(2, in.getShort(at), "deux chenilles");
        assertEquals(0, in.get(at + 2), "differential");
        assertEquals(1, in.get(at + 3), "pivot");
        assertEquals(6000f, in.getFloat(at + 4));
        int premiere = at + Tracks.HEADER_BYTES;
        assertEquals(3, in.getShort(premiere + 20), "trois galets");
        assertEquals(2, in.get(premiere + 22), "deux échantillons entre deux galets");
        assertEquals(1, in.get(premiere + 23), "motrice");
        assertEquals(40f, in.getFloat(premiere + Tracks.TRACK_BYTES + Tracks.ROAD_WHEEL_BYTES + 16),
                "la raideur du deuxième galet");
        int seconde = premiere + Tracks.TRACK_BYTES + 3 * Tracks.ROAD_WHEEL_BYTES;
        assertEquals(0, in.get(seconde + 23), "la droite n'est pas motrice");

        String rust = Files.readString(Path.of(System.getProperty("axion.crates.dir"), "ax-model", "src", "dm",
                "tracks.rs"), StandardCharsets.UTF_8);
        for (String[] paire : new String[][] {{"HEADER_BYTES", "" + Tracks.HEADER_BYTES},
            {"TRACK_BYTES", "" + Tracks.TRACK_BYTES}, {"ROAD_WHEEL_BYTES", "" + Tracks.ROAD_WHEEL_BYTES}}) {
            Matcher taillee = Pattern.compile("pub const " + paire[0] + ": usize = (\\d+);").matcher(rust);
            assertTrue(taillee.find(), paire[0]);
            assertEquals(paire[1], taillee.group(1), paire[0]);
        }
        String definition = Files.readString(Path.of(System.getProperty("axion.crates.dir"), "ax-model", "src", "dm",
                "definition.rs"), StandardCharsets.UTF_8);
        assertTrue(definition.contains("pub const DEFN_VERSION: u16 = " + DefinitionEncoder.VERSION + ";"));
        assertTrue(definition.contains("pub const TRACKS: u16 = 1 << 2;"));
    }
}
