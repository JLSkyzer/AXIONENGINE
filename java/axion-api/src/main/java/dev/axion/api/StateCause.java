package dev.axion.api;

import java.util.Objects;
import java.util.Optional;

/**
 * Une cause de l'état du moteur (ADR-191 D1).
 *
 * @param code le code {@code E-xxxx} de l'annexe A.1 quand la cause en a un ; vide pour une désactivation voulue ou un
 *     palier de dégradation
 * @param message la cause en une ligne lisible, en français comme le journal
 */
@Experimental
public record StateCause(Optional<String> code, String message) {

    /**
     * Refuse un champ absent.
     *
     * @param code le code, vide s'il n'y en a pas
     * @param message la cause
     * @throws NullPointerException si un champ manque
     */
    public StateCause {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(message, "message");
    }
}
