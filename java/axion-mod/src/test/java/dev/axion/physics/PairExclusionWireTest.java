package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.assembly.Launch;
import dev.axion.api.attach.Release;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-214 D10 : {@code SET_PAIR_EXCLUSION}, {@link Release}, {@link Launch} et la vitesse d'un point du porteur. */
class PairExclusionWireTest {

    private static String rust(String... path) throws IOException {
        return Files.readString(Path.of(System.getProperty("axion.crates.dir"), path), StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("ADR-214 D10 : SET_PAIR_EXCLUSION — 24 octets : deux handles, la marge, les deux nombres de ticks")
    void encodeSetPairExclusion() throws IOException {
        ByteBuffer b = ByteBuffer.wrap(new SimCommandStream().setPairExclusion(3, 1, 9, 1, 0.5f, 5, 200).toBytes())
                .order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(SimCommandStream.OP_SET_PAIR_EXCLUSION, b.getInt(8));
        assertEquals(24, b.getInt(12), "payload_len");
        assertEquals(3, b.getInt(16));
        assertEquals(1, b.getInt(20));
        assertEquals(9, b.getInt(24));
        assertEquals(1, b.getInt(28));
        assertEquals(0.5f, b.getFloat(32));
        assertEquals(5, b.getShort(36));
        assertEquals(200, b.getShort(38));
        assertThrows(IllegalArgumentException.class,
                () -> new SimCommandStream().setPairExclusion(3, 1, 9, 1, Float.NaN, 5, 200));
        assertThrows(IllegalArgumentException.class,
                () -> new SimCommandStream().setPairExclusion(3, 1, 9, 1, 65f, 5, 200));
        assertThrows(IllegalArgumentException.class,
                () -> new SimCommandStream().setPairExclusion(3, 1, 9, 1, 0.5f, 0, 200));
        assertThrows(IllegalArgumentException.class,
                () -> new SimCommandStream().setPairExclusion(3, 1, 9, 1, 0.5f, 5, 65_536));

        String commandes = rust("ax-model", "src", "dm", "commands.rs");
        assertTrue(commandes.contains("pub const SET_PAIR_EXCLUSION: u32 = " + SimCommandStream.OP_SET_PAIR_EXCLUSION
                + ";"));
        Matcher taille = Pattern.compile("impl SetPairExclusion \\{[^}]*?pub const BYTES: usize = (\\d+);")
                .matcher(commandes);
        assertTrue(taille.find());
        assertEquals(SimCommandStream.SET_PAIR_EXCLUSION_BYTES, Integer.parseInt(taille.group(1)));
        Matcher marge = Pattern.compile("pub const MAX_MARGIN: f32 = ([0-9.]+);").matcher(commandes);
        assertTrue(marge.find());
        assertEquals(Release.MAX_MARGIN, Double.parseDouble(marge.group(1)), "la marge maximale est celle du natif");
    }

    @Test
    @DisplayName("ADR-214 D10 : une Release tient dans les bornes du natif, ses valeurs de départ y sont")
    void release() {
        Release libre = Release.noCollisionUntilClear();
        assertTrue(libre.excludesCollision());
        assertEquals(Release.DEFAULT_MARGIN, libre.margin());
        assertEquals(Release.DEFAULT_CLEAR_TICKS, libre.clearTicks());
        assertEquals(Release.DEFAULT_MAX_TICKS, libre.maxTicks());
        assertEquals(false, Release.plain().excludesCollision());
        Release reglee = libre.withMargin(2.0).withClearTicks(8).withMaxTicks(40);
        assertEquals(new Release(true, 2.0, 8, 40), reglee);
        assertThrows(IllegalArgumentException.class, () -> libre.withMargin(-0.1));
        assertThrows(IllegalArgumentException.class, () -> libre.withMargin(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> libre.withMargin(64.5));
        assertThrows(IllegalArgumentException.class, () -> libre.withClearTicks(0));
        assertThrows(IllegalArgumentException.class, () -> libre.withMaxTicks(Release.MAX_TICKS + 1));
    }

    @Test
    @DisplayName("ADR-214 D10 : un Launch sans porteur est refusé ; le reste est joué en jeu (LargageGameTests)")
    void launch() {
        assertThrows(NullPointerException.class, () -> new Launch(null, Vec3.ZERO, Vec3.ZERO, Release.plain()));
        assertThrows(NullPointerException.class, () -> new Launch(null, Vec3.ZERO, Vec3.ZERO, null));
    }

    @Test
    @DisplayName("ADR-214 D10 : la vitesse d'un point d'un corps qui tourne est v + ω × r")
    void vitesseDUnPoint() {
        // Un porteur qui avance de 50 m/s et tourne à 1 rad/s autour de l'axe y : un point 3 blocs devant (z) dérive de
        // ω × r = (ωy·rz, 0, −ωy·rx) = (3, 0, 0), un point 2 blocs sur le côté (x) de (0, 0, −2).
        double[] avant = PointVelocity.at(new double[] {0, 0, 50}, new double[] {0, 1, 0}, new double[] {10, 5, 5},
                new double[] {10, 5, 8});
        assertArrayEquals(new double[] {3, 0, 50}, avant, 1.0e-12);
        double[] cote = PointVelocity.at(new double[] {0, 0, 50}, new double[] {0, 1, 0}, new double[] {10, 5, 5},
                new double[] {12, 5, 5});
        assertArrayEquals(new double[] {0, 0, 48}, cote, 1.0e-12);
        // Sans rotation, tout point a la vitesse du corps ; au repère, aussi.
        assertArrayEquals(new double[] {0, 0, 50},
                PointVelocity.at(new double[] {0, 0, 50}, new double[] {0, 0, 0}, new double[] {1, 2, 3},
                        new double[] {9, 9, 9}), 0.0);
        assertArrayEquals(new double[] {4, -2, 7},
                PointVelocity.at(new double[] {4, -2, 7}, new double[] {1, 2, 3}, new double[] {1, 2, 3},
                        new double[] {1, 2, 3}), 0.0);
    }
}
