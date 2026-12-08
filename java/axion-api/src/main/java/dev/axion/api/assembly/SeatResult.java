package dev.axion.api.assembly;

import dev.axion.api.Experimental;

/**
 * Ce qu'est devenue une demande d'asseoir une entité à un siège ({@link Assembly#seat}, ADR-199 D2).
 *
 * @param status l'issue
 * @param message la clé de traduction de la raison d'un refus d'écouteur ; sinon ce qui l'a empêchée, en clair ; vide
 *     si elle est assise
 */
@Experimental
public record SeatResult(Status status, String message) {

    /** L'issue d'une demande. */
    public enum Status {
        /** Assise ; ou elle l'était déjà à ce siège. */
        SEATED,
        /** La definition n'a pas de siège de ce nom, ou elle n'est pas encore prête. */
        UNKNOWN_SEAT,
        /** Quelqu'un d'autre occupe ce siège. */
        OCCUPIED,
        /** Un écouteur l'a refusée ({@link SeatListener#allowEnter}) : {@code message} porte sa clé. */
        REFUSED,
        /** Minecraft refuse la montée : l'entité est retirée, c'est l'assembly elle-même, ou elle est ailleurs. */
        CANNOT_RIDE
    }

    /** {@return vrai si l'entité est assise} */
    public boolean seated() {
        return status == Status.SEATED;
    }

    /** {@return une entité assise} */
    public static SeatResult ok() {
        return new SeatResult(Status.SEATED, "");
    }
}
