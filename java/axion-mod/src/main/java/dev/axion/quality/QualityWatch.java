package dev.axion.quality;

import dev.axion.api.quality.QualityProfile;
import java.util.Optional;
import java.util.function.BiFunction;

/**
 * Le dernier instantané de la qualité vu par un thread, et ce qui a changé depuis (ADR-191 D7, R-1769). Un seul thread
 * s'en sert. Logique pure.
 */
public final class QualityWatch {

    private final BiFunction<QualityProfile, QualityProfile, Optional<String>> difference;
    private final QualityProfile start;
    private QualityProfile last;

    /**
     * @param difference ce qui sépare deux instantanés, en une ligne, ou vide
     * @param start l'instantané de départ, ou {@code null} pour que le premier vu serve de départ
     */
    public QualityWatch(BiFunction<QualityProfile, QualityProfile, Optional<String>> difference,
            QualityProfile start) {
        this.difference = difference;
        this.start = start;
        this.last = start;
    }

    /**
     * {@return ce qui a changé depuis l'instantané précédent, ou vide} L'instantané donné devient le précédent.
     *
     * @param now l'instantané présent
     */
    public Optional<String> observe(QualityProfile now) {
        QualityProfile before = last;
        last = now;
        return before == null ? Optional.empty() : difference.apply(before, now);
    }

    /** Repart de l'instantané de départ. */
    public void reset() {
        last = start;
    }
}
