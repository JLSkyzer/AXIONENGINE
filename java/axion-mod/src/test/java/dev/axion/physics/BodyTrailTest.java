package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-1206, R-717 : après une correction, ce qu'une assembly prédite porte repart des poses du serveur. */
class BodyTrailTest {

    private static final int VEHICULE = 7;
    private static final int GENERATION = 1;
    private static final int NODE = 3;
    private static final double PRES = 1e-6;
    private static final double[] PLACE = {0.0, 1.0, 0.0};

    private static void pas(BodyTrail suite, long sequence, double x) {
        suite.stepped(sequence, GENERATION, List.of(new BodyState(VEHICULE, GENERATION, new double[] {x, 0.0, 0.0},
                new float[] {0f, 0f, 0f, 1f}, new float[3], new float[3], 0, NODE)));
    }

    private static byte[] etat(double x, float vx, float wy) {
        int entete = NativeStateLayout.bytes("HEADER_BYTES");
        ByteBuffer b = ByteBuffer.allocate(entete + NativeStateLayout.bytes("BODY_BYTES")).order(ByteOrder.LITTLE_ENDIAN);
        b.putShort(4, (short) 1);
        b.putDouble(entete, x);
        b.putFloat(entete + 36, 1f);
        b.putFloat(entete + 40, vx);
        b.putFloat(entete + 56, wy);
        return b.array();
    }

    private static double[] mouvement(BodyTrail suite, long sequence) {
        double[][] poses = suite.before(sequence, VEHICULE, NODE);
        return CarriedMotion.between(poses[0], poses[1], 0, PLACE);
    }

    @Test
    @DisplayName("Un véhicule arrêté que le serveur tient un centimètre plus loin ne donne aucune vitesse à ce qu'il porte")
    void aucuneVitesseDeLEcart() {
        BodyTrail suite = new BodyTrail(16);
        pas(suite, 1, 0.0);
        pas(suite, 2, 0.0);
        pas(suite, 3, 0.0);
        suite.heard(101, 1, VEHICULE, new int[] {NODE}, etat(0.01, 0f, 0f));
        suite.heard(102, 2, VEHICULE, new int[] {NODE}, etat(0.01, 0f, 0f));
        suite.restore(2);
        // Le premier pas rejoué : sur le corps du serveur, sans vitesse.
        assertArrayEquals(new double[] {0.01, 1.0, 0.0, 0.0, 0.0, 0.0}, mouvement(suite, 3), PRES);
        // Le suivant : le pas rejoué, depuis le même corps.
        pas(suite, 3, 0.01);
        assertArrayEquals(new double[] {0.01, 1.0, 0.0, 0.0, 0.0, 0.0}, mouvement(suite, 4), PRES);
    }

    @Test
    @DisplayName("Le tick d'avant est celui que le serveur a dit")
    void leTickDAvantDuServeur() {
        BodyTrail suite = new BodyTrail(16);
        pas(suite, 4, 9.0);
        pas(suite, 5, 9.4);
        suite.heard(104, 4, VEHICULE, new int[] {NODE}, etat(10.0, 99f, 0f));
        suite.heard(105, 5, VEHICULE, new int[] {NODE}, etat(10.5, 99f, 0f));
        suite.restore(5);
        assertArrayEquals(new double[] {10.5, 1.0, 0.0, 10.0, 0.0, 0.0}, mouvement(suite, 6), PRES);
    }

    @Test
    @DisplayName("Le serveur à court d'entrées garde une séquence deux ticks : la vitesse reste celle d'un tick")
    void unTickSansEntree() {
        BodyTrail suite = new BodyTrail(16);
        pas(suite, 4, 9.0);
        suite.heard(103, 3, VEHICULE, new int[] {NODE}, etat(10.0, 10f, 0f));
        suite.heard(104, 4, VEHICULE, new int[] {NODE}, etat(10.5, 10f, 0f));
        suite.heard(105, 4, VEHICULE, new int[] {NODE}, etat(11.0, 10f, 0f));
        suite.restore(4);
        assertArrayEquals(new double[] {11.0, 1.0, 0.0, 10.0, 0.0, 0.0}, mouvement(suite, 5), PRES);
    }

    @Test
    @DisplayName("Sans le tick d'avant, le corps y remonte de ses vitesses")
    void aLaVitesseDuCorps() {
        BodyTrail suite = new BodyTrail(16);
        pas(suite, 5, 9.4);
        suite.heard(102, 2, VEHICULE, new int[] {NODE}, etat(3.0, 0f, 0f));
        suite.heard(105, 5, VEHICULE, new int[] {NODE}, etat(10.0, 4f, 2f));
        suite.restore(5);
        double[][] poses = suite.before(6, VEHICULE, NODE);
        assertEquals(9.8, poses[1][0], PRES);
        // Une rotation de 2 rad/s autour de la verticale : 0,1 rad en un tick, à rebours.
        assertEquals(Math.sin(-0.05), poses[1][4], PRES);
        assertEquals(Math.cos(0.05), poses[1][6], PRES);
    }

    @Test
    @DisplayName("Une séquence que le serveur n'a pas dite, un bloc d'un autre compte de corps, une suite vidée : rien ne change")
    void rienADire() {
        BodyTrail suite = new BodyTrail(16);
        pas(suite, 1, 1.0);
        pas(suite, 2, 2.0);
        suite.heard(102, 2, VEHICULE, new int[] {NODE, NODE + 1}, etat(50.0, 0f, 0f));
        suite.restore(2);
        assertEquals(2.0, suite.before(3, VEHICULE, NODE)[0][0], PRES);
        assertNull(suite.before(2, VEHICULE, NODE), "un seul pas gardé avant celui-là");
        suite.clear();
        assertNull(suite.before(3, VEHICULE, NODE));
    }
}
