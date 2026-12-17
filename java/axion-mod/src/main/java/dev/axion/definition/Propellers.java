package dev.axion.definition;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.List;

/**
 * L'hélice des propulseurs d'une definition (ADR-213 D4, CAP-17) : le milieu où chacun pousse ({@code medium} :
 * {@code any}, {@code water}, {@code air}), le diamètre de son disque, sa vitesse d'avance, son couple de réaction et
 * l'inertie de son arbre. Un propulseur qui n'en déclare rien garde le comportement d'ADR-204. Logique pure, sans Forge.
 */
public final class Propellers {

    /** La plus grande valeur d'un diamètre (blocs), d'une avance (m/s) ou d'une inertie (kg·m²). */
    public static final double MAX_VALUE = 1.0e3;

    /** Le plus grand couple de réaction, en valeur absolue, en N·m. */
    public static final double MAX_REACTION_TORQUE = 1.0e6;

    /** Les milieux, dans l'ordre de leur code natif : 0, 1, 2. */
    public static final List<String> MEDIA = List.of("any", "water", "air");

    private static final List<String> FIELDS =
            List.of("medium", "diameter", "advance_speed", "reaction_torque", "inertia");

    private Propellers() {}

    /**
     * L'hélice d'un propulseur, telle qu'elle part au natif ({@code PropellerEntry}).
     *
     * @param thruster le rang du propulseur dans {@code propulsion.thrusters}
     * @param medium 0 tout milieu, 1 l'eau, 2 l'air
     * @param diameter le diamètre de son disque, en blocs
     * @param advanceSpeed la vitesse d'avance où sa poussée tombe à zéro, en m/s ; 0 sans perte
     * @param reactionTorque son couple de réaction à pleine poussée, en N·m
     * @param inertia l'inertie de son arbre, en kg·m² ; 0 non déclarée
     */
    public record Propeller(int thruster, int medium, float diameter, float advanceSpeed, float reactionTorque,
            float inertia) {}

    /**
     * {@return l'hélice de chaque propulseur qui en déclare une, dans l'ordre de la definition} Vide sans propulseur.
     *
     * @param root la definition, déjà jugée
     */
    public static List<Propeller> of(JsonObject root) {
        List<JsonObject> thrusters = Thrusters.declared(root);
        List<Propeller> out = new ArrayList<>();
        for (int rank = 0; rank < thrusters.size(); rank++) {
            JsonObject thruster = thrusters.get(rank);
            if (FIELDS.stream().noneMatch(thruster::has)) {
                continue;
            }
            int medium = thruster.get("medium") instanceof JsonPrimitive declared
                    ? MEDIA.indexOf(declared.getAsString()) : 0;
            out.add(new Propeller(rank, Math.max(0, medium), number(thruster, "diameter"),
                    number(thruster, "advance_speed"), number(thruster, "reaction_torque"),
                    number(thruster, "inertia")));
        }
        return List.copyOf(out);
    }

    /** {@return les hélices à plat, six nombres chacune, pour juger d'un changement} */
    public static float[] flatten(List<Propeller> propellers) {
        float[] flat = new float[propellers.size() * 6];
        int at = 0;
        for (Propeller propeller : propellers) {
            flat[at++] = propeller.thruster();
            flat[at++] = propeller.medium();
            flat[at++] = propeller.diameter();
            flat[at++] = propeller.advanceSpeed();
            flat[at++] = propeller.reactionTorque();
            flat[at++] = propeller.inertia();
        }
        return flat;
    }

    private static float number(JsonObject thruster, String field) {
        return thruster.get(field) instanceof JsonPrimitive value ? value.getAsFloat() : 0f;
    }
}
