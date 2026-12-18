package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-214 D7 : {@code SET_ENVELOPES} et la section des enveloppes de {@code SIM_OUT}, à la disposition du natif. */
class EnvelopesWireTest {

    private static ByteBuffer wrap(byte[] bytes) {
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static String rust(String... path) throws IOException {
        return Files.readString(Path.of(System.getProperty("axion.crates.dir"), path), StandardCharsets.UTF_8);
    }

    private static int constante(String rust, String type, String nom) {
        Matcher m = Pattern.compile("impl " + type + " \\{[^}]*?pub const " + nom + ": usize = (\\d+);").matcher(rust);
        assertTrue(m.find(), type + "::" + nom);
        return Integer.parseInt(m.group(1));
    }

    @Test
    @DisplayName("ADR-214 D7 : SET_ENVELOPES — 12 octets, puis commande du brûleur et volume de chaque enveloppe")
    void encodeSetEnvelopes() throws IOException {
        ByteBuffer b = wrap(new SimCommandStream()
                .setEnvelopes(7, 1, new float[] {0f, 120f, 0.75f, 2800f})
                .toBytes());
        assertEquals(SimCommandStream.OP_SET_ENVELOPES, b.getInt(8));
        assertEquals(12 + 2 * 8, b.getInt(12), "payload_len");
        assertEquals(7, b.getInt(16));
        assertEquals(1, b.getInt(20));
        assertEquals(2, b.getShort(24), "count");
        assertEquals(0, b.getShort(26), "réservé");
        assertEquals(0f, b.getFloat(28));
        assertEquals(120f, b.getFloat(32));
        assertEquals(0.75f, b.getFloat(36));
        assertEquals(2800f, b.getFloat(40));
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().setEnvelopes(7, 1, new float[3]),
                "deux nombres par enveloppe");
        assertThrows(IllegalArgumentException.class,
                () -> new SimCommandStream().setEnvelopes(7, 1, new float[2 * (SimCommandStream.MAX_ENVELOPES + 1)]));

        String commandes = rust("ax-model", "src", "dm", "commands.rs");
        assertTrue(commandes.contains("pub const SET_ENVELOPES: u32 = " + SimCommandStream.OP_SET_ENVELOPES + ";"));
        assertEquals(SimCommandStream.SET_ENVELOPES_BYTES, constante(commandes, "SetEnvelopes", "BYTES"));
        assertEquals(SimCommandStream.ENVELOPE_ENTRY_BYTES, constante(commandes, "SetEnvelopes", "ENTRY_BYTES"));
        String vehicule = rust("ax-model", "src", "dm", "vehicle.rs");
        assertTrue(vehicule.contains("pub const MAX_ENVELOPES: usize = " + SimCommandStream.MAX_ENVELOPES + ";"));
    }

    @Test
    @DisplayName("ADR-214 D7 : la section des enveloppes suit celle des surfaces dans SIM_OUT ; tronquée, elle est vide")
    void decodeLaSection() throws IOException {
        String vehicule = rust("ax-model", "src", "dm", "vehicle.rs");
        assertEquals(EnvelopeReport.BYTES, constante(vehicule, "EnvelopeReport", "BYTES"));
        assertEquals(EnvelopeReport.SECTION_HEADER_BYTES,
                constante(vehicule, "EnvelopeReport", "SECTION_HEADER_BYTES"));
        // Une surface, puis deux enveloppes.
        int surfaces = 4;
        int envelopes = surfaces + SurfaceReport.SECTION_HEADER_BYTES + SurfaceReport.BYTES;
        ByteBuffer b = ByteBuffer.allocate(envelopes + EnvelopeReport.SECTION_HEADER_BYTES + 2 * EnvelopeReport.BYTES)
                .order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(surfaces, 1);
        b.putInt(envelopes, 2);
        int at = envelopes + EnvelopeReport.SECTION_HEADER_BYTES;
        b.putInt(at, 9).putInt(at + 4, 3).putShort(at + 8, (short) 0).putShort(at + 10, (short) 0)
                .putFloat(at + 12, 351.5f).putFloat(at + 16, 4200f);
        at += EnvelopeReport.BYTES;
        b.putInt(at, 9).putInt(at + 4, 3).putShort(at + 8, (short) 1)
                .putShort(at + 10, (short) EnvelopeReport.IN_FLUID).putFloat(at + 12, 288.15f).putFloat(at + 16, 0f);
        List<EnvelopeReport> lu = NativeSimulation.envelopesAfter(b, surfaces);
        assertEquals(List.of(new EnvelopeReport(9, 3, 0, 0, 351.5f, 4200f),
                new EnvelopeReport(9, 3, 1, EnvelopeReport.IN_FLUID, 288.15f, 0f)), lu);
        // Un tampon qui s'arrête avant la section, ou une section tronquée : rien.
        assertEquals(List.of(), NativeSimulation.envelopesAfter(
                ByteBuffer.allocate(envelopes).order(ByteOrder.LITTLE_ENDIAN).putInt(surfaces, 1), surfaces));
        ByteBuffer court = ByteBuffer.allocate(b.capacity() - 1).order(ByteOrder.LITTLE_ENDIAN);
        court.putInt(surfaces, 1).putInt(envelopes, 2);
        assertEquals(List.of(), NativeSimulation.envelopesAfter(court, surfaces));
    }
}
