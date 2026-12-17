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
 * seules colonnes neuves du tick, celles déjà tenues se renouvelant.
 *
 * <p>Vol sans terrain (ADR-212 D6, R-647) : une colonne dont tout le couloir passe dans des sections qui seraient vides
 * sans leur chunk ({@link Terrain}) n'est pas demandée et ne compte pas dans les bornes ; la hauteur du couloir suit la
 * vitesse verticale, et les demandes reprennent à la descente dès qu'il passe sous la marge. Logique <b>pure</b> (sans Forge) ; la demande des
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
     * @param y hauteur du milieu de ce qu'il occupe
     * @param z cote de sa pose
     * @param vx vitesse horizontale vers l'est, en m/s
     * @param vy vitesse verticale, en m/s
     * @param vz vitesse horizontale vers le sud, en m/s
     * @param yawRate vitesse de rotation autour de la verticale (+y), en rad/s
     * @param reach demi-largeur de ce qu'il occupe, ensemble attaché compris, en blocs
     * @param halfHeight demi-hauteur de ce qu'il occupe, ensemble attaché compris, en blocs
     * @param aboard vrai si un joueur est à bord : Minecraft chargera et générera de toute façon le terrain sous lui
     *     (ADR-212 Q5), et le demander d'avance le prépare ; le vol sans terrain ne retire alors aucune colonne
     */
    public record Course(long dimension, double x, double y, double z, double vx, double vy, double vz, double yawRate,
            double reach, double halfHeight, boolean aboard) {

        /** Une course sans joueur à bord. */
        public Course(long dimension, double x, double y, double z, double vx, double vy, double vz, double yawRate,
                double reach, double halfHeight) {
            this(dimension, x, y, z, vx, vy, vz, yawRate, reach, halfHeight, false);
        }

        /** Une course sans hauteur : elle ne sert qu'avec {@link Terrain#SOLID}. */
        public Course(long dimension, double x, double z, double vx, double vz, double yawRate, double reach) {
            this(dimension, x, 0, z, vx, 0, vz, yawRate, reach, 0, false);
        }
    }

    /** Ce que le terrain d'une colonne a de vide sans son chunk (ADR-212 D6). */
    @FunctionalInterface
    public interface Terrain {

        /** Aucune section n'est vide sans son chunk : tout se demande (R-640 seule). */
        Terrain SOLID = (column, minY, maxY) -> false;

        /**
         * {@return vrai si toute section de la colonne entre deux hauteurs serait vide sans son chunk}
         *
         * @param column la colonne
         * @param minY la plus basse hauteur du couloir, en blocs
         * @param maxY la plus haute
         */
        boolean voidSpan(Column column, double minY, double maxY);
    }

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
     * @param emptied les colonnes de couloir laissées parce que tout ce qu'il y traverse serait vide (ADR-212 D6)
     * @param reports ce que chaque course a obtenu, dans l'ordre des courses
     */
    public record Plan(List<Column> hold, int requested, int deferred, int ready, List<Long> arrivals,
            Limits limits, List<Column> emptied, List<Report> reports) {

        /** {@return le nombre de colonnes laissées, vides par D6} */
        public int voided() {
            return emptied.size();
        }
    }

    /**
     * Ce qu'une course a obtenu au tick (ADR-212 D8, pour {@code /axion info}).
     *
     * @param held les colonnes de son couloir tenues
     * @param ready celles dont le chunk est là
     * @param voided celles laissées, vides par D6
     */
    public record Report(int held, int ready, int voided) {

        /** Une course qui n'a rien obtenu. */
        public static final Report NONE = new Report(0, 0, 0);
    }

    /** La marge de chaque côté de l'emprise, en blocs : ce que la course prédite a d'incertain à courte distance. */
    static final double MARGIN_BLOCKS = 8.0;

    /** L'écart entre deux points de la course, en blocs : la moitié de la marge, sans trou entre leurs carrés. */
    static final double STEP_BLOCKS = 4.0;

    /** La demi-largeur la plus grande que le couloir prenne, en blocs : une emprise démesurée reste bornée. */
    private static final double MAX_HALF_WIDTH = 128.0;

    /** Les points de la course au plus : 16 km de chemin. */
    private static final int MAX_SAMPLES = 4096;

    /**
     * Les colonnes vues au plus par véhicule, par colonne qu'il tient au plus : une course très haute, toute vide, ne
     * parcourt pas plus loin.
     */
    private static final int SEEN_PER_HELD = 16;

    private static final double CHUNK = 16.0;

    /** Une colonne et son temps d'arrivée, en secondes. */
    private record Reached(Column column, double time) {}

    /** Une colonne du couloir d'une course : son temps d'arrivée, la hauteur qu'elle y traverse, et si c'est du vide. */
    private static final class Touched {
        private final double time;
        private double minY;
        private double maxY;
        private boolean empty;

        Touched(double time, double minY, double maxY) {
            this.time = time;
            this.minY = minY;
            this.maxY = maxY;
        }
    }

    /** Le couloir d'une course : ses colonnes tenables par temps d'arrivée, et le compte des colonnes vides. */
    private record Corridor(Map<Column, Double> columns, List<Column> empty) {}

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
        return plan(courses, nominal, level, tick, ready, Terrain.SOLID);
    }

    /**
     * @param courses les véhicules qui ont droit au chargement
     * @param nominal les bornes du serveur
     * @param level palier de la dégradation de la simulation, 0 à 4
     * @param tick numéro du tick
     * @param ready vrai si le chunk d'une colonne est là
     * @param terrain ce qui serait vide sans son chunk (ADR-212 D6)
     * @return le plan du tick
     */
    public Plan plan(Collection<Course> courses, Limits nominal, int level, long tick, Predicate<Column> ready,
            Terrain terrain) {
        Limits limits = nominal.degraded(level);
        if (limits.off()) {
            held = new HashMap<>();
            List<Report> none = new ArrayList<>();
            courses.forEach(course -> none.add(Report.NONE));
            return new Plan(List.of(), 0, 0, 0, List.of(), limits, List.of(), List.copyOf(none));
        }
        Map<Column, Double> wanted = new LinkedHashMap<>();
        List<Corridor> corridors = new ArrayList<>(courses.size());
        java.util.Set<Column> emptied = new java.util.LinkedHashSet<>();
        for (Course course : courses) {
            // Un joueur à bord : Minecraft génère de toute façon sa distance d'affichage ; rien ne se retire (ADR-212 Q5).
            Corridor corridor = corridor(course, limits, course.aboard() ? Terrain.SOLID : terrain);
            corridors.add(corridor);
            emptied.addAll(corridor.empty());
            corridor.columns().forEach((column, time) -> wanted.merge(column, time, Math::min));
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
        java.util.Set<Column> holding = new java.util.HashSet<>(hold);
        List<Report> reports = new ArrayList<>(corridors.size());
        for (Corridor corridor : corridors) {
            int mine = 0;
            int there = 0;
            for (Column column : corridor.columns().keySet()) {
                if (holding.contains(column)) {
                    mine++;
                    Long since = next.get(column);
                    there += since != null && since < 0 ? 1 : 0;
                }
            }
            reports.add(new Report(mine, there, corridor.empty().size()));
        }
        emptied.removeAll(wanted.keySet());
        return new Plan(List.copyOf(hold), requested, deferred, present, List.copyOf(arrivals), limits,
                List.copyOf(emptied), List.copyOf(reports));
    }

    /**
     * Le couloir d'un véhicule : ses colonnes tenables et leur temps d'arrivée, les plus proches d'abord, bornées ; une
     * colonne dont tout ce que le couloir y traverse serait vide sans son chunk est laissée et comptée.
     */
    private Corridor corridor(Course course, Limits limits, Terrain terrain) {
        Map<Column, Double> columns = new LinkedHashMap<>();
        if (!Double.isFinite(course.x()) || !Double.isFinite(course.z())) {
            return new Corridor(columns, List.of());
        }
        double vx = Double.isFinite(course.vx()) ? course.vx() : 0;
        double vz = Double.isFinite(course.vz()) ? course.vz() : 0;
        double yaw = Double.isFinite(course.yawRate()) ? course.yawRate() : 0;
        double reach = Double.isFinite(course.reach()) ? Math.max(0, course.reach()) : 0;
        double half = Math.min(MAX_HALF_WIDTH, reach + MARGIN_BLOCKS);
        // La hauteur : une course sans hauteur finie traverse toute la colonne, que rien ne dit vide.
        boolean heightKnown = Double.isFinite(course.y());
        double y = heightKnown ? course.y() : 0;
        double vy = heightKnown && Double.isFinite(course.vy()) ? course.vy() : 0;
        double halfHeight = Double.isFinite(course.halfHeight())
                ? Math.min(MAX_HALF_WIDTH, Math.max(0, course.halfHeight()) + MARGIN_BLOCKS) : MAX_HALF_WIDTH;
        double speed = Math.hypot(vx, vz);
        double step = speed > 0 ? STEP_BLOCKS / speed : limits.horizonSeconds();
        if (Math.abs(vy) > 0) {
            step = Math.min(step, STEP_BLOCKS / Math.abs(vy));
        }
        Map<Column, Touched> touched = new LinkedHashMap<>();
        int kept = 0;
        int most = limits.perVehicle();
        int seen = (int) Math.min(Integer.MAX_VALUE, (long) most * SEEN_PER_HELD);
        for (int sample = 0; sample < MAX_SAMPLES && kept < most && touched.size() < seen; sample++) {
            double time = Math.min(limits.horizonSeconds(), sample * step);
            double centre = y + vy * time;
            double minY = heightKnown ? centre - halfHeight : Double.NEGATIVE_INFINITY;
            double maxY = heightKnown ? centre + halfHeight : Double.POSITIVE_INFINITY;
            kept += add(touched, course.dimension(), course.x() + offsetX(vx, vz, yaw, time),
                    course.z() + offsetZ(vx, vz, yaw, time), half, time, minY, maxY, terrain, most - kept, seen);
            if ((speed == 0 && vy == 0) || time >= limits.horizonSeconds()) {
                break;
            }
        }
        List<Column> empty = new ArrayList<>();
        for (Map.Entry<Column, Touched> entry : touched.entrySet()) {
            if (entry.getValue().empty) {
                empty.add(entry.getKey());
            } else if (columns.size() < most) {
                columns.put(entry.getKey(), entry.getValue().time);
            }
        }
        return new Corridor(columns, empty);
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

    /** Pose le carré d'un point de la course ; {@return les colonnes tenables qu'il ajoute}. */
    private static int add(Map<Column, Touched> touched, long dimension, double x, double z, double half, double time,
            double minY, double maxY, Terrain terrain, int room, int seen) {
        int added = 0;
        int x1 = (int) Math.floor((x + half) / CHUNK);
        int z1 = (int) Math.floor((z + half) / CHUNK);
        for (int cx = (int) Math.floor((x - half) / CHUNK); cx <= x1; cx++) {
            for (int cz = (int) Math.floor((z - half) / CHUNK); cz <= z1; cz++) {
                if (added >= room) {
                    return added;
                }
                Column column = new Column(dimension, cx, cz);
                Touched known = touched.get(column);
                if (known == null) {
                    if (touched.size() >= seen) {
                        return added;
                    }
                    known = new Touched(time, minY, maxY);
                    known.empty = terrain.voidSpan(column, minY, maxY);
                    touched.put(column, known);
                    added += known.empty ? 0 : 1;
                } else if (known.empty && (minY < known.minY || maxY > known.maxY)) {
                    // Le couloir y passe plus bas ou plus haut qu'avant : la colonne se rejuge sur toute sa traversée.
                    known.minY = Math.min(known.minY, minY);
                    known.maxY = Math.max(known.maxY, maxY);
                    known.empty = terrain.voidSpan(column, known.minY, known.maxY);
                    added += known.empty ? 0 : 1;
                }
            }
        }
        return added;
    }
}
