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

    /**
     * {@return la part immergée du disque de chaque propulseur, dans l'ordre de {@code propulsion.thrusters} (ADR-213
     * D7) : celle d'un segment vertical de son {@code diameter} à son node, 1 ou 0 sans diamètre ; {@code NaN} quand
     * la pose de son corps n'est pas connue}
     *
     * @param root la definition compilée
     * @param mounts le node de chaque propulseur dans son corps ({@link #mounts}), {@code null} sans corps
     * @param bodies le corps de chaque rang
     * @param probe le fluide du niveau
     */
    public static float[] immersions(JsonObject root, List<Loads.Mount> mounts,
            java.util.function.IntFunction<dev.axion.render.Motion.Body> bodies,
            dev.axion.render.Motion.FluidProbe probe) {
        List<JsonObject> thrusters = Thrusters.declared(root);
        float[] parts = new float[thrusters.size()];
        for (int rank = 0; rank < parts.length; rank++) {
            Loads.Mount mount = rank < mounts.size() ? mounts.get(rank) : null;
            double[] at = mount == null ? null
                    : dev.axion.render.Motion.pointOf(bodies.apply(mount.body()), mount.translation());
            parts[rank] = at == null || probe == null ? Float.NaN
                    : (float) probe.immersion(at[0], at[1], at[2], number(thrusters.get(rank), "diameter"));
        }
        return parts;
    }

    /**
     * {@return le node de chaque propulseur dans son corps, dans l'ordre de la definition ; {@code null} pour un
     * propulseur dont le node n'a pas de corps}
     *
     * @param root la definition compilée
     * @param nodes le node que le natif a résolu pour chaque référence de {@link DefinitionChecker#assetReferences}
     * @param anatomy les nodes de l'asset, avec leur corps et leur pose
     */
    public static List<Loads.Mount> mounts(JsonObject root, int[] nodes, dev.axion.asset.Anatomy anatomy) {
        int count = Thrusters.declared(root).size();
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
            Integer node = byPath.get("$.propulsion.thrusters[" + i + "].node");
            int body = node == null || node < 0 || node >= anatomy.size() ? -1 : anatomy.body(node);
            mounts.add(body < 0 ? null : new Loads.Mount(body, anatomy.translation(node), anatomy.rotation(node)));
        }
        return java.util.Collections.unmodifiableList(mounts);
    }

    private static float number(JsonObject thruster, String field) {
        return thruster.get(field) instanceof JsonPrimitive value ? value.getAsFloat() : 0f;
    }
}
