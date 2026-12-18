package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.ToDoubleFunction;

/**
 * Les ballasts d'une definition (CAP-62, ADR-213 D6) : chacun une caisse de {@code capacity} m³ à un node, dont le niveau
 * suit sa commande au plus à {@code rate} parts par seconde, et dont l'eau embarquée s'ajoute à la masse du corps qui
 * porte le node — niveau × capacité × densité du fluide autour. Plonger, remonter et l'assiette viennent de là. Le natif
 * la reçoit comme une charge portée ({@code SET_LOADS}, ADR-217 D7) : un pavé plein de côtés {@code size}, centré au node.
 * Logique pure, sans Forge.
 */
public final class Ballasts {

    /** Ballasts d'une definition, au plus (ADR-213 D6). */
    public static final int MAX = 16;

    /** La plus grande capacité, en m³ : pleine d'eau, la masse la plus grande d'une charge du natif. */
    public static final double MAX_CAPACITY = 1.0e3;

    /** Le plus grand débit, en parts de la capacité par seconde. */
    public static final double MAX_RATE = 100.0;

    /** La plus grande masse d'un ballast, en kg ({@code MAX_LOAD_MASS} du natif) : un fluide plus dense l'atteint. */
    public static final double MAX_MASS = 1.0e6;

    /** La masse volumique de l'eau par défaut, en kg/m³, quand ni le niveau ni la table n'en disent une autre. */
    public static final double WATER_DENSITY = 1000.0;

    private Ballasts() {}

    /**
     * Un ballast déclaré.
     *
     * @param name son nom
     * @param node le node qui le porte
     * @param capacity sa capacité, en m³
     * @param rate son débit, en parts de la capacité par seconde
     * @param size les côtés de sa caisse, {@code x, y, z}, en blocs, dans le repère du node : ceux que la definition
     *     déclare, sinon un cube de son volume
     * @param command la source qui donne le niveau voulu, de 0 à 1
     */
    public record Ballast(String name, String node, double capacity, double rate, float[] size,
            JointMotors.Link command) {

        /** Copie le tableau. */
        public Ballast {
            size = size.clone();
        }

        @Override
        public float[] size() {
            return size.clone();
        }
    }

    /**
     * {@return les ballasts d'une definition, dans son ordre} Vide sans {@code water.ballasts}.
     *
     * @param root la definition, déjà jugée
     */
    public static List<Ballast> of(JsonObject root) {
        if (!(root.get("water") instanceof JsonObject water) || !(water.get("ballasts") instanceof JsonArray declared)) {
            return List.of();
        }
        List<Ballast> ballasts = new ArrayList<>();
        for (JsonElement element : declared) {
            if (!(element instanceof JsonObject ballast)) {
                continue;
            }
            double capacity = ballast.get("capacity").getAsDouble();
            float side = (float) Math.cbrt(capacity);
            float[] size = {side, side, side};
            if (ballast.get("size") instanceof JsonArray values) {
                for (int axis = 0; axis < 3 && axis < values.size(); axis++) {
                    size[axis] = values.get(axis).getAsFloat();
                }
            }
            JsonObject command = ballast.getAsJsonObject("command");
            ballasts.add(new Ballast(ballast.get("name").getAsString(), ballast.get("node").getAsString(), capacity,
                    ballast.get("rate").getAsDouble(), size,
                    new JointMotors.Link(command.get("source").getAsString(),
                            command.get("scale") instanceof JsonPrimitive scale ? scale.getAsDouble() : 1.0,
                            command.get("offset") instanceof JsonPrimitive offset ? offset.getAsDouble() : 0.0)));
        }
        return List.copyOf(ballasts);
    }

    /**
     * {@return les noms des ballasts d'une definition, dans son ordre}
     *
     * @param root la definition
     */
    public static List<String> names(JsonObject root) {
        List<String> names = new ArrayList<>();
        if (root.get("water") instanceof JsonObject water && water.get("ballasts") instanceof JsonArray declared) {
            for (JsonElement element : declared) {
                if (element instanceof JsonObject ballast && ballast.get("name") instanceof JsonPrimitive name) {
                    names.add(name.getAsString());
                }
            }
        }
        return List.copyOf(names);
    }

    /**
     * Juge ce que la forme ne dit pas (ADR-213 D6) : les côtés d'une caisse sont strictement positifs ; une variable lue
     * comme commande est répliquée, et par siège, nommée avec son siège — le client qui prédit doit peser le même
     * ballast.
     *
     * @param root la definition
     * @param fault reçoit le chemin et le message de chaque faute
     */
    static void check(JsonObject root, BiConsumer<String, String> fault) {
        if (!(root.get("water") instanceof JsonObject water) || !(water.get("ballasts") instanceof JsonArray declared)) {
            return;
        }
        Variables variables = Variables.of(root);
        List<String> seats = Variables.seatNames(root);
        for (int i = 0; i < declared.size(); i++) {
            if (!(declared.get(i) instanceof JsonObject ballast)) {
                continue;
            }
            String path = "$.water.ballasts[" + i + "]";
            if (!(ballast.get("command") instanceof JsonObject)) {
                fault.accept(path + ".command", "un ballast déclare la source de son niveau (command)");
                continue;
            }
            if (ballast.get("size") instanceof JsonArray size) {
                for (int axis = 0; axis < size.size(); axis++) {
                    if (!(size.get(axis).getAsDouble() > 0.0)) {
                        fault.accept(path + ".size", "les côtés d'une caisse de ballast sont strictement positifs");
                        break;
                    }
                }
            }
            if (ballast.get("command") instanceof JsonObject command
                    && command.get("source") instanceof JsonPrimitive primitive
                    && primitive.getAsString().startsWith("var.")) {
                String source = primitive.getAsString();
                Variables.Reading reading = variables.resolve(source.substring("var.".length()), seats);
                if (reading == null) {
                    continue;
                }
                Variables.Variable variable = variables.get(reading.variable());
                String at = path + ".command.source";
                if (variable.replicate() == Variables.Replicate.NONE) {
                    fault.accept(at, "variable « " + variable.name() + " » non répliquée (replicate: none) : un client"
                            + " ne pèserait pas le même ballast");
                } else if (variable.perSeat() && reading.seat() == Variables.Reading.READER) {
                    fault.accept(at, "variable par siège « " + variable.name() + " » : nommer son siège, var."
                            + variable.name() + ".<siège>");
                }
            }
        }
    }

    /**
     * {@return le niveau que la commande d'un ballast demande, de 0 à 1} Une valeur illisible ou non finie est ignorée et
     * sa source rapportée : le niveau voulu reste {@code previous}.
     *
     * @param ballast le ballast
     * @param previous le niveau voulu précédent
     * @param sources lit une source par son nom
     * @param ignored reçoit le nom de chaque source ignorée
     */
    public static double target(Ballast ballast, double previous, ToDoubleFunction<String> sources,
            Consumer<String> ignored) {
        JointMotors.Link command = ballast.command();
        double value;
        try {
            value = sources.applyAsDouble(command.source()) * command.scale() + command.offset();
        } catch (IllegalArgumentException | IllegalStateException unreadable) {
            value = Double.NaN;
        }
        if (!Double.isFinite(value)) {
            ignored.accept(command.source());
            return previous;
        }
        return Math.max(0.0, Math.min(1.0, value));
    }

    /**
     * {@return le niveau d'un ballast après {@code seconds} secondes} Il suit le niveau voulu au plus à {@code rate}
     * parts par seconde, et l'atteint exactement.
     *
     * @param level le niveau actuel, de 0 à 1
     * @param target le niveau voulu, de 0 à 1
     * @param rate le débit, en parts par seconde
     * @param seconds la durée
     */
    public static double step(double level, double target, double rate, double seconds) {
        double reach = rate * seconds;
        double delta = target - level;
        if (Math.abs(delta) <= reach) {
            return target;
        }
        return level + Math.copySign(reach, delta);
    }

    /**
     * {@return la masse de l'eau embarquée, en kg} Niveau × capacité × masse volumique du fluide autour — celle de l'eau
     * hors de tout fluide —, bornée à {@link #MAX_MASS}.
     *
     * @param level le niveau, de 0 à 1
     * @param capacity la capacité, en m³
     * @param density la masse volumique du fluide autour, en kg/m³ ; 0 ou moins hors fluide
     * @param water celle de l'eau, en kg/m³
     */
    public static double mass(double level, double capacity, double density, double water) {
        double around = density > 0.0 ? density : water;
        return Math.min(MAX_MASS, Math.max(0.0, level) * capacity * around);
    }

    /**
     * {@return le node de chaque ballast dans son corps, dans l'ordre de la definition ; {@code null} pour un ballast dont
     * le node n'a pas de corps}
     *
     * @param root la definition compilée
     * @param nodes le node que le natif a résolu pour chaque référence de {@link DefinitionChecker#assetReferences}
     * @param anatomy les nodes de l'asset, avec leur corps et leur pose
     */
    public static List<Loads.Mount> mounts(JsonObject root, int[] nodes, dev.axion.asset.Anatomy anatomy) {
        int count = names(root).size();
        if (count == 0) {
            return List.of();
        }
        java.util.Map<String, Integer> byPath = new java.util.HashMap<>();
        List<DefinitionChecker.AssetReference> references = DefinitionChecker.assetReferences(root);
        for (int rank = 0; rank < references.size() && rank < nodes.length; rank++) {
            byPath.put(references.get(rank).path(), nodes[rank]);
        }
        List<Loads.Mount> mounts = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            Integer node = byPath.get("$.water.ballasts[" + i + "].node");
            int body = node == null || node < 0 || node >= anatomy.size() ? -1 : anatomy.body(node);
            mounts.add(body < 0 ? null : new Loads.Mount(body, anatomy.translation(node), anatomy.rotation(node)));
        }
        return java.util.Collections.unmodifiableList(mounts);
    }

    /**
     * {@return ce que ces masses font peser au natif, celles de masse nulle omises : une charge par ballast, sa caisse
     * centrée au node}
     *
     * @param ballasts les ballasts, dans l'ordre de la definition
     * @param mounts le node de chacun dans son corps ({@link #mounts})
     * @param masses la masse de chacun, en kg
     */
    public static List<dev.axion.physics.SimCommandStream.Load> entries(List<Ballast> ballasts,
            List<Loads.Mount> mounts, float[] masses) {
        List<dev.axion.physics.SimCommandStream.Load> entries = new ArrayList<>();
        for (int rank = 0; rank < ballasts.size() && rank < masses.length && rank < mounts.size(); rank++) {
            Loads.Mount mount = mounts.get(rank);
            if (mount == null || !(masses[rank] > 0f)) {
                continue;
            }
            entries.add(new dev.axion.physics.SimCommandStream.Load(mount.body(), masses[rank], mount.translation(),
                    mount.rotation(), ballasts.get(rank).size()));
        }
        return entries;
    }
}
