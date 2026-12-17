package dev.axion.forge;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.api.assembly.Transform;
import dev.axion.api.vehicle.DriverInput;
import dev.axion.forge.net.JoueurSimule;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * ADR-207, tranche 2 : les grappes de simulation (R-610, R-462, CAP-82), en jeu, avec des joueurs simulés assis dans
 * leurs véhicules.
 *
 * <p>Java ne connaît ni les grappes ni les origines (ADR-207 D2) : ces essais lisent deux métriques du natif,
 * {@code axion.sim.worlds} (le nombre de grappes, toutes dimensions) et {@code axion.sim.cluster_reach} (la plus grande
 * distance d'un corps d'assembly à l'origine de sa grappe). Chacun a son lot, pour qu'aucun autre essai ne fasse naître
 * ou disparaître une grappe pendant qu'il compte ; il compte des écarts, pas des totaux, pour ne pas dépendre de ce qu'un
 * lot précédent a laissé.
 *
 * <p>Le monde des GameTests est plat (bedrock, deux de terre, herbe) : le sol est en y = -60 partout, aussi loin qu'on
 * aille. Les scènes se jouent à 30 000 blocs du centre, loin des gabarits.
 *
 * <p><b>Les noms des lots ne sont pas libres.</b> Le serveur de GameTests range les lots dans une table de hachage : leur
 * ordre est celui des noms, et en fin de passage le gouverneur de simulation descend jusqu'à SAFE, où les assemblies
 * naissent figées (ADR-192 D5). L'essai de l'horloge de redstone ({@code horloge_de_redstone}) doit s'y jouer avant : un lot
 * de plus entre la chute du gouverneur et lui, et il tombe en SAFE. {@code lointaines} et {@code fusion_choc} sont donc
 * choisis pour se jouer avant la chute, {@code teleportation} après l'horloge. Après avoir ajouté ou renommé un lot,
 * relire l'ordre du journal ({@code Running test batch}).
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class GrappesGameTests {

    private static final String VEHICULE = "axion:test/vehicule";
    private static final float[] DROIT = {0f, 0f, 0f, 1f};
    /** Le dessus du sol plat du serveur de GameTests. */
    private static final double SOL = -60.0;
    /** Loin des gabarits et des chunks d'apparition. */
    private static final Vec3 BASE = new Vec3(30_000.5, SOL + 0.6, 30_000.5);

    private GrappesGameTests() {}

    /** Un essai qui échoue en route ne laisse pas ses joueurs simulés aux lots suivants. */
    @net.minecraft.gametest.framework.AfterBatch(batch = "adr207_grappes_lointaines")
    public static void apresEloignees(ServerLevel monde) {
        JoueurSimule.quitterLesRestants();
    }

    @net.minecraft.gametest.framework.AfterBatch(batch = "adr207_grappes_fusion_choc")
    public static void apresChoc(ServerLevel monde) {
        JoueurSimule.quitterLesRestants();
    }

    @net.minecraft.gametest.framework.AfterBatch(batch = "adr207_grappes_teleportation")
    public static void apresTeleportation(ServerLevel monde) {
        JoueurSimule.quitterLesRestants();
    }

    /** {@return la valeur d'une métrique du natif, ou -1 sans elle} */
    static long metrique(String nom) {
        String json = RuntimeAccess.get().metricsJson();
        if (json == null) {
            return -1;
        }
        for (JsonElement entree : JsonParser.parseString(json).getAsJsonObject().getAsJsonArray("metrics")) {
            JsonObject objet = entree.getAsJsonObject();
            if (objet.has("name") && nom.equals(objet.get("name").getAsString())) {
                return objet.get("value").getAsLong();
            }
        }
        return -1;
    }

    private static long grappes() {
        return metrique("axion.sim.worlds");
    }

    private static long etendue() {
        return metrique("axion.sim.cluster_reach");
    }

    /** La distance de fusion des grappes (ADR-207 D1) : {@code 2 × sim.simulation_radius + 64}. */
    private static double fusion() {
        return 2.0 * RuntimeAccess.get().outcome().config().getFloat("sim.simulation_radius") + 64.0;
    }

    /** Force et génère les chunks autour de chaque point, à {@code rayon} chunks ; rend de quoi les rendre. */
    private static Runnable charger(ServerLevel level, int rayon, Vec3... points) {
        List<long[]> forces = new ArrayList<>();
        for (Vec3 point : points) {
            int cx = ((int) Math.floor(point.x)) >> 4;
            int cz = ((int) Math.floor(point.z)) >> 4;
            for (int dx = -rayon; dx <= rayon; dx++) {
                for (int dz = -rayon; dz <= rayon; dz++) {
                    level.setChunkForced(cx + dx, cz + dz, true);
                    level.getChunk(cx + dx, cz + dz);
                    forces.add(new long[] {cx + dx, cz + dz});
                }
            }
        }
        return () -> forces.forEach(c -> level.setChunkForced((int) c[0], (int) c[1], false));
    }

    /** Les chunks d'une bande de {@code de} à {@code a}, trois chunks de large. */
    private static Runnable chargerBande(ServerLevel level, Vec3 de, Vec3 a) {
        int pas = (int) Math.ceil(de.distanceTo(a) / 16.0);
        Vec3[] points = new Vec3[pas + 1];
        for (int i = 0; i <= pas; i++) {
            points[i] = de.lerp(a, (double) i / pas);
        }
        return charger(level, 1, points);
    }

    /**
     * Deux joueurs simulés à 100 000 blocs l'un de l'autre, chacun au volant de son véhicule : le second fait naître une
     * grappe de plus, ils roulent, et aucun corps ne s'écarte de plus de 1 024 blocs de l'origine de sa grappe.
     */
    @GameTest(template = "test/plancher_16", batch = "adr207_grappes_lointaines", timeoutTicks = 2400)
    public static void adr207_deuxJoueursEloignesFontDeuxGrappes(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Vec3 ici = BASE;
        Vec3 loin = BASE.add(100_000.0, 0.0, 0.0);
        Runnable rendre = charger(level, 2, ici, loin);
        AxionEntity[] vehicules = new AxionEntity[2];
        JoueurSimule[] joueurs = new JoueurSimule[2];
        long[] avant = {-1, -1};
        long[] pire = {0};
        Vec3[] depart = new Vec3[2];
        boolean[] rouler = {false};
        helper.onEachTick(() -> {
            for (JoueurSimule joueur : joueurs) {
                if (joueur != null && joueur.connecte()) {
                    joueur.tick();
                }
            }
            if (rouler[0]) {
                for (AxionEntity vehicule : vehicules) {
                    vehicule.drive(new DriverInput(0.6, 0, 0, 0, 0, 1));
                }
                pire[0] = Math.max(pire[0], etendue());
            }
        });
        helper.startSequence()
                .thenExecute(() -> {
                    vehicules[0] = AssembliesDeTest.poser(level, VEHICULE, ici, DROIT);
                    joueurs[0] = JoueurSimule.rejoindre(level, "grappe_ici", ici.add(2.0, 0.5, 0.0));
                })
                .thenWaitUntil(() -> helper.assertTrue(vehicules[0].hasPhysicalBounds(), "le premier est simulé"))
                .thenIdle(5)
                .thenExecute(() -> {
                    avant[0] = grappes();
                    vehicules[1] = AssembliesDeTest.poser(level, VEHICULE, loin, DROIT);
                    joueurs[1] = JoueurSimule.rejoindre(level, "grappe_loin", loin.add(2.0, 0.5, 0.0));
                })
                .thenWaitUntil(() -> helper.assertTrue(vehicules[1].hasPhysicalBounds(), "le second est simulé"))
                .thenIdle(5)
                .thenExecute(() -> {
                    avant[1] = grappes();
                    helper.assertTrue(avant[1] == avant[0] + 1,
                            "le véhicule à 100 000 blocs a sa grappe : " + avant[0] + " puis " + avant[1]);
                    for (int i = 0; i < 2; i++) {
                        // En passager : le mod conduit, ce qu'il ne peut pas faire à la place d'un joueur au volant.
                        helper.assertTrue(vehicules[i].reseat(joueurs[i].joueur(), "passager"), "assis à bord");
                        depart[i] = vehicules[i].position();
                    }
                    rouler[0] = true;
                })
                .thenIdle(200)
                .thenExecute(() -> {
                    rouler[0] = false;
                    try {
                        for (int i = 0; i < 2; i++) {
                            double parcours = vehicules[i].position().subtract(depart[i]).horizontalDistance();
                            helper.assertTrue(parcours > 10.0, "le véhicule " + i + " a roulé : " + parcours + " blocs");
                            helper.assertTrue(joueurs[i].joueur().getVehicle() == vehicules[i], "son joueur y est");
                        }
                        helper.assertTrue(grappes() == avant[1], "toujours deux grappes de plus : " + grappes());
                        helper.assertTrue(pire[0] < 1024, "chaque corps à moins de 1 024 blocs de son origine : "
                                + pire[0]);
                    } finally {
                        for (int i = 0; i < 2; i++) {
                            joueurs[i].quitter();
                            vehicules[i].discard();
                        }
                        rendre.run();
                    }
                })
                .thenSucceed();
    }

    /**
     * Un véhicule part de 450 blocs vers un autre, à l'arrêt, chacun avec son joueur : leurs grappes fusionnent avant
     * le choc, et le choc a lieu. Garées de part et d'autre de la distance de fusion, elles ne se séparent pas à chaque
     * tick.
     */
    @GameTest(template = "test/plancher_16", batch = "adr207_grappes_fusion_choc", timeoutTicks = 3600)
    public static void adr207_unVehiculeQuiRouleVersLAutreFusionneAvantLeChoc(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Vec3 garee = BASE.add(0.0, 0.0, 2_000.0);
        // Le véhicule d'essai avance vers -z ; 450 blocs, au-delà de la distance de fusion et de son hystérésis.
        Vec3 lance = garee.add(0.0, 0.0, 450.0);
        Runnable rendre = chargerBande(level, garee.add(0.0, 0.0, -32.0), lance.add(0.0, 0.0, 32.0));
        AxionEntity[] vehicules = new AxionEntity[2];
        JoueurSimule[] joueurs = new JoueurSimule[2];
        long[] compte = {-1, -1};
        double[] fusionA = {-1.0};
        boolean[] rouler = {false};
        boolean[] heurte = {false};
        Vec3[] place = new Vec3[1];
        // Où et depuis quand la lancée n'avance plus : ce que l'échec du choc doit dire.
        Vec3[] arret = new Vec3[1];
        long[] arretDepuis = {0};
        // Un choc manqué est une déviation : le premier tick où le cap de la lancée bouge, et ce qu'il y avait autour.
        String[] deviation = {"jamais"};
        helper.onEachTick(() -> {
            for (JoueurSimule joueur : joueurs) {
                if (joueur != null && joueur.connecte()) {
                    joueur.tick();
                }
            }
            if (rouler[0]) {
                // Les animaux nés avec le monde sont des murs pour un véhicule (ADR-123) : un seul touché de biais le
                // fait pivoter et le choc attendu n'a jamais lieu. La voie se libère devant la lancée.
                level.getEntitiesOfClass(net.minecraft.world.entity.Mob.class, vehicules[1].getBoundingBox().inflate(16.0))
                        .forEach(net.minecraft.world.entity.Entity::discard);
                vehicules[1].drive(new DriverInput(1.0, 0, 0, 0, 0, 1));
                if (fusionA[0] < 0 && grappes() == compte[0]) {
                    fusionA[0] = vehicules[1].position().distanceTo(vehicules[0].position());
                }
                if (vehicules[0].position().distanceTo(place[0]) > 0.3) {
                    heurte[0] = true;
                }
                if (arret[0] == null || vehicules[1].position().distanceTo(arret[0]) > 0.05) {
                    arret[0] = vehicules[1].position();
                    arretDepuis[0] = helper.getTick();
                }
                if ("jamais".equals(deviation[0]) && Math.abs(cap(vehicules[1])) > 0.5) {
                    deviation[0] = "au tick " + helper.getTick() + " en " + vehicules[1].position() + ", à côté de "
                            + level.getEntities(vehicules[1], vehicules[1].getBoundingBox().inflate(6.0)).stream()
                                    .map(e -> e.getName().getString() + " " + e.position()).toList();
                }
            }
        });
        var sequence = helper.startSequence()
                .thenExecute(() -> {
                    vehicules[0] = AssembliesDeTest.poser(level, VEHICULE, garee, DROIT);
                    joueurs[0] = JoueurSimule.rejoindre(level, "grappe_garee", garee.add(2.0, 0.5, 0.0));
                })
                .thenWaitUntil(() -> helper.assertTrue(vehicules[0].hasPhysicalBounds(), "la garée est simulée"))
                .thenIdle(5)
                .thenExecute(() -> {
                    compte[0] = grappes();
                    vehicules[1] = AssembliesDeTest.poser(level, VEHICULE, lance, DROIT);
                    joueurs[1] = JoueurSimule.rejoindre(level, "grappe_lancee", lance.add(2.0, 0.5, 0.0));
                })
                .thenWaitUntil(() -> helper.assertTrue(vehicules[1].hasPhysicalBounds(), "la lancée est simulée"))
                .thenIdle(5)
                .thenExecute(() -> {
                    compte[1] = grappes();
                    helper.assertTrue(compte[1] == compte[0] + 1, "à 450 blocs, deux grappes : " + compte[0] + " puis "
                            + compte[1]);
                    for (int i = 0; i < 2; i++) {
                        helper.assertTrue(vehicules[i].reseat(joueurs[i].joueur(), "passager"), "assis à bord");
                    }
                })
                .thenIdle(20)
                // Garée sous la distance de fusion : une fusion.
                .thenExecute(() -> deplacer(vehicules[1], vehicules[0].position().add(0.0, 0.0, fusion() - 8.0)))
                .thenIdle(3)
                .thenExecute(() -> helper.assertTrue(grappes() == compte[0], "sous la distance de fusion, une grappe : "
                        + grappes()));
        // Puis vingt ticks de part et d'autre, à huit blocs : plus rien ne bouge.
        for (int pas = 0; pas < 20; pas++) {
            double ecart = fusion() + (pas % 2 == 0 ? 8.0 : -8.0);
            sequence = sequence
                    .thenExecute(() -> deplacer(vehicules[1], vehicules[0].position().add(0.0, 0.0, ecart)))
                    .thenIdle(2)
                    .thenExecute(() -> helper.assertTrue(grappes() == compte[0], "à " + ecart
                            + " blocs, toujours une grappe : " + grappes()));
        }
        sequence.thenExecute(() -> deplacer(vehicules[1], lance))
                .thenIdle(3)
                .thenExecute(() -> {
                    helper.assertTrue(grappes() == compte[1], "à 450 blocs, de nouveau deux grappes : " + grappes());
                    place[0] = vehicules[0].position();
                    rouler[0] = true;
                })
                .thenWaitUntil(() -> helper.assertTrue(heurte[0], "le choc : la garée bouge, la lancée à "
                        + vehicules[1].position().distanceTo(vehicules[0].position()) + " blocs, en " + arret[0]
                        + " sans avancer depuis le tick " + arretDepuis[0] + " (tick " + helper.getTick()
                        + "), endormie " + vehicules[1].asleep() + ", cap " + cap(vehicules[1]) + "°, dévié "
                        + deviation[0] + ", palier " + metrique("axion.sim.degradation_level")
                        + ", grappes " + grappes()))
                .thenExecute(() -> {
                    rouler[0] = false;
                    try {
                        helper.assertTrue(fusionA[0] > 3.0 && fusionA[0] <= fusion() + 1.0,
                                "fusion avant le contact, sous la distance de fusion : à " + fusionA[0] + " blocs");
                    } finally {
                        for (int i = 0; i < 2; i++) {
                            joueurs[i].quitter();
                            vehicules[i].discard();
                        }
                        rendre.run();
                    }
                })
                .thenSucceed();
    }

    /** Le cap d'un véhicule en degrés, nul quand il regarde vers -z. */
    private static double cap(AxionEntity vehicule) {
        org.joml.Vector3f avant = new org.joml.Vector3f(0, 0, -1).rotate(vehicule.orientation());
        return Math.toDegrees(Math.atan2(avant.x, -avant.z));
    }

    /** Une téléportation par l'API, à l'arrêt, sans tourner. */
    private static void deplacer(AxionEntity vehicule, Vec3 arrivee) {
        ForgeAxionApi.view(vehicule).teleport(new Transform(arrivee, vehicule.orientation(), new Vec3(1, 1, 1)), true);
    }

    /**
     * Téléporté à 640 puis à 100 000 blocs avec son conducteur, un véhicule change de grappe sans en laisser derrière
     * lui : le conducteur reste assis, le véhicule arrive où on l'envoie, et ses corps restent près de l'origine de leur
     * grappe (leçon du 2026-11-27 : un saut qui sort des chunks chargés, avec un joueur à bord).
     */
    @GameTest(template = "test/plancher_16", batch = "adr207_grappes_teleportation", timeoutTicks = 1200)
    public static void adr207_uneTeleportationLointaineChangeDeGrappeAvecSonConducteur(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Vec3 depart = BASE.add(0.0, 0.0, -2_000.0);
        Vec3[] arrivees = {depart.add(640.0, 0.0, 0.0), depart.add(100_000.0, 0.0, 0.0)};
        Runnable rendre = charger(level, 2, depart, arrivees[0], arrivees[1]);
        AxionEntity[] vehicule = new AxionEntity[1];
        JoueurSimule[] conducteur = new JoueurSimule[1];
        long[] compte = {-1};
        helper.onEachTick(() -> {
            if (conducteur[0] != null && conducteur[0].connecte()) {
                conducteur[0].tick();
            }
        });
        helper.startSequence()
                .thenExecute(() -> {
                    vehicule[0] = AssembliesDeTest.poser(level, VEHICULE, depart, DROIT);
                    conducteur[0] = JoueurSimule.rejoindre(level, "grappe_tp", depart.add(2.0, 0.5, 0.0));
                })
                .thenWaitUntil(() -> helper.assertTrue(vehicule[0].hasPhysicalBounds(), "simulé"))
                .thenExecute(() -> helper.assertTrue(vehicule[0].reseat(conducteur[0].joueur(), "conducteur"),
                        "assis au volant"))
                .thenIdle(10)
                .thenExecute(() -> {
                    compte[0] = grappes();
                    deplacer(vehicule[0], arrivees[0]);
                })
                .thenIdle(40)
                .thenExecute(() -> arrive(helper, vehicule[0], conducteur[0], arrivees[0], compte[0]))
                .thenExecute(() -> deplacer(vehicule[0], arrivees[1]))
                .thenIdle(40)
                .thenExecute(() -> {
                    try {
                        arrive(helper, vehicule[0], conducteur[0], arrivees[1], compte[0]);
                    } finally {
                        conducteur[0].quitter();
                        vehicule[0].discard();
                        rendre.run();
                    }
                })
                .thenSucceed();
    }

    private static void arrive(GameTestHelper helper, AxionEntity vehicule, JoueurSimule conducteur, Vec3 arrivee,
            long grappes) {
        helper.assertTrue(!vehicule.isRemoved(), "suivi à l'arrivée : " + vehicule.getRemovalReason());
        double ecart = vehicule.position().subtract(arrivee).horizontalDistance();
        helper.assertTrue(ecart < 1.0, "arrivé où demandé : à " + ecart + " bloc");
        helper.assertTrue(conducteur.joueur().getVehicle() == vehicule, "le conducteur reste assis : "
                + conducteur.joueur().getVehicle());
        helper.assertTrue(grappes() == grappes, "une grappe pour une autre, aucune laissée : " + grappes + " puis "
                + grappes());
        helper.assertTrue(etendue() < 1024, "ses corps près de l'origine de leur grappe : " + etendue());
    }
}
