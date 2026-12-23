package dev.axion.debug;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.axion.world.RailBlockPaths.End;
import dev.axion.world.RailBlockPaths.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-519 (ADR-218 D10) : la géométrie de l'overlay {@code rails}. */
class RailLinesTest {

    private static End bout(double x, double z) {
        return new End(x, 64, z, 1, 0, 0, 0, 1, 0, 0);
    }

    @Test
    @DisplayName("une voie ouverte de trois bouts : deux segments, et deux repères par bout, relatifs à la caméra")
    void uneVoieOuverte() {
        Path path = new Path(List.of(bout(0, 0), bout(10, 0), bout(20, 0)), false);
        float[] lignes = RailLines.track(path, 5, 60, 0);
        assertEquals((2 + 6) * DebugGeometry.FLOATS_PER_SEGMENT, lignes.length);
        // Le premier segment, du premier au deuxième bout, à la caméra près.
        assertEquals(-5f, lignes[0]);
        assertEquals(4f, lignes[1]);
        assertEquals(5f, lignes[3]);
        // Le repère de tangente du premier bout : une demi-case vers +X.
        int tangente = 2 * DebugGeometry.FLOATS_PER_SEGMENT;
        assertEquals(-5f, lignes[tangente]);
        assertEquals(-4.5f, lignes[tangente + 3]);
    }

    @Test
    @DisplayName("une voie fermée se referme sur son premier bout ; une voie lointaine n'est pas tracée")
    void ferméeEtLointaine() {
        Path boucle = new Path(List.of(bout(0, 0), bout(10, 0), bout(10, 10), bout(0, 10)), true);
        assertEquals((4 + 8) * DebugGeometry.FLOATS_PER_SEGMENT, RailLines.track(boucle, 0, 64, 0).length);
        assertEquals(0, RailLines.track(boucle, 1000, 64, 0).length);
    }

    @Test
    @DisplayName("le trait d'un bogie monte d'un bloc depuis son point de la voie")
    void unBogie() {
        float[] trait = RailLines.bogie(3, 64, 4, 1, 60, 2);
        assertEquals(DebugGeometry.FLOATS_PER_SEGMENT, trait.length);
        assertEquals(2f, trait[0]);
        assertEquals(4f, trait[1]);
        assertEquals(5f, trait[4]);
    }
}
