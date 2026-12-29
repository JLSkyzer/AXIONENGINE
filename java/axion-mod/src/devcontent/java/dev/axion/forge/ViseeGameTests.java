package dev.axion.forge;

import dev.axion.camera.ViewRig;
import dev.axion.definition.SeatMouse;
import dev.axion.definition.Seating;
import dev.axion.seat.AimDirection;
import dev.axion.seat.AimRegulator;
import dev.axion.seat.StickCursor;
import dev.axion.seat.VehicleInput;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import org.joml.Quaternionf;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * CAP-122 (ADR-230) : la souris mène de vrais véhicules. Le régulateur du client, au réglage de la definition,
 * tourne ici un pas par tick sur la pose du serveur, et son entrée passe par la même réception que celle d'un joueur. Le
 * client, lui, le nourrit de la pose prédite : ce qui manque ici est l'écran, pas la boucle.
 *
 * <p>Les tests sont de l'espace {@code axion_visee} : {@code -PessaiEspaces=axion_visee} les lance seuls.
 */
@GameTestHolder("axion_visee")
@PrefixGameTestTemplate(false)
public final class ViseeGameTests {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION visée");

    /** Le dessus du sol du monde plat des essais. */
    private static final double SOL_PLAT = -60.0;

    private ViseeGameTests() {}

    /** Un tronçon du vol : ce que le pilote vise, en degrés, et combien de ticks. */
    private record Troncon(String nom, float cap, float montee, int ticks) {}

    private static final Troncon[] VOL = {
        new Troncon("palier", 0f, 0f, 100),
        new Troncon("à droite", 90f, 0f, 200),
        new Troncon("demi-tour", -90f, 0f, 300),
        new Troncon("montée", -90f, 20f, 100),
        new Troncon("descente", -90f, -15f, 100),
    };

    /**
     * T-1302 : l'avion d'exemple décolle et vole à la visée seule. Le joueur ne tient que les gaz ; il vise dix degrés
     * au-dessus de l'horizon, puis l'horizon, à droite, à l'opposé, plus haut, plus bas. À la fin de chaque tronçon, le nez
     * est sur la visée ; l'avion ne se retourne pas et ne touche pas le sol.
     */
    @GameTest(template = "plancher", batch = "visee_avion", timeoutTicks = 3000)
    public static void t1302_lAvionVoleVersOuLePiloteVise(GameTestHelper helper) {
        voler(helper, "axion:example/plane", 52_000.5);
    }

    private static void voler(GameTestHelper helper, String definition, double x0) {
        ServerLevel level = helper.getLevel();
        double z0 = 40_000.5;
        for (int z = 1; z >= -11; z--) {
            for (int x = -6; x <= 6; x++) {
                ObservateursDeTest.declarer(level, new Vec3(x0 + 128.0 * x, SOL_PLAT + 32.0, z0 + 128.0 * z));
            }
        }
        Set<Long> chunks = new HashSet<>();
        AirGameTests.charger(level, chunks, new Vec3(x0, SOL_PLAT, z0), Vec3.ZERO);
        ServerPlayer joueur = SiegesGameTests.joueur(helper, "viseur");
        AxionEntity[] avion = {AssembliesDeTest.poser(level, definition, new Vec3(x0, SOL_PLAT + 0.05, z0),
                new float[] {0f, 0f, 0f, 1f})};
        AimDirection visee = new AimDirection();
        AimRegulator regulateur = new AimRegulator();
        // Le lacet de Minecraft de l'avant -Z est 180°.
        visee.set(180f, -10f);
        int[] rang = {-1};
        int[] ticks = {0};
        double[] pire = {0.0};
        boolean[] assis = {false};
        String[] faute = {null};
        helper.onEachTick(() -> {
            AxionEntity entite = avion[0];
            if (!assis[0] || rang[0] >= VOL.length || faute[0] != null) {
                return;
            }
            Vec3 vitesse = entite.currentVelocity(false);
            AirGameTests.charger(level, chunks, entite.position(), vitesse);
            AirGameTests.Etat etat = AirGameTests.Etat.de(entite.position().y - SOL_PLAT, vitesse,
                    entite.bodyRotation());
            Seating.Seat siege = entite.declaredSeat(0);
            VehicleInput touches = new VehicleInput(etat.vitesse() < 38.0 ? 1f : 0f, 0f, 0f, 0f, 0f, (byte) 0, 0);
            Quaternionf q = entite.bodyRotation();
            AimRegulator.Command commande = regulateur.step(siege.mouse().aim(), new float[] {q.x, q.y, q.z, q.w},
                    visee.vector(), new double[] {vitesse.x, vitesse.y, vitesse.z});
            VehicleInput entree = touches.withMouse(
                    controle -> siege.mouse().drives(SeatMouse.Mode.AIM, controle), commande::value);
            String refus = entite.receiveInput(joueur, 0, entree);
            double ecart = ecart(q, visee);
            ticks[0]++;
            if (ticks[0] % 5 == 0) {
                LOGGER.info(String.format(Locale.ROOT, "[visée] %s %-9s %4d v=%5.1f alt=%6.1f vz=%5.1f tang=%6.1f"
                                + " roul=%6.1f cap=%6.1f écart=%5.1f t=%+.2f r=%+.2f l=%+.2f", definition,
                        rang[0] < 0 ? "décollage" : VOL[rang[0]].nom(), ticks[0], etat.vitesse(), etat.altitude(),
                        etat.verticale(), etat.tangage(), etat.roulis(), etat.cap(), ecart, commande.pitch(),
                        commande.roll(), commande.yaw()));
            }
            if (refus != null) {
                faute[0] = "entrée refusée : " + refus;
            } else if (Math.abs(etat.roulis()) > 70.0) {
                faute[0] = "roulis de " + etat.roulis() + "°";
            } else if (rang[0] >= 0 && etat.altitude() < 5.0) {
                faute[0] = "au sol au tronçon « " + VOL[rang[0]].nom() + " »";
            } else if (rang[0] < 0 ? etat.altitude() > 40.0 : ticks[0] >= VOL[rang[0]].ticks()) {
                if (rang[0] >= 0) {
                    pire[0] = Math.max(pire[0], ecart);
                    LOGGER.info("[visée] {} : fin du tronçon « {} », nez à {}° de la visée", definition,
                            VOL[rang[0]].nom(), ecart);
                    if (ecart > 5.0) {
                        faute[0] = "« " + VOL[rang[0]].nom() + " » : nez à " + ecart + "° de la visée";
                    }
                }
                ticks[0] = 0;
                if (++rang[0] < VOL.length) {
                    visee.set(180f + VOL[rang[0]].cap(), -VOL[rang[0]].montee());
                }
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(avion[0].hasPhysicalBounds() && avion[0].seatingKnown(),
                        "l'avion est simulé"))
                .thenIdle(20)
                .thenExecute(() -> {
                    helper.assertTrue(avion[0].sit(joueur, 0), "au siège pilote");
                    assis[0] = true;
                })
                .thenWaitUntil(() -> helper.assertTrue(faute[0] != null || rang[0] >= VOL.length, "en vol"))
                .thenExecute(() -> {
                    LOGGER.info("[visée] {} : bilan, faute {}, pire écart {}°", definition, faute[0], pire[0]);
                    joueur.stopRiding();
                    avion[0].discard();
                    chunks.forEach(c -> level.setChunkForced((int) (c >> 32), (int) (long) c, false));
                    helper.assertTrue(faute[0] == null, faute[0]);
                })
                .thenSucceed();
    }

    /** Ce que la souris ajoute aux touches du conducteur, à un tick de la conduite. */
    @FunctionalInterface
    private interface Souris {
        VehicleInput ajouter(VehicleInput touches, AxionEntity voiture, int tick);
    }

    /** T-1303 : souris libre, une voiture prend le cap visé en avançant, et le garde. */
    @GameTest(template = "plancher", batch = "visee_voiture", timeoutTicks = 1200)
    public static void t1303_laVoiturePrendLeCapVise(GameTestHelper helper) {
        AimDirection visee = new AimDirection();
        visee.set(180f + 120f, 0f);
        AimRegulator regulateur = new AimRegulator();
        conduire(helper, 60_000.5, "viseur", (touches, voiture, tick) -> {
            Quaternionf q = voiture.bodyRotation();
            Vec3 vitesse = voiture.currentVelocity(false);
            SeatMouse souris = voiture.declaredSeat(0).mouse();
            AimRegulator.Command commande = regulateur.step(souris.aim(), new float[] {q.x, q.y, q.z, q.w},
                    visee.vector(), new double[] {vitesse.x, vitesse.y, vitesse.z});
            return touches.withMouse(controle -> souris.drives(SeatMouse.Mode.AIM, controle), commande::value);
        }, caps -> helper.assertTrue(Math.abs(caps[199] - 120.0) < 5.0 && Math.abs(caps[180] - 120.0) < 5.0,
                "le cap visé, 120°, est pris et tenu : " + caps[180] + "°, " + caps[199] + "°"));
    }

    /**
     * T-1306 : la souris dans son cercle est le volant. Curseur au centre, la voiture va droit ; poussé contre le bord
     * droit, elle tourne à droite tant qu'il y reste ; recentré, elle va droit de nouveau.
     */
    @GameTest(template = "plancher", batch = "cercle_voiture", timeoutTicks = 1200)
    public static void t1306_leCurseurDansSonCercleEstLeVolant(GameTestHelper helper) {
        StickCursor curseur = new StickCursor();
        conduire(helper, 64_000.5, "manche", (touches, voiture, tick) -> {
            if (tick == 60) {
                curseur.move(3.0, 0.0);
            } else if (tick == 120) {
                curseur.center();
            }
            SeatMouse souris = voiture.declaredSeat(0).mouse();
            return touches.withMouse(controle -> souris.drives(SeatMouse.Mode.STICK, controle),
                    controle -> curseur.stick(0.05).x());
        }, caps -> {
            helper.assertTrue(Math.abs(caps[59]) < 2.0, "droit, curseur au centre : " + caps[59] + "°");
            helper.assertTrue(caps[90] > caps[70] + 5.0 && caps[120] > caps[90] + 5.0,
                    "à droite, curseur au bord : " + caps[70] + "°, " + caps[90] + "°, " + caps[120] + "°");
            helper.assertTrue(Math.abs(caps[199] - caps[170]) < 2.0,
                    "droit, curseur recentré : " + caps[170] + "°, " + caps[199] + "°");
        });
    }

    /** Conduit une voiture 200 ticks, gaz tenus sous 7 m/s, puis juge ses caps de chaque tick, en degrés à droite de -Z. */
    private static void conduire(GameTestHelper helper, double x0, String nom, Souris souris, Consumer<double[]> juge) {
        ServerLevel level = helper.getLevel();
        double z0 = 40_000.5;
        for (int z = -3; z <= 1; z++) {
            for (int x = -1; x <= 3; x++) {
                ObservateursDeTest.declarer(level, new Vec3(x0 + 64.0 * x, SOL_PLAT + 2.0, z0 + 64.0 * z));
            }
        }
        Set<Long> chunks = new HashSet<>();
        AirGameTests.charger(level, chunks, new Vec3(x0, SOL_PLAT, z0), Vec3.ZERO);
        ServerPlayer joueur = SiegesGameTests.joueur(helper, "conducteur_" + nom);
        AxionEntity voiture = AssembliesDeTest.poser(level, "axion:test/vehicule_vise",
                new Vec3(x0, SOL_PLAT + 0.6, z0), new float[] {0f, 0f, 0f, 1f});
        double[] caps = new double[200];
        boolean[] assis = {false};
        int[] tick = {0};
        helper.onEachTick(() -> {
            if (!assis[0] || tick[0] >= caps.length) {
                return;
            }
            Vec3 vitesse = voiture.currentVelocity(false);
            AirGameTests.charger(level, chunks, voiture.position(), vitesse);
            VehicleInput entree = souris.ajouter(new VehicleInput(vitesse.length() < 7.0 ? 0.6f : 0f, 0f, 0f, 0f, 0f,
                    (byte) 1, 0), voiture, tick[0]);
            String refus = voiture.receiveInput(joueur, 0, entree);
            helper.assertTrue(refus == null, "l'entrée est reçue : " + refus);
            Quaternionf q = voiture.bodyRotation();
            double[] nez = ViewRig.transform(new double[3], new float[] {q.x, q.y, q.z, q.w},
                    new float[] {0f, 0f, -1f});
            double avant = tick[0] == 0 ? 0.0 : caps[tick[0] - 1];
            double cap = Math.toDegrees(Math.atan2(nez[0], -nez[2]));
            // Déroulé : un virage de plus d'un demi-tour ne repasse pas par -180°.
            caps[tick[0]] = avant + Math.IEEEremainder(cap - avant, 360.0);
            if (tick[0] % 10 == 0) {
                LOGGER.info(String.format(Locale.ROOT, "[visée] voiture %s %4d v=%.1f cap=%.1f volant=%+.2f", nom,
                        tick[0], vitesse.length(), caps[tick[0]], entree.steer()));
            }
            tick[0]++;
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(voiture.hasPhysicalBounds() && voiture.seatingKnown(),
                        "la voiture est simulée"))
                .thenIdle(20)
                .thenExecute(() -> {
                    helper.assertTrue(voiture.sit(joueur, 0), "au volant");
                    assis[0] = true;
                })
                .thenWaitUntil(() -> helper.assertTrue(tick[0] >= caps.length, "en route"))
                .thenExecute(() -> {
                    joueur.stopRiding();
                    voiture.discard();
                    chunks.forEach(c -> level.setChunkForced((int) (c >> 32), (int) (long) c, false));
                    juge.accept(caps);
                })
                .thenSucceed();
    }

    /** L'angle entre l'avant du véhicule et la visée, en degrés. */
    private static double ecart(Quaternionf q, AimDirection visee) {
        double[] nez = ViewRig.transform(new double[3], new float[] {q.x, q.y, q.z, q.w}, new float[] {0f, 0f, -1f});
        double[] but = visee.vector();
        return Math.toDegrees(Math.acos(Math.max(-1.0, Math.min(1.0,
                nez[0] * but[0] + nez[1] * but[1] + nez[2] * but[2]))));
    }
}
