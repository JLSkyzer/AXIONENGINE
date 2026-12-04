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
     * La surcharge a mené la simulation à son palier {@code SAFE} (ADR-192 D5) : seules les assemblies dont un joueur
     * tient les commandes, et ce qui leur est attaché, sont simulées ; les autres sont figées, sans rien perdre, et
     * reprennent à la remontée.
     */
    SAFE,
    /**
     * Le moteur ne tourne pas : pas encore démarré, désactivé au démarrage, ou son contexte natif ne répond plus. Les
     * assemblies sont inertes et leurs données gardées (R-410).
     */
    DISABLED
}
