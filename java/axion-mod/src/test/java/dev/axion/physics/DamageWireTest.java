package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-236 D6, D8, D9 (T-1379) : la section du dommage de {@code SIM_OUT} 26 et les commandes qui l'alimentent. */
class DamageWireTest {

    private static ByteBuffer wrap(byte[] bytes) {
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static String rust(String... path) throws IOException {
        return Files.readString(Path.of(System.getProperty("axion.crates.dir"), path), StandardCharsets.UTF_8);
    }

    /** Une section d'un rapport dont chaque champ a une valeur qu'on reconnaît. */
    private static ByteBuffer section(int reports) {
        ByteBuffer b = ByteBuffer.allocate(8 + PartDamageReport.SECTION_HEADER_BYTES + reports * PartDamageReport.BYTES)
                .order(ByteOrder.LITTLE_ENDIAN);
        int base = 8;
        int[] header = {reports, 11, 12, 13, 14, 15, 16, 17};
        for (int i = 0; i < header.length; i++) {
            b.putInt(base + 4 * i, header[i]);
        }
        for (int r = 0; r < reports; r++) {
            int at = base + PartDamageReport.SECTION_HEADER_BYTES + r * PartDamageReport.BYTES;
            b.putInt(at, 7 + r).putInt(at + 4, 3).putShort(at + 8, (short) (2 + r)).put(at + 10, (byte) 1)
                    .put(at + 11, (byte) 3).putFloat(at + 12, 0.25f).putFloat(at + 16, 100f).putFloat(at + 20, 200f)
                    .putFloat(at + 24, 300f).putInt(at + 28, 42).putInt(at + 32, -5).put(at + 36, (byte) 4)
                    .put(at + 37, (byte) 0x82);
        }
        return b;
    }

    @Test
    @DisplayName("T-1379 : chaque champ du rapport se lit à l'offset où le natif l'écrit")
    void decode() {
        PartDamageReport.Section lue = PartDamageReport.decodeSection(section(2), 8);
        assertEquals(11, lue.processed());
        assertEquals(12, lue.deferred());
        assertEquals(13, lue.forcedMerges());
        assertEquals(14, lue.propagated());
        assertEquals(15, lue.roundingRejected());
        assertEquals(16, lue.noRegion());
        assertEquals(2, lue.reports().size());
        assertEquals(new PartDamageReport(8, 3, 3, 1, 3, 0.25f, 100f, 200f, 300f, 42, -5, 4, 0x82), lue.reports().get(1));
        assertEquals("HEAVY", PartDamageReport.STAGES.get(lue.reports().get(0).to()));
        assertEquals(PartDamageReport.SECTION_HEADER_BYTES + 2 * PartDamageReport.BYTES,
                PartDamageReport.sectionBytes(section(2), 8));
    }

    @Test
    @DisplayName("T-1379 : une section que le tampon ne couvre pas est vide, jamais lue hors de la charge")
    void tronquee() {
        ByteBuffer court = ByteBuffer.allocate(PartDamageReport.SECTION_HEADER_BYTES + PartDamageReport.BYTES - 1)
                .order(ByteOrder.LITTLE_ENDIAN);
        court.putInt(0, 1);
        assertSame(PartDamageReport.Section.EMPTY, PartDamageReport.decodeSection(court, 0));
        court.putInt(0, -1);
        assertSame(PartDamageReport.Section.EMPTY, PartDamageReport.decodeSection(court, 0));
        assertSame(PartDamageReport.Section.EMPTY, PartDamageReport.decodeSection(court, 4_000));
        assertSame(PartDamageReport.Section.EMPTY, PartDamageReport.decodeSection(court, -1));
        assertEquals(-1, PartDamageReport.sectionBytes(court, -4));
        assertEquals(PartDamageReport.SECTION_HEADER_BYTES, PartDamageReport.decodeSection(section(0), 8).reports().size()
                + PartDamageReport.SECTION_HEADER_BYTES);
    }

    @Test
    @DisplayName("T-1379 : la taille d'un rapport, celle de la section et celle de SIM_OUT sont celles du natif")
    void tailles() throws IOException {
        String report = rust("ax-model", "src", "dm", "damage.rs");
        Matcher taille = Pattern.compile("impl PartDamageReport \\{[^}]*?pub const BYTES: usize = (\\d+);").matcher(report);
        assertTrue(taille.find(), "PartDamageReport::BYTES dans damage.rs");
        assertEquals(Integer.parseInt(taille.group(1)), PartDamageReport.BYTES);
        Matcher sim = Pattern.compile("BufferKind::SimOut\\s*=>\\s*(\\d+)").matcher(rust("ax-model", "src", "buffer.rs"));
        assertTrue(sim.find(), "le schéma de SIM_OUT dans buffer.rs");
        assertEquals(27, Integer.parseInt(sim.group(1)), "la section du dommage ouvre le schéma 26 de SIM_OUT, le régime de l'arbre le 27");
    }

    @Test
    @DisplayName("T-1379 : SET_PART_HEALTH — handle, part, drapeau « toutes », fraction — et ses refus avant le natif")
    void setPartHealth() throws IOException {
        byte[] bytes = new SimCommandStream().setPartHealth(7, 3, 5, false, 0.5f).toBytes();
        assertEquals(8 + 8 + SimCommandStream.SET_PART_HEALTH_BYTES, bytes.length);
        ByteBuffer b = wrap(bytes);
        assertEquals(145, b.getInt(8), "opcode");
        assertEquals(SimCommandStream.OP_SET_PART_HEALTH, b.getInt(8));
        assertEquals(16, b.getInt(12), "payload_len");
        assertEquals(7, b.getInt(16));
        assertEquals(3, b.getInt(20));
        assertEquals(5, b.getShort(24));
        assertEquals(0, b.getShort(26), "une seule part");
        assertEquals(0.5f, b.getFloat(28));
        ByteBuffer toutes = wrap(new SimCommandStream().setPartHealth(7, 3, 0, true, 1f).toBytes());
        assertEquals(SimCommandStream.PART_HEALTH_ALL, toutes.getShort(26));
        for (float mauvaise : new float[] {-0.1f, 1.1f, Float.NaN}) {
            assertThrows(IllegalArgumentException.class,
                    () -> new SimCommandStream().setPartHealth(1, 1, 0, false, mauvaise), String.valueOf(mauvaise));
        }
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().setPartHealth(1, 1, 0x10000, false, 1f));
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().setPartHealth(1, 1, -1, false, 1f));
        String commands = rust("ax-model", "src", "dm", "commands.rs");
        assertTrue(commands.contains("pub const SET_PART_HEALTH: u32 = " + SimCommandStream.OP_SET_PART_HEALTH + ";"));
        Matcher taille = Pattern.compile("impl SetPartHealth \\{[^}]*?pub const BYTES: usize = (\\d+);")
                .matcher(rust("ax-model", "src", "dm", "damage.rs"));
        assertTrue(taille.find(), "SetPartHealth::BYTES");
        assertEquals(Integer.parseInt(taille.group(1)), SimCommandStream.SET_PART_HEALTH_BYTES);
    }

    @Test
    @DisplayName("T-1379 : QUEUE_EXPLOSION — dimension, centre, énergie, portée, auteur, source")
    void queueExplosion() throws IOException {
        byte[] bytes = new SimCommandStream()
                .queueExplosion(9L, new double[] {1.5, -2.5, 3.5}, 5000f, 8f, 77, 4).toBytes();
        assertEquals(8 + 8 + SimCommandStream.QUEUE_EXPLOSION_BYTES, bytes.length);
        ByteBuffer b = wrap(bytes);
        assertEquals(146, b.getInt(8));
        assertEquals(48, b.getInt(12));
        assertEquals(9L, b.getLong(16));
        assertEquals(1.5, b.getDouble(24));
        assertEquals(-2.5, b.getDouble(32));
        assertEquals(3.5, b.getDouble(40));
        assertEquals(5000f, b.getFloat(48));
        assertEquals(8f, b.getFloat(52));
        assertEquals(77, b.getInt(56));
        assertEquals(4, b.getShort(60));
        assertEquals(0, b.getShort(62));
        String commands = rust("ax-model", "src", "dm", "commands.rs");
        assertTrue(commands.contains("pub const QUEUE_EXPLOSION: u32 = " + SimCommandStream.OP_QUEUE_EXPLOSION + ";"));
        Matcher taille = Pattern.compile("impl QueueExplosion \\{[^}]*?pub const BYTES: usize = (\\d+);")
                .matcher(rust("ax-model", "src", "dm", "damage.rs"));
        assertTrue(taille.find(), "QueueExplosion::BYTES");
        assertEquals(Integer.parseInt(taille.group(1)), SimCommandStream.QUEUE_EXPLOSION_BYTES);
    }

    @Test
    @DisplayName("T-1503 : SET_DAMAGE_GATE et SET_DAMAGE_SCALES — dispositions, bornes refusées avant le natif, tailles du natif")
    void jugementEtMultiplicateurs() throws IOException {
        ByteBuffer gate = wrap(new SimCommandStream().setDamageGate(7, 3, 0.25f).toBytes());
        assertEquals(8 + 8 + SimCommandStream.SET_DAMAGE_GATE_BYTES, gate.limit());
        assertEquals(169, gate.getInt(8));
        assertEquals(16, gate.getInt(12));
        assertEquals(7, gate.getInt(16));
        assertEquals(3, gate.getInt(20));
        assertEquals(0.25f, gate.getFloat(24));
        assertEquals(0, gate.getInt(28));
        for (float mauvais : new float[] {-0.1f, 1.1f, Float.NaN, Float.POSITIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class,
                    () -> new SimCommandStream().setDamageGate(1, 1, mauvais), String.valueOf(mauvais));
        }
        ByteBuffer scales = wrap(new SimCommandStream().setDamageScales(9L, 0.5f, 2f, 16f).toBytes());
        assertEquals(8 + 8 + SimCommandStream.SET_DAMAGE_SCALES_BYTES, scales.limit());
        assertEquals(170, scales.getInt(8));
        assertEquals(24, scales.getInt(12));
        assertEquals(9L, scales.getLong(16));
        assertEquals(0.5f, scales.getFloat(24));
        assertEquals(2f, scales.getFloat(28));
        assertEquals(16f, scales.getFloat(32));
        assertEquals(0, scales.getInt(36));
        for (float mauvais : new float[] {-1f, 16.5f, Float.NaN}) {
            assertThrows(IllegalArgumentException.class,
                    () -> new SimCommandStream().setDamageScales(1L, 1f, mauvais, 1f), String.valueOf(mauvais));
            assertThrows(IllegalArgumentException.class,
                    () -> new SimCommandStream().setDamageScales(1L, mauvais, 1f, 1f), String.valueOf(mauvais));
            assertThrows(IllegalArgumentException.class,
                    () -> new SimCommandStream().setDamageScales(1L, 1f, 1f, mauvais), String.valueOf(mauvais));
        }
        String commands = rust("ax-model", "src", "dm", "commands.rs");
        assertTrue(commands.contains("pub const SET_DAMAGE_GATE: u32 = " + SimCommandStream.OP_SET_DAMAGE_GATE + ";"));
        assertTrue(commands.contains("pub const SET_DAMAGE_SCALES: u32 = " + SimCommandStream.OP_SET_DAMAGE_SCALES + ";"));
        String damage = rust("ax-model", "src", "dm", "damage.rs");
        Matcher porte = Pattern.compile("impl SetDamageGate \\{[^}]*?pub const BYTES: usize = (\\d+);").matcher(damage);
        assertTrue(porte.find(), "SetDamageGate::BYTES");
        assertEquals(Integer.parseInt(porte.group(1)), SimCommandStream.SET_DAMAGE_GATE_BYTES);
        Matcher echelles = Pattern.compile("impl SetDamageScales \\{[^}]*?pub const BYTES: usize = (\\d+);").matcher(damage);
        assertTrue(echelles.find(), "SetDamageScales::BYTES");
        assertEquals(Integer.parseInt(echelles.group(1)), SimCommandStream.SET_DAMAGE_SCALES_BYTES);
        Matcher borne = Pattern.compile("pub const MAX: f32 = (\\d+)\\.0;").matcher(damage);
        assertTrue(borne.find(), "SetDamageScales::MAX");
        assertEquals(16, Integer.parseInt(borne.group(1)), "la borne du natif est celle de la config et de l'API");
    }

    @Test
    @DisplayName("T-1379 : un impact de Minecraft va dans IMPACT_IN, pas dans le flux de commandes, et se compte à part")
    void externalImpact() throws IOException {
        SimCommandStream stream = new SimCommandStream().externalImpact(7, 3, new double[] {10.0, 64.5, -2.0},
                new float[] {0f, 1f, 0f}, 1800f, 0.25f, 40f, 12, 2, 0x0A, 9);
        assertEquals(1, stream.impactCount());
        assertEquals(0, stream.count(), "ce n'est pas une commande");
        assertEquals(8, stream.toBytes().length, "le flux de commandes ne porte que son en-tête");
        byte[] bytes = stream.impactBytes();
        assertEquals(SimCommandStream.EXTERNAL_IMPACT_BYTES, bytes.length);
        ByteBuffer b = wrap(bytes);
        assertEquals(7, b.getInt(0));
        assertEquals(3, b.getInt(4));
        assertEquals(10.0, b.getDouble(8));
        assertEquals(64.5, b.getDouble(16));
        assertEquals(-2.0, b.getDouble(24));
        assertEquals(1f, b.getFloat(36), "normale y");
        assertEquals(1800f, b.getFloat(44));
        assertEquals(0.25f, b.getFloat(48));
        assertEquals(40f, b.getFloat(52));
        assertEquals(12, b.getShort(56));
        assertEquals(2, b.get(58));
        assertEquals(0x0A, b.get(59));
        assertEquals(9, b.getInt(60));
        SimCommandStream autre = new SimCommandStream().externalImpact(1, 1, new double[3], new float[3], 1f, 0f, 0f,
                0xFFFF, 4, 2, 0);
        assertEquals(2, stream.merge(autre).impactCount(), "les impacts suivent la fusion des flux");
        assertEquals(2 * SimCommandStream.EXTERNAL_IMPACT_BYTES, stream.impactBytes().length);
        Matcher taille = Pattern.compile("impl ExternalImpact \\{[^}]*?pub const BYTES: usize = (\\d+);")
                .matcher(rust("ax-model", "src", "dm", "impact.rs"));
        assertTrue(taille.find(), "ExternalImpact::BYTES");
        assertEquals(Integer.parseInt(taille.group(1)), SimCommandStream.EXTERNAL_IMPACT_BYTES);
    }
}
