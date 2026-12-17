package dev.axion.api.vehicle;

import dev.axion.api.Experimental;
import java.util.List;

/**
 * Les voies qu'une assembly porte (ADR-218 D2, D6, D10) : ses sections commandées et ses aiguillages, qui se lisent et,
 * sans source qui les commande, se règlent. Un réglage tient jusqu'au suivant, sauvegarde comprise ; il part au natif au
 * prochain tick. Au serveur, sur le thread autoritatif.
 */
@Experimental
public interface RailTracks {

    /** {@return les noms de ses voies, dans l'ordre de {@code rail_tracks}} */
    List<String> tracks();

    /** {@return les noms de ses sections, voie après voie} */
    List<String> sections();

    /** {@return les noms de ses aiguillages, dans l'ordre de {@code rail_switches}} */
    List<String> switches();

    /**
     * {@return la section est-elle en marche}
     *
     * @param name son nom
     * @throws IllegalArgumentException la definition n'a pas de section de ce nom
     */
    boolean sectionActive(String name);

    /**
     * {@return le rang de la branche de l'aiguillage}
     *
     * @param name son nom
     * @throws IllegalArgumentException la definition n'a pas d'aiguillage de ce nom
     */
    int switchBranch(String name);

    /**
     * Met en marche ou arrête une section sans commande.
     *
     * @param name son nom
     * @param active en marche
     * @return faux si la definition n'a pas de section de ce nom, ou qu'une source la commande
     */
    boolean setSection(String name, boolean active);

    /**
     * Mène un aiguillage sans commande sur une branche.
     *
     * @param name son nom
     * @param branch le rang de la branche, dans l'ordre de {@code branches}
     * @return faux si la definition n'a pas d'aiguillage de ce nom, qu'une source le commande, ou que le rang est hors
     *     de ses branches
     */
    boolean setSwitch(String name, int branch);
}
