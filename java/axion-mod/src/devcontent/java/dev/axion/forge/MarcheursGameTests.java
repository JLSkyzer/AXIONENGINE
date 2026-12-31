package dev.axion.forge;

import com.mojang.logging.LogUtils;
import dev.axion.api.AxionApi;
import dev.axion.api.assembly.Assembly;
import dev.axion.api.vehicle.DriverInput;
import dev.axion.net.LegsMessage;
import dev.axion.physics.LegReport;
import java.util.Locale;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import org.joml.Vector3f;
import org.slf4j.Logger;

/**
 * ADR-219 D1 à D4 en jeu, sur les deux marcheurs d'exemple ({@code tools/assets/marcheurs_exemple.py}) : posés sur de
 * vrais blocs ils se tiennent à la hauteur de leur modèle, pieds au sol ; conduits, ils avancent en levant leurs pattes,
 * sans tomber. Chaque essai écrit ses mesures au journal.
 *
 * <p>Le modèle a son origine au sol (§6.5) : la position de l'entité est à 0 du dessus de la dalle quand il se tient
 * comme il est dessiné.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class MarcheursGameTests {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Le dessus de la dalle des gabarits {@code plancher}, en coordonnées du test. */
    private static final double DESSUS_DALLE = 2.0;

    private static final float[] IDENTITE = {0f, 0f, 0f, 1f};

    /** Le départ d'une marche : au bout du gabarit de 16 blocs, l'avant (−Z) devant. */
    private static final Vec3 DEPART = new Vec3(8.0, DESSUS_DALLE + 0.02, 14.0);

    private MarcheursGameTests() {}

    /** Un marcheur posé, et ce que ses ticks ont montré depuis le dernier {@link #remettre()}. */
    private static final class Marcheur {
        private final GameTestHelper helper;
        private final AxionEntity entite;
        private final Assembly api;
        private final int pattes;
        private double inclinaisonMax;
        private double hauteurMin = Double.MAX_VALUE;
        private double hauteurMax = -Double.MAX_VALUE;
        private final int[] levers;

        private Marcheur(GameTestHelper helper, String definition, int pattes, Vec3 depart) {
            this(helper, poser(helper, definition, depart), pattes);
        }

        private static AxionEntity poser(GameTestHelper helper, String definition, Vec3 depart) {
            ObservateursDeTest.declarer(helper, depart);
            return AssembliesDeTest.poser(helper, definition, depart, IDENTITE);
        }

        /** Suit une assembly déjà au monde. */
        private Marcheur(GameTestHelper helper, AxionEntity entite, int pattes) {
            this.helper = helper;
            this.pattes = pattes;
            this.levers = new int[pattes];
            this.entite = entite;
            api = AxionApi.get().assemblies().byEntity(entite).orElseThrow();
            helper.onEachTick(this::relever);
        }

        private boolean simule() {
            return entite.hasPhysicalBounds() && entite.legStates().size() == pattes;
        }

        private void relever() {
            if (!simule() || entite.isRemoved()) {
                return;
            }
            double h = hauteur();
            double inclinaison = inclinaison();
            helper.assertTrue(Double.isFinite(h) && Double.isFinite(inclinaison), "état non fini");
            inclinaisonMax = Math.max(inclinaisonMax, inclinaison);
            hauteurMin = Math.min(hauteurMin, h);
            hauteurMax = Math.max(hauteurMax, h);
            for (LegsMessage.Leg patte : entite.legStates()) {
                if ((patte.flags() & LegReport.STANCE) == 0) {
                    levers[patte.index()]++;
                }
            }
        }

        private void remettre() {
            inclinaisonMax = 0;
            hauteurMin = Double.MAX_VALUE;
            hauteurMax = -Double.MAX_VALUE;
            java.util.Arrays.fill(levers, 0);
        }

        /** {@return la hauteur de l'origine du modèle au-dessus de la dalle} */
        private double hauteur() {
            return helper.relativeVec(entite.position()).y - DESSUS_DALLE;
        }

        /** {@return le plus grand du tangage et du roulis du tronc, en radians} */
        private double inclinaison() {
            return Math.max(Math.abs(api.source("body.pitch")), Math.abs(api.source("body.roll")));
        }

        /** {@return la hauteur du pied d'une patte au-dessus de la dalle : le dernier point de sa chaîne} */
        private double hauteurDuPied(LegsMessage.Leg patte) {
            float[] points = patte.points();
            int dernier = points.length - 3;
            Vector3f pied = new Vector3f(points[dernier], points[dernier + 1], points[dernier + 2])
                    .rotate(entite.orientation());
            return hauteur() + pied.y;
        }

        /** {@return le point d'un pied dans le monde : le dernier de sa chaîne, au repère du tronc} */
        private Vec3 piedAuMonde(LegsMessage.Leg patte) {
            float[] points = patte.points();
            int dernier = points.length - 3;
            Vector3f pied = new Vector3f(points[dernier], points[dernier + 1], points[dernier + 2])
                    .rotate(entite.orientation());
            return entite.position().add(pied.x, pied.y, pied.z);
        }

        /**
         * Tous les pieds en appui, au sol, à la hauteur de la dalle ; le drapeau « au repos » (A230) s'ajoute à l'arrêt, ni
         * « tombé » ni « mené par un pas imposé » ne le font.
         */
        private void assertPiedsAuSol() {
            for (LegsMessage.Leg patte : entite.legStates()) {
                helper.assertTrue((patte.flags() & ~LegReport.RESTING) == (LegReport.STANCE | LegReport.ON_GROUND),
                        "patte " + patte.index() + " : drapeaux " + patte.flags());
                helper.assertTrue(Math.abs(hauteurDuPied(patte)) < 0.05,
                        "pied " + patte.index() + " à " + hauteurDuPied(patte) + " de la dalle");
            }
        }

        private String mesures() {
            return String.format(Locale.ROOT, "hauteur %.3f (min %.3f, max %.3f), inclinaison %.3f (max %.3f) rad, "
                    + "ticks en vol par patte %s", hauteur(), hauteurMin, hauteurMax, inclinaison(), inclinaisonMax,
                    java.util.Arrays.toString(levers));
        }
    }

    /** Posé, le marcheur reste dix secondes à la hauteur de son modèle, droit, à sa place, pieds au sol. */
    private static void seTient(GameTestHelper helper, String definition, int pattes, double masse) {
        Vec3 centre = new Vec3(4.0, DESSUS_DALLE + 0.02, 4.0);
        Marcheur marcheur = new Marcheur(helper, definition, pattes, centre);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(marcheur.simule(), "le marcheur est simulé"))
                .thenIdle(200)
                .thenExecute(() -> {
                    Vec3 ici = helper.relativeVec(marcheur.entite.position());
                    double derive = Math.hypot(ici.x - centre.x, ici.z - centre.z);
                    double pese = marcheur.api.massProperties().orElseThrow().mass();
                    LOGGER.info("AXION essai marcheurs : {} debout : {}, dérive {}, masse {}", definition,
                            marcheur.mesures(), derive, pese);
                    helper.assertTrue(Math.abs(marcheur.hauteur()) < 0.05, "hauteur " + marcheur.hauteur());
                    helper.assertTrue(marcheur.inclinaisonMax < 0.1, "penché de " + marcheur.inclinaisonMax);
                    helper.assertTrue(derive < 0.1, "dérive " + derive);
                    helper.assertTrue(Math.abs(pese - masse) < 0.5, "masse " + pese + ", déclarée " + masse);
                    marcheur.assertPiedsAuSol();
                })
                .thenSucceed();
    }

    /**
     * Conduit par l'accélérateur pendant {@code ticks}, le marcheur avance vers son −Z d'au moins {@code distance}, sans
     * tomber, chaque patte se levant ; l'accélérateur relâché, il s'arrête et se tient, pieds au sol.
     */
    private static void avance(GameTestHelper helper, String definition, int pattes, double gaz, int ticks,
            double distance) {
        Marcheur marcheur = new Marcheur(helper, definition, pattes, DEPART);
        Vec3[] repere = new Vec3[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(marcheur.simule(), "le marcheur est simulé"))
                .thenIdle(40)
                .thenExecute(() -> {
                    marcheur.remettre();
                    repere[0] = marcheur.entite.position();
                    marcheur.entite.drive(new DriverInput(gaz, 0, 0, 0, 0, 0));
                })
                .thenIdle(ticks)
                .thenExecute(() -> {
                    Vec3 parcouru = marcheur.entite.position().subtract(repere[0]);
                    LOGGER.info("AXION essai marcheurs : {} à {} de gaz pendant {} ticks : parcouru x {} z {}, {}",
                            definition, gaz, ticks, parcouru.x, parcouru.z, marcheur.mesures());
                    helper.assertTrue(parcouru.z < -distance, "il avance vers son -Z : " + parcouru);
                    helper.assertTrue(Math.abs(parcouru.x) < 0.25 * -parcouru.z, "tout droit : " + parcouru);
                    helper.assertTrue(marcheur.inclinaisonMax < 0.5, "penché de " + marcheur.inclinaisonMax);
                    helper.assertTrue(marcheur.hauteurMin > -0.2 && marcheur.hauteurMax < 0.2,
                            "hauteur de " + marcheur.hauteurMin + " à " + marcheur.hauteurMax);
                    for (int patte = 0; patte < pattes; patte++) {
                        helper.assertTrue(marcheur.levers[patte] > 0, "la patte " + patte + " ne s'est pas levée");
                    }
                    marcheur.entite.drive(DriverInput.NONE);
                })
                .thenIdle(60)
                .thenExecute(() -> repere[0] = marcheur.entite.position())
                .thenIdle(20)
                .thenExecute(() -> {
                    double encore = marcheur.entite.position().distanceTo(repere[0]);
                    LOGGER.info("AXION essai marcheurs : {} arrêté : encore {}, {}", definition, encore,
                            marcheur.mesures());
                    helper.assertTrue(encore < 0.05, "sans commande il s'arrête ; encore " + encore);
                    helper.assertTrue(marcheur.inclinaison() < 0.1, "penché de " + marcheur.inclinaison());
                    helper.assertTrue(Math.abs(marcheur.hauteur()) < 0.08, "hauteur " + marcheur.hauteur());
                    marcheur.assertPiedsAuSol();
                })
                .thenSucceed();
    }

    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void adr219_leQuadrupedeSeTientDebout(GameTestHelper helper) {
        seTient(helper, "axion:example/quadruped", 4, 200);
    }

    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void adr219_leBipedeSeTientDebout(GameTestHelper helper) {
        seTient(helper, "axion:example/biped", 2, 80);
    }

    /** À 35 % de la vitesse de l'allure la plus rapide (2,5 m/s) : 0,875 m/s, au pas. Six secondes. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 500)
    public static void adr219_leQuadrupedeMarcheAuPas(GameTestHelper helper) {
        avance(helper, "axion:example/quadruped", 4, 0.35, 120, 3.5);
    }

    /** À plein gaz : 2,5 m/s, au trot. Quatre secondes. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 400)
    public static void adr219_leQuadrupedeTrotte(GameTestHelper helper) {
        avance(helper, "axion:example/quadruped", 4, 1.0, 80, 6.0);
    }

    /** À plein gaz : 0,8 m/s. Six secondes. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 500)
    public static void adr219_leBipedeMarche(GameTestHelper helper) {
        avance(helper, "axion:example/biped", 2, 1.0, 120, 3.0);
    }

    /**
     * ADR-219 D9 : un contenu entend chaque pied qui se pose et qui se lève, et lit les pattes au début du tick. Au trot,
     * les quatre pattes se posent et se lèvent, chaque pied se pose sur le bloc de la dalle, à sa hauteur ; la vue dit
     * l'allure tenue, une vitesse et le nom de chaque patte.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 500)
    public static void adr219_lesPiedsSeLisentEtSEcoutent(GameTestHelper helper) {
        Marcheur marcheur = new Marcheur(helper, "axion:example/quadruped", 4, DEPART);
        java.util.List<String> poses = new java.util.concurrent.CopyOnWriteArrayList<>();
        java.util.List<String> leves = new java.util.concurrent.CopyOnWriteArrayList<>();
        java.util.List<String> fautes = new java.util.concurrent.CopyOnWriteArrayList<>();
        dev.axion.api.vehicle.LegListener ecoute = new dev.axion.api.vehicle.LegListener() {
            @Override
            public void footDown(java.util.UUID assembly, String leg, Vec3 point, net.minecraft.core.BlockPos ground) {
                if (assembly.equals(marcheur.entite.getUUID())) {
                    poses.add(leg);
                    double y = helper.relativeVec(point).y;
                    if (Math.abs(y - DESSUS_DALLE) > 0.1 || helper.relativePos(ground).getY() != (int) DESSUS_DALLE - 1) {
                        fautes.add(leg + " posé à " + y + " sur " + helper.relativePos(ground));
                    }
                }
            }

            @Override
            public void footUp(java.util.UUID assembly, String leg, Vec3 point) {
                if (assembly.equals(marcheur.entite.getUUID())) {
                    leves.add(leg);
                }
            }
        };
        String[][] vue = new String[1][];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(marcheur.simule(), "le marcheur est simulé"))
                .thenIdle(40)
                .thenExecute(() -> {
                    EcouteursDeTest.PATTES.ajouter(ecoute);
                    marcheur.entite.drive(new DriverInput(1.0, 0, 0, 0, 0, 0));
                })
                .thenIdle(70)
                .thenExecute(() -> {
                    dev.axion.api.vehicle.LegsView pattes = ForgeAxionApi.view(marcheur.entite).vehicle().orElseThrow().state()
                            .legs().orElseThrow();
                    vue[0] = new String[] {pattes.gait().orElse("aucune"), String.format(Locale.ROOT, "%.2f", pattes.speed()),
                        String.join(",", pattes.legs().stream().map(dev.axion.api.vehicle.LegsView.LegView::name).toList())};
                    marcheur.entite.drive(DriverInput.NONE);
                })
                .thenIdle(60)
                .thenExecute(() -> {
                    EcouteursDeTest.PATTES.retirer(ecoute);
                    LOGGER.info("AXION essai marcheurs : écouteur : {} pieds posés, {} levés ; vue au trot {}", poses.size(),
                            leves.size(), String.join(" / ", vue[0]));
                    helper.assertTrue(fautes.isEmpty(), "des pieds posés hors de la dalle : " + fautes);
                    for (String patte : new String[] {"av_g", "av_d", "ar_g", "ar_d"}) {
                        helper.assertTrue(poses.contains(patte) && leves.contains(patte),
                                "la patte " + patte + " s'est levée et posée : posés " + poses + ", levés " + leves);
                    }
                    helper.assertTrue(vue[0][0].equals("trot"), "l'allure tenue est le trot : " + vue[0][0]);
                    helper.assertTrue(Double.parseDouble(vue[0][1]) > 1.0, "il va à plus de 1 m/s : " + vue[0][1]);
                    helper.assertTrue(vue[0][2].equals("av_g,av_d,ar_g,ar_d"), "les pattes dans l'ordre : " + vue[0][2]);
                    dev.axion.api.vehicle.LegsView arret = ForgeAxionApi.view(marcheur.entite).vehicle().orElseThrow().state()
                            .legs().orElseThrow();
                    helper.assertTrue(arret.legs().stream().allMatch(dev.axion.api.vehicle.LegsView.LegView::onGround),
                            "arrêté, tous les pieds portent");
                    // La cible d'un pied posé est ce pied, sur la dalle ; le sol a le matériau de son bloc.
                    for (LegsMessage.Leg patte : marcheur.entite.legStates()) {
                        dev.axion.api.vehicle.LegsView.LegView vueDePatte = arret.legs().get(patte.index());
                        Vec3 cible = vueDePatte.target().orElseThrow();
                        LOGGER.info("AXION essai marcheurs : patte {} : cible {}, sol {}", vueDePatte.name(),
                                helper.relativeVec(cible), vueDePatte.surface());
                        helper.assertTrue(cible.distanceTo(marcheur.piedAuMonde(patte)) < 0.05,
                                "la cible d'un pied posé est ce pied : " + cible + ", " + marcheur.piedAuMonde(patte));
                        helper.assertTrue(vueDePatte.surface().isPresent(), "le sol a un matériau");
                    }
                })
                .thenSucceed();
    }

    /**
     * ADR-219 D3, D9 (tranche 7) : une source commande la hauteur du corps. {@code axion:test/marcheur_commande} lie
     * {@code legs.command.height} à {@code vehicle.pitch} sur une course de 0,3 bloc : tangage plein bas, le corps descend de
     * 0,3 ; relâché, il revient.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 400)
    public static void adr219_uneSourceCommandeLaHauteurDuCorps(GameTestHelper helper) {
        Marcheur marcheur = new Marcheur(helper, "axion:test/marcheur_commande", 4, DEPART);
        double[] repos = new double[1];
        double[] baisse = new double[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(marcheur.simule(), "le marcheur est simulé"))
                .thenIdle(60)
                .thenExecute(() -> {
                    repos[0] = marcheur.hauteur();
                    marcheur.entite.drive(new DriverInput(0, 0, 0, 0, 0, 0, -1.0, 0, 0));
                })
                .thenIdle(60)
                .thenExecute(() -> {
                    baisse[0] = marcheur.hauteur();
                    marcheur.entite.drive(DriverInput.NONE);
                })
                .thenIdle(60)
                .thenExecute(() -> {
                    LOGGER.info("AXION essai marcheurs : hauteur commandée : repos {}, tangage plein bas {}, relâché {}",
                            repos[0], baisse[0], marcheur.hauteur());
                    helper.assertTrue(Math.abs(repos[0]) < 0.05, "au repos, à sa hauteur : " + repos[0]);
                    helper.assertTrue(Math.abs(repos[0] - baisse[0] - 0.3) < 0.08,
                            "le corps descend de 0,3 : " + repos[0] + " → " + baisse[0]);
                    helper.assertTrue(Math.abs(marcheur.hauteur() - repos[0]) < 0.05,
                            "relâché, il revient : " + marcheur.hauteur());
                    marcheur.assertPiedsAuSol();
                })
                .thenSucceed();
    }

    /**
     * ADR-219 D7, composition avec les entités : un joueur qui se tient sur le dos d'un marcheur est porté par son corps, et
     * le suit quand il marche, comme sur n'importe quelle assembly.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 500)
    public static void adr219_unJoueurDeboutSurUnMarcheurLeSuit(GameTestHelper helper) {
        Marcheur marcheur = new Marcheur(helper, "axion:example/quadruped", 4, DEPART);
        dev.axion.forge.net.JoueurSimule[] joueur = new dev.axion.forge.net.JoueurSimule[1];
        Vec3[] depart = new Vec3[2];
        helper.onEachTick(() -> {
            if (joueur[0] != null && joueur[0].connecte()) {
                joueur[0].tick();
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(marcheur.simule(), "le marcheur est simulé"))
                .thenIdle(40)
                .thenExecute(() -> {
                    joueur[0] = dev.axion.forge.net.JoueurSimule.rejoindre(helper.getLevel(), "porte_par_un_marcheur",
                            marcheur.entite.position().add(0.0, 2.5, 0.0));
                    joueur[0].joueur().setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
                    joueur[0].joueur().move(net.minecraft.world.entity.MoverType.SELF, new Vec3(0.0, -3.0, 0.0));
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    helper.assertTrue(CarrySupports.of(joueur[0].joueur()) != null, "le joueur est porté par le marcheur");
                    depart[0] = marcheur.entite.position();
                    depart[1] = joueur[0].joueur().position();
                    marcheur.entite.drive(new DriverInput(0.35, 0, 0, 0, 0, 0));
                })
                .thenIdle(100)
                .thenExecute(() -> {
                    double marche = marcheur.entite.position().subtract(depart[0]).horizontalDistance();
                    double suivi = joueur[0].joueur().position().subtract(depart[1]).horizontalDistance();
                    boolean porte = CarrySupports.of(joueur[0].joueur()) != null;
                    marcheur.entite.drive(DriverInput.NONE);
                    joueur[0].quitter();
                    LOGGER.info("AXION essai marcheurs : joueur porté : marcheur {} m, joueur {} m, porté à la fin {}", marche,
                            suivi, porte);
                    helper.assertTrue(marche > 1.0, "le marcheur avance : " + marche);
                    helper.assertTrue(porte, "le joueur est toujours porté");
                    helper.assertTrue(suivi > 0.8 * marche, "le joueur le suit : " + suivi + " pour " + marche);
                    helper.assertTrue(marcheur.inclinaisonMax < 0.5, "le marcheur ne bascule pas : " + marcheur.inclinaisonMax);
                })
                .thenSucceed();
    }

    /** Ce qu'un marcheur montrait au tick de sa sauvegarde : ses pieds dans le monde, leur appui, l'allure, la phase. */
    private record Photo(Vec3[] pieds, boolean[] poses, int allure, float phase) {
        private static Photo de(Marcheur marcheur) {
            Vec3[] pieds = new Vec3[marcheur.pattes];
            boolean[] poses = new boolean[marcheur.pattes];
            LegsMessage.Leg premiere = marcheur.entite.legStates().get(0);
            for (LegsMessage.Leg patte : marcheur.entite.legStates()) {
                pieds[patte.index()] = marcheur.piedAuMonde(patte);
                poses[patte.index()] = (patte.flags() & LegReport.STANCE) != 0
                        && (patte.flags() & LegReport.ON_GROUND) != 0;
            }
            return new Photo(pieds, poses, premiere.gait(), premiere.phase());
        }

        /** {@return le plus grand écart, en mètres, des pieds posés sur les deux photos ; -1 si aucun ne l'est} */
        private double ecart(Photo autre) {
            double pire = -1;
            for (int patte = 0; patte < pieds.length; patte++) {
                if (poses[patte] && autre.poses[patte]) {
                    pire = Math.max(pire, pieds[patte].distanceTo(autre.pieds[patte]));
                }
            }
            return pire;
        }
    }

    /** {@return un marcheur qui suit l'entité relue d'une sauvegarde, ajoutée au monde} */
    private static Marcheur relire(GameTestHelper helper, net.minecraft.nbt.CompoundTag sauvegarde, int pattes) {
        net.minecraft.world.entity.Entity relue = net.minecraft.world.entity.EntityType.loadEntityRecursive(
                sauvegarde.copy(), helper.getLevel(), entite -> entite);
        helper.assertTrue(relue instanceof AxionEntity && helper.getLevel().addFreshEntity(relue),
                "la sauvegarde rend une assembly : " + relue);
        return new Marcheur(helper, (AxionEntity) relue, pattes);
    }

    /**
     * Un marcheur au trot, sauvegardé en plein pas puis relu : dès le premier tick que son nouveau corps rapporte, ses pieds
     * posés sont où ils étaient, à l'allure et à la phase d'alors ; conduit de nouveau, il repart sans tomber. Le témoin,
     * la même sauvegarde sans ses clés de marche, celle d'avant le schéma 9, repart de son repos.
     *
     * @param avant modifie la sauvegarde avant qu'elle ne soit relue
     * @param allure le nom de l'allure attendue après la relecture
     */
    private static void sauverEtRelire(GameTestHelper helper, String definition,
            java.util.function.Consumer<net.minecraft.nbt.CompoundTag> avant, String allure) {
        Marcheur marcheur = new Marcheur(helper, definition, 4, DEPART);
        Photo[] photo = new Photo[1];
        Marcheur[] relu = new Marcheur[1];
        net.minecraft.nbt.CompoundTag sauvegarde = new net.minecraft.nbt.CompoundTag();
        Vec3[] repere = new Vec3[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(marcheur.simule(), "le marcheur est simulé"))
                .thenIdle(40)
                .thenExecute(() -> marcheur.entite.drive(new DriverInput(1.0, 0, 0, 0, 0, 0)))
                .thenIdle(33)
                .thenExecute(() -> {
                    photo[0] = Photo.de(marcheur);
                    helper.assertTrue(marcheur.entite.save(sauvegarde), "sauvegarde refusée");
                    marcheur.entite.discard();
                    helper.assertTrue(sauvegarde.contains(PersistedState.LEGS), "la marche est au NBT");
                    avant.accept(sauvegarde);
                    net.minecraft.nbt.CompoundTag ancienne = sauvegarde.copy();
                    for (String cle : new String[] {PersistedState.LEGS, PersistedState.LEG_NAMES, PersistedState.LEG_GAIT}) {
                        ancienne.remove(cle);
                    }
                    ancienne.putInt(AssemblyTags.VERSION, 8);
                    relu[0] = relire(helper, ancienne, 4);
                })
                .thenWaitUntil(() -> helper.assertTrue(relu[0].simule(), "le témoin est simulé"))
                .thenExecute(() -> {
                    double ecart = photo[0].ecart(Photo.de(relu[0]));
                    LOGGER.info("AXION essai marcheurs : relu sans sa marche, un pied posé s'écarte de {} m", ecart);
                    helper.assertTrue(ecart > 0.1, "le témoin repart de son repos : " + ecart);
                    relu[0].entite.discard();
                })
                .thenIdle(5)
                .thenExecute(() -> relu[0] = relire(helper, sauvegarde, 4))
                .thenWaitUntil(() -> helper.assertTrue(relu[0].simule(), "le marcheur relu est simulé"))
                .thenExecute(() -> {
                    Photo apres = Photo.de(relu[0]);
                    double ecart = photo[0].ecart(apres);
                    String tenue = apres.allure() == LegReport.NO_GAIT ? "aucune"
                            : relu[0].entite.legSpec().gaits().get(apres.allure());
                    LOGGER.info("AXION essai marcheurs : {} relu : un pied posé s'écarte de {} m, allure {}, phase {} puis {}",
                            definition, ecart, tenue, photo[0].phase(), apres.phase());
                    helper.assertTrue(ecart >= 0 && ecart < 0.02, "les pieds posés restent où ils étaient : " + ecart);
                    helper.assertTrue(tenue.equals(allure), "l'allure tenue : " + tenue);
                    double avance = apres.phase() - photo[0].phase();
                    avance -= Math.floor(avance);
                    helper.assertTrue(avance < 0.25, "la phase reprend où elle était, à deux ticks près : " + avance);
                    repere[0] = relu[0].entite.position();
                    relu[0].remettre();
                    relu[0].entite.drive(new DriverInput(1.0, 0, 0, 0, 0, 0));
                })
                .thenIdle(40)
                .thenExecute(() -> {
                    double parcouru = repere[0].z - relu[0].entite.position().z;
                    LOGGER.info("AXION essai marcheurs : {} relu, reparti : {} m, {}", definition, parcouru,
                            relu[0].mesures());
                    helper.assertTrue(parcouru > 2.0, "il repart : " + parcouru);
                    helper.assertTrue(relu[0].inclinaisonMax < 0.5, "sans tomber : " + relu[0].inclinaisonMax);
                })
                .thenSucceed();
    }

    /** ADR-219 D8, CAP-64 : un marcheur relu en plein trot reprend ses pieds posés, son allure et sa phase. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 600)
    public static void adr219_unMarcheurReluReprendSaMarche(GameTestHelper helper) {
        sauverEtRelire(helper, "axion:example/quadruped", sauvegarde -> {}, "trot");
    }

    /**
     * ADR-219 D8, CAP-38 : la même sauvegarde, relue par la révision 2 de sa definition, {@code axion:test/marcheur_renomme},
     * dont {@code rename.legs} et {@code rename.gaits} renomment chaque patte et le trot : rien n'est perdu.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 600)
    public static void adr219_uneMarcheRenommeeSeReprend(GameTestHelper helper) {
        sauverEtRelire(helper, "axion:test/marcheur_commande", sauvegarde -> {
            sauvegarde.putLong(AssemblyTags.DEFINITION, AxionEntities.definitions().get("axion:test/marcheur_renomme")
                    .orElseThrow().hash());
            sauvegarde.putInt(AssemblyTags.REVISION, 1);
        }, "course");
    }

    /**
     * ADR-219, précision de la tranche 8 : du repos au pas, droit puis en virage, aucun pied posé ne change de place d'un
     * tick au suivant. Il sautait de 0,6 m sous la hanche quand l'inclinaison du départ l'éloignait d'un rien de sa portée.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 500)
    public static void adr219_auDepartAucunPiedPoseNeSaute(GameTestHelper helper) {
        Marcheur marcheur = new Marcheur(helper, "axion:example/quadruped", 4, DEPART);
        Photo[] derniere = new Photo[1];
        double[] pire = {0};
        helper.onEachTick(() -> {
            if (!marcheur.simule()) {
                return;
            }
            Photo photo = Photo.de(marcheur);
            if (derniere[0] != null) {
                pire[0] = Math.max(pire[0], derniere[0].ecart(photo));
            }
            derniere[0] = photo;
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(marcheur.simule(), "le marcheur est simulé"))
                .thenIdle(40)
                .thenExecute(() -> marcheur.entite.drive(new DriverInput(0.38, 0, 0, 0, 0, 0)))
                .thenIdle(80)
                .thenExecute(() -> marcheur.entite.drive(new DriverInput(0.38, 0, 1.0, 0, 0, 0)))
                .thenIdle(80)
                .thenExecute(() -> {
                    LOGGER.info("AXION essai marcheurs : au départ, pire déplacement d'un pied posé en un tick : {} m", pire[0]);
                    helper.assertTrue(pire[0] < 0.05, "un pied posé a sauté de " + pire[0] + " m");
                })
                .thenSucceed();
    }

    /**
     * T-1204, en jeu : les blocs cassés sous un marcheur au repos ne le portent plus. Aucun de ses pieds ne se lève, donc
     * aucun ne relisait son sol : il restait debout en l'air.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void t1204_LeSolCasseSousUnMarcheurAuReposNeLePortePlus(GameTestHelper helper) {
        Marcheur marcheur = new Marcheur(helper, "axion:example/quadruped", 4, new Vec3(4.0, DESSUS_DALLE + 0.02, 4.0));
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(marcheur.simule(), "le marcheur est simulé"))
                .thenIdle(60)
                .thenExecute(() -> {
                    marcheur.assertPiedsAuSol();
                    for (int x = 0; x < 8; x++) {
                        for (int z = 0; z < 8; z++) {
                            helper.setBlock(x, (int) DESSUS_DALLE - 1, z, net.minecraft.world.level.block.Blocks.AIR);
                        }
                    }
                })
                .thenIdle(40)
                .thenExecute(() -> helper.assertTrue(marcheur.hauteur() < -0.5,
                        "son sol cassé, il descend : à " + marcheur.hauteur() + " de l'ancienne dalle"))
                .thenSucceed();
    }
}
