package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-178 D6, R-717, CAP-14 : la place et la vitesse du point où une entité portée est posée. */
class CarriedMotionTest {

    private static final double PRES = 1e-6;

    @Test
    @DisplayName("Entre deux poses d'un tick, le point est sur la plus récente et va à la vitesse de son corps")
    void translation() {
        double[] avant = {0.0, 1.0, 0.0, 0, 0, 0, 1};
        double[] apres = {0.4, 1.2, -0.1, 0, 0, 0, 1};
        assertArrayEquals(new double[] {1.4, 2.2, -0.1, 8.0, 4.0, -2.0},
                CarriedMotion.between(apres, avant, 0, new double[] {1.0, 1.0, 0.0}), PRES);
    }

    @Test
    @DisplayName("Un corps qui tourne sur place emmène un point loin de son origine")
    void rotation() {
        double demi = Math.sqrt(0.5);
        // D'aucune rotation à un quart de tour autour de la verticale : le point à un mètre sur +X passe sur -Z.
        double[] avant = {10.0, 5.0, 10.0, 0, 0, 0, 1};
        double[] apres = {10.0, 5.0, 10.0, 0, demi, 0, demi};
        assertArrayEquals(new double[] {10.0, 5.0, 9.0, -20.0, 0.0, -20.0},
                CarriedMotion.between(apres, avant, 0, new double[] {1.0, 0.0, 0.0}), PRES);
    }

    @Test
    @DisplayName("Le rang du corps choisit ses deux poses")
    void rang() {
        double[] avant = {0, 0, 0, 0, 0, 0, 1, 3.0, 0.0, 0.0, 0, 0, 0, 1};
        double[] apres = {9, 9, 9, 0, 0, 0, 1, 3.1, 0.0, 0.0, 0, 0, 0, 1};
        assertArrayEquals(new double[] {3.1, 0.0, 0.0, 2.0, 0.0, 0.0},
                CarriedMotion.between(apres, avant, 1, new double[] {0.0, 0.0, 0.0}), PRES);
    }

    @Test
    @DisplayName("Une boîte droite sur une face penchée s'appuie par le coin d'amont ; sur une face plate, par son milieu")
    void pointDAppui() {
        // Face qui descend vers +X (normale penchée vers +X) : le coin côté -X ; vers -X et +Z sur l'autre diagonale.
        assertArrayEquals(new double[] {-0.3, 0.0, 0.0},
                CarriedMotion.supportOffset(new double[] {0.2, 0.98, 0.0}, 0.3, 0.4), PRES);
        assertArrayEquals(new double[] {0.3, 0.0, -0.4},
                CarriedMotion.supportOffset(new double[] {-0.2, 0.97, 0.1}, 0.3, 0.4), PRES);
        assertArrayEquals(new double[] {0.0, 0.0, 0.0},
                CarriedMotion.supportOffset(new double[] {0.0, 1.0, 0.0}, 0.3, 0.4), PRES);
        // Sans appui (normale nulle) : le milieu.
        assertArrayEquals(new double[] {0.0, 0.0, 0.0},
                CarriedMotion.supportOffset(new double[] {0.0, 0.0, 0.0}, 0.3, 0.4), PRES);
    }

    @Test
    @DisplayName("Le proxy est à sa place mais va à la vitesse de son point d'appui")
    void vitesseDuPointDAppui() {
        // Un bras qui tourne de -0,05 rad en un tick autour de l'axe Z passant par son origine : un point à x = 0,55
        // descend de 0,55·sin(0,05)… moins vite qu'un point à x = 0,85.
        double angle = -0.05;
        double[] avant = {0.0, 0.0, 0.0, 0, 0, 0, 1};
        double[] apres = {0.0, 0.0, 0.0, 0, 0, Math.sin(angle / 2), Math.cos(angle / 2)};
        double[] place = {0.85, 1.0, 0.0};
        double[] appui = {0.55, 1.0, 0.0};
        double[] mouvement = CarriedMotion.between(apres, avant, 0, place, appui);
        double[] seul = CarriedMotion.between(apres, avant, 0, appui);
        double[] auMilieu = CarriedMotion.between(apres, avant, 0, place);
        // La position : celle de la place.
        assertArrayEquals(new double[] {auMilieu[0], auMilieu[1], auMilieu[2]},
                new double[] {mouvement[0], mouvement[1], mouvement[2]}, PRES);
        // La vitesse : celle du point d'appui.
        assertArrayEquals(new double[] {seul[3], seul[4], seul[5]},
                new double[] {mouvement[3], mouvement[4], mouvement[5]}, PRES);
        org.junit.jupiter.api.Assertions.assertTrue(mouvement[4] > auMilieu[4] + 0.2,
                "l'appui descend moins vite que le milieu : " + mouvement[4] + " contre " + auMilieu[4]);
    }

    @Test
    @DisplayName("La place posée et le point d'appui se retiennent dans le repère du corps porteur")
    void placeEtAppui() {
        // Le corps porteur (rang 1) à (2, 64, 0) sans rotation ; la boîte d'un joueur au-dessus, à descendre de 0,02.
        double[] poses = {0, 0, 0, 0, 0, 0, 1, 2.0, 64.0, 0.0, 0, 0, 0, 1};
        double[] boite = {2.55, 65.02, -0.3, 3.15, 66.82, 0.3};
        assertArrayEquals(new double[] {0.85, 1.0, 0.0, 0.55, 1.0, 0.0},
                CarriedMotion.placeAndBearing(poses, 1, boite, 0.02, new double[] {0.2, 0.98, 0.0}), PRES);
        // Une face qui descend vers -X et +Z : le coin +X, -Z ; remontée d'un enfoncement de 0,01.
        assertArrayEquals(new double[] {0.85, 1.03, 0.0, 1.15, 1.03, -0.3},
                CarriedMotion.placeAndBearing(poses, 1, boite, -0.01, new double[] {-0.2, 0.97, 0.1}), PRES);
        // Sans appui : le point d'appui est la place.
        assertArrayEquals(new double[] {0.85, 1.02, 0.0, 0.85, 1.02, 0.0},
                CarriedMotion.placeAndBearing(poses, 1, boite, 0.0, new double[] {0.0, 0.0, 0.0}), PRES);
    }
}
