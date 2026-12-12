package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.net.Interpolation.WheelPose;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Les véhicules que le dépôt livre ou essaie : leurs roues, dessinées, tournent dans le sens où elles roulent.
 *
 * <p>Celles du buggy livré portent de plus un repère : un solide de révolution ne montre pas son sens.
 *
 * <p>{@code wheel.<roue>.spin_angle} croît quand la roue roule vers l'avant (le natif compte {@code spin × rayon} comme
 * la vitesse de la bande de roulement vers l'avant), et l'avant d'un modèle est en {@code -Z} (CDC §6.5). Le haut d'une
 * roue qui avance va donc vers {@code -Z} : c'est ce que ce test regarde, sur la pose que le rendu calcule.
 */
class VehiculesDuDepotTest {

    private static final Path DEPOT = Path.of(System.getProperty("axion.repo.dir"));

    private static final List<String> DOSSIERS = List.of("content/examples/axion/definitions",
            "content/test/axion/definitions", "java/addon-temoin/src/main/resources/axion/definitions");

    private static final String SPIN = ".spin_angle";

    private static List<Path> definitions() {
        List<Path> fichiers = new ArrayList<>();
        for (String dossier : DOSSIERS) {
            try (Stream<Path> arbre = Files.walk(DEPOT.resolve(dossier))) {
                arbre.filter(chemin -> chemin.toString().endsWith(".json")).sorted().forEach(fichiers::add);
            } catch (IOException faute) {
                throw new UncheckedIOException(faute);
            }
        }
        return fichiers;
    }

    private static JsonObject lire(Path fichier) {
        try {
            return JsonParser.parseString(Files.readString(fichier, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (IOException faute) {
            throw new UncheckedIOException(faute);
        }
    }

    /** Les nodes des roues dont une piste lit la rotation. */
    private static List<String> rouesAnimees(JsonObject definition) {
        List<String> animees = new ArrayList<>();
        if (!definition.has("procedural") || !definition.has("wheels")) {
            return animees;
        }
        definition.getAsJsonArray("procedural").forEach(entree -> {
            String source = entree.getAsJsonObject().get("source").getAsString();
            if (source.startsWith("wheel.") && source.endsWith(SPIN)) {
                animees.add(source.substring("wheel.".length(), source.length() - SPIN.length()));
            }
        });
        return animees;
    }

    /** Ce que devient {@code (0, 1, 0)}, le haut de la roue, sous le quaternion {@code (x, y, z, w)}. */
    private static double[] haut(float[] deltas, int debut) {
        double x = deltas[debut];
        double y = deltas[debut + 1];
        double z = deltas[debut + 2];
        double w = deltas[debut + 3];
        return new double[] {2 * (x * y - w * z), 1 - 2 * (x * x + z * z), 2 * (y * z + w * x)};
    }

    @Test
    @DisplayName("une roue qui avance se dessine en avançant : son haut part vers -Z, dans toutes les definitions du dépôt")
    void lesRouesTournentDansLeSensDeLaMarche() {
        List<String> fautes = new ArrayList<>();
        int roues = 0;
        for (Path fichier : definitions()) {
            JsonObject definition = lire(fichier);
            List<String> animees = rouesAnimees(definition);
            if (animees.isEmpty()) {
                continue;
            }
            List<String> noms = new ArrayList<>();
            definition.getAsJsonArray("wheels")
                    .forEach(roue -> noms.add(roue.getAsJsonObject().get("node").getAsString()));
            ProceduralTracks pistes = ProceduralTracks.of(definition, noms, message -> { });
            double[] angles = new double[noms.size()];
            java.util.Arrays.fill(angles, 0.5);
            List<WheelPose> poses = noms.stream().map(nom -> new WheelPose(0f, 0f, 0f, true)).toList();
            ProceduralTracks.Pose pose = pistes.evaluate(ProceduralTracks.Frame.ofWheels(poses, angles));
            for (String roue : animees) {
                int node = noms.indexOf(roue);
                int rang = -1;
                for (int i = 0; pose != null && i < pose.nodes().length; i++) {
                    if (pose.nodes()[i] == node) {
                        rang = i;
                    }
                }
                String ou = DEPOT.relativize(fichier).toString().replace('\\', '/') + " " + roue;
                if (rang < 0) {
                    fautes.add(ou + " : aucune pose");
                    continue;
                }
                roues++;
                // Sept flottants par node : la translation, puis le quaternion.
                double[] sommet = haut(pose.deltas(), rang * 7 + 3);
                if (!(sommet[2] < -0.4 && sommet[1] > 0.8)) {
                    fautes.add(ou + " : le haut part en z = " + sommet[2]);
                }
            }
        }
        assertEquals(List.of(), fautes);
        assertTrue(roues >= 4 * 5, "les cinq buggys livrés au moins ont été lus : " + roues + " roues");
    }

    /** Le JSON d'un GLB : son premier chunk, après les douze octets d'en-tête et les huit du chunk. */
    private static JsonObject glb(Path fichier) {
        try {
            byte[] octets = Files.readAllBytes(fichier);
            int longueur = ByteBuffer.wrap(octets).order(ByteOrder.LITTLE_ENDIAN).getInt(12);
            return JsonParser.parseString(new String(octets, 20, longueur, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (IOException faute) {
            throw new UncheckedIOException(faute);
        }
    }

    /** L'accesseur des positions d'une primitive : ses bornes {@code min} et {@code max} suffisent ici. */
    private static JsonObject bornes(JsonObject document, JsonElement primitive) {
        int accesseur = primitive.getAsJsonObject().getAsJsonObject("attributes").get("POSITION").getAsInt();
        return document.getAsJsonArray("accessors").get(accesseur).getAsJsonObject();
    }

    private static double borne(JsonObject accesseur, String cle, int axe) {
        return accesseur.getAsJsonArray(cle).get(axe).getAsDouble();
    }

    @Test
    @DisplayName("chaque roue du buggy livré porte un repère clair, du moyeu à la bande de roulement, sur sa face extérieure")
    void lesRouesDuBuggyLivrePortentUnRepere() {
        JsonObject document = glb(DEPOT.resolve("content/examples/axion/models/example/buggy.glb"));
        int roues = 0;
        for (JsonElement element : document.getAsJsonArray("nodes")) {
            JsonObject node = element.getAsJsonObject();
            String nom = node.has("name") ? node.get("name").getAsString() : "";
            if (!nom.startsWith("roue_")) {
                continue;
            }
            roues++;
            double cote = Math.signum(node.getAsJsonArray("translation").get(0).getAsDouble());
            List<JsonObject> reperes = new ArrayList<>();
            double flanc = 0;
            double rayon = 0;
            for (JsonElement primitive : document.getAsJsonArray("meshes").get(node.get("mesh").getAsInt())
                    .getAsJsonObject().getAsJsonArray("primitives")) {
                JsonObject positions = bornes(document, primitive);
                String materiau = document.getAsJsonArray("materials")
                        .get(primitive.getAsJsonObject().get("material").getAsInt())
                        .getAsJsonObject().get("name").getAsString();
                if (materiau.equals("repere_roue")) {
                    reperes.add(positions);
                } else {
                    flanc = Math.max(flanc, borne(positions, "max", 0));
                    rayon = Math.max(rayon, borne(positions, "max", 1));
                }
            }
            assertEquals(1, reperes.size(), nom + " : un repère");
            JsonObject repere = reperes.get(0);
            double dehors = cote > 0 ? borne(repere, "max", 0) : -borne(repere, "min", 0);
            assertTrue(dehors > flanc, nom + " : le repère dépasse le flanc du pneu, côté extérieur : " + dehors);
            assertTrue(borne(repere, "min", 1) <= 0.05 && borne(repere, "max", 1) > 0.85 * rayon,
                    nom + " : le repère va du moyeu à la bande de roulement");
            assertTrue(borne(repere, "max", 1) <= rayon, nom + " : le repère ne dépasse pas la roue");
            assertTrue(borne(repere, "max", 2) - borne(repere, "min", 2) < 0.25 * rayon,
                    nom + " : une barre étroite, pas une forme de révolution");
        }
        assertEquals(4, roues);
    }
}
