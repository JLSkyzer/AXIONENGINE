package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

/** ADR-214 D4 : {@code SET_SURFACES} et la section des surfaces de {@code SIM_OUT}, à la disposition du natif. */
class SurfacesWireTest {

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
    @DisplayName("ADR-214 D4 : SET_SURFACES — 12 octets, puis commande, portance et traînée de chaque surface")
    void encodeSetSurfaces() throws IOException {
        ByteBuffer b = wrap(new SimCommandStream()
                .setSurfaces(7, 1, new float[] {0.5f, 1f, 1f, -1f, 0f, 2f})
                .toBytes());
        assertEquals(SimCommandStream.OP_SET_SURFACES, b.getInt(8));
        assertEquals(12 + 2 * 12, b.getInt(12), "payload_len");
        assertEquals(7, b.getInt(16));
        assertEquals(1, b.getInt(20));
        assertEquals(2, b.getShort(24), "count");
        assertEquals(0, b.getShort(26), "réservé");
        assertEquals(0.5f, b.getFloat(28));
        assertEquals(-1f, b.getFloat(40));
        assertEquals(2f, b.getFloat(48));
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().setSurfaces(7, 1, new float[4]),
                "trois nombres par surface");
        assertThrows(IllegalArgumentException.class,
                () -> new SimCommandStream().setSurfaces(7, 1, new float[3 * (SimCommandStream.MAX_SURFACES + 1)]));

        String commandes = rust("ax-model", "src", "dm", "commands.rs");
        assertTrue(commandes.contains("pub const SET_SURFACES: u32 = " + SimCommandStream.OP_SET_SURFACES + ";"));
        assertEquals(SimCommandStream.SET_SURFACES_BYTES, constante(commandes, "SetSurfaces", "BYTES"));
        assertEquals(SimCommandStream.SURFACE_ENTRY_BYTES, constante(commandes, "SetSurfaces", "ENTRY_BYTES"));
        String vehicule = rust("ax-model", "src", "dm", "vehicle.rs");
        assertTrue(vehicule.contains("pub const MAX_FOILS: usize = " + SimCommandStream.MAX_SURFACES + ";"));
        assertTrue(vehicule.contains("pub const MAX_FOIL_POINTS: usize = "
                + dev.axion.definition.Foils.MAX_POINTS + ";"));
    }

    @Test
    @DisplayName("ADR-214 D4 : la section des surfaces de SIM_OUT se lit ; tronquée, elle est vide")
    void decodeLaSection() throws IOException {
        String vehicule = rust("ax-model", "src", "dm", "vehicle.rs");
        assertEquals(SurfaceReport.BYTES, constante(vehicule, "SurfaceReport", "BYTES"));
        assertEquals(SurfaceReport.SECTION_HEADER_BYTES, constante(vehicule, "SurfaceReport", "SECTION_HEADER_BYTES"));
        ByteBuffer b = ByteBuffer.allocate(4 + SurfaceReport.SECTION_HEADER_BYTES + 2 * SurfaceReport.BYTES)
                .order(ByteOrder.LITTLE_ENDIAN);
        int base = 4;
        b.putInt(base, 2);
        int at = base + SurfaceReport.SECTION_HEADER_BYTES;
        b.putInt(at, 9).putInt(at + 4, 3).putShort(at + 8, (short) 1).putShort(at + 10, (short) SurfaceReport.STALLED)
                .putFloat(at + 12, 0.2f).putFloat(at + 16, 0.4f).putFloat(at + 20, 1500f);
        at += SurfaceReport.BYTES;
        b.putInt(at, 9).putInt(at + 4, 3).putShort(at + 8, (short) 2).putFloat(at + 12, Float.NaN);
        List<SurfaceReport> lu = SurfaceReport.decodeSection(b, base);
        assertEquals(1, lu.size(), "une valeur non finie écarte la surface");
        SurfaceReport surface = lu.get(0);
        assertEquals(9, surface.handleIndex());
        assertEquals(1, surface.index());
        assertTrue(surface.stalled());
        assertEquals(0.2f, surface.deflection());
        assertEquals(0.4f, surface.alpha());
        assertEquals(1500f, surface.lift());
        b.putInt(base, 3);
        assertTrue(SurfaceReport.decodeSection(b, base).isEmpty(), "annonce plus que le tampon : vide");
        assertFalse(new SurfaceReport(0, 0, 0, 0, 0f, 0f, 0f).stalled());
    }
}
