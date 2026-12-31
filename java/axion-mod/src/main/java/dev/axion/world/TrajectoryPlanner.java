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
 * seules colonnes neuves du tick, celles déjà tenues se renouvelant. Les colonnes demandées dont le chunk n'est pas
 * encore là sont bornées par dimension, les plus proches gardées : Minecraft génère au même rang tout ce qu'un ticket
 * de même niveau demande, et une longue file retarde celles que le véhicule va atteindre (ADR-212, amendement A184).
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
     * @param vx allure vers l'est, en blocs par seconde ({@link BlockPace})
     * @param vy allure verticale, de même
     * @param vz allure vers le sud, de même
     * @param yawRate vitesse de rotation autour de la verticale (+y), en rad/s
     * @param reach demi-largeur de ce qu'il occupe, ensemble attaché compris, en blocs
     * @param halfHeight demi-hauteur de ce qu'il occupe, ensemble attaché compris, en blocs
     * @param aboard vrai si un joueur est à bord : Minecraft chargera et générera de toute façon le terrain sous lui
     *     (ADR-212 Q5), et le demander d'avance le prépare ; le vol sans terrain ne retire alors aucune colonne
     * @param route le chemin que le véhicule va suivre, quand il roule sur une voie (ADR-218 D8) : des points
     *     {@code x, y, z} à la queue leu leu, le premier à sa pose, au moins deux, sinon {@code null} ; la course suit ce
     *     chemin à sa vitesse au lieu de l'arc que la vitesse et le lacet donnent
     * @param alone vrai si rien d'autre que ce plan ne charge les chunks où il ira (un engin sans joueur, CAP-97) :
     *     Minecraft ne suit une entité que dans un chunk complet, et les colonnes où il sera, lui et son ensemble, se
     *     demandent donc même au-dessus du vide (R-649) ; la marge du couloir, non
     */
    public record Course(long dimension, double x, double y, double z, double vx, double vy, double vz, double yawRate,
            double reach, double halfHeight, boolean aboard, double[] route, boolean alone) {

        /** Un chemin de moins de deux points, ou qui ne se range pas par triplets, n'en est pas un. */
        public Course {
            if (route != null && (route.length < 6 || route.length % 3 != 0)) {
                route = null;
            }
            route = route == null ? null : route.clone();
        }

        /** Une course dont Minecraft charge les chunks par ailleurs, ou qui n'en a pas besoin. */
        public Course(long dimension, double x, double y, double z, double vx, double vy, double vz, double yawRate,
                double reach, double halfHeight, boolean aboard, double[] route) {
            this(dimension, x, y, z, vx, vy, vz, yawRate, reach, halfHeight, aboard, route, false);
        }

        /** Une course sans chemin. */
        public Course(long dimension, double x, double y, double z, double vx, double vy, double vz, double yawRate,
                double reach, double halfHeight, boolean aboard) {
            this(dimension, x, y, z, vx, vy, vz, yawRate, reach, halfHeight, aboard, null);
        }

        /** Une course sans joueur à bord. */
        public Course(long dimension, double x, double y, double z, double vx, double vy, double vz, double yawRate,
                double reach, double halfHeight) {
            this(dimension, x, y, z, vx, vy, vz, yawRate, reach, halfHeight, false, null);
        }

        /** Une course sans hauteur : elle ne sert qu'avec {@link Terrain#SOLID}. */
        public Course(long dimension, double x, double z, double vx, double vz, double yawRate, double reach) {
            this(dimension, x, 0, z, vx, 0, vz, yawRate, reach, 0, false, null);
        }

        /** {@return le chemin, copié, ou {@code null}} */
        @Override
        public double[] route() {
            return route == null ? null : route.clone();
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Course c && dimension == c.dimension && x == c.x && y == c.y && z == c.z
                    && vx == c.vx && vy == c.vy && vz == c.vz && yawRate == c.yawRate && reach == c.reach
                    && halfHeight == c.halfHeight && aboard == c.aboard && alone == c.alone
                    && java.util.Arrays.equals(route, c.route);
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(dimension, x, y, z, vx, vy, vz, yawRate, reach, halfHeight, aboard, alone,
                    java.util.Arrays.hashCode(route));
        }

        @Override
        public String toString() {
            return "Course[dimension=" + dimension + ", x=" + x + ", y=" + y + ", z=" + z + ", v=(" + vx + ", " + vy + ", "
                    + vz + "), yawRate=" + yawRate + ", reach=" + reach + ", halfHeight=" + halfHeight + ", aboard="
                    + aboard + ", alone=" + alone + ", route=" + (route == null ? "none" : route.length / 3 + " points") + "]";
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
     * @param pendingPerDimension colonnes demandées dont le chunk n'est pas encore là, au plus par dimension : Minecraft
     *     génère au même rang tout ce qu'un ticket de même niveau demande, et une file longue retarde la plus proche
     *     (ADR-212, amendement A184)
     */
    public record Limits(double horizonSeconds, int perVehicle, int perDimension, int requestsPerTick,
            int pendingPerDimension) {

        /** La part de l'horizon et des demandes que garde chaque palier de FM-21 (0 : nominal ; 4 : SAFE). */
        private static final double[] LEVEL_SHARE = {1.0, 0.75, 0.5, 0.375, 0.25};

        /**
         * Des bornes sans borne propre aux colonnes en attente : elles le sont déjà par {@code perDimension}.
         *
         * @param horizonSeconds durée de course anticipée
         * @param perVehicle colonnes tenues au plus par véhicule
         * @param perDimension colonnes tenues au plus par dimension
         * @param requestsPerTick colonnes neuves demandées au plus par tick
         */
        public Limits(double horizonSeconds, int perVehicle, int perDimension, int requestsPerTick) {
            this(horizonSeconds, perVehicle, perDimension, requestsPerTick, perDimension);
        }

        /** {@return vrai si une borne est nulle : rien ne se charge} */
        public boolean off() {
            return !(horizonSeconds > 0) || perVehicle <= 0 || perDimension <= 0 || requestsPerTick <= 0
                    || pendingPerDimension <= 0;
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
            return new Limits(horizonSeconds * share, perVehicle, perDimension, requests, pendingPerDimension);
        }

        /**
         * {@return les bornes à une vitesse : les demandes par tick et la file d'attente croissent avec elle au-delà de
         * {@link #PACE_SPEED}} Une file de tant de colonnes, chacune prête tant de ticks après sa demande, n'en livre pas
         * plus de l'une divisée par l'autre par tick ; un engin en traverse d'autant plus qu'il va vite, et une file fixe
         * le laissait rattraper la fin de son couloir (R-646, CAP-107). Les colonnes tenues, elles, gardent leurs bornes.
         *
         * @param speed la vitesse de l'engin le plus rapide, en m/s
         */
        public Limits at(double speed) {
            if (off() || !(speed > PACE_SPEED) || !Double.isFinite(speed)) {
                return this;
            }
            double pace = speed / PACE_SPEED;
            return new Limits(horizonSeconds, perVehicle, perDimension, grown(requestsPerTick, pace),
                    grown(pendingPerDimension, pace));
        }

        private static int grown(int bound, double pace) {
            return (int) Math.min(Integer.MAX_VALUE, Math.ceil(bound * pace));
        }
    }

    /** Jusqu'où un chunk se demande (R-646). */
    public enum Stage {
        /** Complet : le terrain est là, rien de plus. */
        FULL,
        /** Prêt à partir vers un joueur : ses huit voisins complets. */
        SENT,
        /** Promu pour ses entités avant que l'engin n'y soit. */
        CROSSED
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
     * @param shown les colonnes tenues qu'une course avec un joueur à bord va traverser : le client de ce joueur les
     *     attend, et Minecraft ne lui envoie un chunk que prêt à tourner, ses huit voisins complets (R-646)
     * @param crossed celles des précédentes où l'engin lui-même sera, et non la marge de son couloir : Minecraft ne fait
     *     tourner une entité que dans un chunk promu à ce niveau, ses voisins complets à deux chunks, et la promotion lui
     *     prend au moins un tick. À plus d'un chunk par tick, demandée à l'arrivée, elle vient toujours trop tard (R-646) ;
     *     seules celles d'un engin plus rapide que {@link #PACE_SPEED} : plus lent, le billet du joueur y suffit
     * @param swift celles de {@code shown} qu'un engin plus rapide que {@link #PACE_SPEED} va traverser
     */
    public record Plan(List<Column> hold, int requested, int deferred, int ready, List<Long> arrivals,
            Limits limits, List<Column> emptied, List<Report> reports, java.util.Set<Column> shown,
            java.util.Set<Column> crossed, java.util.Set<Column> swift) {

        /** Un plan sans joueur à bord : aucune colonne n'est à envoyer. */
        public Plan(List<Column> hold, int requested, int deferred, int ready, List<Long> arrivals, Limits limits,
                List<Column> emptied, List<Report> reports) {
            this(hold, requested, deferred, ready, arrivals, limits, emptied, reports, java.util.Set.of(),
                    java.util.Set.of(), java.util.Set.of());
        }

        /**
         * {@return jusqu'où demander une colonne tenue} Chaque rang de mieux fait générer les voisins, donc plusieurs fois plus de
         * chunks, au même rang que ceux de tous les autres engins : un engin lent ne les demande qu'une fois son chunk là,
         * sans quoi un engin sans joueur attend sans fin derrière eux (R-646, amendement A389).
         *
         * @param column la colonne
         * @param there vrai si son chunk est là
         */
        public Stage stage(Column column, boolean there) {
            if (crossed.contains(column)) {
                return Stage.CROSSED;
            }
            return swift.contains(column) || there && shown.contains(column) ? Stage.SENT : Stage.FULL;
        }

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

    /**
     * La vitesse, en m/s, jusqu'où les demandes et la file d'attente réglées valent telles quelles, et où les billets du joueur
     * à bord suffisent à promouvoir les chunks devant lui.
     */
    static final double PACE_SPEED = 100.0;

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
        /** Vrai si l'engin lui-même y passe. */
        private boolean crossed;

        Touched(double time, double minY, double maxY) {
            this.time = time;
            this.minY = minY;
            this.maxY = maxY;
        }
    }

    /**
     * Le couloir d'une course : ses colonnes tenables par temps d'arrivée, les colonnes vides, et celles des premières où
     * passe l'engin lui-même.
     */
    private record Corridor(Map<Column, Double> columns, List<Column> empty, java.util.Set<Column> crossed) {

        /** Les colonnes parcourues, départagées : au plus {@code most} tenables, les premières touchées. */
        static Corridor of(Map<Column, Touched> touched, int most) {
            Map<Column, Double> columns = new LinkedHashMap<>();
            List<Column> empty = new ArrayList<>();
            java.util.Set<Column> crossed = new java.util.HashSet<>();
            touched.forEach((column, how) -> {
                if (how.empty) {
                    empty.add(column);
                } else if (columns.size() < most) {
                    columns.put(column, how.time);
                    if (how.crossed) {
                        crossed.add(column);
                    }
                }
            });
            return new Corridor(columns, empty, crossed);
        }
    }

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
        return plan(courses, nominal, level, tick, ready, terrain, (column, crossed) -> true, dimension -> false);
    }

    /** Ce qu'un chunk doit encore à un joueur à bord, une fois là. */
    @FunctionalInterface
    public interface Readiness {

        /**
         * @param column une colonne dont le chunk est là, devant un engin qui porte un joueur
         * @param crossed vrai si l'engin y passera lui-même, faux dans la marge de son couloir
         * @return vrai s'il est prêt à ce qu'on lui demande : envoyé, et pour {@code crossed} promu pour ses entités
         */
        boolean ready(Column column, boolean crossed);
    }

    /**
     * @param courses les véhicules qui ont droit au chargement
     * @param nominal les bornes du serveur
     * @param level palier de la dégradation de la simulation, 0 à 4
     * @param tick numéro du tick
     * @param ready vrai si le chunk d'une colonne est là
     * @param terrain ce qui serait vide sans son chunk (ADR-212 D6)
     * @param promoted vrai si un chunk déjà là est prêt pour le joueur à bord. Tant qu'il ne l'est pas, il attend ses voisins,
     *     que rien d'autre ne compte : sa colonne garde sa place dans la file d'attente, et le couloir ne part pas plus loin
     *     devant une rangée proche inachevée (R-646)
     * @param busy vrai si la file de tâches de chunks d'une dimension a déjà de quoi occuper le serveur : elle ne reçoit alors
     *     qu'une colonne neuve par tick, la plus proche. Cette file se vide dans l'ordre d'arrivée, et chaque étape d'un chunk
     *     y repasse : ce qu'on y ajoute pour une colonne lointaine retarde les étapes de la plus proche (R-646)
     * @return le plan du tick
     */
    public Plan plan(Collection<Course> courses, Limits nominal, int level, long tick, Predicate<Column> ready,
            Terrain terrain, Readiness promoted, java.util.function.LongPredicate busy) {
        double fastest = 0;
        for (Course course : courses) {
            double speed = Math.hypot(course.vx(), course.vz());
            fastest = Double.isFinite(speed) ? Math.max(fastest, speed) : fastest;
        }
        Limits limits = nominal.degraded(level).at(fastest);
        if (limits.off()) {
            held = new HashMap<>();
            List<Report> none = new ArrayList<>();
            courses.forEach(course -> none.add(Report.NONE));
            return new Plan(List.of(), 0, 0, 0, List.of(), limits, List.of(), List.copyOf(none));
        }
        Map<Column, Double> wanted = new LinkedHashMap<>();
        List<Corridor> corridors = new ArrayList<>(courses.size());
        java.util.Set<Column> emptied = new java.util.LinkedHashSet<>();
        java.util.Set<Column> shown = new java.util.HashSet<>();
        java.util.Set<Column> crossed = new java.util.HashSet<>();
        java.util.Set<Column> swift = new java.util.HashSet<>();
        for (Course course : courses) {
            // Un joueur à bord : Minecraft génère de toute façon sa distance d'affichage ; rien ne se retire (ADR-212 Q5).
            Corridor corridor = corridor(course, limits, course.aboard() ? Terrain.SOLID : terrain);
            corridors.add(corridor);
            emptied.addAll(corridor.empty());
            if (course.aboard()) {
                shown.addAll(corridor.columns().keySet());
                if (Math.hypot(course.vx(), course.vz()) > PACE_SPEED) {
                    swift.addAll(corridor.columns().keySet());
                    crossed.addAll(corridor.crossed());
                }
            }
            corridor.columns().forEach((column, time) -> wanted.merge(column, time, Math::min));
        }
        List<Reached> nearest = new ArrayList<>(wanted.size());
        wanted.forEach((column, time) -> nearest.add(new Reached(column, time)));
        nearest.sort(NEAREST);

        Map<Long, Integer> perDimension = new HashMap<>();
        Map<Long, Integer> pending = new HashMap<>();
        Map<Column, Long> next = new HashMap<>();
        List<Column> hold = new ArrayList<>();
        List<Long> arrivals = new ArrayList<>();
        java.util.Set<Long> asked = new java.util.HashSet<>();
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
            boolean there = ready.test(column);
            int waiting = pending.getOrDefault(column.dimension(), 0);
            if (!there && waiting >= limits.pendingPerDimension()) {
                // Minecraft génère au même rang tout ce qu'un ticket de même niveau demande : une colonne de plus en
                // file retarde les plus proches. Elle attend qu'une place se libère, même si elle était tenue.
                deferred++;
                continue;
            }
            if (since == null) {
                if (requested >= limits.requestsPerTick()
                        || asked.contains(column.dimension()) && busy.test(column.dimension())) {
                    deferred++;
                    continue;
                }
                requested++;
                asked.add(column.dimension());
            }
            perDimension.put(column.dimension(), count + 1);
            hold.add(column);
            if (there) {
                present++;
                if (shown.contains(column) && !promoted.ready(column, crossed.contains(column))) {
                    pending.put(column.dimension(), waiting + 1);
                }
                if (since != null && since >= 0) {
                    arrivals.add(tick - since);
                }
                next.put(column, -1L);
            } else {
                pending.put(column.dimension(), waiting + 1);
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
        shown.retainAll(holding);
        crossed.retainAll(holding);
        swift.retainAll(holding);
        return new Plan(List.copyOf(hold), requested, deferred, present, List.copyOf(arrivals), limits,
                List.copyOf(emptied), List.copyOf(reports), java.util.Set.copyOf(shown),
                java.util.Set.copyOf(crossed), java.util.Set.copyOf(swift));
    }

    /**
     * Le couloir d'un véhicule : ses colonnes tenables et leur temps d'arrivée, les plus proches d'abord, bornées ; une
     * colonne dont tout ce que le couloir y traverse serait vide sans son chunk est laissée et comptée.
     */
    private Corridor corridor(Course course, Limits limits, Terrain terrain) {
        if (!Double.isFinite(course.x()) || !Double.isFinite(course.z())) {
            return Corridor.of(Map.of(), 0);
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
        double[] route = course.route();
        if (route != null) {
            return routeCorridor(course, route, limits, terrain, half, halfHeight);
        }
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
                    course.z() + offsetZ(vx, vz, yaw, time), half, time, minY, maxY, terrain, place(course, half), most - kept,
                    seen);
            if ((speed == 0 && vy == 0) || time >= limits.horizonSeconds()) {
                break;
            }
        }
        return Corridor.of(touched, most);
    }

    /**
     * Le couloir d'un véhicule sur une voie (ADR-218 D8) : les mêmes carrés que l'arc, posés tous les
     * {@link #STEP_BLOCKS} blocs <em>le long du chemin</em> que sa voie lui fait suivre, au temps que sa vitesse y met. Un
     * véhicule sans vitesse ne regarde que sa pose.
     */
    private Corridor routeCorridor(Course course, double[] route, Limits limits, Terrain terrain, double half,
            double halfHeight) {
        double speed = Math.sqrt(sq(course.vx()) + sq(course.vy()) + sq(course.vz()));
        speed = Double.isFinite(speed) ? speed : 0;
        double reachLength = Math.min(speed * limits.horizonSeconds(), MAX_SAMPLES * STEP_BLOCKS);
        boolean heightKnown = Double.isFinite(course.y());
        Map<Column, Touched> touched = new LinkedHashMap<>();
        int kept = 0;
        int most = limits.perVehicle();
        int seen = (int) Math.min(Integer.MAX_VALUE, (long) most * SEEN_PER_HELD);
        int points = route.length / 3;
        double travelled = 0;
        double nextAt = 0;
        double offsetY = heightKnown ? course.y() - route[1] : 0;
        for (int i = 0; i < points && kept < most && touched.size() < seen; i++) {
            if (i > 0) {
                double dx = route[3 * i] - route[3 * i - 3];
                double dy = route[3 * i + 1] - route[3 * i - 2];
                double dz = route[3 * i + 2] - route[3 * i - 1];
                double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
                if (!Double.isFinite(length)) {
                    break;
                }
                // Les points de pose tombent sur le segment, tous les STEP_BLOCKS ; le dernier sur son bout.
                while (nextAt + STEP_BLOCKS <= travelled + length && nextAt + STEP_BLOCKS <= reachLength) {
                    nextAt += STEP_BLOCKS;
                    double f = (nextAt - travelled) / length;
                    kept += addRoutePoint(touched, course, route[3 * i - 3] + dx * f, route[3 * i - 2] + dy * f + offsetY,
                            route[3 * i - 1] + dz * f, speed > 0 ? nextAt / speed : 0, half, halfHeight, heightKnown,
                            terrain, most - kept, seen);
                }
                travelled += length;
                if (travelled >= reachLength) {
                    break;
                }
                if (i == points - 1) {
                    kept += addRoutePoint(touched, course, route[3 * i], route[3 * i + 1] + offsetY, route[3 * i + 2],
                            speed > 0 ? Math.min(travelled, reachLength) / speed : 0, half, halfHeight, heightKnown,
                            terrain, most - kept, seen);
                }
            } else {
                kept += addRoutePoint(touched, course, route[0], route[1] + offsetY, route[2], 0, half, halfHeight,
                        heightKnown, terrain, most - kept, seen);
            }
        }
        return Corridor.of(touched, most);
    }

    private static int addRoutePoint(Map<Column, Touched> touched, Course course, double x, double y, double z,
            double time, double half, double halfHeight, boolean heightKnown, Terrain terrain, int room, int seen) {
        double minY = heightKnown ? y - halfHeight : Double.NEGATIVE_INFINITY;
        double maxY = heightKnown ? y + halfHeight : Double.POSITIVE_INFINITY;
        return add(touched, course.dimension(), x, z, half, time, minY, maxY, terrain, place(course, half), room, seen);
    }

    /**
     * {@return la demi-largeur, en blocs, où sera l'engin lui-même et non la marge de son couloir ; négative pour un engin dont
     * les chunks se chargent sans ce plan}
     */
    private static double place(Course course, double half) {
        return course.alone() ? half - MARGIN_BLOCKS : -1;
    }

    /** {@return vrai si une colonne touche {@code centre ± place}, en blocs, le long d'un axe} */
    private static boolean within(int column, double centre, double place) {
        return column >= (int) Math.floor((centre - place) / CHUNK) && column <= (int) Math.floor((centre + place) / CHUNK);
    }

    private static double sq(double value) {
        return Double.isFinite(value) ? value * value : 0;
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
            double minY, double maxY, Terrain terrain, double place, int room, int seen) {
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
                boolean taken = place >= 0 && within(cx, x, place) && within(cz, z, place);
                if (known == null) {
                    if (touched.size() >= seen) {
                        return added;
                    }
                    known = new Touched(time, minY, maxY);
                    known.empty = !taken && terrain.voidSpan(column, minY, maxY);
                    touched.put(column, known);
                    added += known.empty ? 0 : 1;
                } else if (known.empty && (taken || minY < known.minY || maxY > known.maxY)) {
                    // Le couloir y passe plus bas ou plus haut qu'avant : la colonne se rejuge sur toute sa traversée.
                    known.minY = Math.min(known.minY, minY);
                    known.maxY = Math.max(known.maxY, maxY);
                    known.empty = !taken && terrain.voidSpan(column, known.minY, known.maxY);
                    added += known.empty ? 0 : 1;
                }
                known.crossed |= within(cx, x, STEP_BLOCKS / 2) && within(cz, z, STEP_BLOCKS / 2);
            }
        }
        return added;
    }
}
