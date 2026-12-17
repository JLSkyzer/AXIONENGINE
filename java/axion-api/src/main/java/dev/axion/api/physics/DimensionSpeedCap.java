package dev.axion.api.physics;

import dev.axion.api.Experimental;
import java.util.Objects;

/**
 * Le plafond de vitesse en vigueur dans une dimension, et la source qui l'a posé (CAP-107, ADR-211 D5) : aucune
 * assembly de la dimension n'y va plus vite, quoi que disent sa definition, le fichier par type ou l'API.
 *
 * <p>Les sources sont celles de l'échelle des distances (ADR-207 D5) : le fichier de surcharges du serveur l'emporte,
 * puis le mod de la dimension par {@link PhysicsService#setDimensionSpeedCap}, puis le fichier
 * {@code axion/dimensions/<chemin>.json} qu'un mod enregistre. Sans aucune, {@value SpeedLimit#DEFAULT_DIMENSION_CAP}
 * m/s, de source {@link DistanceScaleSetting.Source#NONE} : une dimension spatiale déclare le sien.
 *
 * @param metresPerSecond le plafond, en m/s, dans ]0 ; {@value SpeedLimit#MAX}]
 * @param source qui l'a posé
 */
@Experimental
public record DimensionSpeedCap(double metresPerSecond, DistanceScaleSetting.Source source) {

    /** Le plafond d'une dimension que rien ne règle. */
    public static final DimensionSpeedCap DEFAULT =
            new DimensionSpeedCap(SpeedLimit.DEFAULT_DIMENSION_CAP, DistanceScaleSetting.Source.NONE);

    /**
     * Valide le plafond.
     *
     * @param metresPerSecond le plafond
     * @param source sa source
     * @throws IllegalArgumentException si le plafond n'est pas dans ]0 ; {@value SpeedLimit#MAX}]
     */
    public DimensionSpeedCap {
        Objects.requireNonNull(source, "source");
        if (!SpeedLimit.admits(metresPerSecond)) {
            throw new IllegalArgumentException("max_speed : " + SpeedLimit.describe(metresPerSecond));
        }
    }
}
