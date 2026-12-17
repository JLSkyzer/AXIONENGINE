package dev.axion.world;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Le planificateur de trajectoire des véhicules pilotés (ADR-212 D2, D3, CAP-35) : à chaque tick, les colonnes de
 * chunks que chacun doit tenir devant lui, les plus proches d'abord.
 *
 * <p>La course est un arc à taux de lacet constant, extrapolé de la pose, de la vitesse horizontale et du taux de
 * lacet. Le couloir est l'emprise du véhicule, ensemble attaché compris, élargie de {@link #MARGIN_BLOCKS} : un
 * carré de cette demi-largeur posé sur des points de la course tous les {@link #STEP_BLOCKS} blocs, jusqu'à
 * l'horizon. Chaque colonne prend pour temps d'arrivée le premier point qui la touche.
 *
 * <p>Les bornes laissent toujours les colonnes les plus lointaines : par véhicule, puis par dimension, puis sur les
 * seules colonnes neuves du tick, celles déjà tenues se renouvelant. Logique <b>pure</b> (sans Forge) ; la demande des
 * chunks est faite par {@code dev.axion.forge}. Sur le thread du serveur seul.
 */
public final class TrajectoryPlanner {

    /** Une colonne de chunks d'une dimension. */
    public record Column(long dimension, int x, int z) {}

    /**
     * La course d'un véhicule, en blocs et en secondes.
     *
     * @param dimension clé de sa dimension
     * @param x abscisse de sa pose
     * @param z cote de sa pose
     * @param vx vitesse horizontale vers l'est, en m/s
     * @param vz vitesse horizontale vers le sud, en m/s
     * @param yawRate vitesse de rotation autour de la verticale (+y), en rad/s
     * @param reach demi-largeur de ce qu'il occupe, ensemble attaché compris, en blocs
     */
    public record Course(long dimension, double x, double z, double vx, double vz, double yawRate, double reach) {}

    /**
     * Les bornes du chargement (ADR-212 D3) ; {@code 0} à l'une d'elles le coupe.
     *
     * @param horizonSeconds durée de course anticipée
     * @param perVehicle colonnes tenues au plus par véhicule
     * @param perDimension colonnes tenues au plus par dimension
     * @param requestsPerTick colonnes neuves demandées au plus par tick
     */
    public record Limits(double horizonSeconds, int perVehicle, int perDimension, int requestsPerTick) {

        /** La part de l'horizon et des demandes que garde chaque palier de FM-21 (0 : nominal ; 4 : SAFE). */
        private static final double[] LEVEL_SHARE = {1.0, 0.75, 0.5, 0.375, 0.25};

        /** {@return vrai si une borne est nulle : rien ne se charge} */
        public boolean off() {
            return !(horizonSeconds > 0) || perVehicle <= 0 || perDimension <= 0 || requestsPerTick <= 0;
        }

        /**
         * {@return les bornes d'un palier : l'horizon et les demandes réduits, jamais jusqu'à couper}
         *
         * @param level palier de la dégradation de la simulation, 0 à 4
         */
        public Limits degraded(int level) {
            double share = LEVEL_SHARE[Math.max(0, Math.min(level, LEVEL_SHARE.length - 1))];
            int requests = requestsPerTick <= 0 ? requestsPerTick
                    : Math.max(1, (int) Math.floor(requestsPerTick * share));
            return new Limits(horizonSeconds * share, perVehicle, perDimension, requests);
        }
    }

    /**
     * Le plan d'un tick.
     *
     * @param hold les colonnes à tenir, les plus proches d'abord
     * @param requested celles qui n'étaient pas tenues au tick précédent
     * @param deferred les neuves laissées à un tick suivant, borne atteinte
     * @param ready les colonnes tenues dont le chunk est là
     * @param arrivals ticks de la demande à l'arrivée des chunks arrivés à ce tick, pour ceux qui manquaient à la
     *     demande
     * @param limits les bornes appliquées, palier compris
     */
    public record Plan(List<Column> hold, int requested, int deferred, int ready, List<Long> arrivals,
            Limits limits) {}

    /** La marge de chaque côté de l'emprise, en blocs : ce que la course prédite a d'incertain à courte distance. */
    static final double MARGIN_BLOCKS = 8.0;

    /** L'écart entre deux points de la course, en blocs : la moitié de la marge, sans trou entre leurs carrés. */
    static final double STEP_BLOCKS = 4.0;

    /** La demi-largeur la plus grande que le couloir prenne, en blocs : une emprise démesurée reste bornée. */
    private static final double MAX_HALF_WIDTH = 128.0;

    /** Les points de la course au plus : 16 km de chemin. */
    private static final int MAX_SAMPLES = 4096;

    private static final double CHUNK = 16.0;

    /** Une colonne et son temps d'arrivée, en secondes. */
    private record Reached(Column column, double time) {}

    private static final Comparator<Reached> NEAREST = Comparator.comparingDouble(Reached::time)
            .thenComparingLong(reached -> reached.column().dimension())
            .thenComparingInt(reached -> reached.column().x())
            .thenComparingInt(reached -> reached.column().z());

    /** Le tick de la demande d'une colonne tenue dont le chunk n'est pas encore là ; {@code -1} une fois là. */
    private Map<Column, Long> held = new HashMap<>();

    /**
     * @param courses les véhicules qui ont droit au chargement
     * @param nominal les bornes du serveur
     * @param level palier de la dégradation de la simulation, 0 à 4
     * @param tick numéro du tick
     * @param ready vrai si le chunk d'une colonne est là
     * @return le plan du tick
     */
    public Plan plan(Collection<Course> courses, Limits nominal, int level, long tick, Predicate<Column> ready) {
        Limits limits = nominal.degraded(level);
        if (limits.off()) {
            held = new HashMap<>();
            return new Plan(List.of(), 0, 0, 0, List.of(), limits);
        }
        Map<Column, Double> wanted = new LinkedHashMap<>();
        for (Course course : courses) {
            corridor(course, limits).forEach((column, time) -> wanted.merge(column, time, Math::min));
        }
        List<Reached> nearest = new ArrayList<>(wanted.size());
        wanted.forEach((column, time) -> nearest.add(new Reached(column, time)));
        nearest.sort(NEAREST);

        Map<Long, Integer> perDimension = new HashMap<>();
        Map<Column, Long> next = new HashMap<>();
        List<Column> hold = new ArrayList<>();
        List<Long> arrivals = new ArrayList<>();
        int requested = 0;
        int deferred = 0;
        int present = 0;
        for (Reached reached : nearest) {
            Column column = reached.column();
            int count = perDimension.getOrDefault(column.dimension(), 0);
            if (count >= limits.perDimension()) {
                continue;
            }
            Long since = held.get(column);
            if (since == null) {
                if (requested >= limits.requestsPerTick()) {
                    deferred++;
                    continue;
                }
                requested++;
            }
            perDimension.put(column.dimension(), count + 1);
            hold.add(column);
            boolean there = ready.test(column);
            if (there) {
                present++;
                if (since != null && since >= 0) {
                    arrivals.add(tick - since);
                }
                next.put(column, -1L);
            } else {
                // Un chunk parti puis attendu de nouveau se compte comme une demande neuve de ce tick.
                next.put(column, since == null || since < 0 ? tick : since);
            }
        }
        held = next;
        return new Plan(List.copyOf(hold), requested, deferred, present, List.copyOf(arrivals), limits);
    }

    /** Le couloir d'un véhicule : ses colonnes et leur temps d'arrivée, les plus proches d'abord, bornées. */
    private Map<Column, Double> corridor(Course course, Limits limits) {
        Map<Column, Double> columns = new LinkedHashMap<>();
        if (!Double.isFinite(course.x()) || !Double.isFinite(course.z())) {
            return columns;
        }
        double vx = Double.isFinite(course.vx()) ? course.vx() : 0;
        double vz = Double.isFinite(course.vz()) ? course.vz() : 0;
        double yaw = Double.isFinite(course.yawRate()) ? course.yawRate() : 0;
        double reach = Double.isFinite(course.reach()) ? Math.max(0, course.reach()) : 0;
        double half = Math.min(MAX_HALF_WIDTH, reach + MARGIN_BLOCKS);
        double speed = Math.hypot(vx, vz);
        double step = speed > 0 ? STEP_BLOCKS / speed : limits.horizonSeconds();
        for (int sample = 0; sample < MAX_SAMPLES && columns.size() < limits.perVehicle(); sample++) {
            double time = Math.min(limits.horizonSeconds(), sample * step);
            add(columns, course.dimension(), course.x() + offsetX(vx, vz, yaw, time),
                    course.z() + offsetZ(vx, vz, yaw, time), half, time, limits.perVehicle());
            if (speed == 0 || time >= limits.horizonSeconds()) {
                break;
            }
        }
        return columns;
    }

    /** Le déplacement vers l'est après {@code t} secondes, la vitesse tournant de {@code dv/dt = ω × v}. */
    private static double offsetX(double vx, double vz, double yaw, double t) {
        if (Math.abs(yaw) < 1e-6) {
            return vx * t;
        }
        return (vx * Math.sin(yaw * t) + vz * (1 - Math.cos(yaw * t))) / yaw;
    }

    /** Le déplacement vers le sud après {@code t} secondes. */
    private static double offsetZ(double vx, double vz, double yaw, double t) {
        if (Math.abs(yaw) < 1e-6) {
            return vz * t;
        }
        return (vx * (Math.cos(yaw * t) - 1) + vz * Math.sin(yaw * t)) / yaw;
    }

    private static void add(Map<Column, Double> columns, long dimension, double x, double z, double half, double time,
            int most) {
        int x1 = (int) Math.floor((x + half) / CHUNK);
        int z1 = (int) Math.floor((z + half) / CHUNK);
        for (int cx = (int) Math.floor((x - half) / CHUNK); cx <= x1; cx++) {
            for (int cz = (int) Math.floor((z - half) / CHUNK); cz <= z1; cz++) {
                if (columns.size() >= most) {
                    return;
                }
                columns.putIfAbsent(new Column(dimension, cx, cz), time);
            }
        }
    }
}
