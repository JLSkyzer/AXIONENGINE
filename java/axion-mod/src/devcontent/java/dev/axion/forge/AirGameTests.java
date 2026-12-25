package dev.axion.forge;

import dev.axion.api.AxionApi;
import dev.axion.api.assembly.Assembly;
import dev.axion.api.physics.DimensionEnvironment.Vector;
import dev.axion.api.physics.EnvironmentZone;
import dev.axion.api.physics.EnvironmentZones;
import dev.axion.seat.VehicleInput;
import java.util.Collection;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.stream.IntStream;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestGenerator;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.TestFunction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * ADR-214 D4, tranche 3 : l'avion d'exemple, ses surfaces à incidence et ses gouvernes, en jeu. L'avion ne vole pas loin :
 * une zone d'environnement d'essai souffle sur lui, de face, le vent d'un vol à 35 m/s — la soufflerie. Le reste, la loi au
 * point de chaque surface, la gouverne qui suit sa commande à sa vitesse, se prouve au natif (`tests/air.rs`).
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class AirGameTests {

    /** Le dessus de la dalle des gabarits {@code plancher}, en coordonnées du test. */
    private static final double DESSUS_DALLE = 2.0;

    /** Le vent de face de la soufflerie, en m/s, vers +Z : l'air vient de l'avant de l'avion (−Z). */
    private static final double VENT = 35.0;

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION vol");

    /** Le départ du vol au clavier, loin de la grille des autres essais : le monde plat y est nu. */
    private static final double VOL_X = 40_000.5;

    private static final double VOL_Z = 40_000.5;

    /** Le dessus du sol du monde plat des essais : la première couche d'air. */
    private static final double SOL_PLAT = -60.0;

    private AirGameTests() {}

    /**
     * T-501 (ADR-214 D4) : dans le vent de face, l'aile de l'avion porte — son profil cambré porte à incidence nulle — et
     * ne décroche pas ; les sources {@code surface.<n>.*} se lisent au serveur. Le pilote tire sur le manche : la
     * profondeur se braque jusqu'à son maximum, du signe de son gain. Il le rend : elle revient.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void adr214_lAvionPorteDansLeVentEtSaProfondeurSuitLeManche(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity avion = AssembliesDeTest.poser(helper, "axion:example/plane",
                new Vec3(4.5, DESSUS_DALLE + 6.0, 4.5), new float[] {0f, 0f, 0f, 1f});
        Assembly api = AxionApi.get().assemblies().byEntity(avion).orElseThrow();
        ServerPlayer joueur = SiegesGameTests.joueur(helper, "avion");
        Vec3 centre = helper.absoluteVec(new Vec3(4.5, DESSUS_DALLE, 4.5));
        String zone = "axion:essai_soufflerie_" + (int) centre.x + "_" + (int) centre.z;
        EnvironmentZones zones = AxionApi.get().physics().environmentZones(helper.getLevel().dimension());
        zones.put(EnvironmentZone.box(zone, new Vector(centre.x - 16, centre.y - 4, centre.z - 16),
                new Vector(centre.x + 16, centre.y + 24, centre.z + 16)).fade(2)
                .wind(new Vector(0, 0, VENT), EnvironmentZone.Operation.ADD));
        dev.axion.seat.VehicleInput tire = new dev.axion.seat.VehicleInput(0f, 0f, 0f, 0f, 0f, (byte) 0, 0, 1f, 0f, 0f);
        dev.axion.seat.VehicleInput rend = new dev.axion.seat.VehicleInput(0f, 0f, 0f, 0f, 0f, (byte) 0, 0);
        dev.axion.seat.VehicleInput[] tenue = {null};
        helper.onEachTick(() -> {
            if (tenue[0] != null && joueur.getVehicle() == avion) {
                helper.assertTrue(avion.receiveInput(joueur, 0, tenue[0]) == null, "l'entrée est reçue");
            }
        });
        double[] portance = new double[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(avion.hasPhysicalBounds() && avion.seatingKnown(),
                        "l'avion est simulé"))
                .thenExecute(() -> {
                    InteractionResult resultat = SiegesGameTests.cliquer(avion, joueur, 0.5f, 0.5f, 0.5f);
                    helper.assertTrue(joueur.getVehicle() == avion, "au siège pilote : " + resultat);
                    tenue[0] = rend;
                })
                .thenWaitUntil(() -> {
                    portance[0] = api.source("surface.aile_g.lift") + api.source("surface.aile_d.lift");
                    helper.assertTrue(portance[0] > 400.0, "l'aile porte dans le vent de face : " + portance[0] + " N");
                    helper.assertTrue(api.source("surface.aile_g.stalled") == 0.0, "sans décrocher");
                    helper.assertTrue(Math.abs(api.source("surface.aile_g.alpha")) < 0.2,
                            "à faible incidence : " + api.source("surface.aile_g.alpha") + " rad");
                })
                .thenExecute(() -> tenue[0] = tire)
                .thenWaitUntil(() -> helper.assertTrue(
                        api.source("surface.profondeur.deflection") < -Math.toRadians(9.9),
                        "tirer braque la profondeur vers le haut, à son maximum : "
                                + api.source("surface.profondeur.deflection") + " rad"))
                .thenExecute(() -> tenue[0] = rend)
                .thenWaitUntil(() -> helper.assertTrue(Math.abs(api.source("surface.profondeur.deflection")) < 1.0e-4,
                        "rendu, le manche la ramène : " + api.source("surface.profondeur.deflection")))
                .thenExecute(() -> {
                    tenue[0] = null;
                    joueur.stopRiding();
                    zones.remove(zone);
                })
                .thenSucceed();
    }

    /**
     * ADR-214, précision : l'avion d'exemple vole au clavier. Le pilote n'a que les touches d'un joueur — W, S, et le
     * tangage, le roulis et le lacet du pavé numérique, à ±1 ou relâchés, décidés tous les quatre ticks — : il roule,
     * tire, monte, tient un palier, vire, coupe les gaz, descend, arrondit et se pose. Le vol se juge : au moins dix
     * blocs gagnés, jamais plus de trente degrés de roulis, pas de décrochage prolongé, un posé à plat sans capoter,
     * puis l'arrêt ou une glissade lente. La trajectoire est journalisée tous les cinq ticks : c'est là qu'on calibre.
     */
    @GameTest(template = "test/plancher", batch = "adr214_vol", timeoutTicks = 3000)
    public static void adr214_lAvionDecolleVireEtSePoseAuClavier(GameTestHelper helper) {
        voler(helper, VOL_Z);
    }

    /** Les départs de T-1210, en blocs à reculons du départ d'{@code adr214_vol} : deux autres places dans une section. */
    private static final int[] DEPARTS = {4, 8};

    /**
     * T-1210 : le même vol, jugé de même, d'un départ décalé de quelques blocs. Les limites de section tombent ailleurs,
     * le vol en est changé, et le posé ne doit pas en dépendre : un pilote qui bat autour de son assiette se pose
     * bien ou mal selon l'instant de son battement où le sol arrive.
     */
    @GameTestGenerator
    public static Collection<TestFunction> t1210_lAvionSePoseDOuQuIlParte() {
        return IntStream.of(DEPARTS).mapToObj(blocs -> new TestFunction("t1210_vol_" + blocs,
                "t1210_lAvionSePoseDOuQuIlParte_" + blocs, "axion:test/plancher", 3000, 0L, true,
                helper -> voler(helper, VOL_Z + blocs))).toList();
    }

    private static void voler(GameTestHelper helper, double departZ) {
        ServerLevel level = helper.getLevel();
        // R-612 : sans observateur, le corps dort ; le couloir de vol en est semé, le nez vers −Z.
        for (int z = 1; z >= -20; z--) {
            for (int x = -2; x <= 6; x++) {
                ObservateursDeTest.declarer(level, new Vec3(VOL_X + 128.0 * x, SOL_PLAT + 16.0, departZ + 128.0 * z));
            }
        }
        Set<Long> chunks = new HashSet<>();
        charger(level, chunks, new Vec3(VOL_X, SOL_PLAT, departZ), Vec3.ZERO);
        ServerPlayer joueur = SiegesGameTests.joueur(helper, "pilote_de_l_air");
        AxionEntity[] avion = new AxionEntity[1];
        Assembly[] api = new Assembly[1];
        Pilote pilote = new Pilote();
        Releve releve = new Releve(departZ);
        boolean[] assis = {false};
        helper.onEachTick(() -> {
            if (avion[0] == null || !assis[0] || pilote.phase == Pilote.Phase.FINI) {
                return;
            }
            AxionEntity entite = avion[0];
            charger(level, chunks, entite.position(), entite.currentVelocity(false));
            Etat etat = Etat.de(entite.position().y - SOL_PLAT, entite.currentVelocity(false), entite.bodyRotation());
            VehicleInput entree = pilote.entree(etat);
            String refus = entite.receiveInput(joueur, 0, entree);
            releve.tick(api[0], pilote, etat, entree, entite.position(), refus);
        });
        helper.startSequence()
                .thenExecute(() -> {
                    avion[0] = AssembliesDeTest.poser(level, "axion:example/plane",
                            new Vec3(VOL_X, SOL_PLAT + 0.05, departZ), new float[] {0f, 0f, 0f, 1f});
                    api[0] = AxionApi.get().assemblies().byEntity(avion[0]).orElseThrow();
                })
                .thenWaitUntil(() -> helper.assertTrue(avion[0].hasPhysicalBounds() && avion[0].seatingKnown(),
                        "l'avion est simulé"))
                .thenIdle(20)
                .thenExecute(() -> {
                    helper.assertTrue(avion[0].sit(joueur, 0), "au siège pilote");
                    assis[0] = true;
                })
                .thenWaitUntil(() -> helper.assertTrue(pilote.phase == Pilote.Phase.FINI,
                        "en vol : " + pilote.phase + ", " + releve.resume()))
                .thenExecute(() -> {
                    LOGGER.info("[vol] bilan : {}", releve.resume());
                    joueur.stopRiding();
                    avion[0].discard();
                    chunks.forEach(c -> level.setChunkForced((int) (c >> 32), (int) (long) c, false));
                    releve.juger(helper);
                })
                .thenSucceed();
    }

    /** Le départ de la montgolfière, loin de la grille des autres essais et du couloir de l'avion. */
    private static final double BALLON_X = 44_000.5;

    private static final double BALLON_Z = 40_000.5;

    /**
     * ADR-214 D7 : la montgolfière d'exemple monte au brûleur et redescend sans lui. Le pilote tient l'accélérateur, que
     * l'enveloppe lit comme commande du brûleur ({@code vehicle.throttle}) : l'air chaud monte en température, passe ce
     * qu'il faut pour porter la masse, et la nacelle quitte le sol de plus de huit blocs. Il lâche : l'air refroidit vers
     * celui du dehors, et elle redescend. La trajectoire est journalisée toutes les secondes.
     */
    @GameTest(template = "test/plancher", batch = "adr214_ballon", timeoutTicks = 3000)
    public static void adr214_laMontgolfiereMonteAuBruleurEtRedescendSansLui(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        for (int y = 0; y <= 64; y += 16) {
            ObservateursDeTest.declarer(level, new Vec3(BALLON_X, SOL_PLAT + y, BALLON_Z));
        }
        Set<Long> chunks = new HashSet<>();
        charger(level, chunks, new Vec3(BALLON_X, SOL_PLAT, BALLON_Z), Vec3.ZERO);
        ServerPlayer joueur = SiegesGameTests.joueur(helper, "aeronaute");
        AxionEntity[] ballon = new AxionEntity[1];
        Assembly[] api = new Assembly[1];
        VehicleInput plein = new VehicleInput(1f, 0f, 0f, 0f, 0f, (byte) 0, 0);
        VehicleInput[] tenue = {null};
        double[] sommet = {Double.NEGATIVE_INFINITY};
        double[] chaud = {0.0};
        int[] tick = {0};
        helper.onEachTick(() -> {
            AxionEntity entite = ballon[0];
            if (entite == null || tenue[0] == null || joueur.getVehicle() != entite) {
                return;
            }
            helper.assertTrue(entite.receiveInput(joueur, 0, tenue[0]) == null, "l'entrée est reçue");
            double altitude = entite.position().y - SOL_PLAT;
            sommet[0] = Math.max(sommet[0], altitude);
            if (tick[0]++ % 20 == 0) {
                LOGGER.info(String.format(Locale.ROOT, "[ballon] t=%d gaz=%.0f altitude=%.2f vz=%.2f T=%.1f K"
                        + " poussee=%.0f N", tick[0] / 20, tenue[0].throttle(), altitude,
                        entite.currentVelocity(false).y, api[0].source("envelope.enveloppe.temperature"),
                        api[0].source("envelope.enveloppe.lift")));
            }
        });
        helper.startSequence()
                .thenExecute(() -> {
                    ballon[0] = AssembliesDeTest.poser(level, "axion:example/balloon",
                            new Vec3(BALLON_X, SOL_PLAT + 0.05, BALLON_Z), new float[] {0f, 0f, 0f, 1f});
                    api[0] = AxionApi.get().assemblies().byEntity(ballon[0]).orElseThrow();
                })
                .thenWaitUntil(() -> helper.assertTrue(ballon[0].hasPhysicalBounds() && ballon[0].seatingKnown(),
                        "la montgolfière est simulée"))
                .thenIdle(20)
                .thenExecute(() -> {
                    helper.assertTrue(ballon[0].sit(joueur, 0), "dans la nacelle");
                    tenue[0] = plein;
                })
                .thenWaitUntil(() -> {
                    chaud[0] = api[0].source("envelope.enveloppe.temperature");
                    helper.assertTrue(sommet[0] > 8.0, "brûleur à fond, elle monte : sommet " + sommet[0]
                            + " blocs, " + chaud[0] + " K");
                })
                .thenExecute(() -> {
                    helper.assertTrue(chaud[0] > 333.0 && chaud[0] <= 380.0,
                            "l'air chaud porte la masse sans passer sa température maximale : " + chaud[0] + " K");
                    tenue[0] = new VehicleInput(0f, 0f, 0f, 0f, 0f, (byte) 0, 0);
                })
                .thenWaitUntil(() -> {
                    double altitude = ballon[0].position().y - SOL_PLAT;
                    double temperature = api[0].source("envelope.enveloppe.temperature");
                    helper.assertTrue(ballon[0].currentVelocity(false).y < -0.3 && altitude < sommet[0] - 2.0
                            && temperature < chaud[0], "brûleur coupé, elle refroidit et redescend : " + altitude
                            + " blocs sous un sommet de " + sommet[0] + ", " + temperature + " K");
                })
                .thenExecute(() -> {
                    LOGGER.info("[ballon] sommet {} blocs, {} K au lâcher", sommet[0], chaud[0]);
                    tenue[0] = null;
                    joueur.stopRiding();
                    ballon[0].discard();
                    chunks.forEach(c -> level.setChunkForced((int) (c >> 32), (int) (long) c, false));
                })
                .thenSucceed();
    }

    /** Le départ de l'hélicoptère, loin de la grille des autres essais, du couloir de l'avion et du ballon. */
    private static final double HELICO_X = 48_000.5;

    private static final double HELICO_Z = 40_000.5;

    /**
     * ADR-214 D5 : l'hélicoptère d'exemple décolle au collectif et l'incline au cyclique. Le pilote tient l'accélérateur
     * (le collectif) : le rotor, plus de poussée que de poids, le décolle de plus de six blocs. Il tient ensuite le
     * tangage positif : la poussée penche vers l'arrière, et l'hélicoptère glisse vers l'arrière de sa cabine ; puis le
     * roulis positif : il glisse vers la droite. La vitesse et l'altitude sont journalisées chaque seconde.
     */
    @GameTest(template = "test/plancher", batch = "adr214_helico", timeoutTicks = 3000)
    public static void adr214_lHelicoptereDecolleAuCollectifEtSInclineAuCyclique(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        for (int y = 0; y <= 64; y += 16) {
            ObservateursDeTest.declarer(level, new Vec3(HELICO_X, SOL_PLAT + y, HELICO_Z));
        }
        Set<Long> chunks = new HashSet<>();
        charger(level, chunks, new Vec3(HELICO_X, SOL_PLAT, HELICO_Z), Vec3.ZERO);
        ServerPlayer joueur = SiegesGameTests.joueur(helper, "pilote_d_helico");
        AxionEntity[] helico = new AxionEntity[1];
        VehicleInput collectif = new VehicleInput(1f, 0f, 0f, 0f, 0f, (byte) 0, 0);
        VehicleInput cabre = new VehicleInput(1f, 0f, 0f, 0f, 0f, (byte) 0, 0, 1f, 0f, 0f);
        VehicleInput penche = new VehicleInput(1f, 0f, 0f, 0f, 0f, (byte) 0, 0, 0f, 1f, 0f);
        VehicleInput[] tenue = {null};
        double[] sommet = {Double.NEGATIVE_INFINITY};
        int[] tick = {0};
        helper.onEachTick(() -> {
            AxionEntity entite = helico[0];
            if (entite == null || tenue[0] == null || joueur.getVehicle() != entite) {
                return;
            }
            helper.assertTrue(entite.receiveInput(joueur, 0, tenue[0]) == null, "l'entrée est reçue");
            sommet[0] = Math.max(sommet[0], entite.position().y - SOL_PLAT);
            if (tick[0]++ % 20 == 0) {
                Vec3 v = entite.currentVelocity(false);
                LOGGER.info(String.format(Locale.ROOT, "[helico] t=%d altitude=%.2f v=(%.2f %.2f %.2f) cabine=%s",
                        tick[0] / 20, entite.position().y - SOL_PLAT, v.x, v.y, v.z,
                        localement(entite.bodyRotation(), v)));
            }
        });
        helper.startSequence()
                .thenExecute(() -> helico[0] = AssembliesDeTest.poser(level, "axion:example/helicopter",
                        new Vec3(HELICO_X, SOL_PLAT + 0.05, HELICO_Z), new float[] {0f, 0f, 0f, 1f}))
                .thenWaitUntil(() -> helper.assertTrue(helico[0].hasPhysicalBounds() && helico[0].seatingKnown(),
                        "l'hélicoptère est simulé"))
                .thenIdle(20)
                .thenExecute(() -> {
                    helper.assertTrue(helico[0].sit(joueur, 0), "dans la cabine");
                    tenue[0] = collectif;
                })
                .thenWaitUntil(() -> helper.assertTrue(sommet[0] > 6.0,
                        "plein collectif, il décolle : sommet " + sommet[0] + " blocs"))
                .thenExecute(() -> tenue[0] = cabre)
                .thenWaitUntil(() -> {
                    Vector3f v = localement(helico[0].bodyRotation(), helico[0].currentVelocity(false));
                    helper.assertTrue(v.z > 1.0, "le tangage positif penche la poussée vers l'arrière : vitesse locale "
                            + v);
                })
                .thenExecute(() -> tenue[0] = penche)
                .thenWaitUntil(() -> {
                    Vector3f v = localement(helico[0].bodyRotation(), helico[0].currentVelocity(false));
                    helper.assertTrue(v.x > 1.0, "le roulis positif penche la poussée vers la droite : vitesse locale "
                            + v);
                })
                .thenExecute(() -> {
                    LOGGER.info("[helico] sommet {} blocs", sommet[0]);
                    tenue[0] = null;
                    joueur.stopRiding();
                    helico[0].discard();
                    chunks.forEach(c -> level.setChunkForced((int) (c >> 32), (int) (long) c, false));
                })
                .thenSucceed();
    }

    /** La vitesse dans le repère de la cabine : x à droite, y en haut, z vers l'arrière. */
    private static Vector3f localement(Quaternionf rotation, Vec3 vitesse) {
        return new Quaternionf(rotation).invert().transform(new Vector3f((float) vitesse.x, (float) vitesse.y,
                (float) vitesse.z));
    }

    /** Force les chunks autour de l'avion et là où il sera dans les six secondes, pour qu'aucun mur invisible ne l'arrête. */
    private static void charger(ServerLevel level, Set<Long> chunks, Vec3 position, Vec3 vitesse) {
        for (int pas = 0; pas <= 6; pas++) {
            Vec3 point = position.add(vitesse.x * pas, 0.0, vitesse.z * pas);
            int cx = ((int) Math.floor(point.x)) >> 4;
            int cz = ((int) Math.floor(point.z)) >> 4;
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    long cle = ((long) (cx + dx) << 32) | ((cz + dz) & 0xffffffffL);
                    if (chunks.add(cle)) {
                        level.setChunkForced(cx + dx, cz + dz, true);
                        level.getChunk(cx + dx, cz + dz);
                    }
                }
            }
        }
    }

    /**
     * Ce qu'un pilote voit : altitude des patins au-dessus du sol (blocs), vitesse (m/s), sa part verticale, et les
     * angles en degrés — tangage nez en haut, roulis côté droit en bas, cap à droite de −Z. {@code avance} est la
     * vitesse le long du nez, négative à reculons : l'hélice inversée ne doit pas faire repartir l'avion.
     */
    record Etat(double altitude, double vitesse, double avance, double verticale, double tangage, double roulis,
            double cap) {

        static Etat de(double altitude, Vec3 v, Quaternionf rotation) {
            Vector3f nez = rotation.transform(new Vector3f(0f, 0f, -1f));
            Vector3f haut = rotation.transform(new Vector3f(0f, 1f, 0f));
            Vector3f droite = rotation.transform(new Vector3f(1f, 0f, 0f));
            return new Etat(altitude, v.length(), v.x * nez.x + v.y * nez.y + v.z * nez.z, v.y,
                    Math.toDegrees(Math.asin(Math.max(-1f, Math.min(1f, nez.y)))),
                    Math.toDegrees(Math.atan2(-droite.y, haut.y)),
                    Math.toDegrees(Math.atan2(nez.x, -nez.z)));
        }
    }

    /**
     * Un pilote au clavier : il ne fait que ce qu'un joueur peut faire, des touches tenues ou relâchées, décidées tous
     * les quatre ticks (un doigt ne va pas plus vite). Le film {@code FilmDeLAvion} presse les mêmes.
     */
    static final class Pilote {

        enum Phase { ROULAGE, MONTEE, PALIER, VIRAGE, RETOUR, DESCENTE, ARRONDI, SOL, FINI }

        /** La vitesse à laquelle le pilote tire sur le manche, en m/s. */
        static final double ROTATION = 28.0;

        /**
         * L'écart d'assiette, en degrés, qu'il laisse sans corriger. Une touche tenue quatre ticks, sa plus petite
         * pression, déplace l'assiette d'environ 4,4°, dont les deux tiers après l'avoir lâchée : corriger un écart plus
         * petit le dépasse à chaque fois, et l'avion bat de ±5° jusqu'au sol (ADR-214, T-1210).
         */
        static final double MARGE_ASSIETTE = 4.0;

        /** La hauteur qu'il vise, en blocs : il rend la main avant, selon sa vitesse de montée. */
        static final double PALIER_A = 28.0;

        Phase phase = Phase.ROULAGE;
        private int ticks;
        private int dansPhase;
        private Etat avant;
        private double vitesseTangage;
        private double vitesseRoulis;
        private VehicleInput tenue = VehicleInput.NONE;
        private double altitudeDuPalier;

        VehicleInput entree(Etat etat) {
            ticks++;
            dansPhase++;
            if (avant != null) {
                // En degrés par seconde, lissée sur quelques ticks : ce que l'œil perçoit du mouvement.
                vitesseTangage += 0.4 * ((etat.tangage() - avant.tangage()) * 20.0 - vitesseTangage);
                vitesseRoulis += 0.4 * ((etat.roulis() - avant.roulis()) * 20.0 - vitesseRoulis);
            }
            avant = etat;
            changerDePhase(etat);
            if (ticks % 4 == 0) {
                tenue = decider(etat);
            }
            return tenue;
        }

        private void passer(Phase suivante) {
            phase = suivante;
            dansPhase = 0;
        }

        private void changerDePhase(Etat e) {
            switch (phase) {
                case ROULAGE -> {
                    if (e.vitesse() >= ROTATION) {
                        passer(Phase.MONTEE);
                    }
                }
                case MONTEE -> {
                    if (e.altitude() + 1.5 * e.verticale() >= PALIER_A) {
                        altitudeDuPalier = e.altitude();
                        passer(Phase.PALIER);
                    }
                }
                case PALIER -> {
                    if (dansPhase >= 100) {
                        passer(Phase.VIRAGE);
                    }
                }
                case VIRAGE -> {
                    if (dansPhase >= 160) {
                        passer(Phase.RETOUR);
                    }
                }
                case RETOUR -> {
                    if (dansPhase >= 80) {
                        passer(Phase.DESCENTE);
                    }
                }
                case DESCENTE -> {
                    if (e.altitude() <= 8.0) {
                        passer(Phase.ARRONDI);
                    }
                }
                case ARRONDI -> {
                    if (e.altitude() <= 0.2 && e.verticale() > -0.3) {
                        passer(Phase.SOL);
                    }
                }
                case SOL -> {
                    if (e.avance() <= 3.0 || dansPhase >= 400) {
                        passer(Phase.FINI);
                    }
                }
                case FINI -> {
                }
            }
        }

        private VehicleInput decider(Etat e) {
            boolean gaz = false;
            boolean frein = false;
            double tangageVoulu = 0.0;
            double roulisVoulu = 0.0;
            boolean tientLeManche = true;
            switch (phase) {
                case ROULAGE -> {
                    gaz = true;
                    tientLeManche = false;
                }
                case MONTEE -> {
                    gaz = true;
                    tangageVoulu = 10.0;
                }
                case PALIER, VIRAGE, RETOUR -> {
                    // Gaz par à-coups autour de 36 m/s ; l'assiette corrige l'altitude.
                    gaz = e.vitesse() < 36.0;
                    tangageVoulu = borne(3.0 + 1.0 * (altitudeDuPalier - e.altitude()) - 1.0 * e.verticale(), -5.0, 9.0);
                    roulisVoulu = phase == Phase.VIRAGE ? 22.0 : 0.0;
                }
                case DESCENTE -> {
                    gaz = e.vitesse() < 28.0;
                    tangageVoulu = borne(2.0 + 2.0 * (-3.0 - e.verticale()), -6.0, 7.0);
                }
                case ARRONDI -> {
                    gaz = e.vitesse() < 24.0;
                    tangageVoulu = borne(4.0 + 3.0 * (-0.8 - e.verticale()), 0.0, 8.0);
                }
                case SOL -> {
                    frein = true;
                    tientLeManche = false;
                }
                case FINI -> tientLeManche = false;
            }
            int tangage = 0;
            int roulis = 0;
            int lacet = 0;
            if (tientLeManche) {
                tangage = touche(tangageVoulu - (e.tangage() + 0.35 * vitesseTangage), MARGE_ASSIETTE);
            }
            if (phase != Phase.SOL && phase != Phase.ROULAGE && phase != Phase.FINI) {
                roulis = touche(roulisVoulu - (e.roulis() + 0.3 * vitesseRoulis), 3.0);
            }
            if (phase == Phase.ROULAGE || phase == Phase.MONTEE) {
                lacet = touche(-e.cap(), 4.0);
            }
            return new VehicleInput(gaz ? 1f : 0f, frein ? 1f : 0f, 0f, 0f, 0f, (byte) 0, 0, tangage, roulis, lacet);
        }

        private static int touche(double ecart, double marge) {
            return ecart > marge ? 1 : ecart < -marge ? -1 : 0;
        }

        private static double borne(double valeur, double bas, double haut) {
            return Math.max(bas, Math.min(haut, valeur));
        }
    }

    /** Ce que le vol a fait, pour le juger et le journaliser. */
    private static final class Releve {

        private final double departZ;
        private int ticks;
        private double altitudeMax;
        private double roulisMax;
        private double vitesseMax;
        private int decrochage;
        private int decrochageMax;
        private boolean aVole;
        private boolean pose;
        private Etat auPose;
        private double verticaleAvant;
        private double zPose;
        private double zFin;
        private double tangageApresPose;
        private double roulisApresPose;
        private Etat dernier;
        private String refus;
        private double zDecollage = Double.NaN;

        Releve(double departZ) {
            this.departZ = departZ;
        }

        void tick(Assembly api, Pilote pilote, Etat e, VehicleInput entree, Vec3 position, String refuse) {
            ticks++;
            dernier = e;
            zFin = position.z;
            if (refuse != null) {
                refus = refuse;
            }
            altitudeMax = Math.max(altitudeMax, e.altitude());
            roulisMax = Math.max(roulisMax, Math.abs(e.roulis()));
            vitesseMax = Math.max(vitesseMax, e.vitesse());
            boolean stalle = e.altitude() > 0.5
                    && (api.source("surface.aile_g.stalled") > 0 || api.source("surface.aile_d.stalled") > 0);
            decrochage = stalle ? decrochage + 1 : 0;
            decrochageMax = Math.max(decrochageMax, decrochage);
            if (e.altitude() > 0.5 && Double.isNaN(zDecollage)) {
                zDecollage = position.z;
            }
            aVole |= e.altitude() > 5.0;
            if (aVole && !pose && e.altitude() < 0.3) {
                pose = true;
                auPose = new Etat(e.altitude(), e.vitesse(), e.avance(), verticaleAvant, e.tangage(), e.roulis(),
                        e.cap());
                zPose = position.z;
                LOGGER.info("[vol] posé au tick {} : {}", ticks, auPose);
            }
            if (pose) {
                tangageApresPose = Math.max(tangageApresPose, Math.abs(e.tangage()));
                roulisApresPose = Math.max(roulisApresPose, Math.abs(e.roulis()));
            }
            verticaleAvant = e.verticale();
            if (ticks % 5 == 0) {
                LOGGER.info(String.format(Locale.ROOT, "[vol] %4d %-8s v=%5.1f alt=%6.2f vz=%6.2f tang=%6.1f roul=%6.1f"
                                + " cap=%6.1f alpha=%6.1f portance=%6.0f decro=%d prof=%6.1f ail=%6.1f gaz=%.0f t=%+.0f"
                                + " r=%+.0f x=%.1f z=%.1f",
                        ticks, pilote.phase, e.vitesse(), e.altitude(), e.verticale(), e.tangage(), e.roulis(), e.cap(),
                        Math.toDegrees(api.source("surface.aile_g.alpha")),
                        api.source("surface.aile_g.lift") + api.source("surface.aile_d.lift"),
                        stalle ? 1 : 0, Math.toDegrees(api.source("surface.profondeur.deflection")),
                        Math.toDegrees(api.source("surface.aile_g.deflection")), entree.throttle(), entree.pitch(),
                        entree.roll(), position.x - VOL_X, position.z - departZ));
            }
        }

        String resume() {
            return String.format(Locale.ROOT, "%d ticks, altitude max %.1f, vitesse max %.1f, roulis max %.1f,"
                            + " décrochage le plus long %d ticks, roulage %.0f blocs, posé %s, après le posé tangage"
                            + " max %.1f roulis max %.1f, glissade %.0f blocs, à la fin %s, refus %s",
                    ticks, altitudeMax, vitesseMax, roulisMax, decrochageMax, departZ - zDecollage,
                    pose ? auPose : "non", tangageApresPose, roulisApresPose, pose ? zPose - zFin : 0.0, dernier,
                    refus);
        }

        void juger(GameTestHelper helper) {
            helper.assertTrue(refus == null, "entrée refusée : " + refus);
            helper.assertTrue(altitudeMax >= 10.0, "dix blocs gagnés : " + altitudeMax);
            helper.assertTrue(roulisMax <= 30.0, "jamais plus de 30° de roulis : " + roulisMax);
            helper.assertTrue(decrochageMax <= 20, "pas de décrochage prolongé : " + decrochageMax + " ticks");
            helper.assertTrue(pose, "l'avion s'est posé : " + resume());
            helper.assertTrue(auPose.verticale() > -3.0 && Math.abs(auPose.roulis()) < 10.0 && auPose.tangage() > -4.0
                    && auPose.tangage() < 14.0, "posé à plat : " + auPose);
            helper.assertTrue(tangageApresPose < 30.0 && roulisApresPose < 30.0,
                    "sans capoter : tangage " + tangageApresPose + ", roulis " + roulisApresPose);
            helper.assertTrue(dernier.vitesse() < 8.0, "arrêté ou en lente glissade : " + dernier.vitesse() + " m/s");
        }
    }
}
