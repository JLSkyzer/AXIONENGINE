package dev.axion.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.DoubleFunction;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * L'interpolation de 21.7 (ADR-150 D7), à horloge simulée : Hermite, slerp, extrapolation bornée puis
 * figement (T-414), correction douce ou téléportation, et le mouvement à travers un réseau simulé — retard et
 * gigue (T-413), snapshots jetés à l'émission (T-412).
 */
class InterpolationTest {

    private static final double EXTRAPOLATION_MS = 250;
    private static final double SNAP = 2.0;
    private static final float[] DROIT = {0f, 0f, 0f, 1f};

    private static AssemblyState etat(double[] p, double[] v, float[] q, float[] w) {
        return AssemblyState.of(p, q, new float[] {(float) v[0], (float) v[1], (float) v[2]}, w,
                new float[] {-0.5f, -0.5f, -0.5f}, new float[] {0.5f, 0.5f, 0.5f}, false);
    }

    private static AssemblyState etat(double x, double vx) {
        return etat(new double[] {x, 64, 0}, new double[] {vx, 0, 0}, DROIT, new float[3]);
    }

    private static float[] autourDeY(double radians) {
        return new float[] {0f, (float) Math.sin(radians / 2), 0f, (float) Math.cos(radians / 2)};
    }

    private static double angleAutourDeY(float[] q) {
        return 2 * Math.atan2(q[1], q[3]);
    }

    @Test
    @DisplayName("T-1275 : le chemin d'un tick, rapporté au seuil lissé, suit la vitesse et l'échelle (R-2413)")
    void cheminDUnTick() {
        Interpolation interpolation = new Interpolation(EXTRAPOLATION_MS, SNAP);
        assertEquals(0.0, interpolation.tickShift(), "sans état");
        interpolation.push(0, etat(0, 160), 0, 0);
        assertEquals(4.0, interpolation.tickShift(), 1e-3, "8 blocs par tick pour un seuil de 2");
        Interpolation loin = new Interpolation(EXTRAPOLATION_MS, SNAP);
        loin.push(0, etat(0, 160), 10f, 0, 0);
        assertEquals(0.4, loin.tickShift(), 1e-3, "à l'échelle 10, dix fois moins de blocs");
    }

    @Test
    @DisplayName("ADR-207 D5 : à l'échelle 10, l'extrapolation avance au dixième de la vitesse, et la pose garde la vitesse réelle")
    void extrapolationALEchelleDesDistances() {
        Interpolation interpolation = new Interpolation(EXTRAPOLATION_MS, SNAP);
        interpolation.push(0, etat(0, 30), 10f, 0, 0);
        interpolation.push(1, etat(0.15, 30), 10f, 0, 0);
        // 100 ms après le dernier : 3 m/s de chemin, et non 30.
        Interpolation.Pose pose = interpolation.sample(150, 150);
        assertEquals(Interpolation.Mode.EXTRAPOLATED, pose.mode());
        assertEquals(0.15 + 3.0 * 0.1, pose.x(), 2e-3);
        Interpolation sans = new Interpolation(EXTRAPOLATION_MS, SNAP);
        sans.push(0, etat(0, 30), 0, 0);
        sans.push(1, etat(0.15, 30), 0, 0);
        assertEquals(0.15 + 30.0 * 0.1, sans.sample(150, 150).x(), 2e-3, "l'échelle 1 est inchangée");
    }

    @Test
    @DisplayName("ADR-207 D5 : à l'échelle 10, les tangentes d'Hermite sont celles du chemin : un quart de pas reste sur la droite")
    void hermiteALEchelleDesDistances() {
        Interpolation interpolation = new Interpolation(EXTRAPOLATION_MS, SNAP);
        interpolation.push(0, etat(0, 30), 10f, 0, 0);
        interpolation.push(1, etat(0.15, 30), 10f, 0, 0);
        // Au quart de l'intervalle de 50 ms : 0,0375 sur la droite ; des tangentes de 30 m/s l'enverraient à 0,16.
        Interpolation.Pose pose = interpolation.sample(12.5, 12.5);
        assertEquals(Interpolation.Mode.INTERPOLATED, pose.mode());
        assertEquals(0.0375, pose.x(), 2e-3);
    }

    @Test
    @DisplayName("ADR-207 D5 : la téléportation se juge sur le chemin : 2,5 blocs en 50 ms à l'échelle 10 est un saut, pas à l'échelle 1")
    void teleportationALEchelleDesDistances() {
        Interpolation avec = new Interpolation(EXTRAPOLATION_MS, 1.0);
        avec.push(0, etat(0, 30), 10f, 0, 0);
        avec.push(1, etat(2.5, 30), 10f, 0, 0);
        assertEquals(Interpolation.Mode.HELD, avec.sample(25, 25).mode(), "le départ est tenu jusqu'à l'arrivée");
        Interpolation sans = new Interpolation(EXTRAPOLATION_MS, 1.0);
        sans.push(0, etat(0, 30), 0, 0);
        sans.push(1, etat(2.5, 30), 0, 0);
        assertEquals(Interpolation.Mode.INTERPOLATED, sans.sample(25, 25).mode(), "à 30 m/s, 2,5 blocs sont du chemin");
    }

    @Test
    @DisplayName("21.7 : Hermite sur position et vitesse reproduit une chute, aux pas de la quantification près")
    void hermiteReproduitUneChute() {
        Interpolation interpolation = new Interpolation(EXTRAPOLATION_MS, SNAP);
        DoubleFunction<double[]> position = t -> new double[] {5 * t, 80 + 3 * t - 4.905 * t * t, -2 * t};
        DoubleFunction<double[]> vitesse = t -> new double[] {5, 3 - 9.81 * t, -2};
        for (long tick = 0; tick <= 40; tick += 2) {
            double t = tick * 0.05;
            interpolation.push(tick, etat(position.apply(t), vitesse.apply(t), DROIT, new float[3]), 0, 0);
        }
        double pire = 0;
        for (double ms = 0; ms <= 2000; ms += 7) {
            Interpolation.Pose pose = interpolation.sample(ms, ms);
            double[] vrai = position.apply(ms / 1000.0);
            pire = Math.max(pire, Math.max(Math.abs(pose.x() - vrai[0]),
                    Math.max(Math.abs(pose.y() - vrai[1]), Math.abs(pose.z() - vrai[2]))));
        }
        assertTrue(pire < 3e-3, "écart à la trajectoire " + pire + " bloc");
    }

    /** L'angle, en degrés, de la rotation qui mène de {@code q} à l'orientation de {@code attendu} radians autour de Y. */
    private static double ecartAutourDeY(double attendu, float[] q) {
        float[] r = autourDeY(attendu);
        double dot = Math.abs(r[0] * q[0] + r[1] * q[1] + r[2] * q[2] + r[3] * q[3]);
        return Math.toDegrees(2 * Math.acos(Math.min(1.0, dot)));
    }

    @Test
    @DisplayName("ADR-151 D9 : les corps secondaires s'interpolent au temps de rendu de la racine, puis sont tenus")
    void lesCorpsSecondairesSInterpolent() {
        Interpolation interpolation = new Interpolation(EXTRAPOLATION_MS, SNAP);
        AssemblyState.Body ouverte = AssemblyState.Body.of(5, new double[] {2, 0, 0}, DROIT);
        AssemblyState.Body fermee = AssemblyState.Body.of(5, new double[] {2, 0, 4}, autourDeY(Math.PI / 2));
        AssemblyState.Body tombe = AssemblyState.Body.of(9, new double[] {-1, 0, 0}, DROIT);
        AssemblyState.Body tient = AssemblyState.Body.of(9, new double[] {-3, 0, 0}, DROIT);
        AssemblyState.Body roue = AssemblyState.Body.of(12, new double[] {0, -1, 0}, DROIT);
        // Les corps se reconnaissent à leur node, pas à leur rang.
        interpolation.push(0, etat(0, 0).with(List.of(tient, ouverte), AssemblyState.JointBits.NONE), 0, 0);
        interpolation.push(2, etat(0, 0).with(List.of(fermee, tombe, roue), AssemblyState.JointBits.NONE), 0, 0);

        Interpolation.Pose milieu = interpolation.sample(50, 50);
        assertEquals(3, milieu.bodies().size());
        Interpolation.BodyPose porte = milieu.bodies().get(0);
        assertEquals(5, porte.node());
        assertEquals(2.0, porte.offset()[2], 1e-3, "à mi-chemin de 0 à 4");
        assertTrue(ecartAutourDeY(Math.PI / 4, porte.rotation()) < 0.5, "à mi-rotation, par slerp");
        assertEquals(9, milieu.bodies().get(1).node());
        assertEquals(-2.0, milieu.bodies().get(1).offset()[0], 1e-3, "à mi-chemin de −3 à −1, rang changé");
        assertEquals(-1.0, milieu.bodies().get(2).offset()[1], 1e-3, "un corps que la base n'a pas : tel quel");

        // Au-delà du dernier snapshot, la racine extrapole et les corps sont tenus.
        Interpolation.Pose apres = interpolation.sample(200, 200);
        assertEquals(Interpolation.Mode.EXTRAPOLATED, apres.mode());
        assertEquals(4.0, apres.bodies().get(0).offset()[2], 1e-3);

        // Un snapshot qui corrige la racine laisse les corps à leur interpolation.
        interpolation.push(6, etat(1, 0).with(List.of(fermee, tombe), AssemblyState.JointBits.NONE), 200, 200);
        Interpolation.Pose corrigee = interpolation.sample(210, 210);
        assertTrue(corrigee.x() < 0.3, "une correction retient la racine près de ce qui s'affichait : x = "
                + corrigee.x());
        assertEquals(2, corrigee.bodies().size(), "les corps passent la correction");
        assertEquals(4.0, corrigee.bodies().get(0).offset()[2], 1e-3);
    }

    @Test
    @DisplayName("21.7 : la rotation passe par slerp, au plus court, et l'emprise glisse")
    void laRotationPasseParSlerp() {
        Interpolation interpolation = new Interpolation(EXTRAPOLATION_MS, SNAP);
        interpolation.push(0, etat(new double[] {0, 64, 0}, new double[3], DROIT, new float[3]), 0, 0);
        interpolation.push(2, AssemblyState.of(new double[] {0, 64, 0}, autourDeY(Math.PI / 2), new float[3],
                new float[3], new float[] {-1.5f, -0.5f, -0.5f}, new float[] {0.5f, 0.5f, 1.5f}, false), 0, 0);
        Interpolation.Pose milieu = interpolation.sample(50, 50);
        assertEquals(Interpolation.Mode.INTERPOLATED, milieu.mode());
        assertEquals(Math.PI / 4, angleAutourDeY(milieu.rotation()), Math.toRadians(0.3));
        assertEquals(-1.0f, milieu.boundsMin()[0], 1e-3f);
        assertEquals(1.0f, milieu.boundsMax()[2], 1e-3f);

        // 170° puis −60° : le plus court passe par 180°, de 130°. Leurs quaternions, chacun avec sa plus grande
        // composante positive comme les rend la quantification, sont de produit scalaire négatif.
        Interpolation court = new Interpolation(EXTRAPOLATION_MS, SNAP);
        court.push(0, etat(new double[] {0, 64, 0}, new double[3], autourDeY(Math.toRadians(170)), new float[3]), 0, 0);
        court.push(2, etat(new double[] {0, 64, 0}, new double[3], autourDeY(Math.toRadians(-60)), new float[3]), 0, 0);
        double ecart = ecartAutourDeY(Math.toRadians(235), court.sample(50, 50).rotation());
        assertTrue(ecart < 0.3, "à mi-chemin du plus court, à " + ecart + "° près");
    }

    @Test
    @DisplayName("T-414 : sans snapshot, l'extrapolation suit les vitesses pendant 250 ms, puis l'assembly se fige")
    void t414_extrapolationBorneePuisFigement() {
        Interpolation interpolation = new Interpolation(EXTRAPOLATION_MS, SNAP);
        interpolation.push(0, etat(new double[] {-4, 64, 0}, new double[] {4, 0, 0}, DROIT, new float[] {0, (float) Math.PI, 0}), 0, 0);
        interpolation.push(20, etat(new double[] {0, 64, 0}, new double[] {4, 0, 0}, DROIT, new float[] {0, (float) Math.PI, 0}), 0, 0);

        Interpolation.Pose a = interpolation.sample(1100, 1100);
        assertEquals(Interpolation.Mode.EXTRAPOLATED, a.mode());
        assertEquals(0.4, a.x(), 2e-3);
        Interpolation.Pose borne = interpolation.sample(1250, 1250);
        assertEquals(Interpolation.Mode.EXTRAPOLATED, borne.mode());
        assertEquals(1.0, borne.x(), 2e-3);
        assertEquals(Math.PI / 4, angleAutourDeY(borne.rotation()), Math.toRadians(0.5), "π rad/s pendant 250 ms");
        Interpolation.Pose figee = interpolation.sample(1251, 1251);
        assertEquals(Interpolation.Mode.FROZEN, figee.mode());
        assertEquals(borne.x(), figee.x(), 1e-12);
        assertEquals(borne.x(), interpolation.sample(5000, 5000).x(), 1e-12, "figée, elle ne bouge plus");
    }

    @Test
    @DisplayName("21.7 : au retour d'un snapshot, l'écart se résorbe en 200 ms ; au-delà de net.snap_threshold, téléportation")
    void leRetourDUnSnapshotCorrigeSansSaut() {
        Interpolation interpolation = new Interpolation(EXTRAPOLATION_MS, SNAP);
        interpolation.push(0, etat(-4, 4), 0, 0);
        interpolation.push(20, etat(0, 4), 0, 0);
        assertEquals(1.0, interpolation.sample(1300, 1300).x(), 2e-3, "figée à +1 après 250 ms d'extrapolation");
        // L'assembly s'est arrêtée à 0,5 : le snapshot arrive, l'affichage ne saute pas.
        interpolation.push(26, etat(0.5, 0), 1300, 1300);
        assertEquals(1.0, interpolation.sample(1300, 1300).x(), 2e-3, "aucun saut à l'arrivée");
        assertEquals(0.75, interpolation.sample(1400, 1400).x(), 2e-3, "à mi-chemin après 100 ms");
        assertEquals(0.5, interpolation.sample(1500, 1500).x(), 2e-3, "résorbé après 200 ms");

        Interpolation loin = new Interpolation(EXTRAPOLATION_MS, SNAP);
        loin.push(0, etat(-4, 4), 0, 0);
        loin.push(20, etat(0, 4), 0, 0);
        loin.sample(1300, 1300);
        loin.push(26, etat(5, 0), 1300, 1300);
        assertEquals(5.0, loin.sample(1300, 1300).x(), 2e-3, "4 blocs d'écart : téléportation");
    }

    @Test
    @DisplayName("ADR-168 D5 : le seuil de téléportation vaut net.snap_threshold jusqu'à 20 m/s, puis croît avec la vitesse, borné")
    void leSeuilDeTeleportationSuitLaVitesse() {
        assertEquals(2.0, Interpolation.snapDistance(2.0, 0), 1e-9);
        assertEquals(2.0, Interpolation.snapDistance(2.0, 20), 1e-9, "le réglage est le plancher");
        assertEquals(4.0, Interpolation.snapDistance(2.0, 40), 1e-9, "deux ticks de chemin à 40 m/s");
        assertEquals(16.0, Interpolation.snapDistance(2.0, 160), 1e-9);
        assertEquals(16.0, Interpolation.snapDistance(2.0, 5000), 1e-9, "borné");
        assertEquals(0.0, Interpolation.snapDistance(0.0, 100), 1e-9, "à 0, tout écart téléporte");
    }

    @Test
    @DisplayName("ADR-168 D5 : un véhicule arrêté par le snapshot se téléporte au seuil du réglage, si vite qu'il ait été")
    void unArretNElargitPasLeSeuil() {
        Interpolation interpolation = new Interpolation(EXTRAPOLATION_MS, SNAP);
        interpolation.push(0, etat(-60, 60), 0, 0);
        interpolation.push(20, etat(0, 60), 0, 0);
        interpolation.sample(1100, 1100);
        // Extrapolé à 6 blocs ; le serveur le dit arrêté à 3 : la vitesse n'explique plus l'écart.
        interpolation.push(22, etat(3, 0), 1100, 1100);
        assertEquals(3.0, interpolation.sample(1100, 1100).x(), 2e-3);
        assertEquals(1, interpolation.snaps());
    }

    @Test
    @DisplayName("21.7 : l'orientation se corrige elle aussi en 200 ms, sans saut")
    void laRotationSeCorrigeSansSaut() {
        Interpolation interpolation = new Interpolation(EXTRAPOLATION_MS, SNAP);
        float[] tourne = {0f, (float) Math.PI, 0f};
        interpolation.push(0, etat(new double[] {0, 64, 0}, new double[3], DROIT, tourne), 0, 0);
        interpolation.push(20, etat(new double[] {0, 64, 0}, new double[3], DROIT, tourne), 0, 0);
        assertEquals(Math.PI / 4, angleAutourDeY(interpolation.sample(1300, 1300).rotation()), Math.toRadians(0.5),
                "figée après π rad/s pendant 250 ms");
        // Elle s'était arrêtée droite : seule l'orientation diffère.
        interpolation.push(26, etat(new double[] {0, 64, 0}, new double[3], DROIT, new float[3]), 1300, 1300);
        assertEquals(Math.PI / 4, angleAutourDeY(interpolation.sample(1300, 1300).rotation()), Math.toRadians(0.5),
                "aucun saut à l'arrivée");
        assertEquals(Math.PI / 8, angleAutourDeY(interpolation.sample(1400, 1400).rotation()), Math.toRadians(0.5));
        assertEquals(0, angleAutourDeY(interpolation.sample(1500, 1500).rotation()), Math.toRadians(0.5));
    }

    @Test
    @DisplayName("L'extrapolation et le seuil de téléportation sont ceux de la configuration du client")
    void lesReglagesSontCeuxDuClient() {
        Interpolation interpolation = Interpolation.of(RenderClockTest.config(
                Map.of("net.extrapolation_max_ms", 400L, "net.snap_threshold", 0.5)));
        interpolation.push(0, etat(-4, 4), 0, 0);
        interpolation.push(20, etat(0, 4), 0, 0);
        Interpolation.Pose pose = interpolation.sample(1400, 1400);
        assertEquals(Interpolation.Mode.EXTRAPOLATED, pose.mode());
        assertEquals(1.6, pose.x(), 2e-3, "4 m/s pendant 400 ms");
        // Arrêtée à 0,9 : 0,7 bloc d'écart, au-delà de 0,5 : téléportation.
        interpolation.push(28, etat(0.9, 0), 1400, 1400);
        assertEquals(0.9, interpolation.sample(1400, 1400).x(), 2e-3);
    }

    @Test
    @DisplayName("ADR-183 D2 : une téléportation entre deux snapshots ne se dessine pas comme une glissade")
    void uneTeleportationNeGlissePas() {
        Interpolation interpolation = new Interpolation(EXTRAPOLATION_MS, SNAP);
        interpolation.push(0, etat(0, 0), 0, 0);
        interpolation.push(2, etat(100, 0), 0, 0);
        assertEquals(0.0, interpolation.sample(50, 50).x(), 2e-3, "tenue à son départ jusqu'au tick de l'arrivée");
        assertEquals(100.0, interpolation.sample(100, 100).x(), 2e-3, "puis à son arrivée, d'un coup");
        // Rapide, elle ne se téléporte pas : 100 m/s sur 100 ms font dix blocs, interpolés.
        Interpolation rapide = new Interpolation(EXTRAPOLATION_MS, SNAP);
        rapide.push(0, etat(0, 100), 0, 0);
        rapide.push(2, etat(10, 100), 0, 0);
        assertEquals(5.0, rapide.sample(50, 50).x(), 2e-2);
    }

    @Test
    @DisplayName("31.4 : le dernier état reçu se lit tel quel, à côté de la pose dessinée")
    void leDernierEtatRecuSeLitTelQuel() {
        Interpolation interpolation = new Interpolation(EXTRAPOLATION_MS, SNAP);
        assertNull(interpolation.latest());
        interpolation.push(0, etat(-4, 4), 0, 0);
        interpolation.push(20, etat(0, 4), 0, 0);
        Interpolation.Pose recu = interpolation.latest();
        assertEquals(0.0, recu.x(), 2e-3, "le snapshot du tick 20, pas la pose interpolée");
        assertEquals(Interpolation.Mode.HELD, recu.mode());
        assertEquals(-2.0, interpolation.sample(500, 500).x(), 2e-3, "la pose dessinée, elle, est à mi-chemin");
    }

    @Test
    @DisplayName("Avant tout snapshot, rien ; le premier est tenu ; le tampon est borné")
    void avantToutSnapshotRien() {
        Interpolation interpolation = new Interpolation(EXTRAPOLATION_MS, SNAP);
        assertNull(interpolation.sample(0, 0));
        interpolation.push(10, etat(3, 0), 0, 0);
        Interpolation.Pose tenue = interpolation.sample(100, 100);
        assertEquals(Interpolation.Mode.HELD, tenue.mode());
        assertEquals(3.0, tenue.x(), 2e-3);
        interpolation.push(10, etat(9, 0), 100, 100);
        interpolation.push(4, etat(9, 0), 100, 100);
        assertEquals(1, interpolation.buffered(), "un snapshot qui n'est pas plus récent que le dernier est ignoré");
        assertEquals(3.0, interpolation.sample(100, 100).x(), 2e-3);
        for (long tick = 11; tick < 200; tick++) {
            interpolation.push(tick, etat(tick, 0), 0, 0);
        }
        assertEquals(Interpolation.MAX_SAMPLES, interpolation.buffered());
    }

    /** Un réseau simulé : le serveur émet à 10 Hz ; chaque snapshot arrive après un retard, dans l'ordre. */
    private static final class Reseau {
        final ServerClock horloge = new ServerClock();
        final Interpolation interpolation = new Interpolation(EXTRAPOLATION_MS, SNAP);
        final ArrayDeque<double[]> enRoute = new ArrayDeque<>();
        final double delai;
        double derniereArrivee;

        Reseau(double delaiInterpolation) {
            this.delai = delaiInterpolation;
        }

        void emettre(long tick, double arriveeMs) {
            derniereArrivee = Math.max(derniereArrivee, arriveeMs);
            enRoute.addLast(new double[] {tick, derniereArrivee});
        }

        /** Une image du client à {@code maintenant} : les arrivées, puis la pose. */
        Interpolation.Pose image(double maintenant, DoubleFunction<AssemblyState> etatA) {
            while (!enRoute.isEmpty() && enRoute.peekFirst()[1] <= maintenant) {
                double[] arrivee = enRoute.removeFirst();
                long tick = (long) arrivee[0];
                horloge.onSnapshot(tick, (long) (arrivee[1] * 1e6));
                interpolation.push(tick, etatA.apply(tick * 50.0), rendu(maintenant), maintenant);
            }
            return horloge.known() ? interpolation.sample(rendu(maintenant), maintenant) : null;
        }

        double rendu(double maintenant) {
            return horloge.serverMillis((long) (maintenant * 1e6)) - delai;
        }
    }

    @Test
    @DisplayName("T-413 : 200 ms de retard et ±30 ms de gigue, le mouvement s'affiche sans saccade")
    void t413_latenceSansSaccade() {
        Random random = new Random(413);
        Reseau reseau = new Reseau(100);
        DoubleFunction<AssemblyState> etat = ms -> etat(5 * ms / 1000.0, 5);
        for (long tick = 0; tick <= 400; tick += 2) {
            reseau.emettre(tick, tick * 50.0 + 200 + (random.nextDouble() * 60 - 30));
        }
        double frame = 1000.0 / 60;
        double precedente = Double.NaN;
        double pireSaut = 0;
        double pireEcart = 0;
        for (double maintenant = 0; maintenant < 20_000; maintenant += frame) {
            Interpolation.Pose pose = reseau.image(maintenant, etat);
            if (pose == null || maintenant < 1500) {
                precedente = pose == null ? Double.NaN : pose.x();
                continue;
            }
            if (!Double.isNaN(precedente)) {
                pireSaut = Math.max(pireSaut, Math.abs(pose.x() - precedente - 5 * frame / 1000.0));
            }
            precedente = pose.x();
            double rendu = reseau.rendu(maintenant);
            if (rendu <= 400 * 50.0) {
                pireEcart = Math.max(pireEcart, Math.abs(pose.x() - 5 * rendu / 1000.0));
            }
        }
        System.out.printf("T-413 : écart d'une image au pas attendu au plus %.4f bloc, à la trajectoire %.4f bloc%n",
                pireSaut, pireEcart);
        assertTrue(pireSaut < 0.02, "saccade de " + pireSaut + " bloc entre deux images");
        assertTrue(pireEcart < 0.02, "écart à la trajectoire " + pireEcart + " bloc");
    }

    @Test
    @DisplayName("T-412 : 20 % des snapshots jetés à l'émission, une trajectoire courbe reste plausible")
    void t412_pertePlausible() {
        Random random = new Random(412);
        Reseau reseau = new Reseau(100);
        // Un cercle de 5 blocs à 1 rad/s : vitesse tangente de 5 m/s.
        DoubleFunction<AssemblyState> etat = ms -> {
            double t = ms / 1000.0;
            return etat(new double[] {5 * Math.cos(t), 64, 5 * Math.sin(t)},
                    new double[] {-5 * Math.sin(t), 0, 5 * Math.cos(t)}, DROIT, new float[3]);
        };
        int jetes = 0;
        int serie = 0;
        int pireSerie = 0;
        for (long tick = 0; tick <= 400; tick += 2) {
            if (random.nextDouble() < 0.2) {
                jetes++;
                pireSerie = Math.max(pireSerie, ++serie);
                continue;
            }
            serie = 0;
            reseau.emettre(tick, tick * 50.0 + 50);
        }
        // Un snapshot arrive quand le rendu est 100 ms derrière lui ; après n pertes, le suivant arrive
        // n × 100 ms plus tard. Le rendu extrapole jusque-là, 250 ms au plus, puis fige : voilà l'écart au
        // cercle que 21.7 admet au bout du plus long trou. L'interpolation ne doit rien y ajouter.
        double trou = pireSerie * 0.1;
        double admis = Math.hypot(5 - 5 * Math.cos(trou), 5 * Math.min(trou, 0.25) - 5 * Math.sin(trou));
        double frame = 1000.0 / 60;
        double pire = 0;
        double pirePas = 0;
        double[] precedente = null;
        for (double maintenant = 0; maintenant < 20_000; maintenant += frame) {
            Interpolation.Pose pose = reseau.image(maintenant, etat);
            double rendu = reseau.rendu(maintenant);
            if (pose == null || maintenant < 1500 || rendu > 400 * 50.0) {
                precedente = null;
                continue;
            }
            double t = rendu / 1000.0;
            pire = Math.max(pire, Math.hypot(pose.x() - 5 * Math.cos(t), pose.z() - 5 * Math.sin(t)));
            if (precedente != null) {
                pirePas = Math.max(pirePas, Math.hypot(pose.x() - precedente[0], pose.z() - precedente[1]));
            }
            precedente = new double[] {pose.x(), pose.z()};
        }
        // Le pas d'une image : 5 m/s pendant 1/60 s, plus la correction qui résorbe l'écart admis en 200 ms.
        double pasAdmis = 5 * frame / 1000 + admis * frame / Interpolation.CORRECTION_MILLIS;
        System.out.printf("T-412 : %d snapshot(s) jeté(s) sur 201, jusqu'à %d de suite ; écart à la trajectoire au "
                + "plus %.4f bloc (admis %.4f), pas d'une image au plus %.4f bloc (admis %.4f)%n",
                jetes, pireSerie, pire, admis, pirePas, pasAdmis);
        assertTrue(jetes > 20, "le scénario doit jeter des snapshots : " + jetes);
        assertTrue(pireSerie >= 3, "le scénario doit dépasser la borne d'extrapolation : " + pireSerie);
        // 0,01 bloc de marge : quantification, et reliquat d'une correction d'un trou précédent.
        assertTrue(pire <= admis + 0.01, "écart à la trajectoire " + pire + " bloc, admis " + admis);
        assertTrue(pirePas <= pasAdmis + 0.005, "pas d'une image de " + pirePas + " bloc : téléportation");
    }

    @Test
    @DisplayName("L'horloge du serveur vise l'arrivée la moins retardée, sur une fenêtre glissante")
    void lHorlogeViseLArriveeLaMoinsRetardee() {
        ServerClock horloge = new ServerClock();
        assertTrue(Double.isNaN(horloge.serverMillis(0)));
        assertTrue(Double.isNaN(horloge.targetMillis(0)));
        // Ticks 0, 2, 4 arrivés après 120, 80 et 150 ms : le décalage visé est celui de 80 ms.
        horloge.onSnapshot(0, 120_000_000L);
        horloge.onSnapshot(2, 180_000_000L);
        horloge.onSnapshot(4, 350_000_000L);
        assertEquals(500 - 80, horloge.targetMillis(500_000_000L), 1e-6);
        // Deux secondes plus tard, l'arrivée rapide est sortie de la fenêtre : le serveur a pris du retard.
        horloge.onSnapshot(50, 2_700_000_000L);
        assertEquals(2700 - 200, horloge.targetMillis(2_700_000_000L), 1e-6);
    }

    @Test
    @DisplayName("L'estimation rejoint la cible en glissant de 5 % au plus, et ne saute qu'au-delà de 250 ms")
    void lEstimationGlisseVersLaCible() {
        ServerClock horloge = new ServerClock();
        horloge.onSnapshot(20, 1_100_000_000L);
        assertEquals(1000, horloge.serverMillis(1_100_000_000L), 1e-6, "la première estimation est la cible");
        // Une arrivée moins retardée de 10 ms : l'estimation avance de 105 ms par 100 ms jusqu'à la rejoindre.
        horloge.onSnapshot(22, 1_190_000_000L);
        assertEquals(1105, horloge.serverMillis(1_200_000_000L), 1e-6);
        assertEquals(1105, horloge.serverMillis(1_200_000_000L), 1e-6, "même heure, même valeur");
        assertEquals(1210, horloge.serverMillis(1_300_000_000L), 1e-6);
        assertEquals(1310, horloge.serverMillis(1_400_000_000L), 1e-6, "rejointe, elle suit le temps local");
        // La cible recule de 110 ms : l'estimation ralentit à 95 ms par 100 ms, sans reculer.
        assertEquals(3310, horloge.serverMillis(3_400_000_000L), 1e-6);
        horloge.onSnapshot(66, 3_500_000_000L);
        assertEquals(3405, horloge.serverMillis(3_500_000_000L), 1e-6);
        assertEquals(3500, horloge.serverMillis(3_600_000_000L), 1e-6);
        // 500 ms d'écart : glisser prendrait dix secondes, elle saute.
        horloge.onSnapshot(108, 6_000_000_000L);
        assertEquals(5400, horloge.serverMillis(6_000_000_000L), 1e-6);
    }

    private static AssemblyState avecRoue(float compression, float vitesse, boolean dort) {
        AssemblyState.Wheels roues = AssemblyState.Wheels.of(new float[] {compression}, new float[] {vitesse},
                new float[] {0f}, new boolean[] {true});
        return new AssemblyState(0L, 0L, 0L, SmallestThree.encode(0f, 0f, 0f, 1f), AssemblyState.Velocity.ZERO, null, dort)
                .withWheels(roues);
    }

    private static AssemblyState avecVehicule(float rpm, int rapport, float direction, double vx, float[] q) {
        return etat(new double[] {0, 64, 0}, new double[] {vx, 0, 0}, q, new float[3])
                .withVehicle(AssemblyState.Vehicle.of(rpm, 0.5f, rapport, AssemblyState.Vehicle.DRIVER, 1f, 0f,
                        direction, 0f));
    }

    @Test
    @DisplayName("ADR-163 D1 : l'état du véhicule s'interpole avec le corps, et sa vitesse suit l'avant, -Z")
    void leVehiculeSInterpole() {
        Interpolation interpolation = new Interpolation(EXTRAPOLATION_MS, SNAP);
        // Tourné d'un quart de tour autour de y, l'avant -Z regarde vers -X : rouler vers -X, c'est avancer.
        float[] quart = autourDeY(Math.PI / 2);
        interpolation.push(0, avecVehicule(2000f, 1, -1f, -10, quart), 0, 0);
        interpolation.push(2, avecVehicule(4000f, 2, 1f, -20, quart), 0, 0);
        Interpolation.VehiclePose milieu = interpolation.sample(50, 50).vehicle();
        assertEquals(3000f, milieu.rpm(), 2f);
        assertEquals(0f, milieu.steer(), 0.01f, "la direction aussi, pour que le volant suive les roues");
        assertEquals(2, milieu.gear(), "le rapport est celui du snapshot suivant");
        assertEquals(AssemblyState.Vehicle.DRIVER, milieu.flags());
        assertEquals(15f, milieu.speed(), 0.05f);
        assertEquals(15f, milieu.forwardSpeed(), 0.05f, "en avançant, positive");
        Interpolation.Pose figee = interpolation.sample(100 + EXTRAPOLATION_MS + 1, 1000);
        assertEquals(Interpolation.Mode.FROZEN, figee.mode());
        assertEquals(0f, figee.vehicle().speed(), "figée, elle ne roule plus");
        assertEquals(4000f, figee.vehicle().rpm(), 2f, "son moteur reste où il est");

        Interpolation recule = new Interpolation(EXTRAPOLATION_MS, SNAP);
        recule.push(0, avecVehicule(900f, -1, 0f, 3, quart), 0, 0);
        assertEquals(-3f, recule.sample(0, 0).vehicle().forwardSpeed(), 0.05f, "en reculant, négative");
    }

    @Test
    @DisplayName("ADR-159 D9 : les roues s'interpolent, sont tenues après le dernier snapshot, et s'arrêtent figées")
    void lesRouesSInterpolent() {
        Interpolation interpolation = new Interpolation(EXTRAPOLATION_MS, SNAP);
        interpolation.push(0, avecRoue(0f, 10f, false), 0, 0);
        interpolation.push(2, avecRoue(1f, 20f, false), 0, 0);
        Interpolation.WheelPose milieu = interpolation.sample(50, 50).wheels().get(0);
        assertEquals(0.5f, milieu.compression(), 0.02f);
        assertEquals(15f, milieu.spin(), 0.13f);
        Interpolation.Pose apres = interpolation.sample(150, 150);
        assertEquals(Interpolation.Mode.EXTRAPOLATED, apres.mode());
        assertEquals(1f, apres.wheels().get(0).compression(), 0.02f, "tenue");
        assertEquals(20f, apres.wheels().get(0).spin(), 0.13f, "tenue");
        Interpolation.Pose figee = interpolation.sample(100 + EXTRAPOLATION_MS + 1, 1000);
        assertEquals(Interpolation.Mode.FROZEN, figee.mode());
        assertEquals(0f, figee.wheels().get(0).spin(), "figée, la roue ne tourne plus");
        assertEquals(1f, figee.wheels().get(0).compression(), 0.02f, "figée, elle reste où elle est");
    }

    @Test
    @DisplayName("ADR-159 D9 : les roues d'une assembly endormie sont immobiles")
    void lesRouesEndormiesSontImmobiles() {
        Interpolation interpolation = new Interpolation(EXTRAPOLATION_MS, SNAP);
        interpolation.push(0, avecRoue(0f, 10f, true), 0, 0);
        assertEquals(0f, interpolation.sample(0, 0).wheels().get(0).spin());
    }
}
