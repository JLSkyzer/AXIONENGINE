package dev.axion.render;

import com.google.gson.JsonObject;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.function.ToDoubleFunction;

/**
 * Les sources procédurales d'une definition, lues par leur nom hors d'une piste (ADR-173 D1) : par un contrôleur de
 * véhicule ({@code VehicleView.source}) ou par un mod ({@code Assembly.source}), des deux côtés. Chaque nom se résout
 * une fois, par la sonde même des jauges ({@link ProceduralTracks#probe}) : une source vaut la même chose dans un JSON
 * et dans du Java. Logique pure, sans Forge.
 *
 * <p>Un lecteur appartient à une instance et à son thread.
 */
public final class SourceReader {

    /** Les familles de l'ANNEXE A.4, dites quand un nom n'en est pas une. */
    static final String FAMILIES = "vehicle.*, engine.*, transmission.*, wheel.<roue>.*, thruster.<propulseur>.*,"
            + " load.<charge>.*, ballast.<ballast>.level,"
            + " body.*, body.<corps>.*, joint.<joint>.*,"
            + " seat.<siège>.occupied, seat.<siège>.look_yaw, seat.<siège>.look_pitch,"
            + " attach.<socket>.*, socket.<socket>.*, time.seconds, var.<variable>, input.<axe>, world.*";

    private final JsonObject root;
    /**
     * Les noms que la definition déclare, relevés une fois. Relus du document à chaque corps lu, ils coûtaient de 45 à
     * 120 µs par appel à un contrôleur qui lit deux fois son corps, et le faisaient couper ({@code E-1011}, A386).
     */
    private final ProceduralTracks.Names names;
    private final Map<String, ProceduralTracks.Probe> probes = new HashMap<>();

    /**
     * @param root le document de la definition
     */
    public SourceReader(JsonObject root) {
        this.root = Objects.requireNonNull(root, "root");
        names = ProceduralTracks.Names.of(root);
    }

    /**
     * {@return la valeur d'une source dans une trame}
     *
     * @param name le nom de la source, de l'ANNEXE A.4
     * @param frame la trame
     * @throws IllegalArgumentException si le nom n'est pas une source, ou nomme ce que la definition n'a pas
     */
    public double read(String name, ProceduralTracks.Frame frame) {
        Objects.requireNonNull(name, "name");
        ProceduralTracks.Probe probe = probes.get(name);
        if (probe == null) {
            probe = ProceduralTracks.probe(root, name);
            if (probe == null) {
                throw new IllegalArgumentException("source « " + name + " » inconnue de cette definition ; les"
                        + " familles de l'ANNEXE A.4 : " + FAMILIES);
            }
            probes.put(name, probe);
        }
        return probe.read(frame);
    }

    /**
     * {@return un corps de la definition, lu dans une trame (ADR-204 D5)}
     *
     * @param name son nom dans {@code bodies} ; {@code null} pour le corps racine
     * @param frame la trame
     * @throws IllegalArgumentException si la definition ne déclare pas de corps de ce nom
     * @throws IllegalStateException si la trame ne connaît pas ce corps
     */
    public dev.axion.api.vehicle.BodyView body(String name, ProceduralTracks.Frame frame) {
        List<String> bodies = names.bodies();
        int rank = name == null ? 0 : bodies.indexOf(name);
        if (rank < 0) {
            throw new IllegalArgumentException("corps « " + name + " » inconnu de cette definition ; elle déclare : "
                    + String.join(", ", bodies.stream().filter(Objects::nonNull).toList()));
        }
        Motion.Body body = frame.motion().get().body(rank);
        if (body == null) {
            throw new IllegalStateException("le corps « " + (name == null ? "racine" : name)
                    + " » n'a pas d'état connu à cet instant");
        }
        String shown = name != null ? name : rank < bodies.size() && bodies.get(rank) != null ? bodies.get(rank) : "";
        return new BodyReading(shown, body);
    }

    /**
     * {@return un joint de la definition, lu dans une trame (ADR-216 D2)}
     *
     * @param name son nom dans {@code joints}
     * @param frame la trame
     * @throws IllegalArgumentException si la definition ne déclare pas de joint de ce nom
     */
    public dev.axion.api.assembly.JointView joint(String name, ProceduralTracks.Frame frame) {
        return view(root, names, frame.motion().get(), name).orElseThrow(() -> new IllegalArgumentException(
                "joint « " + name + " » inconnu de cette definition ; elle déclare : " + String.join(", ",
                        names.joints().stream().filter(Objects::nonNull).toList())));
    }

    /**
     * {@return un joint dans un mouvement (ADR-216 D2) ; vide si la definition ne le déclare pas} Une grandeur que le
     * mouvement ne porte pas vaut {@code NaN}.
     *
     * @param root la definition
     * @param motion le mouvement de l'assembly
     * @param name le nom du joint
     */
    public static java.util.Optional<dev.axion.api.assembly.JointView> view(com.google.gson.JsonObject root,
            Motion motion, String name) {
        return view(root, ProceduralTracks.Names.of(root), motion, name);
    }

    private static java.util.Optional<dev.axion.api.assembly.JointView> view(JsonObject root,
            ProceduralTracks.Names names, Motion motion, String name) {
        int rank = names.joints().indexOf(Objects.requireNonNull(name, "name"));
        if (rank < 0) {
            return java.util.Optional.empty();
        }
        String type = root.getAsJsonArray("joints").get(rank).getAsJsonObject().get("type").getAsString();
        dev.axion.api.assembly.JointView.Type kind =
                dev.axion.api.assembly.JointView.Type.valueOf(type.toUpperCase(java.util.Locale.ROOT));
        Motion.Joint joint = motion.joint(rank);
        if (joint == null) {
            return java.util.Optional.of(new dev.axion.api.assembly.JointView(name, kind, Double.NaN, Double.NaN,
                    Double.NaN, Double.NaN, false, false, java.util.Optional.empty()));
        }
        java.util.Optional<dev.axion.api.assembly.JointView.Setpoint> setpoint =
                java.util.Optional.ofNullable(joint.setpoint()).map(applied ->
                        new dev.axion.api.assembly.JointView.Setpoint(Float.isNaN(applied.target())
                                ? java.util.OptionalDouble.empty() : java.util.OptionalDouble.of(applied.target()),
                                applied.speed(), applied.maxForce()));
        return java.util.Optional.of(new dev.axion.api.assembly.JointView(name, kind, joint.position(),
                joint.velocity(), joint.force(), joint.torque(), (joint.bits() & Motion.Joint.BROKEN) != 0,
                (joint.bits() & Motion.Joint.JAMMED) != 0, setpoint));
    }

    /**
     * {@return la lecture d'un instant} : la trame n'est construite qu'à la première source ou au premier corps lus,
     * puis relue — le monde se lit une fois par tick et par assembly au plus.
     *
     * @param frame construit la trame de l'instant
     */
    public Instant at(Supplier<ProceduralTracks.Frame> frame) {
        return new Instant(Objects.requireNonNull(frame, "frame"));
    }

    /** Les sources et les corps d'un instant, lus sur une seule trame. */
    public final class Instant implements ToDoubleFunction<String> {

        private final Supplier<ProceduralTracks.Frame> frame;
        private ProceduralTracks.Frame built;
        private long preparationNanos;

        private Instant(Supplier<ProceduralTracks.Frame> frame) {
            this.frame = frame;
        }

        private ProceduralTracks.Frame frame() {
            if (built == null) {
                long start = System.nanoTime();
                ProceduralTracks.Frame read = frame.get();
                Supplier<Motion> motion = read.motion();
                // Les corps et les joints se construisent à leur première lecture : ce temps est aussi celui du moteur.
                built = read.withMotion(() -> {
                    long from = System.nanoTime();
                    try {
                        return motion.get();
                    } finally {
                        preparationNanos += System.nanoTime() - from;
                    }
                }, read.received());
                preparationNanos += System.nanoTime() - start;
            }
            return built;
        }

        /**
         * {@return le temps passé à construire la trame de l'instant et ses corps, en nanosecondes (horloge du système)}
         * Le travail du moteur, non celui d'un contrôleur qui lit : le coût d'un contrôleur ne le compte pas (ADR-204,
         * précision de la tranche 4).
         */
        public long preparationNanos() {
            return preparationNanos;
        }

        @Override
        public double applyAsDouble(String name) {
            return read(name, frame());
        }

        /**
         * {@return un joint de la definition à cet instant (ADR-216 D2)}
         *
         * @param name son nom dans {@code joints}
         */
        public dev.axion.api.assembly.JointView joint(String name) {
            return SourceReader.this.joint(name, frame());
        }

        /**
         * {@return un corps de la definition à cet instant}
         *
         * @param name son nom dans {@code bodies}, {@code null} pour le corps racine
         */
        public dev.axion.api.vehicle.BodyView body(String name) {
            return SourceReader.this.body(name, frame());
        }

        /**
         * {@return les chenilles de la definition à cet instant (ADR-217 D6)}, dans l'ordre de {@code vehicle.tracks.list} ;
         * une grandeur que la trame ne porte pas vaut {@code NaN}
         */
        public List<dev.axion.api.vehicle.TrackView> tracks() {
            ProceduralTracks.Names named = names;
            List<dev.axion.api.vehicle.TrackView> views = new java.util.ArrayList<>();
            for (int rank = 0; rank < named.tracks().size(); rank++) {
                String track = named.tracks().get(rank);
                if (track == null) {
                    continue;
                }
                Map<String, Double> compression = new java.util.LinkedHashMap<>();
                for (String node : named.roadWheels().get(rank)) {
                    if (node != null) {
                        compression.put(node, applyAsDouble("road_wheel." + node + ".compression"));
                    }
                }
                views.add(new dev.axion.api.vehicle.TrackView(track, applyAsDouble("track." + track + ".speed"),
                        applyAsDouble("track." + track + ".travel"),
                        applyAsDouble("track." + track + ".on_ground") > 0.5,
                        applyAsDouble("track." + track + ".slip"), applyAsDouble("track." + track + ".slip_lateral"),
                        applyAsDouble("track." + track + ".load"), compression));
            }
            return List.copyOf(views);
        }

        /**
         * {@return l'environnement à la position du corps racine à cet instant (ADR-214 D3)}
         *
         * @throws UnsupportedOperationException si la trame ne le porte pas
         */
        public dev.axion.api.physics.EnvironmentSample environment() {
            return environmentOf(frame());
        }
    }

    /**
     * {@return l'environnement à la position du corps racine d'une trame (ADR-214 D3)}
     *
     * @param frame la trame
     * @throws UnsupportedOperationException si la trame ne porte ni l'environnement ni la position
     */
    static dev.axion.api.physics.EnvironmentSample environmentOf(ProceduralTracks.Frame frame) {
        Motion motion = frame.motion().get();
        Motion.Body root = motion.body(0);
        if (motion.environment() == null || root == null || root.position() == null) {
            throw new UnsupportedOperationException("environment : la trame ne porte pas l'environnement");
        }
        return motion.environmentAt(root.position());
    }
}
