package dev.axion.diag;

import dev.axion.world.TrajectoryPlanner.Plan;

/**
 * Les métriques du chargement de trajectoire (ADR-212 D8, C-38), publiées dans l'export de {@code /axion metrics}.
 *
 * <ul>
 *   <li>opérations — colonnes demandées, et arrivées parmi celles qui manquaient à la demande ;
 *   <li>replis — colonnes neuves remises à un tick suivant, borne atteinte ; colonnes laissées parce que tout ce que
 *       le couloir y traverse serait vide sans leur chunk (ADR-212 D6) ; assemblies arrêtées devant une section non
 *       prête (ADR-212 Q2, R-648) ;
 *   <li>mémoire — colonnes tenues, et parmi elles celles dont le chunk est là ;
 *   <li>durée — la latence de la demande à l'arrivée, en ticks, totale et la plus longue.
 * </ul>
 */
public final class TrajectoryMetrics {

    /** Préfixe des métriques du chargement de trajectoire. */
    public static final String PREFIX = "axion.world.trajectory.";

    /** Les métriques du jeu, dans le registre global. */
    public static final TrajectoryMetrics GLOBAL = new TrajectoryMetrics(JavaMetrics.GLOBAL);

    private final JavaMetrics.Metric vehicles;
    private final JavaMetrics.Metric horizon;
    private final JavaMetrics.Metric held;
    private final JavaMetrics.Metric ready;
    private final JavaMetrics.Metric requested;
    private final JavaMetrics.Metric deferred;
    private final JavaMetrics.Metric arrived;
    private final JavaMetrics.Metric latencyTotal;
    private final JavaMetrics.Metric latencyMax;
    private final JavaMetrics.Metric voided;
    private final JavaMetrics.Metric stops;
    private final JavaMetrics.Metric followHolds;

    /**
     * Déclare les métriques.
     *
     * @param metrics registre où les publier
     */
    public TrajectoryMetrics(JavaMetrics metrics) {
        vehicles = metrics.gauge(PREFIX + "vehicles", "count");
        horizon = metrics.gauge(PREFIX + "horizon_ms", "ms");
        held = metrics.gauge(PREFIX + "chunks_held", "count");
        ready = metrics.gauge(PREFIX + "chunks_ready", "count");
        requested = metrics.counter(PREFIX + "chunks_requested", "count");
        deferred = metrics.counter(PREFIX + "chunks_deferred", "count");
        arrived = metrics.counter(PREFIX + "chunks_arrived", "count");
        latencyTotal = metrics.counter(PREFIX + "latency_ticks_total", "ticks");
        latencyMax = metrics.gauge(PREFIX + "latency_ticks_max", "ticks");
        voided = metrics.gauge(PREFIX + "chunks_void", "count");
        stops = metrics.counter(PREFIX + "unready_stops", "count");
        followHolds = metrics.counter(PREFIX + "follow_hold_ticks", "ticks");
    }

    /**
     * Ce qu'un tick a fait.
     *
     * @param courses véhicules qui avaient droit au chargement
     * @param plan le plan du tick
     */
    public void tick(int courses, Plan plan) {
        vehicles.set(courses);
        horizon.set(Math.round(plan.limits().horizonSeconds() * 1000));
        held.set(plan.hold().size());
        voided.set(plan.voided());
        ready.set(plan.ready());
        requested.add(plan.requested());
        deferred.add(plan.deferred());
        for (long ticks : plan.arrivals()) {
            arrived.increment();
            latencyTotal.add(ticks);
            if (ticks > latencyMax.value()) {
                latencyMax.set(ticks);
            }
        }
    }

    /** Un véhicule a été tenu un tick devant un chunk où le monde ne le suivrait pas encore (R-649). */
    public void followHold() {
        followHolds.increment();
    }

    /** Une assembly s'est arrêtée devant une section non prête, au lieu de la heurter (ADR-212 Q2, R-648). */
    public void unreadyStop() {
        stops.increment();
    }
}
