package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.ToDoubleFunction;

/**
 * Ce qui commande les pattes d'un marcheur (ADR-219 D3, D9) : les sources de {@code vehicle.legs.command}, ce qu'un
 * contrôleur demande d'un pied ou d'une allure, et la commande qui en sort — celle que le natif reçoit par {@code
 * SET_LEG_COMMAND}. Logique pure, sans Forge : le serveur et le client qui prédit calculent la même.
 *
 * <p>Ordre de préséance, grandeur par grandeur : un contrôleur (un pied imposé, une allure imposée), puis la source que la
 * definition nomme, puis rien — l'avance et le virage du conducteur, un pas de côté et une hauteur nuls, l'allure que le
 * moteur choisit.
 */
public final class LegCommands {

    /** Les grandeurs qu'une source commande, dans l'ordre où {@code command} les déclare. */
    public static final List<String> QUANTITIES = List.of("forward", "turn", "strafe", "height", "gait");

    private LegCommands() {}

    /**
     * Ce qu'une definition lit pour commander ses pattes.
     *
     * @param legs les noms des pattes, dans l'ordre de {@code list}
     * @param gaits les noms des allures, dans l'ordre de {@code gaits}
     * @param links la source de chaque grandeur de {@link #QUANTITIES} qu'elle commande, {@code null} sinon
     */
    public record Spec(List<String> legs, List<String> gaits, List<JointMotors.Link> links) {

        /** Une definition sans pattes. */
        public static final Spec NONE = new Spec(List.of(), List.of(), java.util.Arrays.asList(new JointMotors.Link[5]));

        /** Copie les listes ({@code links} peut porter des {@code null}). */
        public Spec {
            legs = List.copyOf(legs);
            gaits = List.copyOf(gaits);
            links = java.util.Collections.unmodifiableList(new ArrayList<>(links));
        }

        /** {@return vrai si la definition déclare des pattes} */
        public boolean declared() {
            return !legs.isEmpty();
        }

        /** {@return la source qui commande une grandeur de {@link LegCommands#QUANTITIES}, {@code null} sans} */
        public JointMotors.Link link(String quantity) {
            int rank = QUANTITIES.indexOf(quantity);
            return rank < 0 ? null : links.get(rank);
        }

        /** {@return vrai si une source commande l'une des grandeurs} */
        public boolean linked() {
            return links.stream().anyMatch(java.util.Objects::nonNull);
        }
    }

    /**
     * Ce qu'un contrôleur demande des pattes à un tick (ADR-219 D9).
     *
     * @param feet le point d'appui voulu de chaque patte nommée, en coordonnées du monde ; vide aucun
     * @param gait le nom de l'allure à tenir, {@code null} : la source, ou le moteur
     */
    public record Orders(Map<String, double[]> feet, String gait) {

        /** Aucune demande. */
        public static final Orders NONE = new Orders(Map.of(), null);

        /** Copie la table et ses points. */
        public Orders {
            Map<String, double[]> copy = new LinkedHashMap<>();
            feet.forEach((name, point) -> copy.put(name, point.clone()));
            feet = java.util.Collections.unmodifiableMap(copy);
        }

        /** {@return vrai si rien n'est demandé} */
        public boolean isEmpty() {
            return feet.isEmpty() && gait == null;
        }

        /** {@return les demandes de ce tick, puis celles qui les suivent : la dernière l'emporte, pied par pied} */
        public Orders then(Orders later) {
            if (later.isEmpty()) {
                return this;
            }
            Map<String, double[]> merged = new LinkedHashMap<>(feet);
            merged.putAll(later.feet);
            return new Orders(merged, later.gait != null ? later.gait : gait);
        }
    }

    /**
     * La commande d'un marcheur, telle que le natif la reçoit.
     *
     * @param forward l'avance voulue, dans [-1, 1], {@code NaN} : celle du conducteur
     * @param turn le virage voulu, dans [-1, 1], positif à droite, {@code NaN} : celui du conducteur
     * @param strafe le pas de côté, dans [-1, 1], positif à droite
     * @param height la hauteur du corps, dans [-1, 1]
     * @param gait le rang de l'allure à tenir, -1 : le moteur choisit
     * @param feet le point d'appui imposé de chaque patte ({@code x, y, z} du monde), {@code null} : libre ; à son rang
     */
    public record Command(float forward, float turn, float strafe, float height, int gait, double[][] feet) {

        /** Copie les points. */
        public Command {
            double[][] copy = new double[feet.length][];
            for (int i = 0; i < copy.length; i++) {
                copy[i] = feet[i] == null ? null : feet[i].clone();
            }
            feet = copy;
        }

        /** {@return la commande de repos d'un marcheur de {@code legs} pattes : rien que le conducteur ne dise} */
        public static Command rest(int legs) {
            return new Command(Float.NaN, Float.NaN, 0f, 0f, -1, new double[legs][]);
        }

        /** {@return vrai si l'avance est celle d'une source} */
        public boolean forwardCommanded() {
            return !Float.isNaN(forward);
        }

        /** {@return vrai si le virage est celui d'une source} */
        public boolean turnCommanded() {
            return !Float.isNaN(turn);
        }

        @Override
        public double[][] feet() {
            return feet.clone();
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Command c && Float.floatToIntBits(forward) == Float.floatToIntBits(c.forward)
                    && Float.floatToIntBits(turn) == Float.floatToIntBits(c.turn) && strafe == c.strafe
                    && height == c.height && gait == c.gait && Arrays.deepEquals(feet, c.feet);
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(Float.floatToIntBits(forward), Float.floatToIntBits(turn), strafe, height, gait,
                    Arrays.deepHashCode(feet));
        }

        @Override
        public String toString() {
            return "Command[forward=" + forward + ", turn=" + turn + ", strafe=" + strafe + ", height=" + height
                    + ", gait=" + gait + ", feet=" + Arrays.deepToString(feet) + "]";
        }
    }

    /**
     * {@return les noms des pattes d'une definition, dans l'ordre de {@code vehicle.legs.list} ; vide sans}
     *
     * @param root la definition
     */
    public static List<String> names(JsonObject root) {
        return namesOf(root, "list");
    }

    /**
     * {@return les noms des allures d'une definition, dans l'ordre de {@code vehicle.legs.gaits} ; vide sans}
     *
     * @param root la definition
     */
    public static List<String> gaitNames(JsonObject root) {
        return namesOf(root, "gaits");
    }

    private static List<String> namesOf(JsonObject root, String member) {
        JsonObject legs = VehicleSpec.legs(root);
        List<String> names = new ArrayList<>();
        if (legs != null && legs.get(member) instanceof JsonArray list) {
            for (JsonElement element : list) {
                names.add(element instanceof JsonObject entry && entry.get("name") instanceof JsonPrimitive name
                        && name.isString() ? name.getAsString() : null);
            }
        }
        return names;
    }

    /**
     * {@return ce que la definition lit pour commander ses pattes} {@link Spec#NONE} sans pattes.
     *
     * @param root la definition, déjà jugée
     */
    public static Spec of(JsonObject root) {
        JsonObject legs = VehicleSpec.legs(root);
        if (legs == null) {
            return Spec.NONE;
        }
        List<JointMotors.Link> links = new ArrayList<>();
        JsonObject command = legs.get("command") instanceof JsonObject declared ? declared : new JsonObject();
        for (String quantity : QUANTITIES) {
            if (command.get(quantity) instanceof JsonObject link && link.get("source") instanceof JsonPrimitive source) {
                links.add(new JointMotors.Link(source.getAsString(), number(link, "scale", 1.0),
                        number(link, "offset", 0.0)));
            } else {
                links.add(null);
            }
        }
        return new Spec(names(root), gaitNames(root), links);
    }

    private static double number(JsonObject object, String member, double fallback) {
        return object.get(member) instanceof JsonPrimitive value && value.isNumber() ? value.getAsDouble() : fallback;
    }

    /**
     * Juge ce qu'une commande de pattes doit au reste de la definition (ADR-219 D3) : une variable lue est répliquée — le
     * client qui prédit doit calculer la même — et, par siège, nommée avec son siège.
     *
     * @param root la definition
     * @param fault reçoit le chemin et le message de chaque faute
     */
    static void check(JsonObject root, BiConsumer<String, String> fault) {
        JsonObject legs = VehicleSpec.legs(root);
        if (legs == null || !(legs.get("command") instanceof JsonObject command)) {
            return;
        }
        Variables variables = Variables.of(root);
        List<String> seats = Variables.seatNames(root);
        for (String quantity : QUANTITIES) {
            if (!(command.get(quantity) instanceof JsonObject link)
                    || !(link.get("source") instanceof JsonPrimitive primitive)
                    || !primitive.getAsString().startsWith("var.")) {
                continue;
            }
            Variables.Reading reading = variables.resolve(primitive.getAsString().substring("var.".length()), seats);
            if (reading == null) {
                continue;
            }
            Variables.Variable variable = variables.get(reading.variable());
            String at = "$.vehicle.legs.command." + quantity + ".source";
            if (variable.replicate() == Variables.Replicate.NONE) {
                fault.accept(at, "variable « " + variable.name() + " » non répliquée (replicate: none) : un client ne"
                        + " pourrait pas calculer la même commande");
            } else if (variable.perSeat() && reading.seat() == Variables.Reading.READER) {
                fault.accept(at, "variable par siège « " + variable.name() + " » : nommer son siège, var."
                        + variable.name() + ".<siège>");
            }
        }
    }

    /**
     * {@return la commande d'un marcheur à cet instant} Pour chaque grandeur, un contrôleur d'abord, puis la source de la
     * definition, sinon rien : l'avance et le virage du conducteur (NaN), 0, 0, l'allure du moteur (-1). Une source illisible ou non
     * finie est ignorée, sa source rapportée : la grandeur garde sa valeur de {@code previous}. Une demande de contrôleur
     * que la definition ne comprend pas — pied ou allure inconnus — est ignorée ; {@link #refusal} la dit au contrôleur.
     *
     * @param spec ce que la definition lit
     * @param previous la commande du tick d'avant ; {@code null} : le repos
     * @param orders ce que les contrôleurs ont demandé à ce tick
     * @param sources construit le lecteur des sources, à la première lecture
     * @param ignored reçoit le nom de chaque source ignorée
     */
    public static Command command(Spec spec, Command previous, Orders orders,
            Supplier<ToDoubleFunction<String>> sources, Consumer<String> ignored) {
        int count = spec.legs().size();
        Command before = previous != null && previous.feet().length == count ? previous : Command.rest(count);
        ToDoubleFunction<String> read = null;
        float[] values = {before.forward(), before.turn(), before.strafe(), before.height()};
        float[] defaults = {Float.NaN, Float.NaN, 0f, 0f};
        for (int rank = 0; rank < 4; rank++) {
            JointMotors.Link link = spec.links().get(rank);
            if (link == null) {
                values[rank] = defaults[rank];
                continue;
            }
            if (read == null) {
                read = sources.get();
            }
            Double value = read(link, read, ignored);
            if (value != null) {
                values[rank] = (float) Math.max(-1.0, Math.min(1.0, value));
            }
        }
        int gait = before.gait();
        JointMotors.Link link = spec.links().get(4);
        if (link == null) {
            gait = -1;
        } else {
            if (read == null) {
                read = sources.get();
            }
            Double value = read(link, read, ignored);
            if (value != null) {
                long rank = Math.round(value);
                gait = rank >= 0 && rank < spec.gaits().size() ? (int) rank : -1;
            }
        }
        if (orders.gait() != null) {
            int rank = spec.gaits().indexOf(orders.gait());
            if (rank >= 0) {
                gait = rank;
            }
        }
        double[][] feet = new double[count][];
        for (Map.Entry<String, double[]> order : orders.feet().entrySet()) {
            int rank = spec.legs().indexOf(order.getKey());
            double[] point = order.getValue();
            if (rank >= 0 && point.length == 3 && Double.isFinite(point[0]) && Double.isFinite(point[1])
                    && Double.isFinite(point[2])) {
                feet[rank] = point;
            }
        }
        return new Command(values[0], values[1], values[2], values[3], gait, feet);
    }

    /** {@return ce que lit un lien, à son échelle ; {@code null}, sa source rapportée, sans valeur finie} */
    private static Double read(JointMotors.Link link, ToDoubleFunction<String> sources, Consumer<String> ignored) {
        double value;
        try {
            value = sources.applyAsDouble(link.source()) * link.scale() + link.offset();
        } catch (IllegalArgumentException | IllegalStateException unreadable) {
            value = Double.NaN;
        }
        if (Double.isFinite(value)) {
            return value;
        }
        ignored.accept(link.source());
        return null;
    }

    /**
     * {@return ce qu'une definition de marcheur permet sans le vouloir, en avertissements pour le journal ; vide sans
     * pattes} Deux cas : un marcheur sur deux pieds ou moins sans {@code balance}, qui ne tiendra pas debout ; une piste
     * procédurale ou une animation qui vise un node d'une chaîne de patte, dont le moteur pose lui-même la rotation.
     *
     * @param root la definition, déjà jugée
     */
    public static List<String> warnings(JsonObject root) {
        JsonObject legs = VehicleSpec.legs(root);
        if (legs == null || !(legs.get("list") instanceof JsonArray list)) {
            return List.of();
        }
        List<String> warnings = new ArrayList<>();
        if (list.size() <= 2 && !legs.has("balance")) {
            warnings.add("vehicle.legs : " + (list.size() == 1 ? "une patte" : "deux pattes") + " sans « balance » —"
                    + " sans équilibre le marcheur ne tient pas debout et tombe");
        }
        Map<String, String> chained = new LinkedHashMap<>();
        for (JsonElement leg : list) {
            if (leg instanceof JsonObject entry && entry.get("chain") instanceof JsonArray chain) {
                String name = entry.get("name") instanceof JsonPrimitive text ? text.getAsString() : "?";
                for (JsonElement node : chain) {
                    if (node instanceof JsonPrimitive text && text.isString()) {
                        chained.putIfAbsent(text.getAsString(), name);
                    }
                }
            }
        }
        if (root.get("procedural") instanceof JsonArray tracks) {
            for (int i = 0; i < tracks.size(); i++) {
                if (tracks.get(i) instanceof JsonObject track && track.get("node") instanceof JsonPrimitive node
                        && chained.containsKey(node.getAsString())
                        && track.get("channel") instanceof JsonPrimitive channel
                        && (channel.getAsString().equals("rotation") || channel.getAsString().equals("translation"))) {
                    warnings.add("$.procedural[" + i + "] : le node « " + node.getAsString() + " » est dans la chaîne de la"
                            + " patte « " + chained.get(node.getAsString()) + " » : le moteur y pose la "
                            + channel.getAsString() + ", la piste y est écrasée");
                }
            }
        }
        if (root.get("animations") instanceof JsonObject clips) {
            for (Map.Entry<String, JsonElement> clip : clips.entrySet()) {
                if (clip.getValue() instanceof JsonObject animation && animation.get("mask") instanceof JsonArray mask) {
                    for (JsonElement node : mask) {
                        if (node instanceof JsonPrimitive text && chained.containsKey(text.getAsString())) {
                            warnings.add("$.animations." + clip.getKey() + ".mask : le node « " + text.getAsString()
                                    + " » est dans la chaîne de la patte « " + chained.get(text.getAsString())
                                    + " » : le moteur y pose la rotation, l'animation y est écrasée");
                        }
                    }
                }
            }
        }
        return warnings;
    }

    /**
     * {@return ce qui interdit la demande d'un contrôleur ; {@code null} si rien}
     *
     * @param spec ce que la definition lit
     * @param foot le nom de la patte dont on impose le pied, {@code null} si la demande est une allure
     * @param point le point d'appui voulu, {@code null} pour une allure
     * @param gait le nom de l'allure, {@code null} pour un pied
     */
    public static String refusal(Spec spec, String foot, double[] point, String gait) {
        if (!spec.declared()) {
            return "ce véhicule n'a pas de pattes";
        }
        if (foot != null) {
            if (!spec.legs().contains(foot)) {
                return "pas de patte « " + foot + " » dans ce véhicule";
            }
            if (point == null || point.length != 3 || !Double.isFinite(point[0]) || !Double.isFinite(point[1])
                    || !Double.isFinite(point[2])) {
                return "le point d'appui d'une patte est trois nombres finis";
            }
        }
        if (gait != null && !spec.gaits().contains(gait)) {
            return "pas d'allure « " + gait + " » dans ce véhicule";
        }
        return null;
    }
}
