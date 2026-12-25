package dev.axion.forge;

import dev.axion.api.AxionApi;
import dev.axion.api.assembly.Assembly;
import dev.axion.api.content.DefinitionRef;
import dev.axion.forge.net.JoueurSimule;
import dev.axion.net.AssemblyState;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import org.joml.Quaternionf;

/**
 * ADR-151 D10 : les joints de bout en bout, sur le contenu que génère {@code tools/assets/joints_essai.py} —
 * ce qui traverse la frontière et le réseau ; leurs règles fines sont prouvées au banc de physique
 * ({@code ax-physics}).
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class JointsGameTests {

    /** Le dessus de la dalle du gabarit {@code plancher}, en coordonnées du test. */
    private static final double DESSUS_DALLE = 2.0;

    private static final float[] DROIT = {0f, 0f, 0f, 1f};

    private JointsGameTests() {}

    /** L'angle d'une rotation relative autour de y, en radians. */
    private static double autourDeY(float[] q) {
        return 2 * Math.atan2(q[1], q[3]);
    }

    /**
     * T-330 : lâché à l'horizontale, le pendule descend sous son pivot, et sa masse reste à un bloc et demi de
     * lui — les axes bloqués de la charnière tiennent, la frontière transcrit le joint.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void t330_lePenduleDescendEtGardeSonBras(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity pendule = AssembliesDeTest.poser(
                helper, "axion:test/joints/pendule", new Vec3(2.5, DESSUS_DALLE, 4.0), DROIT);
        helper.succeedWhen(() -> {
            List<AxionEntity.BodyPose> corps = pendule.secondaryBodies();
            helper.assertTrue(corps.size() == 1, "la masse est un corps");
            Vec3 pivot = pendule.position().add(0.0, 3.0, 0.0);
            Vec3 masse = new Vec3(corps.get(0).x(), corps.get(0).y(), corps.get(0).z());
            helper.assertTrue(masse.y < pivot.y - 1.2, "la masse descend sous le pivot : " + (masse.y - pivot.y));
            double bras = masse.distanceTo(pivot);
            helper.assertTrue(Math.abs(bras - 1.5) < 0.05, "le bras garde un bloc et demi : " + bras);
        });
    }

    /** T-331 : le servo de la porte l'ouvre à 1,2 rad, dans sa plage. */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void t331_LeServoOuvreLaPorte(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity porte = AssembliesDeTest.poser(
                helper, "axion:test/joints/porte", new Vec3(3.5, DESSUS_DALLE + 0.05, 4.0), DROIT);
        helper.succeedWhen(() -> {
            AssemblyState etat = porte.netState();
            helper.assertTrue(etat != null && etat.bodies().size() == 1, "le battant est un corps");
            double angle = autourDeY(etat.bodies().get(0).quaternion());
            helper.assertTrue(Math.abs(angle - 1.2) < 0.05, "ouverte à 1,2 rad : " + angle);
        });
    }

    /**
     * T-333 : pendue sous son ancre, la chaîne finit par s'endormir entière — ses six maillons, à leur pose de
     * repos.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 600)
    public static void t333_LaChaineSEndortEntiere(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity chaine = AssembliesDeTest.poser(
                helper, "axion:test/joints/chaine", new Vec3(4.0, DESSUS_DALLE, 4.0), DROIT);
        helper.succeedWhen(() -> {
            AssemblyState etat = chaine.netState();
            helper.assertTrue(etat != null && etat.bodies().size() == 6, "six maillons");
            helper.assertTrue(etat.sleeping(), "endormie");
            double bas = etat.bodies().stream().mapToDouble(corps -> corps.offsetBlocks()[1]).min().orElseThrow();
            helper.assertTrue(Math.abs(bas - (5.6 - 0.45 * 5)) < 0.1, "le dernier maillon pend à sa place : " + bas);
        });
    }

    /**
     * T-334 : la porte ouverte, un désalignement d'un demi-bloc la grippe tout à fait, puis un désalignement
     * nul la rend ; chaque état arrive au client par les snapshots.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 300)
    public static void t334_LeGrippageArriveAuClient(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity porte = AssembliesDeTest.poser(
                helper, "axion:test/joints/porte", new Vec3(3.5, DESSUS_DALLE + 0.05, 4.0), DROIT);
        JoueurSimule joueur = JoueurSimule.rejoindre(
                helper.getLevel(), "grippage", helper.absoluteVec(new Vec3(4.0, DESSUS_DALLE, 6.0)));
        int[] etape = {0};
        helper.onEachTick(() -> {
            joueur.tick();
            AssemblyState etat = porte.netState();
            if (etat == null || etat.bodies().isEmpty()) {
                return;
            }
            List<JoueurSimule.Recu> recus =
                    joueur.recus().stream().filter(recu -> recu.handle() == porte.getId()).toList();
            int auClient = recus.isEmpty() || recus.get(recus.size() - 1).state().joints().count() != 1
                    ? -1
                    : recus.get(recus.size() - 1).state().joints().flags(0);
            int auServeur = porte.jointBits().count() == 1 ? porte.jointBits().flags(0) : -1;
            if (etape[0] == 0 && Math.abs(autourDeY(etat.bodies().get(0).quaternion()) - 1.2) < 0.05) {
                GrippagesDeTest.gripper(helper, porte, 0, 0.5f);
                etape[0] = 1;
            } else if (etape[0] == 1 && auServeur == AssemblyState.JointBits.JAMMED
                    && auClient == AssemblyState.JointBits.JAMMED) {
                GrippagesDeTest.gripper(helper, porte, 0, 0.0f);
                etape[0] = 2;
            } else if (etape[0] == 2 && auServeur == 0 && auClient == 0) {
                etape[0] = 3;
            }
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(etape[0] == 3, "grippée puis rendue, au serveur et au client : étape " + etape[0]);
            joueur.quitter();
        });
    }

    /**
     * La grille de neuf plaques soudées tombe et touche la dalle d'un seul tenant : chaque plaque garde sa place
     * par rapport à la première.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 300)
    public static void laGrilleTombeDUnSeulTenant(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity grille = AssembliesDeTest.poser(
                helper, "axion:test/joints/grille", new Vec3(2.5, DESSUS_DALLE + 3.0, 2.5), DROIT);
        double depart = grille.getY();
        helper.succeedWhen(() -> {
            AssemblyState etat = grille.netState();
            helper.assertTrue(etat != null && etat.bodies().size() == 8, "huit plaques autour de la première");
            helper.assertTrue(grille.getY() < depart - 2.5, "tombée sur la dalle : " + (grille.getY() - depart));
            helper.assertTrue(etat.sleeping(), "posée");
            Set<String> places = new HashSet<>();
            for (AssemblyState.Body plaque : etat.bodies()) {
                double[] ecart = plaque.offsetBlocks();
                long i = Math.round(ecart[0] / 0.5);
                long j = Math.round(ecart[2] / 0.5);
                helper.assertTrue(
                        Math.abs(ecart[0] - 0.5 * i) < 0.02 && Math.abs(ecart[1]) < 0.02 && Math.abs(ecart[2] - 0.5 * j) < 0.02,
                        "une plaque hors de la grille : " + Arrays.toString(ecart));
                places.add(i + "," + j);
            }
            helper.assertTrue(places.size() == 8, "chaque plaque à sa place : " + places);
        });
    }

    /**
     * ADR-216 : deux variables commandent un servo et un moteur en vitesse. Le bras va à sa consigne en rampe, pas d'un
     * coup ; la roue tourne tant que sa vitesse n'est pas nulle, puis tient la position atteinte. Ce qui est vu ici
     * traverse la definition, la consigne calculée par le serveur, la frontière et le natif.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void adr216_desVariablesCommandentLeBrasEtLaRoue(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity engin = AssembliesDeTest.poser(
                helper, "axion:test/joints/commande", new Vec3(3.5, DESSUS_DALLE + 0.05, 4.0), DROIT);
        int[] etape = {0};
        int[] ticks = {0};
        double[] tenue = new double[1];
        helper.onEachTick(() -> {
            AssemblyState etat = engin.netState();
            if (etat == null || etat.bodies().size() != 2) {
                return;
            }
            ticks[0]++;
            double bras = engin.sources().applyAsDouble("joint.bras.position");
            double roue = engin.sources().applyAsDouble("joint.roue.position");
            if (etape[0] == 0 && ticks[0] > 20) {
                helper.assertTrue(Math.abs(bras) < 0.05, "le bras tient sa consigne de départ : " + bras);
                commander(engin, "angle", 1.0);
                commander(engin, "vitesse", 1.0);
                etape[0] = 1;
                ticks[0] = 0;
            } else if (etape[0] == 1 && ticks[0] == 6) {
                // 6 ticks à 1 rad/s au plus : une rampe n'a pas pu parcourir plus de 0,35 rad.
                helper.assertTrue(bras < 0.45, "la cible avance en rampe, sans saut : " + bras);
                etape[0] = 2;
            } else if (etape[0] == 2 && Math.abs(bras - 1.0) < 0.05 && ticks[0] > 40) {
                helper.assertTrue(Math.abs(roue) > 0.5, "la roue a tourné : " + roue);
                commander(engin, "vitesse", 0.0);
                etape[0] = 3;
                ticks[0] = 0;
            } else if (etape[0] == 3 && ticks[0] == 20) {
                tenue[0] = roue;
                etape[0] = 4;
                ticks[0] = 0;
            } else if (etape[0] == 4 && ticks[0] == 60) {
                helper.assertTrue(Math.abs(unTour(roue - tenue[0])) < 0.02,
                        "arrêtée, la roue tient sa position : " + tenue[0] + " puis " + roue);
                etape[0] = 5;
            }
        });
        helper.succeedWhen(() -> helper.assertTrue(etape[0] == 5,
                "commandés puis arrêtés : étape " + etape[0]));
    }

    /**
     * T-972 (R-637, ADR-216 D2) : un moteur commandé par l'API, puis par un contrôleur qui l'emporte, puis rendu. Le
     * bras suit chaque consigne ; la commande de l'API, tenue pendant que le contrôleur commande, revient quand il part,
     * et s'écrit dans le NBT de l'entité.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 600)
    public static void t972_lApiPuisUnControleurCommandentLeBras(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity engin = AssembliesDeTest.poser(
                helper, "axion:test/bras_commande", new Vec3(2.5, DESSUS_DALLE + 0.05, 4.0), DROIT);
        int[] etape = {0};
        int[] ticks = {0};
        helper.onEachTick(() -> {
            AssemblyState etat = engin.netState();
            if (etat == null || etat.bodies().size() != 1) {
                return;
            }
            ticks[0]++;
            dev.axion.api.assembly.Joints joints = ForgeAxionApi.view(engin).joints();
            dev.axion.api.assembly.JointView gond = joints.view("gond").orElseThrow();
            if (etape[0] == 0 && ticks[0] > 20) {
                helper.assertTrue(joints.names().equals(List.of("gond")), "un joint : " + joints.names());
                helper.assertTrue(Math.abs(gond.position()) < 0.06, "le bras tient sa consigne déclarée : " + gond);
                helper.assertTrue(joints.drive("gond", dev.axion.api.assembly.JointCommand.target(3.0))
                        == dev.axion.api.assembly.JointResult.OUT_OF_BOUNDS, "hors des limites : refusée");
                helper.assertTrue(joints.drive("gond", dev.axion.api.assembly.JointCommand.target(0.8))
                        == dev.axion.api.assembly.JointResult.APPLIED, "commande acceptée");
                etape[0] = 1;
                ticks[0] = 0;
            } else if (etape[0] == 1 && ticks[0] > 10 && Math.abs(gond.position() - 0.8) < 0.06) {
                verifierConsigne(helper, engin, gond, 0.8);
                helper.assertTrue(AssemblyTags.jointCommands(engin.saveWithoutId(new net.minecraft.nbt.CompoundTag()))
                        .containsKey("gond"), "la commande de l'API se sauvegarde par le nom du joint");
                engin.attachController("axion:test/commande_gond");
                etape[0] = 2;
                ticks[0] = 0;
            } else if (etape[0] == 2 && ticks[0] > 10 && Math.abs(gond.position() - 0.4) < 0.06) {
                verifierConsigne(helper, engin, gond, 0.4);
                engin.detachController("axion:test/commande_gond");
                etape[0] = 3;
                ticks[0] = 0;
            } else if (etape[0] == 3 && ticks[0] > 10 && Math.abs(gond.position() - 0.8) < 0.06) {
                helper.assertTrue(joints.release("gond") == dev.axion.api.assembly.JointResult.RELEASED, "rendu");
                helper.assertTrue(joints.release("gond") == dev.axion.api.assembly.JointResult.NOT_HELD,
                        "rien à rendre deux fois");
                etape[0] = 4;
                ticks[0] = 0;
            } else if (etape[0] == 4 && ticks[0] > 10 && Math.abs(gond.position()) < 0.06) {
                verifierConsigne(helper, engin, gond, 0.0);
                etape[0] = 5;
            }
        });
        helper.succeedWhen(() -> helper.assertTrue(etape[0] == 5,
                "API, contrôleur, API, puis la definition : étape " + etape[0]));
    }

    /** La consigne appliquée se lit dans la vue du joint et par la source {@code joint.gond.command}. */
    private static void verifierConsigne(GameTestHelper helper, AxionEntity engin,
            dev.axion.api.assembly.JointView gond, double cible) {
        double vue = gond.setpoint().orElseThrow().target().orElseThrow();
        double source = engin.sources().applyAsDouble("joint.gond.command");
        helper.assertTrue(Math.abs(vue - cible) < 1e-6 && Math.abs(source - cible) < 1e-6,
                "consigne appliquée " + cible + " : vue " + vue + ", source " + source);
    }

    private static void commander(AxionEntity engin, String variable, double valeur) {
        engin.variables().set(engin.variables().declared().indexOf(variable), valeur, "test");
    }

    /** {@return l'angle ramené dans ]-π, π] : le plus court chemin entre deux lectures, ou l'écart modulo un tour} */
    private static double unTour(double angle) {
        return angle - 2 * Math.PI * Math.floor((angle + Math.PI) / (2 * Math.PI));
    }

    /**
     * L'angle autour de z de la roue de rang {@code roue} de l'engrenage : {@code 0}, la roue menée ({@code roue_a}),
     * {@code 1}, la seconde. Le corps se cherche par son node : les états arrivent dans l'ordre de l'arène du natif, qui
     * réutilise les places libérées — le premier de la liste peut être la seconde roue (CI du 2026-12-04, -15,9 rad lus
     * sur « la première »).
     */
    private static double angleDeRoue(AxionEntity engrenage, AssemblyState etat, int roue) {
        String nom = roue == 0 ? "roue_a" : "roue_b";
        int node = AxionEntities.nodeNames(engrenage.definitionId()).orElseThrow().indexOf(nom);
        return autourDeZ(etat.bodies().stream().filter(corps -> corps.node() == node).findFirst()
                .orElseThrow(() -> new net.minecraft.gametest.framework.GameTestAssertException("pas de corps " + nom))
                .quaternion());
    }

    /** L'angle d'une rotation relative autour de z, en radians. */
    private static double autourDeZ(float[] q) {
        return 2 * Math.atan2(q[2], q[3]);
    }

    /**
     * ADR-188 : la première roue, menée par un moteur en vitesse, entraîne la seconde par le couplage {@code gear}
     * de rapport 2 — la seconde tourne deux fois plus, en sens inverse. Sans couplage, la seconde roue, libre sur
     * son arbre, resterait immobile : ce qui est vu ici traverse la compilation, la frontière et le natif.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void adr188_unCouplageEntraineLaSecondeRoue(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity engrenage = AssembliesDeTest.poser(
                helper, "axion:test/joints/engrenage", new Vec3(3.5, DESSUS_DALLE + 0.05, 4.0), DROIT);
        // Le chemin parcouru par chaque roue depuis la première lecture, cumulé de tick en tick, et le rapport jugé modulo un
        // tour : un tick de serveur qui dure longtemps rattrape plusieurs pas d'un coup, et la roue traverse sans qu'on la lise
        // une fenêtre d'angles étroite (vu à la CI du 2026-12-03, 2,94 rad lus).
        double[] dernier = new double[2];
        double[] parcouru = new double[2];
        boolean[] lu = new boolean[1];
        helper.succeedWhen(() -> {
            AssemblyState etat = engrenage.netState();
            helper.assertTrue(etat != null && etat.bodies().size() == 2, "deux roues");
            double[] angle = {angleDeRoue(engrenage, etat, 0), angleDeRoue(engrenage, etat, 1)};
            if (!lu[0]) {
                lu[0] = true;
                dernier[0] = angle[0];
                dernier[1] = angle[1];
            }
            for (int roue = 0; roue < 2; roue++) {
                parcouru[roue] += unTour(angle[roue] - dernier[roue]);
                dernier[roue] = angle[roue];
            }
            helper.assertTrue(parcouru[0] > 0.6, "la roue menée par le moteur a tourné : " + parcouru[0]);
            helper.assertTrue(parcouru[1] < -1.0, "la seconde a tourné, à l'envers : " + parcouru[1]);
            double ecart = unTour(angle[1] + 2 * angle[0]);
            helper.assertTrue(Math.abs(ecart) < 0.4, "la seconde tourne deux fois, à l'envers, à un tour près : a=" + angle[0]
                    + ", b=" + angle[1] + ", écart au rapport " + ecart);
        });
    }

    /**
     * ADR-188 D5 : le rapport d'un couplage se règle par instance, en route. Un modificateur pose 1 au lieu de 2 pendant
     * que la première roue tourne ; dès lors, la seconde ne tourne plus qu'autant que la première, toujours à l'envers.
     * Sans le réglage, elle aurait fait deux fois sa course.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 500)
    public static void adr188_unRapportRegleEnRouteEstSuivi(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity engrenage = AssembliesDeTest.poser(
                helper, "axion:test/joints/engrenage", new Vec3(3.5, DESSUS_DALLE + 0.05, 4.0), DROIT);
        // Le chemin parcouru par chaque roue depuis le réglage, cumulé de tick en tick : un angle lu modulo un tour
        // (le quaternion et son opposé) ferait sauter la différence d'un tour quand un tick de serveur dure longtemps.
        double[] dernier = new double[2];
        double[] parcouru = new double[2];
        // Les angles lus à chaque tick depuis le réglage, pour que l'échec dise ce que la roue a fait.
        StringBuilder trace = new StringBuilder();
        helper.startSequence()
                .thenWaitUntil(() -> {
                    AssemblyState etat = engrenage.netState();
                    helper.assertTrue(engrenage.parameters() != null && etat != null && etat.bodies().size() == 2,
                            "compilée");
                    helper.assertTrue(angleDeRoue(engrenage, etat, 0) > 0.4, "la roue menée tourne déjà");
                })
                .thenExecute(() -> {
                    AssemblyState etat = engrenage.netState();
                    dernier[0] = angleDeRoue(engrenage, etat, 0);
                    dernier[1] = angleDeRoue(engrenage, etat, 1);
                    engrenage.parameters().modify(new dev.axion.api.assembly.Modifier("essai:direct",
                            dev.axion.api.assembly.Parameters.couplingRatio("reducteur"),
                            dev.axion.api.assembly.Modifier.Operation.ADD, -1.0), dev.axion.entity.AssemblyParameters.API);
                })
                .thenWaitUntil(() -> {
                    AssemblyState etat = engrenage.netState();
                    for (int roue = 0; roue < 2; roue++) {
                        double angle = angleDeRoue(engrenage, etat, roue);
                        double pas = angle - dernier[roue];
                        // Le plus court chemin entre deux lectures, dans ]-π, π].
                        pas -= 2 * Math.PI * Math.floor((pas + Math.PI) / (2 * Math.PI));
                        parcouru[roue] += pas;
                        dernier[roue] = angle;
                    }
                    if (trace.length() < 400) {
                        trace.append(String.format(java.util.Locale.ROOT, " [%.2f %.2f]", dernier[0], dernier[1]));
                    }
                    double a = parcouru[0];
                    helper.assertTrue(a > 0.5, "la première roue a encore avancé de 0,5 rad : " + a
                            + " ; angles lus (première, seconde) :" + trace);
                    double b = parcouru[1];
                    helper.assertTrue(Math.abs(b + a) < 0.2 * a, "la seconde suit à 1 : 1, à l'envers : a=" + a + ", b=" + b);
                })
                .thenSucceed();
    }

    /**
     * Le chemin parcouru par chaque roue de l'engrenage depuis un départ, cumulé de tick en tick : un angle lu modulo un
     * tour ferait sauter la différence d'un tour quand un tick de serveur dure longtemps.
     */
    private static final class Parcours {
        private final double[] dernier = new double[2];
        private final double[] parcouru = new double[2];

        /** Repart de zéro, aux angles d'aujourd'hui. */
        void depart(AxionEntity engrenage) {
            AssemblyState etat = engrenage.netState();
            for (int roue = 0; roue < 2; roue++) {
                dernier[roue] = angleDeRoue(engrenage, etat, roue);
                parcouru[roue] = 0.0;
            }
        }

        /** {@return le chemin de chaque roue depuis le départ, la lecture de ce tick comprise} */
        double[] suivre(AxionEntity engrenage) {
            AssemblyState etat = engrenage.netState();
            for (int roue = 0; roue < 2; roue++) {
                double angle = angleDeRoue(engrenage, etat, roue);
                parcouru[roue] += unTour(angle - dernier[roue]);
                dernier[roue] = angle;
            }
            return parcouru.clone();
        }
    }

    /**
     * ADR-201 D2 : {@code /axion couplings} dit le rapport que le natif tient et ses écarts, tels que {@code SIM_OUT}
     * les rapporte. Le rapport de la fiche (2) se lit, puis celui qu'un modificateur règle (1).
     */
    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void adr201_lesCouplagesSeDisentEnJeu(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity engrenage = AssembliesDeTest.poser(
                helper, "axion:test/joints/engrenage", new Vec3(3.5, DESSUS_DALLE + 0.05, 4.0), DROIT);
        net.minecraft.server.MinecraftServer serveur = helper.getLevel().getServer();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(engrenage.couplingStates().size() == 1,
                        "le natif rapporte le couplage : " + engrenage.couplingStates()))
                .thenExecute(() -> {
                    List<String> dit = DefinitionsCommandGameTests.commande(serveur,
                            "axion couplings " + engrenage.getUUID());
                    helper.assertTrue(dit.size() == 2 && dit.get(0).endsWith("couplages de axion:test/joints/engrenage : 1")
                            && dit.get(1).startsWith("  reducteur : rapport tenu 2.000, écart de vitesse "),
                            "le rapport de la fiche : " + dit);
                    engrenage.parameters().modify(new dev.axion.api.assembly.Modifier("essai:diagnostic",
                            dev.axion.api.assembly.Parameters.couplingRatio("reducteur"),
                            dev.axion.api.assembly.Modifier.Operation.ADD, -1.0), dev.axion.entity.AssemblyParameters.API);
                })
                .thenWaitUntil(() -> helper.assertTrue(!engrenage.couplingStates().isEmpty()
                        && engrenage.couplingStates().get(0).ratio() == 1.0f, "le natif tient 1"))
                .thenExecute(() -> {
                    List<String> dit = DefinitionsCommandGameTests.commande(serveur,
                            "axion couplings " + engrenage.getUUID());
                    helper.assertTrue(dit.size() == 2 && dit.get(1).startsWith("  reducteur : rapport tenu 1.000"),
                            "le rapport réglé : " + dit);
                    engrenage.discard();
                })
                .thenSucceed();
    }

    /** L'engrenage d'essai, tel que le contenu de test l'enregistre. */
    private static final String CHEMIN_ENGRENAGE = "axion:axion/definitions/test/joints/engrenage.json";

    /**
     * La révision 2 de l'engrenage d'essai : ses deux joints déclarés dans l'autre ordre, la seconde roue renommée par une
     * migration, et le rapport de la fiche passé de 2 à 3. Le couplage nomme ses joints : il doit les retrouver.
     */
    private static final String ENGRENAGE_REVISE = """
            {
              "schema": 9,
              "asset": "axion:models/test/joints/engrenage.gltf",
              "kind": "static",
              "revision": 2,
              "migrations": [ { "from": 1, "rename": { "joints": { "arbre_b": "arbre_sortie" } } } ],
              "bodies": [ { "name": "carter", "root_node": "carter" } ],
              "joints": [
                { "name": "arbre_sortie", "type": "revolute", "a": "carter", "b_node": "roue_b",
                  "anchor": [0.0, 0.0, 0.0], "axis": [0, 0, 1] },
                { "name": "arbre_a", "type": "revolute", "a": "carter", "b_node": "roue_a",
                  "anchor": [0.0, 0.0, 0.0], "axis": [0, 0, 1],
                  "motor": { "speed": 0.4, "damping": 200, "max_force": 500 } }
              ],
              "couplings": [ { "name": "reducteur", "type": "gear", "joints": ["arbre_a", "arbre_sortie"], "ratio": 3.0 } ]
            }
            """;

    /**
     * ADR-188, grille D7 (sauvegarde) : le rapport réglé d'un couplage se sauve avec l'assembly et se relit. Un
     * modificateur pose 1 au lieu de 2 ; l'assembly est sauvée, retirée, puis relue de son NBT : elle garde le
     * modificateur, et sa seconde roue suit la première à 1 : 1, à l'envers — sans lui, elle ferait deux fois sa course.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 600)
    public static void adr188_unRapportRegleSeSauveEtSeRelit(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity engrenage = AssembliesDeTest.poser(
                helper, "axion:test/joints/engrenage", new Vec3(3.5, DESSUS_DALLE + 0.05, 4.0), DROIT);
        AxionEntity[] relue = {null};
        Parcours parcours = new Parcours();
        helper.startSequence()
                .thenWaitUntil(() -> {
                    AssemblyState etat = engrenage.netState();
                    helper.assertTrue(engrenage.parameters() != null && etat != null && etat.bodies().size() == 2,
                            "compilée");
                })
                .thenExecute(() -> {
                    engrenage.parameters().modify(new dev.axion.api.assembly.Modifier("essai:sauve",
                            dev.axion.api.assembly.Parameters.couplingRatio("reducteur"),
                            dev.axion.api.assembly.Modifier.Operation.ADD, -1.0), dev.axion.entity.AssemblyParameters.API);
                    net.minecraft.nbt.CompoundTag nbt = new net.minecraft.nbt.CompoundTag();
                    helper.assertTrue(engrenage.save(nbt), "l'entité se sauve");
                    helper.assertTrue(nbt.getList("axion:params", net.minecraft.nbt.Tag.TAG_COMPOUND).size() == 1,
                            "le modificateur est dans axion:params : " + nbt.get("axion:params"));
                    engrenage.discard();
                    relue[0] = (AxionEntity) net.minecraft.world.entity.EntityType.create(nbt, helper.getLevel())
                            .orElseThrow();
                    helper.getLevel().addFreshEntity(relue[0]);
                })
                .thenWaitUntil(() -> {
                    AssemblyState etat = relue[0].netState();
                    helper.assertTrue(relue[0].hasPhysicalBounds() && relue[0].parameters() != null && etat != null
                            && etat.bodies().size() == 2, "la relue est simulée");
                })
                .thenExecute(() -> {
                    helper.assertTrue(relue[0].parameters().modifiers().stream()
                            .anyMatch(m -> m.cause().equals("essai:sauve")
                                    && m.parameter().equals(dev.axion.api.assembly.Parameters.couplingRatio("reducteur"))),
                            "la relue garde le modificateur : " + relue[0].parameters().modifiers());
                    parcours.depart(relue[0]);
                })
                .thenWaitUntil(() -> {
                    double[] chemin = parcours.suivre(relue[0]);
                    helper.assertTrue(chemin[0] > 0.5, "la première roue a avancé de 0,5 rad : " + chemin[0]);
                    helper.assertTrue(Math.abs(chemin[1] + chemin[0]) < 0.2 * chemin[0],
                            "la seconde suit à 1 : 1, à l'envers : a=" + chemin[0] + ", b=" + chemin[1]);
                })
                .thenExecute(() -> relue[0].discard())
                .thenSucceed();
    }

    /**
     * ADR-188, grille D7 (évolution, CAP-38) : une assembly vivante qui change de révision garde ses couplages. La révision
     * 2 déclare les joints dans l'autre ordre, renomme le second par une migration et porte le rapport de la fiche à 3 ;
     * l'instance avait réglé -1. Reliée à chaud, elle tient le couplage par les noms de la nouvelle fiche, et son réglage
     * avec lui : la seconde roue suit à 2 : 1 — rapport 3 de la fiche, -1 de l'instance. Rangs gardés, elle irait à 1 : 1 ;
     * couplage perdu, elle ne tournerait pas.
     */
    // Un lot à lui : il recharge les definitions, ses voisins verraient la sienne sous leurs pieds.
    @GameTest(template = "test/plancher", batch = "rechargement_couplage", timeoutTicks = 600)
    public static void adr188_uneRevisionGardeSesCouplages(GameTestHelper helper) {
        dev.axion.lifecycle.AxionRuntime runtime = RuntimeAccess.get();
        helper.assertTrue(runtime != null && runtime.outcome() != null, "AXION n'est pas chargé");
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        dev.axion.asset.AssetSource courantes = dev.axion.content.RegisteredContent.source(
                dev.axion.api.content.ContentKind.DEFINITION);
        dev.axion.asset.AssetSource revisee = new dev.axion.asset.AssetSource() {
            @Override
            public List<String> list() {
                return courantes.list();
            }

            @Override
            public byte[] read(String path) throws java.io.IOException {
                return CHEMIN_ENGRENAGE.equals(path)
                        ? ENGRENAGE_REVISE.getBytes(java.nio.charset.StandardCharsets.UTF_8) : courantes.read(path);
            }
        };
        AxionEntity engrenage = AssembliesDeTest.poser(
                helper, "axion:test/joints/engrenage", new Vec3(3.5, DESSUS_DALLE + 0.05, 4.0), DROIT);
        dev.axion.definition.HeldDefinition[] avant = {null};
        Parcours parcours = new Parcours();
        helper.startSequence()
                .thenWaitUntil(() -> {
                    AssemblyState etat = engrenage.netState();
                    helper.assertTrue(engrenage.parameters() != null && engrenage.held() != null && etat != null
                            && etat.bodies().size() == 2, "compilée");
                })
                .thenExecute(() -> {
                    engrenage.parameters().modify(new dev.axion.api.assembly.Modifier("essai:revision",
                            dev.axion.api.assembly.Parameters.couplingRatio("reducteur"),
                            dev.axion.api.assembly.Modifier.Operation.ADD, -1.0), dev.axion.entity.AssemblyParameters.API);
                    avant[0] = engrenage.held();
                    runtime.onDefinitionReload(revisee);
                })
                .thenWaitUntil(() -> {
                    AssemblyState etat = engrenage.netState();
                    helper.assertTrue(engrenage.held() != avant[0] && engrenage.hasPhysicalBounds()
                            && engrenage.definitionRevision() == 2 && etat != null && etat.bodies().size() == 2,
                            "l'engrenage est relié à la révision 2");
                })
                .thenIdle(5)
                .thenExecute(() -> parcours.depart(engrenage))
                .thenWaitUntil(() -> {
                    double[] chemin = parcours.suivre(engrenage);
                    helper.assertTrue(chemin[0] > 0.5, "la première roue a avancé de 0,5 rad : " + chemin[0]);
                    helper.assertTrue(Math.abs(chemin[1] + 2 * chemin[0]) < 0.4 * chemin[0],
                            "la seconde suit à 2 : 1, à l'envers (3 de la fiche, -1 de l'instance) : a=" + chemin[0]
                                    + ", b=" + chemin[1]);
                })
                .thenExecute(() -> {
                    engrenage.discard();
                    // Les autres tests retrouvent les definitions enregistrées.
                    runtime.onDefinitionReload(courantes);
                })
                .thenSucceed();
    }

    /**
     * ADR-188 D6 : une definition à l'échelle 0,5 mesure la moitié de chaque côté, et le natif le sait. Quatre cubes en l'air
     * reçoivent la même impulsion : sans masse déclarée, la masse se calcule sur le collider, un huitième de celle du cube
     * entier, donc huit fois sa vitesse ; avec une masse déclarée, l'échelle n'y change rien, et les deux vont à la même
     * vitesse — celle de l'impulsion sur 20 kg.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 200)
    public static void adr188_uneDefinitionALEchelleDeMoitieMesureEtPeseEnConsequence(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionApi api = AxionApi.get();
        String[] noms = {"entier", "reduit", "entier_masse", "reduit_masse"};
        Assembly[] cubes = new Assembly[noms.length];
        for (int rang = 0; rang < noms.length; rang++) {
            cubes[rang] = api.assemblies().spawn(helper.getLevel(),
                    new DefinitionRef(new ResourceLocation("axion", "test/echelle/cube_" + noms[rang])),
                    helper.absoluteVec(new Vec3(3.0 + 3.0 * rang, DESSUS_DALLE + 5.0, 8.0)), new Quaternionf());
        }
        helper.startSequence()
                .thenWaitUntil(() -> {
                    for (Assembly cube : cubes) {
                        helper.assertTrue(((AxionEntity) cube.entity()).hasPhysicalBounds(), "les cubes sont simulés");
                    }
                })
                .thenExecute(() -> {
                    double[] attendu = {1.0, 0.5, 1.0, 0.5};
                    for (int rang = 0; rang < cubes.length; rang++) {
                        double cote = cubes[rang].entity().getBoundingBox().getXsize();
                        helper.assertTrue(Math.abs(cote - attendu[rang]) < 0.02,
                                "cube_" + noms[rang] + " : côté " + cote + ", attendu " + attendu[rang]);
                        cubes[rang].applyImpulse(new Vec3(0, 0, 300), null);
                    }
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    double entier = cubes[0].linearVelocity().z;
                    double reduit = cubes[1].linearVelocity().z;
                    helper.assertTrue(entier > 0.05, "le cube entier est parti : " + entier);
                    helper.assertTrue(Math.abs(reduit / entier - 8.0) < 0.8,
                            "un huitième de la masse calculée : " + reduit + " contre " + entier + ", rapport "
                                    + reduit / entier);
                    double declaree = cubes[2].linearVelocity().z;
                    double declareeReduite = cubes[3].linearVelocity().z;
                    helper.assertTrue(Math.abs(declaree - 15.0) < 1.5,
                            "300 N·s sur 20 kg font 15 m/s : " + declaree);
                    helper.assertTrue(Math.abs(declareeReduite - declaree) < 0.05 * declaree,
                            "la masse déclarée ne suit pas l'échelle : " + declareeReduite + " contre " + declaree);
                    for (Assembly cube : cubes) {
                        cube.remove();
                    }
                })
                .thenSucceed();
    }

    /**
     * ADR-188 D6, le cas que la lecture de la definition ne prouvait pas : un véhicule à roues à l'échelle 0,5. Deux buggys
     * du même modèle, l'un entier, l'autre réduit, se posent sur la dalle : le réduit mesure la moitié, ses quatre roues
     * touchent, immobile sur la dalle — sa suspension, ses rayons et son centre de masse ont suivi l'échelle (mesuré : 0,525 contre 1,05 de haut).
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 300)
    public static void adr188_unVehiculeAEchelleDeMoitieSePoseSurSesQuatreRoues(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionApi api = AxionApi.get();
        String[] noms = {"vehicule_reduit", "vehicule"};
        String[] ids = {"axion:test/echelle/vehicule_reduit", "axion:test/vehicule"};
        Assembly[] vehicules = new Assembly[2];
        for (int rang = 0; rang < 2; rang++) {
            vehicules[rang] = api.assemblies().spawn(helper.getLevel(), new DefinitionRef(new ResourceLocation(ids[rang])),
                    helper.absoluteVec(new Vec3(4.0 + 6.0 * rang, DESSUS_DALLE + 0.3, 8.0)), new Quaternionf());
        }
        helper.startSequence()
                .thenWaitUntil(() -> {
                    for (Assembly v : vehicules) {
                        helper.assertTrue(((AxionEntity) v.entity()).hasPhysicalBounds(), "les véhicules sont simulés");
                    }
                })
                .thenIdle(80)
                .thenExecute(() -> {
                    double sol = helper.absoluteVec(new Vec3(0, DESSUS_DALLE, 0)).y;
                    double[] hauteur = new double[2];
                    for (int rang = 0; rang < 2; rang++) {
                        Assembly v = vehicules[rang];
                        hauteur[rang] = v.entity().getBoundingBox().getYsize();
                        int auSol = 0;
                        for (var roue : v.vehicle().orElseThrow().state().wheels()) {
                            if (roue.grounded()) {
                                auSol++;
                            }
                        }
                        helper.assertTrue(auSol == 4, noms[rang] + " : quatre roues au sol, " + auSol);
                        helper.assertTrue(Math.abs(v.vehicle().orElseThrow().state().speed()) < 0.05,
                                noms[rang] + " : posé, il ne bouge plus");
                        helper.assertTrue(Math.abs(v.entity().getY() - sol) < 0.05,
                                noms[rang] + " : sur la dalle, à " + (v.entity().getY() - sol));
                    }
                    helper.assertTrue(Math.abs(hauteur[0] / hauteur[1] - 0.5) < 0.02,
                            "le réduit mesure la moitié : " + hauteur[0] + " contre " + hauteur[1]);
                    for (Assembly v : vehicules) {
                        v.remove();
                    }
                })
                .thenSucceed();
    }
}
