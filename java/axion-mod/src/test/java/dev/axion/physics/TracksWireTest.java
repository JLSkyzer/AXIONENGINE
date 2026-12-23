package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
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

/** ADR-217 D3, D6 : {@code SET_TRACK_TORQUES} et la section des chenilles de {@code SIM_OUT}, à la disposition du natif. */
class TracksWireTest {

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
    @DisplayName("ADR-217 D3 : SET_TRACK_TORQUES — 12 octets, puis un couple f32 par chenille")
    void encodeSetTrackTorques() throws IOException {
        byte[] bytes = new SimCommandStream().setTrackTorques(7, 3, new float[] {1500f, -250.5f})
                .removeAssembly(9, 1).toBytes();
        ByteBuffer b = wrap(bytes);
        assertEquals(79, SimCommandStream.OP_SET_TRACK_TORQUES);
        assertEquals(SimCommandStream.OP_SET_TRACK_TORQUES, b.getInt(8), "opcode");
        assertEquals(12 + 2 * 4, b.getInt(12), "payload_len");
        assertEquals(7, b.getInt(16), "handle.index");
        assertEquals(3, b.getInt(20), "handle.generation");
        assertEquals(2, b.getShort(24), "count");
        assertEquals(0, b.getShort(26), "réservé");
        assertEquals(1500f, b.getFloat(28));
        assertEquals(-250.5f, b.getFloat(32));
        assertEquals(SimCommandStream.OP_REMOVE_ASSEMBLY, b.getInt(8 + 8 + 24), "commande suivante, alignée");
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().setTrackTorques(7, 3,
                new float[SimCommandStream.MAX_TRACK_TORQUES + 1]));

        String commandes = rust("ax-model", "src", "dm", "commands.rs");
        assertTrue(commandes.contains("pub const SET_TRACK_TORQUES: u32 = " + SimCommandStream.OP_SET_TRACK_TORQUES + ";"));
        assertEquals(SimCommandStream.SET_TRACK_TORQUES_BYTES, constante(commandes, "SetTrackTorques", "BYTES"));
        assertTrue(commandes.contains("pub const MAX_SET_TRACK_TORQUES: u16 = " + SimCommandStream.MAX_TRACK_TORQUES + ";"));
    }

    @Test
    @DisplayName("ADR-217 D6 : un rapport de chenille a la taille du natif ; sa section suit celle des enveloppes")
    void decodeLaSection() throws IOException {
        String chenilles = rust("ax-model", "src", "dm", "tracks.rs");
        assertEquals(TrackReport.BYTES, constante(chenilles, "TrackReport", "BYTES"));
        assertEquals(TrackReport.SECTION_HEADER_BYTES, constante(chenilles, "TrackReport", "SECTION_HEADER_BYTES"));
        assertTrue(chenilles.contains("pub const MAX_ROAD_WHEELS: usize = " + TrackReport.MAX_ROAD_WHEELS + ";"));

        // Une surface, une enveloppe, puis deux chenilles.
        int surfaces = 4;
        int envelopes = surfaces + SurfaceReport.SECTION_HEADER_BYTES + SurfaceReport.BYTES;
        int tracks = envelopes + EnvelopeReport.SECTION_HEADER_BYTES + EnvelopeReport.BYTES;
        ByteBuffer b = ByteBuffer.allocate(tracks + TrackReport.SECTION_HEADER_BYTES + 2 * TrackReport.BYTES)
                .order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(surfaces, 1);
        b.putInt(envelopes, 1);
        b.putInt(tracks, 2);
        int at = tracks + TrackReport.SECTION_HEADER_BYTES;
        for (int rank = 0; rank < 2; rank++) {
            b.putInt(at, 9).putInt(at + 4, 3).putShort(at + 8, (short) rank)
                    .putShort(at + 10, (short) (rank == 0 ? TrackReport.ON_GROUND : 0))
                    .putFloat(at + 12, 3.5f + rank).putFloat(at + 16, 0.05f).putFloat(at + 20, 0.01f)
                    .putFloat(at + 24, 19_800f).putFloat(at + 28, 0.75f).putDouble(at + 32, 12_345.678_9 + rank);
            b.putFloat(at + 40, 0.25f).putFloat(at + 44, -0.5f);
            at += TrackReport.BYTES;
        }
        List<TrackReport> lu = NativeSimulation.tracksAfter(b, surfaces);
        assertEquals(2, lu.size());
        TrackReport premiere = lu.get(0);
        assertEquals(9, premiere.handleIndex());
        assertEquals(0, premiere.index());
        assertTrue(premiere.onGround());
        assertEquals(3.5f, premiere.speed());
        assertEquals(19_800f, premiere.load());
        assertEquals(12_345.678_9, premiere.travel(), 0.0, "le chemin garde sa précision de double");
        assertEquals(0.25f, premiere.compression(0));
        assertEquals(-0.5f, premiere.compression(1));
        assertEquals(0f, premiere.compression(2));
        assertEquals(0f, premiere.compression(16), "au-delà des seize galets : 0");
        assertTrue(!lu.get(1).onGround());
        assertArrayEquals(new float[TrackReport.MAX_ROAD_WHEELS - 2],
                java.util.Arrays.copyOfRange(premiere.compression(), 2, TrackReport.MAX_ROAD_WHEELS));
        // Un tampon qui s'arrête avant la section (un natif de schéma 18), ou une section tronquée : rien.
        assertEquals(List.of(), NativeSimulation.tracksAfter(ByteBuffer.allocate(tracks).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(surfaces, 1).putInt(envelopes, 1), surfaces));
        ByteBuffer court = ByteBuffer.allocate(b.capacity() - 1).order(ByteOrder.LITTLE_ENDIAN);
        court.putInt(surfaces, 1).putInt(envelopes, 1).putInt(tracks, 2);
        assertEquals(List.of(), NativeSimulation.tracksAfter(court, surfaces));
    }
}
