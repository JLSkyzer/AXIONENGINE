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
 * <p>Un node caché l'est tant qu'<b>une</b> cause tient, et chacune se retire seule (CAP-39), comme le gel d'une
 * assembly : {@code axion:action} pour les actions des definitions ({@code hide_node}), {@code axion:swap} pour un
 * remplacement, {@code <modId>:api} pour un mod qui ne nomme pas la sienne, ou celle qu'il nomme — un
 * {@code espace:chemin} en minuscules, de 256 caractères au plus ; seize à la fois par node.
 *
 * <p>Thread : autoritatif. Une assembly dont la definition n'est pas encore compilée n'a pas encore de nodes.
 */
@Experimental
public interface Nodes {

    /** {@return les noms des nodes du modèle de l'assembly, dans l'ordre de l'asset ; vide avant compilation} */
    List<String> names();

    /**
     * {@return vrai si le node est caché, par quelque cause que ce soit}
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
     * Cache un node, quel que soit son canal {@code visibility}, par la cause de l'appelant : {@code <modId>:api}, lue
     * sur la pile des appels ({@code axion:api} si aucun mod n'y est).
     *
     * @param node son nom
     * @throws IllegalArgumentException si le modèle n'a pas ce node, ou n'est pas encore compilé
     * @throws IllegalStateException si 256 nodes portent déjà un état, ou le node seize causes
     */
    void hide(String node);

    /**
     * Retire la cause de l'appelant ({@code <modId>:api}) ; s'il n'en tenait aucune, montre ce qu'un remplacement avait
     * caché. Les causes des autres tiennent : pour lever celle d'une definition, {@code show(node, "axion:action")}.
     *
     * @param node son nom
     * @throws IllegalArgumentException si le modèle n'a pas ce node, ou n'est pas encore compilé
     */
    void show(String node);

    /**
     * Cache un node par une cause qu'on nomme, retirable seule.
     *
     * @param node son nom
     * @param cause {@code espace:chemin} en minuscules ; déjà tenue, rien ne change
     * @throws IllegalArgumentException si le modèle n'a pas ce node, n'est pas encore compilé, ou la cause est mal formée
     * @throws IllegalStateException si 256 nodes portent déjà un état, ou le node seize causes
     * @throws UnsupportedOperationException pour une implémentation qui ne cache pas par cause
     */
    default void hide(String node, String cause) {
        throw new UnsupportedOperationException("hide : ces nodes ne se cachent pas par cause");
    }

    /**
     * Retire cette cause, et elle seule : le node reste caché tant qu'une autre tient.
     *
     * @param node son nom
     * @param cause la cause à retirer ; non tenue, rien ne change
     * @throws IllegalArgumentException si le modèle n'a pas ce node, n'est pas encore compilé, ou la cause est mal formée
     * @throws UnsupportedOperationException pour une implémentation qui ne cache pas par cause
     */
    default void show(String node, String cause) {
        throw new UnsupportedOperationException("show : ces nodes ne se cachent pas par cause");
    }

    /**
     * {@return ce qui cache le node, dans l'ordre de la pose ; vide s'il est montré}
     *
     * @param node son nom
     * @throws IllegalArgumentException si le modèle n'a pas ce node, ou n'est pas encore compilé
     */
    default List<String> hiddenBy(String node) {
        return List.of();
    }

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
