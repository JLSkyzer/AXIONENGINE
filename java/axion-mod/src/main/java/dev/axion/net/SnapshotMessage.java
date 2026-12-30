package dev.axion.net;

import dev.axion.api.assembly.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * {@code S2C_Snapshot} (21.5, ADR-150 D6) : les états des assemblies qu'un joueur suit, chacun complet ou
 * en delta sur une base qu'il nomme.
 *
 * <pre>
 * genre u8 = 5 | séquence varuint | tick serveur varulong | descripteur u8 | n varuint | n entrées
 * entrée : handle varuint | drapeaux varuint | [base varuint] | position | rotation 48 bits
 *          | [vitesses 6 × i16] | [emprise 6 × i16] | [corps] | [joints] | [animation] | [roues] | [véhicule]
 *          | [variables] | [paramètres]
 * position : 3 × i64 absolus (entrée complète) ou 3 × i32 de delta, au 1/1024 de bloc
 * corps : n varuint | n × (node varuint | position 3 × i32 au 1/1024 de bloc | rotation 48 bits)
 * joints : n varuint | ⌈2n / 8⌉ octets, deux bits par joint
 * animation : masque u8 des couches non vides | par couche : clip + 1 varuint | tick varulong
 *             | temps de clip f32 | vitesse f32 | poids f32 | fondu f32
 * roues : n varuint | n × (compression i8 | vitesse de rotation i16 | braquage i8) | ⌈n / 8⌉ octets,
 *         un bit de contact par roue
 * véhicule : régime i16 | charge u8 | rapport i8 | drapeaux u8 | accélérateur u8 | frein u8 | direction i8
 *            | frein à main u8
 * variables : n varuint | ⌈n / 8⌉ octets, un bit par variable présente | f32 par variable présente, par rang
 * paramètres : tick d'effet varulong | n varuint | n × (cause utf8 | paramètre utf8 | opération u8 | origine u8
 *              | quantité f64)
 * portées : n varuint | n × (identifiant réseau varuint | corps u8 | place 3 × varint zigzag au 1/256 de bloc)
 * lectures : n u8 | n × (rang u16 | valeur f32)
 * azimuts : n u8 | n × (siège u8 | azimut u8 au 360/256 de degré)
 * </pre>
 *
 * <p>Une entrée en delta nomme la séquence du snapshot qui portait sa base : le client vérifie qu'il la
 * tient, et redemande l'entrée complète sinon, plutôt que d'appliquer un delta à la mauvaise base. Une
 * vitesse ou une emprise absentes d'un delta sont celles de la base ; absentes d'une entrée complète, la
 * vitesse est nulle et l'emprise inconnue.
 *
 * <p>Les corps autres que le corps racine, en poses relatives à lui, et les bits de chaque joint suivent
 * (descripteur 2, ADR-151 D8). Chacun part entier quand il a changé depuis la base, et pas du tout
 * sinon : absents d'un delta, ce sont ceux de la base ; absents d'une entrée complète, l'assembly n'en a
 * pas.
 *
 * <p>L'animation (descripteur 3, ADR-155) suit la même règle : la dernière commande de chaque couche,
 * entière quand elle a changé depuis la base ({@link AnimationLayers}).
 *
 * <p>Les roues (descripteur 4, ADR-159 D9) aussi : entières quand elles ont changé depuis la base
 * ({@link AssemblyState.Wheels}) ; le nombre de roues, plus 64 si la position de leur escamotage suit (descripteur 25,
 * CAP-100). Et l'état du véhicule (descripteur 5, ADR-163 D1), dont l'entrée a fait passer
 * les drapeaux sur 16 bits ({@link AssemblyState.Vehicle}), puis les variables de contenu que ce joueur reçoit
 * (ADR-163 D2, {@link AssemblyState.VariableValues}). Enfin les modificateurs posés sur les paramètres de l'assembly
 * (descripteur 6, ADR-167 D8, {@link AssemblyState.Modifiers}) : dans l'ordre de leur pose, l'opération à son rang
 * dans {@link Modifier.Operation}, l'origine à son code de {@link AssemblyState.Posed}, la quantité bit pour bit.
 *
 * <p>Les entités qu'une assembly porte (descripteur 18, ADR-184 D1) suivent, entières quand elles ont changé depuis la
 * base ({@link AssemblyState.Carried}). Les lectures que les autres clients ne calculent pas (descripteur 19, ADR-204 D6)
 * suivent, de même ({@link AssemblyState.Readings}). L'azimut de chaque occupant debout dans le repère de son siège
 * (descripteur 24, ADR-209, tranche 7) termine l'entrée ({@link AssemblyState.Azimuths}) ; son drapeau est le dix-septième,
 * et les drapeaux passent de 16 bits à un entier variable : deux octets jusqu'au quatorzième, trois au-delà.
 *
 * @param sequence numéro du snapshot chez l'émetteur, à partir de 1
 * @param serverTick tick du serveur dont il porte les états
 * @param descriptor version du descripteur d'états procéduraux
 * @param entries entrées, une par assembly au plus
 * @param distanceScales l'échelle effective des distances (ADR-207 D5) des assemblies de {@code entries} où elle n'est pas
 *     de 1, par identifiant réseau ; après les entrées, sur le fil, sous la précision de
 *     {@link Quantization#distanceScaleCode}
 */
public record SnapshotMessage(int sequence, long serverTick, int descriptor, List<Entry> entries,
        java.util.Map<Integer, Float> distanceScales) {

    /**
     * Le descripteur d'états procéduraux (ADR-150 D6) : 27 depuis le régime de l'arbre des propulseurs (A412) ; 26 depuis le drapeau « retenu » du véhicule (ADR-240 D10) ; 25 depuis la position des roues escamotables (CAP-100, ADR-228) ; 24 depuis l'azimut des occupants debout
     * (ADR-209, tranche 7) ; 23 depuis les rotations sur 48 bits, où zéro est un pas ; 22 depuis les vitesses linéaires au-delà de la pleine échelle des
     * pas, marquées dans leur pas x et suivies de leurs trois composantes en {@code float} (ADR-211 D7) ; 21 depuis le tangage, le roulis et le lacet dans l'état du
     * véhicule (ADR-208 D3) ; 20 depuis l'échelle effective des distances, en fin de message
     * (ADR-207 D5) ; 19 depuis les lectures envoyées (ADR-204 D6) ; 18 depuis les entités qu'une assembly porte (ADR-184 D1) ;
     * 17 depuis les moteurs électriques du véhicule (ADR-182 D5) ;
     * 16 depuis les 4 réserves d'énergie du véhicule (ADR-182) ; 13
     * à 15 pour son énergie, l'usure de ses pneus et son mouillé (ADR-176) ; 12 depuis le compte des capteurs (ADR-174 D5) ; 11 depuis les variables par siège (ADR-174 D2) ; 10 depuis le masque de nodes d'une couche d'animation
     * (ADR-174 D4) ; 9 depuis l'état des nodes (ADR-174 D3) ; 8 depuis les réglages
     * des attaches ; 7 depuis les attaches (ADR-171 D7) ; 6 depuis les
     * modificateurs des paramètres (ADR-167 D8), après
     * l'état du véhicule et les drapeaux sur 16 bits (5, ADR-163 D1), les roues (4, ADR-159 D9), l'animation (3,
     * ADR-155), les corps autres que le corps racine et les joints (2, ADR-151 D8).
     */
    public static final int DESCRIPTOR_VERSION = 27;

    /**
     * La longueur maximale d'une cause ou d'un nom de paramètre sur le fil, en octets : {@link Modifier#MAX_LENGTH}
     * caractères, trois octets au plus chacun en UTF-8.
     */
    static final int MAX_MODIFIER_TEXT_BYTES = 3 * Modifier.MAX_LENGTH;

    /** Nombre maximal d'entrées d'un snapshot (R-1691). */
    static final int MAX_ENTRIES = 8192;

    static final int FLAG_FULL = 1;
    static final int FLAG_VELOCITY = 2;
    static final int FLAG_BOUNDS = 4;
    static final int FLAG_SLEEPING = 8;
    static final int FLAG_BODIES = 16;
    static final int FLAG_JOINTS = 32;
    static final int FLAG_ANIMATION = 64;
    static final int FLAG_WHEELS = 128;
    static final int FLAG_VEHICLE = 256;
    static final int FLAG_VARIABLES = 512;
    /** Avec les fréquents : une entité portée se redit à chaque pas qu'elle fait (échangé avec les paramètres, descripteur 24). */
    static final int FLAG_CARRIED = 1024;
    static final int FLAG_LINKS = 2048;
    static final int FLAG_NODES = 4096;
    static final int FLAG_SENSORS = 8192;
    static final int FLAG_PARAMETERS = 16384;
    static final int FLAG_READINGS = 32768;
    static final int FLAG_AZIMUTHS = 65536;
    private static final int KNOWN_FLAGS = FLAG_FULL | FLAG_VELOCITY | FLAG_BOUNDS | FLAG_SLEEPING | FLAG_BODIES
            | FLAG_JOINTS | FLAG_ANIMATION | FLAG_WHEELS | FLAG_VEHICLE | FLAG_VARIABLES | FLAG_PARAMETERS
            | FLAG_LINKS | FLAG_NODES | FLAG_SENSORS | FLAG_CARRIED | FLAG_READINGS | FLAG_AZIMUTHS;

    /**
     * Un snapshot sans échelle des distances : toutes les assemblies à 1.
     *
     * @param sequence séquence du snapshot
     * @param serverTick tick du serveur
     * @param descriptor version du descripteur d'états
     * @param entries entrées
     */
    public SnapshotMessage(int sequence, long serverTick, int descriptor, List<Entry> entries) {
        this(sequence, serverTick, descriptor, entries, java.util.Map.of());
    }

    /** Copie les entrées et les échelles. */
    public SnapshotMessage {
        entries = List.copyOf(entries);
        distanceScales = java.util.Map.copyOf(distanceScales);
    }

    /**
     * L'entrée d'une assembly.
     *
     * @param handle identifiant réseau de l'entité de l'assembly
     * @param base séquence du snapshot qui portait la base du delta, {@code 0} pour une entrée complète
     * @param x position x absolue (entrée complète) ou delta
     * @param y position y absolue ou delta
     * @param z position z absolue ou delta
     * @param rotation rotation « smallest three »
     * @param velocity vitesses, ou {@code null} : celles de la base, nulles pour une entrée complète
     * @param bounds emprise, ou {@code null} : celle de la base, inconnue pour une entrée complète
     * @param sleeping le corps dort
     * @param bodies corps autres que le corps racine, ou {@code null} : ceux de la base, aucun pour une
     *     entrée complète
     * @param joints bits des joints, ou {@code null} : ceux de la base, aucun pour une entrée complète
     * @param animation état d'animation, ou {@code null} : celui de la base, aucun pour une entrée complète
     * @param wheels état des roues, ou {@code null} : celui de la base, aucun pour une entrée complète
     * @param vehicle état du véhicule, ou {@code null} : celui de la base, aucun pour une entrée complète
     * @param variables variables de contenu, ou {@code null} : celles de la base, aucune pour une entrée complète
     * @param parameters modificateurs des paramètres, ou {@code null} : ceux de la base, aucun pour une entrée
     *     complète
     * @param links attaches posées, ou {@code null} : celles de la base, aucune pour une entrée complète (ADR-171 D7)
     * @param nodes état des nodes, ou {@code null} : celui de la base, aucun pour une entrée complète (ADR-174 D3)
     * @param sensors comptes des capteurs, ou {@code null} : ceux de la base, aucun pour une entrée complète
     *     (ADR-174 D5)
     * @param carried entités portées, ou {@code null} : celles de la base, aucune pour une entrée complète (ADR-184 D1)
     * @param readings lectures envoyées, ou {@code null} : celles de la base, aucune pour une entrée complète (ADR-204
     *     D6)
     * @param azimuths azimuts des occupants debout, ou {@code null} : ceux de la base, aucun pour une entrée complète
     *     (ADR-209, tranche 7)
     */
    public record Entry(
            int handle,
            int base,
            long x,
            long y,
            long z,
            long rotation,
            AssemblyState.Velocity velocity,
            AssemblyState.Bounds bounds,
            boolean sleeping,
            List<AssemblyState.Body> bodies,
            AssemblyState.JointBits joints,
            AnimationLayers animation,
            AssemblyState.Wheels wheels,
            AssemblyState.Vehicle vehicle,
            AssemblyState.VariableValues variables,
            AssemblyState.Modifiers parameters,
            AssemblyState.Links links,
            NodeStates nodes,
            AssemblyState.SensorCounts sensors,
            AssemblyState.Carried carried,
            AssemblyState.Readings readings,
            AssemblyState.Azimuths azimuths) {

        /** Copie les corps. */
        public Entry {
            bodies = bodies == null ? null : List.copyOf(bodies);
        }

        /** Une entrée sans lecture dite : celles de la base, aucune pour une entrée complète. */
        public Entry(int handle, int base, long x, long y, long z, long rotation, AssemblyState.Velocity velocity,
                AssemblyState.Bounds bounds, boolean sleeping, List<AssemblyState.Body> bodies,
                AssemblyState.JointBits joints, AnimationLayers animation, AssemblyState.Wheels wheels,
                AssemblyState.Vehicle vehicle, AssemblyState.VariableValues variables,
                AssemblyState.Modifiers parameters, AssemblyState.Links links, NodeStates nodes,
                AssemblyState.SensorCounts sensors, AssemblyState.Carried carried) {
            this(handle, base, x, y, z, rotation, velocity, bounds, sleeping, bodies, joints, animation, wheels,
                    vehicle, variables, parameters, links, nodes, sensors, carried, null);
        }

        /** Une entrée sans azimut dit : ceux de la base, aucun pour une entrée complète. */
        public Entry(int handle, int base, long x, long y, long z, long rotation, AssemblyState.Velocity velocity,
                AssemblyState.Bounds bounds, boolean sleeping, List<AssemblyState.Body> bodies,
                AssemblyState.JointBits joints, AnimationLayers animation, AssemblyState.Wheels wheels,
                AssemblyState.Vehicle vehicle, AssemblyState.VariableValues variables,
                AssemblyState.Modifiers parameters, AssemblyState.Links links, NodeStates nodes,
                AssemblyState.SensorCounts sensors, AssemblyState.Carried carried, AssemblyState.Readings readings) {
            this(handle, base, x, y, z, rotation, velocity, bounds, sleeping, bodies, joints, animation, wheels,
                    vehicle, variables, parameters, links, nodes, sensors, carried, readings, null);
        }

        /** Une entrée sans entité portée dite : celles de la base, aucune pour une entrée complète. */
        public Entry(int handle, int base, long x, long y, long z, long rotation, AssemblyState.Velocity velocity,
                AssemblyState.Bounds bounds, boolean sleeping, List<AssemblyState.Body> bodies,
                AssemblyState.JointBits joints, AnimationLayers animation, AssemblyState.Wheels wheels,
                AssemblyState.Vehicle vehicle, AssemblyState.VariableValues variables,
                AssemblyState.Modifiers parameters, AssemblyState.Links links, NodeStates nodes,
                AssemblyState.SensorCounts sensors) {
            this(handle, base, x, y, z, rotation, velocity, bounds, sleeping, bodies, joints, animation, wheels,
                    vehicle, variables, parameters, links, nodes, sensors, null);
        }

        /** Une entrée sans compte de capteur dit : ceux de la base, aucun pour une entrée complète. */
        public Entry(int handle, int base, long x, long y, long z, long rotation, AssemblyState.Velocity velocity,
                AssemblyState.Bounds bounds, boolean sleeping, List<AssemblyState.Body> bodies,
                AssemblyState.JointBits joints, AnimationLayers animation, AssemblyState.Wheels wheels,
                AssemblyState.Vehicle vehicle, AssemblyState.VariableValues variables,
                AssemblyState.Modifiers parameters, AssemblyState.Links links, NodeStates nodes) {
            this(handle, base, x, y, z, rotation, velocity, bounds, sleeping, bodies, joints, animation, wheels,
                    vehicle, variables, parameters, links, nodes, null);
        }

        /**
         * Une entrée sans état de node dit : celui de la base, aucun pour une entrée complète.
         *
         * @param handle identifiant réseau de l'entité
         * @param base séquence de la base, 0 pour une entrée complète
         * @param x position x absolue ou delta
         * @param y position y absolue ou delta
         * @param z position z absolue ou delta
         * @param rotation rotation « smallest three »
         * @param velocity vitesses, ou {@code null}
         * @param bounds emprise, ou {@code null}
         * @param sleeping le corps dort
         * @param bodies corps autres que le corps racine, ou {@code null}
         * @param joints bits des joints, ou {@code null}
         * @param animation état d'animation, ou {@code null}
         * @param wheels état des roues, ou {@code null}
         * @param vehicle état du véhicule, ou {@code null}
         * @param variables variables de contenu, ou {@code null}
         * @param parameters modificateurs des paramètres, ou {@code null}
         * @param links attaches posées, ou {@code null}
         */
        public Entry(int handle, int base, long x, long y, long z, long rotation, AssemblyState.Velocity velocity,
                AssemblyState.Bounds bounds, boolean sleeping, List<AssemblyState.Body> bodies,
                AssemblyState.JointBits joints, AnimationLayers animation, AssemblyState.Wheels wheels,
                AssemblyState.Vehicle vehicle, AssemblyState.VariableValues variables,
                AssemblyState.Modifiers parameters, AssemblyState.Links links) {
            this(handle, base, x, y, z, rotation, velocity, bounds, sleeping, bodies, joints, animation, wheels,
                    vehicle, variables, parameters, links, null, null);
        }

        /**
         * Une entrée sans attache dite : celles de la base, aucune pour une entrée complète.
         *
         * @param handle identifiant réseau de l'entité
         * @param base séquence de la base, 0 pour une entrée complète
         * @param x position x absolue ou delta
         * @param y position y absolue ou delta
         * @param z position z absolue ou delta
         * @param rotation rotation « smallest three »
         * @param velocity vitesses, ou {@code null}
         * @param bounds emprise, ou {@code null}
         * @param sleeping le corps dort
         * @param bodies corps autres que le corps racine, ou {@code null}
         * @param joints bits des joints, ou {@code null}
         * @param animation état d'animation, ou {@code null}
         * @param wheels état des roues, ou {@code null}
         * @param vehicle état du véhicule, ou {@code null}
         * @param variables variables de contenu, ou {@code null}
         * @param parameters modificateurs des paramètres, ou {@code null}
         */
        public Entry(int handle, int base, long x, long y, long z, long rotation, AssemblyState.Velocity velocity,
                AssemblyState.Bounds bounds, boolean sleeping, List<AssemblyState.Body> bodies,
                AssemblyState.JointBits joints, AnimationLayers animation, AssemblyState.Wheels wheels,
                AssemblyState.Vehicle vehicle, AssemblyState.VariableValues variables,
                AssemblyState.Modifiers parameters) {
            this(handle, base, x, y, z, rotation, velocity, bounds, sleeping, bodies, joints, animation, wheels,
                    vehicle, variables, parameters, null);
        }

        /** {@return vrai pour une entrée complète} */
        public boolean full() {
            return base == 0;
        }

        /**
         * @param handle identifiant réseau de l'entité
         * @param state état de l'assembly
         * @return l'entrée complète
         */
        public static Entry full(int handle, AssemblyState state) {
            AssemblyState.Velocity velocity =
                    AssemblyState.Velocity.ZERO.equals(state.velocity()) ? null : state.velocity();
            return new Entry(handle, 0, state.x(), state.y(), state.z(), state.rotation(), velocity,
                    state.bounds(), state.sleeping(), state.bodies().isEmpty() ? null : state.bodies(),
                    state.joints().count() == 0 ? null : state.joints(),
                    AnimationLayers.NONE.equals(state.animation()) ? null : state.animation(),
                    state.wheels().count() == 0 ? null : state.wheels(),
                    AssemblyState.Vehicle.NONE.equals(state.vehicle()) ? null : state.vehicle(),
                    state.variables().count() == 0 ? null : state.variables(),
                    AssemblyState.Modifiers.NONE.equals(state.parameters()) ? null : state.parameters(),
                    AssemblyState.Links.NONE.equals(state.links()) ? null : state.links(),
                    NodeStates.NONE.equals(state.nodes()) ? null : state.nodes(),
                    AssemblyState.SensorCounts.NONE.equals(state.sensors()) ? null : state.sensors(),
                    AssemblyState.Carried.NONE.equals(state.carried()) ? null : state.carried(),
                    AssemblyState.Readings.NONE.equals(state.readings()) ? null : state.readings(),
                    AssemblyState.Azimuths.NONE.equals(state.azimuths()) ? null : state.azimuths());
        }

        /**
         * L'entrée en delta sur une base, ou complète si un delta ne peut pas la dire : un écart qui ne
         * tient pas sur 32 bits, ou une emprise disparue depuis la base.
         *
         * @param handle identifiant réseau de l'entité
         * @param baseSequence séquence du snapshot qui portait la base, à partir de 1
         * @param base état de la base, tel que le client le tient
         * @param state état courant
         * @return l'entrée
         */
        public static Entry delta(int handle, int baseSequence, AssemblyState base, AssemblyState state) {
            long dx = state.x() - base.x();
            long dy = state.y() - base.y();
            long dz = state.z() - base.z();
            if (!fitsInt(dx) || !fitsInt(dy) || !fitsInt(dz) || (state.bounds() == null && base.bounds() != null)) {
                return full(handle, state);
            }
            AssemblyState.Velocity velocity = state.velocity().equals(base.velocity()) ? null : state.velocity();
            AssemblyState.Bounds bounds = Objects.equals(state.bounds(), base.bounds()) ? null : state.bounds();
            List<AssemblyState.Body> bodies = state.bodies().equals(base.bodies()) ? null : state.bodies();
            AssemblyState.JointBits joints = state.joints().equals(base.joints()) ? null : state.joints();
            AnimationLayers animation = state.animation().equals(base.animation()) ? null : state.animation();
            AssemblyState.Wheels wheels = state.wheels().equals(base.wheels()) ? null : state.wheels();
            AssemblyState.Vehicle vehicle = state.vehicle().equals(base.vehicle()) ? null : state.vehicle();
            AssemblyState.VariableValues variables =
                    state.variables().equals(base.variables()) ? null : state.variables();
            AssemblyState.Modifiers parameters = state.parameters().equals(base.parameters()) ? null : state.parameters();
            AssemblyState.Links links = state.links().equals(base.links()) ? null : state.links();
            NodeStates nodes = state.nodes().equals(base.nodes()) ? null : state.nodes();
            AssemblyState.SensorCounts sensors = state.sensors().equals(base.sensors()) ? null : state.sensors();
            AssemblyState.Carried carried = state.carried().equals(base.carried()) ? null : state.carried();
            AssemblyState.Readings readings = state.readings().equals(base.readings()) ? null : state.readings();
            AssemblyState.Azimuths azimuths = state.azimuths().equals(base.azimuths()) ? null : state.azimuths();
            return new Entry(handle, baseSequence, dx, dy, dz, state.rotation(), velocity, bounds, state.sleeping(),
                    bodies, joints, animation, wheels, vehicle, variables, parameters, links, nodes, sensors, carried,
                    readings, azimuths);
        }

        /**
         * @param base état de la base nommée par l'entrée ; ignoré pour une entrée complète
         * @return l'état que l'entrée décrit
         */
        public AssemblyState resolve(AssemblyState base) {
            if (full()) {
                return new AssemblyState(x, y, z, rotation,
                        velocity == null ? AssemblyState.Velocity.ZERO : velocity, bounds, sleeping,
                        bodies == null ? List.of() : bodies, joints == null ? AssemblyState.JointBits.NONE : joints,
                        animation == null ? AnimationLayers.NONE : animation,
                        wheels == null ? AssemblyState.Wheels.NONE : wheels,
                        vehicle == null ? AssemblyState.Vehicle.NONE : vehicle,
                        variables == null ? AssemblyState.VariableValues.NONE : variables,
                        parameters == null ? AssemblyState.Modifiers.NONE : parameters,
                        links == null ? AssemblyState.Links.NONE : links,
                        nodes == null ? NodeStates.NONE : nodes,
                        sensors == null ? AssemblyState.SensorCounts.NONE : sensors,
                        carried == null ? AssemblyState.Carried.NONE : carried,
                        readings == null ? AssemblyState.Readings.NONE : readings,
                        azimuths == null ? AssemblyState.Azimuths.NONE : azimuths);
            }
            return new AssemblyState(base.x() + x, base.y() + y, base.z() + z, rotation,
                    velocity == null ? base.velocity() : velocity, bounds == null ? base.bounds() : bounds, sleeping,
                    bodies == null ? base.bodies() : bodies, joints == null ? base.joints() : joints,
                    animation == null ? base.animation() : animation, wheels == null ? base.wheels() : wheels,
                    vehicle == null ? base.vehicle() : vehicle, variables == null ? base.variables() : variables,
                    parameters == null ? base.parameters() : parameters,
                    links == null ? base.links() : links, nodes == null ? base.nodes() : nodes,
                    sensors == null ? base.sensors() : sensors, carried == null ? base.carried() : carried,
                    readings == null ? base.readings() : readings, azimuths == null ? base.azimuths() : azimuths);
        }

        private static boolean fitsInt(long value) {
            return value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE;
        }
    }

    /**
     * @param entry entrée
     * @return sa taille sur le fil, en octets : celle qu'{@link #encode} lui donne
     */
    static int encodedSize(Entry entry) {
        return varintSize(entry.handle()) + varintSize(flags(entry))
                + (entry.full() ? 3 * Long.BYTES : varintSize(entry.base()) + 3 * Integer.BYTES)
                + SmallestThree.BYTES
                + (entry.velocity() != null ? 6 * Short.BYTES : 0)
                // ADR-211 D7 : une vitesse large porte ses trois composantes entières après ses pas.
                + (entry.velocity() != null && writesWide(entry.velocity()) ? 3 * Float.BYTES : 0)
                + (entry.bounds() != null ? 6 * Short.BYTES : 0)
                + (entry.bodies() != null ? bodiesSize(entry.bodies()) : 0)
                + (entry.joints() != null
                        ? varintSize(entry.joints().count())
                                + AssemblyState.JointBits.packedLength(entry.joints().count())
                        : 0)
                + (entry.animation() != null ? entry.animation().encodedSize() : 0)
                + (entry.wheels() != null
                        ? varintSize(wheelsHeader(entry.wheels()))
                                + AssemblyState.Wheels.packedLength(entry.wheels().count(), entry.wheels().retracted())
                        : 0)
                + (entry.vehicle() != null ? entry.vehicle().packed().length : 0)
                + (entry.variables() != null ? variablesSize(entry.variables()) : 0)
                + (entry.parameters() != null ? parametersSize(entry.parameters()) : 0)
                + (entry.links() != null ? linksSize(entry.links()) : 0)
                + (entry.nodes() != null ? entry.nodes().encodedSize() : 0)
                + (entry.sensors() != null ? sensorsSize(entry.sensors()) : 0)
                + (entry.carried() != null ? carriedSize(entry.carried()) : 0)
                + (entry.readings() != null ? 1 + entry.readings().count() * (Short.BYTES + Float.BYTES) : 0)
                + (entry.azimuths() != null ? 1 + 2 * entry.azimuths().seats().size() : 0);
    }

    /** Les drapeaux d'une entrée : ce qu'elle porte. */
    private static int flags(Entry entry) {
        return (entry.full() ? FLAG_FULL : 0)
                | (entry.velocity() != null ? FLAG_VELOCITY : 0)
                | (entry.bounds() != null ? FLAG_BOUNDS : 0)
                | (entry.sleeping() ? FLAG_SLEEPING : 0)
                | (entry.bodies() != null ? FLAG_BODIES : 0)
                | (entry.joints() != null ? FLAG_JOINTS : 0)
                | (entry.animation() != null ? FLAG_ANIMATION : 0)
                | (entry.wheels() != null ? FLAG_WHEELS : 0)
                | (entry.vehicle() != null ? FLAG_VEHICLE : 0)
                | (entry.variables() != null ? FLAG_VARIABLES : 0)
                | (entry.parameters() != null ? FLAG_PARAMETERS : 0)
                | (entry.links() != null ? FLAG_LINKS : 0)
                | (entry.nodes() != null ? FLAG_NODES : 0)
                | (entry.sensors() != null ? FLAG_SENSORS : 0)
                | (entry.carried() != null ? FLAG_CARRIED : 0)
                | (entry.readings() != null ? FLAG_READINGS : 0)
                | (entry.azimuths() != null ? FLAG_AZIMUTHS : 0);
    }

    private static int linksSize(AssemblyState.Links links) {
        int size = varintSize(links.links().size());
        for (AssemblyState.Link link : links.links()) {
            size += 2 + varintSize(link.other() + 1) + 1 + (link.anchored() ? 3 * Double.BYTES : 0)
                    + varintSize(link.length()) + varintSize(link.distance()) + varintSize(link.tension())
                    + varintSize(link.setting().id()) + 7 * Float.BYTES;
        }
        return size;
    }

    private static int parametersSize(AssemblyState.Modifiers parameters) {
        int size = varintSize(parameters.tick()) + varintSize(parameters.posed().size());
        for (AssemblyState.Posed posed : parameters.posed()) {
            size += textSize(posed.modifier().cause()) + textSize(posed.modifier().parameter()) + 2 + Double.BYTES;
        }
        size += varintSize(parameters.controllers().size());
        for (String controller : parameters.controllers()) {
            size += textSize(controller);
        }
        return size;
    }

    private static int textSize(String text) {
        int bytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        return varintSize(bytes) + bytes;
    }

    private static int variablesSize(AssemblyState.VariableValues variables) {
        int size = varintSize(variables.count()) + 2 * ((variables.count() + 7) / 8);
        float[][] seats = variables.seats();
        for (int index = 0; index < variables.count(); index++) {
            if (variables.perSeat(index)) {
                size += varintSize(seats[index].length) + Float.BYTES * seats[index].length;
            } else if (variables.has(index)) {
                size += Float.BYTES;
            }
        }
        return size;
    }

    private static int bodiesSize(List<AssemblyState.Body> bodies) {
        int size = varintSize(bodies.size());
        for (AssemblyState.Body body : bodies) {
            size += varintSize(body.node()) + 3 * Integer.BYTES + SmallestThree.BYTES;
        }
        return size;
    }

    /**
     * @param sequence séquence du snapshot
     * @param serverTick tick du serveur
     * @param count nombre d'entrées
     * @return la taille de l'en-tête sur le fil, en octets, avec le pied d'un message sans échelle des distances
     */
    static int headerSize(int sequence, long serverTick, int count) {
        return 1 + varintSize(sequence) + varintSize(serverTick) + 1 + varintSize(count) + FOOTER_BYTES;
    }

    /** La fin d'un message sans échelle des distances : le compte des échelles, un octet (ADR-207 D5). */
    static final int FOOTER_BYTES = 1;

    /**
     * @param handle identifiant réseau d'une assembly
     * @return ce que coûte, sur le fil, l'échelle effective des distances de cette assembly, en octets
     */
    static int distanceScaleSize(int handle) {
        return varintSize(handle) + Short.BYTES;
    }

    private static int varintSize(long value) {
        int size = 1;
        for (long rest = value >>> 7; rest != 0; rest >>>= 7) {
            size++;
        }
        return size;
    }

    /** {@return le message, genre compris} */
    public byte[] encode() {
        WireWriter writer = new WireWriter(32 + 48 * entries.size())
                .u8(MessageKinds.SNAPSHOT)
                .varUInt(sequence)
                .varULong(serverTick)
                .u8(descriptor)
                .varUInt(entries.size());
        for (Entry entry : entries) {
            writer.varUInt(entry.handle()).varUInt(flags(entry));
            if (entry.full()) {
                writer.i64(entry.x()).i64(entry.y()).i64(entry.z());
            } else {
                writer.varUInt(entry.base()).i32((int) entry.x()).i32((int) entry.y()).i32((int) entry.z());
            }
            writer.u48(entry.rotation());
            if (entry.velocity() != null) {
                AssemblyState.Velocity v = entry.velocity();
                // ADR-211 D7 : au-delà de la pleine échelle des pas, le pas x porte la marque WIDE_MARK, que le bornage ne
                // produit jamais, et les trois composantes entières suivent les pas.
                boolean wide = writesWide(v);
                writer.i16(wide ? WIDE_MARK : v.lx()).i16(v.ly()).i16(v.lz()).i16(v.ax()).i16(v.ay()).i16(v.az());
                if (wide) {
                    writer.f32(v.wx()).f32(v.wy()).f32(v.wz());
                }
            }
            if (entry.bounds() != null) {
                AssemblyState.Bounds b = entry.bounds();
                writer.i16(b.minX()).i16(b.minY()).i16(b.minZ()).i16(b.maxX()).i16(b.maxY()).i16(b.maxZ());
            }
            if (entry.bodies() != null) {
                writer.varUInt(entry.bodies().size());
                for (AssemblyState.Body body : entry.bodies()) {
                    writer.varUInt(body.node()).i32(body.x()).i32(body.y()).i32(body.z()).u48(body.rotation());
                }
            }
            if (entry.joints() != null) {
                writer.varUInt(entry.joints().count()).raw(entry.joints().packed());
            }
            if (entry.animation() != null) {
                entry.animation().write(writer);
            }
            if (entry.wheels() != null) {
                writer.varUInt(wheelsHeader(entry.wheels())).raw(entry.wheels().packed());
            }
            if (entry.vehicle() != null) {
                writer.raw(entry.vehicle().packed());
            }
            if (entry.variables() != null) {
                writeVariables(writer, entry.variables());
            }
            if (entry.parameters() != null) {
                writeParameters(writer, entry.parameters());
            }
            if (entry.links() != null) {
                writeLinks(writer, entry.links());
            }
            if (entry.nodes() != null) {
                entry.nodes().write(writer);
            }
            if (entry.sensors() != null) {
                // ADR-174 D5 : le nombre de capteurs, puis le compte de chacun.
                writer.varUInt(entry.sensors().counts().size());
                for (int count : entry.sensors().counts()) {
                    writer.varUInt(count);
                }
            }
            if (entry.carried() != null) {
                writeCarried(writer, entry.carried());
            }
            if (entry.readings() != null) {
                // ADR-204 D6 : le nombre de lectures, puis le rang et la valeur de chacune.
                int[] ranks = entry.readings().ranks();
                float[] values = entry.readings().values();
                writer.u8(ranks.length);
                for (int at = 0; at < ranks.length; at++) {
                    writer.u16(ranks[at]).f32(values[at]);
                }
            }
            if (entry.azimuths() != null) {
                writer.u8(entry.azimuths().seats().size());
                for (AssemblyState.SeatAzimuth one : entry.azimuths().seats()) {
                    writer.u8(one.seat()).u8(one.steps());
                }
            }
        }
        // ADR-207 D5 : l'échelle effective des distances des assemblies où elle n'est pas de 1, triées par identifiant.
        java.util.TreeMap<Integer, Integer> scaled = new java.util.TreeMap<>();
        for (Entry entry : entries) {
            Float scale = distanceScales.get(entry.handle());
            int code = scale == null ? 0 : Quantization.distanceScaleCode(scale);
            if (code > 0) {
                scaled.put(entry.handle(), code);
            }
        }
        writer.varUInt(scaled.size());
        scaled.forEach((handle, code) -> writer.varUInt(handle).u16(code));
        return writer.toByteArray();
    }

    /**
     * @param message message reçu, genre compris
     * @return le snapshot lu
     * @throws MalformedPacketException si le message est mal formé : séquence nulle, descripteur
     *     inconnu, trop d'entrées, drapeau inconnu, base hors de l'historique, entité en double, octets
     *     en trop ou en moins
     */
    public static SnapshotMessage decode(byte[] message) throws MalformedPacketException {
        WireReader reader = new WireReader(message);
        MessageKinds.expect(reader, MessageKinds.SNAPSHOT);
        int sequence = reader.varUInt();
        if (sequence < 1) {
            throw new MalformedPacketException("séquence de snapshot " + sequence);
        }
        long serverTick = reader.varULong();
        int descriptor = reader.u8();
        if (descriptor != DESCRIPTOR_VERSION) {
            throw new MalformedPacketException("descripteur d'états " + descriptor + ", " + DESCRIPTOR_VERSION
                    + " attendu");
        }
        int count = reader.varUInt();
        if (count > MAX_ENTRIES) {
            throw new MalformedPacketException("snapshot de " + count + " entrées, au-delà de " + MAX_ENTRIES);
        }
        List<Entry> entries = new ArrayList<>(Math.min(count, reader.remaining()));
        Set<Integer> handles = new HashSet<>();
        for (int index = 0; index < count; index++) {
            int handle = reader.varUInt();
            if (!handles.add(handle)) {
                throw new MalformedPacketException("entité " + handle + " en double dans le snapshot");
            }
            int flags = reader.varUInt();
            if ((flags & ~KNOWN_FLAGS) != 0) {
                throw new MalformedPacketException("drapeaux d'entrée inconnus : " + flags);
            }
            int base = 0;
            long x;
            long y;
            long z;
            if ((flags & FLAG_FULL) != 0) {
                x = reader.i64();
                y = reader.i64();
                z = reader.i64();
            } else {
                base = reader.varUInt();
                if (base < 1 || base >= sequence) {
                    throw new MalformedPacketException("base " + base + " d'un delta du snapshot " + sequence);
                }
                x = reader.i32();
                y = reader.i32();
                z = reader.i32();
            }
            long rotation = reader.u48();
            AssemblyState.Velocity velocity = (flags & FLAG_VELOCITY) == 0 ? null : readVelocity(reader, handle);
            AssemblyState.Bounds bounds = (flags & FLAG_BOUNDS) == 0 ? null : new AssemblyState.Bounds(
                    reader.i16(), reader.i16(), reader.i16(), reader.i16(), reader.i16(), reader.i16());
            List<AssemblyState.Body> bodies = (flags & FLAG_BODIES) == 0 ? null : readBodies(reader, handle);
            AssemblyState.JointBits joints = (flags & FLAG_JOINTS) == 0 ? null : readJoints(reader, handle);
            AnimationLayers animation = (flags & FLAG_ANIMATION) == 0 ? null : AnimationLayers.read(reader, handle);
            AssemblyState.Wheels wheels = (flags & FLAG_WHEELS) == 0 ? null : readWheels(reader, handle);
            AssemblyState.Vehicle vehicle = (flags & FLAG_VEHICLE) == 0 ? null : readVehicle(reader, handle);
            AssemblyState.VariableValues variables =
                    (flags & FLAG_VARIABLES) == 0 ? null : readVariables(reader, handle);
            AssemblyState.Modifiers parameters = (flags & FLAG_PARAMETERS) == 0 ? null : readParameters(reader, handle);
            AssemblyState.Links links = (flags & FLAG_LINKS) == 0 ? null : readLinks(reader, handle);
            NodeStates nodes = (flags & FLAG_NODES) == 0 ? null : NodeStates.read(reader, handle);
            AssemblyState.SensorCounts sensors = (flags & FLAG_SENSORS) == 0 ? null : readSensors(reader, handle);
            AssemblyState.Carried carried = (flags & FLAG_CARRIED) == 0 ? null : readCarried(reader, handle);
            AssemblyState.Readings readings = (flags & FLAG_READINGS) == 0 ? null : readReadings(reader, handle);
            AssemblyState.Azimuths azimuths = (flags & FLAG_AZIMUTHS) == 0 ? null : readAzimuths(reader, handle);
            entries.add(new Entry(handle, base, x, y, z, rotation, velocity, bounds, (flags & FLAG_SLEEPING) != 0,
                    bodies, joints, animation, wheels, vehicle, variables, parameters, links, nodes, sensors, carried,
                    readings, azimuths));
        }
        // ADR-207 D5 : l'échelle effective des distances, en fin de message : des assemblies de ce snapshot, chacune une
        // fois, et d'un code qui n'est pas celui de l'échelle 1.
        int scaled = reader.varUInt();
        if (scaled > count) {
            throw new MalformedPacketException(scaled + " échelles des distances pour " + count + " entrées");
        }
        java.util.Map<Integer, Float> distanceScales = new java.util.LinkedHashMap<>();
        for (int index = 0; index < scaled; index++) {
            int handle = reader.varUInt();
            int code = reader.u16();
            if (!handles.contains(handle)) {
                throw new MalformedPacketException("échelle des distances de l'entité " + handle
                        + ", absente du snapshot");
            }
            if (code == 0) {
                throw new MalformedPacketException("échelle des distances de l'entité " + handle
                        + " au code 0 : l'échelle 1 ne s'envoie pas");
            }
            if (distanceScales.put(handle, Quantization.distanceScale(code)) != null) {
                throw new MalformedPacketException("échelle des distances de l'entité " + handle + " en double");
            }
        }
        reader.expectEnd();
        return new SnapshotMessage(sequence, serverTick, descriptor, entries, distanceScales);
    }

    /**
     * Le pas x d'une vitesse linéaire large (ADR-211 D7) : {@code Short.MIN_VALUE}, que {@link Quantization#linear(float)}
     * ne rend jamais (il borne à ±32 767).
     */
    static final short WIDE_MARK = Short.MIN_VALUE;

    /**
     * {@return vrai si une vitesse s'écrit large (ADR-211 D7)} Une vitesse large non finie ne s'écrit pas large : le
     * lecteur la refuserait, et le snapshot entier avec ; ses pas, bornés, partent seuls.
     */
    static boolean writesWide(AssemblyState.Velocity v) {
        return v.wide() && Float.isFinite(v.wx()) && Float.isFinite(v.wy()) && Float.isFinite(v.wz());
    }

    /**
     * Les vitesses d'une entrée ; marquées larges, leurs trois composantes linéaires entières, finies et hors de la pleine
     * échelle des pas (ADR-211 D7).
     */
    private static AssemblyState.Velocity readVelocity(WireReader reader, int handle) throws MalformedPacketException {
        short lx = reader.i16();
        short ly = reader.i16();
        short lz = reader.i16();
        AssemblyState.Velocity velocity = new AssemblyState.Velocity(lx == WIDE_MARK ? (short) 0 : lx, ly, lz, reader.i16(),
                reader.i16(), reader.i16());
        if (lx != WIDE_MARK) {
            return velocity;
        }
        float[] linear = {reader.f32(), reader.f32(), reader.f32()};
        if (!Float.isFinite(linear[0]) || !Float.isFinite(linear[1]) || !Float.isFinite(linear[2])
                || !Quantization.beyondLinearScale(linear)) {
            throw new MalformedPacketException("vitesse large de l'entité " + handle
                    + " non finie ou dans la pleine échelle des pas");
        }
        // Les pas d'une vitesse large sont ceux que le serveur a bornés : les mêmes, au bit près, que les siens.
        return new AssemblyState.Velocity(Quantization.linear(linear[0]), Quantization.linear(linear[1]),
                Quantization.linear(linear[2]), velocity.ax(), velocity.ay(), velocity.az(), linear[0], linear[1],
                linear[2]);
    }

    /** Les corps d'une entrée : au plus {@link AssemblyState#MAX_BODIES}, chacun à un node distinct. */
    private static List<AssemblyState.Body> readBodies(WireReader reader, int handle) throws MalformedPacketException {
        int count = reader.varUInt();
        if (count > AssemblyState.MAX_BODIES) {
            throw new MalformedPacketException("entité " + handle + " : " + count + " corps secondaires, au-delà de "
                    + AssemblyState.MAX_BODIES);
        }
        List<AssemblyState.Body> bodies = new ArrayList<>(count);
        Set<Integer> nodes = new HashSet<>();
        for (int index = 0; index < count; index++) {
            int node = reader.varUInt();
            if (!nodes.add(node)) {
                throw new MalformedPacketException("entité " + handle + " : node " + node + " de deux corps");
            }
            bodies.add(new AssemblyState.Body(node, reader.i32(), reader.i32(), reader.i32(), reader.u48()));
        }
        return bodies;
    }

    /** Le bit de l'en-tête des roues qui dit que la position de leur escamotage suit (CAP-100). */
    private static final int WHEELS_RETRACTED = 64;

    /** {@return l'en-tête des roues d'une entrée : leur nombre, et si leur escamotage suit} */
    private static int wheelsHeader(AssemblyState.Wheels wheels) {
        return wheels.count() | (wheels.retracted() ? WHEELS_RETRACTED : 0);
    }

    /** Les roues d'une entrée : au plus {@link AssemblyState.Wheels#MAX_WHEELS}, bornes vérifiées (R-1650). */
    private static AssemblyState.Wheels readWheels(WireReader reader, int handle) throws MalformedPacketException {
        int header = reader.varUInt();
        int count = header & ~WHEELS_RETRACTED;
        if (count > AssemblyState.Wheels.MAX_WHEELS || count < 0) {
            throw new MalformedPacketException("entité " + handle + " : " + count + " roues, au-delà de "
                    + AssemblyState.Wheels.MAX_WHEELS);
        }
        byte[] packed = new byte[AssemblyState.Wheels.packedLength(count, header != count)];
        for (int index = 0; index < packed.length; index++) {
            packed[index] = (byte) reader.u8();
        }
        try {
            return new AssemblyState.Wheels(count, packed);
        } catch (IllegalArgumentException bounds) {
            throw new MalformedPacketException("entité " + handle + " : " + bounds.getMessage());
        }
    }

    private static int sensorsSize(AssemblyState.SensorCounts sensors) {
        int size = varintSize(sensors.counts().size());
        for (int count : sensors.counts()) {
            size += varintSize(count);
        }
        return size;
    }

    /** Les comptes des capteurs d'une entrée : au plus 16, aucun négatif (R-1650). */
    private static AssemblyState.SensorCounts readSensors(WireReader reader, int handle)
            throws MalformedPacketException {
        int count = reader.varUInt();
        if (count < 0 || count > AssemblyState.SensorCounts.MAX_SENSORS) {
            throw new MalformedPacketException("entité " + handle + " : " + count + " capteurs, au-delà de "
                    + AssemblyState.SensorCounts.MAX_SENSORS);
        }
        Integer[] counts = new Integer[count];
        for (int sensor = 0; sensor < count; sensor++) {
            counts[sensor] = reader.varUInt();
        }
        try {
            return new AssemblyState.SensorCounts(List.of(counts));
        } catch (IllegalArgumentException refused) {
            throw new MalformedPacketException("entité " + handle + " : " + refused.getMessage());
        }
    }

    /** Les lectures d'une entrée : rangs strictement croissants, valeurs finies (R-1650). */
    private static AssemblyState.Readings readReadings(WireReader reader, int handle) throws MalformedPacketException {
        int count = reader.u8();
        int[] ranks = new int[count];
        float[] values = new float[count];
        for (int at = 0; at < count; at++) {
            ranks[at] = reader.u16();
            values[at] = reader.f32();
            if (!Float.isFinite(values[at])) {
                throw new MalformedPacketException("entité " + handle + " : lecture " + ranks[at] + " non finie");
            }
        }
        try {
            return new AssemblyState.Readings(ranks, values);
        } catch (IllegalArgumentException refused) {
            throw new MalformedPacketException("entité " + handle + " : " + refused.getMessage());
        }
    }

    /** Les azimuts d'une entrée : un par siège, rangs strictement croissants (R-1650). */
    private static AssemblyState.Azimuths readAzimuths(WireReader reader, int handle) throws MalformedPacketException {
        int count = reader.u8();
        List<AssemblyState.SeatAzimuth> seats = new ArrayList<>(count);
        for (int at = 0; at < count; at++) {
            seats.add(new AssemblyState.SeatAzimuth(reader.u8(), reader.u8()));
        }
        try {
            return new AssemblyState.Azimuths(seats);
        } catch (IllegalArgumentException refused) {
            throw new MalformedPacketException("entité " + handle + " : " + refused.getMessage());
        }
    }

    private static int carriedSize(AssemblyState.Carried carried) {
        int size = varintSize(carried.entities().size());
        for (AssemblyState.CarriedEntity one : carried.entities()) {
            size += varintSize(one.entity()) + 1 + varintSize(WireWriter.zigzag(one.x()))
                    + varintSize(WireWriter.zigzag(one.y())) + varintSize(WireWriter.zigzag(one.z()));
        }
        return size;
    }

    private static void writeCarried(WireWriter writer, AssemblyState.Carried carried) {
        writer.varUInt(carried.entities().size());
        for (AssemblyState.CarriedEntity one : carried.entities()) {
            writer.varUInt(one.entity()).u8(one.body()).varInt(one.x()).varInt(one.y()).varInt(one.z());
        }
    }

    /** Les entités portées d'une entrée : au plus {@link AssemblyState.Carried#MAX}, chacune une fois (R-1650). */
    private static AssemblyState.Carried readCarried(WireReader reader, int handle) throws MalformedPacketException {
        int count = reader.varUInt();
        if (count > AssemblyState.Carried.MAX) {
            throw new MalformedPacketException("entité " + handle + " : " + count + " entités portées, au-delà de "
                    + AssemblyState.Carried.MAX);
        }
        List<AssemblyState.CarriedEntity> entities = new ArrayList<>(Math.min(count, reader.remaining()));
        try {
            for (int index = 0; index < count; index++) {
                entities.add(new AssemblyState.CarriedEntity(reader.varUInt(), reader.u8(), reader.varInt(),
                        reader.varInt(), reader.varInt()));
            }
            return AssemblyState.Carried.of(entities);
        } catch (IllegalArgumentException refused) {
            throw new MalformedPacketException("entité " + handle + " : " + refused.getMessage());
        }
    }

    private static void writeVariables(WireWriter writer, AssemblyState.VariableValues variables) {
        int count = variables.count();
        writer.varUInt(count);
        for (int octet = 0; octet < (count + 7) / 8; octet++) {
            writer.u8((int) (variables.mask() >>> (8 * octet) & 0xFF));
        }
        // ADR-174 D2 : le masque des variables par siège, puis chaque présente — la valeur d'une variable de
        // l'assembly, le nombre de sièges et la valeur de chacun pour une variable par siège.
        long perSeat = 0L;
        for (int index = 0; index < count; index++) {
            if (variables.perSeat(index)) {
                perSeat |= 1L << index;
            }
        }
        for (int octet = 0; octet < (count + 7) / 8; octet++) {
            writer.u8((int) (perSeat >>> (8 * octet) & 0xFF));
        }
        float[][] seats = variables.seats();
        for (int index = 0; index < count; index++) {
            if (variables.perSeat(index)) {
                writer.varUInt(seats[index].length);
                for (float value : seats[index]) {
                    writer.f32(value);
                }
            } else if (variables.has(index)) {
                writer.f32(variables.value(index));
            }
        }
    }

    /** Les variables d'une entrée : au plus 64, masque sans bit au-delà, valeurs finies (R-1650). */
    private static AssemblyState.VariableValues readVariables(WireReader reader, int handle)
            throws MalformedPacketException {
        int count = reader.varUInt();
        if (count > AssemblyState.VariableValues.MAX_VARIABLES) {
            throw new MalformedPacketException("entité " + handle + " : " + count + " variables, au-delà de "
                    + AssemblyState.VariableValues.MAX_VARIABLES);
        }
        long mask = 0L;
        for (int octet = 0; octet < (count + 7) / 8; octet++) {
            mask |= (long) reader.u8() << (8 * octet);
        }
        long perSeat = 0L;
        for (int octet = 0; octet < (count + 7) / 8; octet++) {
            perSeat |= (long) reader.u8() << (8 * octet);
        }
        float[] values = new float[count];
        float[][] seats = new float[count][];
        for (int index = 0; index < count; index++) {
            if ((perSeat >>> index & 1L) != 0) {
                int seatCount = reader.varUInt();
                if (seatCount < 0 || seatCount > AssemblyState.VariableValues.MAX_SEATS) {
                    throw new MalformedPacketException("entité " + handle + ", variable " + index + " : " + seatCount
                            + " sièges, au-delà de " + AssemblyState.VariableValues.MAX_SEATS);
                }
                seats[index] = new float[seatCount];
                for (int seat = 0; seat < seatCount; seat++) {
                    seats[index][seat] = reader.f32();
                }
            } else if ((mask >>> index & 1L) != 0) {
                values[index] = reader.f32();
            }
        }
        try {
            return new AssemblyState.VariableValues(count, mask, values, seats);
        } catch (IllegalArgumentException refused) {
            throw new MalformedPacketException("entité " + handle + " : " + refused.getMessage());
        }
    }

    private static void writeParameters(WireWriter writer, AssemblyState.Modifiers parameters) {
        writer.varULong(parameters.tick()).varUInt(parameters.posed().size());
        for (AssemblyState.Posed posed : parameters.posed()) {
            Modifier modifier = posed.modifier();
            writer.utf8(modifier.cause()).utf8(modifier.parameter()).u8(modifier.operation().ordinal())
                    .u8(posed.origin()).f64(modifier.amount());
        }
        // ADR-167 D9 : les contrôleurs que l'API a attachés, dans l'ordre de l'attache.
        writer.varUInt(parameters.controllers().size());
        for (String controller : parameters.controllers()) {
            writer.utf8(controller);
        }
    }

    /**
     * Les modificateurs d'une entrée (ADR-167 D8) : au plus 64, textes bornés, opération et origine connues, cause bien
     * formée, quantité finie, aucune cause posée deux fois sur un paramètre ; puis les contrôleurs attachés, au plus 8,
     * bien formés, chacun une fois (R-1650).
     */
    /**
     * Les attaches (ADR-171 D7) : leur nombre, puis pour chacune le rang de son socket et de son type, l'autre assembly
     * (son identifiant plus un, 0 pour un ancrage), le rang de son socket (255 sans), le point d'ancrage s'il y en a un,
     * puis longueur, écart et tension, entiers ; enfin ses réglages (descripteur 8, ADR-171 Q8) : son identifiant, puis
     * seuil de force, seuil de couple, cône, longueur, bornes et vitesse du treuil, en {@code f32}.
     */
    private static void writeLinks(WireWriter writer, AssemblyState.Links links) {
        writer.varUInt(links.links().size());
        for (AssemblyState.Link link : links.links()) {
            writer.u8(link.socket()).u8(link.kind()).varUInt(link.other() + 1)
                    .u8(link.otherSocket() < 0 ? 255 : link.otherSocket());
            if (link.anchored()) {
                writer.f64(link.anchorX()).f64(link.anchorY()).f64(link.anchorZ());
            }
            writer.varUInt(link.length()).varUInt(link.distance()).varUInt(link.tension());
            AssemblyState.Setting setting = link.setting();
            writer.varUInt(setting.id()).f32(setting.maxForce()).f32(setting.maxTorque()).f32(setting.cone())
                    .f32(setting.length()).f32(setting.minLength()).f32(setting.maxLength()).f32(setting.speed());
        }
    }

    /** Les attaches d'une entrée : au plus {@link AssemblyState.Links#MAX}, un type connu, un ancrage fini (R-1650). */
    private static AssemblyState.Links readLinks(WireReader reader, int handle) throws MalformedPacketException {
        int count = reader.varUInt();
        if (count > AssemblyState.Links.MAX) {
            throw new MalformedPacketException("entité " + handle + " : " + count + " attaches, au-delà de "
                    + AssemblyState.Links.MAX);
        }
        List<AssemblyState.Link> links = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int socket = reader.u8();
            int kind = reader.u8();
            if (kind > 4) {
                throw new MalformedPacketException("entité " + handle + " : type d'attache " + kind + " inconnu");
            }
            int other = reader.varUInt() - 1;
            int otherSocket = reader.u8();
            double ax = 0;
            double ay = 0;
            double az = 0;
            if (other < 0) {
                ax = reader.f64();
                ay = reader.f64();
                az = reader.f64();
                if (!Double.isFinite(ax) || !Double.isFinite(ay) || !Double.isFinite(az)) {
                    throw new MalformedPacketException("entité " + handle + " : ancrage non fini");
                }
            }
            int length = reader.varUInt();
            int distance = reader.varUInt();
            int tension = reader.varUInt();
            AssemblyState.Setting setting = new AssemblyState.Setting(reader.varUInt(), reader.f32(), reader.f32(),
                    reader.f32(), reader.f32(), reader.f32(), reader.f32(), reader.f32());
            float[] values = {setting.maxForce(), setting.maxTorque(), setting.cone(), setting.length(),
                    setting.minLength(), setting.maxLength(), setting.speed()};
            for (float value : values) {
                if (Float.isNaN(value) || value < 0f) {
                    throw new MalformedPacketException("entité " + handle + " : réglage d'attache " + value
                            + ", négatif ou non défini");
                }
            }
            links.add(new AssemblyState.Link(socket, kind, other, otherSocket == 255 ? -1 : otherSocket, ax, ay, az,
                    length, distance, tension, setting));
        }
        return new AssemblyState.Links(links);
    }

    private static AssemblyState.Modifiers readParameters(WireReader reader, int handle)
            throws MalformedPacketException {
        long tick = reader.varULong();
        int count = reader.varUInt();
        if (count > AssemblyState.Modifiers.MAX_MODIFIERS) {
            throw new MalformedPacketException("entité " + handle + " : " + count + " modificateurs, au-delà de "
                    + AssemblyState.Modifiers.MAX_MODIFIERS);
        }
        Modifier.Operation[] operations = Modifier.Operation.values();
        List<AssemblyState.Posed> posed = new ArrayList<>(count);
        try {
            for (int index = 0; index < count; index++) {
                String cause = reader.utf8(MAX_MODIFIER_TEXT_BYTES);
                String parameter = reader.utf8(MAX_MODIFIER_TEXT_BYTES);
                int operation = reader.u8();
                int origin = reader.u8();
                double amount = reader.f64();
                if (operation >= operations.length) {
                    throw new MalformedPacketException("entité " + handle + " : opération " + operation
                            + " d'un modificateur");
                }
                posed.add(new AssemblyState.Posed(
                        new Modifier(cause, parameter, operations[operation], amount), origin));
            }
            int controllers = reader.varUInt();
            if (controllers > AssemblyState.Modifiers.MAX_CONTROLLERS) {
                throw new MalformedPacketException("entité " + handle + " : " + controllers + " contrôleurs, au-delà de "
                        + AssemblyState.Modifiers.MAX_CONTROLLERS);
            }
            List<String> attached = new ArrayList<>(controllers);
            for (int index = 0; index < controllers; index++) {
                attached.add(reader.utf8(MAX_MODIFIER_TEXT_BYTES));
            }
            return new AssemblyState.Modifiers(tick, posed, attached);
        } catch (IllegalArgumentException refused) {
            throw new MalformedPacketException("entité " + handle + " : " + refused.getMessage());
        }
    }

    /** L'état du véhicule d'une entrée, bornes et drapeaux vérifiés (R-1650). */
    private static AssemblyState.Vehicle readVehicle(WireReader reader, int handle) throws MalformedPacketException {
        byte[] fixed = new byte[AssemblyState.Vehicle.BYTES];
        for (int index = 0; index < fixed.length; index++) {
            fixed[index] = (byte) reader.u8();
        }
        // ADR-204 D6, A412 : le niveau de chaque propulseur, leur nombre borné avant toute lecture, et le régime de l'arbre.
        int tail = AssemblyState.Vehicle.tailBytes(fixed[AssemblyState.Vehicle.BASE_BYTES]);
        if (tail < 0) {
            throw new MalformedPacketException("entité " + handle + " : trop de propulseurs");
        }
        byte[] packed = java.util.Arrays.copyOf(fixed, fixed.length + tail);
        for (int index = fixed.length; index < packed.length; index++) {
            packed[index] = (byte) reader.u8();
        }
        try {
            return new AssemblyState.Vehicle(packed);
        } catch (IllegalArgumentException bounds) {
            throw new MalformedPacketException("entité " + handle + " : " + bounds.getMessage());
        }
    }

    /** Les bits des joints d'une entrée : au plus 16 Kio, chaque octet lu dans ce que le message couvre. */
    private static AssemblyState.JointBits readJoints(WireReader reader, int handle) throws MalformedPacketException {
        int count = reader.varUInt();
        if (count > AssemblyState.JointBits.MAX_JOINTS) {
            throw new MalformedPacketException("entité " + handle + " : " + count + " joints, au-delà de "
                    + AssemblyState.JointBits.MAX_JOINTS);
        }
        byte[] packed = new byte[AssemblyState.JointBits.packedLength(count)];
        for (int index = 0; index < packed.length; index++) {
            packed[index] = (byte) reader.u8();
        }
        try {
            return new AssemblyState.JointBits(count, packed);
        } catch (IllegalArgumentException padding) {
            throw new MalformedPacketException("entité " + handle + " : " + padding.getMessage());
        }
    }
}
