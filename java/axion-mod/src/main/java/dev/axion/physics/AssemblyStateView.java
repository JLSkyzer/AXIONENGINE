package dev.axion.physics;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Une lecture seule d'un bloc d'état exporté (ADR-168 D1, format de {@code world::state}) : ses corps, pour mesurer
 * l'écart entre l'état que le client a prédit et celui du serveur (D5) ; son véhicule et ses roues, pour que les
 * contrôleurs du client lisent l'état du début du tick que le serveur a lu (D6). Le reste demeure opaque pour Java.
 *
 * <pre>
 * en-tête   32 o : version u16 | drapeaux u16 (1 : véhicule, 2 : marcheur) | corps u16 | joints u16 | roues u16
 *                  | couplages u16 | propulseurs u16 (ADR-204 D3, version 8) | chenilles u16 (ADR-217 D3) | bogies u16
 *                  (ADR-218 D9 ; 8 o chacun en fin de bloc) | pattes u16 (ADR-219 D8) | surfaces à incidence u16
 *                  (ADR-214 D4, version 12 ; 8 o chacune après les pattes, Java ne les lit pas) | enveloppes u16
 *                  (ADR-214 D7, version 12 prolongée ; 8 o chacune après les surfaces, Java ne les lit pas)
 *                  | surfaces mobiles u16 (ADR-216 D6, version 12 réunie ; 8 o chacune en fin de bloc, après les bogies,
 *                  Java ne les lit pas) | températures u16 (ADR-214 D6) | exclusions u16 (ADR-214 D10) | escamotage u16
 *                  (CAP-100, version 16 : le nombre de roues, ou 0 si toutes sont sorties et y restent)
 * corps     64 o : position monde f64×3 | rotation f32×4 | vitesse f32×3 | vitesse angulaire f32×3
 * joint     24 o : rompu u8 | moteur u8 | 2 o à zéro | position, cible, vitesse, force commandées f32×4 | 4 o à zéro
 *                  (ADR-216 D3 ; 8 o avant : Java lisait encore cette taille, et le véhicule d'une assembly à joints
 *                  se lisait seize octets trop tôt)
 * couplage   8 o : écart de position f32 | 4 o à zéro (ADR-201 D1, version 7)
 * véhicule  96 o : entrée f32×5 | rapport demandé i8 | drapeaux u8 | conducteur u8 | contact natif u8 | moteur rad/s f32
 *                  | rapport engagé i8 | visé i8 | phase du moteur u8 | contact du pas précédent u8 | changement f32
 *                  | maintien f32 | direction f32 | patinage f32 | charge f32 | temps restant au démarreur f32
 *                  | réserves f64×4 (ADR-176 D3, ADR-182) | mouillé f64 (ADR-176 D5) | prolongateur u8 | 3 o
 *                  | vitesse de l'arbre des propulseurs f32 (ADR-204 D3)
 *                  (ADR-176 D1 : ces trois octets et ces quatre octets étaient du remplissage à zéro ; Java ne les lit pas)
 * roue      40 o : rotation f32 | compression f32 | braquage f32 | charge f32 | glissement long f32 | latéral f32
 *                  | couple posé f32 | au sol u8 | 3 o | usure f64 (ADR-176 D4)
 * propulseur 8 o : niveau suivi f32 | commande posée f32 (ADR-204 D3) ; après les roues, Java ne les lit pas
 * chenille   8 o : vitesse du barbotin f32 | 4 o à zéro (ADR-217 D3) ; après les propulseurs
 * marcheur  56 o : allure u8 (255 : aucune) | au repos u8 | tombé u8 | arrêté u8 | phase f32 | sens arrêté f32×3 | 4 o
 *                  | pas de côté f32 | hauteur commandée f32 | allure imposée u8 | 3 o | hauteur du corps f32 | durée couché
 *                  f32 | avance commandée f32 (NaN : celle du conducteur) | virage commandé f32 | 4 o (ADR-219 D8)
 * patte      88 o : étape u8 (bit 0 en appui, bit 1 au sol, bit 2 se pose, bit 3 pied imposé, bit 4 pas imposé en cours,
 *                  bit 5 il rentre, bit 6 posé par ce pas) | pas refusé u8 | 2 o | pied, cible, point levé f32×3 chacun, au
 *                  repère du corps qui porte la patte | frottement f32 | 4 o | pied imposé, départ, arrivée f32×3 chacun |
 *                  avancement du pas imposé f32 ; après les chenilles, avant les surfaces
 * escamotage 8 o : position f32 | commande f32, par roue (CAP-100) ; après les surfaces à incidence, les enveloppes et
 *                  les températures
 * </pre>
 */
public final class AssemblyStateView {

    private static final int HEADER_BYTES = 32;
    private static final int BODY_BYTES = 64;
    private static final int JOINT_BYTES = 24;
    private static final int THRUSTER_BYTES = 8;
    private static final int TRACK_BYTES = 8;
    private static final int WALKER_BYTES = 56;
    private static final int LEG_BYTES = 88;
    private static final int COUPLING_BYTES = 8;
    private static final int VEHICLE_BYTES = 120;
    private static final int WHEEL_BYTES = 40;
    private static final int FLAGS_OFFSET = 2;
    private static final int BODIES_OFFSET = 4;
    private static final int JOINTS_OFFSET = 6;
    private static final int WHEELS_OFFSET = 8;
    private static final int COUPLINGS_OFFSET = 10;
    private static final int THRUSTERS_OFFSET = 12;
    private static final int TRACKS_OFFSET = 14;
    private static final int LEGS_OFFSET = 18;
    private static final int SURFACES_OFFSET = 20;
    private static final int ENVELOPES_OFFSET = 22;
    private static final int THERMALS_OFFSET = 26;
    private static final int RETRACTIONS_OFFSET = 30;
    /** Une surface à incidence, une enveloppe, une température et l'escamotage d'une roue : autant d'octets chacun. */
    private static final int SMALL_BYTES = 8;
    private static final int FLAG_WALKER = 2;
    private static final int FLAG_VEHICLE = 1;

    /** {@code ax_vehicle::engine::RPM_PER_RAD_S} : le natif rapporte le régime ainsi, en {@code f32}. */
    private static final float RPM_PER_RAD_S = 60.0f / 6.2831855f;

    /**
     * Le corps racine d'un bloc : sa vitesse et son orientation.
     *
     * @param linear sa vitesse monde, en m/s
     * @param rotation son orientation {@code (x, y, z, w)}
     */
    public record Root(float[] linear, float[] rotation) {}

    /**
     * L'état d'une roue, tel que le bloc le porte.
     *
     * @param spin vitesse de rotation, en rad/s
     * @param compression compression, de 0 à 1
     * @param steer braquage, en radians
     * @param slipLong glissement longitudinal
     * @param slipLat glissement latéral, en radians
     * @param torque couple posé par les contrôleurs (R-1082), en N·m
     * @param onGround le rayon touchait le sol
     * @param wear l'usure du pneu, dans [0, 1] (ADR-176 D4)
     * @param retraction où en est son escamotage (CAP-100), au pas du rapport de {@code SIM_OUT} : 0 sortie, 1 rangée
     */
    public record Wheel(float spin, float compression, float steer, float slipLong, float slipLat, float torque,
            boolean onGround, double wear, float retraction) {}

    /**
     * Le véhicule d'un bloc.
     *
     * @param rpm régime du moteur, en tr/min, calculé comme le natif le rapporte
     * @param gear rapport engagé
     * @param store0 le contenu de la réserve de rang 0 (ADR-176 D3, ADR-182)
     * @param store1 celui de la réserve de rang 1
     * @param store2 celui de la réserve de rang 2
     * @param store3 celui de la réserve de rang 3
     * @param wet le mouillé de la route sous le véhicule, dans [0, 1] (ADR-176 D5)
     * @param wheels ses roues, dans l'ordre de la definition
     */
    public record Vehicle(float rpm, int gear, double store0, double store1, double store2, double store3, double wet,
            java.util.List<Wheel> wheels) {

        /** {@return le contenu de la réserve au rang {@code slot} ; 0 hors des 4 rangs} */
        public double store(int slot) {
            return switch (slot) {
                case 0 -> store0;
                case 1 -> store1;
                case 2 -> store2;
                case 3 -> store3;
                default -> 0.0;
            };
        }
    }

    /**
     * {@return le corps racine d'un bloc, {@code null} s'il est tronqué ou sans corps}
     *
     * @param state le bloc
     */
    public static Root root(byte[] state) {
        if (bodies(state) <= 0) {
            return null;
        }
        ByteBuffer b = ByteBuffer.wrap(state).order(ByteOrder.LITTLE_ENDIAN);
        int at = HEADER_BYTES;
        float[] rotation = {b.getFloat(at + 24), b.getFloat(at + 28), b.getFloat(at + 32), b.getFloat(at + 36)};
        float[] linear = {b.getFloat(at + 40), b.getFloat(at + 44), b.getFloat(at + 48)};
        return new Root(linear, rotation);
    }

    /**
     * {@return la position monde du corps racine d'un bloc, en blocs, {@code null} s'il est tronqué ou sans corps}
     *
     * @param state le bloc
     */
    public static double[] position(byte[] state) {
        if (bodies(state) <= 0) {
            return null;
        }
        ByteBuffer b = ByteBuffer.wrap(state).order(ByteOrder.LITTLE_ENDIAN);
        return new double[] {b.getDouble(HEADER_BYTES), b.getDouble(HEADER_BYTES + 8), b.getDouble(HEADER_BYTES + 16)};
    }

    /**
     * Un corps d'un bloc.
     *
     * @param pose sa position monde puis son orientation {@code (x, y, z, w)}, sept valeurs
     * @param linear sa vitesse monde, en m/s
     * @param angular sa vitesse de rotation monde, en rad/s
     */
    public record Body(double[] pose, float[] linear, float[] angular) {}

    /**
     * {@return les corps d'un bloc, au rang de la definition ; aucun s'il est tronqué}
     *
     * @param state le bloc
     */
    public static java.util.List<Body> bodyStates(byte[] state) {
        int bodies = bodies(state);
        if (bodies <= 0) {
            return java.util.List.of();
        }
        ByteBuffer b = ByteBuffer.wrap(state).order(ByteOrder.LITTLE_ENDIAN);
        java.util.List<Body> list = new java.util.ArrayList<>(bodies);
        for (int i = 0; i < bodies; i++) {
            int at = HEADER_BYTES + i * BODY_BYTES;
            list.add(new Body(new double[] {b.getDouble(at), b.getDouble(at + 8), b.getDouble(at + 16), b.getFloat(at + 24),
                b.getFloat(at + 28), b.getFloat(at + 32), b.getFloat(at + 36)},
                    new float[] {b.getFloat(at + 40), b.getFloat(at + 44), b.getFloat(at + 48)},
                    new float[] {b.getFloat(at + 52), b.getFloat(at + 56), b.getFloat(at + 60)}));
        }
        return list;
    }

    /**
     * {@return le véhicule d'un bloc, {@code null} si l'assembly n'en est pas un, ou si le bloc est tronqué}
     *
     * @param state le bloc
     */
    public static Vehicle vehicle(byte[] state) {
        int bodies = bodies(state);
        if (bodies < 0) {
            return null;
        }
        ByteBuffer b = ByteBuffer.wrap(state).order(ByteOrder.LITTLE_ENDIAN);
        if ((b.getShort(FLAGS_OFFSET) & FLAG_VEHICLE) == 0) {
            return null;
        }
        int joints = b.getShort(JOINTS_OFFSET) & 0xFFFF;
        int wheels = b.getShort(WHEELS_OFFSET) & 0xFFFF;
        int couplings = b.getShort(COUPLINGS_OFFSET) & 0xFFFF;
        int at = HEADER_BYTES + bodies * BODY_BYTES + joints * JOINT_BYTES + couplings * COUPLING_BYTES;
        if (state.length < at + VEHICLE_BYTES + wheels * WHEEL_BYTES) {
            return null;
        }
        float rpm = b.getFloat(at + 24) * RPM_PER_RAD_S;
        int gear = b.get(at + 28);
        int retractions = b.getShort(RETRACTIONS_OFFSET) & 0xFFFF;
        int retractionsAt = at + VEHICLE_BYTES + wheels * WHEEL_BYTES + afterWheels(b);
        if (state.length < retractionsAt + retractions * SMALL_BYTES) {
            return null;
        }
        java.util.List<Wheel> list = new java.util.ArrayList<>(wheels);
        for (int i = 0; i < wheels; i++) {
            int w = at + VEHICLE_BYTES + i * WHEEL_BYTES;
            list.add(new Wheel(b.getFloat(w), b.getFloat(w + 4), b.getFloat(w + 8), b.getFloat(w + 16),
                    b.getFloat(w + 20), b.getFloat(w + 24), b.get(w + 28) != 0, b.getDouble(w + 32),
                    i < retractions ? WheelReport.retractionSteps(b.getFloat(retractionsAt + i * SMALL_BYTES))
                            / (float) WheelReport.RETRACTION_STEPS : 0f));
        }
        return new Vehicle(rpm, gear, b.getDouble(at + 56), b.getDouble(at + 64), b.getDouble(at + 72),
                b.getDouble(at + 80), b.getDouble(at + 88), java.util.List.copyOf(list));
    }

    /** Les octets qui séparent les roues d'un bloc de leur escamotage. */
    private static int afterWheels(ByteBuffer b) {
        int flags = b.getShort(FLAGS_OFFSET);
        return (b.getShort(THRUSTERS_OFFSET) & 0xFFFF) * THRUSTER_BYTES
                + (b.getShort(TRACKS_OFFSET) & 0xFFFF) * TRACK_BYTES
                + ((flags & FLAG_WALKER) == 0 ? 0 : WALKER_BYTES)
                + (b.getShort(LEGS_OFFSET) & 0xFFFF) * LEG_BYTES
                + ((b.getShort(SURFACES_OFFSET) & 0xFFFF) + (b.getShort(ENVELOPES_OFFSET) & 0xFFFF)
                        + (b.getShort(THERMALS_OFFSET) & 0xFFFF)) * SMALL_BYTES;
    }

    /**
     * Une patte d'un marcheur, telle que le bloc la porte (ADR-219 D8).
     *
     * @param stance la patte est en appui
     * @param onGround le pied pose sur un sol
     * @param foot le point du pied, au repère du corps qui porte la patte
     * @param target le point où le pied se posera, dans le même repère
     */
    public record Leg(boolean stance, boolean onGround, float[] foot, float[] target) {}

    /**
     * L'état d'un marcheur d'un bloc (ADR-219 D8).
     *
     * @param gait le rang de l'allure, -1 sans allure
     * @param resting le cycle est arrêté, les pieds chez eux
     * @param fallen le marcheur est tombé
     * @param phase la phase du cycle, dans [0, 1)
     * @param forward l'avance commandée ({@code NaN} : celle du conducteur)
     * @param turn le virage commandé ({@code NaN} : celui du conducteur)
     * @param strafe le pas de côté commandé
     * @param heightCommand la hauteur commandée
     * @param bodyHeight la hauteur que le corps a prise de cette commande, en mètres
     * @param legs ses pattes, dans l'ordre de la definition
     */
    public record Walker(int gait, boolean resting, boolean fallen, float phase, float forward, float turn,
            float strafe, float heightCommand, float bodyHeight, java.util.List<Leg> legs) {}

    /**
     * {@return le marcheur d'un bloc, {@code null} si l'assembly n'a pas de pattes, ou si le bloc est tronqué}
     *
     * @param state le bloc
     */
    public static Walker walker(byte[] state) {
        int bodies = bodies(state);
        if (bodies < 0) {
            return null;
        }
        ByteBuffer b = ByteBuffer.wrap(state).order(ByteOrder.LITTLE_ENDIAN);
        int flags = b.getShort(FLAGS_OFFSET);
        if ((flags & FLAG_VEHICLE) == 0 || (flags & FLAG_WALKER) == 0) {
            return null;
        }
        int joints = b.getShort(JOINTS_OFFSET) & 0xFFFF;
        int wheels = b.getShort(WHEELS_OFFSET) & 0xFFFF;
        int couplings = b.getShort(COUPLINGS_OFFSET) & 0xFFFF;
        int thrusters = b.getShort(THRUSTERS_OFFSET) & 0xFFFF;
        int tracks = b.getShort(TRACKS_OFFSET) & 0xFFFF;
        int legs = b.getShort(LEGS_OFFSET) & 0xFFFF;
        int at = HEADER_BYTES + bodies * BODY_BYTES + joints * JOINT_BYTES + couplings * COUPLING_BYTES + VEHICLE_BYTES
                + wheels * WHEEL_BYTES + thrusters * THRUSTER_BYTES + tracks * TRACK_BYTES;
        if (state.length < at + WALKER_BYTES + legs * LEG_BYTES) {
            return null;
        }
        java.util.List<Leg> list = new java.util.ArrayList<>(legs);
        for (int i = 0; i < legs; i++) {
            int l = at + WALKER_BYTES + i * LEG_BYTES;
            int stage = b.get(l) & 0xFF;
            list.add(new Leg((stage & 1) != 0, (stage & 2) != 0,
                    new float[] {b.getFloat(l + 4), b.getFloat(l + 8), b.getFloat(l + 12)},
                    new float[] {b.getFloat(l + 16), b.getFloat(l + 20), b.getFloat(l + 24)}));
        }
        int gait = b.get(at) & 0xFF;
        return new Walker(gait == 0xFF ? -1 : gait, b.get(at + 1) != 0, b.get(at + 2) != 0, b.getFloat(at + 4),
                b.getFloat(at + 44), b.getFloat(at + 48), b.getFloat(at + 24), b.getFloat(at + 28),
                b.getFloat(at + 36), java.util.List.copyOf(list));
    }

    /**
     * L'écart entre deux états, au pire des corps.
     *
     * @param position la plus grande distance entre deux positions, en mètres
     * @param rotation le plus grand angle entre deux rotations, en radians
     * @param velocity la plus grande différence de vitesse, en m/s
     * @param energy le plus grand écart relatif d'une réserve (ADR-176 D3)
     * @param wear le plus grand écart de l'usure d'un pneu (ADR-176 D4)
     * @param wet l'écart du mouillé de la route (ADR-176 D5)
     * @param retraction le plus grand écart de la position d'une roue escamotable (CAP-100)
     */
    public record Errors(double position, double rotation, double velocity, double energy, double wear, double wet,
            double retraction) {

        /** Un écart sans escamotage : deux blocs dont les roues en sont au même point. */
        public Errors(double position, double rotation, double velocity, double energy, double wear, double wet) {
            this(position, rotation, velocity, energy, wear, wet, 0.0);
        }

        /** Un écart sans mouillé : deux blocs sur la même route. */
        public Errors(double position, double rotation, double velocity, double energy, double wear) {
            this(position, rotation, velocity, energy, wear, 0.0);
        }

        /** Un écart sans usure : deux blocs dont les pneus ne s'usent pas. */
        public Errors(double position, double rotation, double velocity, double energy) {
            this(position, rotation, velocity, energy, 0.0);
        }

        /** Un écart sans énergie : deux blocs dont le véhicule n'en déclare pas. */
        public Errors(double position, double rotation, double velocity) {
            this(position, rotation, velocity, 0.0, 0.0, 0.0);
        }

        /**
         * {@return vrai si chaque écart reste en deçà de son seuil}
         *
         * @param position le seuil de position, en mètres
         * @param rotation le seuil de rotation, en radians
         * @param velocity le seuil de vitesse, en m/s
         */
        public boolean within(double position, double rotation, double velocity) {
            return this.position <= position && this.rotation <= rotation && this.velocity <= velocity;
        }

        /**
         * {@return vrai si chaque écart reste en deçà de son seuil, l'énergie comprise (ADR-176 D3)}
         *
         * @param position le seuil de position, en mètres
         * @param rotation le seuil de rotation, en radians
         * @param velocity le seuil de vitesse, en m/s
         * @param energy le seuil d'énergie : l'écart de carburant ou de batterie, en fraction de la plus grande des deux
         *     valeurs (au moins {@link #ENERGY_FLOOR})
         */
        public boolean within(double position, double rotation, double velocity, double energy) {
            return within(position, rotation, velocity) && this.energy <= energy;
        }

        /**
         * {@return vrai si chaque écart reste en deçà de son seuil, l'usure des pneus comprise (ADR-176 D4)}
         *
         * @param position le seuil de position, en mètres
         * @param rotation le seuil de rotation, en radians
         * @param velocity le seuil de vitesse, en m/s
         * @param energy le seuil d'énergie, en fraction de la plus grande des deux valeurs
         * @param wear le seuil d'usure : le plus grand écart de l'usure d'un pneu, de 0 à 1
         */
        public boolean within(double position, double rotation, double velocity, double energy, double wear) {
            return within(position, rotation, velocity, energy) && this.wear <= wear;
        }

        /**
         * {@return vrai si chaque écart reste en deçà de son seuil, le mouillé de la route compris (ADR-176 D5), et si aucune
         * roue escamotable n'est à plus de {@link #RETRACTION_TOLERANCE} de l'autre (CAP-100)}
         *
         * @param position le seuil de position, en mètres
         * @param rotation le seuil de rotation, en radians
         * @param velocity le seuil de vitesse, en m/s
         * @param energy le seuil d'énergie, en fraction de la plus grande des deux valeurs
         * @param wear le seuil d'usure : le plus grand écart de l'usure d'un pneu, de 0 à 1
         * @param wet le seuil de mouillé : l'écart du mouillé de la route, de 0 à 1
         */
        public boolean within(double position, double rotation, double velocity, double energy, double wear,
                double wet) {
            return within(position, rotation, velocity, energy, wear) && this.wet <= wet
                    && retraction <= RETRACTION_TOLERANCE;
        }
    }

    /**
     * Le plancher de la valeur sur laquelle s'écarte l'énergie (ADR-176 D3) : sous un millième de litre ou d'unité de
     * charge, deux mondes qui divergent d'un ulp ne se corrigent pas.
     */
    public static final double ENERGY_FLOOR = 1e-3;

    /**
     * L'écart toléré entre deux positions d'une même roue escamotable (CAP-100), de 0 à 1 : en vol, une roue qui n'en est pas
     * au même point ne change ni la pose ni la vitesse, et l'atterrissage montrerait l'écart trop tard.
     */
    public static final double RETRACTION_TOLERANCE = 0.01;

    private AssemblyStateView() {
        throw new AssertionError("non instanciable");
    }

    /**
     * {@return l'écart entre deux blocs, ou {@code null} s'ils ne portent pas les mêmes corps, ou sont tronqués}
     *
     * @param a un bloc d'état
     * @param b un autre
     */
    public static Errors errors(byte[] a, byte[] b) {
        int bodies = bodies(a);
        if (bodies < 0 || bodies != bodies(b)) {
            return null;
        }
        ByteBuffer x = ByteBuffer.wrap(a).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer y = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        double position = 0;
        double rotation = 0;
        double velocity = 0;
        for (int i = 0; i < bodies; i++) {
            int at = HEADER_BYTES + i * BODY_BYTES;
            double dx = x.getDouble(at) - y.getDouble(at);
            double dy = x.getDouble(at + 8) - y.getDouble(at + 8);
            double dz = x.getDouble(at + 16) - y.getDouble(at + 16);
            position = Math.max(position, Math.sqrt(dx * dx + dy * dy + dz * dz));
            rotation = Math.max(rotation, angle(x, y, at + 24));
            double dv = 0;
            for (int k = 0; k < 3; k++) {
                double d = (double) x.getFloat(at + 40 + 4 * k) - y.getFloat(at + 40 + 4 * k);
                dv += d * d;
            }
            velocity = Math.max(velocity, Math.sqrt(dv));
        }
        Vehicle vehicleA = vehicle(a);
        Vehicle vehicleB = vehicle(b);
        double wet = vehicleA == null || vehicleB == null ? 0.0 : Math.abs(vehicleA.wet() - vehicleB.wet());
        return new Errors(position, rotation, velocity, energy(a, b), wear(a, b), wet,
                retraction(vehicleA, vehicleB));
    }

    /** Le plus grand écart entre les positions d'une même roue escamotable (CAP-100). */
    private static double retraction(Vehicle a, Vehicle b) {
        if (a == null || b == null || a.wheels().size() != b.wheels().size()) {
            return 0.0;
        }
        double worst = 0.0;
        for (int wheel = 0; wheel < a.wheels().size(); wheel++) {
            worst = Math.max(worst,
                    Math.abs((double) a.wheels().get(wheel).retraction() - b.wheels().get(wheel).retraction()));
        }
        return worst;
    }

    /**
     * L'écart d'usure de deux blocs (ADR-176 D4) : le plus grand écart absolu de l'usure d'un pneu. Une usure posée par le
     * serveur ne passe pas par le flux d'entrées : sans cet écart, le client resterait périmé.
     */
    private static double wear(byte[] a, byte[] b) {
        Vehicle x = vehicle(a);
        Vehicle y = vehicle(b);
        if (x == null || y == null || x.wheels().size() != y.wheels().size()) {
            return 0.0;
        }
        double worst = 0.0;
        for (int wheel = 0; wheel < x.wheels().size(); wheel++) {
            worst = Math.max(worst, Math.abs(x.wheels().get(wheel).wear() - y.wheels().get(wheel).wear()));
        }
        return worst;
    }

    /** L'écart d'énergie de deux blocs (ADR-176 D3) : le plus grand écart relatif d'une réserve. */
    private static double energy(byte[] a, byte[] b) {
        Vehicle x = vehicle(a);
        Vehicle y = vehicle(b);
        if (x == null || y == null) {
            return 0.0;
        }
        double worst = 0.0;
        for (int slot = 0; slot < 4; slot++) {
            worst = Math.max(worst, relative(x.store(slot), y.store(slot)));
        }
        return worst;
    }

    private static double relative(double a, double b) {
        return Math.abs(a - b) / Math.max(Math.max(a, b), ENERGY_FLOOR);
    }

    /**
     * {@return l'angle, en radians, de la rotation qui mène d'un quaternion (x, y, z, w) à l'autre} Par la partie
     * vectorielle du quaternion relatif et {@code atan2} : {@code acos} du produit scalaire perd sa précision près de 1,
     * précisément pour les petits angles qu'une tolérance compare (1e-5 rad d'erreur sur des quaternions {@code f32}).
     */
    private static double angle(ByteBuffer a, ByteBuffer b, int at) {
        double ax = a.getFloat(at);
        double ay = a.getFloat(at + 4);
        double az = a.getFloat(at + 8);
        double aw = a.getFloat(at + 12);
        double bx = b.getFloat(at);
        double by = b.getFloat(at + 4);
        double bz = b.getFloat(at + 8);
        double bw = b.getFloat(at + 12);
        // conj(a) · b
        double rw = aw * bw + ax * bx + ay * by + az * bz;
        double rx = aw * bx - ax * bw - ay * bz + az * by;
        double ry = aw * by + ax * bz - ay * bw - az * bx;
        double rz = aw * bz - ax * by + ay * bx - az * bw;
        return 2 * Math.atan2(Math.sqrt(rx * rx + ry * ry + rz * rz), Math.abs(rw));
    }

    /** {@return le nombre de corps du bloc, -1 s'il est trop court pour les porter} */
    private static int bodies(byte[] state) {
        if (state == null || state.length < HEADER_BYTES) {
            return -1;
        }
        int bodies = ByteBuffer.wrap(state).order(ByteOrder.LITTLE_ENDIAN).getShort(BODIES_OFFSET) & 0xFFFF;
        return state.length < HEADER_BYTES + bodies * BODY_BYTES ? -1 : bodies;
    }
}
