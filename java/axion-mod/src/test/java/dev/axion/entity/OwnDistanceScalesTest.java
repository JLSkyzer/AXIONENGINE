package dev.axion.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.physics.DistanceScale;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** A181, CAP-117 : l'échelle des distances qu'une ou plusieurs causes posent sur une assembly. */
class OwnDistanceScalesTest {

    private static final DistanceScale DIX = DistanceScale.of(10);
    private static final DistanceScale CENT = DistanceScale.of(100);

    @Test
    @DisplayName("A181 : sans cause, rien ; une cause pose, la reposer remplace, la retirer rend la suivante")
    void poseEtRetrait() {
        OwnDistanceScales scales = new OwnDistanceScales();
        assertEquals(Optional.empty(), scales.inForce());
        scales.set("vaisseaux:croisiere", CENT);
        assertEquals(Optional.of(CENT), scales.inForce());
        scales.set("vaisseaux:croisiere", DIX);
        assertEquals(Optional.of(DIX), scales.inForce());
        assertEquals(Map.of("vaisseaux:croisiere", DIX), scales.asMap());
        assertTrue(scales.release("vaisseaux:croisiere"));
        assertFalse(scales.release("vaisseaux:croisiere"), "rien à retirer");
        assertEquals(Optional.empty(), scales.inForce());
    }

    @Test
    @DisplayName("A181 : plusieurs causes — la plus petite échelle l'emporte, quel que soit l'ordre ; 1 exempte")
    void laPlusPetiteLEmporte() {
        OwnDistanceScales un = new OwnDistanceScales();
        un.set("a:b", CENT);
        un.set("c:d", DIX);
        OwnDistanceScales deux = new OwnDistanceScales();
        deux.set("c:d", DIX);
        deux.set("a:b", CENT);
        assertEquals(Optional.of(DIX), un.inForce());
        assertEquals(un.inForce(), deux.inForce());
        un.set("e:f", DistanceScale.NONE);
        assertEquals(Optional.of(DistanceScale.NONE), un.inForce(), "l'échelle 1 est un réglage : l'exemption");
        // À échelle égale : les axes horizontaux, puis la plus grande bande, l'emportent.
        OwnDistanceScales egales = new OwnDistanceScales();
        DistanceScale tous = new DistanceScale(10, DistanceScale.Axes.ALL, 16, 64);
        DistanceScale large = new DistanceScale(10, DistanceScale.Axes.HORIZONTAL, 100, 400);
        egales.set("a:a", tous);
        egales.set("b:b", DIX);
        egales.set("c:c", large);
        assertEquals(Optional.of(large), egales.inForce());
    }

    @Test
    @DisplayName("A181 : une cause mal formée ou un réglage absent sont refusés ; le numéro suit les changements")
    void refusEtVersion() {
        OwnDistanceScales scales = new OwnDistanceScales();
        assertThrows(IllegalArgumentException.class, () -> scales.set("Pas Une Cause", DIX));
        assertThrows(NullPointerException.class, () -> scales.set("a:b", null));
        long avant = scales.version();
        scales.set("a:b", DIX);
        long apres = scales.version();
        assertNotEquals(avant, apres);
        scales.set("a:b", DIX);
        assertEquals(apres, scales.version(), "le même réglage ne change rien");
        scales.release("a:b");
        assertNotEquals(apres, scales.version());
    }
}
