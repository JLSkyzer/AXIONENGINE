package dev.axion.definition;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

/**
 * L'aspiration d'un réacteur (ADR-214 D9, CAP-92, schéma 18) : {@code intake} sur un propulseur. Un cône devant l'entrée
 * (le node du propulseur ou {@code intake.node}), de {@code length} blocs et de demi-angle {@code half_angle} degrés ; les
 * entités qui y sont sont tirées vers l'entrée d'une accélération {@code pull} (blocs/s²) à pleine poussée, proportionnelle
 * au niveau du propulseur et décroissant jusqu'à zéro au bout du cône ; ce qui atteint le disque d'entrée, de rayon
 * {@code radius}, est avalé. Logique pure, sans Forge : le serveur l'exerce sur les entités de Minecraft (non prédit).
 */
public final class Intakes {

    /** La plus longue aspiration, en blocs (ADR-214 D9). */
    public static final double MAX_LENGTH = 32.0;

    /** Le plus grand demi-angle du cône, en degrés. */
    public static final double MAX_HALF_ANGLE = 80.0;

    /** La plus forte accélération d'aspiration, en blocs/s². */
    public static final double MAX_PULL = 200.0;

    /** Le plus grand rayon de la zone d'entrée, en blocs. */
    public static final double MAX_RADIUS = 8.0;

    /** La plus grande vitesse de jet, en blocs/s. */
    public static final double MAX_EXHAUST_SPEED = 200.0;

    /** La vitesse à laquelle un item avalé ressort derrière, sans {@code exhaust_speed}, en blocs/s. */
    public static final double DEFAULT_EXHAUST_SPEED = 20.0;

    private Intakes() {}

    /**
     * Une aspiration jugée.
     *
     * @param thruster le rang du propulseur dans {@code propulsion.thrusters}
     * @param name le nom du propulseur
     * @param node le node de l'entrée : {@code intake.node}, ou celui du propulseur
     * @param axis l'axe de poussée du propulseur, unitaire, dans le repère du node : le cône s'ouvre de ce côté
     * @param length la longueur du cône, en blocs
     * @param tanHalfAngle la tangente du demi-angle, tirée par {@link StrictMath} (R-510)
     * @param pull l'accélération d'aspiration à pleine poussée, en blocs/s²
     * @param radius le rayon du disque d'entrée, en blocs
     * @param exhaustSpeed la vitesse du jet derrière, en blocs/s
     */
    public record Intake(int thruster, String name, String node, double[] axis, double length, double tanHalfAngle,
            double pull, double radius, double exhaustSpeed) {}

    /**
     * {@return l'aspiration de chaque propulseur qui en déclare une, dans l'ordre de la definition ; vide avant le schéma
     * 18, ou sans}
     *
     * @param root la definition, déjà jugée
     */
    public static List<Intake> of(JsonObject root) {
        if (!(root.get("schema") instanceof JsonPrimitive schema) || !schema.isNumber()
                || schema.getAsInt() < DefinitionRegistry.SCHEMA_EIGHTEEN) {
            return List.of();
        }
        List<Intake> out = new ArrayList<>();
        List<JsonObject> thrusters = Thrusters.declared(root);
        for (int rank = 0; rank < thrusters.size(); rank++) {
            JsonObject thruster = thrusters.get(rank);
            if (!(thruster.get("intake") instanceof JsonObject intake)) {
                continue;
            }
            String node = intake.get("node") instanceof JsonPrimitive text ? text.getAsString()
                    : thruster.get("node") instanceof JsonPrimitive own ? own.getAsString() : "";
            double[] axis = {0.0, 0.0, -1.0};
            if (thruster.get("axis") instanceof com.google.gson.JsonArray declared && declared.size() == 3) {
                double x = declared.get(0).getAsDouble();
                double y = declared.get(1).getAsDouble();
                double z = declared.get(2).getAsDouble();
                double norm = StrictMath.sqrt(x * x + y * y + z * z);
                if (norm > 1.0e-3) {
                    axis = new double[] {x / norm, y / norm, z / norm};
                }
            }
            out.add(new Intake(rank, thruster.get("name") instanceof JsonPrimitive name ? name.getAsString() : "", node,
                    axis, number(intake, "length", 0.0),
                    StrictMath.tan(StrictMath.toRadians(number(intake, "half_angle", 0.0))), number(intake, "pull", 0.0),
                    number(intake, "radius", 0.0), number(intake, "exhaust_speed", DEFAULT_EXHAUST_SPEED)));
        }
        return List.copyOf(out);
    }

    /**
     * Juge les aspirations d'une definition (ADR-214 D9) : le rayon d'entrée ne passe pas la longueur du cône, qui part
     * d'un propulseur de la definition. Les bornes de chaque nombre sont celles du schéma.
     *
     * @param root la definition
     * @param fault reçoit le chemin et le motif de chaque refus
     */
    static void check(JsonObject root, BiConsumer<String, String> fault) {
        List<JsonObject> thrusters = Thrusters.declared(root);
        for (int rank = 0; rank < thrusters.size(); rank++) {
            if (thrusters.get(rank).get("intake") instanceof JsonObject intake
                    && number(intake, "radius", 0.0) >= number(intake, "length", 0.0)) {
                fault.accept("$.propulsion.thrusters[" + rank + "].intake.radius",
                        "le rayon de la zone d'entrée est plus court que la longueur du cône");
            }
        }
    }

    private static double number(JsonObject object, String key, double fallback) {
        return object.get(key) instanceof JsonPrimitive value && value.isNumber() ? value.getAsDouble() : fallback;
    }
}
