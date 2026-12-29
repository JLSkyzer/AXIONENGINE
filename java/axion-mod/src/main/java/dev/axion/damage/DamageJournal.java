package dev.axion.damage;

import dev.axion.api.damage.DamageRecord;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;

/**
 * Le journal des gros dégâts (ADR-243 D7) : un anneau borné des parts qui ont absorbé plus que le seuil en un tick. La plus
 * ancienne ligne cède quand il est plein. Thread autoritatif ; les lectures rendent des copies.
 */
public final class DamageJournal {

    private final Deque<DamageRecord> lines = new ArrayDeque<>();
    private int capacity;
    private float threshold;
    private long total;

    /**
     * @param capacity le nombre de lignes gardées, au moins 1
     * @param threshold l'énergie, en joules, à partir de laquelle une part entre au journal
     */
    public DamageJournal(int capacity, float threshold) {
        configure(capacity, threshold);
    }

    /**
     * Règle le journal ; un anneau plus petit perd ses plus anciennes lignes.
     *
     * @param capacity le nombre de lignes gardées, au moins 1
     * @param threshold le seuil, en joules
     */
    public synchronized void configure(int capacity, float threshold) {
        this.capacity = Math.max(1, capacity);
        this.threshold = threshold;
        while (lines.size() > this.capacity) {
            lines.removeFirst();
        }
    }

    /**
     * {@return vrai si une part qui a absorbé cette énergie entre au journal}
     *
     * @param energy l'énergie absorbée en un tick, en joules
     */
    public synchronized boolean heavy(float energy) {
        return energy >= threshold && energy > 0f;
    }

    /**
     * Note une ligne.
     *
     * @param record la ligne
     */
    public synchronized void add(DamageRecord record) {
        Objects.requireNonNull(record, "record");
        if (lines.size() >= capacity) {
            lines.removeFirst();
        }
        lines.addLast(record);
        total++;
    }

    /**
     * {@return les dernières lignes, la plus récente d'abord, au plus {@code max}}
     *
     * @param max le nombre de lignes au plus
     */
    public synchronized List<DamageRecord> recent(int max) {
        List<DamageRecord> out = new ArrayList<>();
        var descending = lines.descendingIterator();
        while (descending.hasNext() && out.size() < Math.max(0, max)) {
            out.add(descending.next());
        }
        return List.copyOf(out);
    }

    /** {@return le nombre de lignes notées depuis le démarrage, y compris celles qui ont cédé} */
    public synchronized long total() {
        return total;
    }

    /** {@return le seuil, en joules} */
    public synchronized float threshold() {
        return threshold;
    }

    /** Vide le journal. */
    public synchronized void clear() {
        lines.clear();
    }
}
