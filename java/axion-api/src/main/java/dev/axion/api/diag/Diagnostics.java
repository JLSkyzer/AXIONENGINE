package dev.axion.api.diag;

import dev.axion.api.Experimental;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Ce que le moteur dit de lui-même (ADR-191 D2) : ses erreurs récentes et ses métriques, pour ce processus — le serveur,
 * le client, ou les deux en solo. Rien n'est écrit ni envoyé.
 */
@Experimental
public interface Diagnostics {

    /** Un diagnostic qui n'a rien à dire : ni erreur ni métrique. */
    Diagnostics NONE = new Diagnostics() {
        @Override
        public List<ErrorReport> recentErrors() {
            return List.of();
        }

        @Override
        public Optional<MetricReading> metric(String name) {
            Objects.requireNonNull(name, "name");
            return Optional.empty();
        }
    };

    /**
     * {@return les erreurs {@code E-xxxx} qu'AXION a journalisées en avertissement ou en erreur, les 500 dernières au
     * plus, la plus ancienne d'abord} Copie à chaque appel. Thread : quelconque.
     */
    List<ErrorReport> recentErrors();

    /**
     * {@return la métrique de ce nom, telle que {@code /axion metrics export} l'écrit ; vide si ce nom n'existe pas ou
     * si le moteur ne tourne pas}
     *
     * <p>Thread : le thread autoritatif ou le thread principal du client. Coût : l'export complet des métriques est
     * composé puis lu à chaque appel — pour un contrôle ou une commande, pas pour chaque tick.
     *
     * @param name le nom de la métrique, par exemple {@code axion.budget.sim_ns_per_tick.consumed}
     */
    Optional<MetricReading> metric(String name);
}
