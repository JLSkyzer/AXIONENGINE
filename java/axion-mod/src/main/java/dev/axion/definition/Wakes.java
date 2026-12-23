package dev.axion.definition;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.nio.ByteBuffer;
import java.util.function.BiConsumer;

/**
 * Le sillage d'un véhicule qui traîne (ADR-214 D8, CAP-90, schéma 18) : {@code aero.wake}. Derrière lui, le long de sa
 * vitesse relative à l'air, un cylindre de {@code length} blocs et de rayon {@code radius} où la traînée des autres corps
 * baisse de {@code reduction} à son départ, linéairement jusqu'à rien au bout ; {@code downforce} est la part de cette
 * réduction que l'appui d'un véhicule qui s'y trouve perd aussi. Sans {@code wake}, tout véhicule qui traîne en laisse un
 * dont le natif tire la longueur et le rayon de l'emprise de son corps racine, de réduction
 * {@link #DEFAULT_REDUCTION} (valeur de départ, non mesurée en vol) ; {@code reduction: 0} le coupe. Logique pure, sans
 * Forge.
 *
 * <p>La loi est au natif, au pas fixe ; Java la déclare, la juge et lit ce que le natif en rapporte (source
 * {@code body.wake}).
 */
public final class Wakes {

    /** La plus longue portée d'un sillage, en blocs ({@code WakeDesc::MAX_LENGTH} du natif). */
    public static final double MAX_LENGTH = 64.0;

    /** Son plus grand rayon, en blocs ({@code WakeDesc::MAX_RADIUS}). */
    public static final double MAX_RADIUS = 16.0;

    /** La réduction d'un sillage qui n'en dit rien : une valeur de départ, non mesurée en vol. */
    public static final double DEFAULT_REDUCTION = 0.3;

    /** Taille d'un sillage au natif, en octets ({@code WakeDesc::BYTES}). */
    static final int WAKE_BYTES = 16;

    /** Taille de l'en-tête de la section dans la section véhicule ({@code DEFN} 13), en octets. */
    static final int HEADER_BYTES = 4;

    private Wakes() {}

    /**
     * {@return le sillage que la definition déclare, {@code null} sans (ou avant le schéma 18)}
     *
     * @param root la definition
     */
    static JsonObject of(JsonObject root) {
        if (version(root) < DefinitionRegistry.SCHEMA_EIGHTEEN) {
            return null;
        }
        return root.get("aero") instanceof JsonObject aero && aero.get("wake") instanceof JsonObject wake ? wake : null;
    }

    /**
     * Juge le sillage d'une definition (ADR-214 D8) : {@code length} dans [0 ; {@link #MAX_LENGTH}], {@code radius} dans
     * [0 ; {@link #MAX_RADIUS}], {@code reduction} et {@code downforce} dans [0 ; 1] ; 0 laisse le natif le tirer de
     * l'emprise du corps racine.
     *
     * @param root la definition
     * @param fault reçoit le chemin et le motif de chaque refus
     */
    static void check(JsonObject root, BiConsumer<String, String> fault) {
        JsonObject wake = of(root);
        if (wake == null) {
            return;
        }
        range(wake, "length", MAX_LENGTH, fault);
        range(wake, "radius", MAX_RADIUS, fault);
        range(wake, "reduction", 1.0, fault);
        range(wake, "downforce", 1.0, fault);
    }

    private static void range(JsonObject wake, String field, double max, BiConsumer<String, String> fault) {
        if (wake.get(field) instanceof JsonPrimitive value && value.isNumber()) {
            double number = value.getAsDouble();
            if (!(number >= 0 && number <= max)) {
                fault.accept("$.aero.wake." + field, "est dans [0 ; " + max + "]");
            }
        }
    }

    /** {@return la taille du sillage dans la section véhicule ({@code DEFN} 13)} */
    static int size(JsonObject root) {
        return HEADER_BYTES + (of(root) != null ? WAKE_BYTES : 0);
    }

    /**
     * Écrit le sillage à la fin de la section véhicule, après les températures ({@code DEFN} 13) : leur nombre
     * ({@code u16}, 0 ou 1), deux octets à zéro, puis, s'il y en a un, {@code length}, {@code radius}, {@code reduction}
     * et {@code downforce} en {@code f32}. Une {@code reduction} absente prend {@link #DEFAULT_REDUCTION}.
     *
     * @param root la definition
     * @param out tampon little-endian
     */
    static void write(JsonObject root, ByteBuffer out) {
        JsonObject wake = of(root);
        out.putShort((short) (wake != null ? 1 : 0));
        out.putShort((short) 0);
        if (wake != null) {
            out.putFloat((float) number(wake, "length", 0.0));
            out.putFloat((float) number(wake, "radius", 0.0));
            out.putFloat((float) number(wake, "reduction", DEFAULT_REDUCTION));
            out.putFloat((float) number(wake, "downforce", 0.0));
        }
    }

    private static double number(JsonObject object, String field, double absent) {
        return object.get(field) instanceof JsonPrimitive value && value.isNumber() ? value.getAsDouble() : absent;
    }

    private static int version(JsonObject root) {
        return root.get("schema") instanceof JsonPrimitive schema && schema.isNumber() ? schema.getAsInt() : 1;
    }
}
