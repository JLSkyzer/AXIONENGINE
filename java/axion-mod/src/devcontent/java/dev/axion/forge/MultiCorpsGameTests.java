package dev.axion.forge;

import dev.axion.forge.net.JoueurSimule;
import dev.axion.net.AssemblyState;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import org.joml.Vector3f;

/**
 * ADR-151 D2 : une assembly porte plusieurs corps, un par node racine que sa definition déclare.
 *
 * <p>L'asset {@code test/deux_corps} porte deux cubes, {@code a} à l'origine et {@code b} décalé de
 * deux blocs en x, chacun avec son collider. La definition {@code test/deux_corps} en fait deux
 * corps ; {@code test/deux_cubes}, sans {@code bodies}, un seul, aux colliders posés par leurs
 * nodes.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class MultiCorpsGameTests {

    /** Le dessus de la dalle du gabarit {@code plancher}, en coordonnées du test. */
    private static final double DESSUS_DALLE = 2.0;

    private MultiCorpsGameTests() {}

    /**
     * Le cube {@code a} repose sur un pilier ; {@code b}, à côté, au-dessus du vide, tombe seul
     * sur la dalle — les deux corps ne sont liés par rien. L'entité suit le corps racine et reste
     * sur le pilier ; son emprise couvre les deux corps.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void unCorpsSansAppuiTombeSeulEtLEntiteSuitLaRacine(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        helper.setBlock(BlockPos.containing(4.0, DESSUS_DALLE, 4.0), Blocks.STONE);
        AxionEntity assembly = AssembliesDeTest.poser(
                helper, "axion:test/deux_corps", new Vec3(4.5, DESSUS_DALLE + 1.0, 4.5), new float[] {0f, 0f, 0f, 1f});
        double surLaDalle = helper.absoluteVec(new Vec3(0, DESSUS_DALLE, 0)).y;
        double surLePilier = surLaDalle + 1.0;
        helper.succeedWhen(() -> {
            List<AxionEntity.BodyPose> autres = assembly.secondaryBodies();
            helper.assertTrue(autres.size() == 1, "un second corps attendu, " + autres.size() + " rapportés");
            helper.assertTrue(
                    Math.abs(assembly.getY() - surLePilier) < 0.05,
                    "la racine reste sur le pilier : y = " + assembly.getY() + ", " + surLePilier + " attendu");
            helper.assertTrue(
                    Math.abs(autres.get(0).y() - surLaDalle) < 0.05,
                    "le second corps repose sur la dalle : y = " + autres.get(0).y() + ", " + surLaDalle + " attendu");
            AABB emprise = assembly.getBoundingBox();
            helper.assertTrue(
                    Math.abs(emprise.getXsize() - 3.0) < 0.05 && Math.abs(emprise.getYsize() - 2.0) < 0.05,
                    "l'emprise couvre les deux corps : " + emprise.getXsize() + " × " + emprise.getYsize());
        });
    }

    /**
     * Le même asset, le corps racine déclaré au node {@code b} : l'entité suit {@code b}, qui tombe
     * sur la dalle, tandis que {@code a} reste sur le pilier — le corps racine se reconnaît à son
     * node, quel que soit son rang dans l'asset.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void lEntiteSuitLeCorpsRacineDeclareQuelQueSoitSonNode(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        helper.setBlock(BlockPos.containing(4.0, DESSUS_DALLE, 4.0), Blocks.STONE);
        AxionEntity assembly = AssembliesDeTest.poser(
                helper, "axion:test/deux_corps_inverse", new Vec3(4.5, DESSUS_DALLE + 1.0, 4.5),
                new float[] {0f, 0f, 0f, 1f});
        double surLaDalle = helper.absoluteVec(new Vec3(0, DESSUS_DALLE, 0)).y;
        double surLePilier = surLaDalle + 1.0;
        helper.succeedWhen(() -> {
            List<AxionEntity.BodyPose> autres = assembly.secondaryBodies();
            helper.assertTrue(autres.size() == 1, "un second corps attendu, " + autres.size() + " rapportés");
            helper.assertTrue(
                    Math.abs(assembly.getY() - surLaDalle) < 0.05,
                    "l'entité suit b, tombé sur la dalle : y = " + assembly.getY() + ", " + surLaDalle + " attendu");
            helper.assertTrue(
                    Math.abs(autres.get(0).y() - surLePilier) < 0.05,
                    "a reste sur le pilier : y = " + autres.get(0).y() + ", " + surLePilier + " attendu");
        });
    }

    /**
     * ADR-151 D8, R-630 : la charnière de {@code test/charniere_fragile} cède à un newton, sous le poids
     * de {@code b}, dès le premier pas. Le serveur retient le joint rompu ; son état réseau porte {@code b}
     * en pose relative au corps racine, et le bit rompu ; un client simulé les reçoit par les vrais
     * snapshots.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void uneCharniereRompueArriveAuClientAvecLeSecondCorps(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        helper.setBlock(BlockPos.containing(4.0, DESSUS_DALLE, 4.0), Blocks.STONE);
        AxionEntity assembly = AssembliesDeTest.poser(
                helper, "axion:test/charniere_fragile", new Vec3(4.5, DESSUS_DALLE + 1.0, 4.5),
                new float[] {0f, 0f, 0f, 1f});
        JoueurSimule joueur = JoueurSimule.rejoindre(
                helper.getLevel(), "charniere", helper.absoluteVec(new Vec3(4.0, DESSUS_DALLE, 6.0)));
        helper.onEachTick(joueur::tick);
        helper.succeedWhen(() -> {
            AssemblyState.JointBits serveur = assembly.jointBits();
            helper.assertTrue(serveur.count() == 1 && serveur.flags(0) == AssemblyState.JointBits.BROKEN,
                    "le joint rompu, retenu au serveur : " + serveur);
            AssemblyState etat = assembly.netState();
            helper.assertTrue(etat != null && etat.bodies().size() == 1, "l'état réseau porte le second corps");
            // Où b se pose après sa chute — à plat ou sur le flanc — tient à un équilibre instable que la place
            // du test dans le lot fait basculer (sa position absolue change les arrondis). L'oracle est donc la
            // pose que le serveur tient : la pose relative du réseau est celle de b dans le repère de la
            // racine, au quantum près, et b est tombé sous elle.
            AxionEntity.BodyPose b = assembly.secondaryBodies().get(0);
            Vector3f attendu = assembly.bodyRotation().conjugate().transform(new Vector3f(
                    (float) (b.x() - assembly.getX()), (float) (b.y() - assembly.getY()), (float) (b.z() - assembly.getZ())));
            double[] ecart = etat.bodies().get(0).offsetBlocks();
            double quantum = 1.0 / 1024;
            helper.assertTrue(Math.abs(ecart[0] - attendu.x) <= quantum && Math.abs(ecart[1] - attendu.y) <= quantum
                            && Math.abs(ecart[2] - attendu.z) <= quantum,
                    "pose relative " + Arrays.toString(ecart) + " pour " + attendu + " dans le repère de la racine");
            helper.assertTrue(attendu.y < -0.4 && Math.abs(attendu.x) > 1.5,
                    "b, détaché, tombé sur la dalle à côté de la racine : " + attendu);
            helper.assertTrue(etat.joints().equals(serveur), "l'état réseau porte le bit rompu : " + etat.joints());
            List<JoueurSimule.Recu> recus =
                    joueur.recus().stream().filter(recu -> recu.handle() == assembly.getId()).toList();
            helper.assertTrue(!recus.isEmpty(), "le client simulé n'a rien reçu");
            AssemblyState dernier = recus.get(recus.size() - 1).state();
            helper.assertTrue(
                    dernier.joints().equals(serveur) && dernier.bodies().equals(etat.bodies()),
                    "le client tient le bit rompu et la pose relative du serveur : " + dernier.joints() + ", "
                            + dernier.bodies());
            joueur.quitter();
        });
    }

    /**
     * ADR-151 D8 : un corps racine statique n'a pas d'état dans {@code SIM_OUT}. L'entité garde sa pose, et
     * le second corps part relatif à elle : pendu à la charnière d'axe z de {@code test/charniere_fixe},
     * limitée à un demi-radian, {@code b} pivote autour du gond, à un bloc de la racine, jusqu'à la butée.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void sousUneRacineStatiqueLeSecondCorpsPartRelatifALEntite(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity assembly = AssembliesDeTest.poser(
                helper, "axion:test/charniere_fixe", new Vec3(4.5, DESSUS_DALLE + 3.0, 4.5),
                new float[] {0f, 0f, 0f, 1f});
        double depart = assembly.getY();
        helper.succeedWhen(() -> {
            AssemblyState etat = assembly.netState();
            helper.assertTrue(etat != null && etat.bodies().size() == 1, "l'état réseau porte le second corps");
            helper.assertTrue(assembly.getY() == depart, "la racine statique ne bouge pas : y = " + assembly.getY());
            float[] q = etat.bodies().get(0).quaternion();
            double angle = 2 * Math.atan2(Math.abs(q[2]), Math.abs(q[3]));
            helper.assertTrue(
                    Math.abs(q[0]) < 0.02 && Math.abs(q[1]) < 0.02 && Math.abs(angle - 0.5) < 0.05,
                    "b à la butée, un demi-radian autour de z : " + Arrays.toString(q));
            double[] ecart = etat.bodies().get(0).offsetBlocks();
            helper.assertTrue(
                    Math.abs(ecart[0] - (1 + Math.cos(0.5))) < 0.05 && Math.abs(ecart[1] + Math.sin(0.5)) < 0.05
                            && Math.abs(ecart[2]) < 0.05,
                    "b tourné autour du gond, en (1 + cos ½, −sin ½, 0) : " + Arrays.toString(ecart));
            // La racine statique est rapportée : l'emprise de l'entité est l'union de ses corps, b compris,
            // qui pend sous elle.
            AABB emprise = assembly.getBoundingBox();
            helper.assertTrue(emprise.minY < assembly.getY() - 0.4,
                    "l'emprise descend avec b : minY " + emprise.minY + ", racine " + assembly.getY());
        });
    }

    /**
     * Sans {@code bodies}, un seul corps : ses deux colliders sont posés par leurs nodes, l'un à
     * l'origine, l'autre à deux blocs — l'emprise fait trois blocs de large, et non un, comme
     * lorsque le natif ignorait la pose des nodes.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 100)
    public static void unSeulCorpsPoseSesCollidersParLeursNodes(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity assembly = AssembliesDeTest.poser(
                helper, "axion:test/deux_cubes", new Vec3(4.5, DESSUS_DALLE + 6.0, 4.5), new float[] {0f, 0f, 0f, 1f});
        double depart = assembly.getY();
        helper.succeedWhen(() -> {
            helper.assertTrue(
                    assembly.hasPhysicalBounds() && assembly.getY() < depart - 0.01, "aucun état encore appliqué");
            AABB emprise = assembly.getBoundingBox();
            helper.assertTrue(
                    Math.abs(emprise.getXsize() - 3.0) < 0.05,
                    "les deux colliders, posés par leurs nodes : largeur " + emprise.getXsize() + ", 3 attendue");
            helper.assertTrue(assembly.secondaryBodies().isEmpty(), "un seul corps");
        });
    }

    /**
     * T-337 en jeu (ADR-204 D5) : le cube {@code a} sur un pilier, {@code b} sur la dalle ; posés, chacun touche le
     * monde, et les sources du corps se lisent par {@code Assembly.source} — la lecture des pistes.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void adr204_lesSourcesDuCorpsSeLisentSurLesCorpsPoses(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        helper.setBlock(BlockPos.containing(4.0, DESSUS_DALLE, 4.0), Blocks.STONE);
        AxionEntity assembly = AssembliesDeTest.poser(
                helper, "axion:test/deux_corps", new Vec3(4.5, DESSUS_DALLE + 1.0, 4.5), new float[] {0f, 0f, 0f, 1f});
        double surLaDalle = helper.absoluteVec(new Vec3(0, DESSUS_DALLE, 0)).y;
        helper.succeedWhen(() -> {
            helper.assertTrue(assembly.secondaryBodies().size() == 1, "le second corps est rapporté");
            java.util.function.ToDoubleFunction<String> sources = assembly.sources();
            helper.assertTrue(sources.applyAsDouble("body.a.on_ground") == 1.0
                            && sources.applyAsDouble("body.b.on_ground") == 1.0,
                    "chacun touche le monde : a " + sources.applyAsDouble("body.a.on_ground") + ", b "
                            + sources.applyAsDouble("body.b.on_ground"));
            helper.assertTrue(sources.applyAsDouble("body.on_ground") == 1.0, "l'assembly touche le sol");
            helper.assertTrue(sources.applyAsDouble("body.in_fluid") == 0.0, "aucun corps dans l'eau");
            helper.assertTrue(Math.abs(sources.applyAsDouble("body.b.altitude") - surLaDalle) < 0.05,
                    "b repose sur la dalle : altitude " + sources.applyAsDouble("body.b.altitude") + ", " + surLaDalle
                            + " attendue");
            helper.assertTrue(Math.abs(sources.applyAsDouble("body.altitude") - assembly.getY()) < 1e-6,
                    "l'altitude du corps racine est la hauteur de l'entité");
            helper.assertTrue(Math.abs(sources.applyAsDouble("body.pitch")) < 0.02
                            && Math.abs(sources.applyAsDouble("body.roll")) < 0.02,
                    "à plat : tangage " + sources.applyAsDouble("body.pitch") + ", roulis "
                            + sources.applyAsDouble("body.roll"));
        });
    }

    /**
     * T-337 en jeu (ADR-204 D5, D6) : sous la racine statique, {@code b} tombe à la butée de la charnière, un demi-radian
     * dans le sens indirect autour de z : {@code joint.gond.position} vaut −½. Une piste de la definition la lit, donc
     * le serveur l'envoie ; lue chez un passager à partir de ce qu'il reçoit, la piste bouge. Le bras pend en l'air :
     * {@code body.on_ground} vaut 0, le nœud {@code b} qu'il montre est caché.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void adr204_uneCharniereLueBougeChezLeServeurEtChezUnPassager(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity assembly = AssembliesDeTest.poser(
                helper, "axion:test/charniere_lue", new Vec3(4.5, DESSUS_DALLE + 3.0, 4.5),
                new float[] {0f, 0f, 0f, 1f});
        helper.succeedWhen(() -> {
            java.util.function.ToDoubleFunction<String> sources = assembly.sources();
            double angle = sources.applyAsDouble("joint.gond.position");
            helper.assertTrue(Math.abs(angle + 0.5) < 0.05, "b à la butée, −½ rad : " + angle);
            helper.assertTrue(Math.abs(sources.applyAsDouble("joint.gond.velocity")) < 0.05, "immobile à la butée");
            helper.assertTrue(sources.applyAsDouble("joint.gond.force") > 0.0, "le gond porte b");
            helper.assertTrue(sources.applyAsDouble("body.on_ground") == 0.0, "rien ne touche le sol");
            AssemblyState etat = assembly.netState();
            java.util.Map<String, Float> recues = etat.readings().named(assembly.readingNames());
            helper.assertTrue(assembly.readingNames().equals(List.of("joint.gond.position", "body.on_ground")),
                    "les lectures que les pistes demandent : " + assembly.readingNames());
            helper.assertTrue(recues.containsKey("joint.gond.position")
                            && Math.abs(recues.get("joint.gond.position") - angle) < 1e-3,
                    "l'état envoyé porte l'angle : " + recues);
            // Un passager : la piste lit l'angle reçu ; sans lui, elle reste au repos.
            dev.axion.render.ProceduralTracks pistes = dev.axion.render.ProceduralTracks.of(
                    assembly.readDefinition().root(), assembly.assetNodeNames(), note -> { });
            dev.axion.render.ProceduralTracks.Frame vide = new dev.axion.render.ProceduralTracks.Frame(List.of(),
                    new double[0], dev.axion.net.Interpolation.VehiclePose.NONE,
                    AssemblyState.VariableValues.NONE, new boolean[0], 0.0, 0f, 15f, 0f);
            float[] sans = pistes.evaluate(vide).looks();
            float[] avec = pistes.evaluate(vide.withMotion(() -> dev.axion.render.Motion.NONE, recues)).looks();
            helper.assertTrue(sans[1] == 1f && Math.abs(avec[1] - 0.5f) < 0.05f,
                    "l'émission du nœud a suit −angle : " + sans[1] + " puis " + avec[1]);
            helper.assertTrue(avec[dev.axion.render.ProceduralTracks.LOOK_FLOATS] == 0f, "b est caché en l'air");
        });
    }

    /** L'angle et la vitesse de la charnière du bras de {@code test/bras_tenu}, au serveur. */
    private static double[] gond(AxionEntity bras) {
        java.util.function.ToDoubleFunction<String> sources = bras.sources();
        return new double[] {sources.applyAsDouble("joint.gond.position"), sources.applyAsDouble("joint.gond.velocity")};
    }

    /**
     * T-338 en jeu, la preuve de la tranche 4 d'ADR-204 (D7) : le contrôleur {@code axion:test/maintien} tient le bras à
     * l'horizontale par un couple posé sur le corps nommé {@code bras} ; une impulsion vers le bas le pousse, il revient.
     * Sans le couple du contrôleur, le bras tombe (mutation de la tranche) ; le serveur retient les forces du tick et le
     * mod qui les a posées, ce que l'overlay {@code forces} dessine.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void adr204_unBrasTenuParUnControleurRevientApresUnePoussee(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        // Le socle sur un pilier de deux blocs : le bras surplombe la dalle et peut descendre.
        helper.setBlock(BlockPos.containing(3.0, DESSUS_DALLE, 4.0), Blocks.STONE);
        helper.setBlock(BlockPos.containing(3.0, DESSUS_DALLE + 1.0, 4.0), Blocks.STONE);
        AxionEntity bras = AssembliesDeTest.poser(helper, "axion:test/bras_tenu",
                new Vec3(3.5, DESSUS_DALLE + 2.5, 4.5), new float[] {0f, 0f, 0f, 1f});
        double[] plusBas = {0.0};
        helper.startSequence()
                .thenWaitUntil(() -> {
                    double[] g = gond(bras);
                    helper.assertTrue(bras.secondaryBodies().size() == 1, "le bras est simulé");
                    helper.assertTrue(Math.abs(g[0]) < 0.03 && Math.abs(g[1]) < 0.05,
                            "le bras se tient à l'horizontale : angle " + g[0] + ", vitesse " + g[1]);
                })
                .thenExecute(() -> {
                    List<dev.axion.entity.ControllerRunner.Force> forces = bras.controllerForces();
                    helper.assertTrue(forces.size() == 1 && forces.get(0).body() == 1 && forces.get(0).local()
                                    && "axion".equals(forces.get(0).owner()),
                            "le serveur retient le couple du tick, sur le bras, et son mod : " + forces.size());
                    float couple = forces.get(0).torque()[2];
                    // Il porte le poids du bras, dont il ne connaît que l'ordre de grandeur (20 kg à un bloc).
                    helper.assertTrue(couple > 0.25 * dev.axion.forge.ControleursDeTest.POIDS_DU_BRAS
                                    && couple < 2.0 * dev.axion.forge.ControleursDeTest.POIDS_DU_BRAS,
                            "le couple porte le poids du bras : " + couple);
                    ForgeAxionApi.view(bras).applyImpulse("bras", new Vec3(0.0, -40.0, 0.0), null);
                })
                .thenWaitUntil(() -> {
                    double angle = gond(bras)[0];
                    plusBas[0] = Math.min(plusBas[0], angle);
                    helper.assertTrue(plusBas[0] < -0.05, "la poussée l'écarte vers le bas : " + plusBas[0]);
                })
                .thenWaitUntil(() -> {
                    double[] g = gond(bras);
                    helper.assertTrue(Math.abs(g[0]) < 0.02 && Math.abs(g[1]) < 0.05,
                            "il revient à l'horizontale : angle " + g[0] + ", vitesse " + g[1] + " ; au plus bas "
                                    + plusBas[0]);
                })
                .thenSucceed();
    }

    /** La raideur du régulateur de {@code axion:test/maintien}, en N·m/rad. */
    private static final double RAIDEUR_DU_MAINTIEN = 3000.0;

    /**
     * T-338 en jeu, « poussé par un joueur » (ADR-204 D7, ADR-178 D6, précision du 2026-12-13) : un joueur debout sur le bras de
     * {@code test/bras_tenu}, porté par ce corps secondaire, l'abaisse — au plus bas, le couple du ressort {@code k·Δθ} atteint au
     * moins les huit dixièmes du poids du proxy fois le levier de l'arête où sa boîte s'appuie ; descendu, le régulateur ramène
     * le bras à l'horizontale. Avant la précision, il ne l'abaissait que de 7·10⁻⁴ rad.
     *
     * <p>Et il se pose sous lui (seconde précision du même jour) : sur vingt ticks, l'angle tient à un centième de radian, et le
     * ressort y porte le poids à 10 % près. Le proxy allait à la vitesse des pieds du joueur, et non du coin où sa boîte
     * s'appuie : le bras oscillait entre l'horizontale et deux fois l'abaissement attendu, sans jamais se poser.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 600)
    public static void adr204_unJoueurDeboutSurLeBrasLAbaisseEtLeRegulateurLeRameneQuandIlDescend(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        // Le socle sur un pilier de deux blocs : le bras surplombe la dalle et peut descendre.
        helper.setBlock(BlockPos.containing(3.0, DESSUS_DALLE, 4.0), Blocks.STONE);
        helper.setBlock(BlockPos.containing(3.0, DESSUS_DALLE + 1.0, 4.0), Blocks.STONE);
        AxionEntity bras = AssembliesDeTest.poser(helper, "axion:test/bras_tenu",
                new Vec3(3.5, DESSUS_DALLE + 2.5, 4.5), new float[] {0f, 0f, 0f, 1f});
        JoueurSimule[] joueur = new JoueurSimule[1];
        double[] repos = new double[1];
        // Le plus bas vu, et le couple que le poids du joueur demande au ressort.
        double[] plusBas = {0.0, 0.0};
        int[] porte = {0};
        // Les derniers angles à vide : la référence du ressort ne se prend qu'une fois le bras posé. Prise à la première
        // image où il passait près de l'horizontale, elle valait +0,0088 rad à 0,016 rad/s, 26 N·m de trop (2026-12-13).
        double[] aVide = new double[20];
        int[] lus = {0};
        // Les vingt derniers angles, le joueur porté : le bras doit s'y poser.
        double[] fenetre = new double[20];
        int[] vus = {0};
        helper.onEachTick(() -> {
            if (joueur[0] != null && joueur[0].connecte()) {
                joueur[0].tick();
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> {
                    double[] g = gond(bras);
                    helper.assertTrue(bras.secondaryBodies().size() == 1, "le bras est simulé");
                    aVide[lus[0]++ % aVide.length] = g[0];
                    helper.assertTrue(lus[0] >= aVide.length && amplitude(aVide) < 0.001 && Math.abs(g[0]) < 0.03
                                    && Math.abs(g[1]) < 0.005,
                            "le bras se pose à l'horizontale : angle " + g[0] + ", vitesse " + g[1]);
                })
                .thenExecute(() -> {
                    repos[0] = gond(bras)[0];
                    AxionEntity.BodyPose b = bras.secondaryBodies().get(0);
                    // Au-dessus du cube b, à 0,85 bloc de la charnière : sa boîte entière sur b, qui commence à 0,5.
                    joueur[0] = JoueurSimule.rejoindre(helper.getLevel(), "sur_le_bras",
                            new Vec3(b.x() - 0.15, b.y() + 1.5, b.z()));
                    joueur[0].joueur().setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
                    joueur[0].joueur().move(net.minecraft.world.entity.MoverType.SELF, new Vec3(0.0, -3.0, 0.0));
                })
                .thenWaitUntil(() -> {
                    CarrySupports.Support support = CarrySupports.of(joueur[0].joueur());
                    helper.assertTrue(support != null && support.assembly() == bras && support.body() == 1,
                            "le joueur est porté par le corps bras : "
                                    + (support == null ? "aucun support" : support.body()));
                    double angle = gond(bras)[0];
                    if (angle < plusBas[0]) {
                        plusBas[0] = angle;
                        plusBas[1] = poidsSurLeRessort(bras, joueur[0]);
                    }
                    helper.assertTrue(++porte[0] >= 60, "porté depuis " + porte[0] + " ticks");
                    double ressort = RAIDEUR_DU_MAINTIEN * (repos[0] - plusBas[0]);
                    helper.assertTrue(plusBas[1] > 0.0 && ressort >= 0.8 * plusBas[1],
                            "son poids abaisse le bras : au plus bas, k·Δθ = " + ressort + " N·m pour m·g·r = "
                                    + plusBas[1] + " N·m (angle " + plusBas[0] + ")");
                })
                .thenWaitUntil(() -> {
                    CarrySupports.Support support = CarrySupports.of(joueur[0].joueur());
                    helper.assertTrue(support != null && support.assembly() == bras && support.body() == 1,
                            "le joueur reste porté par le bras");
                    double[] g = gond(bras);
                    fenetre[vus[0]++ % fenetre.length] = g[0];
                    helper.assertTrue(vus[0] >= fenetre.length && amplitude(fenetre) < 0.01 && Math.abs(g[1]) < 0.05,
                            "le bras se pose sous lui : sur " + fenetre.length + " ticks, amplitude "
                                    + amplitude(fenetre) + " rad, vitesse " + g[1]);
                    double ressort = RAIDEUR_DU_MAINTIEN * (repos[0] - g[0]);
                    double poids = poidsSurLeRessort(bras, joueur[0]);
                    helper.assertTrue(Math.abs(ressort - poids) <= 0.1 * poids,
                            "posé, le ressort porte son poids : k·Δθ = " + ressort + " N·m pour m·g·r = " + poids
                                    + " N·m (angle " + g[0] + ")");
                })
                .thenExecute(() -> {
                    // Il descend du bras, sur la dalle, à l'écart.
                    Vec3 dalle = helper.absoluteVec(new Vec3(1.5, DESSUS_DALLE, 1.5));
                    joueur[0].joueur().teleportTo(dalle.x, dalle.y, dalle.z);
                })
                .thenWaitUntil(() -> {
                    double[] g = gond(bras);
                    helper.assertTrue(CarrySupports.of(joueur[0].joueur()) == null, "il n'est plus porté");
                    helper.assertTrue(Math.abs(g[0] - repos[0]) < 0.02 && Math.abs(g[1]) < 0.05,
                            "le régulateur le ramène : angle " + g[0] + ", vitesse " + g[1] + " ; au repos " + repos[0]);
                })
                .thenExecute(() -> joueur[0].quitter())
                .thenSucceed();
    }

    /** {@return l'écart du plus grand au plus petit de ces angles, en radians} */
    private static double amplitude(double[] angles) {
        double min = Double.MAX_VALUE;
        double max = -Double.MAX_VALUE;
        for (double angle : angles) {
            min = Math.min(min, angle);
            max = Math.max(max, angle);
        }
        return max - min;
    }

    /**
     * {@return le couple que le poids du joueur demande au ressort, en N·m : la masse de son proxy, fois g, fois le levier de
     * l'arête où sa boîte s'appuie} Le bras penché, la boîte — la forme du proxy d'une entité portée, celle sur laquelle elle se
     * tient — s'appuie sur son arête amont, à une demi-largeur de ses pieds vers la charnière, à un bloc du centre du socle le
     * long de son x (le banc natif tient ce levier à 10 % près).
     */
    private static double poidsSurLeRessort(AxionEntity bras, JoueurSimule joueur) {
        org.joml.Vector3f axe = bras.bodyRotation().transform(new org.joml.Vector3f(1f, 0f, 0f));
        double levier = joueur.joueur().getX() - joueur.joueur().getBbWidth() / 2.0 - (bras.getX() + axe.x);
        return AxionEntities.playerProxyMass() * 9.81 * levier;
    }

    /**
     * T-339 (ADR-204 D7) : l'API pousse et tourne un corps nommé, et mène celui d'une assembly figée ; un nom inconnu lève
     * en citant les noms admis. Le cube {@code a} sur un pilier, {@code b} sur la dalle.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 300)
    public static void adr204_lApiPousseTourneEtMeneUnCorpsNomme(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        helper.setBlock(BlockPos.containing(4.0, DESSUS_DALLE, 4.0), Blocks.STONE);
        AxionEntity assembly = AssembliesDeTest.poser(
                helper, "axion:test/deux_corps", new Vec3(4.5, DESSUS_DALLE + 1.0, 4.5), new float[] {0f, 0f, 0f, 1f});
        dev.axion.api.assembly.Assembly api = ForgeAxionApi.view(assembly);
        double[] avant = new double[2];
        boolean[] vu = new boolean[2];
        helper.startSequence()
                .thenWaitUntil(() -> {
                    helper.assertTrue(assembly.secondaryBodies().size() == 1, "le second corps est rapporté");
                    AxionEntity.BodyPose b = assembly.secondaryBodies().get(0);
                    helper.assertTrue(Math.abs(b.linear()[1]) < 0.01 && b.y() < assembly.getY() - 0.5,
                            "b repose sur la dalle : " + b.y());
                })
                .thenExecute(() -> {
                    helper.assertTrue(api.bodies().equals(List.of("a", "b")), "les corps de bodies : " + api.bodies());
                    try {
                        api.applyForce("c", new Vec3(0, 1, 0), null);
                        helper.fail("un corps inconnu lève");
                    } catch (IllegalArgumentException refus) {
                        helper.assertTrue(refus.getMessage().contains("a, b"), "il cite les noms : " + refus.getMessage());
                    }
                    try {
                        api.setKinematicTransform("b", new dev.axion.api.assembly.Transform(assembly.position(),
                                new org.joml.Quaternionf(), new Vec3(1, 1, 1)));
                        helper.fail("une assembly vivante ne se mène pas");
                    } catch (IllegalStateException vivante) {
                        // Q4 : seule une assembly figée.
                    }
                    avant[0] = assembly.getY();
                    avant[1] = assembly.secondaryBodies().get(0).y();
                    api.applyImpulse("b", new Vec3(0.0, 5000.0, 0.0), null);
                    api.applyTorque("b", new Vec3(0.0, 50000.0, 0.0));
                })
                .thenWaitUntil(() -> {
                    AxionEntity.BodyPose b = assembly.secondaryBodies().get(0);
                    vu[0] |= b.y() > avant[1] + 0.2;
                    vu[1] |= Math.abs(b.angular()[1]) > 0.1;
                    helper.assertTrue(Math.abs(assembly.getY() - avant[0]) < 0.02, "a reste sur son pilier");
                    helper.assertTrue(vu[0] && vu[1], "l'impulsion soulève b (" + vu[0] + ") et le couple le fait"
                            + " tourner (" + vu[1] + ") : y " + b.y() + ", ω " + b.angular()[1]);
                })
                .thenWaitUntil(() -> {
                    AxionEntity.BodyPose b = assembly.secondaryBodies().get(0);
                    helper.assertTrue(Math.abs(b.linear()[1]) < 0.01 && Math.abs(b.angular()[1]) < 0.01,
                            "b est retombé et s'est arrêté");
                })
                .thenExecute(() -> {
                    api.setFrozen(true);
                    Vec3 cible = new Vec3(assembly.getX() + 2.0, assembly.getY() + 3.0, assembly.getZ());
                    avant[0] = assembly.getY();
                    api.setKinematicTransform("b", new dev.axion.api.assembly.Transform(cible,
                            new org.joml.Quaternionf().rotateY(0.5f), new Vec3(1, 1, 1)));
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    AxionEntity.BodyPose b = assembly.secondaryBodies().get(0);
                    helper.assertTrue(Math.abs(b.y() - (avant[0] + 3.0)) < 0.05,
                            "b mené arrive à sa pose : " + b.y() + ", " + (avant[0] + 3.0) + " attendu");
                    helper.assertTrue(Math.abs(assembly.getY() - avant[0]) < 1e-3, "a reste où il est");
                    api.setFrozen(false);
                })
                .thenSucceed();
    }
}
