package dev.axion.api.physics;

import dev.axion.api.Experimental;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * La vitesse maximale effective d'une assembly, et la source qui la donne (CAP-107, ADR-211 D1).
 *
 * <p>Elle borne la norme de la vitesse linéaire de chacun de ses corps, comme R-180. Quatre sources, de la plus faible à
 * la plus forte : la definition ({@code physics.max_speed}), le fichier de l'administrateur par type et sous-type
 * ({@code [vehicle_speeds]} d'{@code axion-server-overrides.toml}), les causes que les mods posent par l'API, et le
 * plafond de la dimension, que personne ne dépasse. Les trois premières se remplacent ; le plafond borne.
 *
 * @param metresPerSecond la vitesse maximale effective, en m/s, dans ]0 ; {@value #MAX}]
 * @param source la source qui la donne
 * @param causes au serveur, chaque cause qui force une vitesse et sa valeur, triées ; au client, vide
 */
@Experimental
public record SpeedLimit(double metresPerSecond, Source source, Map<String, Double> causes) {

    /** La plus grande valeur admise, en m/s : la vitesse de la lumière, borne du domaine et non promesse (ADR-211 D1). */
    public static final double MAX = 299_792_458;

    /** La vitesse maximale d'une definition qui ne la déclare pas, en m/s (R-180). */
    public static final double DEFAULT = 300;

    /** Le plafond d'une dimension qui ne dit rien, en m/s : Mach 2 au niveau de la mer (ADR-211 D5, amendement A100). */
    public static final double DEFAULT_DIMENSION_CAP = 680;

    /** D'où vient la vitesse maximale effective. */
    public enum Source {
        /** Rien n'est déclaré : le défaut de R-180, {@value SpeedLimit#DEFAULT} m/s. */
        DEFAULT,
        /** {@code physics.max_speed} de la definition. */
        DEFINITION,
        /** La ligne du type de l'assembly dans {@code [vehicle_speeds]}. */
        CONFIG_TYPE,
        /** La ligne de son sous-type dans {@code [vehicle_speeds]}. */
        CONFIG_SUBTYPE,
        /** Une cause posée par l'API : la plus petite valeur forcée. */
        API,
        /** Le plafond de la dimension, plus petit que ce que la source retenue demandait. */
        DIMENSION
    }

    /**
     * Valide la valeur et fige les causes.
     *
     * @param metresPerSecond la vitesse
     * @param source sa source
     * @param causes les causes
     * @throws IllegalArgumentException si la valeur n'est pas dans ]0 ; {@value #MAX}]
     */
    public SpeedLimit {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(causes, "causes");
        if (!admits(metresPerSecond)) {
            throw new IllegalArgumentException(describe(metresPerSecond));
        }
        causes = Collections.unmodifiableMap(new TreeMap<>(causes));
    }

    /**
     * {@return vrai si une vitesse maximale est admise : dans ]0 ; {@value #MAX}] m/s, et positive une fois en
     * {@code float}, la précision où le moteur la lit} 1e-50 vaut 0 en {@code float} : refusée.
     *
     * @param metresPerSecond la valeur
     */
    public static boolean admits(double metresPerSecond) {
        return metresPerSecond <= MAX && (float) metresPerSecond > 0f;
    }

    /**
     * {@return le refus d'une vitesse hors domaine, qui la nomme}
     *
     * @param metresPerSecond la valeur refusée
     */
    public static String describe(double metresPerSecond) {
        return "vitesse maximale " + metresPerSecond + " m/s hors de ]0 ; " + (long) MAX + "]";
    }
}
