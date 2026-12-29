package dev.axion.api.assembly;

import dev.axion.api.Experimental;

/**
 * Jusqu'où le terrain devant un engin est prêt (CAP-130, ADR-233) : la distance, le long de sa vitesse, avant le premier chunk
 * que le monde ne suivrait pas, au sens de R-649.
 *
 * <p>Un chunk est suivi quand il est complet et que ses entités sont chargées : Minecraft ne fait le tick d'une entité, et donc
 * n'emmène ses passagers, que là. C'est le test même que le serveur applique pour retenir un engin devant un chunk absent ; cette
 * lecture ne retient rien, et ne ralentit rien : un mod qui veut ralentir pose lui-même {@link Assembly#forceMaxSpeed}.
 *
 * @param horizon la portée demandée, en blocs, dans ]0 ; {@value Assembly#MAX_TERRAIN_HORIZON}]
 * @param distance les blocs, dans [0 ; {@code horizon}], le long de sa vitesse horizontale, avant le bord du premier chunk non
 *     suivi ; {@code horizon} quand {@link #ready()}
 * @param ready vrai si aucun chunk non suivi n'est atteint sur {@code horizon} blocs : un engin immobile, ou plus lent que
 *     {@value Assembly#MIN_TERRAIN_SPEED} m/s (au-dessous, le serveur ne retient plus), n'a rien devant lui
 */
@Experimental
public record TerrainAhead(double horizon, double distance, boolean ready) {

    /**
     * Valide la lecture.
     *
     * @param horizon la portée
     * @param distance la distance
     * @param ready vrai si tout est prêt sur la portée
     * @throws IllegalArgumentException si les bornes ne tiennent pas, ou si {@code ready} et {@code distance} se contredisent
     */
    public TerrainAhead {
        if (!(horizon > 0) || horizon > Assembly.MAX_TERRAIN_HORIZON) {
            throw new IllegalArgumentException("horizon : " + horizon + " blocs, dans ]0 ; " + Assembly.MAX_TERRAIN_HORIZON
                    + "] attendus");
        }
        if (!(distance >= 0) || distance > horizon) {
            throw new IllegalArgumentException("distance : " + distance + " blocs, dans [0 ; " + horizon + "] attendus");
        }
        if (ready && distance != horizon) {
            throw new IllegalArgumentException("un terrain prêt sur tout l'horizon a pour distance l'horizon");
        }
    }
}
