package dev.axion.forge;

import dev.axion.api.AxionApi;
import dev.axion.api.assembly.Assembly;
import dev.axion.api.assembly.JointView;
import dev.axion.seat.VehicleInput;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * T-975 (ADR-216, clôture ; R-1790, R-636, R-638) : les trois exemples des joints commandés et de la surface mobile se
 * chargent, se compilent au natif et font ce qu'ils démontrent, par les gestes du joueur.
 *
 * <ul>
 *   <li>{@code axion:example/excavator} : les axes du siège conducteur mènent trois variables, qui sont les consignes des
 *       servos de la flèche, du balancier et du godet ;
 *   <li>{@code axion:example/ferris_wheel} : la manette de l'opérateur mène la vitesse du moteur de la roue, qui démarre,
 *       emporte un passager dans sa nacelle, puis s'arrête et tient sa position ;
 *   <li>{@code axion:example/conveyor} : un item posé sur la bande la suit ; le bouton « stop » la commande à zéro, il
 *       s'arrête.
 * </ul>
 *
 * <p>Chaque essai a son lot : les entités d'essai disparaissaient sinon avant la fin (voir
 * {@link SurfacesMobilesGameTests}).
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class ExemplesCommandesGameTests {

    /** Le dessus de la dalle du gabarit {@code plancher_16}, en coordonnées du test. */
    private static final double DESSUS_DALLE = 2.0;

    private static final float[] IDENTITE = {0f, 0f, 0f, 1f};

    private ExemplesCommandesGameTests() {}

    /** L'entrée d'un client qui tient la commande {@code numero} (1 à 16) et rien d'autre. */
    private static VehicleInput commande(int numero) {
        return new VehicleInput(0f, 0f, 0f, 0f, 0f, (byte) 0, 1 << (numero - 1));
    }

    /** La position d'un joint, lue par l'API publique. */
    private static JointView joint(Assembly api, String nom) {
        return api.joints().view(nom).orElseThrow();
    }

    /**
     * La pelleteuse, assis au siège : la commande 1 tenue lève la flèche, la 5 ferme le godet, la 2 rabaisse la flèche. Le
     * joint suit la variable que l'axe mène, à la vitesse que {@code max_speed} borne, et s'arrête sur ses limites.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 900, batch = "adr216_exemples")
    public static void t975_laPelleteuseSeMeneParLesAxesDeSonSiege(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity pelle = AssembliesDeTest.poser(helper, "axion:example/excavator",
                new Vec3(8.5, DESSUS_DALLE + 0.05, 9.5), IDENTITE);
        Assembly api = AxionApi.get().assemblies().byEntity(pelle).orElseThrow();
        ServerPlayer joueur = SiegesGameTests.joueur(helper, "pelleteuse");
        VehicleInput[] tenue = {null};
        helper.onEachTick(() -> {
            if (tenue[0] != null && joueur.getVehicle() == pelle) {
                helper.assertTrue(pelle.receiveInput(joueur, 0, tenue[0]) == null, "l'entrée est reçue");
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(pelle.hasPhysicalBounds() && pelle.seatingKnown()
                        && pelle.netState() != null && pelle.netState().bodies().size() == 3,
                        "la pelleteuse est simulée, ses trois corps secondaires"))
                .thenIdle(40)
                .thenExecute(() -> {
                    helper.assertTrue(api.joints().names().containsAll(java.util.List.of("fleche", "balancier", "godet")),
                            "trois joints : " + api.joints().names());
                    for (String nom : new String[] {"fleche", "balancier", "godet"}) {
                        helper.assertTrue(Math.abs(joint(api, nom).position()) < 0.15,
                                nom + " tient sa pose de repos : " + joint(api, nom));
                    }
                    helper.assertTrue(pelle.sit(joueur, 0) && joueur.getVehicle() == pelle && pelle.drivenBy(joueur),
                            "au siège conducteur");
                    tenue[0] = commande(1);
                })
                .thenIdle(80)
                .thenExecute(() -> {
                    int rang = pelle.variables().declared().indexOf("fleche");
                    helper.assertTrue(pelle.variables().get(rang) > 0.85, "l'axe a mené la variable : "
                            + pelle.variables().get(rang));
                    helper.assertTrue(joint(api, "fleche").position() > 0.7, "la flèche a suivi : " + joint(api, "fleche"));
                    helper.assertTrue(joint(api, "fleche").position() <= 0.9 + 0.05, "sans passer sa limite : "
                            + joint(api, "fleche"));
                    helper.assertTrue(Math.abs(pelle.sources().applyAsDouble("joint.fleche.command") - 0.9) < 0.05,
                            "la consigne appliquée est la variable : " + pelle.sources().applyAsDouble("joint.fleche.command"));
                    helper.assertTrue(Math.abs(joint(api, "balancier").position()) < 0.15,
                            "le balancier n'a pas bougé : " + joint(api, "balancier"));
                    tenue[0] = commande(5);
                })
                .thenIdle(60)
                .thenExecute(() -> helper.assertTrue(joint(api, "godet").position() > 0.7,
                        "le godet a suivi son axe : " + joint(api, "godet")))
                .thenExecute(() -> tenue[0] = commande(2))
                .thenIdle(120)
                .thenExecute(() -> {
                    helper.assertTrue(joint(api, "fleche").position() < 0.15,
                            "la flèche est redescendue : " + joint(api, "fleche"));
                    helper.assertTrue(joint(api, "godet").position() > 0.7,
                            "le godet, lui, est resté fermé : " + joint(api, "godet"));
                    tenue[0] = null;
                    joueur.stopRiding();
                })
                .thenSucceed();
    }

    /**
     * La grande roue : l'opérateur tient la manette, la roue démarre à la vitesse que la variable commande (0,25 rad/s au
     * premier cran), emporte le passager de la nacelle du bas, puis s'arrête à zéro et tient sa position.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 1400, batch = "adr216_exemples")
    public static void t975_laGrandeRoueDemarreEtSArrete(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity roue = AssembliesDeTest.poser(helper, "axion:example/ferris_wheel",
                new Vec3(6.0, DESSUS_DALLE + 0.05, 8.0), IDENTITE);
        Assembly api = AxionApi.get().assemblies().byEntity(roue).orElseThrow();
        ServerPlayer operateur = SiegesGameTests.joueur(helper, "roue_operateur");
        ServerPlayer passager = SiegesGameTests.joueur(helper, "roue_passager");
        VehicleInput[] tenue = {null};
        double[] avant = new double[4];
        helper.onEachTick(() -> {
            if (tenue[0] != null && operateur.getVehicle() == roue) {
                helper.assertTrue(roue.receiveInput(operateur, 0, tenue[0]) == null, "l'entrée est reçue");
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(roue.hasPhysicalBounds() && roue.seatingKnown()
                        && roue.netState() != null && roue.netState().bodies().size() == 5,
                        "la roue est simulée, ses cinq corps secondaires"))
                .thenIdle(40)
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(joint(api, "roue").velocity()) < 0.02,
                            "à l'arrêt, la roue ne tourne pas : " + joint(api, "roue"));
                    helper.assertTrue(roue.sit(operateur, 0) && roue.seatOf(operateur) == 0, "l'opérateur à son siège");
                    helper.assertTrue(roue.sit(passager, 4) && passager.getVehicle() == roue,
                            "le passager dans la nacelle du bas");
                    avant[0] = passager.getX();
                    avant[1] = passager.getY();
                    avant[2] = passager.getZ();
                    tenue[0] = commande(1);
                })
                .thenIdle(60)
                .thenExecute(() -> {
                    int rang = roue.variables().declared().indexOf("marche");
                    helper.assertTrue(Math.abs(roue.variables().get(rang) - 0.5) < 1e-6,
                            "tenue, la manette s'arrête sur le premier cran : " + roue.variables().get(rang));
                    helper.assertTrue(Math.abs(Math.abs(joint(api, "roue").velocity()) - 0.25) < 0.06,
                            "la roue tourne au quart de rad/s commandé : " + joint(api, "roue"));
                    helper.assertTrue(Math.abs(roue.sources().applyAsDouble("joint.roue.command") - 0.25) < 1e-6,
                            "la consigne appliquée : " + roue.sources().applyAsDouble("joint.roue.command"));
                    tenue[0] = VehicleInput.NONE;
                })
                .thenIdle(3)
                .thenExecute(() -> tenue[0] = commande(1))
                .thenIdle(60)
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(Math.abs(joint(api, "roue").velocity()) - 0.5) < 0.08,
                            "au second cran, à pleine vitesse : " + joint(api, "roue"));
                    double deplace = Math.sqrt(Math.pow(passager.getX() - avant[0], 2)
                            + Math.pow(passager.getY() - avant[1], 2) + Math.pow(passager.getZ() - avant[2], 2));
                    helper.assertTrue(deplace > 0.5, "le passager est emporté avec sa nacelle : " + deplace + " bloc(s)");
                    tenue[0] = VehicleInput.NONE;
                })
                .thenIdle(3)
                .thenExecute(() -> tenue[0] = commande(2))
                .thenIdle(40)
                .thenExecute(() -> tenue[0] = VehicleInput.NONE)
                .thenIdle(3)
                .thenExecute(() -> tenue[0] = commande(2))
                .thenIdle(60)
                .thenExecute(() -> {
                    int rang = roue.variables().declared().indexOf("marche");
                    helper.assertTrue(roue.variables().get(rang) == 0.0, "la manette est revenue à zéro : "
                            + roue.variables().get(rang));
                    tenue[0] = VehicleInput.NONE;
                })
                .thenIdle(60)
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(joint(api, "roue").velocity()) < 0.03,
                            "la roue est arrêtée : " + joint(api, "roue"));
                    avant[3] = joint(api, "roue").position();
                })
                .thenIdle(60)
                .thenExecute(() -> {
                    double derive = joint(api, "roue").position() - avant[3];
                    derive -= 2 * Math.PI * Math.floor((derive + Math.PI) / (2 * Math.PI));
                    helper.assertTrue(Math.abs(derive) < 0.02, "arrêtée, elle tient sa position : " + derive + " rad");
                    passager.stopRiding();
                    operateur.stopRiding();
                })
                .thenSucceed();
    }

    /**
     * La grande roue posée, personne à la manette : elle ne tremble pas, puis elle s'endort. Le test précédent juge
     * « arrêtée » la vitesse lue 40 ticks après la pose, sous 0,02 rad/s ; à quatre itérations de solveur la roue
     * tremblait de 0,008 rad/s efficaces avec des pointes au-delà de 0,02, et un tick sur quelques dizaines le rougissait
     * au hasard. Ici chaque tick d'une fenêtre ouverte 30 ticks après la pose est lu — sous 0,01 rad/s, la moitié du
     * seuil —, et la fenêtre se ferme quand la roue s'endort, une condition qu'on attend, pas un nombre de ticks.
     * Six copies dans un même lot, chacune à sa place du monde.
     */
    private static void laGrandeRoueArreteeNeTremblePas(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity roue = AssembliesDeTest.poser(helper, "axion:example/ferris_wheel",
                new Vec3(6.0, DESSUS_DALLE + 0.05, 8.0), IDENTITE);
        Assembly api = AxionApi.get().assemblies().byEntity(roue).orElseThrow();
        int[] depuis = {-1};
        double[] pointe = {0.0};
        helper.onEachTick(() -> {
            if (depuis[0] < 0) {
                if (roue.hasPhysicalBounds() && roue.seatingKnown() && roue.netState() != null
                        && roue.netState().bodies().size() == 5) {
                    depuis[0] = 0;
                }
                return;
            }
            depuis[0]++;
            if (depuis[0] >= 30 && !roue.netState().sleeping()) {
                pointe[0] = Math.max(pointe[0], Math.abs(joint(api, "roue").velocity()));
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> {
                    helper.assertTrue(depuis[0] >= 30, "la roue est simulée depuis 30 ticks");
                    helper.assertTrue(roue.netState().sleeping(), "la roue s'endort ; plus grande vitesse lue "
                            + pointe[0] + " rad/s, " + joint(api, "roue"));
                })
                .thenExecute(() -> helper.assertTrue(pointe[0] < 0.01,
                        "à l'arrêt, la roue ne tremble pas : " + pointe[0] + " rad/s au plus, en " + depuis[0] + " ticks"))
                .thenSucceed();
    }

    /** Une copie de {@link #laGrandeRoueArreteeNeTremblePas} : n°1. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 600, batch = "adr216_roue_repetee")
    public static void t975_laGrandeRoueArreteeNeTremblePas1(GameTestHelper helper) {
        laGrandeRoueArreteeNeTremblePas(helper);
    }

    /** Une copie de {@link #laGrandeRoueArreteeNeTremblePas} : n°2. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 600, batch = "adr216_roue_repetee")
    public static void t975_laGrandeRoueArreteeNeTremblePas2(GameTestHelper helper) {
        laGrandeRoueArreteeNeTremblePas(helper);
    }

    /** Une copie de {@link #laGrandeRoueArreteeNeTremblePas} : n°3. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 600, batch = "adr216_roue_repetee")
    public static void t975_laGrandeRoueArreteeNeTremblePas3(GameTestHelper helper) {
        laGrandeRoueArreteeNeTremblePas(helper);
    }

    /** Une copie de {@link #laGrandeRoueArreteeNeTremblePas} : n°4. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 600, batch = "adr216_roue_repetee")
    public static void t975_laGrandeRoueArreteeNeTremblePas4(GameTestHelper helper) {
        laGrandeRoueArreteeNeTremblePas(helper);
    }

    /** Une copie de {@link #laGrandeRoueArreteeNeTremblePas} : n°5. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 600, batch = "adr216_roue_repetee")
    public static void t975_laGrandeRoueArreteeNeTremblePas5(GameTestHelper helper) {
        laGrandeRoueArreteeNeTremblePas(helper);
    }

    /** Une copie de {@link #laGrandeRoueArreteeNeTremblePas} : n°6. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 600, batch = "adr216_roue_repetee")
    public static void t975_laGrandeRoueArreteeNeTremblePas6(GameTestHelper helper) {
        laGrandeRoueArreteeNeTremblePas(helper);
    }

    /**
     * Le convoyeur : un item posé sur la bande la suit vers −z, à 2 blocs/s ; le clic sur le bouton « stop » met la
     * variable à 0, la bande s'arrête et l'item avec elle ; « recule » l'inverse.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 700, batch = "adr216_exemples")
    public static void t975_leConvoyeurSuitSaVariableEtSesBoutons(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity convoyeur = AssembliesDeTest.poser(helper, "axion:example/conveyor",
                new Vec3(8.5, DESSUS_DALLE, 8.5), IDENTITE);
        Assembly api = AxionApi.get().assemblies().byEntity(convoyeur).orElseThrow();
        ServerPlayer joueur = SiegesGameTests.joueur(helper, "convoyeur");
        Vec3 depart = helper.absoluteVec(new Vec3(8.5, DESSUS_DALLE + 1.0, 10.5));
        ItemEntity item = new ItemEntity(helper.getLevel(), depart.x, depart.y, depart.z, new ItemStack(Items.STONE));
        item.setDeltaMovement(Vec3.ZERO);
        item.setNeverPickUp();
        item.setUnlimitedLifetime();
        double[] z = new double[2];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(convoyeur.hasPhysicalBounds()
                        && convoyeur.collisionPoses() != null, "le convoyeur est simulé"))
                .thenExecute(() -> helper.getLevel().addFreshEntity(item))
                .thenWaitUntil(() -> helper.assertTrue(CarrySupports.of(item) != null,
                        "l'item repose sur la bande : " + item.position()))
                .thenExecute(() -> {
                    helper.assertTrue(convoyeur.movingSurfaceReadings()[0] == 2.0,
                            "la bande est commandée à son plein (variable à 1) : " + convoyeur.movingSurfaceReadings()[0]);
                    z[0] = item.getZ();
                })
                .thenIdle(20)
                .thenExecute(() -> {
                    double parcouru = item.getZ() - z[0];
                    helper.assertTrue(Math.abs(parcouru - (-2.0)) < 0.5, "l'item suit la bande, vers −z : " + parcouru);
                    helper.assertTrue(convoyeur.movingSurfaceReadings()[1] > 1.0,
                            "les tambours ont tourné : " + convoyeur.movingSurfaceReadings()[1]);
                    InteractionResult resultat = cliquerBouton(convoyeur, joueur, 0.0f);
                    helper.assertTrue(resultat == InteractionResult.CONSUME, "le clic sur « stop » : " + resultat);
                    int rang = convoyeur.variables().declared().indexOf("marche");
                    helper.assertTrue(convoyeur.variables().get(rang) == 0.0, "la variable est à zéro : "
                            + convoyeur.variables().get(rang));
                })
                .thenIdle(10)
                .thenExecute(() -> z[1] = item.getZ())
                .thenIdle(20)
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(item.getZ() - z[1]) < 0.05, "la bande arrêtée, l'item s'arrête : "
                            + (item.getZ() - z[1]));
                    helper.assertTrue(convoyeur.movingSurfaceReadings()[0] == 0.0, "vitesse commandée nulle");
                    cliquerBouton(convoyeur, joueur, 0.5f);
                    z[1] = item.getZ();
                })
                .thenIdle(20)
                .thenExecute(() -> {
                    helper.assertTrue(convoyeur.movingSurfaceReadings()[0] == -2.0, "la bande recule : "
                            + convoyeur.movingSurfaceReadings()[0]);
                    double parcouru = item.getZ() - z[1];
                    helper.assertTrue(Math.abs(parcouru - 2.0) < 0.5, "« recule » : l'item suit la bande, vers +z : "
                            + parcouru);
                    item.discard();
                })
                .thenSucceed();
    }

    /**
     * Vise un bouton du pupitre du convoyeur (au repère du modèle : x, 0,82, 4,45) depuis le bout de la bande, un bloc en
     * arrière, les yeux au-dessus du pupitre : le rayon ne rase ni les autres boutons ni le pupitre.
     */
    private static InteractionResult cliquerBouton(AxionEntity convoyeur, ServerPlayer joueur, float x) {
        Vec3 cible = new Vec3(convoyeur.getX() + x, convoyeur.getY() + 0.82, convoyeur.getZ() + 4.45);
        Vec3 pieds = new Vec3(cible.x, convoyeur.getY(), cible.z + 1.0);
        double dy = cible.y - (pieds.y + joueur.getEyeHeight());
        float tangage = (float) -Math.toDegrees(Math.atan2(dy, 1.0));
        joueur.moveTo(pieds.x, pieds.y, pieds.z, 180.0f, tangage);
        joueur.setYHeadRot(180.0f);
        return convoyeur.interact(joueur, InteractionHand.MAIN_HAND);
    }
}
