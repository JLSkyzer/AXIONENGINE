package dev.axion.api.attach;

import dev.axion.api.Experimental;

/**
 * Comment une charge quitte son porteur (ADR-214 D10, CAP-98) : ce que {@link Attachments#detach(String, Release)} et
 * {@code Launch} ajoutent au simple fait de défaire une attache.
 *
 * <p>La charge libérée garde, de toute façon, la vitesse qu'elle avait : celle de son porteur au point de l'attache, sa
 * vitesse linéaire plus {@code ω × r} (le natif ne touche qu'au joint, chaque corps garde la sienne). Ce qu'une
 * {@code Release} ajoute est l'écart de la collision : une charge encore dans la boîte de son porteur, un engin qui en
 * sort, s'y accrocheraient au premier tick ; avec {@link #noCollisionUntilClear()}, le natif n'en fait pas de contact
 * tant que leurs boîtes englobantes ne sont pas dégagées, puis lève l'exception lui-même.
 *
 * <p>La trajectoire d'un largage, les manœuvres d'un engin lancé restent au mod (CAP-98) : l'API ne pose que la vitesse
 * de départ et l'absence de contact.
 *
 * @param excludesCollision vrai pour écarter la collision entre la charge et son porteur jusqu'à ce qu'elles soient
 *     dégagées
 * @param margin la marge de dégagement, en blocs, dans {@code [0 ; 64]} : la boîte du porteur est élargie d'autant
 * @param clearTicks les ticks consécutifs, au moins 1, pendant lesquels les boîtes doivent être disjointes
 * @param maxTicks le plus de ticks que l'exception dure, au moins 1, quoi qu'il en soit des boîtes
 */
@Experimental
public record Release(boolean excludesCollision, double margin, int clearTicks, int maxTicks) {

    /** La marge de départ, en blocs : valeur de départ, non mesurée. */
    public static final double DEFAULT_MARGIN = 0.5;

    /** Les ticks dégagés de départ : valeur de départ, non mesurée (un quart de seconde à 20 Hz). */
    public static final int DEFAULT_CLEAR_TICKS = 5;

    /** Le plus de ticks de départ : valeur de départ, non mesurée (dix secondes à 20 Hz). */
    public static final int DEFAULT_MAX_TICKS = 200;

    /** La plus grande marge, en blocs (celle du natif). */
    public static final double MAX_MARGIN = 64.0;

    /** Le plus de ticks que porte une valeur (un {@code u16} au natif). */
    public static final int MAX_TICKS = 65_535;

    /**
     * @param excludesCollision vrai pour écarter la collision avec le porteur jusqu'au dégagement
     * @param margin la marge de dégagement, en blocs, dans {@code [0 ; 64]}
     * @param clearTicks les ticks consécutifs dégagés, au moins 1
     * @param maxTicks le plus de ticks, au moins 1
     * @throws IllegalArgumentException si une valeur est hors de ses bornes, ou si la marge n'est pas un nombre
     */
    public Release {
        if (!(margin >= 0.0 && margin <= MAX_MARGIN)) {
            throw new IllegalArgumentException("la marge d'un largage tient dans [0 ; " + MAX_MARGIN + "] : " + margin);
        }
        if (clearTicks < 1 || clearTicks > MAX_TICKS || maxTicks < 1 || maxTicks > MAX_TICKS) {
            throw new IllegalArgumentException("les ticks d'un largage tiennent dans [1 ; " + MAX_TICKS + "] : "
                    + clearTicks + " et " + maxTicks);
        }
    }

    /** {@return un largage simple : la charge garde sa vitesse, la collision n'est pas écartée} */
    public static Release plain() {
        return new Release(false, DEFAULT_MARGIN, DEFAULT_CLEAR_TICKS, DEFAULT_MAX_TICKS);
    }

    /**
     * {@return un largage qui écarte la collision avec le porteur jusqu'à ce que leurs boîtes soient dégagées} Marge,
     * ticks dégagés et durée maximale ont leurs valeurs de départ ; {@link #withMargin}, {@link #withClearTicks} et
     * {@link #withMaxTicks} les règlent.
     */
    public static Release noCollisionUntilClear() {
        return new Release(true, DEFAULT_MARGIN, DEFAULT_CLEAR_TICKS, DEFAULT_MAX_TICKS);
    }

    /**
     * {@return la même, avec cette marge de dégagement}
     *
     * @param blocks la marge, en blocs, dans {@code [0 ; 64]}
     */
    public Release withMargin(double blocks) {
        return new Release(excludesCollision, blocks, clearTicks, maxTicks);
    }

    /**
     * {@return la même, avec ce nombre de ticks consécutifs dégagés}
     *
     * @param ticks au moins 1
     */
    public Release withClearTicks(int ticks) {
        return new Release(excludesCollision, margin, ticks, maxTicks);
    }

    /**
     * {@return la même, avec ce plus grand nombre de ticks}
     *
     * @param ticks au moins 1
     */
    public Release withMaxTicks(int ticks) {
        return new Release(excludesCollision, margin, clearTicks, ticks);
    }
}
