package dev.axion.camera;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.definition.Seating;
import dev.axion.definition.VehicleViews;
import dev.axion.seat.SeatPlacement;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-170 D1 : les prises de vue — poursuite lissée, orbite et retour, obstacle, regard borné. */
class ViewRigTest {

    private static final ViewRig.Clip LIBRE = (from, to) -> 1.0;
    private static final double[] ORIGINE = {0, 64, 0};
    private static final double[] ARRET = {0, 0, 0};

    private static VehicleViews.View poursuite(double distance, double height, double smoothing, double recenter) {
        return new VehicleViews.View("p", VehicleViews.Kind.FOLLOW, -1, VehicleViews.ALL_SEATS, null, distance,
                height, Double.NaN, smoothing, recenter, 0, 0, VehicleViews.Attitude.LEVEL);
    }

    @Test
    @DisplayName("D1 : à l'arrêt, la poursuite se pose derrière le cap, au recul fait à la taille, et regarde le véhicule")
    void derriereLeCap() {
        ViewRig rig = new ViewRig();
        // Cap au lacet 0 : l'avant est +Z ; la caméra est donc vers -Z.
        ViewRig.Shot shot = rig.follow(poursuite(Double.NaN, Double.NaN, 200, 1500), ORIGINE, 0, ARRET, 4, 0, 0, 16,
                LIBRE);
        double recul = ViewRig.FOLLOW_BASE + ViewRig.FOLLOW_PER_SIZE * 4;
        assertEquals(0, shot.x(), 1e-9);
        assertEquals(-recul, shot.z(), 1e-9);
        assertEquals(64 + ViewRig.HEIGHT_BASE + ViewRig.HEIGHT_PER_SIZE * 4, shot.y(), 1e-9);
        assertEquals(0, shot.yaw(), 1e-4, "elle regarde vers l'avant du véhicule");
        assertTrue(shot.pitch() > 0, "et vers le bas : " + shot.pitch());
    }

    @Test
    @DisplayName("D1 : en roulant, la direction rejoint la trajectoire en douceur ; en marche arrière, elle garde le cap")
    void lissage() {
        ViewRig rig = new ViewRig();
        VehicleViews.View vue = poursuite(10, 2, 200, 1500);
        rig.follow(vue, ORIGINE, 0, ARRET, 4, 0, 0, 16, LIBRE);
        // Le véhicule part vers +X, cap toujours +Z (un dérapage) : la caméra tourne vers -X, pas d'un coup.
        double[] versX = {10, 0, 1};
        ViewRig.Shot premiere = rig.follow(vue, ORIGINE, 0, versX, 4, 0, 16, 16, LIBRE);
        assertTrue(premiere.x() < 0 && premiere.x() > -5, "un premier pas, pas un saut : " + premiere.x());
        ViewRig.Shot plus = premiere;
        for (int i = 2; i < 200; i++) {
            plus = rig.follow(vue, ORIGINE, 0, versX, 4, 0, 16 * i, 16, LIBRE);
        }
        assertTrue(plus.x() < -9.5, "puis derrière la trajectoire : " + plus.x());

        ViewRig arriere = new ViewRig();
        arriere.follow(vue, ORIGINE, 0, ARRET, 4, 0, 0, 16, LIBRE);
        ViewRig.Shot recule = null;
        for (int i = 1; i < 100; i++) {
            recule = arriere.follow(vue, ORIGINE, 0, new double[] {0, 0, -8}, 4, 0, 16 * i, 16, LIBRE);
        }
        assertEquals(-10, recule.z(), 1e-6, "en marche arrière, toujours derrière le cap");
    }

    @Test
    @DisplayName("D1 et Q3 : la souris fait tourner la vue autour du véhicule ; sans elle, elle revient derrière")
    void orbiteEtRetour() {
        ViewRig rig = new ViewRig();
        VehicleViews.View vue = poursuite(10, 2, 0, 1500);
        rig.follow(vue, ORIGINE, 0, ARRET, 4, 0, 0, 16, LIBRE);
        // Le joueur tourne la tête de 90° vers sa gauche (lacet +90 : l'avant passe de +Z à -X).
        ViewRig.Shot cote = rig.follow(vue, ORIGINE, 0, ARRET, 4, 90, 16, 16, LIBRE);
        assertEquals(10, cote.x(), 1e-6, "la caméra passe du côté opposé au regard");
        ViewRig.Shot tient = rig.follow(vue, ORIGINE, 0, ARRET, 4, 90, 1000, 984, LIBRE);
        assertEquals(10, tient.x(), 1e-6, "avant recenter_ms, elle tient");
        ViewRig.Shot revient = null;
        for (double t = 1600; t < 5000; t += 16) {
            revient = rig.follow(vue, ORIGINE, 0, ARRET, 4, 90, t, 16, LIBRE);
        }
        assertEquals(0, revient.x(), 1e-3, "puis revient derrière, la tête du joueur restant tournée");
        assertEquals(-10, revient.z(), 1e-3);
    }

    @Test
    @DisplayName("D1 : un bloc entre le véhicule et la caméra la rapproche, avec une marge")
    void obstacle() {
        ViewRig rig = new ViewRig();
        ViewRig.Shot shot = rig.follow(poursuite(10, 0, 0, 1500), ORIGINE, 0, ARRET, 4, 0, 0, 16,
                (from, to) -> 0.5);
        double longueur = Math.hypot(10, ViewRig.FOCUS_HEIGHT);
        assertEquals(-10 * (0.5 - ViewRig.CLIP_MARGIN / longueur), shot.z(), 1e-6);
    }

    @Test
    @DisplayName("D1 : le regard d'un cockpit ou d'une vue fixe reste dans ses bornes ; 180 le laisse libre")
    void regardBorne() {
        assertArrayEquals(new float[] {30f, 10f}, ViewRig.bounded(0, 0, 50, 40, 30, 10), 1e-5f);
        assertArrayEquals(new float[] {-30f, -10f}, ViewRig.bounded(0, 0, -50, -40, 30, 10), 1e-5f);
        assertArrayEquals(new float[] {100f, 0f}, ViewRig.bounded(100, 0, 70, 40, 0, 0), 1e-5f, "figée");
        assertArrayEquals(new float[] {150f, 45f}, ViewRig.bounded(0, 0, 150, 45, 180, 90), 1e-5f, "libre");
    }

    @Test
    @DisplayName("ADR-177 D1 : l'œil de l'occupant — déclaré dans le repère du siège, sinon celui de Minecraft à l'échelle")
    void oeilDeLOccupant() {
        float s = (float) Math.sqrt(0.5);
        SeatPlacement.Pose siege = new SeatPlacement.Pose(1, 64, 3, new float[] {0, s, 0, s});
        double[] minecraft = {1, 65.27, 3};
        double[] declare = ViewRig.occupantEye(
                new Seating.Occupant(Seating.Pose.SIT, 0.5f, new float[] {0, 0.75f, 1}), siege, minecraft);
        assertArrayEquals(new double[] {2, 64.75, 3}, declare, 1e-6, "déclaré : tourné comme le siège, l'échelle ignorée");
        double[] reduit = ViewRig.occupantEye(new Seating.Occupant(Seating.Pose.SIT, 0.5f, null), siege, minecraft);
        assertArrayEquals(new double[] {1, 64.635, 3}, reduit, 1e-9, "l'écart au point du siège, à moitié");
        double[] vanilla = ViewRig.occupantEye(Seating.Occupant.DEFAULT, siege, minecraft);
        assertArrayEquals(minecraft, vanilla, 0, "rien de réglé : l'œil de Minecraft, au bit près");
    }

    @Test
    @DisplayName("Un point du repère d'un siège tourné : un quart de tour autour de Y envoie +Z sur +X")
    void repereTourne() {
        float s = (float) Math.sqrt(0.5);
        double[] point = ViewRig.transform(new double[] {1, 2, 3}, new float[] {0, s, 0, s}, new float[] {0, 0, 1});
        assertEquals(2, point[0], 1e-6);
        assertEquals(2, point[1], 1e-6);
        assertEquals(3, point[2], 1e-6);
        float[] angles = ViewRig.angles(0, 0, 1);
        assertEquals(0, angles[0], 1e-6);
        assertEquals(90, ViewRig.angles(-1, 0, 0)[0], 1e-4, "l'avant -X : lacet 90");
    }

    /** ADR-209 D2 : un véhicule à plat dont l'avant regarde au lacet 0, puis penché à droite de {@code bank}. */
    private static float[] penche(double bank) {
        return AttachedLookTest.array(AttachedLookTest.seat(0, 0, bank));
    }

    @Test
    @DisplayName("T-456 : à plat et à l'arrêt, la poursuite solidaire se pose comme la poursuite à l'horizon tenu")
    void poursuiteSolidaireAPlat() {
        VehicleViews.View vue = poursuite(10, 2.5, 200, 1500);
        ViewRig.Shot tenu = new ViewRig().follow(vue, ORIGINE, 0, ARRET, 4, 0, 0, 16, LIBRE);
        ViewRig.Tilted solidaire = new ViewRig().followAttached(vue, ORIGINE, penche(0), 4, 0, 0, 16, LIBRE);
        assertEquals(tenu.x(), solidaire.x(), 1e-4);
        assertEquals(tenu.y(), solidaire.y(), 1e-4);
        assertEquals(tenu.z(), solidaire.z(), 1e-4);
        assertEquals(tenu.yaw(), solidaire.yaw(), 1e-3);
        assertEquals(tenu.pitch(), solidaire.pitch(), 1e-3);
        assertEquals(0, solidaire.roll(), 1e-3);
    }

    @Test
    @DisplayName("T-456 : penché, la poursuite solidaire reste à sa place dans le repère du véhicule, et penche")
    void poursuiteSolidairePenchee() {
        ViewRig.Tilted vue = new ViewRig().followAttached(poursuite(10, 2.5, 0, 1500), ORIGINE, penche(90), 4, 0, 0,
                16, LIBRE);
        // Couché sur le flanc droit : le haut du véhicule est à sa droite, -X quand il regarde au lacet 0.
        assertEquals(-2.5, vue.x(), 1e-4);
        assertEquals(64, vue.y(), 1e-4);
        assertEquals(-10, vue.z(), 1e-4);
        assertTrue(vue.roll() > 45, "la vue penche avec lui : " + vue.roll());
    }

    @Test
    @DisplayName("T-456 : en boucle, la poursuite solidaire tourne continûment avec le véhicule")
    void poursuiteSolidaireEnBoucle() {
        ViewRig rig = new ViewRig();
        VehicleViews.View vue = poursuite(10, 2.5, 0, 1500);
        ViewRig.Tilted avant = null;
        for (int degres = 0; degres <= 360; degres += 3) {
            ViewRig.Tilted apres = rig.followAttached(vue, ORIGINE,
                    AttachedLookTest.array(AttachedLookTest.seat(0, degres, 0)), 4, 0, degres * 16, 16, LIBRE);
            if (avant != null) {
                double pas = Math.sqrt(Math.pow(apres.x() - avant.x(), 2) + Math.pow(apres.y() - avant.y(), 2)
                        + Math.pow(apres.z() - avant.z(), 2));
                assertEquals(2 * Math.sqrt(100 + 2.5 * 2.5) * Math.sin(Math.toRadians(1.5)), pas, 0.02,
                        "à " + degres);
            }
            avant = apres;
        }
    }

    @Test
    @DisplayName("T-456 : la souris fait tourner la poursuite solidaire autour du véhicule, dans son repère")
    void poursuiteSolidaireEnOrbite() {
        ViewRig rig = new ViewRig();
        VehicleViews.View vue = poursuite(10, 2, 0, 1500);
        rig.followAttached(vue, ORIGINE, penche(0), 4, 0, 0, 16, LIBRE);
        ViewRig.Tilted cote = rig.followAttached(vue, ORIGINE, penche(0), 4, 90, 16, 16, LIBRE);
        assertEquals(10, cote.x(), 1e-4, "comme la poursuite à l'horizon tenu");
        assertEquals(90, cote.yaw(), 1e-3);
    }

    @Test
    @DisplayName("T-456 : la poursuite solidaire lisse l'assiette qu'elle suit sur smoothing_ms")
    void poursuiteSolidaireLissee() {
        ViewRig rig = new ViewRig();
        VehicleViews.View vue = poursuite(10, 2, 200, 1500);
        rig.followAttached(vue, ORIGINE, penche(0), 4, 0, 0, 16, LIBRE);
        ViewRig.Tilted premiere = rig.followAttached(vue, ORIGINE, penche(60), 4, 0, 16, 16, LIBRE);
        assertTrue(premiere.roll() > 0 && premiere.roll() < 15, "un premier pas : " + premiere.roll());
        ViewRig.Tilted ensuite = premiere;
        for (int i = 2; i < 200; i++) {
            ensuite = rig.followAttached(vue, ORIGINE, penche(60), 4, 0, 16 * i, 16, LIBRE);
        }
        assertTrue(ensuite.roll() > 55, "puis il rejoint le véhicule : " + ensuite.roll());
    }

    @Test
    @DisplayName("T-456 : en vue solidaire, l'œil s'incline avec le siège ; déclaré, il reste dans son repère")
    void oeilSolidaire() {
        float[] couche = penche(90);
        SeatPlacement.Pose siege = new SeatPlacement.Pose(1, 64, 3, couche);
        double[] minecraft = {1, 65.6, 3};
        double[] incline = ViewRig.attachedEye(Seating.Occupant.DEFAULT, siege, minecraft);
        assertArrayEquals(new double[] {-0.6, 64, 3}, incline, 1e-5, "la tête part du côté du haut du siège");
        double[] aPlat = ViewRig.attachedEye(Seating.Occupant.DEFAULT, new SeatPlacement.Pose(1, 64, 3, penche(0)),
                minecraft);
        assertArrayEquals(minecraft, aPlat, 1e-5, "à plat, l'œil de Minecraft");
        double[] declare = ViewRig.attachedEye(
                new Seating.Occupant(Seating.Pose.SIT, 0.5f, new float[] {0, 0.75f, 0}), siege, minecraft);
        assertArrayEquals(new double[] {0.25, 64, 3}, declare, 1e-5);
    }
}
