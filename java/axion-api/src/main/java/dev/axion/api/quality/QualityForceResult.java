package dev.axion.api.quality;

import dev.axion.api.Experimental;
import java.util.Objects;
import java.util.Optional;

/**
 * Ce qu'est devenue une demande de niveau de qualité (ADR-192 D10, R-848).
 *
 * @param status l'issue
 * @param hold la prise ; présente seulement si le niveau est tenu
 * @param message ce qui a refusé la demande, en clair ; vide si le niveau est tenu
 */
@Experimental
public record QualityForceResult(Status status, Optional<QualityHold> hold, String message) {

    /** L'issue d'une demande. */
    public enum Status {
        /** Tenu : le niveau s'applique jusqu'à ce que la prise soit rendue. */
        HELD,
        /** Aucun sous-système de ce nom. */
        UNKNOWN_SUBSYSTEM,
        /** Le sous-système, ou ce niveau, n'est pas encore livré (R-1810). */
        NOT_DELIVERED,
        /** Le joueur le force lui-même, par une option, une commande ou {@code render.backend} : un mod ne le change pas. */
        PLAYER_FORCED,
        /** Un mod le tient déjà. */
        ALREADY_HELD,
        /** Ce fournisseur de l'API ne force aucune qualité. */
        UNAVAILABLE
    }

    /**
     * Refuse un champ absent, et une prise qui ne va pas avec l'issue.
     *
     * @param status voir le composant
     * @param hold voir le composant
     * @param message voir le composant
     * @throws NullPointerException si un champ manque
     * @throws IllegalArgumentException si la prise est présente sans {@code HELD}, ou absente avec lui
     */
    public QualityForceResult {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(hold, "hold");
        Objects.requireNonNull(message, "message");
        if (hold.isPresent() != (status == Status.HELD)) {
            throw new IllegalArgumentException("une prise accompagne HELD, et lui seul : " + status);
        }
    }

    /** {@return vrai si le niveau est tenu} */
    public boolean granted() {
        return status == Status.HELD;
    }

    /**
     * {@return une demande tenue}
     *
     * @param hold la prise
     */
    public static QualityForceResult held(QualityHold hold) {
        return new QualityForceResult(Status.HELD, Optional.of(hold), "");
    }

    /**
     * {@return une demande refusée}
     *
     * @param status l'issue, autre que {@code HELD}
     * @param message ce qui l'a refusée
     */
    public static QualityForceResult refused(Status status, String message) {
        return new QualityForceResult(status, Optional.empty(), message);
    }
}
