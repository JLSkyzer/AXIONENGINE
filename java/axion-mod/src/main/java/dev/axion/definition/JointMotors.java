package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.axion.api.assembly.JointCommand;
import dev.axion.api.assembly.JointResult;
import dev.axion.api.assembly.Parameters;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.ToDoubleFunction;

/**
 * Les moteurs de joints commandés d'une definition (CAP-77, ADR-216 D1, D2) : ceux qui déclarent {@code max_force} et
 * {@code max_speed}, leurs bornes, ce qui les commande — contrôleur, API, source, definition, dans cet ordre et grandeur
 * par grandeur — et la consigne qui en sort. Logique pure, sans Forge : le serveur et le client qui prédit calculent la
 * même.
 */
public final class JointMotors {

    private JointMotors() {}

    /**
     * Une source qui commande une grandeur.
     *
     * @param source nom A.4 ou d'un addon
     * @param scale facteur de ce qu'elle lit
     * @param offset ajouté après le facteur
     */
    public record Link(String source, double scale, double offset) {}

    /**
     * Un moteur commandé.
     *
     * @param joint rang de son joint dans la definition
     * @param name nom de son joint
     * @param servo vrai pour un servo en position, faux pour un moteur en vitesse
     * @param wraps vrai pour une rotation sans limites : sa cible vit dans ]−π ; π]
     * @param minimum borne basse de la cible
     * @param maximum borne haute de la cible
     * @param target cible déclarée ; 0 pour un moteur en vitesse
     * @param speed vitesse déclarée d'un moteur en vitesse ; {@code maxSpeed} pour la rampe d'un servo
     * @param maxSpeed vitesse maximale déclarée
     * @param maxForce force ou couple maximal déclaré
     * @param targetLink ce qui commande la cible, ou {@code null}
     * @param speedLink ce qui commande la vitesse, ou {@code null}
     * @param forceLink ce qui commande la force, ou {@code null}
     * @param follows vrai si sa vitesse déclarée est son maximum, et le suit quand l'instance le règle : un servo, ou un
     *     moteur en vitesse sans {@code speed}
     */
    public record Motor(int joint, String name, boolean servo, boolean wraps, double minimum, double maximum,
            double target, double speed, double maxSpeed, double maxForce, Link targetLink, Link speedLink,
            Link forceLink, boolean follows) {

        /** {@return vrai si une source commande l'une de ses grandeurs} */
        public boolean linked() {
            return targetLink != null || speedLink != null || forceLink != null;
        }
    }

    /**
     * La consigne d'un moteur, telle que le natif la reçoit ({@code SET_JOINT_MOTORS}).
     *
     * @param joint rang du joint
     * @param target cible d'un servo, en radians ou en blocs
     * @param speed vitesse d'un moteur, ou de la rampe d'un servo
     * @param maxForce force ou couple maximal
     */
    public record Order(int joint, float target, float speed, float maxForce) {}

    /**
     * Les joints d'une definition tels qu'une commande les juge.
     *
     * @param names les noms des joints, dans l'ordre de la definition
     * @param motors les moteurs commandables, par nom de joint
     * @param followers les joints qui en suivent un autre par un couplage
     */
    public record Table(List<String> names, Map<String, Motor> motors, Set<String> followers) {

        /** Copie les collections. */
        public Table {
            names = List.copyOf(names);
            motors = Map.copyOf(motors);
            followers = Set.copyOf(followers);
        }

        /** Une definition sans joint. */
        public static final Table EMPTY = new Table(List.of(), Map.of(), Set.of());

        /**
         * {@return la table d'une definition acceptée}
         *
         * @param root la definition
         */
        public static Table of(JsonObject root) {
            if (!(root.get("joints") instanceof JsonArray joints)) {
                return EMPTY;
            }
            List<String> names = new ArrayList<>();
            java.util.Set<String> followers = new java.util.HashSet<>();
            for (JsonElement element : joints) {
                if (element instanceof JsonObject joint && joint.get("name") instanceof JsonPrimitive name) {
                    names.add(name.getAsString());
                    if (follows(root, name.getAsString())) {
                        followers.add(name.getAsString());
                    }
                }
            }
            Map<String, Motor> motors = new LinkedHashMap<>();
            JointMotors.of(root).forEach(motor -> motors.putIfAbsent(motor.name(), motor));
            return new Table(names, motors, followers);
        }

        /**
         * {@return ce qui interdit de commander ce joint ainsi, quel que soit son état ; {@code null} si rien} Les bornes
         * et la rupture ne s'y jugent pas : la sortie d'un contrôleur, signal continu, se borne.
         *
         * @param name nom du joint
         * @param command la commande
         */
        public JointResult refusal(String name, JointCommand command) {
            JointResult refused = holding(name);
            if (refused != null) {
                return refused;
            }
            if (!finite(command.target()) || !finite(command.speed()) || !finite(command.maxForce())) {
                return JointResult.NOT_FINITE;
            }
            return command.target().isPresent() && !motors.get(name).servo() ? JointResult.NOT_A_SERVO : null;
        }

        /**
         * {@return ce qui interdit de tenir une commande sur ce joint ; {@code null} si rien}
         *
         * @param name nom du joint
         */
        public JointResult holding(String name) {
            if (!names.contains(name)) {
                return JointResult.UNKNOWN_JOINT;
            }
            if (!motors.containsKey(name)) {
                return JointResult.NOT_COMMANDABLE;
            }
            return followers.contains(name) ? JointResult.COUPLED_FOLLOWER : null;
        }

        /**
         * {@return ce que devient une commande explicite de l'API} Hors des bornes de l'instance, elle est refusée, jamais
         * tronquée ; {@link JointResult#APPLIED} sinon.
         *
         * @param name nom du joint
         * @param command la commande
         * @param broken le joint est rompu
         * @param parameters la valeur d'un paramètre de l'instance, {@code NaN} s'il n'existe pas
         */
        public JointResult judge(String name, JointCommand command, boolean broken,
                ToDoubleFunction<String> parameters) {
            JointResult refused = refusal(name, command);
            if (refused != null) {
                return refused;
            }
            if (broken) {
                return JointResult.BROKEN;
            }
            Motor motor = motors.get(name);
            double maxSpeed = bound(parameters, Parameters.jointMaxSpeed(name), motor.maxSpeed());
            double maxForce = bound(parameters, Parameters.jointMaxForce(name), motor.maxForce());
            double slowest = motor.servo() ? 0.0 : -maxSpeed;
            boolean within = (command.target().isEmpty() || reachable(motor, command.target().getAsDouble()))
                    && (command.speed().isEmpty() || within(command.speed().getAsDouble(), slowest, maxSpeed))
                    && (command.maxForce().isEmpty() || within(command.maxForce().getAsDouble(), 0.0, maxForce));
            return within ? JointResult.APPLIED : JointResult.OUT_OF_BOUNDS;
        }

        private static boolean finite(OptionalDouble value) {
            return value.isEmpty() || Double.isFinite(value.getAsDouble());
        }

        /** Une rotation sans limites atteint tout angle ; sinon la cible tient dans les limites et dans un flottant. */
        private static boolean reachable(Motor motor, double target) {
            return motor.wraps() || within(target, Math.max(motor.minimum(), -Float.MAX_VALUE),
                    Math.min(motor.maximum(), Float.MAX_VALUE));
        }

        private static boolean within(double value, double minimum, double maximum) {
            return value >= minimum && value <= maximum;
        }
    }

    /**
     * {@return les moteurs commandés d'une definition, dans l'ordre de ses joints}
     *
     * @param root la definition, déjà jugée
     */
    public static List<Motor> of(JsonObject root) {
        List<Motor> motors = new ArrayList<>();
        if (!(root.get("joints") instanceof JsonArray joints)) {
            return List.of();
        }
        for (int rank = 0; rank < joints.size(); rank++) {
            if (!(joints.get(rank) instanceof JsonObject joint)
                    || !(joint.get("motor") instanceof JsonObject motor)
                    || !motor.has("max_speed") || !motor.has("max_force")) {
                continue;
            }
            boolean servo = motor.has("target");
            boolean limited = joint.get("limits") instanceof JsonArray;
            double minimum = Double.NEGATIVE_INFINITY;
            double maximum = Double.POSITIVE_INFINITY;
            if (limited) {
                JsonArray limits = joint.getAsJsonArray("limits");
                minimum = limits.get(0).getAsDouble();
                maximum = limits.get(1).getAsDouble();
            }
            boolean wraps = !limited && joint.get("type") instanceof JsonPrimitive type
                    && "revolute".equals(type.getAsString());
            double maxSpeed = motor.get("max_speed").getAsDouble();
            boolean follows = servo || !motor.has("speed");
            JsonObject command = motor.get("command") instanceof JsonObject declared ? declared : new JsonObject();
            motors.add(new Motor(rank,
                    joint.get("name") instanceof JsonPrimitive name ? name.getAsString() : "",
                    servo, wraps, minimum, maximum,
                    servo ? motor.get("target").getAsDouble() : 0.0,
                    follows ? maxSpeed : motor.get("speed").getAsDouble(),
                    maxSpeed,
                    motor.get("max_force").getAsDouble(),
                    link(command.get("target")), link(command.get("speed")), link(command.get("max_force")),
                    follows));
        }
        return List.copyOf(motors);
    }

    private static Link link(JsonElement element) {
        if (!(element instanceof JsonObject link)) {
            return null;
        }
        return new Link(link.get("source").getAsString(),
                link.get("scale") instanceof JsonPrimitive scale ? scale.getAsDouble() : 1.0,
                link.get("offset") instanceof JsonPrimitive offset ? offset.getAsDouble() : 0.0);
    }

    /**
     * Ajoute les paramètres d'instance de chaque moteur commandé (ADR-216 D4) : {@code joint.<nom>.max_force} et
     * {@code joint.<nom>.max_speed}, à la base que la definition déclare.
     *
     * @param root la definition
     * @param found la table en construction
     */
    static void parameters(JsonObject root, List<Tuning.Parameter> found) {
        for (Motor motor : of(root)) {
            boolean slides = root.getAsJsonArray("joints").get(motor.joint()).getAsJsonObject()
                    .get("type") instanceof JsonPrimitive type && "prismatic".equals(type.getAsString());
            found.add(parameter(Parameters.jointMaxForce(motor.name()), slides ? "N" : "N·m", motor.maxForce()));
            found.add(parameter(Parameters.jointMaxSpeed(motor.name()), slides ? "m/s" : "rad/s", motor.maxSpeed()));
        }
    }

    private static Tuning.Parameter parameter(String name, String unit, double base) {
        return new Tuning.Parameter(name, unit, base,
                new Parameters.Range(0.0, true, Float.MAX_VALUE, true), Tuning.unbounded());
    }

    /**
     * {@return la consigne que la definition déclare : celle d'un moteur que rien ne commande encore}
     *
     * @param motor le moteur
     */
    public static Order initial(Motor motor) {
        return new Order(motor.joint(), (float) motor.target(), (float) motor.speed(), (float) motor.maxForce());
    }

    /**
     * {@return la consigne d'un moteur à cet instant} Grandeur par grandeur : ce qu'un contrôleur commande, sinon l'API,
     * sinon sa source, sinon la valeur déclarée ; le tout borné aux maximums de l'instance et aux limites du joint. Une
     * source recouverte ne se lit pas. Une valeur illisible ou non finie est ignorée et sa source rapportée : la
     * grandeur garde celle de {@code previous}.
     *
     * @param motor le moteur
     * @param previous sa consigne précédente
     * @param maxForce la force maximale de l'instance
     * @param maxSpeed la vitesse maximale de l'instance
     * @param api la commande que l'API tient, ou {@code null}
     * @param controller celle des contrôleurs pour ce tick, ou {@code null}
     * @param sources lit une source par son nom
     * @param ignored reçoit le nom de chaque source ignorée
     */
    public static Order resolve(Motor motor, Order previous, double maxForce, double maxSpeed, JointCommand api,
            JointCommand controller, ToDoubleFunction<String> sources, Consumer<String> ignored) {
        float target = (float) motor.target();
        if (motor.servo()) {
            Double wanted = wanted(commanded(controller, api, JointCommand::target), motor.targetLink(),
                    previous.target(), sources, ignored);
            target = wanted == null ? target : target(motor, wanted);
        }
        Double speed = wanted(commanded(controller, api, JointCommand::speed), motor.speedLink(), previous.speed(),
                sources, ignored);
        Double force = wanted(commanded(controller, api, JointCommand::maxForce), motor.forceLink(),
                previous.maxForce(), sources, ignored);
        double declared = motor.follows() ? maxSpeed : motor.speed();
        return new Order(motor.joint(), target,
                (float) clamp(speed == null ? declared : speed, motor.servo() ? 0.0 : -maxSpeed, maxSpeed),
                (float) clamp(force == null ? maxForce : force, 0.0, maxForce));
    }

    /** {@return ce qu'un contrôleur, sinon l'API, commande d'une grandeur ; {@code null} sans} */
    private static Double commanded(JointCommand controller, JointCommand api,
            Function<JointCommand, OptionalDouble> quantity) {
        for (JointCommand command : new JointCommand[] {controller, api}) {
            if (command != null && quantity.apply(command).isPresent()) {
                return quantity.apply(command).getAsDouble();
            }
        }
        return null;
    }

    /** {@return la grandeur commandée, sinon celle de sa source, sinon {@code null} : la valeur déclarée} */
    private static Double wanted(Double commanded, Link link, float previous, ToDoubleFunction<String> sources,
            Consumer<String> ignored) {
        if (commanded != null || link == null) {
            return commanded;
        }
        Double value = read(link, sources, ignored);
        return value == null ? (double) previous : value;
    }

    /**
     * {@return la consigne de chaque moteur commandé d'une assembly à cet instant, dans l'ordre de {@code motors}}
     *
     * @param motors ses moteurs commandés
     * @param previous leurs consignes précédentes, ou {@code null} : un corps neuf, qui part de la definition
     * @param parameters la valeur d'un paramètre de l'instance, {@code NaN} s'il n'existe pas
     * @param api les commandes que l'API tient, par nom de joint
     * @param controllers les commandes des contrôleurs pour ce tick, par nom de joint
     * @param sources construit le lecteur des sources, à la première lecture
     * @param ignored reçoit le nom de chaque source ignorée
     */
    public static Order[] orders(List<Motor> motors, Order[] previous, ToDoubleFunction<String> parameters,
            Map<String, JointCommand> api, Map<String, JointCommand> controllers,
            Supplier<ToDoubleFunction<String>> sources, Consumer<String> ignored) {
        boolean fresh = previous == null || previous.length != motors.size();
        ToDoubleFunction<String> lazy = new ToDoubleFunction<>() {
            private ToDoubleFunction<String> read;

            @Override
            public double applyAsDouble(String name) {
                if (read == null) {
                    read = sources.get();
                }
                return read.applyAsDouble(name);
            }
        };
        Order[] orders = new Order[motors.size()];
        for (int i = 0; i < orders.length; i++) {
            Motor motor = motors.get(i);
            orders[i] = resolve(motor, fresh ? initial(motor) : previous[i],
                    bound(parameters, Parameters.jointMaxForce(motor.name()), motor.maxForce()),
                    bound(parameters, Parameters.jointMaxSpeed(motor.name()), motor.maxSpeed()),
                    api.get(motor.name()), controllers.get(motor.name()), lazy, ignored);
        }
        return orders;
    }

    /** {@return le maximum de l'instance : son paramètre s'il existe, sinon ce que la definition déclare} */
    private static double bound(ToDoubleFunction<String> parameters, String name, double declared) {
        double value = parameters.applyAsDouble(name);
        return Double.isFinite(value) ? Math.max(0.0, value) : declared;
    }

    /** {@return ce que lit un lien, à son échelle ; {@code null}, sa source rapportée, sans valeur finie} */
    private static Double read(Link link, ToDoubleFunction<String> sources, Consumer<String> ignored) {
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
     * {@return la cible qu'une valeur finie commande à un servo} Bornée à ses limites ; ramenée dans ]−π ; π] pour une
     * rotation sans limites.
     *
     * @param motor le servo
     * @param value la valeur finie demandée
     */
    public static float target(Motor motor, double value) {
        if (motor.wraps()) {
            double turned = Math.IEEEremainder(value, 2.0 * Math.PI);
            return (float) (turned <= -Math.PI ? Math.PI : turned);
        }
        return (float) clamp(value, Math.max(motor.minimum(), -Float.MAX_VALUE),
                Math.min(motor.maximum(), Float.MAX_VALUE));
    }

    private static double clamp(double value, double minimum, double maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    /**
     * Juge ce que les moteurs commandés doivent au reste de la definition (ADR-216 D2, D3) : on commande le joint qui
     * mène un couplage, pas celui qui le suit ; une variable lue comme consigne est répliquée — le client qui prédit
     * doit calculer la même — et, par siège, nommée avec son siège.
     *
     * @param root la definition
     * @param fault reçoit le chemin et le message de chaque faute
     */
    static void check(JsonObject root, BiConsumer<String, String> fault) {
        if (!(root.get("joints") instanceof JsonArray joints)) {
            return;
        }
        Variables variables = Variables.of(root);
        List<String> seats = Variables.seatNames(root);
        for (int rank = 0; rank < joints.size(); rank++) {
            if (!(joints.get(rank) instanceof JsonObject joint)
                    || !(joint.get("motor") instanceof JsonObject motor)
                    || !(motor.get("command") instanceof JsonObject command)) {
                continue;
            }
            String path = "$.joints[" + rank + "].motor.command";
            if (follows(root, joint.get("name").getAsString())) {
                fault.accept(path, "ce joint suit un autre par un couplage : on commande celui qui mène");
            }
            for (String quantity : command.keySet()) {
                String source = command.getAsJsonObject(quantity).get("source").getAsString();
                if (!source.startsWith("var.")) {
                    continue;
                }
                Variables.Reading reading = variables.resolve(source.substring("var.".length()), seats);
                if (reading == null) {
                    continue;
                }
                Variables.Variable variable = variables.get(reading.variable());
                String at = path + "." + quantity + ".source";
                if (variable.replicate() == Variables.Replicate.NONE) {
                    fault.accept(at, "variable « " + variable.name() + " » non répliquée (replicate: none) : un client"
                            + " ne pourrait pas suivre la même consigne");
                } else if (variable.perSeat() && reading.seat() == Variables.Reading.READER) {
                    fault.accept(at, "variable par siège « " + variable.name() + " » : nommer son siège, var."
                            + variable.name() + ".<siège>");
                }
            }
        }
    }

    /** {@return vrai si ce joint est le second d'un couplage : il suit le premier} */
    private static boolean follows(JsonObject root, String name) {
        if (root.get("couplings") instanceof JsonArray couplings) {
            for (JsonElement element : couplings) {
                if (element instanceof JsonObject coupling && coupling.get("joints") instanceof JsonArray joints
                        && joints.size() == 2 && name.equals(joints.get(1).getAsString())) {
                    return true;
                }
            }
        }
        return false;
    }
}
