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
 * Les roues escamotables d'une definition (CAP-100, ADR-228) : le bloc {@code retract} d'une roue dit comment sa jambe se
 * range — elle tourne de {@code angle} autour de {@code axis} à la charnière {@code node}, glisse de {@code offset}, ou les
 * deux —, en combien de temps, et quelle source la commande, de 0 (sortie) à 1 (rangée). {@code under_load} dit ce qu'elle
 * fait quand le véhicule porte sur ses roues : {@code hold}, elle attend pour se ranger ; {@code fold}, elle se replie sous
 * la charge. Logique pure, sans Forge : le serveur et le client qui prédit calculent la même commande.
 */
public final class Retracts {

    /** La plus petite durée d'une course, en secondes : un tick ; le miroir de {@code Retract::MIN_TIME}. */
    public static final double MIN_TIME = 0.05;

    /** La plus grande durée d'une course, en secondes ; le miroir de {@code Retract::MAX_TIME}. */
    public static final double MAX_TIME = 600.0;

    /** La plus grande coordonnée d'un glissement, en blocs ; le miroir de {@code Retract::MAX_LENGTH}. */
    public static final double MAX_LENGTH = 1024.0;

    /** La plus petite norme d'un axe ; le miroir de {@code Retract::MIN_AXIS}. */
    static final double MIN_AXIS = 1e-3;

    /** Ce que fait une roue qui doit se ranger quand le véhicule porte sur ses roues. */
    public static final List<String> UNDER_LOAD = List.of("hold", "fold");

    /** Les nombres d'un escamotage dans {@link #flatten}. */
    private static final int FLAT = 13;

    private Retracts() {}

    /**
     * L'escamotage d'une roue, tel qu'il part au natif ({@code WheelRetractEntry}), dans le repère du corps qui la porte.
     *
     * @param wheel le rang de la roue dans {@code wheels}
     * @param pivot la charnière de la jambe, en blocs
     * @param axis l'axe de rotation, non normé
     * @param angle l'angle de la course entière, en radians, signé
     * @param offset le glissement de la course entière, en blocs
     * @param time la durée de la course entière, en secondes
     * @param underLoad vrai si la roue se range même quand le véhicule porte sur ses roues
     */
    public record Retract(int wheel, float[] pivot, float[] axis, float angle, float[] offset, float time,
            boolean underLoad) {

        /** Copie les vecteurs. */
        public Retract {
            pivot = pivot.clone();
            axis = axis.clone();
            offset = offset.clone();
        }
    }

    /** {@return le bloc {@code retract} d'une roue, {@code null} si elle ne s'escamote pas} */
    private static JsonObject declared(JsonElement wheel) {
        return wheel instanceof JsonObject object && object.get("retract") instanceof JsonObject retract ? retract : null;
    }

    private static JsonArray wheels(JsonObject root) {
        return root.get("wheels") instanceof JsonArray list ? list : new JsonArray();
    }

    /**
     * {@return ce qui commande l'escamotage de chaque roue, dans l'ordre de {@code wheels} ; {@code null} pour une roue qui
     * ne s'escamote pas, et liste vide si aucune ne s'escamote}
     *
     * @param root la definition, déjà jugée
     */
    public static List<JointMotors.Link> commands(JsonObject root) {
        List<JointMotors.Link> links = new ArrayList<>();
        boolean any = false;
        for (JsonElement wheel : wheels(root)) {
            JsonObject retract = declared(wheel);
            JointMotors.Link link = null;
            if (retract != null && retract.get("command") instanceof JsonObject command) {
                link = new JointMotors.Link(command.get("source").getAsString(), number(command, "scale", 1.0),
                        number(command, "offset", 0.0));
                any = true;
            }
            links.add(link);
        }
        return any ? java.util.Collections.unmodifiableList(links) : List.of();
    }

    /**
     * {@return l'escamotage de chaque roue qui en déclare un, dans l'ordre de la definition} La charnière et les vecteurs
     * passent du repère de leur node à celui de son corps. Une charnière que porte un autre corps que la roue n'a pas de
     * sens — la roue suit son corps — : la roue ne s'escamote pas, et {@code fault} le reçoit.
     *
     * @param root la definition compilée
     * @param nodes le node que le natif a résolu pour chaque référence de {@link DefinitionChecker#assetReferences}
     * @param anatomy les nodes de l'asset, avec leur corps et leur pose
     * @param fault reçoit le chemin et le message de chaque roue écartée
     */
    public static List<Retract> of(JsonObject root, int[] nodes, dev.axion.asset.Anatomy anatomy,
            BiConsumer<String, String> fault) {
        if (commands(root).isEmpty()) {
            return List.of();
        }
        java.util.Map<String, Integer> byPath = new java.util.HashMap<>();
        List<DefinitionChecker.AssetReference> references = DefinitionChecker.assetReferences(root);
        for (int rank = 0; rank < references.size() && rank < nodes.length; rank++) {
            byPath.put(references.get(rank).path(), nodes[rank]);
        }
        List<Retract> out = new ArrayList<>();
        JsonArray wheels = wheels(root);
        for (int rank = 0; rank < wheels.size(); rank++) {
            JsonObject retract = declared(wheels.get(rank));
            if (retract == null) {
                continue;
            }
            String path = "$.wheels[" + rank + "]";
            Loads.Mount wheel = mount(byPath.get(path + ".node"), anatomy);
            Loads.Mount hinge = retract.has("node") ? mount(byPath.get(path + ".retract.node"), anatomy) : wheel;
            if (wheel == null || hinge == null || wheel.body() != hinge.body()) {
                fault.accept(path + ".retract.node", "la charnière n'est pas portée par le corps de la roue : la roue ne"
                        + " s'escamote pas");
                continue;
            }
            float[] axis = vector(retract.get("axis"), new float[] {1f, 0f, 0f});
            float[] offset = vector(retract.get("offset"), new float[3]);
            out.add(new Retract(rank, hinge.translation(), Loads.rotate(hinge.rotation(), axis[0], axis[1], axis[2]),
                    (float) number(retract, "angle", 0.0),
                    Loads.rotate(hinge.rotation(), offset[0], offset[1], offset[2]), (float) number(retract, "time", 1.0),
                    retract.get("under_load") instanceof JsonPrimitive load && "fold".equals(load.getAsString())));
        }
        return List.copyOf(out);
    }

    private static Loads.Mount mount(Integer node, dev.axion.asset.Anatomy anatomy) {
        int body = node == null || node < 0 || node >= anatomy.size() ? -1 : anatomy.body(node);
        return body < 0 ? null : new Loads.Mount(body, anatomy.translation(node), anatomy.rotation(node));
    }

    /** {@return les escamotages à plat, pour juger d'un changement} */
    public static float[] flatten(List<Retract> retracts) {
        float[] flat = new float[retracts.size() * FLAT];
        int at = 0;
        for (Retract retract : retracts) {
            flat[at++] = retract.wheel();
            for (int i = 0; i < 3; i++) {
                flat[at++] = retract.pivot()[i];
                flat[at++] = retract.axis()[i];
                flat[at++] = retract.offset()[i];
            }
            flat[at++] = retract.angle();
            flat[at++] = retract.time();
            flat[at++] = retract.underLoad() ? 1f : 0f;
        }
        return flat;
    }

    /**
     * {@return la commande de chaque roue à cet instant, dans [0 ; 1], dans l'ordre de {@code links}} 0 pour une roue qui ne
     * s'escamote pas. Une valeur illisible ou non finie est ignorée et sa source rapportée : la roue garde sa commande
     * précédente.
     *
     * @param links ce qui commande chaque roue ({@link #commands(JsonObject)})
     * @param previous leurs commandes précédentes, ou {@code null} : chacune part de 0
     * @param sources construit le lecteur des sources
     * @param ignored reçoit le nom de chaque source ignorée
     */
    public static float[] commands(List<JointMotors.Link> links, float[] previous,
            java.util.function.Supplier<ToDoubleFunction<String>> sources, Consumer<String> ignored) {
        float[] commands = new float[links.size()];
        ToDoubleFunction<String> read = null;
        for (int i = 0; i < commands.length; i++) {
            JointMotors.Link link = links.get(i);
            if (link == null) {
                continue;
            }
            if (read == null) {
                read = sources.get();
            }
            double value;
            try {
                value = read.applyAsDouble(link.source()) * link.scale() + link.offset();
            } catch (IllegalArgumentException | IllegalStateException unreadable) {
                value = Double.NaN;
            }
            if (Double.isFinite(value)) {
                commands[i] = (float) Math.max(0.0, Math.min(1.0, value));
            } else {
                ignored.accept(link.source());
                commands[i] = previous != null && previous.length == commands.length ? previous[i] : 0f;
            }
        }
        return commands;
    }

    /**
     * Juge ce que la forme ne dit pas (CAP-100) : une commande déclarée ; une course qui déplace la roue ; un axe de norme au
     * moins {@link #MIN_AXIS} ; une charnière nommée pour une jambe qui tourne ; un glissement borné ; une variable lue comme
     * commande est répliquée, et par siège, nommée avec son siège — le client qui prédit doit poser la même.
     *
     * @param root la definition
     * @param fault reçoit le chemin et le message de chaque faute
     */
    static void check(JsonObject root, BiConsumer<String, String> fault) {
        JsonArray wheels = wheels(root);
        Variables variables = Variables.of(root);
        List<String> seats = Variables.seatNames(root);
        for (int i = 0; i < wheels.size(); i++) {
            JsonObject retract = declared(wheels.get(i));
            if (retract == null) {
                continue;
            }
            String path = "$.wheels[" + i + "].retract";
            double angle = number(retract, "angle", 0.0);
            float[] offset = vector(retract.get("offset"), new float[3]);
            if (angle == 0.0 && offset[0] == 0f && offset[1] == 0f && offset[2] == 0f) {
                fault.accept(path, "ni angle ni offset : rien ne range la roue");
            }
            if (angle != 0.0 && !retract.has("node")) {
                fault.accept(path + ".node", "attendu la charnière d'une jambe qui tourne (angle)");
            }
            for (float value : offset) {
                if (!(Math.abs(value) <= MAX_LENGTH)) {
                    fault.accept(path + ".offset", "un glissement d'au plus " + MAX_LENGTH + " blocs");
                    break;
                }
            }
            float[] axis = vector(retract.get("axis"), new float[] {1f, 0f, 0f});
            double norm = Math.sqrt((double) axis[0] * axis[0] + (double) axis[1] * axis[1] + (double) axis[2] * axis[2]);
            if (!(norm >= MIN_AXIS) || !Double.isFinite((float) (norm * norm))) {
                fault.accept(path + ".axis", "un axe de norme au moins " + MIN_AXIS);
            }
            if (!(retract.get("command") instanceof JsonObject command)) {
                fault.accept(path + ".command", "attendu : ce qui range la roue, de 0 (sortie) à 1 (rangée)");
                continue;
            }
            if (command.get("source") instanceof JsonPrimitive primitive && primitive.getAsString().startsWith("var.")) {
                Variables.Reading reading = variables.resolve(primitive.getAsString().substring("var.".length()), seats);
                if (reading == null) {
                    continue;
                }
                Variables.Variable variable = variables.get(reading.variable());
                String at = path + ".command.source";
                if (variable.replicate() == Variables.Replicate.NONE) {
                    fault.accept(at, "variable « " + variable.name() + " » non répliquée (replicate: none) : un client"
                            + " ne rangerait pas la même roue");
                } else if (variable.perSeat() && reading.seat() == Variables.Reading.READER) {
                    fault.accept(at, "variable par siège « " + variable.name() + " » : nommer son siège, var."
                            + variable.name() + ".<siège>");
                }
            }
        }
    }

    private static double number(JsonObject object, String key, double fallback) {
        return object.get(key) instanceof JsonPrimitive value ? value.getAsDouble() : fallback;
    }

    private static float[] vector(JsonElement element, float[] fallback) {
        if (!(element instanceof JsonArray array) || array.size() != 3) {
            return fallback;
        }
        return new float[] {array.get(0).getAsFloat(), array.get(1).getAsFloat(), array.get(2).getAsFloat()};
    }
}
