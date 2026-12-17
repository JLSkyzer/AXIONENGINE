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
 * Les moteurs de joints commandés d'une definition (CAP-77, ADR-216 D1, D2) : ceux qui déclarent {@code max_force} et
 * {@code max_speed}, leurs bornes, les sources qui les commandent, et la consigne qui en sort. Logique pure, sans Forge.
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
     * @param maxSpeed vitesse maximale
     * @param maxForce force ou couple maximal
     * @param targetLink ce qui commande la cible, ou {@code null}
     * @param speedLink ce qui commande la vitesse, ou {@code null}
     * @param forceLink ce qui commande la force, ou {@code null}
     */
    public record Motor(int joint, String name, boolean servo, boolean wraps, double minimum, double maximum,
            double target, double speed, double maxSpeed, double maxForce, Link targetLink, Link speedLink,
            Link forceLink) {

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
            JsonObject command = motor.get("command") instanceof JsonObject declared ? declared : new JsonObject();
            motors.add(new Motor(rank,
                    joint.get("name") instanceof JsonPrimitive name ? name.getAsString() : "",
                    servo, wraps, minimum, maximum,
                    servo ? motor.get("target").getAsDouble() : 0.0,
                    servo || !motor.has("speed") ? maxSpeed : motor.get("speed").getAsDouble(),
                    maxSpeed,
                    motor.get("max_force").getAsDouble(),
                    link(command.get("target")), link(command.get("speed")), link(command.get("max_force"))));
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
     * {@return la consigne que la definition déclare : celle d'un moteur que rien ne commande encore}
     *
     * @param motor le moteur
     */
    public static Order initial(Motor motor) {
        return new Order(motor.joint(), (float) motor.target(), (float) motor.speed(), (float) motor.maxForce());
    }

    /**
     * {@return la consigne d'un moteur à cet instant} Chaque grandeur liée se lit à sa source, puis se borne à ce que la
     * definition déclare ; une grandeur sans source garde sa valeur déclarée. Une valeur illisible ou non finie est
     * ignorée et sa source rapportée : la grandeur garde celle de {@code previous}.
     *
     * @param motor le moteur
     * @param previous sa consigne précédente
     * @param sources lit une source par son nom
     * @param ignored reçoit le nom de chaque source ignorée
     */
    public static Order resolve(Motor motor, Order previous, ToDoubleFunction<String> sources,
            Consumer<String> ignored) {
        float target = (float) motor.target();
        float speed = (float) motor.speed();
        float maxForce = (float) motor.maxForce();
        if (motor.targetLink() != null && motor.servo()) {
            Double value = read(motor.targetLink(), sources, ignored);
            target = value == null ? previous.target() : target(motor, value);
        }
        if (motor.speedLink() != null) {
            Double value = read(motor.speedLink(), sources, ignored);
            double least = motor.servo() ? 0.0 : -motor.maxSpeed();
            speed = value == null ? previous.speed() : (float) clamp(value, least, motor.maxSpeed());
        }
        if (motor.forceLink() != null) {
            Double value = read(motor.forceLink(), sources, ignored);
            maxForce = value == null ? previous.maxForce() : (float) clamp(value, 0.0, motor.maxForce());
        }
        return new Order(motor.joint(), target, speed, maxForce);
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
