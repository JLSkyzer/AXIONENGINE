package dev.axion.api.quality;

import dev.axion.api.Experimental;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Ce que la qualité vaut, et pourquoi (ADR-191 D7, ADR-192 D8) : le niveau de chaque sous-système livré, les crans de
 * dégradation du rendu et le palier de la simulation. Un instantané.
 *
 * <p>Le thread principal d'un client voit tout ; le thread du serveur ne voit que la simulation : {@link #subsystems()}
 * y est vide et {@link #render()} absent, le rendu étant propre à chaque joueur.
 *
 * @param subsystems les sous-systèmes livrés ; un sous-système pas encore livré n'y est pas (R-1810)
 * @param render les crans de dégradation du rendu ; absent hors du thread principal d'un client
 * @param simulation le palier de la simulation
 */
@Experimental
public record QualityProfile(List<SubsystemQuality> subsystems, Optional<RenderQuality> render,
        SimulationQuality simulation) {

    /**
     * Copie la liste et refuse un champ absent.
     *
     * @param subsystems voir le composant
     * @param render voir le composant
     * @param simulation voir le composant
     * @throws NullPointerException si un champ manque
     */
    public QualityProfile {
        subsystems = List.copyOf(subsystems);
        Objects.requireNonNull(render, "render");
        Objects.requireNonNull(simulation, "simulation");
    }

    /**
     * {@return le sous-système nommé, comme {@code skinning} ou {@code lighting}, ou vide}
     *
     * @param name son nom, celui de l'option {@code quality.<nom>}
     */
    public Optional<SubsystemQuality> subsystem(String name) {
        return subsystems.stream().filter(subsystem -> subsystem.name().equals(name)).findFirst();
    }
}
