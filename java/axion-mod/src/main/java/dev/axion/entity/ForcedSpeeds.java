package dev.axion.entity;

import dev.axion.api.physics.SpeedLimit;
import java.util.Collections;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.TreeMap;

/**
 * Les vitesses maximales que des causes forcent sur une assembly par l'API (CAP-107, ADR-211 D4). Une cause en force au
 * plus une ; plusieurs : la plus petite l'emporte, si bien que le résultat ne dépend pas de l'ordre des appels.
 *
 * <p>Thread : celui de l'assembly, au serveur.
 */
public final class ForcedSpeeds {

    private final TreeMap<String, Double> byCause = new TreeMap<>();
    private long version;

    /**
     * Force une vitesse au nom d'une cause ; la reposer la remplace.
     *
     * @param cause {@code espace:chemin}
     * @param metresPerSecond la vitesse, dans ]0 ; {@value SpeedLimit#MAX}] m/s
     * @throws IllegalArgumentException si la cause est mal formée ou la vitesse hors domaine
     */
    public void force(String cause, double metresPerSecond) {
        Causes.check(cause, "de vitesse maximale");
        if (!SpeedLimit.admits(metresPerSecond)) {
            throw new IllegalArgumentException(SpeedLimit.describe(metresPerSecond) + " (cause " + cause + ")");
        }
        Double previous = byCause.put(cause, metresPerSecond);
        if (previous == null || previous != metresPerSecond) {
            version++;
        }
    }

    /**
     * Retire ce qu'une cause forçait ; sans effet sinon.
     *
     * @param cause la cause
     */
    public void release(String cause) {
        if (byCause.remove(cause) != null) {
            version++;
        }
    }

    /** {@return la plus petite vitesse forcée, ou rien} */
    public OptionalDouble lowest() {
        return byCause.values().stream().mapToDouble(Double::doubleValue).min();
    }

    /** {@return chaque cause et sa vitesse, triées} */
    public Map<String, Double> asMap() {
        return Collections.unmodifiableMap(byCause);
    }

    /** {@return un numéro qui change à chaque changement} */
    public long version() {
        return version;
    }
}
