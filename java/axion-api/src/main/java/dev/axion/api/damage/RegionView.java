package dev.axion.api.damage;

import dev.axion.api.Experimental;
import java.util.Objects;

/**
 * Ce qu'une région de tôle montre (ADR-243 D16) : la grille de nœuds que les chocs déplacent, et de combien. Une grande pièce est
 * pavée en plusieurs régions, nommées {@code <pièce>.t0}, {@code <pièce>.t1}…
 *
 * @param name le nom de la région, celui que la definition ou le compilateur lui a donné
 * @param part le nom de la part qui la porte
 * @param nodesX ses nœuds le long de son axe {@code x}
 * @param nodesY le long de son axe {@code y}
 * @param nodesZ le long de son axe {@code z}
 * @param maxDisplacement le plus grand déplacement d'un nœud, en mètres
 * @param meanDisplacement le déplacement moyen de ses nœuds, en mètres
 * @param maxStrain la plus grande déformation relative le long d'une arête de la grille
 * @param tornCells ses cellules déchirées
 * @param ruptured vrai si elle a cédé, déchirée ou surchargée, et n'est pas redressée (R-1282, R-1283)
 */
@Experimental
public record RegionView(String name, String part, int nodesX, int nodesY, int nodesZ, float maxDisplacement,
        float meanDisplacement, float maxStrain, int tornCells, boolean ruptured) {

    /**
     * Valide ses composants.
     *
     * @param name le nom de la région, celui que la definition ou le compilateur lui a donné
     * @param part le nom de la part qui la porte
     * @param nodesX ses nœuds le long de son axe {@code x}
     * @param nodesY le long de son axe {@code y}
     * @param nodesZ le long de son axe {@code z}
     * @param maxDisplacement le plus grand déplacement d'un nœud, en mètres
     * @param meanDisplacement le déplacement moyen de ses nœuds, en mètres
     * @param maxStrain la plus grande déformation relative le long d'une arête de la grille
     * @param tornCells ses cellules déchirées
     * @param ruptured vrai si elle a cédé, déchirée ou surchargée, et n'est pas redressée (R-1282, R-1283)
     * @throws NullPointerException si un nom est {@code null}
     */
    public RegionView {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(part, "part");
    }

    /** {@return le nombre de ses nœuds} */
    public int nodes() {
        return nodesX * nodesY * nodesZ;
    }

    /** {@return vrai si un nœud a bougé ou si une cellule est déchirée} */
    public boolean isDeformed() {
        return maxDisplacement > 0f || tornCells > 0;
    }
}
