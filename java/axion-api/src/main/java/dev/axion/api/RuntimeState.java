package dev.axion.api;

/**
 * Où en est le moteur (ADR-191 D1, C-02). {@link AxionApi#stateCauses()} dit pourquoi, quand ce n'est pas
 * {@link #READY}.
 */
@Experimental
public enum RuntimeState {
    /** Le moteur tourne à son régime nominal. */
    READY,
    /** Le moteur tourne, en réduit : un palier de dégradation de la simulation, ou un hook désactivé. */
    DEGRADED,
    /**
     * Le moteur ne tourne pas : pas encore démarré, désactivé au démarrage, ou son contexte natif ne répond plus. Les
     * assemblies sont inertes et leurs données gardées (R-410).
     */
    DISABLED
}
