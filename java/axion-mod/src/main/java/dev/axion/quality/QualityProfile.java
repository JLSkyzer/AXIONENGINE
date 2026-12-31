package dev.axion.quality;

import java.util.Arrays;
import java.util.function.Function;

/**
 * Le profil de qualité de DM-18, tel que le natif le reçoit par {@code axion_set_quality} : un octet par
 * sous-système, dans l'ordre de {@link QualitySubsystem}, puis six octets nuls. Un sous-système pas encore
 * livré y vaut zéro.
 *
 * <p>La déformation y vaut zéro aussi (A418). Son niveau part assembly par assembly ({@code SET_DEFORM_LEVEL}), déjà
 * borné par celui du gouverneur ; celui du profil ne vaut que pour les assemblies que le rendu n'a pas demandées, et un
 * champ que personne ne voit n'a rien à écrire.
 */
public final class QualityProfile {

    /** Octets de la structure de DM-18. */
    public static final int BYTES = 16;

    private final byte[] levels;

    /**
     * @param level le niveau de chaque sous-système
     */
    public QualityProfile(Function<QualitySubsystem, QualityLevel> level) {
        levels = new byte[BYTES];
        for (QualitySubsystem subsystem : QualitySubsystem.values()) {
            levels[subsystem.ordinal()] =
                    subsystem.delivered() && subsystem != QualitySubsystem.DEFORMATION
                            ? (byte) level.apply(subsystem).value()
                            : 0;
        }
    }

    /** {@return la structure de DM-18, une copie} */
    public byte[] encode() {
        return levels.clone();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof QualityProfile profile && Arrays.equals(levels, profile.levels);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(levels);
    }
}
