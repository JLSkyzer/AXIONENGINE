package dev.axion.entity;

import dev.axion.api.physics.DistanceScale;
import java.util.Collections;
import java.util.Comparator;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

/**
 * L'échelle des distances que des causes posent sur une assembly par l'API (A181, CAP-117) : elle remplace pour elle
 * celle de sa dimension. Une cause en pose au plus une ; plusieurs : la plus petite échelle l'emporte, puis les axes
 * horizontaux, puis la plus grande bande — le résultat ne dépend pas de l'ordre des appels, et la plus prudente gagne.
 *
 * <p>Thread : celui de l'assembly, au serveur.
 */
public final class OwnDistanceScales {

    /** La plus prudente d'abord : la plus petite échelle, les axes horizontaux, la plus grande bande. */
    private static final Comparator<DistanceScale> PRUDENCE = Comparator.comparingDouble(DistanceScale::scale)
            .thenComparing(DistanceScale::axes)
            .thenComparing(Comparator.comparingDouble(DistanceScale::near).reversed())
            .thenComparing(Comparator.comparingDouble(DistanceScale::far).reversed());

    private final TreeMap<String, DistanceScale> byCause = new TreeMap<>();
    private long version;

    /**
     * Pose un réglage au nom d'une cause ; le reposer le remplace.
     *
     * @param cause {@code espace:chemin}
     * @param scale le réglage ; {@link DistanceScale#NONE} exempte l'assembly
     * @throws IllegalArgumentException si la cause est mal formée
     * @throws NullPointerException si {@code scale} est {@code null}
     */
    public void set(String cause, DistanceScale scale) {
        Objects.requireNonNull(scale, "scale");
        Causes.check(cause, "d'échelle des distances");
        DistanceScale previous = byCause.put(cause, scale);
        if (!scale.equals(previous)) {
            version++;
        }
    }

    /**
     * Retire ce qu'une cause avait posé.
     *
     * @param cause la cause
     * @return vrai si elle avait posé un réglage
     */
    public boolean release(String cause) {
        if (byCause.remove(cause) == null) {
            return false;
        }
        version++;
        return true;
    }

    /** {@return le réglage qui l'emporte, vide sans cause} */
    public Optional<DistanceScale> inForce() {
        return byCause.values().stream().min(PRUDENCE);
    }

    /** {@return chaque cause et son réglage, triées} */
    public Map<String, DistanceScale> asMap() {
        return Collections.unmodifiableMap(byCause);
    }

    /** {@return un numéro qui change à chaque changement} */
    public long version() {
        return version;
    }
}
