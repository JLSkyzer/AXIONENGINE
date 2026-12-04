package dev.axion.diag;

import java.util.ArrayDeque;
import java.util.OptionalDouble;

/**
 * Le TPS d'un serveur distant, estimé de son heure telle que le client la voit (ADR-192 D8) : le client la fait avancer
 * lui-même et le serveur la recale chaque seconde. Moyenne sur cinq secondes glissantes, d'une seconde au moins, jamais
 * au-dessus de 20. Logique pure.
 */
public final class TickRate {

    private static final long WINDOW_NANOS = 5_000_000_000L;
    private static final long ENOUGH_NANOS = 1_000_000_000L;

    private record Sample(long gameTime, long nanos) {}

    private final ArrayDeque<Sample> samples = new ArrayDeque<>();

    /**
     * Note l'heure du monde.
     *
     * @param gameTime ticks de ce monde ; une heure qui recule — un autre monde — repart de zéro
     * @param nanos horloge monotone
     */
    public void sample(long gameTime, long nanos) {
        if (!samples.isEmpty() && gameTime < samples.peekLast().gameTime()) {
            samples.clear();
        }
        samples.addLast(new Sample(gameTime, nanos));
        while (samples.size() > 2 && nanos - samples.peekFirst().nanos() > WINDOW_NANOS) {
            samples.removeFirst();
        }
    }

    /** Oublie les relevés. */
    public void forget() {
        samples.clear();
    }

    /** {@return les ticks par seconde, ou vide avant une seconde de relevés} */
    public OptionalDouble tps() {
        if (samples.size() < 2) {
            return OptionalDouble.empty();
        }
        Sample first = samples.peekFirst();
        Sample last = samples.peekLast();
        long elapsed = last.nanos() - first.nanos();
        if (elapsed < ENOUGH_NANOS) {
            return OptionalDouble.empty();
        }
        return OptionalDouble.of(Math.min(20.0, (last.gameTime() - first.gameTime()) * 1.0e9 / elapsed));
    }
}
