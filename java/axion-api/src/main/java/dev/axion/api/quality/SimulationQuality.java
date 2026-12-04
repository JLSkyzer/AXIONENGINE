package dev.axion.api.quality;

import dev.axion.api.Experimental;
import java.util.Objects;
import java.util.Optional;

/**
 * Le palier de dégradation de la simulation (25.6, SM-02) : le serveur le décide, un client n'a que celui de sa propre
 * simulation.
 *
 * @param level son rang : 0 nominal, 1 à 3 dégradé, 4 {@code SAFE}
 * @param tier son nom : {@code NORMAL}, {@code DEGRADED_1}, {@code DEGRADED_2}, {@code DEGRADED_3} ou {@code SAFE}
 * @param cause hors du nominal, la mesure et le budget qui l'expliquent
 */
@Experimental
public record SimulationQuality(int level, String tier, Optional<String> cause) {

    /**
     * Refuse un champ absent.
     *
     * @param level voir le composant
     * @param tier voir le composant
     * @param cause voir le composant
     * @throws NullPointerException si un champ manque
     */
    public SimulationQuality {
        Objects.requireNonNull(tier, "tier");
        Objects.requireNonNull(cause, "cause");
    }
}
