package dev.axion.seat;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.definition.SeatAiming;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** CAP-122 (ADR-230) : le régulateur de la visée à la souris, hors du jeu. */
class AimRegulatorTest {

    private static final double[] IMMOBILE = new double[3];
    private static final double[] AVANCE = {0, 0, -30};

    private static final SeatAiming.Loop MANCHE = new SeatAiming.Loop(0.05, 0.02, Double.POSITIVE_INFINITY, 1);

    private static SeatAiming avion() {
        return new SeatAiming(MANCHE, MANCHE, new SeatAiming.Bank(MANCHE, 50, 1.5), null, 0, -1);
    }

    private static SeatAiming voiture(boolean inverse) {
        return new SeatAiming(null, null, null, new SeatAiming.Turn(MANCHE, inverse), 0, -1);
    }

    private static float[] floats(Quaterniond q) {
        return new float[] {(float) q.x, (float) q.y, (float) q.z, (float) q.w};
    }

    /** Une direction : cap à droite de −Z et montée, en degrés. */
    private static double[] vers(double cap, double montee) {
        AimDirection visee = new AimDirection();
        visee.set((float) (180 + cap), (float) -montee);
        return visee.vector();
    }

    private static AimRegulator.Command unPas(SeatAiming reglage, Quaterniond pose, double[] visee, double[] vitesse) {
        return new AimRegulator().step(reglage, floats(pose), visee, vitesse);
    }

    private static double ecart(Quaterniond pose, double[] visee) {
        Vector3d nez = pose.transform(new Vector3d(0, 0, -1));
        return Math.toDegrees(nez.angle(new Vector3d(visee[0], visee[1], visee[2])));
    }

    /**
     * Un engin de principe : chaque commande y demande une vitesse de rotation, atteinte en 0,3 s ; sous inclinaison, sa
     * portance le fait virer. Rend l'écart final, et garde le plus grand roulis dans {@code pire}.
     */
    private static double voler(SeatAiming reglage, Quaterniond pose, double[] visee, int ticks, double[] pire) {
        AimRegulator regulateur = new AimRegulator();
        double[] taux = new double[3];
        for (int tick = 0; tick < ticks; tick++) {
            AimRegulator.Command c = regulateur.step(reglage, floats(pose), visee, AVANCE);
            double[] voulu = {60 * c.pitch(), -30 * c.yaw(), -120 * c.roll()};
            for (int axe = 0; axe < 3; axe++) {
                taux[axe] += (voulu[axe] - taux[axe]) * 0.05 / 0.3;
            }
            pose.rotateX(Math.toRadians(taux[0] * 0.05)).rotateY(Math.toRadians(taux[1] * 0.05))
                    .rotateZ(Math.toRadians(taux[2] * 0.05)).normalize();
            Vector3d droite = pose.transform(new Vector3d(1, 0, 0));
            Vector3d haut = pose.transform(new Vector3d(0, 1, 0));
            pire[0] = Math.max(pire[0], Math.abs(Math.toDegrees(Math.atan2(-droite.y, haut.y))));
        }
        return ecart(pose, visee);
    }

    @Test
    @DisplayName("T-1296 : chaque commande pousse vers la visée, du bon signe, et rien n'est commandé une fois dessus")
    void signes() {
        Quaterniond droit = new Quaterniond();
        AimRegulator.Command haut = unPas(avion(), droit, vers(0, 10), AVANCE);
        assertEquals(0.5, haut.pitch(), 0.005, "10° à 0,05 par degré");
        assertEquals(0f, haut.yaw());
        assertEquals(0f, haut.roll());
        AimRegulator.Command droite = unPas(avion(), droit, vers(10, 0), AVANCE);
        assertEquals(0.5, droite.yaw(), 0.005);
        assertEquals(0.75, droite.roll(), 0.005, "15° d'inclinaison voulus pour 10° de côté");
        assertEquals(0f, droite.pitch());
        assertEquals(new AimRegulator.Command(0f, 0f, 0f, 0f), unPas(avion(), droit, vers(0, 0), AVANCE));
        assertEquals(1f / Float.POSITIVE_INFINITY, unPas(avion(), droit, vers(0, 0), AVANCE).pitch(),
                "un zéro positif, celui d'une touche relâchée");
    }

    @Test
    @DisplayName("T-1296 : la commande ne passe pas sa limite, la rotation déjà prise la réduit, max_rate la plafonne")
    void bornes() {
        SeatAiming borne = new SeatAiming(new SeatAiming.Loop(0.05, 0, Double.POSITIVE_INFINITY, 0.4), null, null, null, 0,
                -1);
        assertEquals(0.4, unPas(borne, new Quaterniond(), vers(0, 80), AVANCE).pitch(), 0.004);
        assertEquals(1f, unPas(avion(), new Quaterniond(), vers(0, 80), AVANCE).pitch());

        AimRegulator regulateur = new AimRegulator();
        regulateur.step(avion(), floats(new Quaterniond()), vers(0, 20), AVANCE);
        // 1° en un tick : 20°/s ; reste 19° à 0,05, moins 20°/s à 0,02.
        float freine = regulateur.step(avion(), floats(new Quaterniond().rotateX(Math.toRadians(1))), vers(0, 20),
                AVANCE).pitch();
        assertEquals(0.95 - 0.4, freine, 0.01);

        SeatAiming lente = new SeatAiming(new SeatAiming.Loop(0.05, 0.02, 10, 1), null, null, null, 0, -1);
        assertEquals(0.2, unPas(lente, new Quaterniond(), vers(0, 80), AVANCE).pitch(), 0.004,
                "à 10°/s la commande s'annule");
    }

    @Test
    @DisplayName("T-1296 : l'engin arrive sur la visée d'où qu'il parte, sans se retourner")
    void converge() {
        double[][] visees = {{0, 20}, {40, 0}, {-90, 10}, {175, 0}, {180, 0}, {-120, -30}};
        for (double[] angles : visees) {
            double[] pire = {0};
            double reste = voler(avion(), new Quaterniond(), vers(angles[0], angles[1]), 600, pire);
            assertTrue(reste < 1.0, "cap " + angles[0] + " montée " + angles[1] + " : à " + reste + "°");
            // 50° déclarés : un demi-tour nez haut les dépasse, l'engin de principe étant vif.
            assertTrue(pire[0] < 75.0, "cap " + angles[0] + " : roulis " + pire[0]);
        }
    }

    @Test
    @DisplayName("T-1297 : la visée franchit ±180° sans que la commande ne se retourne")
    void demiTour() {
        // Le lacet de Minecraft se replie à ±180°, qui est ici droit devant : rien ne saute au passage.
        for (double cap = -2; cap <= 2; cap += 0.5) {
            float lacet = unPas(avion(), new Quaterniond(), vers(cap, 0), AVANCE).yaw();
            assertEquals(cap * 0.05, lacet, 0.003);
        }
        // Le même véhicule, tourné au sud : le même écart rend la même commande.
        for (int tourne = -360; tourne <= 360; tourne += 45) {
            Quaterniond pose = new Quaterniond().rotateY(Math.toRadians(-tourne));
            assertEquals(0.5, unPas(avion(), pose, vers(tourne + 10, 0), AVANCE).yaw(), 0.005, "au cap " + tourne);
            assertEquals(0.5, unPas(voiture(false), pose, vers(tourne + 10, 0), AVANCE).steer(), 0.005,
                    "volant au cap " + tourne);
        }
        // Droit derrière : à droite, toujours ; passée derrière, elle continue du côté déjà pris.
        assertEquals(1f, unPas(voiture(true), new Quaterniond(), vers(179, 0), AVANCE).steer());
        assertEquals(-1f, unPas(voiture(true), new Quaterniond(), vers(181, 0), AVANCE).steer());
        assertEquals(1f, unPas(avion(), new Quaterniond(), new double[] {0, 0, 1}, AVANCE).yaw());
    }

    @Test
    @DisplayName("T-1298 : sur le dos il se remet à plat, à la verticale le roulis ne commande rien, incliné il tire")
    void roulis() {
        double[] pire = {0};
        Quaterniond dos = new Quaterniond().rotateZ(Math.toRadians(170));
        voler(avion(), dos, vers(0, 0), 300, pire);
        Vector3d haut = dos.transform(new Vector3d(0, 1, 0));
        assertTrue(haut.y > 0.99, "à plat : " + haut);

        Quaterniond monte = new Quaterniond().rotateX(Math.toRadians(90));
        assertEquals(0f, unPas(avion(), monte, vers(30, 60), AVANCE).roll());

        // Incliné de 50° à droite, la visée à droite est au-dessus de l'aile : la profondeur tire.
        Quaterniond incline = new Quaterniond().rotateZ(Math.toRadians(-50));
        AimRegulator.Command vire = unPas(avion(), incline, vers(60, 0), AVANCE);
        assertTrue(vire.pitch() > 0.9f && vire.yaw() > 0f, vire::toString);
        assertEquals(0f, vire.roll(), "l'inclinaison déclarée est prise");
    }

    @Test
    @DisplayName("T-1297 : en marche arrière des roues braquent à l'envers, sauf « keep » ; sous min_speed, rien")
    void vitesse() {
        double[] recule = {0, 0, 5};
        assertEquals(0.5, unPas(voiture(true), new Quaterniond(), vers(10, 0), AVANCE).steer(), 0.005);
        assertEquals(-0.5, unPas(voiture(true), new Quaterniond(), vers(10, 0), recule).steer(), 0.005);
        assertEquals(0.5, unPas(voiture(false), new Quaterniond(), vers(10, 0), recule).steer(), 0.005);
        SeatAiming envol = new SeatAiming(MANCHE, null, null, null, 12, -1);
        assertEquals(AimRegulator.Command.NONE, unPas(envol, new Quaterniond(), vers(0, 30), IMMOBILE));
        assertEquals(1f, unPas(envol, new Quaterniond(), vers(0, 30), AVANCE).pitch());
        assertEquals(AimRegulator.Command.NONE,
                unPas(avion(), new Quaterniond(), new double[] {Double.NaN, 0, 0}, AVANCE));
    }

    @Test
    @DisplayName("T-1297 : la direction visée se replie à ±180°, se borne à la verticale et suit la souris")
    void direction() {
        AimDirection visee = new AimDirection();
        visee.set(179f, 0f);
        visee.turn(new HeldMouse.Turn(2f, 0f));
        assertEquals(-179f, visee.yaw(), 1e-4);
        visee.turn(new HeldMouse.Turn(0f, -200f));
        assertEquals(-AimDirection.STEEPEST, visee.pitch());
        visee.set(180f, 0f);
        assertArrayEquals(new double[] {0, 0, -1}, visee.vector(), 1e-9);
        visee.set(Float.NaN, Float.NaN);
        assertArrayEquals(new double[] {0, 0, 1}, visee.vector(), 1e-9);
    }
}
