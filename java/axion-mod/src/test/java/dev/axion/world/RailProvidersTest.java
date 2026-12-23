package dev.axion.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.vehicle.RailProvider;
import dev.axion.api.vehicle.RailProvider.Point;
import dev.axion.api.vehicle.RailProvider.Track;
import dev.axion.definition.VehicleExtensions.RailProviderEntry;
import dev.axion.physics.SimCommandStream;
import dev.axion.world.RailBlockPaths.Placed;
import dev.axion.world.RailBlockPaths.Shape;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-517 (ADR-218 D2, tranche 4) : les sources de voie que les mods fournissent — la réponse vérifiée et convertie, l'isolement des
 * fautes (R-1770), et la fusion avec les rails des blocs dans {@link RailNetwork}.
 */
class RailProvidersTest {

    private static final long DIM = 3;

    @AfterEach
    void rien() {
        RailProviders.publish(List.of());
        RailProviders.limit(20);
    }

    private static Track droite(String cle, double z0, double z1) {
        return new Track(cle, List.of(new Point(0.5, 3, z0, 0, 0, 1), new Point(0.5, 3, z1, 0, 0, 2)), false);
    }

    private static RailProviderEntry source(String id, RailProvider provider) {
        return new RailProviderEntry(id, "monmod", provider);
    }

    @Test
    @DisplayName("la tangente et le haut d'un point sont normalisés, la clé est qualifiée par sa source")
    void convertit() {
        RailProviders.publish(List.of(source("monmod:cable", (dim, x, y, z, size) -> List.of(droite("a", 0, 10)))));
        List<RailProviders.Provided> voies = RailProviders.tracksIn("minecraft:overworld", 0, 0, 0, 16);
        assertEquals(1, voies.size());
        assertEquals("monmod:cable/a", voies.get(0).key());
        RailBlockPaths.End fin = voies.get(0).path().ends().get(1);
        assertEquals(1.0, fin.tz(), 1e-12, "tangente unitaire");
        assertEquals(1.0, fin.uy(), 1e-12, "haut unitaire");
        assertEquals(RailBlockPaths.PLAIN, fin.kind());
    }

    @Test
    @DisplayName("une voie invalide est refusée seule : la clé, le nombre de points, une valeur non finie, une tangente nulle")
    void refuseLesVoiesInvalides() {
        RailProvider mauvaise = (dim, x, y, z, size) -> {
            List<Track> rendu = new ArrayList<>();
            rendu.add(droite("bonne", 0, 5));
            rendu.add(new Track("", List.of(new Point(0, 0, 0, 0, 0, 1), new Point(0, 0, 1, 0, 0, 1)), false));
            rendu.add(new Track("seul", List.of(new Point(0, 0, 0, 0, 0, 1)), false));
            rendu.add(new Track("nan", List.of(new Point(Double.NaN, 0, 0, 0, 0, 1), new Point(0, 0, 1, 0, 0, 1)), false));
            rendu.add(new Track("nulle", List.of(new Point(0, 0, 0, 0, 0, 0), new Point(0, 0, 1, 0, 0, 1)), false));
            rendu.add(new Track("colineaire",
                    List.of(new Point(0, 0, 0, 0, 1, 0, 0, 1, 0), new Point(0, 1, 0, 0, 1, 0, 0, 1, 0)), false));
            rendu.add(droite("bonne", 6, 9));
            return rendu;
        };
        RailProviders.publish(List.of(source("monmod:cable", mauvaise)));
        List<RailProviders.Provided> voies = RailProviders.tracksIn("minecraft:overworld", 0, 0, 0, 16);
        assertEquals(List.of("monmod:cable/bonne"), voies.stream().map(RailProviders.Provided::key).toList(),
                "la première « bonne » reste, sa doublure est refusée");
    }

    @Test
    @DisplayName("une exception ne donne aucune voie ; content.listener_strikes de suite désactivent la source")
    void isoleLesFautes() {
        int[] appels = {0};
        RailProviders.limit(3);
        RailProviders.publish(List.of(
                source("monmod:fautive", (dim, x, y, z, size) -> {
                    appels[0]++;
                    throw new IllegalStateException("panne");
                }),
                source("monmod:saine", (dim, x, y, z, size) -> List.of(droite("s", 0, 3)))));
        for (int i = 0; i < 6; i++) {
            assertEquals(1, RailProviders.tracksIn("minecraft:overworld", 0, 0, 0, 16).size(),
                    "la source saine répond malgré la fautive");
        }
        assertEquals(3, appels[0], "désactivée après trois fautes de suite");
    }

    private static int poses(SimCommandStream stream) {
        ByteBuffer in = ByteBuffer.wrap(stream.toBytes()).order(ByteOrder.LITTLE_ENDIAN);
        int found = 0;
        int at = 8;
        for (int i = 0; i < stream.count(); i++) {
            if (in.getInt(at) == SimCommandStream.OP_SET_RAIL_TRACK) {
                found++;
            }
            at += 8 + ((in.getInt(at + 4) + 7) & ~7);
        }
        return found;
    }

    @Test
    @DisplayName("une voie fournie qui traverse deux sections ne part qu'une fois, et vit tant qu'une section la porte")
    void fusionneParCle() {
        RailProviders.publish(List.of());
        RailNetwork network = new RailNetwork();
        RailProviders.Provided voie = new RailProviders.Provided("monmod:cable/a", new RailBlockPaths.Path(
                List.of(new RailBlockPaths.End(0.5, 3, 0, 0, 0, 1, 0, 1, 0, 0),
                        new RailBlockPaths.End(0.5, 3, 30, 0, 0, 1, 0, 1, 0, 0)), false));
        network.setProvided(DIM, 0, 0, 0, List.of(voie));
        network.setProvided(DIM, 0, 0, 1, List.of(voie));
        SimCommandStream first = new SimCommandStream();
        network.emit(first);
        assertEquals(1, poses(first));
        assertEquals(1, network.trackCount(DIM));
        // Une section se libère : la voie reste tant que l'autre la porte.
        network.setProvided(DIM, 0, 0, 0, List.of());
        SimCommandStream second = new SimCommandStream();
        network.emit(second);
        assertEquals(0, second.count());
        assertEquals(1, network.trackCount(DIM));
        network.setProvided(DIM, 0, 0, 1, List.of());
        SimCommandStream third = new SimCommandStream();
        network.emit(third);
        assertEquals(1, third.count(), "la voie est retirée");
        assertEquals(0, network.trackCount(DIM));
    }

    @Test
    @DisplayName("les voies fournies et celles des blocs vivent ensemble")
    void avecLesRailsDesBlocs() {
        RailNetwork network = new RailNetwork();
        network.setSection(DIM, 0, 0, 0, List.of(new Placed(1, 1, 1, Shape.NORTH_SOUTH),
                new Placed(1, 1, 2, Shape.NORTH_SOUTH)));
        network.setProvided(DIM, 0, 0, 0, List.of(new RailProviders.Provided("monmod:cable/a",
                new RailBlockPaths.Path(List.of(new RailBlockPaths.End(8.5, 3, 0, 0, 0, 1, 0, 1, 0, 0),
                        new RailBlockPaths.End(8.5, 3, 5, 0, 0, 1, 0, 1, 0, 0)), false))));
        SimCommandStream stream = new SimCommandStream();
        network.emit(stream);
        assertEquals(2, poses(stream));
        assertTrue(network.trackCount(DIM) == 2);
    }
}
