package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

/**
 * La température du moteur et des propulseurs d'une definition (ADR-214 D6, CAP-93, schéma 18) : {@code thermal} sur
 * {@code powertrain.engine} et sur chaque propulseur. Elle monte avec la charge ({@code heat}, K/s selon la charge de 0 à
 * 1), redescend vers la température de l'air du corps racine en {@code cooling} secondes, plus vite avec la vitesse de
 * l'air ({@code airflow_cooling}), multiplie le couple du moteur ou la poussée du propulseur ({@code power}, facteur selon
 * la température) et règle le temps du démarreur du moteur à froid ({@code crank}). Logique pure, sans Forge.
 *
 * <p>La loi est au natif, au pas fixe ; Java la déclare, la juge et lit ce que le natif en rapporte (sources
 * {@code engine.temperature} et {@code thruster.<nom>.temperature}).
 */
public final class Thermals {

    /** Températures d'une definition, au plus : le moteur et seize propulseurs ({@code MAX_THERMALS} du natif). */
    public static final int MAX = 17;

    /** Le plus de points d'une table ({@code THERMAL_POINTS} du natif). */
    public static final int POINTS = 6;

    /** La plus haute température, le plus long refroidissement, en K et en s ({@code MAX_THERMAL_VALUE} du natif). */
    public static final double MAX_VALUE = 1.0e4;

    /** La plus forte chauffe, en K/s. */
    public static final double MAX_HEAT = 1.0e3;

    /** Le plus fort refroidissement par l'air, par m/s. */
    public static final double MAX_AIRFLOW = 10.0;

    /** Le plus grand facteur de puissance. */
    public static final double MAX_FACTOR = 4.0;

    /** Le plus long démarreur, en s. */
    public static final double MAX_CRANK = 120.0;

    /** Taille d'une température au natif, en octets ({@code ThermalDesc}). */
    static final int THERMAL_BYTES = 16 + 3 * POINTS * 8;

    /** Taille de l'en-tête de la section dans la section véhicule ({@code DEFN} 12), en octets. */
    static final int HEADER_BYTES = 4;

    /** La cible : le moteur du groupe motopropulseur. */
    static final int TARGET_ENGINE = 0;

    /** La cible : un propulseur. */
    static final int TARGET_THRUSTER = 1;

    /** La clé du moteur dans les sauvegardes et les noms de sources. */
    public static final String ENGINE = "engine";

    private Thermals() {}

    /**
     * Une température déclarée.
     *
     * @param key {@code engine}, ou {@code thruster.<nom>} : la clé que la sauvegarde garde
     * @param target {@link #TARGET_ENGINE} ou {@link #TARGET_THRUSTER}
     * @param rank le rang du propulseur dans {@code propulsion.thrusters} ; 0 pour le moteur
     * @param cooling le temps de retour vers l'air, en s
     * @param airflowCooling ce que chaque m/s de l'air ajoute au refroidissement
     * @param heat la chauffe selon la charge, des couples (charge, K/s) ; vide : rien ne chauffe
     * @param power le facteur de puissance selon la température, des couples (K, facteur) ; vide : 1
     * @param crank le temps du démarreur selon la température, des couples (K, s) ; vide : celui du moteur
     */
    public record Thermal(String key, int target, int rank, double cooling, double airflowCooling, float[][] heat,
            float[][] power, float[][] crank) {

        /** {@return son rang parmi les températures du véhicule : 0 le moteur, {@code 1 + n} le propulseur {@code n}} */
        public int slot() {
            return target == TARGET_ENGINE ? 0 : 1 + rank;
        }
    }

    /**
     * {@return les températures d'une definition, le moteur d'abord, puis chaque propulseur dans son ordre ; vide avant le
     * schéma 18, ou sans}
     *
     * @param root la definition, déjà jugée
     */
    public static List<Thermal> of(JsonObject root) {
        if (version(root) < DefinitionRegistry.SCHEMA_EIGHTEEN) {
            return List.of();
        }
        List<Thermal> out = new ArrayList<>();
        JsonObject powertrain = root.get("powertrain") instanceof JsonObject object ? object : null;
        if (powertrain != null && powertrain.get("engine") instanceof JsonObject engine
                && engine.get("thermal") instanceof JsonObject thermal) {
            out.add(thermal(ENGINE, TARGET_ENGINE, 0, thermal));
        }
        List<JsonObject> thrusters = Thrusters.declared(root);
        for (int rank = 0; rank < thrusters.size(); rank++) {
            JsonObject thruster = thrusters.get(rank);
            if (thruster.get("thermal") instanceof JsonObject thermal) {
                String name = thruster.get("name") instanceof JsonPrimitive text ? text.getAsString() : "";
                out.add(thermal("thruster." + name, TARGET_THRUSTER, rank, thermal));
            }
        }
        return List.copyOf(out);
    }

    /**
     * {@return la clé de chaque température, dans l'ordre de {@link #of} ; vide sans}
     *
     * @param root la definition
     */
    public static List<String> keys(JsonObject root) {
        return of(root).stream().map(Thermal::key).toList();
    }

    /**
     * Juge les températures d'une definition (ADR-214 D6) : {@code cooling} positif (au plus {@link #MAX_VALUE}) ; chaque
     * table a au plus {@link #POINTS} points aux abscisses strictement croissantes, des ordonnées dans leurs bornes
     * (chauffe dans [0 ; {@link #MAX_HEAT}] selon une charge dans [0 ; 1], facteur dans [0 ; {@link #MAX_FACTOR}] selon une
     * température dans [0 ; {@link #MAX_VALUE}], démarreur dans [0 ; {@link #MAX_CRANK}]) ; {@code crank} est celui du
     * moteur seul.
     *
     * @param root la definition
     * @param fault reçoit le chemin et le motif de chaque refus
     */
    static void check(JsonObject root, BiConsumer<String, String> fault) {
        JsonObject powertrain = root.get("powertrain") instanceof JsonObject object ? object : null;
        if (powertrain != null && powertrain.get("engine") instanceof JsonObject engine
                && engine.get("thermal") instanceof JsonObject thermal) {
            checkOne(thermal, "$.powertrain.engine.thermal", true, fault);
        }
        List<JsonObject> thrusters = Thrusters.declared(root);
        for (int rank = 0; rank < thrusters.size(); rank++) {
            if (thrusters.get(rank).get("thermal") instanceof JsonObject thermal) {
                checkOne(thermal, "$.propulsion.thrusters[" + rank + "].thermal", false, fault);
            }
        }
    }

    private static void checkOne(JsonObject thermal, String at, boolean engine, BiConsumer<String, String> fault) {
        double cooling = number(thermal, "cooling");
        if (!(cooling > 0) || cooling > MAX_VALUE) {
            fault.accept(at + ".cooling", "le temps de retour vers l'air est dans ]0 ; " + MAX_VALUE + "] s");
        }
        checkTable(thermal.get("heat"), at + ".heat", 1.0, MAX_HEAT, fault);
        checkTable(thermal.get("power"), at + ".power", MAX_VALUE, MAX_FACTOR, fault);
        checkTable(thermal.get("crank"), at + ".crank", MAX_VALUE, MAX_CRANK, fault);
        if (!engine && thermal.has("crank")) {
            fault.accept(at + ".crank", "le démarreur est celui du moteur : un propulseur n'en a pas");
        }
    }

    private static void checkTable(JsonElement table, String at, double maxX, double maxY,
            BiConsumer<String, String> fault) {
        if (!(table instanceof JsonArray points)) {
            return;
        }
        double previous = Double.NEGATIVE_INFINITY;
        for (int p = 0; p < points.size(); p++) {
            if (!(points.get(p) instanceof JsonArray point) || point.size() != 2) {
                continue;
            }
            double x = point.get(0).getAsDouble();
            double y = point.get(1).getAsDouble();
            if (x < 0 || x > maxX) {
                fault.accept(at + "[" + p + "]", "l'abscisse est dans [0 ; " + maxX + "]");
            } else if (x <= previous) {
                fault.accept(at + "[" + p + "]", "les abscisses d'une table croissent strictement");
            }
            if (y < 0 || y > maxY) {
                fault.accept(at + "[" + p + "]", "l'ordonnée est dans [0 ; " + maxY + "]");
            }
            previous = x;
        }
    }

    /** {@return la taille des températures dans la section véhicule ({@code DEFN} 12)} */
    static int size(JsonObject root) {
        return HEADER_BYTES + of(root).size() * THERMAL_BYTES;
    }

    /**
     * Écrit les températures à la fin de la section véhicule, après les enveloppes ({@code DEFN} 12) : leur nombre
     * ({@code u16}), deux octets à zéro, puis chaque {@code ThermalDesc} du natif — cible, rang, deux octets à zéro, les
     * nombres de points de {@code heat}, {@code power}, {@code crank}, un octet à zéro, {@code cooling} et
     * {@code airflow_cooling} en {@code f32}, puis les trois tables de six points {@code (x, y)}.
     *
     * @param root la definition
     * @param out tampon little-endian
     */
    static void write(JsonObject root, ByteBuffer out) {
        List<Thermal> thermals = of(root);
        out.putShort((short) thermals.size());
        out.putShort((short) 0);
        for (Thermal thermal : thermals) {
            out.put((byte) thermal.target());
            out.put((byte) thermal.rank());
            out.putShort((short) 0);
            out.put((byte) thermal.heat().length);
            out.put((byte) thermal.power().length);
            out.put((byte) thermal.crank().length);
            out.put((byte) 0);
            out.putFloat((float) thermal.cooling());
            out.putFloat((float) thermal.airflowCooling());
            for (float[][] table : new float[][][] {thermal.heat(), thermal.power(), thermal.crank()}) {
                for (int i = 0; i < POINTS; i++) {
                    out.putFloat(i < table.length ? table[i][0] : 0f);
                    out.putFloat(i < table.length ? table[i][1] : 0f);
                }
            }
        }
    }

    private static Thermal thermal(String key, int target, int rank, JsonObject thermal) {
        return new Thermal(key, target, rank, number(thermal, "cooling"), number(thermal, "airflow_cooling"),
                table(thermal.get("heat")), table(thermal.get("power")), table(thermal.get("crank")));
    }

    private static float[][] table(JsonElement declared) {
        if (!(declared instanceof JsonArray points)) {
            return new float[0][];
        }
        float[][] table = new float[Math.min(points.size(), POINTS)][];
        for (int p = 0; p < table.length; p++) {
            JsonArray point = points.get(p).getAsJsonArray();
            table[p] = new float[] {point.get(0).getAsFloat(), point.get(1).getAsFloat()};
        }
        return table;
    }

    private static double number(JsonObject object, String field) {
        return object.get(field) instanceof JsonPrimitive value && value.isNumber() ? value.getAsDouble() : 0.0;
    }

    private static int version(JsonObject root) {
        return root.get("schema") instanceof JsonPrimitive schema && schema.isNumber() ? schema.getAsInt() : 1;
    }
}
