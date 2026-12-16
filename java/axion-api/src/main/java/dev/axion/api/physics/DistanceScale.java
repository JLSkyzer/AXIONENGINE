package dev.axion.api.physics;

import dev.axion.api.Experimental;
import java.util.Objects;

/**
 * L'échelle des distances d'une dimension (CAP-113, ADR-207 D5, R-102) : ce qu'un engin éloigné de tout parcourt en
 * blocs est sa vitesse réelle divisée par {@link #scale()}. Une carte de la taille d'un monde Minecraft sert ainsi un
 * avion de ligne, sans toucher à sa physique : vitesse, traînée, portance et badin restent réels.
 *
 * <p>L'échelle ne vaut que loin de tout : à moins de {@link #near()} blocs d'un collider qui n'est pas à l'ensemble
 * d'assemblies attachées, 1 bloc vaut 1 mètre ; au-delà de {@link #far()} elle vaut {@link #scale()} ; entre les deux, le
 * fondu est lisse, en logarithme, et monotone. Le recul suit le chemin balayé : il ne fait pas pénétrer un collider.
 *
 * @param scale l'échelle au large, de 1 à {@value #MAX_SCALE} ; 1 ne change rien
 * @param axes les axes dont le déplacement se divise
 * @param near la distance, en blocs, en deçà de laquelle l'échelle vaut 1
 * @param far la distance, en blocs, au-delà de laquelle l'échelle vaut {@code scale} ; plus grande que {@code near}
 */
@Experimental
public record DistanceScale(double scale, Axes axes, double near, double far) {

    /** La plus grande échelle permise. */
    public static final double MAX_SCALE = 10_000;

    /** La distance de {@link #near()} quand un réglage ne la dit pas : 16 blocs (valeur de départ, non mesurée). */
    public static final double DEFAULT_NEAR = 16;

    /** La distance de {@link #far()} quand un réglage ne la dit pas : 64 blocs (valeur de départ, non mesurée). */
    public static final double DEFAULT_FAR = 64;

    /** Pas d'échelle : 1 bloc vaut 1 mètre partout. */
    public static final DistanceScale NONE = new DistanceScale(1, Axes.HORIZONTAL, DEFAULT_NEAR, DEFAULT_FAR);

    /** Les axes dont le déplacement se divise. */
    public enum Axes {
        /** Le plan horizontal, x et z : l'altitude garde ses blocs, dont dépendent l'air et le sol d'une dimension à terrain. */
        HORIZONTAL,
        /** Les trois axes : une dimension spatiale, sans sol. */
        ALL
    }

    /**
     * Valide le réglage.
     *
     * @param scale l'échelle au large
     * @param axes les axes dont le déplacement se divise
     * @param near la distance en deçà de laquelle l'échelle vaut 1
     * @param far la distance au-delà de laquelle l'échelle est entière
     * @throws IllegalArgumentException si {@code scale} n'est pas de 1 à {@value #MAX_SCALE}, ou si la bande n'est pas
     *     {@code 0 ≤ near < far} ; le message nomme le champ
     */
    public DistanceScale {
        Objects.requireNonNull(axes, "axes");
        if (!(scale >= 1.0 && scale <= MAX_SCALE)) {
            throw new IllegalArgumentException("scale : " + scale + " n'est pas une échelle de 1 à " + (long) MAX_SCALE);
        }
        if (!(Double.isFinite(near) && Double.isFinite(far) && near >= 0 && near < far)) {
            throw new IllegalArgumentException(
                    "near, far : la bande de fondu (" + near + ", " + far + ") doit vérifier 0 ≤ near < far");
        }
    }

    /**
     * {@return une échelle sur le plan horizontal, avec la bande de fondu par défaut}
     *
     * @param scale l'échelle au large, de 1 à {@value #MAX_SCALE}
     * @throws IllegalArgumentException si elle est hors bornes
     */
    public static DistanceScale of(double scale) {
        return new DistanceScale(scale, Axes.HORIZONTAL, DEFAULT_NEAR, DEFAULT_FAR);
    }

    /** {@return vrai si ce réglage ne change rien : l'échelle vaut 1} */
    public boolean isNone() {
        return scale <= 1.0;
    }
}
