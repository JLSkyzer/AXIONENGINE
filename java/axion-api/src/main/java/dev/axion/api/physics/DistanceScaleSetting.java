package dev.axion.api.physics;

import dev.axion.api.Experimental;
import java.util.Objects;

/**
 * Le réglage de l'échelle des distances en vigueur dans une dimension, et la source qui l'a posé (ADR-207 D5, D6).
 *
 * @param scale le réglage en vigueur ; {@link DistanceScale#NONE} sans source
 * @param source qui l'a posé
 */
@Experimental
public record DistanceScaleSetting(DistanceScale scale, Source source) {

    /** Qui a posé un réglage. Le serveur l'emporte sur l'API, qui l'emporte sur le contenu d'un mod (ADR-207 Q3). */
    public enum Source {
        /** Personne : l'échelle vaut 1. */
        NONE,
        /** Le fichier de surcharges du serveur, {@code axion-server-overrides.toml}. */
        SERVER,
        /** Le mod de la dimension, par {@link PhysicsService#setDistanceScale}. */
        API,
        /** Un fichier {@code axion/dimensions/<chemin>.json} qu'un mod a enregistré. */
        CONTENT
    }

    /**
     * Valide ses deux champs.
     *
     * @param scale le réglage en vigueur
     * @param source qui l'a posé
     */
    public DistanceScaleSetting {
        Objects.requireNonNull(scale, "scale");
        Objects.requireNonNull(source, "source");
    }
}
