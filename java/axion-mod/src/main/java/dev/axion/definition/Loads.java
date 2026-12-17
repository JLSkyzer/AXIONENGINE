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
 * Les charges portées d'une definition (CAP-34, ADR-217 D7) : chacune sur un node, de masse au plus {@code max_mass},
 * pavé plein de côtés {@code size} centré au node puis déplacé de {@code niveau × shift}, son niveau lu à une source ou
 * posé par l'API. Logique pure, sans Forge.
 */
public final class Loads {

    /** Charges d'une definition, au plus (ADR-217 D7). */
    public static final int MAX = 16;

    /** La plus grande {@code max_mass}, en kg : la borne de la masse d'une assembly. */
    public static final double MAX_MASS = 1.0e6;

    private Loads() {}

    /**
     * Une charge déclarée.
     *
     * @param name son nom
     * @param node le node qui la porte
     * @param maxMass sa masse au niveau 1, en kg
     * @param size ses côtés, {@code x, y, z}, en blocs, dans le repère du node
     * @param shift le déplacement de son centre au niveau 1, dans le repère du node
     * @param command la source qui donne son niveau, ou {@code null}
     */
    public record Load(String name, String node, double maxMass, float[] size, float[] shift,
            JointMotors.Link command) {

        /** Copie les tableaux. */
        public Load {
            size = size.clone();
            shift = shift.clone();
        }

        @Override
        public float[] size() {
            return size.clone();
        }

        @Override
        public float[] shift() {
            return shift.clone();
        }
    }

    /**
     * {@return les charges d'une definition, dans son ordre} Vide sans {@code loads}.
     *
     * @param root la definition, déjà jugée
     */
    public static List<Load> of(JsonObject root) {
        if (!(root.get("loads") instanceof JsonArray declared)) {
            return List.of();
        }
        List<Load> loads = new ArrayList<>();
        for (JsonElement element : declared) {
            if (!(element instanceof JsonObject load)) {
                continue;
            }
            loads.add(new Load(load.get("name").getAsString(), load.get("node").getAsString(),
                    load.get("max_mass").getAsDouble(), vector(load.get("size"), 0f), vector(load.get("shift"), 0f),
                    link(load.get("command"))));
        }
        return List.copyOf(loads);
    }

    /**
     * {@return les noms des charges d'une definition, dans son ordre}
     *
     * @param root la definition
     */
    public static List<String> names(JsonObject root) {
        List<String> names = new ArrayList<>();
        if (root.get("loads") instanceof JsonArray declared) {
            for (JsonElement element : declared) {
                if (element instanceof JsonObject load && load.get("name") instanceof JsonPrimitive name) {
                    names.add(name.getAsString());
                }
            }
        }
        return List.copyOf(names);
    }

    /**
     * Ajoute le paramètre de chaque charge (ADR-217 D7, ADR-167) : {@code load.<nom>.max_mass}, en kg, dans ]0 ; 10⁶],
     * de base sa {@code max_mass}.
     *
     * @param root la definition
     * @param found la liste où l'ajouter
     */
    static void parameters(JsonObject root, List<Tuning.Parameter> found) {
        for (Load load : of(root)) {
            found.add(new Tuning.Parameter(dev.axion.api.assembly.Parameters.loadMaxMass(load.name()), "kg",
                    load.maxMass(), new dev.axion.api.assembly.Parameters.Range(0, false, MAX_MASS, true),
                    Tuning.unbounded()));
        }
    }

    private static float[] vector(JsonElement element, float fallback) {
        float[] out = {fallback, fallback, fallback};
        if (element instanceof JsonArray values) {
            for (int i = 0; i < 3 && i < values.size(); i++) {
                out[i] = values.get(i).getAsFloat();
            }
        }
        return out;
    }

    private static JointMotors.Link link(JsonElement element) {
        if (!(element instanceof JsonObject link)) {
            return null;
        }
        return new JointMotors.Link(link.get("source").getAsString(),
                link.get("scale") instanceof JsonPrimitive scale ? scale.getAsDouble() : 1.0,
                link.get("offset") instanceof JsonPrimitive offset ? offset.getAsDouble() : 0.0);
    }

    /**
     * Juge ce que la forme ne dit pas (ADR-217 D7) : un pavé a des côtés strictement positifs ; une variable lue comme
     * niveau est répliquée, et par siège, nommée avec son siège — le client qui prédit doit peser la même charge.
     *
     * @param root la definition
     * @param fault reçoit le chemin et le message de chaque faute
     */
    static void check(JsonObject root, BiConsumer<String, String> fault) {
        if (!(root.get("loads") instanceof JsonArray declared)) {
            return;
        }
        Variables variables = Variables.of(root);
        List<String> seats = Variables.seatNames(root);
        for (int i = 0; i < declared.size(); i++) {
            if (!(declared.get(i) instanceof JsonObject load)) {
                continue;
            }
            String path = "$.loads[" + i + "]";
            if (load.get("size") instanceof JsonArray size) {
                for (int axis = 0; axis < size.size(); axis++) {
                    if (!(size.get(axis).getAsDouble() > 0.0)) {
                        fault.accept(path + ".size", "les côtés d'une charge sont strictement positifs");
                        break;
                    }
                }
            }
            if (load.get("command") instanceof JsonObject command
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
                            + " ne pèserait pas la même charge");
                } else if (variable.perSeat() && reading.seat() == Variables.Reading.READER) {
                    fault.accept(at, "variable par siège « " + variable.name() + " » : nommer son siège, var."
                            + variable.name() + ".<siège>");
                }
            }
        }
    }

    /**
     * {@return le niveau d'une charge que sa source commande, de 0 à 1} Sans source, 0 : la charge attend l'API. Une
     * valeur illisible ou non finie est ignorée et sa source rapportée : le niveau garde {@code previous}.
     *
     * @param load la charge
     * @param previous son niveau précédent
     * @param sources lit une source par son nom
     * @param ignored reçoit le nom de chaque source ignorée
     */
    public static double level(Load load, double previous, ToDoubleFunction<String> sources,
            Consumer<String> ignored) {
        if (load.command() == null) {
            return 0.0;
        }
        double value;
        try {
            value = sources.applyAsDouble(load.command().source()) * load.command().scale() + load.command().offset();
        } catch (IllegalArgumentException | IllegalStateException unreadable) {
            value = Double.NaN;
        }
        if (!Double.isFinite(value)) {
            ignored.accept(load.command().source());
            return previous;
        }
        return Math.max(0.0, Math.min(1.0, value));
    }

    /**
     * Le node d'une charge dans le corps qui le porte.
     *
     * @param body rang du corps dans {@code bodies} de la definition, comme le résumé de compilation le donne
     * @param translation la position du node dans ce corps
     * @param rotation sa rotation dans ce corps, {@code x, y, z, w}
     */
    public record Mount(int body, float[] translation, float[] rotation) {

        /** Copie les tableaux. */
        public Mount {
            translation = translation.clone();
            rotation = rotation.clone();
        }
    }

    /**
     * {@return le node de chaque charge dans son corps, dans l'ordre de la definition ; {@code null} pour une charge dont
     * le node n'a pas de corps (une échelle non uniforme l'en sépare)}
     *
     * @param root la definition compilée
     * @param nodes le node que le natif a résolu pour chaque référence de {@link DefinitionChecker#assetReferences}
     * @param anatomy les nodes de l'asset, avec leur corps et leur pose
     */
    public static List<Mount> mounts(JsonObject root, int[] nodes, dev.axion.asset.Anatomy anatomy) {
        int count = names(root).size();
        if (count == 0) {
            return List.of();
        }
        java.util.Map<String, Integer> byPath = new java.util.HashMap<>();
        List<DefinitionChecker.AssetReference> references = DefinitionChecker.assetReferences(root);
        for (int rank = 0; rank < references.size() && rank < nodes.length; rank++) {
            byPath.put(references.get(rank).path(), nodes[rank]);
        }
        List<Mount> mounts = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            Integer node = byPath.get("$.loads[" + i + "].node");
            int body = node == null || node < 0 || node >= anatomy.size() ? -1 : anatomy.body(node);
            mounts.add(body < 0 ? null : new Mount(body, anatomy.translation(node), anatomy.rotation(node)));
        }
        return java.util.Collections.unmodifiableList(mounts);
    }

    /**
     * {@return le centre d'une charge dans le repère de son corps} Le node, puis {@code niveau × shift} tourné par le
     * node : le godet qui se remplit monte son centre de masse.
     *
     * @param translation la position du node dans son corps
     * @param rotation sa rotation dans son corps, {@code x, y, z, w}
     * @param shift le déplacement au niveau 1, dans le repère du node
     * @param level le niveau, de 0 à 1
     */
    public static float[] center(float[] translation, float[] rotation, float[] shift, double level) {
        float[] moved = rotate(rotation, (float) (shift[0] * level), (float) (shift[1] * level),
                (float) (shift[2] * level));
        return new float[] {translation[0] + moved[0], translation[1] + moved[1], translation[2] + moved[2]};
    }

    /** {@return {@code v} tourné par le quaternion unitaire {@code q} = (x, y, z, w)} */
    static float[] rotate(float[] q, float x, float y, float z) {
        float qx = q[0];
        float qy = q[1];
        float qz = q[2];
        float qw = q[3];
        // t = 2 q×v ; v' = v + w t + q×t
        float tx = 2f * (qy * z - qz * y);
        float ty = 2f * (qz * x - qx * z);
        float tz = 2f * (qx * y - qy * x);
        return new float[] {
            x + qw * tx + (qy * tz - qz * ty),
            y + qw * ty + (qz * tx - qx * tz),
            z + qw * tz + (qx * ty - qy * tx)
        };
    }
}
