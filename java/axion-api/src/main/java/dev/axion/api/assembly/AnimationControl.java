package dev.axion.api.assembly;

import dev.axion.api.Stable;

import java.util.List;
import java.util.Optional;

/**
 * Pilotage des animations d'une assembly (C-37, ADR-155 D5).
 *
 * <p>Une assembly a quatre couches (R-1440), appliquées dans l'ordre sur sa pose de repos : 0 {@code BASE}
 * et 3 {@code OVERRIDE} remplacent la pose, 1 et 2 s'y ajoutent. Chacune joue un clip de l'asset à la fois,
 * passe de l'un à l'autre par un fondu, et a sa vitesse. Le serveur décide ; l'état de chaque couche voyage
 * aux clients, qui le rejouent (ADR-155 D4).
 *
 * <p>Thread : autoritatif. Une méthode qui change l'animation, appelée ailleurs, lève
 * {@link IllegalStateException} (R-1755).
 */
@Stable
public interface AnimationControl {

    /** {@return le nom de chaque clip de l'asset, dans son ordre ; vide pour un clip sans nom} */
    List<String> clips();

    /**
     * Joue un clip depuis son début, à la vitesse de la couche, par un fondu depuis ce qu'elle montrait.
     * Si le fondu porterait l'assembly au-delà de 256 pistes actives, il est coupé (R-200).
     *
     * @param clip nom du clip ; un nom que plusieurs clips portent joue le premier
     * @param layer couche, de 0 à 3
     * @param weight poids, de 0 à 1
     * @param fadeSeconds durée du fondu, en secondes ; 0 : aucun
     * @throws IllegalArgumentException si le clip est inconnu, la couche hors de 0..3, le poids hors de
     *     [0, 1], le fondu négatif ou non fini, ou si le clip porterait l'assembly au-delà de 256 pistes
     *     actives même fondu coupé
     */
    void play(String clip, int layer, float weight, float fadeSeconds);

    /**
     * Joue un clip comme {@link #play(String, int, float, float)}, la couche restreinte aux nodes nommés : les autres
     * restent à ce que montrent les couches de dessous (ADR-174 D4). Le masque reste à la couche, et s'applique aussi
     * au clip qu'elle efface ; une liste vide rend à la couche tous les nodes.
     *
     * @param clip nom du clip ; un nom que plusieurs clips portent joue le premier
     * @param layer couche, de 0 à 3
     * @param weight poids, de 0 à 1
     * @param fadeSeconds durée du fondu, en secondes ; 0 : aucun
     * @param mask noms des nodes de l'asset que la couche anime, 256 au plus ; vide : tous
     * @throws IllegalArgumentException comme {@link #play(String, int, float, float)}, ou si un node du masque est
     *     inconnu de l'asset, ou le masque trop long
     * @throws UnsupportedOperationException si l'implémentation ne connaît pas les masques
     */
    default void play(String clip, int layer, float weight, float fadeSeconds, List<String> mask) {
        throw new UnsupportedOperationException("masque d'animation non pris en charge");
    }

    /**
     * Arrête une couche par un fondu vers la pose neutre.
     *
     * @param layer couche, de 0 à 3
     * @param fadeSeconds durée du fondu, en secondes ; 0 : aucun
     * @throws IllegalArgumentException si la couche est hors de 0..3, ou le fondu négatif ou non fini
     */
    void stop(int layer, float fadeSeconds);

    /**
     * Règle la vitesse d'une couche : celle du clip qui y joue, sans saut de son temps, et celle des clips
     * qu'elle jouera.
     *
     * @param layer couche, de 0 à 3
     * @param speed vitesse ; 1 : celle du clip, négative : à rebours
     * @throws IllegalArgumentException si la couche est hors de 0..3, ou la vitesse non finie
     */
    void setSpeed(int layer, float speed);

    /**
     * Règle le poids du clip qui joue sur une couche, sans le relancer ni toucher à son fondu. Sans effet sur une
     * couche arrêtée. Une couche dont la definition pilote le poids ({@code weight_source}) garde le poids de sa
     * source : celui-ci ne se voit pas.
     *
     * @param layer couche, de 0 à 3
     * @param weight poids, de 0 à 1
     * @throws IllegalArgumentException si la couche est hors de 0..3, ou le poids hors de [0, 1]
     * @throws UnsupportedOperationException si l'implémentation ne règle pas le poids
     */
    default void setWeight(int layer, float weight) {
        throw new UnsupportedOperationException("poids d'une couche non pris en charge");
    }

    /**
     * Bascule un clip, comme l'interaction {@code toggle_animation} : le clip que la couche joue repart en sens inverse
     * de là où il en est ; sinon il part de son début, à la vitesse 1 et au poids 1.
     *
     * @param clip nom du clip
     * @param layer couche, de 0 à 3
     * @throws IllegalArgumentException comme {@link #play(String, int, float, float)}
     * @throws UnsupportedOperationException si l'implémentation ne bascule pas
     */
    default void toggle(String clip, int layer) {
        throw new UnsupportedOperationException("bascule d'un clip non prise en charge");
    }

    /**
     * {@return le nom du clip que joue une couche, ou vide si elle est arrêtée}
     *
     * @param layer couche, de 0 à 3
     * @throws IllegalArgumentException si la couche est hors de 0..3
     */
    Optional<String> playing(int layer);
}
