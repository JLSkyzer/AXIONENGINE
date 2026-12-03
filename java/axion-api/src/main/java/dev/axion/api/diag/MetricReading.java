package dev.axion.api.diag;

import dev.axion.api.Experimental;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.OptionalLong;

/**
 * La valeur d'une métrique au moment de l'appel (ADR-191 D2, R-502).
 *
 * @param name son nom
 * @param kind son genre
 * @param unit son unité, telle que l'export l'écrit ({@code ns}, {@code count}…)
 * @param value la valeur : courante d'une jauge, nombre d'occurrences d'un compteur, somme des durées
 * @param count nombre de mesures d'une durée ; vide pour les autres genres
 * @param max la plus longue mesure d'une durée ; vide pour les autres genres
 * @param mean la moyenne d'une durée ; vide pour les autres genres
 */
@Experimental
public record MetricReading(String name, Kind kind, String unit, long value, OptionalLong count, OptionalLong max,
        OptionalDouble mean) {

    /** Le genre d'une métrique. */
    @Experimental
    public enum Kind {
        /** Valeur courante. */
        GAUGE,
        /** Nombre d'occurrences depuis le lancement. */
        COUNTER,
        /** Durées mesurées : somme, nombre, plus longue et moyenne. */
        DURATION
    }

    /**
     * Refuse un champ absent.
     *
     * @param name le nom
     * @param kind le genre
     * @param unit l'unité
     * @param value la valeur
     * @param count le nombre de mesures
     * @param max la plus longue
     * @param mean la moyenne
     * @throws NullPointerException si un champ manque
     */
    public MetricReading {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(unit, "unit");
        Objects.requireNonNull(count, "count");
        Objects.requireNonNull(max, "max");
        Objects.requireNonNull(mean, "mean");
    }
}
