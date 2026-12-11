package dev.axion.diag;

/**
 * Le temps que le portage d'entités prend au client, sur son fil principal (R-500, CAP-14), lu avec les autres métriques
 * par {@code /axion metrics export client} : au tick (le joueur porté et les autres reposés sur leur corps), à l'image
 * (posés à la pose dessinée) et dans la collision des entités avec les assemblies. Logique pure, sans Forge.
 */
public final class CarryMetrics {

    /** Les métriques du jeu, dans le registre global. */
    public static final CarryMetrics GLOBAL = new CarryMetrics(JavaMetrics.GLOBAL);

    private final JavaMetrics.Metric tickNanos;
    private final JavaMetrics.Metric frameNanos;
    private final JavaMetrics.Metric collideNanos;

    /**
     * @param metrics le registre qui les porte
     */
    public CarryMetrics(JavaMetrics metrics) {
        tickNanos = metrics.counter("axion.carry.client_tick_ns", "ns");
        frameNanos = metrics.counter("axion.carry.client_frame_ns", "ns");
        collideNanos = metrics.counter("axion.carry.client_collide_ns", "ns");
    }

    /**
     * Le portage d'un tick.
     *
     * @param nanos sa durée
     */
    public void ticked(long nanos) {
        tickNanos.add(nanos);
    }

    /**
     * Le portage d'une image.
     *
     * @param nanos sa durée
     */
    public void framed(long nanos) {
        frameNanos.add(nanos);
    }

    /**
     * Une collision d'entité contre les assemblies.
     *
     * @param nanos sa durée
     */
    public void collided(long nanos) {
        collideNanos.add(nanos);
    }

    /** {@return la durée cumulée des trois, en nanosecondes} */
    public long totalNanos() {
        return tickNanos.value() + frameNanos.value() + collideNanos.value();
    }

    /** {@return la durée cumulée de la collision, en nanosecondes} */
    public long collideNanos() {
        return collideNanos.value();
    }

    /** {@return la durée cumulée à l'image, en nanosecondes} */
    public long frameNanos() {
        return frameNanos.value();
    }
}
