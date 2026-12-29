package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.diag.ImpactMetrics;
import dev.axion.diag.JavaMetrics;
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

/** T-1356 : la section des impacts de {@code SIM_OUT}, miroir de {@code impact_report.rs} (ADR-235 D9). */
class ImpactReportTest {

    /** Une section d'un impact dont chaque champ vaut son propre offset, comme l'essai du natif. */
    private static void write(ByteBuffer b, int base) {
        int[] header = {1, 4, 8, 12, 16, 0};
        for (int i = 0; i < header.length; i++) {
            b.putInt(base + 4 * i, header[i]);
        }
        b.putDouble(base + 24, 24.5);
        int at = base + ImpactReport.SECTION_HEADER_BYTES;
        b.putInt(at, 7).putInt(at + 4, 1).putInt(at + 8, 9).putInt(at + 12, 2);
        b.putDouble(at + 16, 1.5).putDouble(at + 24, -64.0).putDouble(at + 32, 30_000_000.25);
        for (int offset = 40; offset < 84; offset += 4) {
            b.putFloat(at + offset, offset);
        }
        for (int offset = 84; offset < 96; offset += 4) {
            b.putInt(at + offset, offset);
        }
        for (int offset = 96; offset < 106; offset += 2) {
            b.putShort(at + offset, (short) offset);
        }
        b.putShort(at + 100, (short) 0xFFFF);
        b.put(at + 106, (byte) 6).put(at + 107, (byte) 0x89);
    }

    @Test
    @DisplayName("T-1356 : chaque champ se lit à l'offset où le natif l'écrit")
    void decodeChaqueChamp() {
        ByteBuffer buffer = ByteBuffer.allocate(8 + 32 + 112).order(ByteOrder.LITTLE_ENDIAN);
        write(buffer, 8);
        ImpactReport.Section section = ImpactReport.decodeSection(buffer, 8);
        assertEquals(4, section.aggregated());
        assertEquals(8, section.rejected());
        assertEquals(12, section.clipped());
        assertEquals(16, section.deepClamped());
        assertEquals(24.5, section.energySum());
        assertEquals(1, section.reports().size());
        assertEquals(new ImpactReport(7, 1, 9, 2, 1.5, -64.0, 30_000_000.25, 40, 44, 48, 52, 56, 60, 64, 68, 72, 76, 80,
                84, 88, 92, 96, 98, ImpactReport.NONE, 102, 104, 6, 0x89), section.reports().get(0));
    }

    @Test
    @DisplayName("T-1356 : une section que le tampon ne couvre pas est vide")
    void uneSectionTronqueeEstVide() {
        ByteBuffer court = ByteBuffer.allocate(32 + 111).order(ByteOrder.LITTLE_ENDIAN);
        court.putInt(0, 1);
        assertSame(ImpactReport.Section.EMPTY, ImpactReport.decodeSection(court, 0));
        court.putInt(0, -1);
        assertSame(ImpactReport.Section.EMPTY, ImpactReport.decodeSection(court, 0));
        assertSame(ImpactReport.Section.EMPTY, ImpactReport.decodeSection(court, 120));
        assertSame(ImpactReport.Section.EMPTY, ImpactReport.decodeSection(court, -1));
    }

    @Test
    @DisplayName("T-1356 : la section se trouve après les surfaces, enveloppes, chenilles, températures, sillages, marcheurs")
    void laSectionSuitLesMarcheurs() {
        int walkers = AssemblyStateReport.ENTRY_HEADER_BYTES + 5 + 3;
        int before = SurfaceReport.SECTION_HEADER_BYTES + SurfaceReport.BYTES
                + EnvelopeReport.SECTION_HEADER_BYTES + TrackReport.SECTION_HEADER_BYTES
                + ThermalReport.SECTION_HEADER_BYTES
                + WakeReport.SECTION_HEADER_BYTES + WakeReport.BYTES
                + AssemblyStateReport.SECTION_HEADER_BYTES + walkers;
        ByteBuffer buffer = ByteBuffer.allocate(before + 32 + 112).order(ByteOrder.LITTLE_ENDIAN);
        buffer.putInt(0, 1);
        int wakes = before - AssemblyStateReport.SECTION_HEADER_BYTES - walkers - WakeReport.BYTES
                - WakeReport.SECTION_HEADER_BYTES;
        buffer.putInt(wakes, 1);
        int walkersAt = before - AssemblyStateReport.SECTION_HEADER_BYTES - walkers;
        buffer.putInt(walkersAt, 1);
        // L'état d'un marcheur : cinq octets, complétés à huit.
        buffer.putInt(walkersAt + AssemblyStateReport.SECTION_HEADER_BYTES + 8, 5);
        write(buffer, before);
        assertEquals(1, NativeSimulation.walkersAfter(buffer, 0).size());
        assertEquals(1, NativeSimulation.impactsAfter(buffer, 0).reports().size());
        assertEquals(24.5, NativeSimulation.impactsAfter(buffer, 0).energySum());
        // Un marcheur illisible : rien de ce qui suit n'a de place connue.
        buffer.putInt(walkersAt + AssemblyStateReport.SECTION_HEADER_BYTES + 8, 1 << 30);
        assertSame(ImpactReport.Section.EMPTY, NativeSimulation.impactsAfter(buffer, 0));
    }

    @Test
    @DisplayName("T-1356 : les compteurs passent aux métriques, le joule entier et son reste compris")
    void lesMetriquesComptent() {
        JavaMetrics metrics = new JavaMetrics();
        ImpactMetrics impacts = new ImpactMetrics(metrics);
        ImpactReport.Section section = new ImpactReport.Section(4, 8, 12, 16, 0.5, java.util.List.of());
        impacts.tick(section);
        impacts.tick(section);
        impacts.tick(new ImpactReport.Section(0, 0, 0, 0, Double.NaN, java.util.List.of()));
        String p = ImpactMetrics.PREFIX;
        assertEquals(1, metrics.counter(p + "energy_sum", "J").value());
        assertEquals(8, metrics.counter(p + "aggregated", "count").value());
        assertEquals(16, metrics.counter(p + "rejected", "count").value());
        assertEquals(24, metrics.counter(p + "clipped", "count").value());
        assertEquals(32, metrics.counter(p + "deep_clamped", "count").value());
        assertEquals(0, metrics.counter(p + "count", "count").value());
    }

    @Test
    @DisplayName("T-1356 : SET_IMPACT_AUTHOR porte l'opcode et la taille que le natif déclare")
    void encodeLAuteur() throws IOException {
        ByteBuffer b = ByteBuffer.wrap(new SimCommandStream().setImpactAuthor(7, 3, 42).toBytes())
                .order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(8 + 8 + 16, b.capacity());
        assertEquals(137, b.getInt(8), "opcode::SET_IMPACT_AUTHOR du natif");
        assertEquals(16, b.getInt(12), "payload_len");
        assertEquals(7, b.getInt(16));
        assertEquals(3, b.getInt(20));
        assertEquals(42, b.getInt(24));
        assertEquals(0, b.getInt(28), "réservé");
        Path dm = Path.of(System.getProperty("axion.crates.dir"), "ax-model", "src", "dm");
        String commands = Files.readString(dm.resolve("commands.rs"), StandardCharsets.UTF_8);
        assertTrue(commands.contains("pub const SET_IMPACT_AUTHOR: u32 = " + SimCommandStream.OP_SET_IMPACT_AUTHOR + ";"));
        String report = Files.readString(dm.resolve("impact_report.rs"), StandardCharsets.UTF_8);
        for (String[] pair : new String[][] {{"BYTES", "" + ImpactReport.BYTES},
                {"SECTION_HEADER_BYTES", "" + ImpactReport.SECTION_HEADER_BYTES}}) {
            Matcher size = Pattern.compile("pub const " + pair[0] + ": usize = (\\d+);").matcher(report);
            assertTrue(size.find(), pair[0]);
            assertEquals(pair[1], size.group(1));
        }
    }
}
