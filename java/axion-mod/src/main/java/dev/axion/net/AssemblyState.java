package dev.axion.net;

import dev.axion.api.assembly.Modifier;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * L'état d'une assembly tel qu'un snapshot le porte : quantifié, champ par champ (R-1660, ADR-150 D6).
 *
 * <p>Ce sont ces entiers que serveur et client comparent et retranchent : deux états égaux le sont au
 * bit près, et un delta appliqué à sa base redonne exactement l'état d'origine.
 *
 * @param x position x, au 1/1024 de bloc
 * @param y position y, au 1/1024 de bloc
 * @param z position z, au 1/1024 de bloc
 * @param rotation rotation « smallest three » ({@link SmallestThree})
 * @param velocity vitesses quantifiées
 * @param bounds emprise relative à la position, ou {@code null} si le corps n'en a pas encore
 * @param sleeping le corps dort
 * @param bodies les corps autres que le corps racine, en poses relatives à lui (ADR-151 D8), dans
 *     l'ordre du serveur
 * @param joints l'état de chaque joint de l'assembly, dans l'ordre de la definition (ADR-151 D8)
 * @param animation la dernière commande de chaque couche d'animation (ADR-155, descripteur v3)
 * @param wheels l'état de chaque roue, dans l'ordre de la definition (ADR-159 D9, descripteur 4)
 * @param vehicle l'état du véhicule, {@link Vehicle#NONE} si l'assembly n'en est pas un (ADR-163 D1, descripteur 5)
 * @param variables les variables de contenu, {@link VariableValues#NONE} sans (ADR-163 D2, descripteur 5)
 * @param parameters les modificateurs posés sur ses paramètres, {@link Modifiers#NONE} pour une assembly jamais
 *     réglée (ADR-167 D8, descripteur 6)
 * @param links les attaches vivantes qu'elle a posées, {@link Links#NONE} sans (ADR-171 D7, descripteur 8)
 * @param nodes l'état des nodes que ses actions ont changé, {@link NodeStates#NONE} sans (ADR-174 D3, descripteur 9)
 * @param sensors ce que compte chaque capteur déclaré, {@link SensorCounts#NONE} sans (ADR-174 D5, descripteur 12)
 * @param carried les entités qu'elle porte, {@link Carried#NONE} sans (ADR-184 D1, descripteur 18)
 * @param readings les lectures que les autres clients ne calculent pas, {@link Readings#NONE} sans (ADR-204 D6,
 *     descripteur 19)
 * @param azimuths l'azimut de chaque occupant debout dans le repère de son siège, {@link Azimuths#NONE} sans (ADR-209,
 *     tranche 7, descripteur 24)
 */
public record AssemblyState(
        long x,
        long y,
        long z,
        long rotation,
        Velocity velocity,
        Bounds bounds,
        boolean sleeping,
        List<Body> bodies,
        JointBits joints,
        AnimationLayers animation,
        Wheels wheels,
        Vehicle vehicle,
        VariableValues variables,
        Modifiers parameters,
        Links links,
        NodeStates nodes,
        SensorCounts sensors,
        Carried carried,
        Readings readings,
        Azimuths azimuths) {

    /**
     * L'azimut du corps de chaque occupant debout, dans le repère de son siège (ADR-209, tranche 7, descripteur 24). Un
     * autre client ne peut pas le déduire du lacet monde de l'occupant : celui de son siège fait un demi-tour d'un coup
     * quand son avant passe par la verticale, et celui de l'occupant n'arrive que par le réseau, plus tard.
     *
     * @param seats un azimut par siège au plus, par rang de siège croissant ; copie
     */
    public record Azimuths(List<SeatAzimuth> seats) {

        /** Aucun occupant debout dont l'azimut soit connu. */
        public static final Azimuths NONE = new Azimuths(List.of());

        /** Copie, et refuse des rangs qui ne croissent pas. */
        public Azimuths {
            seats = List.copyOf(seats);
            for (int at = 1; at < seats.size(); at++) {
                if (seats.get(at).seat() <= seats.get(at - 1).seat()) {
                    throw new IllegalArgumentException("azimuts : siège " + seats.get(at).seat() + " après le siège "
                            + seats.get(at - 1).seat());
                }
            }
        }

        /**
         * {@return l'azimut de l'occupant d'un siège, {@code null} inconnu}
         *
         * @param seat rang du siège
         */
        public SeatAzimuth of(int seat) {
            for (SeatAzimuth one : seats) {
                if (one.seat() == seat) {
                    return one;
                }
            }
            return null;
        }
    }

    /**
     * L'azimut d'un occupant debout.
     *
     * @param seat rang de son siège, sur un octet
     * @param steps l'azimut de son corps dans le repère du siège, en pas de 360/256 de degré, de 0 à 255
     *     ({@link dev.axion.seat.StandingAzimuth})
     */
    public record SeatAzimuth(int seat, int steps) {

        /** Refuse ce qui ne tient pas sur deux octets. */
        public SeatAzimuth {
            if (seat < 0 || seat > 0xFF || steps < 0 || steps > 0xFF) {
                throw new IllegalArgumentException("azimut " + steps + " du siège " + seat);
            }
        }
    }

    /**
     * Ce que le serveur envoie des sources qu'un autre client ne peut pas calculer sur les poses et la vitesse (ADR-204
     * D6, descripteur 19) : pour chaque lecture, son rang dans la liste que la definition donne
     * ({@code ProceduralTracks.replicated}), connue des deux côtés, et sa valeur. Rangs strictement croissants, au plus
     * {@link #MAX}.
     *
     * @param ranks le rang de chaque lecture ; copie
     * @param values sa valeur, au même rang ; copie
     */
    public record Readings(int[] ranks, float[] values) {

        /** Lectures d'une assembly, au plus : leur nombre tient sur un octet. */
        public static final int MAX = 255;

        /** Aucune lecture. */
        public static final Readings NONE = new Readings(new int[0], new float[0]);

        /** Copie, et refuse des longueurs ou des rangs incohérents. */
        public Readings {
            if (ranks.length != values.length || ranks.length > MAX) {
                throw new IllegalArgumentException(ranks.length + " rangs pour " + values.length + " lectures");
            }
            for (int at = 0; at < ranks.length; at++) {
                if (ranks[at] < 0 || ranks[at] > 0xFFFF || (at > 0 && ranks[at] <= ranks[at - 1])) {
                    throw new IllegalArgumentException("rang de lecture " + ranks[at] + " hors d'ordre ou de bornes");
                }
            }
            ranks = ranks.clone();
            values = values.clone();
        }

        /**
         * {@return toutes les lectures d'une liste, dans son ordre}
         *
         * @param values la valeur de chaque lecture de la liste
         */
        public static Readings of(float[] values) {
            if (values.length == 0) {
                return NONE;
            }
            int[] ranks = new int[values.length];
            for (int rank = 0; rank < ranks.length; rank++) {
                ranks[rank] = rank;
            }
            return new Readings(ranks, values);
        }

        /** {@return une copie des rangs} */
        @Override
        public int[] ranks() {
            return ranks.clone();
        }

        /** {@return une copie des valeurs} */
        @Override
        public float[] values() {
            return values.clone();
        }

        /** {@return le nombre de lectures} */
        public int count() {
            return ranks.length;
        }

        /**
         * {@return les lectures nommées : le nom de chaque rang reçu, dans la liste de la definition, et sa valeur}
         * Un rang au-delà de la liste est ignoré : une definition changée d'un côté seulement.
         *
         * @param names la liste de la definition
         */
        public java.util.Map<String, Float> named(List<String> names) {
            java.util.Map<String, Float> named = new java.util.HashMap<>();
            for (int at = 0; at < ranks.length; at++) {
                if (ranks[at] < names.size()) {
                    named.put(names.get(ranks[at]), values[at]);
                }
            }
            return named;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Readings readings && Arrays.equals(ranks, readings.ranks)
                    && Arrays.equals(values, readings.values);
        }

        @Override
        public int hashCode() {
            return 31 * Arrays.hashCode(ranks) + Arrays.hashCode(values);
        }

        @Override
        public String toString() {
            return "Readings" + Arrays.toString(ranks) + "=" + Arrays.toString(values);
        }
    }

    /**
     * Un état sans lecture envoyée.
     *
     * @param x position x
     * @param y position y
     * @param z position z
     * @param rotation rotation
     * @param velocity vitesses
     * @param bounds emprise
     * @param sleeping le corps dort
     * @param bodies corps secondaires
     * @param joints bits des joints
     * @param animation état d'animation
     * @param wheels état des roues
     * @param vehicle état du véhicule
     * @param variables variables de contenu
     * @param parameters modificateurs posés
     * @param links attaches vivantes
     * @param nodes état des nodes
     * @param sensors comptes des capteurs
     * @param carried entités portées
     */
    public AssemblyState(long x, long y, long z, long rotation, Velocity velocity, Bounds bounds, boolean sleeping,
            List<Body> bodies, JointBits joints, AnimationLayers animation, Wheels wheels, Vehicle vehicle,
            VariableValues variables, Modifiers parameters, Links links, NodeStates nodes, SensorCounts sensors,
            Carried carried) {
        this(x, y, z, rotation, velocity, bounds, sleeping, bodies, joints, animation, wheels, vehicle, variables,
                parameters, links, nodes, sensors, carried, Readings.NONE);
    }

    /**
     * Un état sans occupant debout.
     *
     * @param x position x
     * @param y position y
     * @param z position z
     * @param rotation rotation
     * @param velocity vitesses
     * @param bounds emprise
     * @param sleeping le corps dort
     * @param bodies corps secondaires
     * @param joints bits des joints
     * @param animation état d'animation
     * @param wheels état des roues
     * @param vehicle état du véhicule
     * @param variables variables de contenu
     * @param parameters modificateurs posés
     * @param links attaches vivantes
     * @param nodes état des nodes
     * @param sensors comptes des capteurs
     * @param carried entités portées
     * @param readings lectures envoyées
     */
    public AssemblyState(long x, long y, long z, long rotation, Velocity velocity, Bounds bounds, boolean sleeping,
            List<Body> bodies, JointBits joints, AnimationLayers animation, Wheels wheels, Vehicle vehicle,
            VariableValues variables, Modifiers parameters, Links links, NodeStates nodes, SensorCounts sensors,
            Carried carried, Readings readings) {
        this(x, y, z, rotation, velocity, bounds, sleeping, bodies, joints, animation, wheels, vehicle, variables,
                parameters, links, nodes, sensors, carried, readings, Azimuths.NONE);
    }

    /**
     * @param standing l'azimut de chaque occupant debout (ADR-209, tranche 7)
     * @return cet état, avec ces azimuts
     */
    public AssemblyState withAzimuths(Azimuths standing) {
        return new AssemblyState(x, y, z, rotation, velocity, bounds, sleeping, bodies, joints, animation, wheels,
                vehicle, variables, parameters, links, nodes, sensors, carried, readings, standing);
    }

    /**
     * @param sent les lectures envoyées (ADR-204 D6)
     * @return cet état, avec ces lectures
     */
    public AssemblyState withReadings(Readings sent) {
        return new AssemblyState(x, y, z, rotation, velocity, bounds, sleeping, bodies, joints, animation, wheels,
                vehicle, variables, parameters, links, nodes, sensors, carried, sent, azimuths);
    }

    /**
     * Ce que compte chaque capteur déclaré d'une assembly (ADR-174 D5, descripteur 12) : la source
     * {@code sensor.<nom>.count}, dans l'ordre de la definition.
     *
     * @param counts le compte de chaque capteur ; copie
     */
    public record SensorCounts(List<Integer> counts) {

        /** Capteurs d'une definition, au plus. */
        public static final int MAX_SENSORS = 16;

        /** Aucun capteur. */
        public static final SensorCounts NONE = new SensorCounts(List.of());

        /** Refuse un compte négatif ou trop de capteurs, et copie. */
        public SensorCounts {
            if (counts.size() > MAX_SENSORS) {
                throw new IllegalArgumentException(counts.size() + " capteurs, au-delà de " + MAX_SENSORS);
            }
            for (int count : counts) {
                if (count < 0) {
                    throw new IllegalArgumentException("compte de capteur négatif : " + count);
                }
            }
            counts = List.copyOf(counts);
        }

        /**
         * {@return les comptes de chaque capteur}
         *
         * @param counts le compte de chaque capteur, dans l'ordre de la definition
         */
        public static SensorCounts of(int[] counts) {
            return counts.length == 0 ? NONE : new SensorCounts(java.util.Arrays.stream(counts).boxed().toList());
        }

        /**
         * {@return le compte d'un capteur, 0 s'il n'existe pas}
         *
         * @param sensor son rang
         */
        public int count(int sensor) {
            return sensor >= 0 && sensor < counts.size() ? counts.get(sensor) : 0;
        }
    }

    /**
     * Les entités qu'une assembly porte (ADR-184 D1, descripteur 18) : pour chacune, son identifiant réseau, le corps qui
     * la porte et sa place dans le repère de ce corps. Un autre client la dessine sur le corps qu'il dessine, et non à la
     * position brute qu'elle a au serveur. Rangées par identifiant, pour qu'un même ensemble ne renvoie rien.
     *
     * @param entities les entités portées ; copie triée
     */
    public record Carried(List<CarriedEntity> entities) {

        /** Entités portées par une assembly, au plus : la borne haute de {@code physics.carry_max_entities}. */
        public static final int MAX = 1024;

        /** Personne. */
        public static final Carried NONE = new Carried(List.of());

        /** Refuse trop d'entités ou une entité en double, et les range par identifiant. */
        public Carried {
            if (entities.size() > MAX) {
                throw new IllegalArgumentException(entities.size() + " entités portées, au-delà de " + MAX);
            }
            entities = entities.stream().sorted(java.util.Comparator.comparingInt(CarriedEntity::entity)).toList();
            for (int index = 1; index < entities.size(); index++) {
                if (entities.get(index - 1).entity() == entities.get(index).entity()) {
                    throw new IllegalArgumentException("entité " + entities.get(index).entity() + " portée deux fois");
                }
            }
        }

        /**
         * {@return ces entités portées}
         *
         * @param entities les entités
         */
        public static Carried of(List<CarriedEntity> entities) {
            return entities.isEmpty() ? NONE : new Carried(entities);
        }
    }

    /**
     * Une entité portée (ADR-184 D1) : sa place dans le repère du corps, au 1/256 de bloc.
     *
     * @param entity identifiant réseau de l'entité
     * @param body rang du corps qui la porte
     * @param x place x dans le repère du corps, en pas de 1/256 de bloc
     * @param y place y
     * @param z place z
     */
    public record CarriedEntity(int entity, int body, int x, int y, int z) {

        /** Pas de quantification d'une place, par bloc. */
        public static final int STEPS_PER_BLOCK = 256;

        /** Refuse un identifiant négatif ou un corps hors de ceux d'une assembly. */
        public CarriedEntity {
            if (entity < 0) {
                throw new IllegalArgumentException("identifiant d'entité négatif : " + entity);
            }
            if (body < 0 || body > MAX_BODIES) {
                throw new IllegalArgumentException("corps porteur " + body + " hors de [0, " + MAX_BODIES + "]");
            }
        }

        /**
         * Quantifie la place d'une entité.
         *
         * @param entity identifiant réseau
         * @param body rang du corps
         * @param local place dans le repère du corps, en blocs
         * @return l'entité portée
         * @throws IllegalArgumentException si la place n'est pas finie ou ne tient pas sur 32 bits en pas
         */
        public static CarriedEntity of(int entity, int body, double[] local) {
            return new CarriedEntity(entity, body, steps(local[0]), steps(local[1]), steps(local[2]));
        }

        private static int steps(double blocks) {
            double steps = Math.rint(blocks * STEPS_PER_BLOCK);
            if (!(Math.abs(steps) <= Integer.MAX_VALUE)) {
                throw new IllegalArgumentException("place portée non représentable : " + blocks);
            }
            return (int) steps;
        }

        /** {@return la place dans le repère du corps, en blocs} */
        public double[] local() {
            return new double[] {(double) x / STEPS_PER_BLOCK, (double) y / STEPS_PER_BLOCK,
                    (double) z / STEPS_PER_BLOCK};
        }
    }

    /** Corps autres que le corps racine d'une assembly, au plus : elle en a 64 (R-190). */
    public static final int MAX_BODIES = 63;

    /**
     * Les vitesses, en pas de {@link Quantization}.
     *
     * <p>Une vitesse linéaire dont une composante dépasse {@link Quantization#MAX_LINEAR_VELOCITY} (ADR-211 D7, CAP-107)
     * garde ses trois composantes en {@code float} dans {@code wx, wy, wz} ; ses pas, eux, sont bornés. Sinon, les trois
     * valent NaN — l'égalité des records les compare par {@link Float#compare}, si bien que deux vitesses ordinaires
     * égales le restent.
     *
     * @param lx vitesse linéaire x
     * @param ly vitesse linéaire y
     * @param lz vitesse linéaire z
     * @param ax vitesse angulaire x
     * @param ay vitesse angulaire y
     * @param az vitesse angulaire z
     * @param wx vitesse linéaire x au-delà de la pleine échelle, en m/s ; NaN sinon
     * @param wy idem pour y
     * @param wz idem pour z
     */
    public record Velocity(short lx, short ly, short lz, short ax, short ay, short az, float wx, float wy, float wz) {

        /** Au repos. */
        public static final Velocity ZERO = new Velocity((short) 0, (short) 0, (short) 0, (short) 0, (short) 0, (short) 0);

        /**
         * Une vitesse dans la pleine échelle des pas.
         *
         * @param lx vitesse linéaire x
         * @param ly vitesse linéaire y
         * @param lz vitesse linéaire z
         * @param ax vitesse angulaire x
         * @param ay vitesse angulaire y
         * @param az vitesse angulaire z
         */
        public Velocity(short lx, short ly, short lz, short ax, short ay, short az) {
            this(lx, ly, lz, ax, ay, az, Float.NaN, Float.NaN, Float.NaN);
        }

        /** {@return vrai si la vitesse linéaire porte ses composantes au-delà de la pleine échelle (ADR-211 D7)} */
        public boolean wide() {
            return !Float.isNaN(wx);
        }

        /**
         * {@return la même vitesse, la vitesse linéaire large posée}
         *
         * @param linear les trois composantes, en m/s
         */
        public Velocity withWide(float[] linear) {
            return new Velocity(lx, ly, lz, ax, ay, az, linear[0], linear[1], linear[2]);
        }

        /** {@return la vitesse linéaire, en m/s : la large si elle est portée, sinon celle des pas} */
        public float[] linear() {
            return wide() ? new float[] {wx, wy, wz}
                    : new float[] {Quantization.linear(lx), Quantization.linear(ly), Quantization.linear(lz)};
        }
    }

    /**
     * L'emprise, relative à la position, en pas de {@link Quantization#BOUNDS_STEPS_PER_BLOCK}.
     *
     * @param minX coin minimal x
     * @param minY coin minimal y
     * @param minZ coin minimal z
     * @param maxX coin maximal x
     * @param maxY coin maximal y
     * @param maxZ coin maximal z
     */
    public record Bounds(short minX, short minY, short minZ, short maxX, short maxY, short maxZ) {}

    /**
     * La pose d'un corps autre que le corps racine, dans le repère du corps racine (ADR-151 D8) : elle ne
     * change pas quand l'assembly entière bouge.
     *
     * @param node node racine du corps dans l'asset
     * @param x position relative x, au 1/1024 de bloc
     * @param y position relative y, au 1/1024 de bloc
     * @param z position relative z, au 1/1024 de bloc
     * @param rotation rotation relative « smallest three » ({@link SmallestThree})
     */
    public record Body(int node, int x, int y, int z, long rotation) {

        /** Refuse un node négatif : c'est un index d'asset. */
        public Body {
            if (node < 0) {
                throw new IllegalArgumentException("node négatif : " + node);
            }
        }

        /**
         * Quantifie la pose relative d'un corps. Une position au-delà de ce que 32 bits disent, à plus de
         * deux millions de blocs du corps racine, est ramenée à cette borne.
         *
         * @param node node racine du corps
         * @param offset position relative au corps racine, dans son repère, en blocs, finie
         * @param rotation rotation relative {@code [x, y, z, w]}
         * @return la pose quantifiée
         */
        public static Body of(int node, double[] offset, float[] rotation) {
            return new Body(node, clamped(offset[0]), clamped(offset[1]), clamped(offset[2]),
                    SmallestThree.encode(rotation[0], rotation[1], rotation[2], rotation[3]));
        }

        /**
         * La pose d'un corps relative au corps racine, dans le repère de celui-ci, quantifiée : sa position
         * ramenée par l'inverse de l'orientation racine, et cet inverse composé avec son orientation.
         *
         * @param node node racine du corps
         * @param root position monde du corps racine, en blocs
         * @param rootRotation orientation monde du corps racine {@code [x, y, z, w]}, unitaire
         * @param position position monde du corps, en blocs
         * @param rotation orientation monde du corps {@code [x, y, z, w]}
         * @return la pose relative quantifiée
         */
        public static Body relative(int node, double[] root, float[] rootRotation, double[] position, float[] rotation) {
            // L'inverse d'un quaternion unitaire est son conjugué.
            double qx = -rootRotation[0];
            double qy = -rootRotation[1];
            double qz = -rootRotation[2];
            double qw = rootRotation[3];
            double vx = position[0] - root[0];
            double vy = position[1] - root[1];
            double vz = position[2] - root[2];
            // v' = v + w·t + q × t, avec t = 2·(q × v).
            double tx = 2 * (qy * vz - qz * vy);
            double ty = 2 * (qz * vx - qx * vz);
            double tz = 2 * (qx * vy - qy * vx);
            double[] offset = {
                vx + qw * tx + (qy * tz - qz * ty), vy + qw * ty + (qz * tx - qx * tz), vz + qw * tz + (qx * ty - qy * tx),
            };
            double bx = rotation[0];
            double by = rotation[1];
            double bz = rotation[2];
            double bw = rotation[3];
            float[] relative = {
                (float) (qw * bx + qx * bw + qy * bz - qz * by),
                (float) (qw * by - qx * bz + qy * bw + qz * bx),
                (float) (qw * bz + qx * by - qy * bx + qz * bw),
                (float) (qw * bw - qx * bx - qy * by - qz * bz),
            };
            return of(node, offset, relative);
        }

        private static int clamped(double blocks) {
            long steps = Quantization.position(blocks);
            return (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, steps));
        }

        /** {@return la position relative au corps racine, dans son repère, en blocs} */
        public double[] offsetBlocks() {
            return new double[] {Quantization.position(x), Quantization.position(y), Quantization.position(z)};
        }

        /** {@return la rotation relative {@code (x, y, z, w)}} */
        public float[] quaternion() {
            return SmallestThree.decode(rotation);
        }
    }

    /**
     * L'état de chaque joint d'une assembly (ADR-151 D8), deux bits par joint dans l'ordre de la
     * definition : {@link #BROKEN} puis {@link #JAMMED}, les valeurs des drapeaux de
     * {@code JointState}. Le joint de rang {@code i} occupe les bits {@code 2i} et {@code 2i + 1}, et
     * les bits au-delà du dernier joint sont nuls.
     *
     * @param count nombre de joints
     * @param packed les bits, {@link #packedLength} octets ; copie
     */
    public record JointBits(int count, byte[] packed) {

        /** Drapeau : le joint est rompu. */
        public static final int BROKEN = 1;

        /** Drapeau : le joint est grippé. */
        public static final int JAMMED = 2;

        /** Joints d'une assembly, au plus : leur rang tient sur 16 bits. */
        public static final int MAX_JOINTS = 0xFFFF;

        /** Aucun joint. */
        public static final JointBits NONE = new JointBits(0, new byte[0]);

        /** Copie les bits, et refuse un nombre, une longueur ou des bits de remplissage incohérents. */
        public JointBits {
            if (count < 0 || count > MAX_JOINTS) {
                throw new IllegalArgumentException("nombre de joints " + count);
            }
            if (packed.length != packedLength(count)) {
                throw new IllegalArgumentException(packed.length + " octets pour " + count + " joints");
            }
            if (count % 4 != 0 && (packed[packed.length - 1] & 0xFF) >>> (2 * (count % 4)) != 0) {
                throw new IllegalArgumentException("bits non nuls après le dernier joint");
            }
            packed = packed.clone();
        }

        /**
         * @param count nombre de joints
         * @return la longueur de leurs bits, en octets
         */
        public static int packedLength(int count) {
            return (2 * count + 7) / 8;
        }

        /**
         * @param flags drapeaux de chaque joint, dans l'ordre de la definition ; seuls {@link #BROKEN}
         *     et {@link #JAMMED} sont gardés
         * @return leurs bits
         */
        public static JointBits of(int[] flags) {
            byte[] packed = new byte[packedLength(flags.length)];
            for (int joint = 0; joint < flags.length; joint++) {
                int bits = flags[joint] & (BROKEN | JAMMED);
                packed[joint / 4] |= (byte) (bits << (2 * (joint % 4)));
            }
            return new JointBits(flags.length, packed);
        }

        /**
         * @param joint rang du joint
         * @return ses drapeaux, {@link #BROKEN} et {@link #JAMMED}
         */
        public int flags(int joint) {
            if (joint < 0 || joint >= count) {
                throw new IndexOutOfBoundsException("joint " + joint + " sur " + count);
            }
            return (packed[joint / 4] >>> (2 * (joint % 4))) & (BROKEN | JAMMED);
        }

        /** {@return les bits, copie} */
        @Override
        public byte[] packed() {
            return packed.clone();
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof JointBits bits && count == bits.count && Arrays.equals(packed, bits.packed);
        }

        @Override
        public int hashCode() {
            return 31 * count + Arrays.hashCode(packed);
        }

        @Override
        public String toString() {
            return "JointBits[count=" + count + ", packed=" + Arrays.toString(packed) + "]";
        }
    }

    /**
     * L'état de chaque roue d'un véhicule (ADR-159 D9), quantifié : par roue, compression i8 en fraction du
     * débattement dans {@code [-2, 2]}, vitesse de rotation i16 au 1/8 rad/s, braquage i8 dans
     * {@code [-π/2, π/2]} ; puis un bit {@code on_ground} par roue. {@code -128} n'est pas une valeur de
     * compression ni de braquage : un entier à bornes symétriques, relues à l'identique. Si une roue au moins n'est pas
     * sortie (CAP-100), la position de l'escamotage de chacune suit, u16 au 1/65535, l'octet fort d'abord : un véhicule aux
     * roues sorties ne paie rien.
     *
     * @param count nombre de roues
     * @param packed les valeurs, {@link #packedLength(int, boolean)} octets ; copie
     */
    public record Wheels(int count, byte[] packed) {

        /** Roues d'un véhicule, au plus (R-1052). */
        public static final int MAX_WHEELS = 32;

        /** Aucune roue. */
        public static final Wheels NONE = new Wheels(0, new byte[0]);

        /** Octets d'une roue : compression, rotation sur deux, braquage, puis l'usure du pneu (ADR-176 D4). */
        private static final int RECORD_BYTES = 5;
        /** Octets de la position de l'escamotage d'une roue (CAP-100). */
        private static final int RETRACTION_BYTES = 2;
        private static final float WEAR_STEPS = 255f;
        private static final float COMPRESSION_STEPS = 127f / 2f;
        private static final float SPIN_STEPS = 8f;
        private static final float STEER_STEPS = (float) (127.0 / (Math.PI / 2.0));

        /** Copie les valeurs, et refuse un nombre, une longueur, une borne ou des bits de remplissage incohérents. */
        public Wheels {
            if (count < 0 || count > MAX_WHEELS) {
                throw new IllegalArgumentException("nombre de roues " + count);
            }
            if (packed.length != packedLength(count, false) && packed.length != packedLength(count, true)) {
                throw new IllegalArgumentException(packed.length + " octets pour " + count + " roues");
            }
            for (int wheel = 0; wheel < count; wheel++) {
                if (packed[wheel * RECORD_BYTES] == Byte.MIN_VALUE || packed[wheel * RECORD_BYTES + 3] == Byte.MIN_VALUE) {
                    throw new IllegalArgumentException("roue " + wheel + " hors de ses bornes");
                }
            }
            int spare = count % 8;
            if (spare != 0 && (packed[packedLength(count, false) - 1] & 0xFF) >>> spare != 0) {
                throw new IllegalArgumentException("bits non nuls après la dernière roue");
            }
            if (packed.length > packedLength(count, false)) {
                int moved = 0;
                for (int at = packedLength(count, false); at < packed.length; at++) {
                    moved |= packed[at];
                }
                // Une seule écriture pour un même état : deux snapshots égaux ont les mêmes octets.
                if (moved == 0) {
                    throw new IllegalArgumentException("escamotage de roues toutes sorties");
                }
            }
            packed = packed.clone();
        }

        /**
         * @param count nombre de roues
         * @param retracted vrai si la position de l'escamotage de chacune suit (CAP-100)
         * @return la longueur de leurs valeurs, en octets
         */
        public static int packedLength(int count, boolean retracted) {
            return count * RECORD_BYTES + (count + 7) / 8 + (retracted ? count * RETRACTION_BYTES : 0);
        }

        /** {@return vrai si une roue au moins n'est pas sortie : la position de chacune suit (CAP-100)} */
        public boolean retracted() {
            return packed.length > packedLength(count, false);
        }

        /**
         * Quantifie l'état des roues. Une valeur non finie compte pour zéro ; une valeur hors bornes est
         * ramenée à sa borne.
         *
         * @param compression compression de chaque roue, en fraction du débattement
         * @param spin vitesse de rotation de chaque roue, en rad/s
         * @param steer braquage de chaque roue, en radians
         * @param onGround la roue touche le sol
         * @return leur état
         */
        public static Wheels of(float[] compression, float[] spin, float[] steer, boolean[] onGround) {
            return of(compression, spin, steer, onGround, new float[compression.length]);
        }

        /**
         * Quantifie l'état des roues, l'usure des pneus comprise (ADR-176 D4) : un octet par roue, au 1/255. Le bloc
         * ne change qu'au franchissement d'un cran d'usure.
         *
         * @param compression compression de chaque roue, en fraction du débattement
         * @param spin vitesse de rotation de chaque roue, en rad/s
         * @param steer braquage de chaque roue, en radians
         * @param onGround la roue touche le sol
         * @param wear usure du pneu de chaque roue, dans [0, 1]
         * @return leur état
         */
        public static Wheels of(float[] compression, float[] spin, float[] steer, boolean[] onGround, float[] wear) {
            return of(compression, spin, steer, onGround, wear, new float[0]);
        }

        /**
         * Quantifie l'état des roues, la position de leur escamotage comprise (CAP-100, ADR-228) : au pas du rapport du natif,
         * les deux bouts de la course exacts. Elle ne s'écrit que si une roue au moins n'est pas sortie.
         *
         * @param compression compression de chaque roue, en fraction du débattement
         * @param spin vitesse de rotation de chaque roue, en rad/s
         * @param steer braquage de chaque roue, en radians
         * @param onGround la roue touche le sol
         * @param wear usure du pneu de chaque roue, dans [0, 1]
         * @param retraction position de l'escamotage de chaque roue, de 0 (sortie) à 1 (rangée) ; une roue au-delà du
         *     tableau est sortie
         * @return leur état
         */
        public static Wheels of(float[] compression, float[] spin, float[] steer, boolean[] onGround, float[] wear,
                float[] retraction) {
            int count = compression.length;
            boolean retracted = false;
            for (int wheel = 0; wheel < count && wheel < retraction.length; wheel++) {
                retracted |= dev.axion.physics.WheelReport.retractionSteps(retraction[wheel]) != 0;
            }
            byte[] packed = new byte[packedLength(count, retracted)];
            for (int wheel = 0; retracted && wheel < count && wheel < retraction.length; wheel++) {
                int at = packedLength(count, false) + wheel * RETRACTION_BYTES;
                int steps = dev.axion.physics.WheelReport.retractionSteps(retraction[wheel]);
                packed[at] = (byte) (steps >> 8);
                packed[at + 1] = (byte) steps;
            }
            int grounds = count * RECORD_BYTES;
            for (int wheel = 0; wheel < count; wheel++) {
                int at = wheel * RECORD_BYTES;
                short speed = (short) bounded(spin[wheel] * SPIN_STEPS, Short.MAX_VALUE);
                packed[at] = (byte) bounded(compression[wheel] * COMPRESSION_STEPS, Byte.MAX_VALUE);
                packed[at + 1] = (byte) (speed >> 8);
                packed[at + 2] = (byte) speed;
                packed[at + 3] = (byte) bounded(steer[wheel] * STEER_STEPS, Byte.MAX_VALUE);
                packed[at + 4] = (byte) Math.max(0, Math.min(255, wheel < wear.length && Float.isFinite(wear[wheel])
                        ? Math.round(wear[wheel] * WEAR_STEPS) : 0));
                if (onGround[wheel]) {
                    packed[grounds + wheel / 8] |= (byte) (1 << (wheel % 8));
                }
            }
            return new Wheels(count, packed);
        }

        private static int bounded(float steps, int limit) {
            if (!Float.isFinite(steps)) {
                return 0;
            }
            return Math.max(-limit, Math.min(limit, Math.round(steps)));
        }

        /**
         * @param wheel rang de la roue
         * @return sa compression, en fraction du débattement
         */
        public float compression(int wheel) {
            return packed[at(wheel)] / COMPRESSION_STEPS;
        }

        /**
         * @param wheel rang de la roue
         * @return sa vitesse de rotation, en rad/s
         */
        public float spin(int wheel) {
            int at = at(wheel);
            return (short) ((packed[at + 1] & 0xFF) << 8 | packed[at + 2] & 0xFF) / SPIN_STEPS;
        }

        /**
         * @param wheel rang de la roue
         * @return son braquage, en radians
         */
        public float steer(int wheel) {
            return packed[at(wheel) + 3] / STEER_STEPS;
        }

        /**
         * @param wheel rang de la roue
         * @return l'usure de son pneu, dans [0, 1]
         */
        public float wear(int wheel) {
            return (packed[at(wheel) + 4] & 0xFF) / WEAR_STEPS;
        }

        /**
         * @param wheel rang de la roue
         * @return la position de son escamotage, de 0 (sortie) à 1 (rangée) (CAP-100)
         */
        public float retraction(int wheel) {
            at(wheel);
            if (!retracted()) {
                return 0f;
            }
            int at = packedLength(count, false) + wheel * RETRACTION_BYTES;
            return ((packed[at] & 0xFF) << 8 | packed[at + 1] & 0xFF)
                    / (float) dev.axion.physics.WheelReport.RETRACTION_STEPS;
        }

        /**
         * @param wheel rang de la roue
         * @return vrai si elle touche le sol
         */
        public boolean onGround(int wheel) {
            at(wheel);
            return (packed[count * RECORD_BYTES + wheel / 8] >>> (wheel % 8) & 1) != 0;
        }

        private int at(int wheel) {
            if (wheel < 0 || wheel >= count) {
                throw new IndexOutOfBoundsException("roue " + wheel + " sur " + count);
            }
            return wheel * RECORD_BYTES;
        }

        /** {@return les valeurs, copie} */
        @Override
        public byte[] packed() {
            return packed.clone();
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Wheels wheels && count == wheels.count && Arrays.equals(packed, wheels.packed);
        }

        @Override
        public int hashCode() {
            return 31 * count + Arrays.hashCode(packed);
        }

        @Override
        public String toString() {
            return "Wheels[count=" + count + ", packed=" + Arrays.toString(packed) + "]";
        }
    }

    /**
     * L'état d'un véhicule (ADR-163 D1), quantifié sur {@link #BYTES} octets : régime i16 par pas de
     * {@value #RPM_STEP} tr/min, charge u8 au 1/255, rapport i8, drapeaux u8, puis les entrées répliquées —
     * accélérateur u8 au 1/255, frein u8 au 1/255, direction i8 au 1/127 dans {@code [-1, 1]}, frein à main u8 au
     * 1/255, puis les 4 réserves en rapport de leur capacité (ADR-176 D3, ADR-182) et le mouillé (ADR-176 D5), u8 au
     * 1/255, puis les moteurs électriques (ADR-182 D5), puis le tangage, le roulis et le lacet du conducteur, i8 au 1/127
     * dans {@code [-1, 1]} (ADR-208 D3, {@code AXION-27}), enfin le nombre de propulseurs u8 et le niveau signé de chacun,
     * i8 au 1/127 de sa poussée maximale, négatif en poussée inverse (ADR-204 D6, {@code AXION-24}). Le régime est d'abord
     * l'octet fort. {@code -32768} n'est pas un régime ni {@code -128} une direction :
     * des bornes symétriques, relues à l'identique.
     *
     * <p>Tout à zéro, c'est {@link #NONE} : une assembly qui n'est pas un véhicule, et qu'un snapshot ne porte pas.
     * Un véhicule à motopropulseur sans démarreur a toujours {@link #RUNNING} ; avec un démarreur, moteur arrêté, c'est le
     * frein de stationnement serré sans conducteur, ou {@code DRIVER}, qui l'empêche d'être {@code NONE} (ADR-176 D1).
     *
     * @param packed les valeurs, {@link #BYTES} octets et un par propulseur ; copie
     */
    public record Vehicle(byte[] packed) {

        /**
         * Taille de la partie fixe de l'état, en octets : 14 pour le véhicule, puis, par moteur électrique, son régime
         * (deux octets, au pas du moteur) et sa puissance (deux octets, au dixième de kilowatt) (ADR-182 D5), puis le
         * tangage, le roulis et le lacet (ADR-208 D3).
         */
        public static final int BASE_BYTES = 14 + 4 * MotorStates.COUNT + 3;

        /** Le rang du tangage dans la partie fixe ; le roulis et le lacet le suivent (ADR-208 D3). */
        private static final int FLIGHT_AT = 14 + 4 * MotorStates.COUNT;

        /**
         * Taille de l'état d'un véhicule sans propulseur : la partie fixe, puis leur nombre (ADR-204 D6). Le niveau de
         * chacun suit, un octet, puis le régime de leur arbre, deux octets au pas du moteur, présents seulement s'il
         * tourne : le bit {@link #SHAFT} du nombre le dit (A412).
         */
        public static final int BYTES = BASE_BYTES + 1;

        /** Bit du nombre de propulseurs : le régime de leur arbre suit les niveaux (A412). */
        static final int SHAFT = 0x80;

        /** Taille du régime de l'arbre, quand il est là. */
        static final int SHAFT_BYTES = 2;

        /** Au plus ce nombre de propulseurs (ADR-204 D2). */
        public static final int MAX_THRUSTERS = 16;

        /** Pas du niveau d'un propulseur : 1/127 de sa poussée maximale. */
        private static final float THRUSTER_STEPS = 127f;

        /** Pas de la puissance d'un moteur électrique, en kW. */
        public static final float POWER_STEP = 0.1f;

        /** Pas du régime, en tr/min. */
        public static final int RPM_STEP = 2;

        /** Drapeau : un changement de rapport est en cours. */
        public static final int SHIFTING = 1;

        /** Drapeau : le moteur tourne. */
        public static final int RUNNING = 2;

        /** Drapeau : le siège {@code driver} est occupé. */
        public static final int DRIVER = 4;

        /** Drapeau : le serveur retient l'assembly devant un terrain pas encore prêt (R-649, ADR-240 D10). */
        public static final int HELD = 8;

        private static final int KNOWN_FLAGS = SHIFTING | RUNNING | DRIVER | HELD;

        private static final float UNIT_STEPS = 255f;

        private static final float STEER_STEPS = 127f;

        /** Aucun véhicule. */
        public static final Vehicle NONE = new Vehicle(new byte[BYTES]);

        /** Copie les valeurs, et refuse une longueur, une borne ou un drapeau incohérents. */
        public Vehicle {
            if (packed.length < BYTES || packed.length - BYTES != tailBytes(packed[BASE_BYTES])) {
                throw new IllegalArgumentException(packed.length + " octets pour l'état d'un véhicule");
            }
            int shaftAt = BYTES + (packed[BASE_BYTES] & ~SHAFT & 0xFF);
            if (shaftAt < packed.length && (packed[shaftAt] == Byte.MIN_VALUE || packed[shaftAt] == 0)
                    && packed[shaftAt + 1] == 0) {
                // Un arbre arrêté ne s'écrit pas : une valeur n'a qu'une écriture.
                throw new IllegalArgumentException("régime de l'arbre hors de ses bornes");
            }
            for (int at = BYTES; at < shaftAt; at++) {
                if (packed[at] == Byte.MIN_VALUE) {
                    throw new IllegalArgumentException("propulseur hors de ses bornes");
                }
            }
            if (packed[0] == Byte.MIN_VALUE && packed[1] == 0) {
                throw new IllegalArgumentException("régime hors de ses bornes");
            }
            if ((packed[4] & 0xFF & ~KNOWN_FLAGS) != 0) {
                throw new IllegalArgumentException("drapeaux de véhicule inconnus : " + (packed[4] & 0xFF));
            }
            if (packed[7] == Byte.MIN_VALUE) {
                throw new IllegalArgumentException("direction hors de ses bornes");
            }
            for (int at = 14; at < FLIGHT_AT; at += 2) {
                if (packed[at] == Byte.MIN_VALUE && packed[at + 1] == 0) {
                    throw new IllegalArgumentException("moteur électrique hors de ses bornes");
                }
            }
            for (int at = FLIGHT_AT; at < BASE_BYTES; at++) {
                if (packed[at] == Byte.MIN_VALUE) {
                    throw new IllegalArgumentException("tangage, roulis ou lacet hors de ses bornes");
                }
            }
            packed = packed.clone();
        }

        /**
         * {@return ce qui suit le nombre de propulseurs, en octets : leurs niveaux, puis le régime de l'arbre s'il est là ;
         * -1 au-delà de {@link #MAX_THRUSTERS}}
         *
         * @param count l'octet du nombre de propulseurs, son bit {@link #SHAFT} compris
         */
        static int tailBytes(byte count) {
            int thrusters = count & ~SHAFT & 0xFF;
            return thrusters > MAX_THRUSTERS ? -1 : thrusters + ((count & SHAFT) != 0 ? SHAFT_BYTES : 0);
        }

        /**
         * Quantifie l'état d'un véhicule. Une valeur non finie compte pour zéro ; une valeur hors bornes est
         * ramenée à sa borne.
         *
         * @param rpm régime, en tr/min
         * @param load charge du moteur, dans [0, 1]
         * @param gear rapport engagé, négatif en marche arrière
         * @param flags {@link #SHIFTING}, {@link #RUNNING}, {@link #DRIVER}, {@link #HELD} ; un autre bit est ignoré
         * @param throttle accélérateur, dans [0, 1]
         * @param brake frein, dans [0, 1]
         * @param steer direction, dans [-1, 1]
         * @param handbrake frein à main, dans [0, 1]
         * @return son état
         */
        public static Vehicle of(float rpm, float load, int gear, int flags, float throttle, float brake, float steer,
                float handbrake) {
            return of(rpm, load, gear, flags, throttle, brake, steer, handbrake, 0f, 0f);
        }

        /**
         * Quantifie l'état d'un véhicule, énergie comprise.
         *
         * @param rpm régime, en tr/min
         * @param load charge du moteur, dans [0, 1]
         * @param gear rapport engagé, négatif en marche arrière
         * @param flags {@link #SHIFTING}, {@link #RUNNING}, {@link #DRIVER}, {@link #HELD} ; un autre bit est ignoré
         * @param throttle accélérateur, dans [0, 1]
         * @param brake frein, dans [0, 1]
         * @param steer direction, dans [-1, 1]
         * @param handbrake frein à main, dans [0, 1]
         * @param fuelRatio carburant restant sur la capacité du réservoir, dans [0, 1] ; 0 sans réservoir
         * @param battery charge de la batterie sur sa capacité, dans [0, 1] ; 0 sans batterie
         * @return son état
         */
        public static Vehicle of(float rpm, float load, int gear, int flags, float throttle, float brake, float steer,
                float handbrake, float fuelRatio, float battery) {
            return of(rpm, load, gear, flags, throttle, brake, steer, handbrake, fuelRatio, battery, 0f);
        }

        /**
         * Quantifie l'état d'un véhicule, énergie et mouillé compris (ADR-176 D5).
         *
         * @param rpm régime, en tr/min
         * @param load charge du moteur, dans [0, 1]
         * @param gear rapport engagé, négatif en marche arrière
         * @param flags {@link #SHIFTING}, {@link #RUNNING}, {@link #DRIVER}, {@link #HELD} ; un autre bit est ignoré
         * @param throttle accélérateur, dans [0, 1]
         * @param brake frein, dans [0, 1]
         * @param steer direction, dans [-1, 1]
         * @param handbrake frein à main, dans [0, 1]
         * @param fuelRatio carburant restant sur la capacité du réservoir, dans [0, 1] ; 0 sans réservoir
         * @param battery charge de la batterie sur sa capacité, dans [0, 1] ; 0 sans batterie
         * @param wet le mouillé de la route sous le véhicule, dans [0, 1]
         * @return son état
         */
        public static Vehicle of(float rpm, float load, int gear, int flags, float throttle, float brake, float steer,
                float handbrake, float fuelRatio, float battery, float wet) {
            return of(rpm, load, gear, flags, throttle, brake, steer, handbrake, new float[] {fuelRatio, battery}, wet);
        }

        /**
         * Quantifie l'état d'un véhicule, toutes ses réserves comprises (ADR-182).
         *
         * @param rpm régime, en tr/min
         * @param load charge du moteur, dans [0, 1]
         * @param gear rapport engagé, négatif en marche arrière
         * @param flags {@link #SHIFTING}, {@link #RUNNING}, {@link #DRIVER}, {@link #HELD} ; un autre bit est ignoré
         * @param throttle accélérateur, dans [0, 1]
         * @param brake frein, dans [0, 1]
         * @param steer direction, dans [-1, 1]
         * @param handbrake frein à main, dans [0, 1]
         * @param ratios le contenu de chaque réserve sur sa capacité, dans [0, 1], 4 au plus ; un rang absent vaut 0
         * @param wet le mouillé de la route sous le véhicule, dans [0, 1]
         * @return son état
         */
        public static Vehicle of(float rpm, float load, int gear, int flags, float throttle, float brake, float steer,
                float handbrake, float[] ratios, float wet) {
            return of(rpm, load, gear, flags, throttle, brake, steer, handbrake, ratios, wet,
                    MotorStates.NONE);
        }

        /**
         * Quantifie l'état d'un véhicule, ses réserves et ses moteurs électriques compris (ADR-182).
         *
         * @param rpm régime, en tr/min
         * @param load charge du moteur, dans [0, 1]
         * @param gear rapport engagé, négatif en marche arrière
         * @param flags {@link #SHIFTING}, {@link #RUNNING}, {@link #DRIVER}, {@link #HELD} ; un autre bit est ignoré
         * @param throttle accélérateur, dans [0, 1]
         * @param brake frein, dans [0, 1]
         * @param steer direction, dans [-1, 1]
         * @param handbrake frein à main, dans [0, 1]
         * @param ratios le contenu de chaque réserve sur sa capacité, dans [0, 1], 4 au plus ; un rang absent vaut 0
         * @param wet le mouillé de la route sous le véhicule, dans [0, 1]
         * @param motors le régime et la puissance de chaque moteur électrique
         * @return son état
         */
        public static Vehicle of(float rpm, float load, int gear, int flags, float throttle, float brake, float steer,
                float handbrake, float[] ratios, float wet, MotorStates motors) {
            return of(rpm, load, gear, flags, throttle, brake, steer, handbrake, ratios, wet, motors, new float[0]);
        }

        /**
         * Quantifie l'état d'un véhicule, ses propulseurs compris (ADR-204 D6).
         *
         * @param rpm régime, en tr/min
         * @param load charge du moteur, dans [0, 1]
         * @param gear rapport engagé, négatif en marche arrière
         * @param flags {@link #SHIFTING}, {@link #RUNNING}, {@link #DRIVER}, {@link #HELD} ; un autre bit est ignoré
         * @param throttle accélérateur, dans [0, 1]
         * @param brake frein, dans [0, 1]
         * @param steer direction, dans [-1, 1]
         * @param handbrake frein à main, dans [0, 1]
         * @param ratios le contenu de chaque réserve sur sa capacité, dans [0, 1], 4 au plus ; un rang absent vaut 0
         * @param wet le mouillé de la route sous le véhicule, dans [0, 1]
         * @param motors le régime et la puissance de chaque moteur électrique
         * @param thrusters le niveau signé de chaque propulseur, sa poussée sur sa poussée maximale, dans [-1, 1], dans
         *     l'ordre de la definition, {@link #MAX_THRUSTERS} au plus
         * @return son état
         * @throws IllegalArgumentException au-delà de {@link #MAX_THRUSTERS} propulseurs
         */
        public static Vehicle of(float rpm, float load, int gear, int flags, float throttle, float brake, float steer,
                float handbrake, float[] ratios, float wet, MotorStates motors, float[] thrusters) {
            return of(rpm, load, gear, flags, throttle, brake, steer, handbrake, ratios, wet, motors, thrusters, 0f, 0f,
                    0f);
        }

        /**
         * Quantifie l'état d'un véhicule, le tangage, le roulis et le lacet de son conducteur compris (ADR-208 D3).
         *
         * @param rpm régime, en tr/min
         * @param load charge du moteur, dans [0, 1]
         * @param gear rapport engagé, négatif en marche arrière
         * @param flags {@link #SHIFTING}, {@link #RUNNING}, {@link #DRIVER}, {@link #HELD} ; un autre bit est ignoré
         * @param throttle accélérateur, dans [0, 1]
         * @param brake frein, dans [0, 1]
         * @param steer direction, dans [-1, 1]
         * @param handbrake frein à main, dans [0, 1]
         * @param ratios le contenu de chaque réserve sur sa capacité, dans [0, 1], 4 au plus ; un rang absent vaut 0
         * @param wet le mouillé de la route sous le véhicule, dans [0, 1]
         * @param motors le régime et la puissance de chaque moteur électrique
         * @param thrusters le niveau signé de chaque propulseur, dans [-1, 1], {@link #MAX_THRUSTERS} au plus
         * @param pitch tangage, dans [-1, 1]
         * @param roll roulis, dans [-1, 1]
         * @param yaw lacet, dans [-1, 1]
         * @return son état
         * @throws IllegalArgumentException au-delà de {@link #MAX_THRUSTERS} propulseurs
         */
        public static Vehicle of(float rpm, float load, int gear, int flags, float throttle, float brake, float steer,
                float handbrake, float[] ratios, float wet, MotorStates motors, float[] thrusters, float pitch,
                float roll, float yaw) {
            return of(rpm, load, gear, flags, throttle, brake, steer, handbrake, ratios, wet, motors, thrusters, pitch,
                    roll, yaw, 0f);
        }

        /**
         * Quantifie l'état d'un véhicule, le régime de l'arbre de ses propulseurs compris (A412).
         *
         * @param rpm régime, en tr/min
         * @param load charge du moteur, dans [0, 1]
         * @param gear rapport engagé, négatif en marche arrière
         * @param flags {@link #SHIFTING}, {@link #RUNNING}, {@link #DRIVER}, {@link #HELD} ; un autre bit est ignoré
         * @param throttle accélérateur, dans [0, 1]
         * @param brake frein, dans [0, 1]
         * @param steer direction, dans [-1, 1]
         * @param handbrake frein à main, dans [0, 1]
         * @param ratios le contenu de chaque réserve sur sa capacité, dans [0, 1], 4 au plus ; un rang absent vaut 0
         * @param wet le mouillé de la route sous le véhicule, dans [0, 1]
         * @param motors le régime et la puissance de chaque moteur électrique
         * @param thrusters le niveau signé de chaque propulseur, dans [-1, 1], {@link #MAX_THRUSTERS} au plus
         * @param pitch tangage, dans [-1, 1]
         * @param roll roulis, dans [-1, 1]
         * @param yaw lacet, dans [-1, 1]
         * @param shaftRpm le régime de l'arbre des propulseurs, en tr/min, négatif à l'envers ; à zéro, il ne coûte rien
         * @return son état
         * @throws IllegalArgumentException au-delà de {@link #MAX_THRUSTERS} propulseurs
         */
        public static Vehicle of(float rpm, float load, int gear, int flags, float throttle, float brake, float steer,
                float handbrake, float[] ratios, float wet, MotorStates motors, float[] thrusters, float pitch,
                float roll, float yaw, float shaftRpm) {
            if (thrusters.length > MAX_THRUSTERS) {
                throw new IllegalArgumentException(thrusters.length + " propulseurs, au-delà de " + MAX_THRUSTERS);
            }
            short steps = (short) bounded(rpm / RPM_STEP, -Short.MAX_VALUE, Short.MAX_VALUE);
            boolean turning = bounded(shaftRpm / RPM_STEP, -Short.MAX_VALUE, Short.MAX_VALUE) != 0;
            byte[] packed = Arrays.copyOf(new byte[] {
                (byte) (steps >> 8),
                (byte) steps,
                (byte) bounded(load * UNIT_STEPS, 0, 255),
                (byte) Math.max(Byte.MIN_VALUE, Math.min(Byte.MAX_VALUE, gear)),
                (byte) (flags & KNOWN_FLAGS),
                (byte) bounded(throttle * UNIT_STEPS, 0, 255),
                (byte) bounded(brake * UNIT_STEPS, 0, 255),
                (byte) bounded(steer * STEER_STEPS, -Byte.MAX_VALUE, Byte.MAX_VALUE),
                (byte) bounded(handbrake * UNIT_STEPS, 0, 255),
                ratioByte(ratios, 0),
                ratioByte(ratios, 1),
                ratioByte(ratios, 2),
                ratioByte(ratios, 3),
                (byte) bounded(wet * UNIT_STEPS, 0, 255),
            }, BYTES + thrusters.length + (turning ? SHAFT_BYTES : 0));
            for (int motor = 0; motor < MotorStates.COUNT; motor++) {
                putShort(packed, 14 + 4 * motor, motors.rpm(motor) / RPM_STEP);
                putShort(packed, 16 + 4 * motor, motors.power(motor) / POWER_STEP);
            }
            packed[FLIGHT_AT] = signedStep(pitch);
            packed[FLIGHT_AT + 1] = signedStep(roll);
            packed[FLIGHT_AT + 2] = signedStep(yaw);
            packed[BASE_BYTES] = (byte) (thrusters.length | (turning ? SHAFT : 0));
            if (turning) {
                putShort(packed, BYTES + thrusters.length, shaftRpm / RPM_STEP);
            }
            for (int rank = 0; rank < thrusters.length; rank++) {
                packed[BYTES + rank] = (byte) bounded(thrusters[rank] * THRUSTER_STEPS, -Byte.MAX_VALUE,
                        Byte.MAX_VALUE);
            }
            return new Vehicle(packed);
        }

        /**
         * {@return le niveau signé de chaque propulseur, sa poussée sur sa poussée maximale, dans [-1, 1], dans l'ordre de
         * la definition (ADR-204 D6)}
         */
        public float[] thrusters() {
            float[] levels = new float[packed[BASE_BYTES] & ~SHAFT & 0xFF];
            for (int rank = 0; rank < levels.length; rank++) {
                levels[rank] = packed[BYTES + rank] / THRUSTER_STEPS;
            }
            return levels;
        }

        /** {@return le régime de l'arbre des propulseurs, en tr/min, négatif à l'envers ; 0 arrêté ou sans arbre (A412)} */
        public float shaftRpm() {
            return (packed[BASE_BYTES] & SHAFT) == 0 ? 0f : shortAt(packed.length - SHAFT_BYTES) * RPM_STEP;
        }

        private static void putShort(byte[] packed, int at, float steps) {
            int value = bounded(steps, -Short.MAX_VALUE, Short.MAX_VALUE);
            packed[at] = (byte) (value >> 8);
            packed[at + 1] = (byte) value;
        }

        private float shortAt(int at) {
            return (short) ((packed[at] & 0xFF) << 8 | packed[at + 1] & 0xFF);
        }

        /** {@return le régime et la puissance de chaque moteur électrique (ADR-182 D5)} */
        public MotorStates motors() {
            return new MotorStates(shortAt(14) * RPM_STEP, shortAt(18) * RPM_STEP,
                    shortAt(22) * RPM_STEP, shortAt(26) * RPM_STEP, shortAt(16) * POWER_STEP,
                    shortAt(20) * POWER_STEP, shortAt(24) * POWER_STEP, shortAt(28) * POWER_STEP);
        }

        private static byte ratioByte(float[] ratios, int slot) {
            return (byte) bounded((slot < ratios.length ? ratios[slot] : 0f) * UNIT_STEPS, 0, 255);
        }

        private static int bounded(float steps, int low, int high) {
            if (!Float.isFinite(steps)) {
                return 0;
            }
            return Math.max(low, Math.min(high, Math.round(steps)));
        }

        /** {@return le régime, en tr/min} */
        public float rpm() {
            return (short) ((packed[0] & 0xFF) << 8 | packed[1] & 0xFF) * (float) RPM_STEP;
        }

        /** {@return la charge du moteur, dans [0, 1]} */
        public float load() {
            return (packed[2] & 0xFF) / UNIT_STEPS;
        }

        /** {@return le rapport engagé, négatif en marche arrière, 0 au point mort} */
        public int gear() {
            return packed[3];
        }

        /** {@return les drapeaux} */
        public int flags() {
            return packed[4] & 0xFF;
        }

        /**
         * {@return le même état, retenu ou non par le serveur (R-649, ADR-240 D10)}
         *
         * @param held vrai s'il l'est
         */
        public Vehicle held(boolean held) {
            int flags = held ? flags() | HELD : flags() & ~HELD;
            if (flags == flags()) {
                return this;
            }
            byte[] copy = packed.clone();
            copy[4] = (byte) flags;
            return new Vehicle(copy);
        }

        /** {@return l'accélérateur, dans [0, 1]} */
        public float throttle() {
            return (packed[5] & 0xFF) / UNIT_STEPS;
        }

        /** {@return le frein, dans [0, 1]} */
        public float brake() {
            return (packed[6] & 0xFF) / UNIT_STEPS;
        }

        /** {@return la direction, dans [-1, 1], positive à droite} */
        public float steer() {
            return packed[7] / STEER_STEPS;
        }

        /** {@return le frein à main, dans [0, 1]} */
        public float handbrake() {
            return (packed[8] & 0xFF) / UNIT_STEPS;
        }

        /** {@return le tangage que le conducteur commande, dans [-1, 1] (ADR-208 D3)} */
        public float pitch() {
            return packed[FLIGHT_AT] / STEER_STEPS;
        }

        /** {@return le roulis que le conducteur commande, dans [-1, 1] (ADR-208 D3)} */
        public float roll() {
            return packed[FLIGHT_AT + 1] / STEER_STEPS;
        }

        /** {@return le lacet que le conducteur commande, dans [-1, 1] (ADR-208 D3)} */
        public float yaw() {
            return packed[FLIGHT_AT + 2] / STEER_STEPS;
        }

        /** Une valeur de [-1, 1] au 1/127, bornée, zéro si elle n'est pas finie. */
        private static byte signedStep(float value) {
            return (byte) bounded(value * STEER_STEPS, -Byte.MAX_VALUE, Byte.MAX_VALUE);
        }

        /**
         * {@return le contenu de la réserve au rang {@code slot} sur sa capacité, dans [0, 1] ; 0 sans réserve à ce rang}
         *
         * @param slot le rang de la réserve, de 0 à 3
         */
        public float storeRatio(int slot) {
            return slot >= 0 && slot < 4 ? (packed[9 + slot] & 0xFF) / UNIT_STEPS : 0f;
        }

        /** {@return le mouillé de la route sous le véhicule, dans [0, 1] (ADR-176 D5)} */
        public float wet() {
            return (packed[13] & 0xFF) / UNIT_STEPS;
        }

        /** {@return les valeurs, copie} */
        @Override
        public byte[] packed() {
            return packed.clone();
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Vehicle vehicle && Arrays.equals(packed, vehicle.packed);
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(packed);
        }

        @Override
        public String toString() {
            return "Vehicle[packed=" + Arrays.toString(packed) + "]";
        }
    }

    /**
     * Les variables de contenu d'une assembly (ADR-163 D2), telles qu'un joueur les reçoit : celles que le masque
     * désigne, chacune en {@code f32} — un booléen ou un entier de moins de 2<sup>24</sup> y tient exactement. Le
     * serveur ne met dans le masque que les variables que ce joueur doit recevoir ({@code replicate}).
     *
     * @param count nombre de variables de la definition, au plus {@link #MAX_VARIABLES}
     * @param mask les variables présentes, un bit par rang
     * @param values la valeur de chaque variable, 0 pour une absente ou par siège ; copie
     * @param seats pour chaque variable par siège présente, la valeur de chaque siège ; {@code null} pour les autres
     *     (ADR-174 D2, descripteur 11) ; copie
     */
    public record VariableValues(int count, long mask, float[] values, float[][] seats) {

        /** Variables d'une definition, au plus (ADR-163 D2). */
        public static final int MAX_VARIABLES = 64;

        /** Sièges d'une variable par siège, au plus : ceux d'une definition (ADR-158). */
        public static final int MAX_SEATS = 16;

        /** Aucune variable. */
        public static final VariableValues NONE = new VariableValues(0, 0L, new float[0]);

        /**
         * Des variables toutes de l'assembly.
         *
         * @param count nombre de variables de la definition
         * @param mask les variables présentes, un bit par rang
         * @param values la valeur de chaque variable, 0 pour une absente
         */
        public VariableValues(int count, long mask, float[] values) {
            this(count, mask, values, new float[count][]);
        }

        /** Copie les valeurs, et refuse un nombre, un masque ou une valeur incohérents. */
        public VariableValues {
            if (count < 0 || count > MAX_VARIABLES || values.length != count || seats.length != count) {
                throw new IllegalArgumentException(values.length + " valeurs pour " + count + " variables");
            }
            if (count < 64 && mask >>> count != 0) {
                throw new IllegalArgumentException("bits de variables au-delà de la dernière");
            }
            float[][] copied = new float[count][];
            for (int i = 0; i < count; i++) {
                boolean present = (mask >>> i & 1L) != 0;
                if (!Float.isFinite(values[i]) || (!present && Float.floatToRawIntBits(values[i]) != 0)) {
                    throw new IllegalArgumentException("variable " + i + " : valeur " + values[i]);
                }
                if (seats[i] == null) {
                    continue;
                }
                if (!present || seats[i].length > MAX_SEATS || Float.floatToRawIntBits(values[i]) != 0) {
                    throw new IllegalArgumentException("variable " + i + " : sièges incohérents");
                }
                for (float seat : seats[i]) {
                    if (!Float.isFinite(seat)) {
                        throw new IllegalArgumentException("variable " + i + " : valeur de siège " + seat);
                    }
                }
                copied[i] = seats[i].clone();
            }
            values = values.clone();
            seats = copied;
        }

        /**
         * {@return les variables d'une assembly, toutes présentes}
         *
         * @param values la valeur de chacune, dans l'ordre de la definition
         */
        public static VariableValues of(double[] values) {
            return of(values, new double[values.length][]);
        }

        /**
         * {@return les variables d'une assembly, toutes présentes : une valeur par variable de l'assembly, une par siège
         * pour une variable par siège (ADR-174 D2)}
         *
         * @param values la valeur de chacune, dans l'ordre de la definition ; ignorée pour une variable par siège
         * @param seats pour chacune, la valeur de chaque siège, ou {@code null} pour une variable de l'assembly
         */
        public static VariableValues of(double[] values, double[][] seats) {
            float[] floats = new float[values.length];
            float[][] bySeat = new float[values.length][];
            long mask = 0L;
            for (int i = 0; i < values.length; i++) {
                if (seats[i] != null) {
                    bySeat[i] = new float[seats[i].length];
                    for (int seat = 0; seat < seats[i].length; seat++) {
                        bySeat[i][seat] = (float) seats[i][seat];
                    }
                } else {
                    floats[i] = (float) values[i];
                }
                mask |= 1L << i;
            }
            return new VariableValues(values.length, mask, floats, bySeat);
        }

        /**
         * {@return ces variables, réduites à celles du masque}
         *
         * @param keep les variables à garder, un bit par rang
         */
        public VariableValues only(long keep) {
            long kept = mask & keep;
            if (kept == mask) {
                return this;
            }
            float[] filtered = new float[count];
            float[][] filteredSeats = new float[count][];
            for (int i = 0; i < count; i++) {
                if ((kept >>> i & 1L) != 0) {
                    filtered[i] = values[i];
                    filteredSeats[i] = seats[i];
                }
            }
            return new VariableValues(count, kept, filtered, filteredSeats);
        }

        /**
         * {@return vrai si cette variable est présente}
         *
         * @param index son rang
         */
        public boolean has(int index) {
            return index >= 0 && index < count && (mask >>> index & 1L) != 0;
        }

        /**
         * {@return vrai si cette variable est présente, avec une valeur par siège (ADR-174 D2)}
         *
         * @param index son rang
         */
        public boolean perSeat(int index) {
            return has(index) && seats[index] != null;
        }

        /**
         * {@return la valeur d'une variable présente de l'assembly, 0 sinon}
         *
         * @param index son rang
         */
        public float value(int index) {
            return has(index) ? values[index] : 0f;
        }

        /**
         * {@return la valeur d'une variable par siège présente à ce siège ; NaN si elle est absente, pas par siège, ou
         * le siège hors des siens (ADR-174 D2)}
         *
         * @param index son rang
         * @param seat le rang du siège
         */
        public float seatValue(int index, int seat) {
            return perSeat(index) && seat >= 0 && seat < seats[index].length ? seats[index][seat] : Float.NaN;
        }

        /** {@return les valeurs, copie} */
        @Override
        public float[] values() {
            return values.clone();
        }

        /** {@return la valeur de chaque siège de chaque variable par siège, {@code null} pour les autres ; copie} */
        @Override
        public float[][] seats() {
            float[][] copy = new float[count][];
            for (int i = 0; i < count; i++) {
                copy[i] = seats[i] == null ? null : seats[i].clone();
            }
            return copy;
        }

        /** {@return le nombre de variables présentes} */
        public int present() {
            return Long.bitCount(mask);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof VariableValues that && count == that.count && mask == that.mask
                    && Arrays.equals(values, that.values) && Arrays.deepEquals(seats, that.seats);
        }

        @Override
        public int hashCode() {
            return 31 * (31 * (31 * count + Long.hashCode(mask)) + Arrays.hashCode(values)) + Arrays.deepHashCode(seats);
        }

        @Override
        public String toString() {
            return "VariableValues[count=" + count + ", mask=" + Long.toBinaryString(mask) + ", values="
                    + Arrays.toString(values) + ", seats=" + Arrays.deepToString(seats) + "]";
        }
    }

    /**
     * Les modificateurs posés sur les paramètres d'une assembly (ADR-167 D8), tels que les snapshots les portent :
     * dans l'ordre de leur pose, actifs ou non, chacun avec son origine, et le tick du serveur où cette liste a pris
     * effet. Le client les rejoue sur la definition qu'il a reçue et compose les mêmes valeurs, au bit près : aucune
     * valeur effective ne voyage.
     *
     * <p>Les contrôleurs de véhicule que l'API a attachés à l'instance l'accompagnent (D8, D9) : le client en tire les
     * paramètres de leurs mods (Q6), et la prédiction les appellera.
     *
     * @param tick le tick du serveur où la liste a pris effet — celui du premier pas simulé avec elle —, 0 pour une
     *     assembly jamais réglée
     * @param posed les modificateurs, dans l'ordre de leur pose ; copie
     * @param controllers les contrôleurs attachés par l'API, dans l'ordre de l'attache ; copie
     */
    public record Modifiers(long tick, List<Posed> posed, List<String> controllers) {

        /** Modificateurs posés sur une assembly, au plus, actifs ou non (ADR-167 D3). */
        public static final int MAX_MODIFIERS = 64;

        /** Contrôleurs d'une assembly, au plus (ADR-167 D3). */
        public static final int MAX_CONTROLLERS = 8;

        /** La forme de l'identifiant d'un contrôleur. */
        private static final java.util.regex.Pattern CONTROLLER = java.util.regex.Pattern.compile(
                "[a-z0-9_.-]+:[a-z0-9/._-]+");

        /** Aucun modificateur : une assembly jamais réglée. */
        public static final Modifiers NONE = new Modifiers(0L, List.of(), List.of());

        /**
         * Des modificateurs sans contrôleur attaché.
         *
         * @param tick le tick d'effet
         * @param posed les modificateurs, dans l'ordre de leur pose
         */
        public Modifiers(long tick, List<Posed> posed) {
            this(tick, posed, List.of());
        }

        /**
         * Copie les listes ; refuse un tick négatif, une liste trop longue, une cause posée deux fois sur un paramètre,
         * un contrôleur mal formé, de plus de {@link Modifier#MAX_LENGTH} caractères ou nommé deux fois.
         */
        public Modifiers {
            if (controllers.size() > MAX_CONTROLLERS) {
                throw new IllegalArgumentException(controllers.size() + " contrôleurs, au-delà de " + MAX_CONTROLLERS);
            }
            if (new HashSet<>(controllers).size() != controllers.size()) {
                throw new IllegalArgumentException("contrôleur attaché deux fois : " + controllers);
            }
            for (String controller : controllers) {
                if (controller.length() > Modifier.MAX_LENGTH || !CONTROLLER.matcher(controller).matches()) {
                    throw new IllegalArgumentException("contrôleur « " + controller + " » mal formé");
                }
            }
            controllers = List.copyOf(controllers);
            if (tick < 0) {
                throw new IllegalArgumentException("tick d'effet " + tick);
            }
            if (posed.size() > MAX_MODIFIERS) {
                throw new IllegalArgumentException(posed.size() + " modificateurs, au-delà de " + MAX_MODIFIERS);
            }
            Set<List<String>> seen = new HashSet<>();
            for (Posed one : posed) {
                Modifier modifier = one.modifier();
                if (!seen.add(List.of(modifier.cause(), modifier.parameter()))) {
                    throw new IllegalArgumentException("cause « " + modifier.cause() + " » posée deux fois sur « "
                            + modifier.parameter() + " »");
                }
            }
            posed = List.copyOf(posed);
        }
    }

    /**
     * Un modificateur posé, et d'où il vient (ADR-167 D10).
     *
     * @param modifier le modificateur
     * @param origin d'où il vient : {@link #API}, {@link #COMMAND} ou {@link #SAVE}
     */
    public record Posed(Modifier modifier, int origin) {

        /** Posé par l'API. */
        public static final int API = 0;

        /** Posé par {@code /axion params}. */
        public static final int COMMAND = 1;

        /** Relu de la sauvegarde. */
        public static final int SAVE = 2;

        /** Le nombre d'origines. */
        public static final int ORIGINS = 3;

        /** Refuse un modificateur absent ou une origine inconnue. */
        public Posed {
            Objects.requireNonNull(modifier, "modifier");
            if (origin < 0 || origin >= ORIGINS) {
                throw new IllegalArgumentException("origine " + origin + " d'un modificateur");
            }
        }
    }

    /**
     * Refuse une vitesse, des corps, des joints, une animation, des roues, un véhicule ou des modificateurs absents, et
     * des corps trop nombreux ou en double.
     */
    public AssemblyState {
        if (velocity == null) {
            throw new IllegalArgumentException("vitesse absente");
        }
        if (bodies == null || joints == null || animation == null || wheels == null || vehicle == null
                || variables == null || parameters == null || links == null || nodes == null || sensors == null
                || carried == null || azimuths == null) {
            throw new IllegalArgumentException("corps, joints, animation, roues, véhicule, variables, modificateurs,"
                    + " attaches, nodes, capteurs, entités portées ou azimuts absents");
        }
        if (bodies.size() > MAX_BODIES) {
            throw new IllegalArgumentException(bodies.size() + " corps secondaires, au-delà de " + MAX_BODIES);
        }
        Set<Integer> bodyNodes = new HashSet<>();
        for (Body body : bodies) {
            if (!bodyNodes.add(body.node())) {
                throw new IllegalArgumentException("node " + body.node() + " de deux corps");
            }
        }
        bodies = List.copyOf(bodies);
    }

    /**
     * L'état d'une assembly à un seul corps, sans joint.
     *
     * @param x position x, au 1/1024 de bloc
     * @param y position y, au 1/1024 de bloc
     * @param z position z, au 1/1024 de bloc
     * @param rotation rotation « smallest three »
     * @param velocity vitesses quantifiées
     * @param bounds emprise relative à la position, ou {@code null}
     * @param sleeping le corps dort
     */
    public AssemblyState(long x, long y, long z, long rotation, Velocity velocity, Bounds bounds, boolean sleeping) {
        this(x, y, z, rotation, velocity, bounds, sleeping, List.of(), JointBits.NONE, AnimationLayers.NONE, Wheels.NONE,
                Vehicle.NONE, VariableValues.NONE);
    }

    /**
     * L'état d'une assembly sans animation.
     *
     * @param x position x, au 1/1024 de bloc
     * @param y position y, au 1/1024 de bloc
     * @param z position z, au 1/1024 de bloc
     * @param rotation rotation « smallest three »
     * @param velocity vitesses quantifiées
     * @param bounds emprise relative à la position, ou {@code null}
     * @param sleeping le corps dort
     * @param bodies les corps autres que le corps racine
     * @param joints l'état de chaque joint
     */
    public AssemblyState(long x, long y, long z, long rotation, Velocity velocity, Bounds bounds, boolean sleeping,
            List<Body> bodies, JointBits joints) {
        this(x, y, z, rotation, velocity, bounds, sleeping, bodies, joints, AnimationLayers.NONE, Wheels.NONE,
                Vehicle.NONE, VariableValues.NONE);
    }

    /**
     * L'état d'une assembly sans roues.
     *
     * @param x position x, au 1/1024 de bloc
     * @param y position y, au 1/1024 de bloc
     * @param z position z, au 1/1024 de bloc
     * @param rotation rotation « smallest three »
     * @param velocity vitesses quantifiées
     * @param bounds emprise relative à la position, ou {@code null}
     * @param sleeping le corps dort
     * @param bodies les corps autres que le corps racine
     * @param joints l'état de chaque joint
     * @param animation l'état d'animation
     */
    public AssemblyState(long x, long y, long z, long rotation, Velocity velocity, Bounds bounds, boolean sleeping,
            List<Body> bodies, JointBits joints, AnimationLayers animation) {
        this(x, y, z, rotation, velocity, bounds, sleeping, bodies, joints, animation, Wheels.NONE, Vehicle.NONE,
                VariableValues.NONE);
    }

    /**
     * L'état d'une assembly qui n'est pas un véhicule.
     *
     * @param x position x, au 1/1024 de bloc
     * @param y position y, au 1/1024 de bloc
     * @param z position z, au 1/1024 de bloc
     * @param rotation rotation « smallest three »
     * @param velocity vitesses quantifiées
     * @param bounds emprise relative à la position, ou {@code null}
     * @param sleeping le corps dort
     * @param bodies les corps autres que le corps racine
     * @param joints l'état de chaque joint
     * @param animation l'état d'animation
     * @param wheels l'état de chaque roue
     */
    public AssemblyState(long x, long y, long z, long rotation, Velocity velocity, Bounds bounds, boolean sleeping,
            List<Body> bodies, JointBits joints, AnimationLayers animation, Wheels wheels) {
        this(x, y, z, rotation, velocity, bounds, sleeping, bodies, joints, animation, wheels, Vehicle.NONE,
                VariableValues.NONE);
    }

    /**
     * L'état d'une assembly sans variables de contenu.
     *
     * @param x position x, au 1/1024 de bloc
     * @param y position y, au 1/1024 de bloc
     * @param z position z, au 1/1024 de bloc
     * @param rotation rotation « smallest three »
     * @param velocity vitesses quantifiées
     * @param bounds emprise relative à la position, ou {@code null}
     * @param sleeping le corps dort
     * @param bodies les corps autres que le corps racine
     * @param joints l'état de chaque joint
     * @param animation l'état d'animation
     * @param wheels l'état de chaque roue
     * @param vehicle l'état du véhicule
     */
    public AssemblyState(long x, long y, long z, long rotation, Velocity velocity, Bounds bounds, boolean sleeping,
            List<Body> bodies, JointBits joints, AnimationLayers animation, Wheels wheels, Vehicle vehicle) {
        this(x, y, z, rotation, velocity, bounds, sleeping, bodies, joints, animation, wheels, vehicle,
                VariableValues.NONE);
    }

    /**
     * L'état d'une assembly jamais réglée.
     *
     * @param x position x, au 1/1024 de bloc
     * @param y position y, au 1/1024 de bloc
     * @param z position z, au 1/1024 de bloc
     * @param rotation rotation « smallest three »
     * @param velocity vitesses quantifiées
     * @param bounds emprise relative à la position, ou {@code null}
     * @param sleeping le corps dort
     * @param bodies les corps autres que le corps racine
     * @param joints l'état de chaque joint
     * @param animation l'état d'animation
     * @param wheels l'état de chaque roue
     * @param vehicle l'état du véhicule
     * @param variables les variables de contenu
     */
    public AssemblyState(long x, long y, long z, long rotation, Velocity velocity, Bounds bounds, boolean sleeping,
            List<Body> bodies, JointBits joints, AnimationLayers animation, Wheels wheels, Vehicle vehicle,
            VariableValues variables) {
        this(x, y, z, rotation, velocity, bounds, sleeping, bodies, joints, animation, wheels, vehicle, variables,
                Modifiers.NONE);
    }

    /**
     * L'état d'une assembly qui n'a posé aucune attache.
     *
     * @param x position x, au 1/1024 de bloc
     * @param y position y, au 1/1024 de bloc
     * @param z position z, au 1/1024 de bloc
     * @param rotation rotation « smallest three »
     * @param velocity vitesses quantifiées
     * @param bounds emprise relative à la position, ou {@code null}
     * @param sleeping le corps dort
     * @param bodies les corps autres que le corps racine
     * @param joints l'état de chaque joint
     * @param animation l'état d'animation
     * @param wheels l'état de chaque roue
     * @param vehicle l'état du véhicule
     * @param variables les variables de contenu
     * @param parameters les modificateurs posés
     */
    public AssemblyState(long x, long y, long z, long rotation, Velocity velocity, Bounds bounds, boolean sleeping,
            List<Body> bodies, JointBits joints, AnimationLayers animation, Wheels wheels, Vehicle vehicle,
            VariableValues variables, Modifiers parameters) {
        this(x, y, z, rotation, velocity, bounds, sleeping, bodies, joints, animation, wheels, vehicle, variables,
                parameters, Links.NONE);
    }

    /**
     * L'état d'une assembly dont aucune action n'a changé de node.
     *
     * @param x position x, au 1/1024 de bloc
     * @param y position y, au 1/1024 de bloc
     * @param z position z, au 1/1024 de bloc
     * @param rotation rotation « smallest three »
     * @param velocity vitesses quantifiées
     * @param bounds emprise relative à la position, ou {@code null}
     * @param sleeping le corps dort
     * @param bodies les corps autres que le corps racine
     * @param joints l'état de chaque joint
     * @param animation l'état d'animation
     * @param wheels l'état de chaque roue
     * @param vehicle l'état du véhicule
     * @param variables les variables de contenu
     * @param parameters les modificateurs posés
     * @param links les attaches vivantes
     */
    public AssemblyState(long x, long y, long z, long rotation, Velocity velocity, Bounds bounds, boolean sleeping,
            List<Body> bodies, JointBits joints, AnimationLayers animation, Wheels wheels, Vehicle vehicle,
            VariableValues variables, Modifiers parameters, Links links) {
        this(x, y, z, rotation, velocity, bounds, sleeping, bodies, joints, animation, wheels, vehicle, variables,
                parameters, links, NodeStates.NONE);
    }

    /**
     * @param attached les attaches vivantes qu'elle a posées
     * @return cet état, avec ces attaches
     */
    public AssemblyState withLinks(Links attached) {
        return new AssemblyState(x, y, z, rotation, velocity, bounds, sleeping, bodies, joints, animation, wheels,
                vehicle, variables, parameters, attached, nodes, sensors, carried, readings, azimuths);
    }

    /**
     * Les attaches vivantes qu'une assembly a posées (ADR-171 D7, descripteur 8) : ce que le client dessine — les cordes —
     * et ce que lisent les sources {@code attach.*} et {@code socket.*}. Rangées par socket ; au plus
     * {@link #MAX}.
     *
     * @param links les attaches ; copie
     */
    public record Links(List<Link> links) {

        /** Attaches d'une assembly, au plus : ses sockets (ADR-171 D2). */
        public static final int MAX = 32;

        /** Aucune attache. */
        public static final Links NONE = new Links(List.of());

        /** Copie la liste. */
        public Links {
            links = List.copyOf(links);
        }
    }

    /**
     * Une attache, telle qu'elle part aux joueurs. Longueur et écart au millième de bloc, tension au newton : un
     * changement plus fin ne renvoie rien.
     *
     * @param socket rang de son socket dans la table de l'assembly
     * @param kind rang de son type (rigid, hitch, rope, winch, magnet)
     * @param other identifiant réseau de l'autre assembly, {@code -1} pour un ancrage au monde
     * @param otherSocket rang du socket de l'autre, {@code -1} pour un ancrage
     * @param anchorX point d'ancrage absolu, x ; 0 entre deux assemblies
     * @param anchorY y
     * @param anchorZ z
     * @param length longueur de la corde, au millième de bloc ; 0 sinon
     * @param distance écart entre les deux ancrages, au millième de bloc
     * @param tension force transmise, en newtons
     * @param setting ses réglages en pleine précision, pour que le client recrée le même joint (ADR-171 Q8,
     *     descripteur 8)
     */
    public record Link(int socket, int kind, int other, int otherSocket, double anchorX, double anchorY,
            double anchorZ, int length, int distance, int tension, Setting setting) {

        /** {@return vrai pour un ancrage au monde} */
        public boolean anchored() {
            return other < 0;
        }
    }

    /**
     * Les réglages d'une attache, ceux de sa commande {@code ATTACH} (ADR-171 Q8) : le client prédit les recrée à
     * l'identique — le même identifiant, qui fixe l'ordre des attaches (D6), les mêmes seuils, le même cône, la même
     * longueur. Une attache posée par l'API, aux réglages forcés, est donc prédite juste.
     *
     * @param id identifiant de l'attache au serveur
     * @param maxForce seuil de rupture en force, en newtons ; infini sans seuil
     * @param maxTorque seuil de rupture en couple, en N·m ; infini sans seuil
     * @param cone demi-angle d'une rotule, en radians
     * @param length longueur courante d'une corde ou d'un treuil, en blocs ; 0 sinon
     * @param minLength plus courte longueur d'un treuil, en blocs
     * @param maxLength plus longue longueur d'un treuil, en blocs
     * @param speed vitesse d'un treuil, en blocs par seconde
     */
    public record Setting(int id, float maxForce, float maxTorque, float cone, float length, float minLength,
            float maxLength, float speed) {

        /** Aucun réglage connu. */
        public static final Setting NONE = new Setting(0, 0f, 0f, 0f, 0f, 0f, 0f, 0f);
    }

    /**
     * @param otherBodies les corps autres que le corps racine, en poses relatives
     * @param jointBits l'état de chaque joint
     * @return cet état, avec ces corps et ces joints
     */
    public AssemblyState with(List<Body> otherBodies, JointBits jointBits) {
        return new AssemblyState(x, y, z, rotation, velocity, bounds, sleeping, otherBodies, jointBits, animation,
                wheels, vehicle, variables, parameters, links, nodes, sensors, carried, readings, azimuths);
    }

    /**
     * @param layers l'état d'animation
     * @return cet état, avec cette animation
     */
    public AssemblyState withAnimation(AnimationLayers layers) {
        return new AssemblyState(x, y, z, rotation, velocity, bounds, sleeping, bodies, joints, layers, wheels, vehicle,
                variables, parameters, links, nodes, sensors, carried, readings, azimuths);
    }

    /**
     * @param states l'état des roues
     * @return cet état, avec ces roues
     */
    public AssemblyState withWheels(Wheels states) {
        return new AssemblyState(x, y, z, rotation, velocity, bounds, sleeping, bodies, joints, animation, states,
                vehicle, variables, parameters, links, nodes, sensors, carried, readings, azimuths);
    }

    /**
     * @param state l'état du véhicule
     * @return cet état, avec ce véhicule
     */
    public AssemblyState withVehicle(Vehicle state) {
        return new AssemblyState(x, y, z, rotation, velocity, bounds, sleeping, bodies, joints, animation, wheels,
                state, variables, parameters, links, nodes, sensors, carried, readings, azimuths);
    }

    /**
     * @param values les variables de contenu
     * @return cet état, avec ces variables
     */
    public AssemblyState withVariables(VariableValues values) {
        return new AssemblyState(x, y, z, rotation, velocity, bounds, sleeping, bodies, joints, animation, wheels,
                vehicle, values, parameters, links, nodes, sensors, carried, readings, azimuths);
    }

    /**
     * @param states l'état des nodes que ses actions ont changé (ADR-174 D3)
     * @return cet état, avec ces nodes
     */
    public AssemblyState withNodes(NodeStates states) {
        return new AssemblyState(x, y, z, rotation, velocity, bounds, sleeping, bodies, joints, animation, wheels,
                vehicle, variables, parameters, links, states, sensors, carried, readings, azimuths);
    }

    /**
     * @param counts ce que compte chaque capteur déclaré (ADR-174 D5)
     * @return cet état, avec ces comptes
     */
    public AssemblyState withSensors(SensorCounts counts) {
        return new AssemblyState(x, y, z, rotation, velocity, bounds, sleeping, bodies, joints, animation, wheels,
                vehicle, variables, parameters, links, nodes, counts, carried, readings, azimuths);
    }

    /**
     * Un état sans capteur compté.
     *
     * @param x position x
     * @param y position y
     * @param z position z
     * @param rotation rotation
     * @param velocity vitesses
     * @param bounds emprise
     * @param sleeping le corps dort
     * @param bodies corps secondaires
     * @param joints bits des joints
     * @param animation état d'animation
     * @param wheels état des roues
     * @param vehicle état du véhicule
     * @param variables variables de contenu
     * @param parameters modificateurs posés
     * @param links attaches vivantes
     * @param nodes état des nodes
     */
    public AssemblyState(long x, long y, long z, long rotation, Velocity velocity, Bounds bounds, boolean sleeping,
            List<Body> bodies, JointBits joints, AnimationLayers animation, Wheels wheels, Vehicle vehicle,
            VariableValues variables, Modifiers parameters, Links links, NodeStates nodes) {
        this(x, y, z, rotation, velocity, bounds, sleeping, bodies, joints, animation, wheels, vehicle, variables,
                parameters, links, nodes, SensorCounts.NONE);
    }


    /**
     * @param riders les entités qu'elle porte (ADR-184 D1)
     * @return cet état, avec ces entités portées
     */
    public AssemblyState withCarried(Carried riders) {
        return new AssemblyState(x, y, z, rotation, velocity, bounds, sleeping, bodies, joints, animation, wheels,
                vehicle, variables, parameters, links, nodes, sensors, riders, readings, azimuths);
    }

    /**
     * Un état sans entité portée.
     *
     * @param x position x
     * @param y position y
     * @param z position z
     * @param rotation rotation
     * @param velocity vitesses
     * @param bounds emprise
     * @param sleeping le corps dort
     * @param bodies corps secondaires
     * @param joints bits des joints
     * @param animation état d'animation
     * @param wheels état des roues
     * @param vehicle état du véhicule
     * @param variables variables de contenu
     * @param parameters modificateurs posés
     * @param links attaches vivantes
     * @param nodes état des nodes
     * @param sensors comptes des capteurs
     */
    public AssemblyState(long x, long y, long z, long rotation, Velocity velocity, Bounds bounds, boolean sleeping,
            List<Body> bodies, JointBits joints, AnimationLayers animation, Wheels wheels, Vehicle vehicle,
            VariableValues variables, Modifiers parameters, Links links, NodeStates nodes, SensorCounts sensors) {
        this(x, y, z, rotation, velocity, bounds, sleeping, bodies, joints, animation, wheels, vehicle, variables,
                parameters, links, nodes, sensors, Carried.NONE);
    }

    /**
     * @param modifiers les modificateurs posés sur ses paramètres
     * @return cet état, avec ces modificateurs
     */
    public AssemblyState withParameters(Modifiers modifiers) {
        return new AssemblyState(x, y, z, rotation, velocity, bounds, sleeping, bodies, joints, animation, wheels,
                vehicle, variables, modifiers, links, nodes, sensors, carried, readings, azimuths);
    }

    /**
     * Quantifie l'état d'un corps.
     *
     * @param position position monde {@code [x, y, z]}, en blocs
     * @param rotation quaternion {@code [x, y, z, w]}
     * @param linear vitesse linéaire {@code [x, y, z]}, en m/s
     * @param angular vitesse angulaire {@code [x, y, z]}, en rad/s
     * @param boundsMin coin minimal de l'emprise, relatif à la position, ou {@code null}
     * @param boundsMax coin maximal de l'emprise, relatif à la position, ou {@code null}
     * @param sleeping le corps dort
     * @return l'état quantifié
     * @throws IllegalArgumentException si la position n'est pas finie : elle ne se quantifie pas
     */
    public static AssemblyState of(
            double[] position,
            float[] rotation,
            float[] linear,
            float[] angular,
            float[] boundsMin,
            float[] boundsMax,
            boolean sleeping) {
        for (double coordinate : position) {
            if (!Double.isFinite(coordinate)) {
                throw new IllegalArgumentException("position non finie");
            }
        }
        Velocity velocity = new Velocity(
                Quantization.linear(linear[0]), Quantization.linear(linear[1]), Quantization.linear(linear[2]),
                Quantization.angular(angular[0]), Quantization.angular(angular[1]), Quantization.angular(angular[2]));
        if (Float.isFinite(linear[0]) && Float.isFinite(linear[1]) && Float.isFinite(linear[2])
                && Quantization.beyondLinearScale(linear)) {
            // ADR-211 D7 : au-delà de la pleine échelle des pas, la vitesse garde ses composantes entières.
            velocity = velocity.withWide(linear);
        }
        Bounds bounds = boundsMin == null || boundsMax == null ? null : new Bounds(
                Quantization.boundsMin(boundsMin[0]), Quantization.boundsMin(boundsMin[1]),
                Quantization.boundsMin(boundsMin[2]), Quantization.boundsMax(boundsMax[0]),
                Quantization.boundsMax(boundsMax[1]), Quantization.boundsMax(boundsMax[2]));
        return new AssemblyState(
                Quantization.position(position[0]),
                Quantization.position(position[1]),
                Quantization.position(position[2]),
                SmallestThree.encode(rotation[0], rotation[1], rotation[2], rotation[3]),
                velocity,
                bounds,
                sleeping);
    }

    /** {@return la position monde, en blocs} */
    public double[] positionBlocks() {
        return new double[] {Quantization.position(x), Quantization.position(y), Quantization.position(z)};
    }

    /** {@return le quaternion {@code (x, y, z, w)}} */
    public float[] quaternion() {
        return SmallestThree.decode(rotation);
    }

    /** {@return la vitesse linéaire, en m/s} */
    public float[] linearVelocity() {
        return velocity.linear();
    }

    /** {@return la vitesse angulaire, en rad/s} */
    public float[] angularVelocity() {
        return new float[] {
            Quantization.angular(velocity.ax()), Quantization.angular(velocity.ay()), Quantization.angular(velocity.az()),
        };
    }

    /** {@return le coin minimal de l'emprise, relatif à la position, ou {@code null}} */
    public float[] boundsMin() {
        return bounds == null ? null : new float[] {
            Quantization.bounds(bounds.minX()), Quantization.bounds(bounds.minY()), Quantization.bounds(bounds.minZ()),
        };
    }

    /** {@return le coin maximal de l'emprise, relatif à la position, ou {@code null}} */
    public float[] boundsMax() {
        return bounds == null ? null : new float[] {
            Quantization.bounds(bounds.maxX()), Quantization.bounds(bounds.maxY()), Quantization.bounds(bounds.maxZ()),
        };
    }
}
