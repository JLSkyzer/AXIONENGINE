package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.seat.VehicleInput;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Épingle l'encodage du flux {@code SIM_IN} sur la disposition figée d'ADR-114 :
 * {@code CommandStreamHeader} (8 o) puis, par commande, un {@code SimCommandHeader}
 * (opcode + payload_len, 8 o) et son payload, en little-endian.
 */
class SimCommandStreamTest {

    private static ByteBuffer wrap(byte[] bytes) {
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    @Test
    void encodeUneCommandeSetDimensionEnv() {
        SimCommandStream stream = new SimCommandStream()
                .setDimensionEnv(
                        7L,
                        new float[] {0.0f, -9.81f, 0.0f},
                        new float[] {1.0f, 0.0f, 2.0f},
                        63.0f,
                        1000.0f,
                        true);

        assertEquals(1, stream.count());
        byte[] bytes = stream.toBytes();
        // en-tête de flux (8) + en-tête de commande (8) + payload (80, ADR-214 D2)
        assertEquals(8 + 8 + 80, bytes.length);

        ByteBuffer b = wrap(bytes);
        assertEquals(SimCommandStream.CURRENT_SCHEMA, b.getInt(0), "schema_version");
        assertEquals(0, b.getInt(4), "_pad");
        assertEquals(SimCommandStream.OP_SET_DIMENSION_ENV, b.getInt(8), "opcode");
        assertEquals(SimCommandStream.SET_DIMENSION_ENV_BYTES, b.getInt(12), "payload_len");
        assertEquals(7L, b.getLong(16), "dimension");
        assertEquals(0.0f, b.getFloat(24), "gravity.x");
        assertEquals(-9.81f, b.getFloat(28), "gravity.y");
        assertEquals(0.0f, b.getFloat(32), "gravity.z");
        assertEquals(1.0f, b.getFloat(36), "wind.x");
        assertEquals(0.0f, b.getFloat(40), "wind.y");
        assertEquals(2.0f, b.getFloat(44), "wind.z");
        assertEquals(63.0f, b.getFloat(48), "fluid_surface");
        assertEquals(1000.0f, b.getFloat(52), "fluid_density");
        assertEquals(SimCommandStream.FLUID_PRESENT, b.getInt(56), "flags");
        for (int at = 60; at < 96; at += 4) {
            assertEquals(0, b.getInt(at), "sans air ni rafales, leurs champs restent nuls");
        }
    }

    @Test
    void adr214EncodeLAirDUneDimension() {
        ByteBuffer b = wrap(new SimCommandStream()
                .setDimensionEnv(7L, new float[] {0f, -3.7f, 0f}, new float[] {4f, 0f, -1f}, 0f, 0f, false, 0.02f, 63f,
                        11100f, 210f)
                .toBytes());
        assertEquals(8 + 8 + 80, b.capacity());
        assertEquals(SimCommandStream.AIR_PRESENT, b.getInt(56), "flags : l'air seul");
        assertEquals(0.02f, b.getFloat(60), "air_density");
        assertEquals(63f, b.getFloat(64), "air_reference_y");
        assertEquals(11100f, b.getFloat(68), "air_scale_height");
        assertEquals(210f, b.getFloat(72), "air_temperature");
        assertEquals(0, b.getInt(76), "sans rafales");
    }

    @Test
    void adr214EncodeLesRafalesEtLHorlogeDUneDimension() {
        ByteBuffer b = wrap(new SimCommandStream()
                .setDimensionEnv(7L, new float[] {0f, -9.81f, 0f}, new float[3], null,
                        new float[] {4f, 48f, 6f, 0.3f}, -2)
                .setEnvClock(7L, 123_456_789L)
                .toBytes());
        assertEquals(8 + 8 + 80 + 8 + 16, b.capacity());
        assertEquals(SimCommandStream.GUSTS_PRESENT, b.getInt(56), "flags : les rafales seules");
        assertEquals(4f, b.getFloat(76), "gust_amplitude");
        assertEquals(48f, b.getFloat(80), "gust_length");
        assertEquals(6f, b.getFloat(84), "gust_period");
        assertEquals(0.3f, b.getFloat(88), "gust_vertical");
        assertEquals(-2, b.getInt(92), "gust_seed, bits d'un u32");
        int clock = 8 + 8 + 80;
        assertEquals(SimCommandStream.OP_SET_ENV_CLOCK, b.getInt(clock));
        assertEquals(16, b.getInt(clock + 4));
        assertEquals(7L, b.getLong(clock + 8));
        assertEquals(123_456_789L, b.getLong(clock + 16));
    }

    @Test
    void encodeUneImpulsionEnUnPoint() {
        // ADR-114 : handle, vecteur, point local, at_point ; sans point, le centre de masse.
        ByteBuffer b = wrap(new SimCommandStream()
                .impulse(7, 1, new float[] {1f, 2f, 3f}, new float[] {0.5f, 0f, -0.5f})
                .impulse(7, 1, new float[] {4f, 5f, 6f}, null)
                .toBytes());
        assertEquals(SimCommandStream.OP_APPLY_IMPULSE, b.getInt(8), "opcode");
        assertEquals(SimCommandStream.APPLY_IMPULSE_BYTES, b.getInt(12), "payload_len");
        assertEquals(7, b.getInt(16));
        assertEquals(1, b.getInt(20));
        assertEquals(3f, b.getFloat(32), "vector.z");
        assertEquals(0.5f, b.getFloat(36), "point.x");
        assertEquals(-0.5f, b.getFloat(44), "point.z");
        assertEquals(1, b.getInt(48), "at_point");
        assertEquals((short) 0xFFFF, b.getShort(52), "le corps racine (ADR-204 D7)");
        // Le payload de 40 octets : la seconde commande commence à 56.
        assertEquals(SimCommandStream.OP_APPLY_IMPULSE, b.getInt(56), "opcode de la seconde");
        assertEquals(6f, b.getFloat(64 + 16), "vector.z de la seconde");
        assertEquals(0f, b.getFloat(64 + 20), "point.x nul");
        assertEquals(0, b.getInt(64 + 32), "at_point nul");
    }

    @Test
    void encodeLeCorpsNommeDUneImpulsionDUneForceEtDUnePose() throws IOException {
        // ADR-204 D7 : le rang du corps suit le drapeau du point ; ApplyForce de 40 octets, SetKinematic de 56.
        ByteBuffer b = wrap(new SimCommandStream()
                .impulse(7, 1, 2, new float[] {1f, 0f, 0f}, null)
                .force(7, 1, 3, new float[] {0f, 1f, 0f}, new float[] {0f, 0f, 1f})
                .torque(7, 1, 4, new float[] {0f, 0f, 1f})
                .setKinematic(7, 1, 5, new double[] {1, 2, 3}, new float[] {0, 0, 0, 1})
                .toBytes());
        int at = 8;
        for (int[] attendu : new int[][] {{SimCommandStream.OP_APPLY_IMPULSE, 2}, {SimCommandStream.OP_APPLY_FORCE, 3},
            {SimCommandStream.OP_APPLY_TORQUE, 4}}) {
            assertEquals(attendu[0], b.getInt(at));
            assertEquals(40, b.getInt(at + 4));
            assertEquals(attendu[1], b.getShort(at + 8 + 36), "le rang du corps");
            at += 8 + 40;
        }
        assertEquals(SimCommandStream.OP_SET_KINEMATIC, b.getInt(at));
        assertEquals(56, b.getInt(at + 4));
        assertEquals(5, b.getShort(at + 8 + 48), "le rang du corps suit la pose");

        String rust = Files.readString(Path.of(System.getProperty("axion.crates.dir"), "ax-model", "src", "dm",
                "commands.rs"), StandardCharsets.UTF_8);
        Matcher taille = Pattern.compile("impl ApplyForce \\{[^}]*?pub const BYTES: usize = (\\d+);").matcher(rust);
        assertTrue(taille.find());
        assertEquals(SimCommandStream.APPLY_IMPULSE_BYTES, Integer.parseInt(taille.group(1)));
        assertTrue(rust.contains("pub const ROOT_BODY: u16 = 0xFFFF;"));
    }

    @Test
    void encodeLesForcesDesCorps() throws IOException {
        // ADR-204 D7 : SetBodyForces, 16 octets puis des entrées de 40 : rang, repère, drapeau du point, force, point,
        // couple.
        ByteBuffer b = wrap(new SimCommandStream()
                .setBodyForces(7, 1, java.util.List.of(
                        new SimCommandStream.BodyForce(2, true, new float[] {1, 2, 3}, new float[] {4, 5, 6},
                                new float[] {7, 8, 9}),
                        new SimCommandStream.BodyForce(SimCommandStream.ROOT_BODY, false, new float[] {0, -1, 0}, null,
                                new float[3])))
                .toBytes());
        assertEquals(SimCommandStream.OP_SET_BODY_FORCES, b.getInt(8));
        assertEquals(16 + 2 * 40, b.getInt(12), "payload_len");
        assertEquals(7, b.getInt(16));
        assertEquals(2, b.getShort(24), "count");
        int entree = 16 + 16;
        assertEquals(2, b.getShort(entree), "rang");
        assertEquals(1, b.get(entree + 2), "LOCAL");
        assertEquals(1, b.get(entree + 3), "AT_POINT");
        assertEquals(1f, b.getFloat(entree + 4));
        assertEquals(4f, b.getFloat(entree + 16));
        assertEquals(9f, b.getFloat(entree + 36));
        entree += 40;
        assertEquals((short) 0xFFFF, b.getShort(entree), "corps racine");
        assertEquals(0, b.get(entree + 2), "WORLD");
        assertEquals(0, b.get(entree + 3), "au centre de masse");
        assertEquals(-1f, b.getFloat(entree + 8));
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().setBodyForces(7, 1,
                java.util.Collections.nCopies(65, new SimCommandStream.BodyForce(0, false, new float[3], null,
                        new float[3]))), "au-delà de 64");

        String rust = Files.readString(Path.of(System.getProperty("axion.crates.dir"), "ax-model", "src", "dm",
                "commands.rs"), StandardCharsets.UTF_8);
        assertTrue(rust.contains("pub const SET_BODY_FORCES: u32 = " + SimCommandStream.OP_SET_BODY_FORCES + ";"));
        assertTrue(rust.contains("pub const MAX_BODY_FORCES: u16 = " + SimCommandStream.MAX_BODY_FORCES + ";"));
        for (String[] paire : new String[][] {{"SetBodyForces", "" + SimCommandStream.SET_BODY_FORCES_BYTES},
            {"BodyForce", "" + SimCommandStream.BODY_FORCE_BYTES}}) {
            Matcher taille = Pattern.compile("impl " + paire[0] + " \\{[^}]*?pub const BYTES: usize = (\\d+);")
                    .matcher(rust);
            assertTrue(taille.find(), paire[0]);
            assertEquals(paire[1], taille.group(1), paire[0]);
        }
    }

    @Test
    void encodeLaConsigneDesMoteursDeJoints() throws IOException {
        // T-966, ADR-216 D3 : SetJointMotors, 12 octets puis des consignes de 20 : rang, drapeaux, cible, vitesse, force,
        // position reprise.
        ByteBuffer b = wrap(new SimCommandStream()
                .setJointMotors(7, 1, java.util.List.of(
                        new SimCommandStream.JointMotor(2, 0.5f, 1.5f, 300f, Float.NaN),
                        new SimCommandStream.JointMotor(0, 0f, -2f, 10f, 0.25f)))
                .toBytes());
        assertEquals(SimCommandStream.OP_SET_JOINT_MOTORS, b.getInt(8));
        assertEquals(12 + 2 * 20, b.getInt(12), "payload_len");
        assertEquals(7, b.getInt(16));
        assertEquals(1, b.getInt(20));
        assertEquals(2, b.getShort(24), "count");
        assertEquals(0, b.getShort(26), "réservé");
        int entree = 16 + 12;
        assertEquals(2, b.getShort(entree), "rang");
        assertEquals(0, b.getShort(entree + 2), "sans position");
        assertEquals(0.5f, b.getFloat(entree + 4));
        assertEquals(1.5f, b.getFloat(entree + 8));
        assertEquals(300f, b.getFloat(entree + 12));
        assertEquals(0f, b.getFloat(entree + 16));
        entree += 20;
        assertEquals(SimCommandStream.JOINT_MOTOR_POSITION, b.getShort(entree + 2), "POSITION");
        assertEquals(-2f, b.getFloat(entree + 8));
        assertEquals(0.25f, b.getFloat(entree + 16));
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().setJointMotors(7, 1,
                java.util.Collections.nCopies(129, new SimCommandStream.JointMotor(0, 0f, 0f, 0f, Float.NaN))),
                "au-delà de 128");

        String rust = Files.readString(Path.of(System.getProperty("axion.crates.dir"), "ax-model", "src", "dm",
                "commands.rs"), StandardCharsets.UTF_8);
        assertTrue(rust.contains("pub const SET_JOINT_MOTORS: u32 = " + SimCommandStream.OP_SET_JOINT_MOTORS + ";"));
        assertTrue(rust.contains("pub const MAX_JOINT_MOTOR_ORDERS: u16 = " + SimCommandStream.MAX_JOINT_MOTORS + ";"));
        for (String[] paire : new String[][] {{"SetJointMotors", "" + SimCommandStream.SET_JOINT_MOTORS_BYTES},
            {"JointMotorOrder", "" + SimCommandStream.JOINT_MOTOR_BYTES}}) {
            Matcher taille = Pattern.compile("impl " + paire[0] + " \\{[^}]*?pub const BYTES: usize = (\\d+);")
                    .matcher(rust);
            assertTrue(taille.find(), paire[0]);
            assertEquals(paire[1], taille.group(1), paire[0]);
        }
    }

    @Test
    void encodeLesChargesPortees() throws IOException {
        // ADR-217 D7 : SetLoads, 12 octets puis des charges de 48 : rang du corps, 2 octets à 0, masse, centre, rotation,
        // côtés ; la disposition du natif.
        ByteBuffer b = wrap(new SimCommandStream()
                .setLoads(7, 1, java.util.List.of(new SimCommandStream.Load(2, 800f, new float[] {0f, 0.5f, 1f},
                        new float[] {0f, 0f, 0f, 1f}, new float[] {0.8f, 0.5f, 0.6f})))
                .toBytes());
        assertEquals(SimCommandStream.OP_SET_LOADS, b.getInt(8));
        assertEquals(12 + 48, b.getInt(12), "payload_len");
        assertEquals(7, b.getInt(16));
        assertEquals(1, b.getInt(20));
        assertEquals(1, b.getShort(24), "count");
        int entree = 16 + 12;
        assertEquals(2, b.getShort(entree), "corps");
        assertEquals(0, b.getShort(entree + 2), "réservé");
        assertEquals(800f, b.getFloat(entree + 4));
        assertEquals(0.5f, b.getFloat(entree + 12));
        assertEquals(1f, b.getFloat(entree + 32), "w");
        assertEquals(0.6f, b.getFloat(entree + 44));
        assertEquals(0, wrap(new SimCommandStream().setLoads(7, 1, java.util.List.of()).toBytes()).getShort(24),
                "une liste vide retire tout");
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().setLoads(7, 1,
                java.util.Collections.nCopies(SimCommandStream.MAX_LOADS + 1, new SimCommandStream.Load(0, 1f,
                        new float[3], new float[] {0f, 0f, 0f, 1f}, new float[] {1f, 1f, 1f}))),
                "au-delà de seize charges et seize ballasts");

        String rust = Files.readString(Path.of(System.getProperty("axion.crates.dir"), "ax-model", "src", "dm",
                "commands.rs"), StandardCharsets.UTF_8);
        assertTrue(rust.contains("pub const SET_LOADS: u32 = " + SimCommandStream.OP_SET_LOADS + ";"));
        assertTrue(rust.contains("pub const MAX_LOAD_ENTRIES: u16 = " + SimCommandStream.MAX_LOADS + ";"));
        for (String[] paire : new String[][] {{"SetLoads", "" + SimCommandStream.SET_LOADS_BYTES},
            {"LoadEntry", "" + SimCommandStream.LOAD_BYTES}}) {
            Matcher taille = Pattern.compile("impl " + paire[0] + " \\{[^}]*?pub const BYTES: usize = (\\d+);")
                    .matcher(rust);
            assertTrue(taille.find(), paire[0]);
            assertEquals(paire[1], taille.group(1), paire[0]);
        }
    }

    @Test
    void setDistanceScaleEncodeLaDimensionEtLeReglage() throws Exception {
        // ADR-207 D5 : opcode 37, 24 octets, alignement 8 ; la même disposition que le natif.
        ByteBuffer b = ByteBuffer.wrap(new SimCommandStream().setDistanceScale(0xABCDEFL, 10f, 16f, 64f, true).toBytes())
                .order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(SimCommandStream.OP_SET_DISTANCE_SCALE, b.getInt(8));
        assertEquals(SimCommandStream.SET_DISTANCE_SCALE_BYTES, b.getInt(12), "payload_len");
        assertEquals(0xABCDEFL, b.getLong(16));
        assertEquals(10f, b.getFloat(24));
        assertEquals(16f, b.getFloat(28));
        assertEquals(64f, b.getFloat(32));
        assertEquals(SimCommandStream.DISTANCE_AXES_ALL, b.getInt(36));
        ByteBuffer plan = ByteBuffer.wrap(new SimCommandStream().setDistanceScale(1L, 2f, 0f, 1f, false).toBytes())
                .order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(SimCommandStream.DISTANCE_AXES_HORIZONTAL, plan.getInt(36));

        String rust = Files.readString(Path.of(System.getProperty("axion.crates.dir"), "ax-model", "src", "dm",
                "commands.rs"), StandardCharsets.UTF_8);
        assertTrue(rust.contains("pub const SET_DISTANCE_SCALE: u32 = " + SimCommandStream.OP_SET_DISTANCE_SCALE + ";"));
        assertTrue(rust.contains("pub const HORIZONTAL: u32 = " + SimCommandStream.DISTANCE_AXES_HORIZONTAL + ";"));
        assertTrue(rust.contains("pub const ALL: u32 = " + SimCommandStream.DISTANCE_AXES_ALL + ";"));
        Matcher taille = Pattern.compile("impl SetDistanceScale \\{[^}]*?pub const BYTES: usize = (\\d+);").matcher(rust);
        assertTrue(taille.find(), "SetDistanceScale");
        assertEquals("" + SimCommandStream.SET_DISTANCE_SCALE_BYTES, taille.group(1));
    }

    @Test
    void setAssemblyDistanceScaleEncodeLeReglageEtSonRetrait() throws Exception {
        // A181 : opcode 72, 24 octets ; la même disposition que le natif.
        ByteBuffer b = ByteBuffer.wrap(new SimCommandStream()
                        .setAssemblyDistanceScale(7, 3, new dev.axion.api.physics.DistanceScale(10,
                                dev.axion.api.physics.DistanceScale.Axes.ALL, 20, 80))
                        .toBytes()).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(SimCommandStream.OP_SET_ASSEMBLY_DISTANCE_SCALE, b.getInt(8));
        assertEquals(SimCommandStream.SET_ASSEMBLY_DISTANCE_SCALE_BYTES, b.getInt(12), "payload_len");
        assertEquals(7, b.getInt(16));
        assertEquals(3, b.getInt(20));
        assertEquals(10f, b.getFloat(24));
        assertEquals(20f, b.getFloat(28));
        assertEquals(80f, b.getFloat(32));
        assertEquals(SimCommandStream.ASSEMBLY_DISTANCE_SCALE_ALL_AXES, b.getInt(36));
        ByteBuffer plan = ByteBuffer.wrap(new SimCommandStream()
                .setAssemblyDistanceScale(7, 3, dev.axion.api.physics.DistanceScale.NONE).toBytes())
                .order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(1f, plan.getFloat(24), "l'échelle 1 est un réglage : l'exemption");
        assertEquals(0, plan.getInt(36), "axes horizontaux");
        ByteBuffer retrait = ByteBuffer.wrap(new SimCommandStream().setAssemblyDistanceScale(7, 3, null).toBytes())
                .order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(SimCommandStream.ASSEMBLY_DISTANCE_SCALE_CLEAR, retrait.getInt(36), "le retrait");

        String rust = Files.readString(Path.of(System.getProperty("axion.crates.dir"), "ax-model", "src", "dm",
                "commands.rs"), StandardCharsets.UTF_8);
        assertTrue(rust.contains("pub const SET_ASSEMBLY_DISTANCE_SCALE: u32 = "
                + SimCommandStream.OP_SET_ASSEMBLY_DISTANCE_SCALE + ";"));
        assertTrue(rust.contains("pub const ALL_AXES: u32 = " + SimCommandStream.ASSEMBLY_DISTANCE_SCALE_ALL_AXES + ";"));
        assertTrue(rust.contains("pub const CLEAR: u32 = " + SimCommandStream.ASSEMBLY_DISTANCE_SCALE_CLEAR + ";"));
        Matcher taille = Pattern.compile("impl SetAssemblyDistanceScale \\{[^}]*?pub const BYTES: usize = (\\d+);")
                .matcher(rust);
        assertTrue(taille.find(), "SetAssemblyDistanceScale");
        assertEquals("" + SimCommandStream.SET_ASSEMBLY_DISTANCE_SCALE_BYTES, taille.group(1));
    }

    @Test
    void setAssemblyVelocityEncodeCeQuIlImpose() throws Exception {
        // ADR-211 D10 : opcode 40, 40 octets ; un vecteur absent part à zéro, son drapeau éteint.
        ByteBuffer b = ByteBuffer.wrap(new SimCommandStream().setAssemblyVelocity(7, 3, new float[] {1f, 2f, 3f}, null)
                .toBytes()).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(SimCommandStream.OP_SET_ASSEMBLY_VELOCITY, b.getInt(8));
        assertEquals(SimCommandStream.SET_ASSEMBLY_VELOCITY_BYTES, b.getInt(12), "payload_len");
        assertEquals(7, b.getInt(16));
        assertEquals(SimCommandStream.ASSEMBLY_VELOCITY_LINEAR, b.getInt(24));
        assertEquals(3f, b.getFloat(36));
        assertEquals(0f, b.getFloat(40), "angulaire absente");
        ByteBuffer w = ByteBuffer.wrap(new SimCommandStream().setAssemblyVelocity(7, 3, null, new float[] {0f, 4f, 0f})
                .toBytes()).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(SimCommandStream.ASSEMBLY_VELOCITY_ANGULAR, w.getInt(24));
        assertEquals(4f, w.getFloat(44));
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().setAssemblyVelocity(1, 1, null, null));

        String rust = Files.readString(Path.of(System.getProperty("axion.crates.dir"), "ax-model", "src", "dm",
                "commands.rs"), StandardCharsets.UTF_8);
        assertTrue(rust.contains("pub const SET_ASSEMBLY_VELOCITY: u32 = " + SimCommandStream.OP_SET_ASSEMBLY_VELOCITY
                + ";"));
        assertTrue(rust.contains("pub const LINEAR: u32 = 1 << 0;") && rust.contains("pub const ANGULAR: u32 = 1 << 1;"));
        Matcher taille = Pattern.compile("impl SetAssemblyVelocity \\{[^}]*?pub const BYTES: usize = (\\d+);")
                .matcher(rust);
        assertTrue(taille.find(), "SetAssemblyVelocity");
        assertEquals("" + SimCommandStream.SET_ASSEMBLY_VELOCITY_BYTES, taille.group(1));
    }

    @Test
    void setSpeedLimitEncodeLeHandleEtLaVitesse() throws Exception {
        // ADR-211 D6 : opcode 39, 16 octets ; la même disposition que le natif.
        ByteBuffer b = ByteBuffer.wrap(new SimCommandStream().setSpeedLimit(7, 3, 3400f).toBytes())
                .order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(SimCommandStream.OP_SET_SPEED_LIMIT, b.getInt(8));
        assertEquals(SimCommandStream.SET_SPEED_LIMIT_BYTES, b.getInt(12), "payload_len");
        assertEquals(7, b.getInt(16));
        assertEquals(3, b.getInt(20));
        assertEquals(3400f, b.getFloat(24));
        assertEquals(0, b.getInt(28), "réservé");

        String rust = Files.readString(Path.of(System.getProperty("axion.crates.dir"), "ax-model", "src", "dm",
                "commands.rs"), StandardCharsets.UTF_8);
        assertTrue(rust.contains("pub const SET_SPEED_LIMIT: u32 = " + SimCommandStream.OP_SET_SPEED_LIMIT + ";"));
        Matcher taille = Pattern.compile("impl SetSpeedLimit \\{[^}]*?pub const BYTES: usize = (\\d+);").matcher(rust);
        assertTrue(taille.find(), "SetSpeedLimit");
        assertEquals("" + SimCommandStream.SET_SPEED_LIMIT_BYTES, taille.group(1));
    }

    @Test
    void sansFluideLeDrapeauEstNul() {
        byte[] bytes = new SimCommandStream()
                .setDimensionEnv(0L, new float[] {0, 0, 0}, new float[] {0, 0, 0}, 0, 0, false)
                .toBytes();
        assertEquals(0, wrap(bytes).getInt(56), "flags nul sans fluide");
    }

    @Test
    void deuxCommandesSeSuivent() {
        SimCommandStream stream = new SimCommandStream()
                .setDimensionEnv(0L, new float[] {0, -9.81f, 0}, new float[] {0, 0, 0}, 0, 0, false)
                .setDimensionEnv(1L, new float[] {0, -3.7f, 0}, new float[] {0, 0, 0}, 0, 0, false);

        assertEquals(2, stream.count());
        byte[] bytes = stream.toBytes();
        assertEquals(8 + 2 * (8 + 80), bytes.length);

        ByteBuffer b = wrap(bytes);
        // Seconde commande : après l'en-tête de flux et la première commande.
        int second = 8 + (8 + 80);
        assertEquals(SimCommandStream.OP_SET_DIMENSION_ENV, b.getInt(second));
        assertEquals(1L, b.getLong(second + 8), "dimension de la seconde commande");
    }

    @Test
    void fluxVideNaQuUnEntete() {
        SimCommandStream stream = new SimCommandStream();
        assertEquals(0, stream.count());
        assertEquals(8, stream.toBytes().length, "en-tête de flux seul");
    }

    /** L'empreinte d'une definition d'essai, aux deux moitiés distinctes. */
    private static final long DEFINITION = 0x0123_4567_89AB_CDEFL;

    @Test
    void encodeUneCommandeCreateAssembly() {
        SimCommandStream stream = new SimCommandStream()
                .createAssembly(7, 1, 3L, new double[] {5.0, 10.0, -2.0}, new float[] {0.0f, 0.0f, 0.0f, 1.0f},
                        DEFINITION);

        assertEquals(1, stream.count());
        byte[] bytes = stream.toBytes();
        // ADR-156 D4 : en-tête de flux (8), en-tête de commande (8), l'en-tête CreateAssembly seul (72).
        assertEquals(8 + 8 + 72, bytes.length);
        ByteBuffer b = wrap(bytes);
        assertEquals(SimCommandStream.OP_CREATE_ASSEMBLY, b.getInt(8), "opcode");
        assertEquals(72, b.getInt(12), "payload_len");
        // En-tête CreateAssembly, payload à l'offset 16.
        assertEquals(7, b.getInt(16), "handle.index");
        assertEquals(1, b.getInt(20), "handle.generation");
        assertEquals(3L, b.getLong(24), "dimension");
        assertEquals(5.0, b.getDouble(32), "spawn.position.x");
        assertEquals(10.0, b.getDouble(40), "spawn.position.y");
        assertEquals(-2.0, b.getDouble(48), "spawn.position.z");
        assertEquals(0.0f, b.getFloat(56), "spawn.rotation.x");
        assertEquals(0.0f, b.getFloat(60), "spawn.rotation.y");
        assertEquals(0.0f, b.getFloat(64), "spawn.rotation.z");
        assertEquals(1.0f, b.getFloat(68), "spawn.rotation.w");
        assertEquals(DEFINITION, b.getLong(72), "definition, à l'octet 56 de l'en-tête");
        assertEquals(0, b.get(80), "flags");
        for (int at = 81; at < 88; at++) {
            assertEquals(0, b.get(at), "réservé " + at);
        }
    }

    private static SimCommandStream.Restored etatRestaure(float vitesse, float desalignement) {
        return new SimCommandStream.Restored(
                List.of(
                        new SimCommandStream.RestoredBody(new double[] {10.25, 70.5, -3.125},
                                new float[] {0f, 0.5f, 0f, 0.8660254f}, new float[] {vitesse, 0f, 0f},
                                new float[] {0f, 0.25f, 0f}),
                        new SimCommandStream.RestoredBody(new double[] {12.0, 70.5, -4.0},
                                new float[] {0f, 0f, 0f, 1f}, new float[] {3f, 0.5f, 0f}, new float[3])),
                List.of(new SimCommandStream.RestoredJoint(true, desalignement)));
    }

    @Test
    void encodeLEtatRestaureApresLEnTete() {
        // ADR-153 D3, ADR-156 D4 : l'état restauré suit l'en-tête — 64 octets par corps, 8 par joint ;
        // les drapeaux RESTORED et ASLEEP sont dans l'en-tête.
        SimCommandStream stream = new SimCommandStream().createAssembly(7, 1, 0L, new double[] {0, 64, 0},
                new float[] {0, 0, 0, 1}, DEFINITION, etatRestaure(3f, 0f), true);

        byte[] bytes = stream.toBytes();
        ByteBuffer b = wrap(bytes);
        assertEquals(SimCommandStream.CREATE_ASSEMBLY_RESTORED | SimCommandStream.CREATE_ASSEMBLY_ASLEEP, b.get(80),
                "drapeaux");
        assertEquals(72 + 2 * 64 + 8, b.getInt(12), "payload_len");
        int restored = 16 + 72;
        assertEquals(10.25, b.getDouble(restored), "position x du corps racine");
        assertEquals(-3.125, b.getDouble(restored + 16), "position z du corps racine");
        assertEquals(0.5f, b.getFloat(restored + 24 + 4), "rotation y du corps racine");
        assertEquals(3f, b.getFloat(restored + 40), "vitesse x du corps racine");
        assertEquals(0.25f, b.getFloat(restored + 52 + 4), "vitesse angulaire y du corps racine");
        assertEquals(12.0, b.getDouble(restored + 64), "position x du second corps");
        assertEquals(0.5f, b.getFloat(restored + 64 + 44), "vitesse y du second corps");
        int joint = restored + 2 * SimCommandStream.RESTORED_BODY_BYTES;
        assertEquals(SimCommandStream.RESTORED_JOINT_BROKEN, b.get(joint), "joint rompu");
        assertEquals(0, b.get(joint + 1) | b.get(joint + 2) | b.get(joint + 3), "réservés");
        assertEquals(0f, b.getFloat(joint + 4), "désalignement");
        assertEquals(16 + 72 + 2 * 64 + 8, bytes.length, "rien après l'état");
    }

    @Test
    void unMoteurRenduTournantPorteSonDrapeau() {
        // ADR-198 D2 : le bit 5, qui suit celui de ax-model.
        SimCommandStream stream = new SimCommandStream().createAssembly(7, 1, 0L, new double[] {0, 64, 0},
                new float[] {0, 0, 0, 1}, DEFINITION, null, false, true);
        assertEquals(SimCommandStream.CREATE_ASSEMBLY_ENGINE_RUNNING, wrap(stream.toBytes()).get(80));
        assertEquals(1 << 5, SimCommandStream.CREATE_ASSEMBLY_ENGINE_RUNNING);
    }

    @Test
    void sansEtatRestaureLeDrapeauRestoredEstNul() {
        SimCommandStream stream = new SimCommandStream().createAssembly(7, 1, 0L, new double[] {0, 64, 0},
                new float[] {0, 0, 0, 1}, DEFINITION, null, true);
        assertEquals(SimCommandStream.CREATE_ASSEMBLY_ASLEEP, wrap(stream.toBytes()).get(80));
        assertEquals(72, wrap(stream.toBytes()).getInt(12), "l'en-tête seul");
    }

    @Test
    void unEtatRestaureFautifEstRefuseAvantLeNatif() {
        double[] position = {0, 64, 0};
        float[] rotation = {0, 0, 0, 1};
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().createAssembly(7, 1, 0L, position,
                rotation, DEFINITION, etatRestaure(Float.NaN, 0f), false), "vitesse non finie");
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().createAssembly(7, 1, 0L, position,
                rotation, DEFINITION, etatRestaure(3f, -0.5f), false), "désalignement négatif");
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().createAssembly(7, 1, 0L, position,
                rotation, DEFINITION, new SimCommandStream.Restored(List.of(), List.of()), false),
                "sans corps racine");
    }

    @Test
    void leSchemaEtLEnTeteSontCeuxDuNatif() throws IOException {
        // Un écart ici ne se verrait qu'au premier CREATE_ASSEMBLY, abandonné en silence par le natif.
        Path source = Path.of(System.getProperty("axion.crates.dir"), "ax-model", "src", "dm", "commands.rs");
        String rust = Files.readString(source, StandardCharsets.UTF_8);
        Matcher schema = Pattern.compile("pub const CURRENT_SCHEMA: u32 = (\\d+);").matcher(rust);
        assertTrue(schema.find(), "CURRENT_SCHEMA dans commands.rs");
        assertEquals(Integer.parseInt(schema.group(1)), SimCommandStream.CURRENT_SCHEMA);
        Matcher header = Pattern.compile("impl CreateAssembly \\{[^}]*?pub const BYTES: usize = (\\d+);").matcher(rust);
        assertTrue(header.find(), "CreateAssembly::BYTES dans commands.rs");
        assertEquals(Integer.parseInt(header.group(1)), SimCommandStream.CREATE_ASSEMBLY_HEADER_BYTES);
    }

    @Test
    void createAssemblyAligneLaCommandeSuivante() {
        // Le lecteur natif avance d'align8(payload_len) : la commande suivante reste alignée.
        SimCommandStream stream = new SimCommandStream()
                .createAssembly(1, 1, 0L, new double[] {0, 0, 0}, new float[] {0, 0, 0, 1}, DEFINITION)
                .setDimensionEnv(0L, new float[] {0, -9.81f, 0}, new float[] {0, 0, 0}, 0, 0, false);

        byte[] bytes = stream.toBytes();
        int second = 8 + 8 + 72;
        assertEquals(0, second % 8, "la seconde commande est alignée sur 8");
        assertEquals(SimCommandStream.OP_SET_DIMENSION_ENV, wrap(bytes).getInt(second),
                "la seconde commande suit l'en-tête");
    }

    @Test
    void createAssemblyRefuseUnePoseInvalide() {
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream()
                .createAssembly(1, 1, 0L, new double[] {0, 0, 0}, new float[] {0, 0, 1}, DEFINITION),
                "quaternion incomplet");
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream()
                .createAssembly(1, 1, 0L, new double[] {0, 0}, new float[] {0, 0, 0, 1}, DEFINITION),
                "position incomplète");
    }

    @Test
    void encodeUneCommandeSetWorldCollision() {
        // Une dalle 16×1×16 sur la section (0, 0, 0), matériau d'index 5 (ADR-149).
        SimCommandStream stream = new SimCommandStream()
                .setWorldCollision(
                        4L,
                        new int[] {1, 0, -2},
                        new float[][] {{0f, 0f, 0f, 16f, 1f, 16f}},
                        5);
        byte[] bytes = stream.toBytes();
        // en-tête flux (8) + en-tête cmd (8) + en-tête payload (32) + 1 boîte (24)
        assertEquals(8 + 8 + 32 + 24, bytes.length);

        ByteBuffer b = wrap(bytes);
        assertEquals(SimCommandStream.OP_SET_WORLD_COLLISION, b.getInt(8), "opcode");
        assertEquals(32 + 24, b.getInt(12), "payload_len");
        assertEquals(4L, b.getLong(16), "dimension");
        assertEquals(1, b.getInt(24), "section.x");
        assertEquals(0, b.getInt(28), "section.y");
        assertEquals(-2, b.getInt(32), "section.z");
        assertEquals(1, b.getInt(36), "box_count");
        assertEquals(5, b.getShort(40), "material");
        assertEquals(0, b.getShort(42), "_pad");
        assertEquals(0, b.getInt(44), "_reserved");
        // Boîte à l'offset 48 (16 + en-tête 32).
        assertEquals(0f, b.getFloat(48), "box.minx");
        assertEquals(16f, b.getFloat(60), "box.maxx");
        assertEquals(1f, b.getFloat(64), "box.maxy");
        assertEquals(16f, b.getFloat(68), "box.maxz");
    }

    @Test
    void encodeUneCommandeSetWorldFluid() {
        SimCommandStream stream = new SimCommandStream()
                .setWorldFluid(0L, new int[] {0, 0, 0}, new float[][] {
                    {0f, 1f, 0f, 16f, 9f, 16f, 1000f}, {0f, 9f, 0f, 16f, 10f, 16f, 3000f}});
        byte[] bytes = stream.toBytes();
        // ADR-213 D3 : deux boîtes de 28 octets, chacune avec sa densité ; 32 + 56 = 88, déjà aligné sur 8.
        assertEquals(8 + 8 + 32 + 56, bytes.length);
        ByteBuffer b = wrap(bytes);
        assertEquals(SimCommandStream.OP_SET_WORLD_FLUID, b.getInt(8), "opcode");
        assertEquals(32 + 56, b.getInt(12), "payload_len");
        assertEquals(2, b.getInt(36), "box_count");
        assertEquals(0L, b.getLong(40), "_pad");
        assertEquals(1f, b.getFloat(52), "box.miny"); // offset 48 + 4
        assertEquals(1000f, b.getFloat(48 + 24), "box.density");
        assertEquals(9f, b.getFloat(48 + 28 + 4), "deuxième boîte, miny");
        assertEquals(3000f, b.getFloat(48 + 28 + 24), "deuxième boîte, densité");
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream()
                .setWorldFluid(0L, new int[] {0, 0, 0}, new float[][] {{0f, 1f, 0f, 16f, 9f, 16f}}),
                "une boîte sans densité");
    }

    @Test
    void encodeUneCommandeSetWorldHeightfield() {
        // 3×3 hauteurs : payload 48 + 36 = 84, non multiple de 8 → aligné à 88.
        float[] heights = {0f, 0f, 0f, 1f, 1f, 1f, 2f, 2f, 2f};
        SimCommandStream stream = new SimCommandStream()
                .setWorldHeightfield(
                        0L, new int[] {0, 0, 0}, 3, 3, heights, new float[] {16f, 1f, 16f}, 7);
        byte[] bytes = stream.toBytes();
        // en-tête flux (8) + en-tête cmd (8) + payload aligné (88)
        assertEquals(8 + 8 + 88, bytes.length);
        ByteBuffer b = wrap(bytes);
        assertEquals(SimCommandStream.OP_SET_WORLD_HEIGHTFIELD, b.getInt(8), "opcode");
        assertEquals(48 + 36, b.getInt(12), "payload_len (utile, sans remplissage)");
        assertEquals(3, b.getInt(36), "rows");
        assertEquals(3, b.getInt(40), "cols");
        assertEquals(7, b.getShort(44), "material");
        assertEquals(0, b.getShort(46), "_pad");
        assertEquals(0, b.getInt(48), "_reserved");
        assertEquals(16f, b.getFloat(52), "scale.x");
        assertEquals(1f, b.getFloat(56), "scale.y");
        assertEquals(16f, b.getFloat(60), "scale.z");
        assertEquals(0f, b.getFloat(64), "height[0]"); // hauteurs à l'offset 64
        assertEquals(2f, b.getFloat(64 + 8 * 4), "height[8]");
    }

    @Test
    @org.junit.jupiter.api.DisplayName("ADR-180 : la palette suit les boîtes, un index sur deux octets puis un rang par boîte")
    void encodeUneTuileAPalette() {
        float[][] boites = {{0f, 0f, 0f, 1f, 1f, 1f}, {1f, 0f, 0f, 2f, 1f, 1f}};
        byte[] bytes = new SimCommandStream()
                .setWorldCollision(0L, new int[] {0, 0, 0}, boites, 4, new int[] {4, 300}, new byte[] {1, 0})
                .toBytes();
        ByteBuffer b = wrap(bytes);
        assertEquals(32 + 2 * 24 + 2 * 2 + 2, b.getInt(12), "payload_len");
        assertEquals(4, b.getShort(40), "material");
        assertEquals(2, b.getShort(42), "palette_count");
        int apres = 16 + 32 + 2 * 24;
        assertEquals(4, b.getShort(apres));
        assertEquals(300, b.getShort(apres + 2));
        assertEquals(1, b.get(apres + 4));
        assertEquals(0, b.get(apres + 5));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> new SimCommandStream()
                .setWorldCollision(0L, new int[] {0, 0, 0}, boites, 4, new int[] {4}, new byte[] {0, 1}));
    }

    @Test
    void encodeUnRetraitDeTuile() {
        byte[] bytes = new SimCommandStream().removeWorldCollision(2L, new int[] {3, 4, 5}).toBytes();
        assertEquals(8 + 8 + 24, bytes.length);
        ByteBuffer b = wrap(bytes);
        assertEquals(SimCommandStream.OP_REMOVE_WORLD_COLLISION, b.getInt(8), "opcode");
        assertEquals(24, b.getInt(12), "payload_len");
        assertEquals(2L, b.getLong(16), "dimension");
        assertEquals(3, b.getInt(24), "section.x");
        assertEquals(5, b.getInt(32), "section.z");

        byte[] fluid = new SimCommandStream().removeWorldFluid(0L, new int[] {0, 0, 0}).toBytes();
        assertEquals(SimCommandStream.OP_REMOVE_WORLD_FLUID, wrap(fluid).getInt(8), "opcode fluide");
    }

    @Test
    void uneTuileVideEncodeUnRetraitImplicite() {
        // box_count 0 : le natif y retire la tuile (alias défini, ADR-117).
        byte[] bytes = new SimCommandStream()
                .setWorldCollision(0L, new int[] {0, 0, 0}, new float[0][], SimCommandStream.NO_MATERIAL)
                .toBytes();
        assertEquals(8 + 8 + 32, bytes.length);
        assertEquals(0, wrap(bytes).getInt(36), "box_count nul");
    }

    @Test
    void setWorldCollisionRefuseAuDelaDuPlafond() {
        float[][] boxes = new float[SimCommandStream.MAX_WORLD_TILE_BOXES + 1][6];
        assertThrows(
                IllegalArgumentException.class,
                () -> new SimCommandStream().setWorldCollision(0L, new int[] {0, 0, 0}, boxes, SimCommandStream.NO_MATERIAL));
    }

    @Test
    void setWorldHeightfieldRefuseUneTailleIncoherente() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new SimCommandStream()
                        .setWorldHeightfield(
                                0L, new int[] {0, 0, 0}, 2, 2, new float[3], new float[] {1, 1, 1}, SimCommandStream.NO_MATERIAL));
    }

    @Test
    void encodeUnRemoveAssembly() {
        byte[] bytes = new SimCommandStream().removeAssembly(7, 1).toBytes();
        // en-tête flux (8) + en-tête cmd (8) + payload Handle (8)
        assertEquals(8 + 8 + 8, bytes.length);
        ByteBuffer b = wrap(bytes);
        assertEquals(SimCommandStream.OP_REMOVE_ASSEMBLY, b.getInt(8), "opcode");
        assertEquals(8, b.getInt(12), "payload_len");
        assertEquals(7, b.getInt(16), "handle.index");
        assertEquals(1, b.getInt(20), "handle.generation");
    }

    @Test
    void encodeLeGelEtLaPoseDUneFigee() throws IOException {
        // ADR-183 D3 : SetFrozen, 16 octets ; D4 : SetKinematic, 56 octets depuis le rang du corps (ADR-204 D7).
        byte[] bytes = new SimCommandStream()
                .setFrozen(7, 3, true)
                .setKinematic(7, 3, new double[] {1.5, 64.0, -3.25}, new float[] {0f, 1f, 0f, 0f})
                .setFrozen(7, 3, false)
                .toBytes();
        assertEquals(8 + (8 + 16) + (8 + 56) + (8 + 16), bytes.length);
        ByteBuffer b = wrap(bytes);
        assertEquals(SimCommandStream.OP_SET_FROZEN, b.getInt(8), "opcode");
        assertEquals(16, b.getInt(12), "payload_len");
        assertEquals(7, b.getInt(16), "handle.index");
        assertEquals(3, b.getInt(20), "handle.generation");
        assertEquals(1, b.getInt(24), "figée");
        assertEquals(0, b.getInt(28), "réservé");
        int pose = 8 + 8 + 16;
        assertEquals(SimCommandStream.OP_SET_KINEMATIC, b.getInt(pose), "opcode");
        assertEquals(56, b.getInt(pose + 4), "payload_len");
        assertEquals(1.5, b.getDouble(pose + 8 + 8), "x");
        assertEquals(-3.25, b.getDouble(pose + 8 + 24), "z");
        assertEquals(1f, b.getFloat(pose + 8 + 36), "rotation.y");
        assertEquals((short) 0xFFFF, b.getShort(pose + 8 + 48), "le corps racine");
        assertEquals(0, b.getInt(pose + 8 + 56 + 8 + 8), "rendue au moteur");

        Path source = Path.of(System.getProperty("axion.crates.dir"), "ax-model", "src", "dm", "commands.rs");
        String rust = Files.readString(source, StandardCharsets.UTF_8);
        assertTrue(rust.contains("pub const SET_FROZEN: u32 = " + SimCommandStream.OP_SET_FROZEN + ";"));
        assertTrue(rust.contains("pub const SET_KINEMATIC: u32 = " + SimCommandStream.OP_SET_KINEMATIC + ";"));
        for (String struct : new String[] {"SetFrozen", "SetKinematic"}) {
            Matcher taille = Pattern.compile("impl " + struct + " \\{[^}]*?pub const BYTES: usize = (\\d+);")
                    .matcher(rust);
            assertTrue(taille.find(), struct + "::BYTES dans commands.rs");
            assertEquals(Integer.parseInt(taille.group(1)),
                    struct.equals("SetFrozen") ? SimCommandStream.SET_FROZEN_BYTES : SimCommandStream.SET_KINEMATIC_BYTES);
        }
    }

    @Test
    void encodeLePiloteDUneAssembly() throws IOException {
        // ADR-192 D5 : SetPiloted, 16 octets, l'opcode et la taille que le natif déclare.
        byte[] bytes = new SimCommandStream().setPiloted(7, 3, true).setPiloted(7, 3, false).toBytes();
        assertEquals(8 + (8 + 16) * 2, bytes.length);
        ByteBuffer b = wrap(bytes);
        assertEquals(34, b.getInt(8), "opcode::SET_PILOTED du natif");
        assertEquals(16, b.getInt(12), "payload_len");
        assertEquals(7, b.getInt(16), "handle.index");
        assertEquals(3, b.getInt(20), "handle.generation");
        assertEquals(1, b.getInt(24), "pilotée");
        assertEquals(0, b.getInt(28), "réservé");
        assertEquals(0, b.getInt(8 + 24 + 8 + 8), "quittée");

        Path source = Path.of(System.getProperty("axion.crates.dir"), "ax-model", "src", "dm", "commands.rs");
        String rust = Files.readString(source, StandardCharsets.UTF_8);
        assertTrue(rust.contains("pub const SET_PILOTED: u32 = " + SimCommandStream.OP_SET_PILOTED + ";"));
        Matcher taille = Pattern.compile("impl SetPiloted \\{[^}]*?pub const BYTES: usize = (\\d+);").matcher(rust);
        assertTrue(taille.find(), "SetPiloted::BYTES dans commands.rs");
        assertEquals(Integer.parseInt(taille.group(1)), SimCommandStream.SET_PILOTED_BYTES);
    }

    @Test
    void encodeLesCommandesDAttache() {
        // ADR-171 D6 : Attach, 152 octets, dans la disposition figée d'ax-model ; Detach et SetAttachmentLength, 8.
        float[] a = {1, 2, 3, 0, 0, 0, 1};
        float[] b = {4, 5, 6, 0, 0, 0, 1};
        byte[] bytes = new SimCommandStream()
                .attach(new SimCommandStream.AttachRequest(7, 3, 11, 2, 5, a, 12, 4, 6, b,
                        new double[] {10.5, 64.0, -3.25}, 1000f, 2000f, 0.5f, 6f, 1f, 20f, 0.8f))
                .detach(7)
                .setAttachmentLength(7, 2.5f)
                .toBytes();
        assertEquals(8 + (8 + 152) + (8 + 8) + (8 + 8), bytes.length);
        ByteBuffer c = wrap(bytes);
        assertEquals(24, SimCommandStream.OP_ATTACH, "opcode::ATTACH du natif");
        assertEquals(24, c.getInt(8));
        assertEquals(152, c.getInt(12));
        int p = 16;
        assertEquals(7, c.getInt(p), "id");
        assertEquals(3, c.get(p + 4), "type : winch");
        assertEquals(11, c.getInt(p + 8));
        assertEquals(2, c.getInt(p + 12));
        assertEquals(5, c.getInt(p + 16), "a_node");
        assertEquals(6, c.getInt(p + 20), "b_node");
        assertEquals(12, c.getInt(p + 24));
        assertEquals(4, c.getInt(p + 28));
        assertEquals(1f, c.getFloat(p + 32), "a_frame");
        assertEquals(1f, c.getFloat(p + 56), "rotation w de a");
        assertEquals(4f, c.getFloat(p + 64), "b_frame");
        assertEquals(10.5, c.getDouble(p + 96), "world");
        assertEquals(-3.25, c.getDouble(p + 112));
        assertEquals(1000f, c.getFloat(p + 120), "max_force");
        assertEquals(0.5f, c.getFloat(p + 128), "cone");
        assertEquals(6f, c.getFloat(p + 132), "length");
        assertEquals(0.8f, c.getFloat(p + 144), "speed");
        int detach = 16 + 152;
        assertEquals(SimCommandStream.OP_DETACH, c.getInt(detach));
        assertEquals(25, SimCommandStream.OP_DETACH);
        assertEquals(7, c.getInt(detach + 8));
        int longueur = detach + 16;
        assertEquals(26, c.getInt(longueur));
        assertEquals(2.5f, c.getFloat(longueur + 12));
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream.AttachRequest(1, 5, 0, 0, 0, a, 0, 0, 0,
                b, new double[3], 1, 1, 0, 0, 0, 0, 0), "SEATED n'existe plus");
    }

    @Test
    void decodeLaSectionDesAttaches() {
        ByteBuffer section = ByteBuffer.allocate(8 + 2 * 24).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        section.putInt(2).putInt(0);
        section.putInt(3).putInt(0).putFloat(6f).putFloat(5.5f).putFloat(1200f).putFloat(0f);
        section.putInt(9).putInt(AttachmentReport.BROKEN).putFloat(0f).putFloat(0.02f).putFloat(9e4f).putFloat(15f);
        java.util.List<AttachmentReport> lus = AttachmentReport.decodeSection(section, 0);
        assertEquals(java.util.List.of(new AttachmentReport(3, 0, 6f, 5.5f, 1200f, 0f),
                new AttachmentReport(9, 1, 0f, 0.02f, 9e4f, 15f)), lus);
        assertTrue(lus.get(1).broken());
        assertEquals(java.util.List.of(), AttachmentReport.decodeSection(section.limit(20).slice()
                .order(java.nio.ByteOrder.LITTLE_ENDIAN), 0), "tronquée");
    }

    @Test
    void decodeLaSectionDesCouplages() {
        // ADR-201 D2 : miroir de CouplingState::write_le, 24 octets.
        ByteBuffer section = ByteBuffer.allocate(8 + 2 * 24).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        section.putInt(2).putInt(0);
        section.putInt(7).putInt(3).putShort((short) 0).putShort((short) 0).putFloat(-2f).putFloat(0.01f)
                .putFloat(-0.002f);
        section.putInt(7).putInt(3).putShort((short) 65535).putShort((short) CouplingState.BROKEN).putFloat(0.5f)
                .putFloat(0f).putFloat(0f);
        java.util.List<CouplingState> lus = CouplingState.decodeSection(section, 0);
        assertEquals(java.util.List.of(new CouplingState(7, 3, 0, 0, -2f, 0.01f, -0.002f),
                new CouplingState(7, 3, 65535, 1, 0.5f, 0f, 0f)), lus);
        assertTrue(lus.get(1).broken());
        assertEquals(java.util.List.of(), CouplingState.decodeSection(section.limit(20).slice()
                .order(java.nio.ByteOrder.LITTLE_ENDIAN), 0), "tronquée");
    }

    @Test
    void encodeUnJamJoint() {
        // ADR-151 D7 : JamJoint, 16 octets — handle, rang u16, 2 octets réservés, désalignement.
        byte[] bytes = new SimCommandStream().jamJoint(7, 3, 0xFFFF, 0.25f).toBytes();
        assertEquals(8 + 8 + 16, bytes.length);
        ByteBuffer b = wrap(bytes);
        assertEquals(14, SimCommandStream.OP_JAM_JOINT, "opcode::JAM_JOINT du natif");
        assertEquals(SimCommandStream.OP_JAM_JOINT, b.getInt(8), "opcode");
        assertEquals(16, b.getInt(12), "payload_len");
        assertEquals(7, b.getInt(16), "handle.index");
        assertEquals(3, b.getInt(20), "handle.generation");
        assertEquals(0xFFFF, Short.toUnsignedInt(b.getShort(24)), "rang du joint, u16 entier");
        assertEquals(0, b.getShort(26), "réservé");
        assertEquals(0.25f, b.getFloat(28), "désalignement");
    }

    @Test
    void encodeUnBreakJointAligneSurHuit() {
        // ADR-151 D7 : BreakJoint, 12 octets annoncés, complétés à 16 pour la commande suivante.
        SimCommandStream stream = new SimCommandStream().breakJoint(7, 3, 2).removeAssembly(9, 1);
        byte[] bytes = stream.toBytes();
        assertEquals(8 + (8 + 16) + (8 + 8), bytes.length);
        ByteBuffer b = wrap(bytes);
        assertEquals(15, SimCommandStream.OP_BREAK_JOINT, "opcode::BREAK_JOINT du natif");
        assertEquals(SimCommandStream.OP_BREAK_JOINT, b.getInt(8), "opcode");
        assertEquals(12, b.getInt(12), "payload_len");
        assertEquals(7, b.getInt(16), "handle.index");
        assertEquals(3, b.getInt(20), "handle.generation");
        assertEquals(2, b.getShort(24), "rang du joint");
        assertEquals(0, b.getShort(26), "réservé");
        assertEquals(SimCommandStream.OP_REMOVE_ASSEMBLY, b.getInt(8 + 8 + 16), "commande suivante, alignée");
    }

    @Test
    void encodeUneEntreeDeVehicule() throws IOException {
        // ADR-159, tranche 3 ; ADR-208 D3 : SetVehicleInput, 48 octets — handle, VehicleInput de 36 octets (huit
        // valeurs, rapport, drapeaux natifs, seize commandes), drapeaux ; déjà aligné pour la commande suivante.
        VehicleInput entree = new VehicleInput(0.5f, 0.25f, -0.75f, 0.125f, 1f, (byte) -1, 0, -0.5f, 0.25f, 1f);
        byte[] bytes = new SimCommandStream().setVehicleInput(7, 3, entree, true).removeAssembly(9, 1).toBytes();
        assertEquals(8 + (8 + 48) + (8 + 8), bytes.length);
        ByteBuffer b = wrap(bytes);
        assertEquals(SimCommandStream.OP_SET_VEHICLE_INPUT, b.getInt(8), "opcode");
        assertEquals(48, b.getInt(12), "payload_len");
        assertEquals(7, b.getInt(16), "handle.index");
        assertEquals(3, b.getInt(20), "handle.generation");
        assertEquals(0.5f, b.getFloat(24), "throttle");
        assertEquals(1f, b.getFloat(40), "handbrake");
        assertEquals(-0.5f, b.getFloat(44), "pitch");
        assertEquals(0.25f, b.getFloat(48), "roll");
        assertEquals(1f, b.getFloat(52), "yaw");
        assertEquals(-1, b.get(56), "gear, i8");
        assertEquals(0, b.get(57), "le contact est coupé");
        assertEquals(0, b.getShort(58), "commandes de l'entrée");
        assertEquals(SimCommandStream.VEHICLE_INPUT_DRIVER, b.getInt(60), "conducteur présent");
        // Les commandes 9 à 16 passent dans le mot de 16 bits ; le contact, jamais.
        ByteBuffer seize = wrap(new SimCommandStream().setVehicleInput(7, 3,
                new VehicleInput(0f, 0f, 0f, 0f, 0f, (byte) 0, 0x8100).withIgnition(true), true).toBytes());
        assertEquals((short) 0x8100, seize.getShort(58), "commandes 9 et 16");
        assertEquals(SimCommandStream.VEHICLE_INPUT_IGNITION, seize.get(57));
        // ADR-207 D4 : le drapeau de rejeu s'ajoute à celui du conducteur ; sans rejeu, rien ne change.
        assertEquals(SimCommandStream.VEHICLE_INPUT_DRIVER | SimCommandStream.VEHICLE_INPUT_REPLAY,
                wrap(new SimCommandStream().setVehicleInput(7, 3, entree, true, true).toBytes()).getInt(60),
                "pas de rejeu");
        assertEquals(SimCommandStream.VEHICLE_INPUT_REPLAY,
                wrap(new SimCommandStream().setVehicleInput(7, 3, entree, false, true).toBytes()).getInt(60),
                "rejeu, siège libre");
        // ADR-176 D1 : le contact passe dans l'octet des drapeaux natifs, jamais dans celui des commandes.
        ByteBuffer contact = wrap(new SimCommandStream()
                .setVehicleInput(7, 3, entree.withIgnition(true), true).toBytes());
        assertEquals(SimCommandStream.VEHICLE_INPUT_IGNITION, contact.get(57), "le contact est mis");
        assertEquals(0, contact.getShort(58), "les commandes n'en savent rien");
        // ADR-182 D3 : les moteurs électriques autorisés suivent le contact dans le même octet.
        ByteBuffer moteurs = wrap(new SimCommandStream()
                .setVehicleInput(7, 3, entree.withIgnition(true).withMotors(0b1010), true).toBytes());
        assertEquals(SimCommandStream.VEHICLE_INPUT_IGNITION | 0b1010 << SimCommandStream.VEHICLE_INPUT_MOTORS_SHIFT,
                moteurs.get(57), "le contact et les moteurs 1 et 3");
        assertEquals(0, moteurs.getShort(58), "les commandes n'en savent rien");
        assertEquals(0b1010, entree.withMotors(0b1010).motors());
        assertEquals(entree.withIgnition(true), entree.withIgnition(true).withMotors(0b1).withMotors(0),
                "couper les moteurs rend l'entrée d'avant");
        assertEquals(SimCommandStream.OP_REMOVE_ASSEMBLY, b.getInt(8 + 8 + 48), "commande suivante, alignée");
        byte[] sans = new SimCommandStream().setVehicleInput(7, 3, VehicleInput.NONE, false).toBytes();
        assertEquals(0, wrap(sans).getInt(60), "siège libre");

        Path source = Path.of(System.getProperty("axion.crates.dir"), "ax-model", "src", "dm", "commands.rs");
        String rust = Files.readString(source, StandardCharsets.UTF_8);
        assertTrue(rust.contains("pub const SET_VEHICLE_INPUT: u32 = " + SimCommandStream.OP_SET_VEHICLE_INPUT + ";"));
        Matcher taille = Pattern.compile("impl SetVehicleInput \\{[^}]*?pub const BYTES: usize = (\\d+);").matcher(rust);
        assertTrue(taille.find(), "SetVehicleInput::BYTES dans commands.rs");
        assertEquals(Integer.parseInt(taille.group(1)), SimCommandStream.SET_VEHICLE_INPUT_BYTES);
        assertTrue(rust.contains("pub const DRIVER: u32 = 1 << 0;"));
        assertTrue(rust.contains("pub const REPLAY: u32 = 1 << " + Integer.numberOfTrailingZeros(
                SimCommandStream.VEHICLE_INPUT_REPLAY) + ";"));
        String vehicule = Files.readString(source.resolveSibling("vehicle.rs"), StandardCharsets.UTF_8);
        assertTrue(vehicule.contains("pub mod native_input_flags {"));
        assertTrue(vehicule.contains("pub const IGNITION: u8 = 1 << " + Integer.numberOfTrailingZeros(
                SimCommandStream.VEHICLE_INPUT_IGNITION) + ";"), "le bit du contact, au natif");
        assertTrue(vehicule.contains("1 << (" + SimCommandStream.VEHICLE_INPUT_MOTORS_SHIFT + " + rank)"),
                "le premier bit des moteurs, au natif");
    }

    @Test
    void encodeLEnergieD_UnVehicule() throws IOException {
        // ADR-176 D3, ADR-182 : SetEnergy, 24 octets — handle, puis les 4 réserves.
        byte[] bytes = new SimCommandStream().setEnergy(7, 3, new float[] {12.5f, Float.NaN, 0f, 3f}).toBytes();
        assertEquals(8 + 8 + SimCommandStream.SET_ENERGY_BYTES, bytes.length);
        ByteBuffer b = wrap(bytes);
        assertEquals(SimCommandStream.OP_SET_ENERGY, b.getInt(8), "opcode");
        assertEquals(24, b.getInt(12), "payload_len");
        assertEquals(7, b.getInt(16), "handle.index");
        assertEquals(3, b.getInt(20), "handle.generation");
        assertEquals(12.5f, b.getFloat(24), "réserve 0");
        assertTrue(Float.isNaN(b.getFloat(28)), "NaN garde la réserve 1");
        assertEquals(3f, b.getFloat(36), "réserve 3");
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().setEnergy(7, 3, new float[2]));
        Path source = Path.of(System.getProperty("axion.crates.dir"), "ax-model", "src", "dm", "commands.rs");
        String rust = Files.readString(source, StandardCharsets.UTF_8);
        assertTrue(rust.contains("pub const SET_ENERGY: u32 = " + SimCommandStream.OP_SET_ENERGY + ";"));
        Matcher taille = Pattern.compile("impl SetEnergy \\{[^}]*?pub const BYTES: usize = (\\d+);").matcher(rust);
        assertTrue(taille.find(), "SetEnergy::BYTES dans commands.rs");
        assertEquals(Integer.parseInt(taille.group(1)), SimCommandStream.SET_ENERGY_BYTES);
    }

    @Test
    void encodeLeCoupleDesRoues() throws IOException {
        // R-1082, ADR-167 D9 : SetWheelTorques, 12 octets — handle, nombre de couples — puis les couples.
        byte[] bytes = new SimCommandStream().setWheelTorques(7, 3, new float[] {0f, 0f, 150f, -20f})
                .removeAssembly(9, 1).toBytes();
        assertEquals(8 + (8 + 32) + (8 + 8), bytes.length, "28 octets de payload, complétés à 32");
        ByteBuffer b = wrap(bytes);
        assertEquals(SimCommandStream.OP_SET_WHEEL_TORQUES, b.getInt(8), "opcode");
        assertEquals(12 + 4 * 4, b.getInt(12), "payload_len, couples compris");
        assertEquals(7, b.getInt(16), "handle.index");
        assertEquals(4, b.getShort(16 + 8), "count");
        assertEquals(150f, b.getFloat(16 + 12 + 8), "troisième roue");
        assertEquals(SimCommandStream.OP_REMOVE_ASSEMBLY, b.getInt(8 + 8 + 32), "commande suivante, alignée");
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().setWheelTorques(7, 3, new float[33]));

        Path source = Path.of(System.getProperty("axion.crates.dir"), "ax-model", "src", "dm", "commands.rs");
        String rust = Files.readString(source, StandardCharsets.UTF_8);
        assertTrue(rust.contains("pub const SET_WHEEL_TORQUES: u32 = " + SimCommandStream.OP_SET_WHEEL_TORQUES + ";"));
        Matcher taille = Pattern.compile("impl SetWheelTorques \\{[^}]*?pub const BYTES: usize = (\\d+);").matcher(rust);
        assertTrue(taille.find(), "SetWheelTorques::BYTES dans commands.rs");
        assertEquals(Integer.parseInt(taille.group(1)), SimCommandStream.SET_WHEEL_TORQUES_BYTES);
    }

    @Test
    void t973EncodeLaCommandeDesSurfacesMobilesAuBitPres() throws IOException {
        // ADR-216 D6 : SetMovingSurfaces, opcode 63, 12 octets — handle, nombre, 2 octets à 0 —, puis une commande f32 par
        // surface ; la commande suivante commence alignée sur 8 octets.
        byte[] bytes = new SimCommandStream().setMovingSurfaces(7, 3, new float[] {1f, -0.5f, 0f})
                .removeAssembly(9, 1).toBytes();
        ByteBuffer b = wrap(bytes);
        assertEquals(63, SimCommandStream.OP_SET_MOVING_SURFACES);
        assertEquals(SimCommandStream.OP_SET_MOVING_SURFACES, b.getInt(8), "opcode");
        assertEquals(12 + 3 * 4, b.getInt(12), "payload_len");
        assertEquals(7, b.getInt(16), "handle.index");
        assertEquals(3, b.getInt(20), "handle.generation");
        assertEquals(3, b.getShort(24), "count");
        assertEquals(0, b.getShort(26), "réservé");
        assertEquals(Float.floatToRawIntBits(1f), b.getInt(28));
        assertEquals(Float.floatToRawIntBits(-0.5f), b.getInt(32));
        assertEquals(Float.floatToRawIntBits(0f), b.getInt(36));
        assertEquals(SimCommandStream.OP_REMOVE_ASSEMBLY, b.getInt(8 + 8 + 24), "commande suivante, alignée");
        assertThrows(IllegalArgumentException.class,
                () -> new SimCommandStream().setMovingSurfaces(7, 3, new float[17]));

        Path source = Path.of(System.getProperty("axion.crates.dir"), "ax-model", "src", "dm", "commands.rs");
        String rust = Files.readString(source, StandardCharsets.UTF_8);
        assertTrue(rust.contains("pub const SET_MOVING_SURFACES: u32 = " + SimCommandStream.OP_SET_MOVING_SURFACES + ";"));
        Matcher taille = Pattern.compile("impl SetMovingSurfaces \\{[^}]*?pub const BYTES: usize = (\\d+);").matcher(rust);
        assertTrue(taille.find(), "SetMovingSurfaces::BYTES dans commands.rs");
        assertEquals(Integer.parseInt(taille.group(1)), SimCommandStream.SET_MOVING_SURFACES_BYTES);
        assertTrue(rust.contains("pub const MAX_SET_MOVING_SURFACES: u16 = " + SimCommandStream.MAX_MOVING_SURFACES + ";"));
    }

    @Test
    void adr204EncodeLaCommandeDesPropulseurs() throws IOException {
        // ADR-204 D3, D8 : SetThrusters, 12 octets — handle, nombre, drapeaux —, puis les commandes, puis les niveaux.
        byte[] bytes = new SimCommandStream().setThrusters(7, 3, new float[] {0.5f, -1f}, new float[] {0.25f, 0f})
                .removeAssembly(9, 1).toBytes();
        ByteBuffer b = wrap(bytes);
        assertEquals(SimCommandStream.OP_SET_THRUSTERS, b.getInt(8), "opcode");
        assertEquals(12 + 4 * 4, b.getInt(12), "payload_len, niveaux compris");
        assertEquals(7, b.getInt(16), "handle.index");
        assertEquals(2, b.getShort(24), "count");
        assertEquals(SimCommandStream.THRUSTERS_LEVELS, b.getShort(26), "drapeau LEVELS");
        assertEquals(0.5f, b.getFloat(28));
        assertEquals(-1f, b.getFloat(32));
        assertEquals(0.25f, b.getFloat(36), "premier niveau");
        assertEquals(SimCommandStream.OP_REMOVE_ASSEMBLY, b.getInt(8 + 8 + 32), "commande suivante, alignée");
        ByteBuffer seules = wrap(new SimCommandStream().setThrusters(7, 3, new float[] {0.5f}, null).toBytes());
        assertEquals(12 + 4, seules.getInt(12), "sans niveaux");
        assertEquals(0, seules.getShort(26), "sans drapeau");
        assertThrows(IllegalArgumentException.class,
                () -> new SimCommandStream().setThrusters(7, 3, new float[17], null));
        assertThrows(IllegalArgumentException.class,
                () -> new SimCommandStream().setThrusters(7, 3, new float[2], new float[1]));

        Path source = Path.of(System.getProperty("axion.crates.dir"), "ax-model", "src", "dm", "commands.rs");
        String rust = Files.readString(source, StandardCharsets.UTF_8);
        assertTrue(rust.contains("pub const SET_THRUSTERS: u32 = " + SimCommandStream.OP_SET_THRUSTERS + ";"));
        Matcher taille = Pattern.compile("impl SetThrusters \\{[^}]*?pub const BYTES: usize = (\\d+);").matcher(rust);
        assertTrue(taille.find(), "SetThrusters::BYTES dans commands.rs");
        assertEquals(Integer.parseInt(taille.group(1)), SimCommandStream.SET_THRUSTERS_BYTES);
        assertTrue(rust.contains("pub const LEVELS: u16 = 1 << 0;"), "le drapeau LEVELS du natif");
    }

    @Test
    void encodeLesParametresDUneInstance() throws IOException {
        // ADR-167 D6, ADR-182 D4 et F, ADR-188 D5, ADR-204 D2, ADR-215 D7 : SetParameters, 248 octets — handle, cinquante-neuf f32,
        // nombre de rapports — puis les rapports.
        float[] valeurs = new float[SimCommandStream.PARAMETER_FIELDS.size()];
        java.util.Arrays.fill(valeurs, Float.NaN);
        valeurs[0] = 1100f;
        valeurs[1] = 390f;
        byte[] bytes = new SimCommandStream().setParameters(7, 3, valeurs, new float[] {-3.2f, 0f, 3.5f})
                .removeAssembly(9, 1).toBytes();
        assertEquals(8 + (8 + 264) + (8 + 8), bytes.length, "260 octets de payload, complétés à 264");
        ByteBuffer b = wrap(bytes);
        assertEquals(SimCommandStream.OP_SET_PARAMETERS, b.getInt(8), "opcode");
        assertEquals(248 + 3 * 4, b.getInt(12), "payload_len, rapports compris");
        assertEquals(7, b.getInt(16), "handle.index");
        assertEquals(1100f, b.getFloat(24), "mass");
        assertEquals(390f, b.getFloat(28), "torque");
        assertTrue(Float.isNaN(b.getFloat(32)), "max_rpm : la base");
        assertEquals(3, b.getShort(16 + 244), "gear_count");
        assertEquals(-3.2f, b.getFloat(16 + 248), "premier rapport");
        assertEquals(3.5f, b.getFloat(16 + 256), "dernier rapport");
        assertEquals(SimCommandStream.OP_REMOVE_ASSEMBLY, b.getInt(8 + 8 + 264), "commande suivante, alignée");
        assertThrows(IllegalArgumentException.class,
                () -> new SimCommandStream().setParameters(7, 3, new float[3], new float[0]));

        Path source = Path.of(System.getProperty("axion.crates.dir"), "ax-model", "src", "dm", "commands.rs");
        String rust = Files.readString(source, StandardCharsets.UTF_8);
        assertTrue(rust.contains("pub const SET_PARAMETERS: u32 = " + SimCommandStream.OP_SET_PARAMETERS + ";"));
        Matcher taille = Pattern.compile("impl SetParameters \\{[^}]*?pub const BYTES: usize = (\\d+);").matcher(rust);
        assertTrue(taille.find(), "SetParameters::BYTES dans commands.rs");
        assertEquals(Integer.parseInt(taille.group(1)), SimCommandStream.SET_PARAMETERS_BYTES);
        // L'ordre des champs : celui de la struct Rust, nom pour nom.
        Matcher struct = Pattern.compile("pub struct SetParameters \\{(.*?)\\R\\}", Pattern.DOTALL).matcher(rust);
        assertTrue(struct.find());
        Matcher champ = Pattern.compile("pub (\\w+): f32,").matcher(struct.group(1));
        java.util.List<String> champs = new java.util.ArrayList<>();
        while (champ.find()) {
            champs.add(champ.group(1));
        }
        assertEquals(java.util.List.of("mass", "torque", "max_rpm", "final_drive", "shift_time", "brake_front",
                "brake_rear", "handbrake", "grip", "stiffness", "damping", "max_angle", "drag", "downforce_front",
                "downforce_rear", "balance_assist", "balance_max_torque", "legs_max_force", "legs_speed_scale"), champs);
        assertTrue(struct.group(1).contains("pub motor_torque: [f32; 4],"), "puis le couple des quatre moteurs");
        assertTrue(struct.group(1).contains("pub motor_regen: [f32; 4],"), "puis leur récupération");
        assertTrue(struct.group(1).contains("pub coupling_ratio: [f32; super::joints::MAX_COUPLINGS],"),
                "puis le rapport des seize couplages");
        assertTrue(struct.group(1).contains("pub thruster_max_thrust: [f32; super::vehicle::MAX_THRUSTERS],"),
                "puis la poussée des seize propulseurs (ADR-204 D2)");
        assertEquals(java.util.List.of("mass", "engine.torque", "engine.max_rpm", "transmission.final_drive",
                "transmission.shift_time", "brakes.front", "brakes.rear", "brakes.handbrake", "tires.grip",
                "suspension.stiffness", "suspension.damping", "steering.max_angle", "aero.drag", "aero.downforce_front",
                "aero.downforce_rear", "motor#0", "motor#1", "motor#2", "motor#3", "regen#0", "regen#1", "regen#2",
                "regen#3", "coupling#0", "coupling#1", "coupling#2", "coupling#3", "coupling#4", "coupling#5",
                "coupling#6", "coupling#7", "coupling#8", "coupling#9", "coupling#10", "coupling#11", "coupling#12",
                "coupling#13", "coupling#14", "coupling#15", "thruster#0", "thruster#1", "thruster#2", "thruster#3",
                "thruster#4", "thruster#5", "thruster#6", "thruster#7", "thruster#8", "thruster#9", "thruster#10",
                "thruster#11", "thruster#12", "thruster#13", "thruster#14", "thruster#15", "balance.assist",
                "balance.max_torque", "legs.max_force", "legs.speed_scale"), SimCommandStream.PARAMETER_FIELDS,
                "un paramètre par champ, dans le même ordre ; les moteurs, les couplages et les propulseurs par leur rang");
    }

    @Test
    void encodeLaCommandeDUnMarcheur() throws IOException {
        // ADR-219 D3, D9 : SetLegCommand, 32 octets — handle, pas de côté, hauteur, avance, virage, allure (i16), nombre, drapeaux — puis un pied
        // imposé de 32 octets : patte, drapeaux, 4 octets à 0, le point en f64.
        byte[] bytes = new SimCommandStream().setLegCommand(7, 3, 0.75f, null, 0.5f, -0.25f,
                SimCommandStream.LEG_GAIT_AUTO,
                java.util.List.of(new SimCommandStream.LegFoot(2, 10.5, 64.0, -3.25))).toBytes();
        assertEquals(8 + 8 + 64, bytes.length, "64 octets de payload");
        ByteBuffer b = wrap(bytes);
        assertEquals(SimCommandStream.OP_SET_LEG_COMMAND, b.getInt(8), "opcode");
        assertEquals(64, b.getInt(12), "payload_len");
        assertEquals(7, b.getInt(16), "handle.index");
        assertEquals(3, b.getInt(20), "handle.generation");
        assertEquals(0.5f, b.getFloat(24), "strafe");
        assertEquals(-0.25f, b.getFloat(28), "height");
        assertEquals(0.75f, b.getFloat(32), "avance");
        assertEquals(0f, b.getFloat(36), "virage absent");
        assertEquals(-1, b.getShort(40), "allure : le moteur choisit");
        assertEquals(1, b.getShort(42), "un pied");
        assertEquals(SimCommandStream.LEG_COMMAND_FORWARD, b.getInt(44), "drapeaux : l'avance seule");
        assertEquals(2, b.getShort(48), "patte");
        assertEquals(SimCommandStream.LEG_FOOT_TARGET, b.getShort(50), "drapeaux du pied");
        assertEquals(10.5, b.getDouble(56), "x du point");
        assertEquals(64.0, b.getDouble(64), "y du point");
        assertEquals(-3.25, b.getDouble(72), "z du point");
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().setLegCommand(1, 1, null, null, 0f,
                0f, -2, java.util.List.of()));
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().setLegCommand(1, 1, null, null, 0f,
                0f, 0,
                java.util.Collections.nCopies(SimCommandStream.MAX_LEG_FOOT_ORDERS + 1,
                        new SimCommandStream.LegFoot(0, 0, 0, 0))));

        String rust = Files.readString(Path.of(System.getProperty("axion.crates.dir"), "ax-model", "src", "dm",
                "commands.rs"), StandardCharsets.UTF_8);
        assertTrue(rust.contains("pub const SET_LEG_COMMAND: u32 = " + SimCommandStream.OP_SET_LEG_COMMAND + ";"));
        assertTrue(rust.contains("pub const MAX_LEG_FOOT_ORDERS: u16 = " + SimCommandStream.MAX_LEG_FOOT_ORDERS + ";"));
        Matcher tete = Pattern.compile("impl SetLegCommand \\{[^}]*?pub const BYTES: usize = (\\d+);").matcher(rust);
        assertTrue(tete.find(), "SetLegCommand::BYTES dans commands.rs");
        assertEquals(Integer.parseInt(tete.group(1)), SimCommandStream.SET_LEG_COMMAND_BYTES);
        Matcher pied = Pattern.compile("impl LegFootOrder \\{[^}]*?pub const BYTES: usize = (\\d+);").matcher(rust);
        assertTrue(pied.find(), "LegFootOrder::BYTES dans commands.rs");
        assertEquals(Integer.parseInt(pied.group(1)), SimCommandStream.LEG_FOOT_ORDER_BYTES);
    }

    @Test
    void unRangDeJointHorsU16EstRefuse() {
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().jamJoint(1, 1, -1, 0.0f));
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().jamJoint(1, 1, 0x10000, 0.0f));
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().breakJoint(1, 1, -1));
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().breakJoint(1, 1, 0x10000));
    }

    @Test
    void mergeConcateneLesCommandes() {
        SimCommandStream a = new SimCommandStream().removeAssembly(1, 1);
        SimCommandStream b = new SimCommandStream()
                .setDimensionEnv(0L, new float[] {0, -9.81f, 0}, new float[] {0, 0, 0}, 0, 0, false);
        a.merge(b);
        assertEquals(2, a.count(), "les deux commandes sont présentes");
        byte[] bytes = a.toBytes();
        assertEquals(SimCommandStream.OP_REMOVE_ASSEMBLY, wrap(bytes).getInt(8), "première commande");
        // Seconde commande : après l'en-tête de flux + REMOVE_ASSEMBLY (8 + 8).
        int second = 8 + (8 + 8);
        assertEquals(SimCommandStream.OP_SET_DIMENSION_ENV, wrap(bytes).getInt(second), "seconde commande");
    }

    @Test
    void encodeUneCommandeSetObservers() {
        // ADR-123 §2 : en-tête (16 o) puis count × [f64;3].
        byte[] bytes = new SimCommandStream()
                .setObservers(3L, new double[][] {{1.5, 64.0, -3.25}, {1.0e6, 70.0, 2.0e5}})
                .toBytes();
        assertEquals(8 + 8 + 16 + 2 * 24, bytes.length);
        ByteBuffer b = wrap(bytes);
        assertEquals(11, b.getInt(8), "opcode");
        assertEquals(16 + 48, b.getInt(12), "payload_len");
        assertEquals(3L, b.getLong(16), "dimension");
        assertEquals(2, b.getInt(24), "count");
        assertEquals(0, b.getInt(28), "_pad");
        assertEquals(1.5, b.getDouble(32), "positions[0].x");
        assertEquals(64.0, b.getDouble(40), "positions[0].y");
        assertEquals(-3.25, b.getDouble(48), "positions[0].z");
        assertEquals(1.0e6, b.getDouble(56), "positions[1].x");
        assertEquals(2.0e5, b.getDouble(72), "positions[1].z");
    }

    @Test
    void encodeUneCommandeSetEntityProxies() {
        // ADR-123 §5 : en-tête (16 o) puis count × EntityProxyDesc (56 o, alignement 8).
        SimCommandStream.EntityProxy vache = new SimCommandStream.EntityProxy(
                42,
                new double[] {10.5, 64.9, -3.5},
                new float[] {0.45f, 0.7f, 0.45f},
                new float[] {1.0f, -2.0f, 0.5f},
                SimCommandStream.PROXY_CAPSULE);
        byte[] bytes = new SimCommandStream().setEntityProxies(7L, java.util.List.of(vache)).toBytes();
        assertEquals(8 + 8 + 16 + 56, bytes.length);
        ByteBuffer b = wrap(bytes);
        assertEquals(12, b.getInt(8), "opcode");
        assertEquals(16 + 56, b.getInt(12), "payload_len");
        assertEquals(7L, b.getLong(16), "dimension");
        assertEquals(1, b.getInt(24), "count");
        assertEquals(0, b.getInt(28), "_pad");
        int desc = 32;
        assertEquals(10.5, b.getDouble(desc), "center.x @0");
        assertEquals(64.9, b.getDouble(desc + 8), "center.y @8");
        assertEquals(-3.5, b.getDouble(desc + 16), "center.z @16");
        assertEquals(0.45f, b.getFloat(desc + 24), "half_extents.x @24");
        assertEquals(0.7f, b.getFloat(desc + 28), "half_extents.y @28");
        assertEquals(1.0f, b.getFloat(desc + 36), "velocity.x @36");
        assertEquals(0.5f, b.getFloat(desc + 44), "velocity.z @44");
        assertEquals(42, b.getInt(desc + 48), "entity @48");
        assertEquals(SimCommandStream.PROXY_CAPSULE, b.get(desc + 52), "shape @52");
        assertEquals(0, b.get(desc + 53), "_pad @53");
        assertEquals(0, b.getShort(desc + 54), "mass_hg @54 : infinie");
        // ADR-178 D6 : la masse d'un joueur, en hectogrammes.
        SimCommandStream.EntityProxy joueur = new SimCommandStream.EntityProxy(7, new double[3],
                new float[] {0.3f, 0.9f, 0.3f}, new float[3], SimCommandStream.PROXY_CAPSULE, 80.0);
        ByteBuffer c = wrap(new SimCommandStream().setEntityProxies(0L, java.util.List.of(joueur)).toBytes());
        assertEquals(800, c.getShort(desc + 54) & 0xFFFF, "80 kg");
        for (double fautive : new double[] {-1.0, 6554.0, Double.NaN}) {
            assertThrows(IllegalArgumentException.class, () -> new SimCommandStream.EntityProxy(1, new double[3],
                    new float[] {1, 1, 1}, new float[3], 0, fautive), String.valueOf(fautive));
        }
    }

    @Test
    void lesPlafondsEtLesFormesSontRefusesAvantLeNatif() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new SimCommandStream().setObservers(0L, new double[SimCommandStream.MAX_OBSERVERS + 1][3]));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SimCommandStream().setObservers(0L, new double[][] {{0.0, 0.0}}));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SimCommandStream.EntityProxy(1, new double[3], new float[3], new float[3], 2));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SimCommandStream.EntityProxy(1, new double[2], new float[3], new float[3], 0));
        SimCommandStream.EntityProxy une =
                new SimCommandStream.EntityProxy(1, new double[3], new float[] {1, 1, 1}, new float[3], 0);
        java.util.List<SimCommandStream.EntityProxy> trop =
                java.util.Collections.nCopies(SimCommandStream.MAX_ENTITY_PROXIES + 1, une);
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().setEntityProxies(0L, trop));
    }

    @Test
    void encodeUneCommandeSetPhysicsMaterials() {
        // ADR-149 : l'en-tête (nombre, réservé), puis les entrées DM-07 telles quelles ; le flux est
        // au schéma courant, 3 depuis ADR-151.
        byte[] entries = new byte[2 * SimCommandStream.PHYSICS_MATERIAL_BYTES];
        entries[8] = 0x11;
        entries[SimCommandStream.PHYSICS_MATERIAL_BYTES + 8] = 0x22;
        byte[] bytes = new SimCommandStream().setPhysicsMaterials(entries, 2).toBytes();
        assertEquals(8 + 8 + 8 + entries.length, bytes.length);
        ByteBuffer b = wrap(bytes);
        assertEquals(SimCommandStream.CURRENT_SCHEMA, b.getInt(0), "schéma du flux");
        assertEquals(SimCommandStream.OP_SET_PHYSICS_MATERIALS, b.getInt(8), "opcode");
        assertEquals(13, SimCommandStream.OP_SET_PHYSICS_MATERIALS);
        assertEquals(8 + entries.length, b.getInt(12), "payload_len");
        assertEquals(2, b.getInt(16), "count");
        assertEquals(0, b.getInt(20), "réservé");
        assertEquals(0x11, b.get(24 + 8));
        assertEquals(0x22, b.get(24 + SimCommandStream.PHYSICS_MATERIAL_BYTES + 8));

        // Une table incohérente, un index hors d'un u16 : refusés avant la frontière.
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().setPhysicsMaterials(new byte[119], 1));
        assertThrows(IllegalArgumentException.class,
                () -> new SimCommandStream().setWorldCollision(0L, new int[] {0, 0, 0}, new float[0][], 0x10000));
    }

    @Test
    void encodeUneCommandeAnimateAssembly() {
        byte[] bytes = new SimCommandStream()
                .animateAssembly(5, 1, 40.5, 4, 2, 0, 0f, 0f, 1f, 0.5f, new int[] {3, 7})
                .toBytes();
        ByteBuffer b = wrap(bytes);
        assertEquals(SimCommandStream.OP_ANIMATE_ASSEMBLY, b.getInt(8));
        assertEquals(SimCommandStream.ANIMATE_ASSEMBLY_BYTES + 8, b.getInt(12), "payload et masque");
        assertEquals(5, b.getInt(16));
        assertEquals(1, b.getInt(20));
        assertEquals(40.5, b.getDouble(24), "tick");
        assertEquals(4, b.getInt(32), "action");
        assertEquals(2, b.getInt(36), "couche");
        assertEquals(1f, b.getFloat(52), "vitesse");
        assertEquals(2, b.getInt(56), "nodes du masque");
        assertEquals(0.5f, b.getFloat(60), "temps de clip");
        assertEquals(3, b.getInt(16 + SimCommandStream.ANIMATE_ASSEMBLY_BYTES));
        assertEquals(7, b.getInt(16 + SimCommandStream.ANIMATE_ASSEMBLY_BYTES + 4));
    }

    @Test
    void encodeLesCommandesDeLaPrediction() throws IOException {
        // ADR-168 D1 : SetSimMode (4 octets), SetStateExport (12), SetAssemblyState (12, puis le bloc).
        byte[] bloc = new byte[16];
        bloc[0] = 1;
        byte[] bytes = new SimCommandStream().setSimMode(SimCommandStream.SIM_MODE_CLIENT_PREDICTED)
                .setStateExport(7, 3, true).setAssemblyState(7, 3, bloc).toBytes();
        assertEquals(8 + (8 + 8) + (8 + 16) + (8 + 28 + 4), bytes.length, "chaque payload complété à 8");
        ByteBuffer b = wrap(bytes);
        assertEquals(SimCommandStream.OP_SET_SIM_MODE, b.getInt(8));
        assertEquals(4, b.getInt(12));
        assertEquals(SimCommandStream.SIM_MODE_CLIENT_PREDICTED, b.getInt(16));
        assertEquals(SimCommandStream.OP_SET_STATE_EXPORT, b.getInt(24));
        assertEquals(12, b.getInt(28));
        assertEquals(1, b.getInt(32 + 8), "exporter");
        assertEquals(SimCommandStream.OP_SET_ASSEMBLY_STATE, b.getInt(48));
        assertEquals(12 + 16, b.getInt(52), "payload_len, bloc compris");
        assertEquals(16, b.getInt(56 + 8), "longueur du bloc");
        assertEquals(1, b.get(56 + 12), "le bloc, tel quel");
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().setSimMode(3));
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().setAssemblyState(7, 3, new byte[12]),
                "un bloc d'état est un multiple de 8 octets");
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().setAssemblyState(7, 3,
                new byte[SimCommandStream.MAX_ASSEMBLY_STATE_BYTES + 8]));

        Path crates = Path.of(System.getProperty("axion.crates.dir"));
        String commandes = Files.readString(crates.resolve("ax-model/src/dm/commands.rs"), StandardCharsets.UTF_8);
        assertTrue(commandes.contains("pub const SET_SIM_MODE: u32 = " + SimCommandStream.OP_SET_SIM_MODE + ";"));
        assertTrue(commandes.contains("pub const SET_STATE_EXPORT: u32 = " + SimCommandStream.OP_SET_STATE_EXPORT + ";"));
        assertTrue(commandes.contains("pub const SET_ASSEMBLY_STATE: u32 = " + SimCommandStream.OP_SET_ASSEMBLY_STATE
                + ";"));
        assertTrue(commandes.contains("pub const CLIENT_PREDICTED: u32 = " + SimCommandStream.SIM_MODE_CLIENT_PREDICTED
                + ";"));
        String etat = Files.readString(crates.resolve("ax-physics/src/world/state.rs"), StandardCharsets.UTF_8);
        java.util.function.ToIntFunction<String> constante = nom -> {
            Matcher m = Pattern.compile("pub const " + nom + ": usize = (\\d+);").matcher(etat);
            assertTrue(m.find(), nom);
            return Integer.parseInt(m.group(1));
        };
        assertEquals(constante.applyAsInt("HEADER_BYTES") + 64 * constante.applyAsInt("BODY_BYTES")
                + 128 * constante.applyAsInt("JOINT_BYTES") + 16 * constante.applyAsInt("COUPLING_BYTES")
                + constante.applyAsInt("VEHICLE_BYTES")
                + 32 * constante.applyAsInt("WHEEL_BYTES") + 16 * constante.applyAsInt("THRUSTER_BYTES")
                + 8 * constante.applyAsInt("TRACK_BYTES")
                + constante.applyAsInt("WALKER_BYTES") + 32 * constante.applyAsInt("LEG_BYTES")
                + 32 * constante.applyAsInt("SURFACE_BYTES")
                + 16 * constante.applyAsInt("ENVELOPE_BYTES")
                + 32 * constante.applyAsInt("BOGIE_BYTES")
                + 16 * constante.applyAsInt("MOVING_SURFACE_BYTES"),
                SimCommandStream.MAX_ASSEMBLY_STATE_BYTES,
                "le plus grand bloc, miroir de world::state::MAX_STATE_BYTES");
    }

    @Test
    void ecritLesProxiesDuMondePredit() throws Exception {
        // ADR-168, précision 6c-C2 : CREATE_ASSEMBLY porte KINEMATIC ; SET_ASSEMBLY_POSE, l'en-tête puis 48 octets par
        // corps — node, réservé, position f64×3, rotation f32×4.
        byte[] bytes = new SimCommandStream()
                .createKinematicAssembly(7, 3, 0L, new double[] {1, 2, 3}, new float[] {0f, 0f, 0f, 1f}, 0xABCDL)
                .createAssembly(8, 1, 0L, new double[] {0, 0, 0}, new float[] {0f, 0f, 0f, 1f}, 0xABCDL)
                .setAssemblyPose(7, 3, java.util.List.of(new SimCommandStream.KinematicPose(5,
                        new double[] {10.5, 64, -2}, new float[] {0f, 0.5f, 0f, 0.8660254f})))
                .toBytes();
        ByteBuffer b = ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int creation = 8;
        assertEquals(SimCommandStream.OP_CREATE_ASSEMBLY, b.getInt(creation));
        assertEquals(SimCommandStream.CREATE_ASSEMBLY_KINEMATIC, b.get(creation + 8 + 64) & 0xFF, "le proxy");
        int suivante = creation + 8 + b.getInt(creation + 4);
        assertEquals(SimCommandStream.OP_CREATE_ASSEMBLY, b.getInt(suivante));
        assertEquals(0, b.get(suivante + 8 + 64), "le drapeau ne déborde pas sur la création suivante");
        int pose = suivante + 8 + b.getInt(suivante + 4);
        assertEquals(SimCommandStream.OP_SET_ASSEMBLY_POSE, b.getInt(pose));
        assertEquals(SimCommandStream.SET_ASSEMBLY_POSE_BYTES + SimCommandStream.ASSEMBLY_BODY_POSE_BYTES,
                b.getInt(pose + 4));
        int p = pose + 8;
        assertEquals(7, b.getInt(p));
        assertEquals(3, b.getInt(p + 4));
        assertEquals(1, b.getInt(p + 8));
        assertEquals(5, b.getInt(p + 16), "node");
        assertEquals(10.5, b.getDouble(p + 24));
        assertEquals(-2.0, b.getDouble(p + 40));
        assertEquals(0.8660254f, b.getFloat(p + 60));
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().setAssemblyPose(7, 3,
                java.util.Collections.nCopies(SimCommandStream.MAX_ASSEMBLY_BODIES + 1,
                        new SimCommandStream.KinematicPose(0, new double[3], new float[] {0f, 0f, 0f, 1f}))));

        Path crates = Path.of(System.getProperty("axion.crates.dir"));
        String commandes = Files.readString(crates.resolve("ax-model/src/dm/commands.rs"), StandardCharsets.UTF_8);
        assertTrue(commandes.contains("pub const SET_ASSEMBLY_POSE: u32 = " + SimCommandStream.OP_SET_ASSEMBLY_POSE
                + ";"));
        assertTrue(commandes.contains("pub const KINEMATIC: u8 = 1 << 4;")
                && SimCommandStream.CREATE_ASSEMBLY_KINEMATIC == 1 << 4);
        assertTrue(commandes.contains("pub const ENGINE_RUNNING: u8 = 1 << 5;")
                && SimCommandStream.CREATE_ASSEMBLY_ENGINE_RUNNING == 1 << 5);
        assertTrue(commandes.contains("pub const MAX_ASSEMBLY_BODIES: usize = " + SimCommandStream.MAX_ASSEMBLY_BODIES
                + ";"));
    }

    @Test
    void litLaSectionDesEtatsExportes() {
        // ADR-168 D1 : le nombre d'entrées, puis chacune — handle, longueur, statut, bloc aligné sur 8.
        ByteBuffer section = ByteBuffer.allocate(8 + 16 + 16 + 16 + 8).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        section.putInt(2).putInt(0);
        section.putInt(7).putInt(1).putInt(16).putInt(AssemblyStateReport.OK);
        for (int i = 0; i < 16; i++) {
            section.put((byte) i);
        }
        section.putInt(9).putInt(2).putInt(3).putInt(AssemblyStateReport.IRRECONCILABLE).put(new byte[] {1, 2, 3, 0, 0,
                0, 0, 0});
        java.util.List<AssemblyStateReport> lus = AssemblyStateReport.decodeSection(section, 0);
        assertEquals(2, lus.size());
        assertEquals(7, lus.get(0).handleIndex());
        assertEquals(16, lus.get(0).state().length);
        assertEquals(AssemblyStateReport.IRRECONCILABLE, lus.get(1).status());
        assertEquals(3, lus.get(1).state().length, "le bloc sans son bourrage");
        ByteBuffer tronquee = ByteBuffer.allocate(8 + 16 + 8).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        tronquee.putInt(1).putInt(0).putInt(7).putInt(1).putInt(16).putInt(0);
        assertEquals(java.util.List.of(), AssemblyStateReport.decodeSection(tronquee, 0), "tronquée : rien");
    }

    @Test
    void encodeLeMouilleDeLaRoute() throws IOException {
        // ADR-176 D5 : SetWet, 16 octets — handle, mouillé, 4 octets réservés à zéro.
        byte[] bytes = new SimCommandStream().setWet(7, 3, 0.625f).toBytes();
        assertEquals(8 + 8 + SimCommandStream.SET_WET_BYTES, bytes.length);
        ByteBuffer b = wrap(bytes);
        assertEquals(SimCommandStream.OP_SET_WET, b.getInt(8), "opcode");
        assertEquals(16, b.getInt(12), "payload_len");
        assertEquals(7, b.getInt(16), "handle.index");
        assertEquals(3, b.getInt(20), "handle.generation");
        assertEquals(0.625f, b.getFloat(24), "mouillé");
        assertEquals(0, b.getInt(28), "réservé");
        Path source = Path.of(System.getProperty("axion.crates.dir"), "ax-model", "src", "dm", "commands.rs");
        String rust = Files.readString(source, StandardCharsets.UTF_8);
        assertTrue(rust.contains("pub const SET_WET: u32 = " + SimCommandStream.OP_SET_WET + ";"));
        Matcher taille = Pattern.compile("impl SetWet \\{[^}]*?pub const BYTES: usize = (\\d+);").matcher(rust);
        assertTrue(taille.find(), "SetWet::BYTES dans commands.rs");
        assertEquals(Integer.parseInt(taille.group(1)), SimCommandStream.SET_WET_BYTES);
    }

    @Test
    void encodeLUsureD_UnPneu() throws IOException {
        // ADR-176 D4 : SetWear, 16 octets — handle, rang de la roue, usure.
        byte[] bytes = new SimCommandStream().setWear(7, 3, 2, 0.375f).toBytes();
        assertEquals(8 + 8 + SimCommandStream.SET_WEAR_BYTES, bytes.length);
        ByteBuffer b = wrap(bytes);
        assertEquals(SimCommandStream.OP_SET_WEAR, b.getInt(8), "opcode");
        assertEquals(16, b.getInt(12), "payload_len");
        assertEquals(7, b.getInt(16), "handle.index");
        assertEquals(3, b.getInt(20), "handle.generation");
        assertEquals(2, b.getInt(24), "rang de la roue");
        assertEquals(0.375f, b.getFloat(28), "usure");
        Path source = Path.of(System.getProperty("axion.crates.dir"), "ax-model", "src", "dm", "commands.rs");
        String rust = Files.readString(source, StandardCharsets.UTF_8);
        assertTrue(rust.contains("pub const SET_WEAR: u32 = " + SimCommandStream.OP_SET_WEAR + ";"));
        Matcher taille = Pattern.compile("impl SetWear \\{[^}]*?pub const BYTES: usize = (\\d+);").matcher(rust);
        assertTrue(taille.find(), "SetWear::BYTES dans commands.rs");
        assertEquals(Integer.parseInt(taille.group(1)), SimCommandStream.SET_WEAR_BYTES);
    }
}
