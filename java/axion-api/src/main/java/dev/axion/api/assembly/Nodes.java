package dev.axion.api.assembly;

import dev.axion.api.Experimental;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.world.phys.Vec3;

/**
 * L'état des nodes d'une assembly, par leur nom dans le modèle (ADR-190 D5, CAP-11) : ce que les actions
 * d'interaction d'ADR-174 D3 font, un mod le fait ici, avec les mêmes bornes, la même sauvegarde
 * ({@code axion:nodes}) et la même réplication aux joueurs.
 *
 * <p>Un état n'est pas un instant : il tient jusqu'à ce qu'on le change, survit au rechargement du chunk et au
 * redémarrage. Au plus 256 nodes d'une assembly portent un état changé.
 *
 * <p>Thread : autoritatif. Une assembly dont la definition n'est pas encore compilée n'a pas encore de nodes.
 */
@Experimental
public interface Nodes {

    /** {@return les noms des nodes du modèle de l'assembly, dans l'ordre de l'asset ; vide avant compilation} */
    List<String> names();

    /**
     * {@return vrai si le node est caché par une action}
     *
     * @param node son nom
     * @throws IllegalArgumentException si le modèle n'a pas ce node, ou n'est pas encore compilé
     */
    boolean isHidden(String node);

    /**
     * {@return l'émission posée sur le node, vide sans}
     *
     * @param node son nom
     * @throws IllegalArgumentException si le modèle n'a pas ce node, ou n'est pas encore compilé
     */
    OptionalDouble emissive(String node);

    /**
     * {@return la teinte posée sur le node ({@code r, g, b}), vide sans}
     *
     * @param node son nom
     * @throws IllegalArgumentException si le modèle n'a pas ce node, ou n'est pas encore compilé
     */
    Optional<Vec3> color(String node);

    /**
     * {@return le node montré à la place de celui-ci par un remplacement, vide sans}
     *
     * @param node son nom
     * @throws IllegalArgumentException si le modèle n'a pas ce node, ou n'est pas encore compilé
     */
    Optional<String> swappedWith(String node);

    /**
     * Cache un node, quel que soit son canal {@code visibility} ({@code hide_node}).
     *
     * @param node son nom
     * @throws IllegalArgumentException si le modèle n'a pas ce node, ou n'est pas encore compilé
     * @throws IllegalStateException si 256 nodes portent déjà un état
     */
    void hide(String node);

    /**
     * Lève le masque d'un {@link #hide} ou d'un {@code hide_node} ({@code show_node}).
     *
     * @param node son nom
     * @throws IllegalArgumentException si le modèle n'a pas ce node, ou n'est pas encore compilé
     */
    void show(String node);

    /**
     * Montre un autre node à la place de celui-ci ({@code swap_mesh}) : le node est caché, le remplaçant montré. Le
     * remplaçant d'avant retourne à l'ombre ; sans remplaçant, l'original revient.
     *
     * @param node le node remplacé
     * @param with le remplaçant, {@code null} pour revenir à l'original
     * @throws IllegalArgumentException si le modèle n'a pas l'un des deux, si ce sont les mêmes, ou s'il n'est pas
     *     encore compilé
     * @throws IllegalStateException si 256 nodes portent déjà un état
     */
    void swapMesh(String node, String with);

    /**
     * Pose l'émission d'un node, qui remplace celle de son canal ({@code set_material_param emissive}).
     *
     * @param node son nom
     * @param value de 0 à 16
     * @throws IllegalArgumentException si le modèle n'a pas ce node, si la valeur sort de ses bornes, ou avant
     *     compilation
     * @throws IllegalStateException si 256 nodes portent déjà un état
     */
    void setEmissive(String node, double value);

    /**
     * Pose la teinte d'un node, qui remplace celle de son canal ({@code set_material_param color}).
     *
     * @param node son nom
     * @param rgb trois composantes, chacune de 0 à 4
     * @throws IllegalArgumentException si le modèle n'a pas ce node, si une composante sort de ses bornes, ou avant
     *     compilation
     * @throws IllegalStateException si 256 nodes portent déjà un état
     */
    void setColor(String node, Vec3 rgb);
}
