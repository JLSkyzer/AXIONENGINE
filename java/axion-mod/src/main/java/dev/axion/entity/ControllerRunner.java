package dev.axion.entity;

import dev.axion.api.assembly.JointCommand;
import dev.axion.api.assembly.Modifier;
import dev.axion.api.vehicle.ControllerOutput;
import dev.axion.definition.VehicleExtensions;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.LongSupplier;

/**
 * Fait tourner les contrôleurs de véhicule (ADR-167 D9) et mesure leur coût, contrôleur par contrôleur (R-1770).
 * Logique pure, sans Forge ; une instance par session du serveur, appelée sur son thread autoritatif, entre deux pas
 * (R-1771).
 *
 * <p><strong>Un appel</strong> : chaque contrôleur d'un véhicule lit le même état du début du tick et écrit dans sa
 * propre sortie. Ce qu'il écrit ne vaut que s'il rend la main normalement ; une exception écarte ses sorties du tick.
 * Puis les sorties s'assemblent dans l'ordre des contrôleurs : les modificateurs (cause : l'identifiant du
 * contrôleur), le couple de chaque roue (sommé), les écritures de variables, les forces et les couples sur les corps
 * (ADR-204 D7), au plus {@value #MAX_FORCES} par véhicule et par tick, et les commandes des joints, fusionnées grandeur
 * par grandeur, la dernière l'emportant (ADR-216 D2).
 *
 * <p><strong>Sa santé</strong> : un appel qui dépasse le budget, ou qui lève une exception, compte une faute ; un appel
 * sain remet le compte à zéro. Au nombre de fautes consécutives toléré, le contrôleur est désactivé pour la session,
 * sur tous les véhicules, avec un message {@code E-1011} qui le nomme ainsi que son mod ; le véhicule roule alors sans
 * ses sorties, ce qui est son repli.
 */
public final class ControllerRunner {

    /** Une exception se journalise au plus une fois par seconde et par contrôleur. */
    private static final long EXCEPTION_LOG_NANOS = 1_000_000_000L;

    /** Au plus ce nombre de forces et de couples par véhicule et par tick, tous contrôleurs confondus (ADR-204 D7). */
    public static final int MAX_FORCES = 64;

    /** Le rang qui désigne le corps racine ({@code ROOT_BODY} du natif). */
    public static final int ROOT_BODY = 0xFFFF;

    /**
     * Une force et un couple qu'un contrôleur pose sur un corps pour ce tick (ADR-204 D7).
     *
     * @param controller l'identifiant du contrôleur
     * @param owner son mod
     * @param body le rang du corps dans {@code bodies}, {@link #ROOT_BODY} pour le corps racine
     * @param local vrai : force, couple au repère du corps, qui tournent avec lui ; faux : au monde
     * @param force la force, en N
     * @param point son point d'application dans le repère du corps, ou {@code null} : au centre de masse
     * @param torque le couple, en N·m
     */
    public record Force(String controller, String owner, int body, boolean local, float[] force, float[] point,
            float[] torque) {
        /** Copie les vecteurs. */
        public Force {
            force = force.clone();
            torque = torque.clone();
            point = point == null ? null : point.clone();
        }

        @Override
        public float[] force() {
            return force.clone();
        }

        @Override
        public float[] point() {
            return point == null ? null : point.clone();
        }

        @Override
        public float[] torque() {
            return torque.clone();
        }
    }

    /**
     * Le budget d'un contrôleur (options {@code [vehicle]}).
     *
     * @param budgetNanos la durée d'un appel au-delà de laquelle il compte une faute, en nanosecondes
     * @param strikes le nombre de fautes consécutives qui le désactivent
     */
    public record Limits(long budgetNanos, int strikes) {
        /** Refuse un budget ou un nombre de fautes non positif. */
        public Limits {
            if (budgetNanos <= 0 || strikes <= 0) {
                throw new IllegalArgumentException("budget et fautes positifs attendus : " + budgetNanos + ", "
                        + strikes);
            }
        }
    }

    /**
     * Le coût mesuré d'un contrôleur et son état, pour le diagnostic (ADR-167 D10).
     *
     * @param id son identifiant
     * @param owner son mod
     * @param calls ses appels mesurés
     * @param totalNanos leur durée cumulée
     * @param worstNanos le plus long
     * @param lastNanos le dernier
     * @param strikes ses fautes consécutives en cours
     * @param disabled vrai s'il est désactivé pour la session
     * @param reason pourquoi, {@code null} s'il est actif
     */
    public record Cost(String id, String owner, long calls, long totalNanos, long worstNanos, long lastNanos,
            int strikes, boolean disabled, String reason) {

        /** {@return la durée moyenne d'un appel, en nanosecondes ; 0 sans appel} */
        public double meanNanos() {
            return calls == 0 ? 0.0 : (double) totalNanos / calls;
        }
    }

    /**
     * Une écriture de variable par un contrôleur.
     *
     * @param controller l'identifiant du contrôleur
     * @param variable le nom de la variable
     * @param value la valeur
     */
    public record Write(String controller, String variable, double value) {}

    /**
     * Les sorties d'un tick, assemblées.
     *
     * @param modifiers les modificateurs du tick, dans l'ordre des contrôleurs
     * @param torques le couple de chaque roue, en N·m, sommé sur les contrôleurs
     * @param writes les écritures de variables, dans l'ordre des contrôleurs
     * @param journal les lignes à journaliser : exceptions, à débit limité, et désactivations
     * @param blamed le mod de chaque ligne du journal (ADR-191 D2)
     * @param forces les forces et les couples sur les corps, dans l'ordre des contrôleurs, au plus {@link #MAX_FORCES}
     * @param joints la commande de chaque joint, par nom (ADR-216 D2)
     * @param legs ce que les contrôleurs demandent des pattes d'un marcheur : pieds et allure (ADR-219 D9)
     * @param trackTorques le couple de chaque chenille, en N·m, sommé sur les contrôleurs (ADR-217 D3) ; vide si le
     *     véhicule n'en a pas
     */
    public record Outcome(List<Modifier> modifiers, float[] torques, List<Write> writes, List<String> journal,
            Map<String, String> blamed, List<Force> forces,
            Map<String, dev.axion.api.assembly.JointCommand> joints, dev.axion.definition.LegCommands.Orders legs,
            float[] trackTorques) {
        /** Copie les listes et les tableaux. */
        public Outcome {
            modifiers = List.copyOf(modifiers);
            torques = torques.clone();
            trackTorques = trackTorques.clone();
            writes = List.copyOf(writes);
            blamed = Map.copyOf(blamed);
            journal = List.copyOf(journal);
            forces = List.copyOf(forces);
            joints = Map.copyOf(joints);
        }

        /** Des sorties sans couple de chenille. */
        public Outcome(List<Modifier> modifiers, float[] torques, List<Write> writes, List<String> journal,
                Map<String, String> blamed, List<Force> forces,
                Map<String, dev.axion.api.assembly.JointCommand> joints, dev.axion.definition.LegCommands.Orders legs) {
            this(modifiers, torques, writes, journal, blamed, forces, joints, legs, new float[0]);
        }

        /** Des sorties sans demande aux pattes. */
        public Outcome(List<Modifier> modifiers, float[] torques, List<Write> writes, List<String> journal,
                Map<String, String> blamed, List<Force> forces,
                Map<String, dev.axion.api.assembly.JointCommand> joints, float[] trackTorques) {
            this(modifiers, torques, writes, journal, blamed, forces, joints,
                    dev.axion.definition.LegCommands.Orders.NONE, trackTorques);
        }

        /** Des sorties sans demande aux pattes ni couple de chenille. */
        public Outcome(List<Modifier> modifiers, float[] torques, List<Write> writes, List<String> journal,
                Map<String, String> blamed, List<Force> forces,
                Map<String, dev.axion.api.assembly.JointCommand> joints) {
            this(modifiers, torques, writes, journal, blamed, forces, joints,
                    dev.axion.definition.LegCommands.Orders.NONE, new float[0]);
        }

        /** Des sorties sans force sur les corps. */
        public Outcome(List<Modifier> modifiers, float[] torques, List<Write> writes, List<String> journal,
                Map<String, String> blamed) {
            this(modifiers, torques, writes, journal, blamed, List.of(), Map.of());
        }

        @Override
        public float[] torques() {
            return torques.clone();
        }

        @Override
        public float[] trackTorques() {
            return trackTorques.clone();
        }

        /** {@return le mod d'une ligne du journal, vide si elle n'en vient d'aucun} */
        public java.util.Optional<String> modOf(String line) {
            return java.util.Optional.ofNullable(blamed.get(line));
        }
    }

    /** La santé d'un contrôleur pendant la session. */
    private static final class Health {
        private final String owner;
        private long calls;
        private long totalNanos;
        private long worstNanos;
        private long lastNanos;
        private int strikes;
        private String reason;
        private long exceptionLoggedAt = Long.MIN_VALUE;
        private int exceptionsHushed;
        private long dropLoggedAt = Long.MIN_VALUE;
        private int dropsHushed;

        private Health(String owner) {
            this.owner = owner;
        }
    }

    private final Map<String, Health> health = new TreeMap<>();
    private final LongSupplier clock;
    private Limits limits;

    /**
     * @param limits le budget de chaque contrôleur
     * @param clock l'horloge, en nanosecondes
     */
    public ControllerRunner(Limits limits, LongSupplier clock) {
        this.limits = Objects.requireNonNull(limits);
        this.clock = Objects.requireNonNull(clock);
    }

    /**
     * Change le budget (rechargement de la configuration) : il vaut dès l'appel suivant.
     *
     * @param limits le budget
     */
    public void limits(Limits limits) {
        this.limits = Objects.requireNonNull(limits);
    }

    /**
     * Fait tourner les contrôleurs d'un véhicule pour un tick.
     *
     * @param controllers ses contrôleurs, dans leur ordre : ceux de sa definition, puis ceux de l'API
     * @param view son état au début du tick
     * @return les sorties assemblées
     */
    public Outcome run(List<VehicleExtensions.Controller> controllers, VehicleSnapshot view) {
        return run(controllers, view, List.of());
    }

    /**
     * Fait tourner les contrôleurs d'un véhicule pour un tick, ses corps nommés et ses joints connus (ADR-216 D2).
     *
     * @param controllers ses contrôleurs, dans leur ordre : ceux de sa definition, puis ceux de l'API
     * @param view son état au début du tick
     * @param bodies les noms des corps de {@code bodies}, rang par rang ; {@code null} pour un corps sans nom
     * @param jointTable les joints de sa definition
     * @return les sorties assemblées
     */
    public Outcome run(List<VehicleExtensions.Controller> controllers, VehicleSnapshot view, List<String> bodies,
            dev.axion.definition.JointMotors.Table jointTable) {
        return run(controllers, view, bodies, jointTable, dev.axion.definition.LegCommands.Spec.NONE, List.of());
    }

    /**
     * Fait tourner les contrôleurs d'un véhicule pour un tick, ses corps nommés, ses joints et ses pattes connus
     * (ADR-219 D9).
     *
     * @param controllers ses contrôleurs, dans leur ordre : ceux de sa definition, puis ceux de l'API
     * @param view son état au début du tick
     * @param bodies les noms des corps de {@code bodies}, rang par rang ; {@code null} pour un corps sans nom
     * @param jointTable les joints de sa definition
     * @param legSpec ses pattes et ses allures
     * @return les sorties assemblées
     */
    public Outcome run(List<VehicleExtensions.Controller> controllers, VehicleSnapshot view, List<String> bodies,
            dev.axion.definition.JointMotors.Table jointTable, dev.axion.definition.LegCommands.Spec legSpec) {
        return run(controllers, view, bodies, jointTable, legSpec, List.of());
    }

    /**
     * Fait tourner les contrôleurs d'un véhicule pour un tick, ses corps nommés, ses joints et ses chenilles connus
     * (ADR-217 D3).
     *
     * @param controllers ses contrôleurs, dans leur ordre : ceux de sa definition, puis ceux de l'API
     * @param view son état au début du tick
     * @param bodies les noms des corps de {@code bodies}, rang par rang ; {@code null} pour un corps sans nom
     * @param jointTable les joints de sa definition
     * @param tracks les noms de ses chenilles, dans l'ordre de {@code vehicle.tracks.list}
     * @return les sorties assemblées
     */
    public Outcome run(List<VehicleExtensions.Controller> controllers, VehicleSnapshot view, List<String> bodies,
            dev.axion.definition.JointMotors.Table jointTable, List<String> tracks) {
        return run(controllers, view, bodies, jointTable, dev.axion.definition.LegCommands.Spec.NONE, tracks);
    }

    /**
     * Fait tourner les contrôleurs d'un véhicule pour un tick, ses corps nommés, ses joints, ses pattes, ses allures et
     * ses chenilles connus (ADR-219 D9, ADR-217 D3).
     *
     * @param controllers ses contrôleurs, dans leur ordre : ceux de sa definition, puis ceux de l'API
     * @param view son état au début du tick
     * @param bodies les noms des corps de {@code bodies}, rang par rang ; {@code null} pour un corps sans nom
     * @param jointTable les joints de sa definition
     * @param legSpec ses pattes et ses allures
     * @param tracks les noms de ses chenilles, dans l'ordre de {@code vehicle.tracks.list}
     * @return les sorties assemblées
     */
    public Outcome run(List<VehicleExtensions.Controller> controllers, VehicleSnapshot view, List<String> bodies,
            dev.axion.definition.JointMotors.Table jointTable, dev.axion.definition.LegCommands.Spec legSpec,
            List<String> tracks) {
        dev.axion.definition.LegCommands.Orders orders = dev.axion.definition.LegCommands.Orders.NONE;
        float[] trackTorques = new float[tracks.size()];
        List<Force> forces = new ArrayList<>();
        Map<String, JointCommand> joints = new LinkedHashMap<>();
        List<Modifier> modifiers = new ArrayList<>();
        float[] torques = new float[view.wheels().size()];
        List<Write> writes = new ArrayList<>();
        List<String> journal = new ArrayList<>();
        Map<String, String> blamed = new java.util.HashMap<>();
        for (VehicleExtensions.Controller controller : controllers) {
            Health state = health.computeIfAbsent(controller.id(), id -> new Health(controller.owner()));
            if (state.reason != null) {
                continue;
            }
            Output out = new Output(controller.id(), controller.owner(), view, bodies, jointTable, legSpec, tracks);
            Throwable failure = null;
            long prepared = view.preparationNanos();
            long start = clock.getAsLong();
            try {
                controller.controller().control(view, out);
            } catch (Exception | LinkageError | StackOverflowError thrown) {
                failure = thrown;
            }
            // La trame des sources, construite à la première lecture, est le travail du moteur (ADR-204, tranche 4).
            long spent = Math.max(0L, clock.getAsLong() - start - (view.preparationNanos() - prepared));
            out.closed = true;
            int told = journal.size();
            measure(controller, state, spent, failure, journal);
            journal.subList(told, journal.size()).forEach(line -> blamed.put(line, controller.owner()));
            if (failure != null) {
                continue;
            }
            modifiers.addAll(out.modifiers.values());
            for (int wheel = 0; wheel < torques.length; wheel++) {
                torques[wheel] += out.torques[wheel];
            }
            for (int track = 0; track < trackTorques.length; track++) {
                trackTorques[track] += out.trackTorques[track];
            }
            for (Map.Entry<String, Double> write : out.variables.entrySet()) {
                writes.add(new Write(controller.id(), write.getKey(), write.getValue()));
            }
            out.joints.forEach((name, command) -> joints.merge(name, command, ControllerRunner::over));
            orders = orders.then(new dev.axion.definition.LegCommands.Orders(out.feet, out.gait));
            int kept = Math.max(0, Math.min(out.forces.size(), MAX_FORCES - forces.size()));
            forces.addAll(out.forces.subList(0, kept));
            int dropped = out.forces.size() - kept + out.overflow;
            if (dropped > 0) {
                told = journal.size();
                dropped(controller, state, dropped, journal);
                journal.subList(told, journal.size()).forEach(line -> blamed.put(line, controller.owner()));
            }
        }
        return new Outcome(modifiers, torques, writes, journal, blamed, forces, joints, orders, trackTorques);
    }

    /** {@return une commande de joint, puis la suivante : ce que la suivante commande l'emporte} */
    private static JointCommand over(JointCommand earlier, JointCommand later) {
        return new JointCommand(later.target().isPresent() ? later.target() : earlier.target(),
                later.speed().isPresent() ? later.speed() : earlier.speed(),
                later.maxForce().isPresent() ? later.maxForce() : earlier.maxForce());
    }

    /**
     * Fait tourner les contrôleurs d'un véhicule pour un tick, ses corps nommés connus (ADR-204 D7).
     *
     * @param controllers ses contrôleurs, dans leur ordre : ceux de sa definition, puis ceux de l'API
     * @param view son état au début du tick
     * @param bodies les noms des corps de {@code bodies} de sa definition, rang par rang ; {@code null} pour un corps
     *     sans nom
     * @return les sorties assemblées
     */
    public Outcome run(List<VehicleExtensions.Controller> controllers, VehicleSnapshot view, List<String> bodies) {
        return run(controllers, view, bodies, dev.axion.definition.JointMotors.Table.EMPTY);
    }

    /** Dit, au plus une fois par seconde et par contrôleur, les forces écartées au-delà du plafond (ADR-204 D7). */
    private void dropped(VehicleExtensions.Controller controller, Health state, int dropped, List<String> journal) {
        long now = clock.getAsLong();
        if (state.dropLoggedAt != Long.MIN_VALUE && now - state.dropLoggedAt < EXCEPTION_LOG_NANOS) {
            state.dropsHushed += dropped;
            return;
        }
        journal.add("contrôleur " + controller.id() + " (mod " + controller.owner() + ") : " + dropped
                + " force(s) ou couple(s) écarté(s) ce tick, au-delà de " + MAX_FORCES + " par véhicule et par tick"
                + (state.dropsHushed == 0 ? "" : " ; " + state.dropsHushed + " autre(s) tue(s) depuis la précédente"));
        state.dropLoggedAt = now;
        state.dropsHushed = 0;
    }

    /** Compte l'appel, sa durée et sa faute éventuelle ; désactive le contrôleur à la dernière tolérée. */
    private void measure(VehicleExtensions.Controller controller, Health state, long spent, Throwable failure,
            List<String> journal) {
        state.calls++;
        state.totalNanos += spent;
        state.worstNanos = Math.max(state.worstNanos, spent);
        state.lastNanos = spent;
        boolean over = spent > limits.budgetNanos();
        if (failure == null && !over) {
            state.strikes = 0;
            return;
        }
        state.strikes++;
        String fault = failure != null
                ? "exception " + failure.getClass().getName() + (failure.getMessage() == null ? ""
                        : " : " + failure.getMessage())
                : "appel de " + micros(spent) + " µs, au-delà du budget de " + micros(limits.budgetNanos()) + " µs";
        if (state.strikes >= limits.strikes()) {
            state.reason = state.strikes + " faute(s) consécutive(s), la dernière : " + fault;
            journal.add("E-1011 contrôleur " + controller.id() + " (mod " + controller.owner()
                    + ") désactivé pour la session : " + state.reason + " ; ses véhicules roulent sans ses sorties");
            return;
        }
        if (failure != null) {
            long now = clock.getAsLong();
            if (state.exceptionLoggedAt != Long.MIN_VALUE && now - state.exceptionLoggedAt < EXCEPTION_LOG_NANOS) {
                state.exceptionsHushed++;
                return;
            }
            journal.add("contrôleur " + controller.id() + " (mod " + controller.owner() + ") : " + fault
                    + " ; ses sorties de ce tick sont écartées (faute " + state.strikes + " sur " + limits.strikes()
                    + ")" + (state.exceptionsHushed == 0 ? "" : " ; " + state.exceptionsHushed
                            + " exception(s) tue(s) depuis la précédente"));
            state.exceptionLoggedAt = now;
            state.exceptionsHushed = 0;
        }
    }

    private static String micros(long nanos) {
        return String.format(java.util.Locale.ROOT, "%.1f", nanos / 1000.0);
    }

    /**
     * {@return le coût mesuré d'un contrôleur, vide s'il n'a jamais été appelé}
     *
     * @param id son identifiant
     */
    public Optional<Cost> cost(String id) {
        Health state = health.get(id);
        return state == null ? Optional.empty() : Optional.of(costOf(id, state));
    }

    /** {@return le coût de chaque contrôleur appelé pendant la session, triés par identifiant} */
    public List<Cost> costs() {
        List<Cost> costs = new ArrayList<>(health.size());
        health.forEach((id, state) -> costs.add(costOf(id, state)));
        return costs;
    }

    private static Cost costOf(String id, Health state) {
        return new Cost(id, state.owner, state.calls, state.totalNanos, state.worstNanos, state.lastNanos,
                state.strikes, state.reason != null, state.reason);
    }

    /** Ce qu'un contrôleur écrit pendant un appel. */
    private static final class Output implements ControllerOutput {
        private final String cause;
        private final String owner;
        private final VehicleSnapshot view;
        private final List<String> bodies;
        private final dev.axion.definition.JointMotors.Table jointTable;
        private final dev.axion.definition.LegCommands.Spec legSpec;
        private final Map<String, double[]> feet = new LinkedHashMap<>();
        private String gait;
        private final Map<String, JointCommand> joints = new LinkedHashMap<>();
        private final Map<String, Modifier> modifiers = new LinkedHashMap<>();
        private final float[] torques;
        private final List<String> tracks;
        private final float[] trackTorques;
        private final Map<String, Double> variables = new LinkedHashMap<>();
        private final List<Force> forces = new ArrayList<>();
        /** Les forces posées au-delà de ce qu'un tick peut garder : comptées, pas gardées. */
        private int overflow;
        private boolean closed;

        private Output(String cause, String owner, VehicleSnapshot view, List<String> bodies,
                dev.axion.definition.JointMotors.Table jointTable, dev.axion.definition.LegCommands.Spec legSpec,
                List<String> tracks) {
            this.legSpec = legSpec;
            this.tracks = tracks;
            trackTorques = new float[tracks.size()];
            this.cause = cause;
            this.owner = owner;
            this.view = view;
            this.bodies = bodies;
            this.jointTable = jointTable;
            torques = new float[view.wheels().size()];
        }

        @Override
        public void force(String body, net.minecraft.world.phys.Vec3 force, net.minecraft.world.phys.Vec3 point,
                Frame frame) {
            open();
            Objects.requireNonNull(force, "force");
            Objects.requireNonNull(frame, "frame");
            int rank = rank(body);
            float[] vector = floats("force", force);
            float[] local = null;
            if (point != null) {
                local = frame == Frame.LOCAL ? floats("point", point) : onBody(body, point);
            }
            add(new Force(cause, owner, rank, frame == Frame.LOCAL, vector, local, new float[3]));
        }

        @Override
        public void torque(String body, net.minecraft.world.phys.Vec3 torque, Frame frame) {
            open();
            Objects.requireNonNull(torque, "torque");
            Objects.requireNonNull(frame, "frame");
            int rank = rank(body);
            add(new Force(cause, owner, rank, frame == Frame.LOCAL, new float[3], null, floats("couple", torque)));
        }

        private void add(Force entry) {
            if (forces.size() < MAX_FORCES) {
                forces.add(entry);
            } else {
                overflow++;
            }
        }

        /** Le rang d'un corps nommé, {@link #ROOT_BODY} pour {@code null} ; lève pour un nom que le véhicule n'a pas. */
        private int rank(String body) {
            if (body == null) {
                return ROOT_BODY;
            }
            int rank = bodies.indexOf(body);
            if (rank < 0) {
                throw new IllegalArgumentException("corps « " + body + " » inconnu de ce véhicule ; ses corps : "
                        + String.join(", ", bodies.stream().filter(Objects::nonNull).toList()));
            }
            return rank;
        }

        /** Un point du monde au repère du corps, à sa pose du début du tick, celle que la vue lit. */
        private float[] onBody(String body, net.minecraft.world.phys.Vec3 point) {
            floats("point", point);
            dev.axion.api.vehicle.BodyView pose;
            try {
                pose = body == null ? view.body() : view.body(body);
            } catch (UnsupportedOperationException unknown) {
                throw new IllegalStateException("point du monde sur « " + (body == null ? "corps racine" : body)
                        + " » : la vue de ce tick ne sait pas la pose du corps", unknown);
            }
            double[] at = pose.position();
            double[] q = pose.rotation();
            org.joml.Vector3d local = new org.joml.Quaterniond(q[0], q[1], q[2], q[3]).conjugate()
                    .transform(new org.joml.Vector3d(point.x - at[0], point.y - at[1], point.z - at[2]));
            return floats("point", new net.minecraft.world.phys.Vec3(local.x, local.y, local.z));
        }

        /** Les trois composantes en {@code float} ; lève si l'une n'est pas finie ou dépasse ce qu'un float porte. */
        private static float[] floats(String what, net.minecraft.world.phys.Vec3 v) {
            double[] values = {v.x, v.y, v.z};
            float[] out = new float[3];
            for (int axis = 0; axis < 3; axis++) {
                if (!Double.isFinite(values[axis]) || Math.abs(values[axis]) > Float.MAX_VALUE) {
                    throw new IllegalArgumentException(what + " " + v
                            + " : composante non finie ou hors de ce que le moteur physique porte");
                }
                out[axis] = (float) values[axis];
            }
            return out;
        }

        private void open() {
            if (closed) {
                throw new IllegalStateException("sortie du contrôleur " + cause
                        + " : valable pendant son appel seulement");
            }
        }

        @Override
        public void modify(String parameter, Modifier.Operation operation, double amount) {
            open();
            Objects.requireNonNull(parameter, "parameter");
            Objects.requireNonNull(operation, "operation");
            if (!view.hasParameter(parameter)) {
                throw new IllegalArgumentException("paramètre « " + parameter + " » inconnu de ce véhicule");
            }
            if (!Double.isFinite(amount)) {
                throw new IllegalArgumentException("quantité non finie pour « " + parameter + " » : " + amount);
            }
            modifiers.put(parameter, new Modifier(cause, parameter, operation, amount));
        }

        @Override
        public void wheelTorque(int wheel, double torque) {
            open();
            Objects.checkIndex(wheel, torques.length);
            if (!Double.isFinite(torque) || Math.abs(torque) > Float.MAX_VALUE) {
                throw new IllegalArgumentException("couple de la roue " + wheel + " : " + torque
                        + ", non fini ou hors de ce que le moteur physique porte");
            }
            torques[wheel] = (float) torque;
        }

        @Override
        public void trackTorque(String track, double torque) {
            open();
            Objects.requireNonNull(track, "track");
            int rank = tracks.indexOf(track);
            if (rank < 0) {
                throw new IllegalArgumentException("chenille « " + track + " » inconnue de ce véhicule ; ses chenilles : "
                        + (tracks.isEmpty() ? "aucune" : String.join(", ", tracks)));
            }
            if (!Double.isFinite(torque) || Math.abs(torque) > Float.MAX_VALUE) {
                throw new IllegalArgumentException("couple de la chenille « " + track + " » : " + torque
                        + ", non fini ou hors de ce que le moteur physique porte");
            }
            trackTorques[rank] = (float) torque;
        }

        @Override
        public void joint(String name, JointCommand command) {
            open();
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(command, "command");
            dev.axion.api.assembly.JointResult refused = jointTable.refusal(name, command);
            if (refused != null) {
                throw new IllegalArgumentException("joint « " + name + " » : " + reason(refused));
            }
            joints.merge(name, command, ControllerRunner::over);
        }

        @Override
        public void foot(String leg, net.minecraft.world.phys.Vec3 point) {
            open();
            Objects.requireNonNull(leg, "leg");
            Objects.requireNonNull(point, "point");
            double[] at = {point.x, point.y, point.z};
            String refused = dev.axion.definition.LegCommands.refusal(legSpec, leg, at, null);
            if (refused != null) {
                throw new IllegalArgumentException("foot : " + refused
                        + (legSpec.declared() ? " ; il a : " + String.join(", ", legSpec.legs()) : ""));
            }
            feet.put(leg, at);
        }

        @Override
        public void gait(String name) {
            open();
            Objects.requireNonNull(name, "name");
            String refused = dev.axion.definition.LegCommands.refusal(legSpec, null, null, name);
            if (refused != null) {
                throw new IllegalArgumentException("gait : " + refused
                        + (legSpec.declared() ? " ; il a : " + String.join(", ", legSpec.gaits()) : ""));
            }
            gait = name;
        }

        /** Ce qu'un refus dit à l'auteur d'un contrôleur. */
        private static String reason(dev.axion.api.assembly.JointResult refused) {
            return switch (refused) {
                case UNKNOWN_JOINT -> "ce véhicule n'a pas de joint de ce nom";
                case NOT_COMMANDABLE -> "son moteur ne déclare pas max_force et max_speed";
                case COUPLED_FOLLOWER -> "il suit un autre joint par un couplage : on commande celui qui mène";
                case NOT_A_SERVO -> "une cible sur un moteur en vitesse";
                case NOT_FINITE -> "une valeur non finie";
                default -> refused.name();
            };
        }

        @Override
        public void variable(String name, double value) {
            open();
            Objects.requireNonNull(name, "name");
            if (!view.hasVariable(name)) {
                throw new IllegalArgumentException("variable « " + name + " » inconnue de ce véhicule");
            }
            variables.put(name, value);
        }
    }
}
