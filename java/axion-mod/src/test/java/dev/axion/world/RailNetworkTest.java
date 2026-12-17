package dev.axion.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import dev.axion.physics.SimCommandStream;
import dev.axion.world.RailBlockPaths.Placed;
import dev.axion.world.RailBlockPaths.Shape;
import dev.axion.world.WorldCollisionSource.CollisionShape;
import dev.axion.world.WorldCollisionSource.SectionTile;
import dev.axion.world.WorldTilePlanner.Footprint;
import dev.axion.world.WorldTilePlanner.SectionKey;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Les voies du monde tenues pour le natif (ADR-218 D2, T-397) : les rails des sections tenues deviennent des voies,
 * envoyées une fois, remplacées quand elles changent, retirées avec leur section ; une voie qui ne change pas garde son
 * identifiant.
 */
class RailNetworkTest {

    private static final long DIM = 7;

    /** Les commandes d'un flux : (opcode, identifiant de voie, nombre de bouts). */
    private static List<int[]> commandes(SimCommandStream stream) {
        ByteBuffer in = ByteBuffer.wrap(stream.toBytes()).order(ByteOrder.LITTLE_ENDIAN);
        List<int[]> found = new ArrayList<>();
        int at = 8;
        for (int i = 0; i < stream.count(); i++) {
            int opcode = in.getInt(at);
            int length = in.getInt(at + 4);
            int id = opcode == SimCommandStream.OP_SET_RAIL_TRACK || opcode == SimCommandStream.OP_REMOVE_RAIL_TRACK
                    ? in.getInt(at + 16) : -1;
            int ends = opcode == SimCommandStream.OP_SET_RAIL_TRACK ? Short.toUnsignedInt(in.getShort(at + 20)) : 0;
            found.add(new int[] {opcode, id, ends});
            at += 8 + ((length + 7) & ~7);
        }
        return found;
    }

    private static List<int[]> voies(SimCommandStream stream) {
        return commandes(stream).stream()
                .filter(c -> c[0] == SimCommandStream.OP_SET_RAIL_TRACK || c[0] == SimCommandStream.OP_REMOVE_RAIL_TRACK)
                .toList();
    }

    @Test
    void lesRailsDUneSectionFontUneVoieEnvoyeeUneFois() {
        RailNetwork network = new RailNetwork();
        network.setSection(DIM, 0, 0, 0, List.of(
                new Placed(1, 1, 1, Shape.NORTH_SOUTH), new Placed(1, 1, 2, Shape.NORTH_SOUTH),
                new Placed(1, 1, 3, Shape.NORTH_SOUTH)));
        SimCommandStream first = new SimCommandStream();
        network.emit(first);
        List<int[]> sent = voies(first);
        assertEquals(1, sent.size());
        assertEquals(SimCommandStream.OP_SET_RAIL_TRACK, sent.get(0)[0]);
        assertEquals(4, sent.get(0)[2], "trois segments, quatre bouts");
        assertEquals(1, network.trackCount(DIM));
        // Rien n'a changé : rien ne part.
        SimCommandStream again = new SimCommandStream();
        network.setSection(DIM, 0, 0, 0, List.of(
                new Placed(1, 1, 3, Shape.NORTH_SOUTH), new Placed(1, 1, 1, Shape.NORTH_SOUTH),
                new Placed(1, 1, 2, Shape.NORTH_SOUTH)));
        network.emit(again);
        assertEquals(0, again.count());
    }

    @Test
    void uneVoieProlongeeSeRemplaceEtUneVoieInchangeeGardeSonIdentifiant() {
        RailNetwork network = new RailNetwork();
        network.setSection(DIM, 0, 0, 0, List.of(
                new Placed(1, 1, 14, Shape.NORTH_SOUTH), new Placed(1, 1, 15, Shape.NORTH_SOUTH),
                new Placed(8, 1, 1, Shape.EAST_WEST)));
        SimCommandStream first = new SimCommandStream();
        network.emit(first);
        Map<Integer, Integer> ids = new HashMap<>();
        for (int[] c : voies(first)) {
            ids.put(c[2], c[1]);
        }
        assertEquals(2, ids.size(), "une voie de deux segments, une d'un segment");
        // Un rail dans la section voisine prolonge la voie nord-sud.
        network.setSection(DIM, 0, 0, 1, List.of(new Placed(1, 1, 16, Shape.NORTH_SOUTH)));
        SimCommandStream second = new SimCommandStream();
        network.emit(second);
        List<int[]> changed = voies(second);
        assertEquals(2, changed.size(), "retrait de l'ancienne, pose de la nouvelle : " + changed.size());
        assertEquals(SimCommandStream.OP_REMOVE_RAIL_TRACK, changed.get(0)[0], "le retrait d'abord");
        assertEquals(ids.get(3), changed.get(0)[1]);
        assertEquals(SimCommandStream.OP_SET_RAIL_TRACK, changed.get(1)[0]);
        assertEquals(4, changed.get(1)[2]);
        assertNotEquals(ids.get(3), changed.get(1)[1], "un nouvel identifiant");
        assertEquals(2, network.trackCount(DIM));
        // La section libérée emporte son rail : la voie redevient celle de deux segments.
        network.removeSection(DIM, 0, 0, 1);
        SimCommandStream third = new SimCommandStream();
        network.emit(third);
        assertEquals(2, voies(third).size());
        assertEquals(2, network.trackCount(DIM));
        // Tout libéré : plus rien.
        network.removeSection(DIM, 0, 0, 0);
        SimCommandStream fourth = new SimCommandStream();
        network.emit(fourth);
        assertEquals(2, voies(fourth).size());
        assertEquals(0, network.trackCount(DIM));
    }

    @Test
    void leGenreDUnRailMotoriseVoyageAvecSonSegment() {
        RailNetwork network = new RailNetwork();
        network.setSection(DIM, 0, 0, 0, List.of(
                new Placed(1, 1, 1, Shape.NORTH_SOUTH, RailBlockPaths.POWERED_ON),
                new Placed(1, 1, 2, Shape.NORTH_SOUTH, RailBlockPaths.POWERED_OFF)));
        SimCommandStream stream = new SimCommandStream();
        network.emit(stream);
        ByteBuffer in = ByteBuffer.wrap(stream.toBytes()).order(ByteOrder.LITTLE_ENDIAN);
        // Le premier bout commence après l'en-tête du flux (8), de la commande (8) et de SET_RAIL_TRACK (16).
        int first = 8 + 8 + SimCommandStream.SET_RAIL_TRACK_BYTES;
        assertEquals(RailBlockPaths.POWERED_ON, in.get(first + 48));
        assertEquals(RailBlockPaths.POWERED_OFF, in.get(first + SimCommandStream.RAIL_TRACK_END_BYTES + 48));
        assertEquals(RailBlockPaths.PLAIN, in.get(first + 2 * SimCommandStream.RAIL_TRACK_END_BYTES + 48));
        assertEquals(1.5, in.getDouble(first), 1e-12);
        assertEquals(1 + RailBlockPaths.RAIL_HEIGHT, in.getDouble(first + 8), 1e-12);
    }

    @Test
    void leServiceDesTuilesLitLesRailsDeSesSectionsEtLesRetireAvecElles() {
        SectionTile vide = new SectionTile(new CollisionShape.Boxes(new float[0][], 0), new float[0][]);
        WorldCollisionSource source = new WorldCollisionSource() {
            @Override
            public SectionTile tileOf(long dimension, int sectionX, int sectionY, int sectionZ) {
                return vide;
            }

            @Override
            public List<Placed> railsOf(long dimension, int sectionX, int sectionY, int sectionZ) {
                return sectionX == 0 && sectionY == 0 && sectionZ == 0
                        ? List.of(new Placed(2, 2, 2, Shape.EAST_WEST), new Placed(3, 2, 2, Shape.EAST_WEST))
                        : List.of();
            }
        };
        WorldTileService service = new WorldTileService(new WorldTilePlanner(0, 8), source);
        Footprint ici = new Footprint(new SectionKey(DIM, 0, 0, 0), new double[] {1, 1, 1, 2, 2, 2}, 0);
        List<int[]> first = voies(service.tick(List.of(ici)));
        assertEquals(1, first.size());
        assertEquals(SimCommandStream.OP_SET_RAIL_TRACK, first.get(0)[0]);
        // Relue identique : la collision ne repart pas, la voie non plus.
        service.invalidate(new SectionKey(DIM, 0, 0, 0));
        assertEquals(0, voies(service.tick(List.of(ici))).size());
        // L'assembly s'en va loin : la section se libère, sa voie part.
        Footprint loin = new Footprint(new SectionKey(DIM, 40, 0, 40), new double[] {640, 1, 640, 641, 2, 641}, 0);
        List<int[]> gone = voies(service.tick(List.of(loin)));
        assertEquals(1, gone.size());
        assertEquals(SimCommandStream.OP_REMOVE_RAIL_TRACK, gone.get(0)[0]);
    }
}
