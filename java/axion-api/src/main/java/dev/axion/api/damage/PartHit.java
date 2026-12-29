package dev.axion.api.damage;

import dev.axion.api.Experimental;

/**
 * Une part touchée par un impact (ADR-243 D5) : son nom dans la definition, l'étape d'avant et d'après, sa santé après, et
 * l'énergie qu'elle a absorbée.
 *
 * @param part le nom de la part
 * @param stageFrom l'étape avant : 0 intacte, 1 éraflée, 2 abîmée, 3 lourde, 4 détruite, 5 détachée
 * @param stageTo l'étape après, dans le même ordre
 * @param health la santé après, de 0 à 1
 * @param energy l'énergie absorbée par la part, en joules
 */
@Experimental
public record PartHit(String part, int stageFrom, int stageTo, float health, float energy) {

    /** L'étape « détruite ». */
    public static final int DESTROYED = 4;

    /** {@return vrai si l'impact a détruit la part, ou l'a trouvée déjà détruite} */
    public boolean destroyed() {
        return stageTo >= DESTROYED;
    }
}
