package dev.axion.api.assembly;

import dev.axion.api.Experimental;

/**
 * Ce qu'est devenue une demande sur un joint ({@link Joints#drive}, {@link Joints#release}, ADR-216 D2). Une demande
 * refusée ne change rien.
 */
@Experimental
public enum JointResult {
    /** La commande est tenue ; elle vaut dès le tick qui suit. */
    APPLIED,
    /** La commande de l'API est rendue. */
    RELEASED,
    /** {@link Joints#release} : l'API ne tenait rien sur ce joint. */
    NOT_HELD,
    /** La definition n'a pas de joint de ce nom, ou elle n'est pas encore prête. */
    UNKNOWN_JOINT,
    /** Son joint n'a pas de moteur déclarant {@code max_force} et {@code max_speed}. */
    NOT_COMMANDABLE,
    /** Il suit un autre joint par un couplage : on commande celui qui mène. */
    COUPLED_FOLLOWER,
    /** Il est rompu. */
    BROKEN,
    /** Une cible sur un moteur en vitesse. */
    NOT_A_SERVO,
    /** Une valeur n'est pas finie. */
    NOT_FINITE,
    /**
     * Une valeur sort des bornes : une cible hors des limites du joint, une vitesse au-delà de {@code max_speed} (ou
     * négative pour la rampe d'un servo), une force négative ou au-delà de {@code max_force}. Elle est refusée, jamais
     * tronquée.
     */
    OUT_OF_BOUNDS;

    /** {@return vrai si la demande a été suivie} */
    public boolean accepted() {
        return this == APPLIED || this == RELEASED;
    }
}
