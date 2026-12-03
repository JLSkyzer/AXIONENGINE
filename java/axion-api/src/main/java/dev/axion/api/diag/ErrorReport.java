package dev.axion.api.diag;

import dev.axion.api.Experimental;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * Une erreur qu'AXION a journalisée (ADR-191 D2).
 *
 * @param time son heure
 * @param code son code de l'annexe A.1, {@code E-xxxx}
 * @param message la ligne du journal, sans la pile d'appels
 * @param modId le mod en cause quand AXION le connaît : écouteur, source, canal, contrôleur ou widget en faute
 */
@Experimental
public record ErrorReport(Instant time, String code, String message, Optional<String> modId) {

    /**
     * Refuse un champ absent.
     *
     * @param time l'heure
     * @param code le code
     * @param message la ligne
     * @param modId le mod, vide s'il n'est pas connu
     * @throws NullPointerException si un champ manque
     */
    public ErrorReport {
        Objects.requireNonNull(time, "time");
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(message, "message");
        Objects.requireNonNull(modId, "modId");
    }
}
