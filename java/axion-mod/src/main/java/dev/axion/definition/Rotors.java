package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.ToDoubleFunction;

/**
 * Le rotor et la courbe d'entrée des propulseurs d'une definition (ADR-214 D5, CAP-17, CAP-91) : le cyclique qui incline
 * la poussée jusqu'à {@code max_tilt} selon deux commandes (l'entrée {@code pitch} et l'entrée {@code roll} du
 * conducteur, par un gain signé, ou une source de la definition), l'effet de sol (hauteur au-dessus d'un solide, facteur
 * de poussée), l'autorotation d'un rotor mené par l'arbre, et la courbe d'entrée d'un propulseur d'air (vitesse de l'air
 * le long de l'axe, facteur de poussée). Ce qu'un propulseur n'en déclare pas ne change rien. Logique pure, sans Forge.
 *
 * <p>Le natif ne calcule aucune fonction trigonométrique (R-510) : l'inclinaison maximale lui part en tangente, tirée ici
 * par {@link StrictMath}, identique sur toute plateforme.
 */
public final class Rotors {

    /** Le nombre de points d'une courbe ({@code CURVE_POINTS} du natif). */
    public static final int CURVE_POINTS = 6;

    /** La plus grande inclinaison du cyclique, en degrés. */
    public static final double MAX_TILT_DEGREES = 45.0;

    /** Le plus grand gain du cyclique, en valeur absolue. */
    public static final double MAX_GAIN = 8.0;

    /** Le plus grand couple d'autorotation, en N·m par m/s. */
    public static final double MAX_AUTOROTATION = 1.0e6;

    /** Le plus grand facteur d'une courbe. */
    public static final double MAX_FACTOR = 4.0;

    /** Le plus grand {@code x} d'une courbe, en valeur absolue (blocs ou m/s). */
    public static final double MAX_ABSCISSA = 1.0e6;

    /** Drapeau : le cyclique de tangage se lit à une source. */
    public static final int PITCH_SOURCE = 1;

    /** Drapeau : le cyclique de roulis se lit à une source. */
    public static final int ROLL_SOURCE = 2;

    private Rotors() {}

    /**
     * Le rotor d'un propulseur, tel qu'il part au natif ({@code RotorEntry}).
     *
     * @param thruster le rang du propulseur dans {@code propulsion.thrusters}
     * @param tiltSlope la tangente de l'inclinaison maximale ; 0 sans cyclique
     * @param autorotation le couple d'autorotation, en N·m par m/s de descente ; 0 aucune
     * @param pitchGain le gain du cyclique de tangage sur l'entrée {@code pitch}
     * @param rollGain le gain du cyclique de roulis sur l'entrée {@code roll}
     * @param flags {@link #PITCH_SOURCE} et {@link #ROLL_SOURCE}
     * @param pitchSource la source du cyclique de tangage, {@code null} s'il suit l'entrée du conducteur
     * @param rollSource la source du cyclique de roulis, {@code null} de même
     * @param pitchCommand la commande lue à la source de tangage, dans [−1, 1] ; 0 sans source
     * @param rollCommand la commande lue à la source de roulis ; 0 sans source
     * @param ground l'effet de sol : des couples (hauteur en blocs, facteur), au plus {@link #CURVE_POINTS}
     * @param inlet la courbe d'entrée : des couples (vitesse de l'air en m/s, facteur)
     */
    public record Rotor(int thruster, float tiltSlope, float autorotation, float pitchGain, float rollGain, int flags,
            String pitchSource, String rollSource, float pitchCommand, float rollCommand, float[][] ground,
            float[][] inlet) {

        /** {@return ce rotor, ses commandes de source remplacées} */
        public Rotor withCommands(float pitch, float roll) {
            return new Rotor(thruster, tiltSlope, autorotation, pitchGain, rollGain, flags, pitchSource, rollSource,
                    pitch, roll, ground, inlet);
        }
    }

    /**
     * {@return le rotor de chaque propulseur qui déclare un {@code rotor} ou une {@code inlet_curve}, dans l'ordre de la
     * definition ; vide sans} Les commandes de source sont à zéro : {@link #commanded} les lit.
     *
     * @param root la definition, déjà jugée
     */
    public static List<Rotor> of(JsonObject root) {
        List<JsonObject> thrusters = Thrusters.declared(root);
        List<Rotor> out = new ArrayList<>();
        for (int rank = 0; rank < thrusters.size(); rank++) {
            JsonObject thruster = thrusters.get(rank);
            if (!thruster.has("rotor") && !thruster.has("inlet_curve")) {
                continue;
            }
            JsonObject rotor = thruster.get("rotor") instanceof JsonObject declared ? declared : new JsonObject();
            double tilt = number(rotor, "max_tilt");
            float slope = tilt > 0 ? (float) StrictMath.tan(StrictMath.toRadians(tilt)) : 0f;
            float pitchGain = 1f;
            float rollGain = 1f;
            String pitchSource = null;
            String rollSource = null;
            if (rotor.get("cyclic") instanceof JsonObject cyclic) {
                if (cyclic.get("pitch") instanceof JsonObject pitch) {
                    pitchGain = pitch.has("gain") ? pitch.get("gain").getAsFloat() : 1f;
                    pitchSource = pitch.get("source") instanceof JsonPrimitive s ? s.getAsString() : null;
                }
                if (cyclic.get("roll") instanceof JsonObject roll) {
                    rollGain = roll.has("gain") ? roll.get("gain").getAsFloat() : 1f;
                    rollSource = roll.get("source") instanceof JsonPrimitive s ? s.getAsString() : null;
                }
            }
            int flags = (pitchSource != null ? PITCH_SOURCE : 0) | (rollSource != null ? ROLL_SOURCE : 0);
            out.add(new Rotor(rank, slope, (float) number(rotor, "autorotation"), pitchGain, rollGain, flags,
                    pitchSource, rollSource, 0f, 0f, curve(rotor.get("ground_effect")),
                    curve(thruster.get("inlet_curve"))));
        }
        return List.copyOf(out);
    }

    /**
     * {@return ces rotors, les commandes des cycliques à source lues par {@code sources}, bornées à [−1, 1] ; une source
     * qui ne se lit pas, ou non finie, compte pour zéro} Le serveur et le client qui prédit les lisent de même.
     *
     * @param rotors les rotors de {@link #of}
     * @param sources la lecture des sources de l'instant
     */
    public static List<Rotor> commanded(List<Rotor> rotors, ToDoubleFunction<String> sources) {
        if (rotors.stream().allMatch(rotor -> rotor.flags() == 0)) {
            return rotors;
        }
        List<Rotor> out = new ArrayList<>(rotors.size());
        for (Rotor rotor : rotors) {
            out.add(rotor.flags() == 0 ? rotor
                    : rotor.withCommands(read(rotor.pitchSource(), sources), read(rotor.rollSource(), sources)));
        }
        return List.copyOf(out);
    }

    private static float read(String source, ToDoubleFunction<String> sources) {
        if (source == null) {
            return 0f;
        }
        double value;
        try {
            value = sources.applyAsDouble(source);
        } catch (IllegalArgumentException | IllegalStateException unreadable) {
            value = 0.0;
        }
        return Double.isFinite(value) ? (float) Math.max(-1.0, Math.min(1.0, value)) : 0f;
    }

    /**
     * {@return les rangs des propulseurs dont un cyclique incline le disque}
     *
     * @param root la definition
     */
    public static java.util.Set<Integer> tilting(JsonObject root) {
        java.util.Set<Integer> tilting = new java.util.HashSet<>();
        for (Rotor rotor : of(root)) {
            if (rotor.tiltSlope() > 0f) {
                tilting.add(rotor.thruster());
            }
        }
        return tilting;
    }

    /** {@return les rotors à plat, pour juger d'un changement} */
    public static float[] flatten(List<Rotor> rotors) {
        float[] flat = new float[rotors.size() * (10 + 4 * CURVE_POINTS + 2)];
        int at = 0;
        for (Rotor rotor : rotors) {
            flat[at++] = rotor.thruster();
            flat[at++] = rotor.tiltSlope();
            flat[at++] = rotor.autorotation();
            flat[at++] = rotor.pitchGain();
            flat[at++] = rotor.rollGain();
            flat[at++] = rotor.flags();
            flat[at++] = rotor.pitchCommand();
            flat[at++] = rotor.rollCommand();
            flat[at++] = rotor.ground().length;
            flat[at++] = rotor.inlet().length;
            for (float[][] curve : new float[][][] {rotor.ground(), rotor.inlet()}) {
                for (int i = 0; i < CURVE_POINTS; i++) {
                    flat[at++] = i < curve.length ? curve[i][0] : 0f;
                    flat[at++] = i < curve.length ? curve[i][1] : 0f;
                }
            }
            at += 2;
        }
        return flat;
    }

    /**
     * Juge les rotors et les courbes d'entrée d'une definition (ADR-214 D5) : un {@code rotor} exige {@code diameter} ;
     * l'autorotation est celle d'un propulseur mené par l'arbre ; une courbe a au plus {@link #CURVE_POINTS} points, ses
     * abscisses croissent strictement, ses facteurs sont dans [0 ; {@link #MAX_FACTOR}] ; l'effet de sol a des hauteurs
     * positives ; un cyclique déclare un gain ou une source, pas les deux, et {@code max_tilt} s'il en déclare un.
     *
     * @param root la definition
     * @param fault reçoit le chemin et le motif de chaque refus
     */
    static void check(JsonObject root, BiConsumer<String, String> fault) {
        List<JsonObject> thrusters = Thrusters.declared(root);
        for (int i = 0; i < thrusters.size(); i++) {
            JsonObject thruster = thrusters.get(i);
            String at = "$.propulsion.thrusters[" + i + "]";
            if (thruster.has("inlet_curve")) {
                checkCurve(thruster.get("inlet_curve"), at + ".inlet_curve", false, fault);
            }
            if (!(thruster.get("rotor") instanceof JsonObject rotor)) {
                continue;
            }
            at += ".rotor";
            if (number(thruster, "diameter") <= 0) {
                fault.accept(at, "un rotor déclare le diamètre de son disque, diameter (ADR-214 D5)");
            }
            if (number(rotor, "autorotation") > 0 && !"shaft".equals(string(thruster, "drive"))) {
                fault.accept(at + ".autorotation", "l'autorotation est celle d'un propulseur mené par l'arbre");
            }
            if (rotor.has("ground_effect")) {
                checkCurve(rotor.get("ground_effect"), at + ".ground_effect", true, fault);
            }
            if (rotor.get("cyclic") instanceof JsonObject cyclic) {
                if (number(rotor, "max_tilt") <= 0) {
                    fault.accept(at + ".cyclic", "un cyclique déclare max_tilt, l'inclinaison maximale en degrés");
                }
                for (String axis : List.of("pitch", "roll")) {
                    if (cyclic.get(axis) instanceof JsonObject order && order.has("gain") && order.has("source")) {
                        fault.accept(at + ".cyclic." + axis, "un cyclique suit l'entrée du conducteur (gain) ou une "
                                + "source (source), pas les deux");
                    }
                    // Une inclinaison se lit de la commande de son cyclique : l'une par l'autre, elles se chercheraient
                    // sans fin.
                    if (cyclic.get(axis) instanceof JsonObject order && string(order, "source") != null
                            && string(order, "source").matches("thruster\\..+\\.tilt_(pitch|roll)")) {
                        fault.accept(at + ".cyclic." + axis + ".source", "un cyclique ne suit pas l'inclinaison d'un "
                                + "rotor, qui se lit de sa commande ; donner aux deux la même source");
                    }
                }
            }
        }
    }

    private static void checkCurve(JsonElement curve, String at, boolean heights, BiConsumer<String, String> fault) {
        if (!(curve instanceof JsonArray points)) {
            return;
        }
        double previous = Double.NEGATIVE_INFINITY;
        for (int p = 0; p < points.size(); p++) {
            if (!(points.get(p) instanceof JsonArray point) || point.size() != 2) {
                continue;
            }
            double x = point.get(0).getAsDouble();
            if (heights && x < 0) {
                fault.accept(at + "[" + p + "]", "une hauteur au-dessus du sol est positive ou nulle");
            }
            if (x <= previous) {
                fault.accept(at + "[" + p + "]", "les abscisses d'une courbe croissent strictement");
            }
            double factor = point.get(1).getAsDouble();
            if (factor < 0 || factor > MAX_FACTOR) {
                fault.accept(at + "[" + p + "]", "un facteur est dans [0 ; " + MAX_FACTOR + "]");
            }
            previous = x;
        }
    }

    private static float[][] curve(JsonElement declared) {
        if (!(declared instanceof JsonArray points)) {
            return new float[0][];
        }
        float[][] curve = new float[Math.min(points.size(), CURVE_POINTS)][];
        for (int p = 0; p < curve.length; p++) {
            JsonArray point = points.get(p).getAsJsonArray();
            curve[p] = new float[] {point.get(0).getAsFloat(), point.get(1).getAsFloat()};
        }
        return curve;
    }

    private static double number(JsonObject object, String field) {
        return object.get(field) instanceof JsonPrimitive value && value.isNumber() ? value.getAsDouble() : 0.0;
    }

    private static String string(JsonObject object, String field) {
        return object.get(field) instanceof JsonPrimitive value ? value.getAsString() : null;
    }
}
