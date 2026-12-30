package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.asset.AssetSource;
import dev.axion.net.AssemblyState;
import dev.axion.net.Interpolation;
import dev.axion.render.ProceduralTracks;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-630..T-637 — les definitions de démonstration de R-1790, option A d'ADR-134 (la sixième : ADR-201, A67), et les
 * deux marcheurs d'ADR-219.
 *
 * <p>Chacune est embarquée sous {@code axion/definitions/example/}, ne se charge que
 * si {@code content.examples} est vrai, passe le validateur du schéma 1 (C-27, le même qui juge
 * toute definition) sans aucune faute, et désigne un modèle embarqué.
 *
 * <p>Que ce modèle compile par la chaîne d'assets du jeu est l'autre moitié de chaque test, côté
 * natif : {@code crates/ax-cli/tests/example_models.rs}. JUnit ne peut pas la porter : la tâche
 * {@code test} ne dépend pas de la construction des natifs, et un test qui exigerait la
 * bibliothèque se déclarerait non applicable en CI sans rien prouver. Que les six soient bien
 * dans l'artefact, et seules, {@code validateJar} le vérifie sur le JAR produit.
 */
class ExampleDefinitionsTest {

    /** En-tête d'un GLB : « glTF » en ASCII (glTF 2.0, §4.4.2). */
    private static final byte[] GLB_MAGIC = "glTF".getBytes(StandardCharsets.US_ASCII);

    /** Une ressource du mod, telle que {@code processResources} la range dans le JAR. */
    private static byte[] embarquee(String chemin) throws IOException {
        try (InputStream in = ExampleDefinitionsTest.class.getClassLoader().getResourceAsStream(chemin)) {
            assertNotNull(in, "ressource absente des ressources du mod : " + chemin);
            return in.readAllBytes();
        }
    }

    /**
     * {@code axion:axion/<chemin>} désigne-t-il une ressource du dossier qu'AXION enregistre, {@code axion/} à la
     * racine de son JAR (ADR-162 D3) ?
     */
    private static final Predicate<String> MODELE_EMBARQUE = resolu -> {
        int colon = resolu.indexOf(':');
        return resolu.startsWith("axion:") && ExampleDefinitionsTest.class.getClassLoader()
                .getResource(resolu.substring(colon + 1)) != null;
    };

    /** La seule definition d'un exemple, lue comme le jeu la lit. */
    private record Source(String location, byte[] contenu) implements AssetSource {
        @Override
        public List<String> list() {
            return List.of(location);
        }

        @Override
        public byte[] read(String path) {
            return contenu;
        }
    }

    private static void verifie(String nom, AssemblyKind genre)
            throws IOException, DefinitionException {
        byte[] json = embarquee("axion/definitions/example/" + nom + ".json");
        byte[] modele = embarquee("axion/models/example/" + nom + ".glb");
        assertArrayEquals(GLB_MAGIC, Arrays.copyOf(modele, 4), nom + ".glb n'est pas un GLB");

        Source source = new Source(DefinitionRegistry.EXAMPLES + nom + ".json", json);

        // Défaut de la release (R-1790) : ignorée, et sans refus — l'avoir désactivée n'est pas
        // une faute de l'auteur.
        DefinitionRegistry sans =
                DefinitionRegistry.load(source, new DefinitionRules(true, MODELE_EMBARQUE, false));
        assertEquals(0, sans.size(), "content.examples faux : l'exemple ne se charge pas");
        assertTrue(sans.refusals().isEmpty(), sans.refusals().toString());

        // Le validateur du schéma 1, sans aucune faute : la liste entière, pas seulement la
        // première, pour qu'un échec les nomme toutes.
        List<DefinitionChecker.Issue> fautes =
                DefinitionChecker.check(StrictJson.parse(json).getAsJsonObject());
        assertTrue(fautes.isEmpty(), nom + " : " + fautes);

        DefinitionRegistry avec =
                DefinitionRegistry.load(source, new DefinitionRules(true, MODELE_EMBARQUE, true));
        assertTrue(avec.refusals().isEmpty(), avec.refusals().toString());
        assertEquals(List.of("axion:example/" + nom), avec.ids());
        Definition definition = avec.get("axion:example/" + nom).orElseThrow();
        assertEquals(genre, definition.kind());
        assertEquals("axion:axion/models/example/" + nom + ".glb", definition.asset());

        // Les noms que la definition désigne dans l'asset y existent. Leur résolution contre
        // l'asset compilé vient avec l'étape 4 de C-27 (M3/M4, ADR-137) : un exemple qui la ferait
        // échouer ce jour-là se voit dès aujourd'hui.
        List<String> manquants = new ArrayList<>();
        designations("$", null, JsonParser.parseString(new String(json, StandardCharsets.UTF_8)),
                noms(modele), manquants);
        assertTrue(manquants.isEmpty(), nom + " désigne ce que son modèle n'a pas : " + manquants);
    }

    /** Les vingt-sept definitions de démonstration (R-1790). */
    private static final List<String> EXEMPLES = List.of("balloon", "barrier", "biped", "buggy", "canoe", "coaster_module",
            "control_post", "conveyor", "crate", "crawler_dumper", "crawler_excavator", "excavator", "ferris_wheel", "flag",
            "gearbox", "helicopter", "jet_sled", "loading_dock", "mine_cart", "moto", "plane", "quadruped", "rail_car", "rail_locomotive", "raft",
            "submarine", "winch_rope");

    @Test
    @DisplayName("ADR-160 D7, Présentation : chaque libellé d'un exemple est une clé, traduite en français et en anglais")
    void libellesTraduits() throws IOException {
        Set<String> francais = cles("assets/axion/lang/fr_fr.json");
        Set<String> anglais = cles("assets/axion/lang/en_us.json");
        List<String> manquants = new ArrayList<>();
        for (String nom : EXEMPLES) {
            byte[] json = embarquee("axion/definitions/example/" + nom + ".json");
            for (String libelle : libelles(JsonParser.parseString(new String(json, StandardCharsets.UTF_8)))) {
                if (!francais.contains(libelle) || !anglais.contains(libelle)) {
                    manquants.add(nom + " : " + libelle);
                }
            }
        }
        assertEquals(List.of(), manquants);
    }

    private static Set<String> cles(String langue) throws IOException {
        return JsonParser.parseString(new String(embarquee(langue), StandardCharsets.UTF_8)).getAsJsonObject().keySet();
    }

    /** {@return la valeur de chaque champ {@code label} du document, à toute profondeur} */
    private static List<String> libelles(JsonElement element) {
        List<String> trouves = new ArrayList<>();
        if (element.isJsonObject()) {
            for (Map.Entry<String, JsonElement> membre : element.getAsJsonObject().entrySet()) {
                if ("label".equals(membre.getKey()) && membre.getValue().isJsonPrimitive()) {
                    trouves.add(membre.getValue().getAsString());
                } else {
                    trouves.addAll(libelles(membre.getValue()));
                }
            }
        } else if (element.isJsonArray()) {
            element.getAsJsonArray().forEach(enfant -> trouves.addAll(libelles(enfant)));
        }
        return trouves;
    }

    @Test
    @DisplayName("ADR-163 D3 : les phares du buggy suivent world.time — allumés la nuit, éteints le jour")
    void pharesDuBuggyALaNuit() throws IOException, DefinitionException {
        byte[] json = embarquee("axion/definitions/example/buggy.json");
        List<String> nodes = List.copyOf(noms(embarquee("axion/models/example/buggy.glb")).nodes());
        List<String> journal = new ArrayList<>();
        ProceduralTracks pistes = ProceduralTracks.of(StrictJson.parse(json).getAsJsonObject(), nodes, journal::add);
        assertTrue(journal.isEmpty(), journal.toString());
        assertEquals(1f, phares(pistes, nodes, 18000L), 1e-6f, "minuit");
        assertEquals(1f, phares(pistes, nodes, 14000L), 1e-6f, "20 h");
        assertEquals(0f, phares(pistes, nodes, 6000L), 1e-6f, "midi");
        assertEquals(0f, phares(pistes, nodes, 3000L), 1e-6f, "9 h");
    }

    /** {@return l'émission des phares du buggy à ce temps du jour de Minecraft, sans lissage} */
    private static float phares(ProceduralTracks pistes, List<String> nodes, long tempsDuJour) {
        ProceduralTracks.Pose pose = pistes.evaluate(new ProceduralTracks.Frame(List.of(), new double[0],
                Interpolation.VehiclePose.NONE, AssemblyState.VariableValues.NONE, new boolean[0], 0.0,
                ProceduralTracks.worldTime(tempsDuJour), 15f, 0f));
        int phares = nodes.indexOf("phares");
        for (int slot = 0; slot < pose.nodes().length; slot++) {
            if (pose.nodes()[slot] == phares) {
                return pose.looks()[slot * ProceduralTracks.LOOK_FLOATS + 1];
            }
        }
        throw new AssertionError("aucune piste ne pilote les phares du buggy");
    }

    /** Ce qu'un GLB nomme : ses nodes, ses meshes, et ses nodes de rôle {@code socket}. */
    private record Noms(Set<String> nodes, Set<String> meshes, Set<String> sockets) {}

    /** Lit le bloc JSON d'un GLB (glTF 2.0, §4.4.3 : il suit l'en-tête de 12 octets). */
    private static Noms noms(byte[] glb) {
        ByteBuffer octets = ByteBuffer.wrap(glb).order(ByteOrder.LITTLE_ENDIAN);
        int longueur = octets.getInt(12);
        JsonObject gltf = JsonParser.parseString(new String(glb, 20, longueur, StandardCharsets.UTF_8))
                .getAsJsonObject();
        Set<String> nodes = new HashSet<>();
        Set<String> sockets = new HashSet<>();
        for (JsonElement element : gltf.getAsJsonArray("nodes")) {
            JsonObject node = element.getAsJsonObject();
            String nomNode = node.get("name").getAsString();
            nodes.add(nomNode);
            JsonObject extras = node.getAsJsonObject("extras");
            JsonObject axion = extras == null ? null : extras.getAsJsonObject("axion");
            if (axion != null && axion.has("role") && "socket".equals(axion.get("role").getAsString())) {
                sockets.add(nomNode);
            }
        }
        Set<String> meshes = new HashSet<>();
        for (JsonElement mesh : gltf.getAsJsonArray("meshes")) {
            meshes.add(mesh.getAsJsonObject().get("name").getAsString());
        }
        return new Noms(nodes, meshes, sockets);
    }

    /**
     * Parcourt une definition et relève chaque désignation d'un élément de l'asset que le modèle
     * ne porte pas. Les clés sont celles que le schéma 1 marque {@code x-axion-refers} vers un
     * node ou un mesh ; {@code sockets[]} déclare des sockets que l'asset doit porter (§9).
     */
    private static void designations(
            String chemin, String cle, JsonElement valeur, Noms noms, List<String> manquants) {
        if (valeur.isJsonObject()) {
            for (Map.Entry<String, JsonElement> membre : valeur.getAsJsonObject().entrySet()) {
                designations(chemin + "." + membre.getKey(), membre.getKey(), membre.getValue(),
                        noms, manquants);
            }
        } else if (valeur.isJsonArray()) {
            int index = 0;
            for (JsonElement element : valeur.getAsJsonArray()) {
                designations(chemin + "[" + index++ + "]", cle, element, noms, manquants);
            }
        } else if (valeur.isJsonPrimitive() && valeur.getAsJsonPrimitive().isString() && cle != null) {
            String designe = valeur.getAsString();
            Set<String> connus = switch (cle) {
                case "root_node", "node", "b_node", "hide_node", "anchors" -> noms.nodes();
                case "mesh", "swap_mesh" -> noms.meshes();
                case "sockets" -> noms.sockets();
                default -> null;
            };
            if (connus != null && !connus.contains(designe)) {
                manquants.add(chemin + " = " + designe);
            }
        }
    }

    @Test
    @DisplayName("T-630 : axion:example/crate — embarquée, chargée si content.examples, schéma 1 sans faute")
    void t630Caisse() throws IOException, DefinitionException {
        verifie("crate", AssemblyKind.RIGID_OBJECT);
    }

    @Test
    @DisplayName("T-631 : axion:example/buggy — embarquée, chargée si content.examples, schéma 1 sans faute")
    void t631Buggy() throws IOException, DefinitionException {
        verifie("buggy", AssemblyKind.VEHICLE);
    }

    @Test
    @DisplayName("T-632 : axion:example/flag — embarquée, chargée si content.examples, schéma 1 sans faute")
    void t632Drapeau() throws IOException, DefinitionException {
        verifie("flag", AssemblyKind.STATIC);
    }

    @Test
    @DisplayName("T-633 : axion:example/barrier — embarquée, chargée si content.examples, schéma 1 sans faute")
    void t633Barriere() throws IOException, DefinitionException {
        verifie("barrier", AssemblyKind.STRUCTURE);
    }

    @Test
    @DisplayName("T-634 : axion:example/winch_rope — embarquée, chargée si content.examples, schéma 6 sans faute")
    void t634Treuil() throws IOException, DefinitionException {
        verifie("winch_rope", AssemblyKind.MACHINE);
    }

    @Test
    @DisplayName("T-635 : axion:example/gearbox — embarquée, chargée si content.examples, schéma 9 sans faute")
    void t635Reducteur() throws IOException, DefinitionException {
        verifie("gearbox", AssemblyKind.STATIC);
    }

    @Test
    @DisplayName("T-636 : axion:example/jet_sled — embarquée, chargée si content.examples, schéma 12 sans faute,"
            + " un véhicule sans roue à deux propulseurs")
    void t636Luge() throws IOException, DefinitionException {
        verifie("jet_sled", AssemblyKind.VEHICLE);
        com.google.gson.JsonObject racine = com.google.gson.JsonParser.parseString(new String(
                embarquee("axion/definitions/example/jet_sled.json"), java.nio.charset.StandardCharsets.UTF_8))
                .getAsJsonObject();
        assertEquals(List.of("tuyere", "lacet"), Thrusters.names(racine));
        assertTrue(Thrusters.vehicle(racine) && !racine.has("wheels"), "un véhicule sans roue");
        assertEquals(java.util.Arrays.asList(null, "vehicle.steer"), Thrusters.commands(racine));
    }

    @Test
    @DisplayName("T-508 : axion:example/raft — embarquée, chargée si content.examples, schéma 18 sans faute, deux"
            + " flotteurs à ses nodes")
    void t508Radeau() throws IOException, DefinitionException {
        verifie("raft", AssemblyKind.RIGID_OBJECT);
        com.google.gson.JsonObject racine = com.google.gson.JsonParser.parseString(new String(
                embarquee("axion/definitions/example/raft.json"), java.nio.charset.StandardCharsets.UTF_8))
                .getAsJsonObject();
        assertEquals(List.of("flotteur_babord", "flotteur_tribord"),
                Water.floats(racine).stream().map(Water.Floater::node).toList());
        assertTrue(Water.drag(racine) != null && !Double.isNaN(Water.damping(racine)), "traînée et amortissement");
    }

    @Test
    @DisplayName("T-510 : axion:example/canoe — embarquée, chargée si content.examples, schéma 18 sans faute, une hélice"
            + " à l'eau, orientable par la direction, et un masque d'eau")
    void t510Canot() throws IOException, DefinitionException {
        verifie("canoe", AssemblyKind.VEHICLE);
        com.google.gson.JsonObject racine = com.google.gson.JsonParser.parseString(new String(
                embarquee("axion/definitions/example/canoe.json"), java.nio.charset.StandardCharsets.UTF_8))
                .getAsJsonObject();
        assertEquals(1, Propellers.of(racine).size());
        assertEquals(1, Propellers.of(racine).get(0).medium(), "l'hélice pousse dans l'eau");
        assertEquals(4, Water.floats(racine).size());
        // ADR-213 D5, A247 : la poussée de l'hélice tourne avec la direction, autour de la verticale, du braquage que la
        // vue du moteur reprend.
        List<Gimbals.Gimbal> orientables = Gimbals.of(racine,
                List.of(new Loads.Mount(0, new float[3], new float[] {0f, 0f, 0f, 1f})));
        assertEquals(1, orientables.size());
        assertEquals(1, orientables.get(0).input(), "la direction");
        assertEquals(0.45f, orientables.get(0).maxAngle());
        assertEquals(0.45, racine.getAsJsonArray("procedural").get(0).getAsJsonObject().get("scale").getAsDouble());
    }

    @Test
    @DisplayName("T-513 : axion:example/submarine — embarquée, chargée si content.examples, schéma 22 sans faute, deux"
            + " ballasts, une hélice d'arbre menée par un moteur électrique, un siège étanche")
    void t513SousMarin() throws IOException, DefinitionException {
        verifie("submarine", AssemblyKind.VEHICLE);
        com.google.gson.JsonObject racine = com.google.gson.JsonParser.parseString(new String(
                embarquee("axion/definitions/example/submarine.json"), java.nio.charset.StandardCharsets.UTF_8))
                .getAsJsonObject();
        assertEquals(List.of("avant", "arriere"), Ballasts.names(racine));
        assertEquals(List.of("helice", "lacet"), Thrusters.names(racine));
        // A412 : le tableau de bord montre le régime de l'hélice que l'arbre mène.
        assertEquals("thruster.helice.rpm", racine.getAsJsonObject("dashboard").getAsJsonArray("gauges").get(1)
                .getAsJsonObject().get("source").getAsString());
        // ADR-213 D5 : deux barres de plongée que le tangage braque, un gouvernail que la direction braque.
        assertEquals(List.of("barre_babord", "barre_tribord", "gouvernail"), Foils.names(racine));
        List<Foils.Foil> surfaces = Foils.of(racine);
        assertEquals(Foils.CONTROL_PITCH, surfaces.get(0).control());
        assertEquals(Foils.CONTROL_PITCH, surfaces.get(1).control());
        assertEquals(Foils.CONTROL_COMMANDED, surfaces.get(2).control());
        assertEquals("vehicle.steer", surfaces.get(2).source());
        assertTrue(Water.sealedSeats(racine)[0], "le siège du pilote est étanche");
        assertEquals(1, racine.getAsJsonObject("powertrain").getAsJsonArray("electric_motors").size());
        // À vide il flotte ; ballasts pleins, il pèse plus que l'eau que ses flotteurs déplacent.
        double volume = Water.floats(racine).stream().mapToDouble(Water.Floater::volume).sum();
        double masse = racine.getAsJsonObject("physics").get("mass").getAsDouble();
        double eau = Ballasts.of(racine).stream().mapToDouble(b -> Ballasts.mass(1.0, b.capacity(), 1000.0, 1000.0))
                .sum();
        assertTrue(masse < volume * 1000.0 && masse + eau > volume * 1000.0, masse + " + " + eau + " pour " + volume);
    }

    @Test
    @DisplayName("ADR-214 D4 : axion:example/plane — embarquée, schéma 18 sans faute, un véhicule sans roue à quatre"
            + " surfaces à incidence, braquées par le roulis, le tangage et le lacet")
    void adr214Avion() throws IOException, DefinitionException {
        verifie("plane", AssemblyKind.VEHICLE);
        JsonObject racine = JsonParser.parseString(new String(
                embarquee("axion/definitions/example/plane.json"), StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(List.of("aile_g", "aile_d", "profondeur", "derive"), Foils.names(racine));
        List<Foils.Foil> surfaces = Foils.of(racine);
        assertEquals(Foils.CONTROL_ROLL, surfaces.get(0).control());
        assertEquals(-surfaces.get(0).gain(), surfaces.get(1).gain(), "ailerons de gains opposés");
        assertEquals(Foils.CONTROL_PITCH, surfaces.get(2).control());
        assertEquals(Foils.CONTROL_YAW, surfaces.get(3).control());
        assertEquals(List.of("helice"), Thrusters.names(racine));
        // ADR-230 : au clavier d'abord, la souris libre ou dans un cercle au choix du joueur.
        List<DefinitionChecker.AssetReference> references = DefinitionChecker.assetReferences(racine);
        SeatMouse souris = Seating.of(racine, references, new int[references.size()]).seats().get(0).mouse();
        assertEquals(List.of(SeatMouse.Mode.KEYS, SeatMouse.Mode.AIM, SeatMouse.Mode.STICK), souris.modes());
        for (Seating.Control control : List.of(Seating.Control.PITCH, Seating.Control.ROLL)) {
            assertTrue(souris.drives(SeatMouse.Mode.AIM, control) && souris.drives(SeatMouse.Mode.STICK, control));
        }
    }

    @Test
    @DisplayName("ADR-214 D5 : axion:example/helicopter — embarquée, schéma 18 sans faute, un rotor d'air à cyclique et"
            + " effet de sol, un rotor de queue commandé par le lacet")
    void adr214Helicoptere() throws IOException, DefinitionException {
        verifie("helicopter", AssemblyKind.VEHICLE);
        JsonObject racine = JsonParser.parseString(new String(
                embarquee("axion/definitions/example/helicopter.json"), StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(List.of("rotor", "queue"), Thrusters.names(racine));
        List<Rotors.Rotor> rotors = Rotors.of(racine);
        assertEquals(1, rotors.size(), "seul le rotor principal a un cyclique et un effet de sol");
        assertTrue(rotors.get(0).tiltSlope() > 0 && rotors.get(0).ground().length > 0);
        // Il se tient en l'air : la poussée du rotor passe le poids, et le couple de queue contre celui du rotor.
        double masse = racine.getAsJsonObject("physics").get("mass").getAsDouble();
        assertTrue(Thrusters.maxThrusts(racine)[0] > 1.3 * masse * 9.81);
    }

    @Test
    @DisplayName("ADR-214 D7 : axion:example/balloon — embarquée, schéma 18 sans faute, un véhicule sans roue ni"
            + " propulseur, une enveloppe d'air chaud que l'accélérateur chauffe")
    void adr214Montgolfiere() throws IOException, DefinitionException {
        verifie("balloon", AssemblyKind.VEHICLE);
        JsonObject racine = JsonParser.parseString(new String(
                embarquee("axion/definitions/example/balloon.json"), StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(List.of("enveloppe"), Envelopes.names(racine));
        Envelopes.Envelope enveloppe = Envelopes.of(racine).get(0);
        assertTrue(enveloppe.hotAir());
        assertEquals("vehicle.throttle", enveloppe.command());
        // À la température maximale, dans l'air standard, l'enveloppe porte plus que la masse ; à 333 K, pas encore.
        double masse = racine.getAsJsonObject("physics").get("mass").getAsDouble();
        double porte = 1.225 * (1 - 288.15 / enveloppe.maxTemperature()) * enveloppe.volume();
        assertTrue(porte > 1.3 * masse, "porte " + porte + " kg pour " + masse);
        assertTrue(1.225 * (1 - 288.15 / 333.0) * enveloppe.volume() < masse);
        assertTrue(Thrusters.names(racine).isEmpty(), "sans propulseur");
    }

    @Test
    @DisplayName("ADR-219 D1 : axion:example/quadruped et biped — véhicules à pattes, sans roue, aux chaînes que leur"
            + " modèle porte")
    void adr219Marcheurs() throws IOException, DefinitionException {
        for (Map.Entry<String, Integer> marcheur : Map.of("quadruped", 4, "biped", 2).entrySet()) {
            String nom = marcheur.getKey();
            verifie(nom, AssemblyKind.VEHICLE);
            JsonObject racine = JsonParser.parseString(new String(
                    embarquee("axion/definitions/example/" + nom + ".json"), StandardCharsets.UTF_8)).getAsJsonObject();
            var pattes = racine.getAsJsonObject("vehicle").getAsJsonObject("legs").getAsJsonArray("list");
            assertEquals(marcheur.getValue(), pattes.size(), nom);
            Set<String> nodes = noms(embarquee("axion/models/example/" + nom + ".glb")).nodes();
            for (JsonElement patte : pattes) {
                for (JsonElement node : patte.getAsJsonObject().getAsJsonArray("chain")) {
                    assertTrue(nodes.contains(node.getAsString()), nom + " : " + node);
                }
            }
            assertTrue(!racine.has("wheels"), nom + " : sans roue");
        }
    }

    @Test
    @DisplayName("T-637 : axion:example/control_post — un levier à cinq crans et une tourelle qui suit le regard")
    void t637PosteDeManoeuvre() throws IOException, DefinitionException {
        verifie("control_post", AssemblyKind.RIGID_OBJECT);
        JsonObject racine = JsonParser.parseString(new String(
                embarquee("axion/definitions/example/control_post.json"), StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject siege = racine.getAsJsonArray("seats").get(0).getAsJsonObject();
        assertTrue(siege.get("look").getAsBoolean(), "le siège demande le regard");
        JsonObject levier = siege.getAsJsonArray("axes").get(0).getAsJsonObject();
        assertEquals(5, levier.getAsJsonArray("detents").size());
        assertEquals("axion.example.control_post.levier", levier.get("label").getAsString());
        assertEquals(List.of("seat.operateur.look_yaw", "seat.operateur.look_pitch"),
                dev.axion.render.ProceduralTracks.replicated(racine), "les autres clients voient la tourelle tourner");
    }

    @Test
    @DisplayName("T-388 : axion:example/moto — un deux-roues qui déclare son équilibre, posture de pilote, cabrage")
    void t388Moto() throws IOException, DefinitionException {
        verifie("moto", AssemblyKind.VEHICLE);
        JsonObject racine = JsonParser.parseString(new String(
                embarquee("axion/definitions/example/moto.json"), StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(2, racine.getAsJsonArray("wheels").size());
        JsonObject equilibre = racine.getAsJsonObject("vehicle").getAsJsonObject("balance");
        assertTrue(equilibre.get("fall_angle").getAsDouble() > equilibre.get("max_lean").getAsDouble());
        assertEquals("upright", equilibre.get("parked").getAsString(), "droite sur sa béquille à l'arrêt (Q2)");
        assertTrue(equilibre.get("rider_pitch_torque").getAsDouble() > 0, "le pilote cabre (Q4)");
        JsonObject siege = racine.getAsJsonArray("seats").get(0).getAsJsonObject();
        assertEquals("ride", siege.getAsJsonObject("occupant").get("pose").getAsString());
        assertEquals("pitch", siege.getAsJsonArray("axes").get(0).getAsJsonObject().get("target").getAsString());
    }

    @Test
    @DisplayName("T-975 : axion:example/excavator — chaque joint se commande par la variable que mène un axe du siège"
            + " conducteur, bornée comme le joint")
    void t975Pelleteuse() throws IOException, DefinitionException {
        verifie("excavator", AssemblyKind.VEHICLE);
        JsonObject racine = JsonParser.parseString(new String(
                embarquee("axion/definitions/example/excavator.json"), StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject variables = racine.getAsJsonObject("variables");
        JsonObject siege = racine.getAsJsonArray("seats").get(0).getAsJsonObject();
        assertEquals("driver", siege.get("role").getAsString());
        Map<String, String> axes = new java.util.HashMap<>();
        for (JsonElement axe : siege.getAsJsonArray("axes")) {
            axes.put(axe.getAsJsonObject().get("variable").getAsString(), axe.getAsJsonObject().get("mode").getAsString());
        }
        assertEquals(3, racine.getAsJsonArray("joints").size());
        for (JsonElement element : racine.getAsJsonArray("joints")) {
            JsonObject joint = element.getAsJsonObject();
            String nom = joint.get("name").getAsString();
            JsonObject moteur = joint.getAsJsonObject("motor");
            assertTrue(moteur.has("max_force") && moteur.has("max_speed"), nom + " : un moteur commandable");
            assertEquals("var." + nom, moteur.getAsJsonObject("command").getAsJsonObject("target").get("source")
                    .getAsString(), nom + " : sa cible est la variable du même nom");
            assertEquals("progressive", axes.get(nom), nom + " : un axe de siège mène la variable");
            assertEquals("seat", variables.getAsJsonObject(nom).get("write").getAsString());
            assertEquals(joint.getAsJsonArray("limits").get(0).getAsDouble(),
                    variables.getAsJsonObject(nom).get("min").getAsDouble(), nom + " : borne basse");
            assertEquals(joint.getAsJsonArray("limits").get(1).getAsDouble(),
                    variables.getAsJsonObject(nom).get("max").getAsDouble(), nom + " : borne haute");
        }
    }

    /**
     * Ce que les deux engins chenillés démontrent (ADR-217) : des chenilles à bande défilante et rouleaux de retour, une
     * charge portée par un node, la bande en surface mobile commandée par la vitesse de sa chenille, sans contact de sol.
     */
    private void verifieChenilles(String nom, String charge) throws IOException, DefinitionException {
        verifie(nom, AssemblyKind.VEHICLE);
        JsonObject racine = JsonParser.parseString(new String(
                embarquee("axion/definitions/example/" + nom + ".json"), StandardCharsets.UTF_8)).getAsJsonObject();
        com.google.gson.JsonArray chenilles = racine.getAsJsonObject("vehicle").getAsJsonObject("tracks")
                .getAsJsonArray("list");
        assertEquals(2, chenilles.size());
        Set<String> noms = noms(embarquee("axion/models/example/" + nom + ".glb")).nodes();
        Set<String> vitesses = new java.util.HashSet<>();
        for (JsonElement element : chenilles) {
            JsonObject chenille = element.getAsJsonObject();
            JsonObject bande = chenille.getAsJsonObject("band");
            assertTrue(noms.contains(bande.get("node").getAsString()), nom + " : le node de la bande");
            assertTrue(bande.get("repeat").getAsDouble() > 0.1 && bande.get("repeat").getAsDouble() < 1.0,
                    nom + " : un tour de texture de moins d'un mètre de bande");
            assertTrue(chenille.getAsJsonArray("return_rollers").size() >= 1, nom + " : des rouleaux de retour");
            vitesses.add("track." + chenille.get("name").getAsString() + ".speed");
        }
        // La bande de chaque chenille entraîne ce qui la touche, à la vitesse de sa chenille, sans tenir le sol.
        com.google.gson.JsonArray surfaces = racine.getAsJsonArray("moving_surfaces");
        assertEquals(2, surfaces.size());
        for (JsonElement element : surfaces) {
            JsonObject surface = element.getAsJsonObject();
            assertTrue(vitesses.remove(surface.getAsJsonObject("command").get("source").getAsString()),
                    nom + " : la commande d'une surface est la vitesse d'une chenille");
            assertEquals(false, surface.get("ground_contact").getAsBoolean());
            assertTrue(noms.contains(surface.get("node").getAsString()), nom + " : le node de la surface");
        }
        assertTrue(vitesses.isEmpty(), nom + " : chaque chenille a sa surface");
        // La charge est portée par un node du modèle et commandée par une variable que mène un axe du siège.
        JsonObject load = racine.getAsJsonArray("loads").get(0).getAsJsonObject();
        assertEquals(charge, load.get("name").getAsString());
        assertTrue(noms.contains(load.get("node").getAsString()));
        String variable = load.getAsJsonObject("command").get("source").getAsString().substring("var.".length());
        boolean mene = false;
        for (JsonElement axe : racine.getAsJsonArray("seats").get(0).getAsJsonObject().getAsJsonArray("axes")) {
            mene |= variable.equals(axe.getAsJsonObject().get("variable").getAsString());
        }
        assertTrue(mene, nom + " : un axe du siège mène la variable de la charge");
    }

    @Test
    @DisplayName("T-1018 : axion:example/crawler_excavator — chenilles, tourelle, flèche, balancier et godet qui porte une"
            + " charge")
    void t995PelleteuseChenillee() throws IOException, DefinitionException {
        verifieChenilles("crawler_excavator", "godet");
        JsonObject racine = JsonParser.parseString(new String(
                embarquee("axion/definitions/example/crawler_excavator.json"), StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(4, racine.getAsJsonArray("joints").size(), "azimut, flèche, balancier, godet");
    }

    @Test
    @DisplayName("T-1018 : axion:example/crawler_dumper — une benne chenillée qui bascule et porte sa charge")
    void t995BenneChenillee() throws IOException, DefinitionException {
        verifieChenilles("crawler_dumper", "benne");
        JsonObject racine = JsonParser.parseString(new String(
                embarquee("axion/definitions/example/crawler_dumper.json"), StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(1, racine.getAsJsonArray("joints").size(), "la charnière de la benne");
    }

    @Test
    @DisplayName("T-975 : axion:example/ferris_wheel — la vitesse du moteur de la roue est la variable que mène la"
            + " manette de l'opérateur ; les nacelles pendent à des joints libres")
    void t975GrandeRoue() throws IOException, DefinitionException {
        verifie("ferris_wheel", AssemblyKind.RIGID_OBJECT);
        JsonObject racine = JsonParser.parseString(new String(
                embarquee("axion/definitions/example/ferris_wheel.json"), StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject roue = null;
        int libres = 0;
        for (JsonElement element : racine.getAsJsonArray("joints")) {
            JsonObject joint = element.getAsJsonObject();
            if ("roue".equals(joint.get("name").getAsString())) {
                roue = joint;
            } else {
                assertTrue(!joint.getAsJsonObject("motor").has("max_speed"), "une nacelle n'est pas commandée");
                libres++;
            }
        }
        assertEquals(4, libres, "quatre nacelles");
        JsonObject commande = roue.getAsJsonObject("motor").getAsJsonObject("command").getAsJsonObject("speed");
        assertEquals("var.marche", commande.get("source").getAsString());
        assertTrue(commande.get("scale").getAsDouble() <= roue.getAsJsonObject("motor").get("max_speed").getAsDouble(),
                "la pleine marche reste dans max_speed");
        JsonObject operateur = racine.getAsJsonArray("seats").get(0).getAsJsonObject();
        assertEquals("marche", operateur.getAsJsonArray("axes").get(0).getAsJsonObject().get("variable").getAsString());
        assertEquals(5, racine.getAsJsonArray("seats").size(), "l'opérateur et quatre passagers");
    }

    @Test
    @DisplayName("T-975 : axion:example/conveyor — une surface mobile commandée par une variable, trois boutons qui la"
            + " posent, des tambours qui suivent sa distance parcourue")
    void t975Convoyeur() throws IOException, DefinitionException {
        verifie("conveyor", AssemblyKind.RIGID_OBJECT);
        JsonObject racine = JsonParser.parseString(new String(
                embarquee("axion/definitions/example/conveyor.json"), StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject bande = racine.getAsJsonArray("moving_surfaces").get(0).getAsJsonObject();
        assertEquals("bande", bande.get("name").getAsString());
        assertEquals("var.marche", bande.getAsJsonObject("command").get("source").getAsString());
        assertTrue(noms(embarquee("axion/models/example/conveyor.glb")).nodes().contains("bande"));
        assertTrue(!"none".equals(racine.getAsJsonObject("variables").getAsJsonObject("marche").get("replicate")
                .getAsString()), "la commande est répliquée : une surface ne se commande pas par une variable muette");
        List<Double> valeurs = new ArrayList<>();
        for (JsonElement bouton : racine.getAsJsonArray("interaction")) {
            valeurs.add(bouton.getAsJsonObject().get("value").getAsDouble());
        }
        assertEquals(List.of(1.0, 0.0, -1.0), valeurs, "avance, arrête, recule");
        for (JsonElement piste : racine.getAsJsonArray("procedural")) {
            assertEquals("surface.bande.travel", piste.getAsJsonObject().get("source").getAsString());
        }
    }

    @Test
    @DisplayName("T-1034 : axion:example/loading_dock — trois corps menés par des servos que des variables commandent, deux"
            + " boutons par variable")
    void t1034QuaiDeChargement() throws IOException, DefinitionException {
        verifie("loading_dock", AssemblyKind.STATIC);
        JsonObject racine = exemple("loading_dock");
        Set<String> commandees = new java.util.HashSet<>();
        for (JsonElement element : racine.getAsJsonArray("joints")) {
            JsonObject joint = element.getAsJsonObject();
            JsonObject cible = joint.getAsJsonObject("motor").getAsJsonObject("command").getAsJsonObject("target");
            commandees.add(cible.get("source").getAsString().substring("var.".length()));
            double depart = cible.has("offset") ? cible.get("offset").getAsDouble() : 0.0;
            double fin = depart + cible.get("scale").getAsDouble();
            assertTrue(depart >= joint.getAsJsonArray("limits").get(0).getAsDouble()
                    && fin <= joint.getAsJsonArray("limits").get(1).getAsDouble(),
                    joint.get("name").getAsString() + " : la variable, de 0 à 1, reste dans les limites du joint");
        }
        assertEquals(Set.of("plateau", "rampe", "porte"), commandees);
        assertEquals(commandees, racine.getAsJsonObject("variables").keySet());
        List<String> boutons = new ArrayList<>();
        for (JsonElement bouton : racine.getAsJsonArray("interaction")) {
            boutons.add(bouton.getAsJsonObject().get("variable").getAsString() + bouton.getAsJsonObject().get("value").getAsInt());
        }
        assertEquals(List.of("plateau1", "plateau0", "rampe1", "rampe0", "porte1", "porte0"), boutons);
    }

    private static JsonObject exemple(String nom) throws IOException {
        return JsonParser.parseString(new String(embarquee("axion/definitions/example/" + nom + ".json"),
                StandardCharsets.UTF_8)).getAsJsonObject();
    }

    @Test
    @DisplayName("T-521 : axion:example/mine_cart, rail_locomotive, rail_car — des bogies sur rails ; seuls ceux de la"
            + " locomotive sont moteurs, et la traction va avec eux ; les voitures s'attellent par leurs sockets")
    void t521LaRameSurRails() throws IOException, DefinitionException {
        verifie("mine_cart", AssemblyKind.VEHICLE);
        verifie("rail_locomotive", AssemblyKind.VEHICLE);
        verifie("rail_car", AssemblyKind.VEHICLE);
        JsonObject locomotive = exemple("rail_locomotive").getAsJsonObject("vehicle").getAsJsonObject("rail");
        JsonObject voiture = exemple("rail_car").getAsJsonObject("vehicle").getAsJsonObject("rail");
        JsonObject wagonnet = exemple("mine_cart").getAsJsonObject("vehicle").getAsJsonObject("rail");
        assertEquals(2, locomotive.getAsJsonArray("bogies").size());
        for (JsonElement bogie : locomotive.getAsJsonArray("bogies")) {
            assertTrue(bogie.getAsJsonObject().get("driven").getAsBoolean(), "un bogie moteur à la locomotive");
        }
        assertTrue(locomotive.has("traction"), "la traction va avec les bogies moteurs");
        for (JsonObject sans : List.of(voiture, wagonnet)) {
            assertTrue(!sans.has("traction"), "ni traction sans bogie moteur");
            for (JsonElement bogie : sans.getAsJsonArray("bogies")) {
                assertTrue(!bogie.getAsJsonObject().has("driven") || !bogie.getAsJsonObject().get("driven").getAsBoolean());
            }
        }
        assertEquals("captive", wagonnet.getAsJsonArray("bogies").get(0).getAsJsonObject().get("retention").getAsString(),
                "le wagonnet de mine reste sur la voie du grand huit, en boucle");
        // Le socket arrière de la locomotive s'attelle au socket avant de la voiture : chacun est un node annoté socket.
        for (String nom : List.of("rail_locomotive", "rail_car")) {
            List<String> sockets = new ArrayList<>();
            for (JsonElement socket : exemple(nom).getAsJsonArray("sockets")) {
                sockets.add(socket.getAsJsonObject().get("name").getAsString());
            }
            assertEquals(List.of("avant", "arriere"), sockets);
            assertTrue(noms(embarquee("axion/models/example/" + nom + ".glb")).sockets().containsAll(sockets),
                    nom + " : un socket déclaré est un node annoté axion.role = socket");
        }
    }

    @Test
    @DisplayName("T-522 : axion:example/coaster_module — une voie fermée de nodes du modèle, quatre sections dont la gare,"
            + " tenue par la variable que deux boutons posent")
    void t522LeGrandHuit() throws IOException, DefinitionException {
        verifie("coaster_module", AssemblyKind.STATIC);
        JsonObject racine = exemple("coaster_module");
        JsonObject voie = racine.getAsJsonArray("rail_tracks").get(0).getAsJsonObject();
        assertTrue(voie.get("closed").getAsBoolean(), "un circuit fermé");
        Set<String> points = new HashSet<>();
        voie.getAsJsonArray("points").forEach(point -> points.add(point.getAsString()));
        assertEquals(voie.getAsJsonArray("points").size(), points.size(), "des points distincts");
        Set<String> nodes = noms(embarquee("axion/models/example/coaster_module.glb")).nodes();
        assertTrue(nodes.containsAll(points), "chaque point de la voie est un node du modèle");
        List<String> genres = new ArrayList<>();
        for (JsonElement element : voie.getAsJsonArray("sections")) {
            JsonObject section = element.getAsJsonObject();
            assertTrue(points.contains(section.get("from").getAsString()) && points.contains(section.get("to").getAsString()),
                    "les bouts de " + section.get("name").getAsString() + " sont des points de la voie");
            genres.add(section.get("kind").getAsString());
            if ("station".equals(section.get("kind").getAsString())) {
                assertEquals("var.arret", section.get("command").getAsString(), "la gare est tenue par la variable");
                assertEquals(0.0, section.get("speed").getAsDouble(), "arrêt tenu");
            }
        }
        assertEquals(List.of("station", "lift", "brake", "boost"), genres);
        List<Double> valeurs = new ArrayList<>();
        for (JsonElement bouton : racine.getAsJsonArray("interaction")) {
            assertTrue(nodes.contains(bouton.getAsJsonObject().get("node").getAsString()), "le bouton est dans le modèle");
            valeurs.add(bouton.getAsJsonObject().get("value").getAsDouble());
        }
        assertEquals(List.of(0.0, 1.0), valeurs, "départ, arrêt");
    }
}
