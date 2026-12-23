package dev.axion.api.assembly;

import dev.axion.api.Experimental;

/**
 * Suit, au serveur, l'apparition, la disparition, le changement d'échelle et le contact avec un fluide des assemblies
 * (ADR-187 D1, ADR-189, ADR-213, CAP-11, CAP-84) : un registre de véhicules, un garage, une plaque, une gerbe. Un mod l'enregistre avec {@link dev.axion.api.content.ContentRegistrar#registerAssemblyListener} ;
 * AXION l'appelle sur le thread autoritatif, dans l'ordre des mods puis de leur enregistrement.
 *
 * <p>Chaque méthode a un défaut : un écouteur ne redéfinit que ce qui l'intéresse. Une exception est journalisée en
 * nommant son mod ; au bout de {@code content.listener_strikes} exceptions de suite, l'écouteur est désactivé pour la
 * session.
 */
@Experimental
public interface AssemblyListener {

    /** Pourquoi une assembly apparaît ou disparaît. */
    enum Cause {
        /**
         * Apparue : une commande, l'API, un objet — ou l'arrivée d'une assembly qui a changé de monde, que son UUID, déjà
         * connu d'un {@link #LEFT_DIMENSION}, reconnaît.
         */
        CREATED,
        /** Relue : le chunk qui la porte, un redémarrage, le journal. */
        LOADED,
        /** Tuée ou retirée. */
        DESTROYED,
        /**
         * Son chunk se décharge, le joueur qui la gardait s'en va, ou son monde se ferme — arrêt du serveur compris ;
         * elle reviendra relue.
         */
        UNLOADED,
        /** Elle quitte son monde pour un autre. */
        LEFT_DIMENSION
    }

    /**
     * L'assembly vient d'entrer dans un monde. Son corps de simulation peut ne pas encore exister : les chargements de
     * corps se font sous budget (R-1730).
     *
     * @param assembly l'assembly
     * @param cause {@link Cause#CREATED} ou {@link Cause#LOADED}
     */
    default void added(Assembly assembly, Cause cause) {}

    /**
     * L'assembly quitte son monde. Elle y est encore lisible.
     *
     * <p>Toute sortie est dite une fois et une seule, quelle que soit sa voie : chaque {@link #added} a son
     * {@code removed}. Une assembly que le serveur cesse seulement de suivre n'est pas sortie. À {@link Cause#UNLOADED}
     * par son chunk, ses données sont déjà écrites sur le disque et son corps de simulation est rendu : les modifier là
     * ne les garde pas. Par un changement de monde, {@link Cause#LEFT_DIMENSION} vient avant le {@link Cause#CREATED} de
     * l'autre monde.
     *
     * @param assembly l'assembly
     * @param cause {@link Cause#DESTROYED}, {@link Cause#UNLOADED} ou {@link Cause#LEFT_DIMENSION}
     */
    default void removed(Assembly assembly, Cause cause) {}

    /**
     * Le corps de l'assembly vient d'être recréé à une autre échelle (ADR-189) : {@code setScale}, {@code /axion scale}, ou
     * la reprise d'une échelle gardée que le plafond de variantes avait refusée. Appelée une fois la reliure faite ; l'assembly
     * lit déjà sa nouvelle échelle, et son corps de simulation est recréé au tick suivant.
     *
     * @param assembly l'assembly
     * @param from le facteur d'instance qu'elle tenait
     * @param to le facteur d'instance qu'elle tient
     */
    default void scaled(Assembly assembly, double from, double to) {}

    /**
     * Un corps de l'assembly vient de toucher un fluide, ou de le quitter (ADR-213 tranche 6, CAP-84) : sa part immergée,
     * lue du natif à chaque tick, passe de 0 à plus de 0, ou retombe à 0. Une coque qui flotte en reste là : l'événement
     * dit le moment du contact, jamais l'état. Il porte la vitesse du corps à ce tick, pour qu'un mod règle la gerbe, le
     * son ou l'embrun sur la force de l'entrée dans l'eau. Un corps que sa première pose trouve déjà dans l'eau entre une
     * fois, au premier tick où le natif le rapporte.
     *
     * @param assembly l'assembly
     * @param contact le contact
     */
    default void fluidContact(Assembly assembly, FluidContact contact) {}
}
