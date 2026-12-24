package dev.axion.forge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import org.joml.Quaternionf;

/**
 * L'état d'une assembly que son NBT garde au schéma 3 (PARTIE 22.2, ADR-153 D2) : ce qui ne se dérive
 * pas (R-1700) — transformation et vitesses de chacun de ses corps, sommeil, état de chacun de ses joints, la position
 * de leur moteur commandé comprise (schéma 8, ADR-216 D4).
 *
 * @param position position monde du corps racine, en blocs
 * @param rotation orientation du corps racine, quaternion {@code (x, y, z, w)}
 * @param linear vitesse linéaire monde du corps racine, en m/s
 * @param angular vitesse angulaire monde du corps racine, en rad/s
 * @param sleeping l'assembly dort
 * @param bodies les corps autres que le corps racine
 * @param joints les joints, dans l'ordre de la definition
 * @param walk la marche de ses pattes (schéma 9, ADR-219 D8), {@code null} sans pattes ou sans état connu
 */
record PersistedState(
        double[] position,
        float[] rotation,
        float[] linear,
        float[] angular,
        boolean sleeping,
        List<Body> bodies,
        List<Joint> joints,
        WalkState walk) {

    /** Un état sans marche : une assembly sans pattes, ou un NBT d'avant le schéma 9. */
    PersistedState(double[] position, float[] rotation, float[] linear, float[] angular, boolean sleeping,
            List<Body> bodies, List<Joint> joints) {
        this(position, rotation, linear, angular, sleeping, bodies, joints, null);
    }

    /** Position monde du corps racine : trois doubles. */
    static final String POSITION = "axion:pos";

    /** Vitesse linéaire du corps racine : trois flottants. */
    static final String LINEAR = "axion:lvel";

    /** Vitesse angulaire du corps racine : trois flottants. */
    static final String ANGULAR = "axion:avel";

    /** Drapeaux de l'assembly : un entier. */
    static final String FLAGS = "axion:flags";

    /** Corps autres que le corps racine : {@link Body#BYTES} octets chacun. */
    static final String BODIES = "axion:bodies";

    /** Joints : {@link Joint#BYTES} octets chacun. */
    static final String JOINTS = "axion:joints";

    /**
     * Le nom du node racine de chaque corps de {@link #BODIES}, dans le même ordre (schéma 6, ADR-175 D1) : ce qui
     * rapproche un corps de celui de la definition, quel que soit l'index de son node.
     */
    static final String BODY_NAMES = "axion:body_names";

    /** Le nom de chaque joint de {@link #JOINTS}, dans le même ordre (schéma 6, ADR-175 D1). */
    static final String JOINT_NAMES = "axion:joint_names";

    /**
     * La position du moteur commandé de chaque joint de {@link #JOINTS}, un {@code f32} chacun, {@code NaN} sans
     * (schéma 8, ADR-216 D4) ; absente tant qu'aucun joint n'en a.
     */
    static final String JOINT_MOTORS = "axion:joint_motors";

    /**
     * L'état de marche d'un marcheur : {@link WalkState#WALKER_BYTES} octets, puis {@link WalkState#LEG_BYTES} par patte
     * (schéma 9, ADR-219 D8) ; absente sans pattes.
     */
    static final String LEGS = "axion:legs";

    /** Le nom de chaque patte de {@link #LEGS}, dans le même ordre (schéma 9). */
    static final String LEG_NAMES = "axion:leg_names";

    /** Le nom de l'allure en cours (schéma 9) ; absente sans allure tenue. */
    static final String LEG_GAIT = "axion:leg_gait";

    /** Drapeau de {@link #FLAGS} : l'assembly dort. */
    static final int SLEEPING = 1;

    /**
     * Drapeau de {@link #FLAGS} : le moteur de son véhicule tournait (ADR-198 D1). Il ne fait pas partie de l'état
     * lu ici : {@link #write} le laisse en place, et l'entité le pose par {@link #putEngineRunning}. Les autres bits sont
     * réservés.
     */
    static final int ENGINE_RUNNING = 2;

    /**
     * Un corps autre que le corps racine : son node racine, sa position monde, son orientation et ses
     * vitesses monde.
     *
     * @param node node racine du corps dans l'asset, à l'écriture
     * @param name le nom de ce node (ADR-175 D1), {@code null} pour un état de schéma 5, qui n'en avait pas
     * @param x position monde, en blocs
     * @param y idem
     * @param z idem
     * @param rotation orientation, quaternion {@code (x, y, z, w)}
     * @param linear vitesse linéaire, en m/s
     * @param angular vitesse angulaire, en rad/s
     */
    record Body(int node, String name, double x, double y, double z, float[] rotation, float[] linear,
            float[] angular) {

        /** Taille d'un corps dans {@link #BODIES}, en octets : node, position, orientation, vitesses. */
        static final int BYTES = 4 + 3 * 8 + 4 * 4 + 3 * 4 + 3 * 4;

        /** Un corps sans nom : celui d'un état de schéma 5. */
        Body(int node, double x, double y, double z, float[] rotation, float[] linear, float[] angular) {
            this(node, null, x, y, z, rotation, linear, angular);
        }
    }

    /**
     * Un joint : rompu ou non, et le désalignement que Java lui a commandé en dernier (ADR-153 D2).
     *
     * @param broken le joint est rompu
     * @param misalignment désalignement de son ancrage, en blocs
     * @param name son nom (ADR-175 D1), {@code null} pour un état de schéma 5, qui n'en avait pas
     * @param motorPosition rampe de son servo, ou position que tient son moteur à vitesse nulle (ADR-216 D4), en
     *     radians ou en blocs ; {@code NaN} : aucune
     */
    record Joint(boolean broken, float misalignment, String name, float motorPosition) {

        /** Un joint sans moteur commandé à reprendre. */
        Joint(boolean broken, float misalignment, String name) {
            this(broken, misalignment, name, Float.NaN);
        }

        /** Un joint sans nom : celui d'un état de schéma 5. */
        Joint(boolean broken, float misalignment) {
            this(broken, misalignment, null, Float.NaN);
        }

        /** Taille d'un joint dans {@link #JOINTS}, en octets : drapeaux, trois réservés, désalignement. */
        static final int BYTES = 8;

        /** Drapeau d'un joint : rompu. Les autres bits sont réservés. */
        static final int BROKEN = 1;
    }

    /**
     * {@return le même état, son corps racine à la position donnée et chaque autre corps déplacé d'autant} La position de
     * l'entité fait foi (ADR-153) : un NBT recopié ailleurs — changement de monde, structure, commande — emporte ses
     * corps. À sa place sauvée, cet état lui-même.
     */
    PersistedState movedTo(double x, double y, double z) {
        double dx = x - position[0];
        double dy = y - position[1];
        double dz = z - position[2];
        if (dx == 0 && dy == 0 && dz == 0) {
            return this;
        }
        List<Body> moved = bodies.stream().map(body -> new Body(body.node(), body.name(), body.x() + dx, body.y() + dy,
                body.z() + dz, body.rotation(), body.linear(), body.angular())).toList();
        // Les points des pattes sont au repère du corps qui les porte : ils suivent, et le natif leur cherche un sol.
        return new PersistedState(new double[] {x, y, z}, rotation, linear, angular, sleeping, moved, joints, walk);
    }

    /**
     * {@return le même état à une autre échelle, autour de l'origine du corps racine (ADR-189 D3)} Les longueurs sont
     * multipliées par {@code ratio} : la pose de chaque corps secondaire par rapport au corps racine, qui reste en place,
     * et le désalignement de chaque joint. Les vitesses, les angles et les orientations gardent leur valeur. La position
     * des moteurs commandés tombe (ADR-216 D4) : longueur ou angle, sa rampe repart de la position du joint. Les points
     * des pattes suivent l'échelle ({@link WalkState#scaled}).
     *
     * @param ratio échelle d'arrivée sur échelle de départ, fini et positif
     */
    PersistedState scaled(double ratio) {
        if (ratio == 1.0) {
            return this;
        }
        List<Body> scaled = bodies.stream().map(body -> new Body(body.node(), body.name(),
                position[0] + (body.x() - position[0]) * ratio, position[1] + (body.y() - position[1]) * ratio,
                position[2] + (body.z() - position[2]) * ratio, body.rotation(), body.linear(), body.angular())).toList();
        List<Joint> joints = this.joints.stream()
                .map(joint -> new Joint(joint.broken(), (float) (joint.misalignment() * ratio), joint.name())).toList();
        return new PersistedState(position, rotation, linear, angular, sleeping, scaled, joints,
                walk == null ? null : walk.scaled(ratio));
    }

    /**
     * Écrit l'état dans les clés gardées d'une entité. Les bits réservés de {@link #FLAGS} qu'elles
     * portent déjà restent.
     */
    void write(CompoundTag stored) {
        ListTag where = new ListTag();
        for (double c : position) {
            where.add(DoubleTag.valueOf(c));
        }
        stored.put(POSITION, where);
        AssemblyTags.putRotation(stored, new Quaternionf(rotation[0], rotation[1], rotation[2], rotation[3]));
        stored.put(LINEAR, floats(linear));
        stored.put(ANGULAR, floats(angular));
        stored.putInt(FLAGS, (stored.getInt(FLAGS) & ~SLEEPING) | (sleeping ? SLEEPING : 0));
        ByteBuffer out = ByteBuffer.allocate(bodies.size() * Body.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        for (Body body : bodies) {
            out.putInt(body.node()).putDouble(body.x()).putDouble(body.y()).putDouble(body.z());
            put(out, body.rotation());
            put(out, body.linear());
            put(out, body.angular());
        }
        stored.putByteArray(BODIES, out.array());
        ByteBuffer joints = ByteBuffer.allocate(this.joints.size() * Joint.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        for (Joint joint : this.joints) {
            joints.put((byte) (joint.broken() ? Joint.BROKEN : 0)).put((byte) 0).put((byte) 0).put((byte) 0);
            joints.putFloat(joint.misalignment());
        }
        stored.putByteArray(JOINTS, joints.array());
        if (this.joints.stream().allMatch(joint -> Float.isNaN(joint.motorPosition()))) {
            stored.remove(JOINT_MOTORS);
        } else {
            ByteBuffer motors = ByteBuffer.allocate(this.joints.size() * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
            this.joints.forEach(joint -> motors.putFloat(joint.motorPosition()));
            stored.putByteArray(JOINT_MOTORS, motors.array());
        }
        // ADR-175 D1 : les noms, que la lecture rapproche de la definition ; sans nom pour tous, aucune clé.
        putNames(stored, BODY_NAMES, bodies.stream().map(Body::name).toList());
        putNames(stored, JOINT_NAMES, this.joints.stream().map(Joint::name).toList());
        // ADR-219 D8 : la marche ; sans elle, aucune des trois clés.
        if (walk == null) {
            stored.remove(LEGS);
        } else {
            stored.putByteArray(LEGS, walk.state());
        }
        putNames(stored, LEG_NAMES, walk == null || walk.legs() == null ? List.of() : walk.legs());
        if (walk == null || walk.gait() == null) {
            stored.remove(LEG_GAIT);
        } else {
            stored.putString(LEG_GAIT, walk.gait());
        }
    }

    /** Pose dans les clés gardées d'une entité si le moteur de son véhicule tournait (ADR-198 D1). */
    static void putEngineRunning(CompoundTag stored, boolean running) {
        int flags = stored.getInt(FLAGS);
        stored.putInt(FLAGS, running ? flags | ENGINE_RUNNING : flags & ~ENGINE_RUNNING);
    }

    /** {@return vrai si les clés gardées disent que le moteur tournait} Une sauvegarde d'avant ADR-198 : faux. */
    static boolean engineRunning(CompoundTag stored) {
        return (stored.getInt(FLAGS) & ENGINE_RUNNING) != 0;
    }

    private static void putNames(CompoundTag stored, String key, List<String> names) {
        if (names.isEmpty() || names.stream().anyMatch(java.util.Objects::isNull)) {
            stored.remove(key);
            return;
        }
        ListTag list = new ListTag();
        names.forEach(name -> list.add(net.minecraft.nbt.StringTag.valueOf(name)));
        stored.put(key, list);
    }

    /** {@return les noms gardés sous cette clé, ou {@code null} s'il en manque ou que leur nombre ne convient pas} */
    private static List<String> names(CompoundTag stored, String key, int expected) {
        if (!stored.contains(key, Tag.TAG_LIST)) {
            return null;
        }
        ListTag list = stored.getList(key, Tag.TAG_STRING);
        if (list.size() != expected) {
            return null;
        }
        List<String> names = new ArrayList<>(expected);
        for (int i = 0; i < expected; i++) {
            names.add(list.getString(i));
        }
        return names;
    }

    /**
     * {@return l'état que les clés gardées décrivent, ou vide si elles n'en portent pas — NBT migré du
     * schéma 2, entité jamais simulée — ou si l'une est illisible : longueur, type ou valeur non finie}
     *
     * <p>Une assembly sans état lu repart de sa pose de repos, à la position de son entité.
     */
    static Optional<PersistedState> read(CompoundTag stored) {
        double[] position = doubles(stored.getList(POSITION, Tag.TAG_DOUBLE));
        float[] linear = floats(stored.getList(LINEAR, Tag.TAG_FLOAT));
        float[] angular = floats(stored.getList(ANGULAR, Tag.TAG_FLOAT));
        if (position == null || linear == null || angular == null || !stored.contains(FLAGS, Tag.TAG_INT)) {
            return Optional.empty();
        }
        Quaternionf q = AssemblyTags.rotation(stored);
        List<Body> bodies = new ArrayList<>();
        byte[] rawBodies = stored.getByteArray(BODIES);
        if (rawBodies.length % Body.BYTES != 0) {
            return Optional.empty();
        }
        ByteBuffer in = ByteBuffer.wrap(rawBodies).order(ByteOrder.LITTLE_ENDIAN);
        while (in.hasRemaining()) {
            Body body = new Body(in.getInt(), in.getDouble(), in.getDouble(), in.getDouble(),
                    take(in, 4), take(in, 3), take(in, 3));
            if (!finite(body.x(), body.y(), body.z()) || !finite(body.rotation()) || !finite(body.linear())
                    || !finite(body.angular()) || norm(body.rotation()) < 1e-6f) {
                return Optional.empty();
            }
            bodies.add(body);
        }
        List<Joint> joints = new ArrayList<>();
        byte[] rawJoints = stored.getByteArray(JOINTS);
        if (rawJoints.length % Joint.BYTES != 0) {
            return Optional.empty();
        }
        ByteBuffer jointsIn = ByteBuffer.wrap(rawJoints).order(ByteOrder.LITTLE_ENDIAN);
        // ADR-216 D4 : une position de moteur par joint ; un tableau d'une autre longueur ne se lit pas.
        byte[] rawMotors = stored.getByteArray(JOINT_MOTORS);
        ByteBuffer motorsIn = rawMotors.length == rawJoints.length / Joint.BYTES * Float.BYTES
                ? ByteBuffer.wrap(rawMotors).order(ByteOrder.LITTLE_ENDIAN) : null;
        while (jointsIn.hasRemaining()) {
            int flags = Byte.toUnsignedInt(jointsIn.get());
            jointsIn.position(jointsIn.position() + 3);
            float misalignment = jointsIn.getFloat();
            if (!Float.isFinite(misalignment)) {
                return Optional.empty();
            }
            float motor = motorsIn == null ? Float.NaN : motorsIn.getFloat();
            joints.add(new Joint((flags & Joint.BROKEN) != 0, misalignment, null,
                    Float.isFinite(motor) ? motor : Float.NaN));
        }
        // ADR-175 D1 : au schéma 6, chaque corps et chaque joint porte son nom ; au 5, aucun.
        List<String> bodyNames = names(stored, BODY_NAMES, bodies.size());
        List<String> jointNames = names(stored, JOINT_NAMES, joints.size());
        for (int i = 0; i < bodies.size() && bodyNames != null; i++) {
            Body body = bodies.get(i);
            bodies.set(i, new Body(body.node(), bodyNames.get(i), body.x(), body.y(), body.z(), body.rotation(),
                    body.linear(), body.angular()));
        }
        for (int i = 0; i < joints.size() && jointNames != null; i++) {
            Joint joint = joints.get(i);
            joints.set(i, new Joint(joint.broken(), joint.misalignment(), jointNames.get(i), joint.motorPosition()));
        }
        return Optional.of(new PersistedState(position, new float[] {q.x, q.y, q.z, q.w}, linear, angular,
                (stored.getInt(FLAGS) & SLEEPING) != 0, List.copyOf(bodies), List.copyOf(joints), walk(stored)));
    }

    /** {@return la marche gardée, {@code null} sans elle ou illisible} Le reste de l'état se lit : le marcheur naît au repos. */
    private static WalkState walk(CompoundTag stored) {
        byte[] state = stored.getByteArray(LEGS);
        if (!WalkState.readable(state)) {
            return null;
        }
        return new WalkState(state, stored.contains(LEG_GAIT, Tag.TAG_STRING) ? stored.getString(LEG_GAIT) : null,
                names(stored, LEG_NAMES, WalkState.legCount(state)));
    }

    private static ListTag floats(float[] values) {
        ListTag list = new ListTag();
        for (float value : values) {
            list.add(FloatTag.valueOf(value));
        }
        return list;
    }

    /** Trois doubles finis, ou {@code null}. */
    private static double[] doubles(ListTag list) {
        if (list.size() != 3) {
            return null;
        }
        double[] values = {list.getDouble(0), list.getDouble(1), list.getDouble(2)};
        return finite(values[0], values[1], values[2]) ? values : null;
    }

    /** Trois flottants finis, ou {@code null}. */
    private static float[] floats(ListTag list) {
        if (list.size() != 3) {
            return null;
        }
        float[] values = {list.getFloat(0), list.getFloat(1), list.getFloat(2)};
        return finite(values) ? values : null;
    }

    private static void put(ByteBuffer out, float[] values) {
        for (float value : values) {
            out.putFloat(value);
        }
    }

    private static float[] take(ByteBuffer in, int count) {
        float[] values = new float[count];
        for (int i = 0; i < count; i++) {
            values[i] = in.getFloat();
        }
        return values;
    }

    private static boolean finite(double x, double y, double z) {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z);
    }

    private static boolean finite(float[] values) {
        for (float value : values) {
            if (!Float.isFinite(value)) {
                return false;
            }
        }
        return true;
    }

    private static float norm(float[] q) {
        return q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3];
    }
}
