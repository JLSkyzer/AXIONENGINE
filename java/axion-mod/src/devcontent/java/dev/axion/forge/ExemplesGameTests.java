package dev.axion.forge;

import dev.axion.api.AxionApi;
import dev.axion.api.assembly.Assembly;
import dev.axion.api.assembly.Parameters;
import dev.axion.api.testing.AxionGameTests;
import java.util.List;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * R-1790 : le contenu de démonstration d'AXION se charge entier, et ce qu'il démontre marche. Le serveur des GameTests
 * l'active ({@code axion.content.examples}) : sans eux, un exemple refusé à la compilation passait inaperçu — le buggy
 * l'a été, son capot devenu un corps sans collider. Contenu de développement, jamais empaqueté.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class ExemplesGameTests {

    /** Le dessus de la dalle des gabarits {@code plancher}, en coordonnées du test. */
    private static final double DESSUS_DALLE = 2.0;

    private static final List<String> EXEMPLES = List.of("axion:example/balloon", "axion:example/barrier",
            "axion:example/biped", "axion:example/buggy", "axion:example/canoe", "axion:example/coaster_module",
            "axion:example/control_post", "axion:example/conveyor", "axion:example/crate", "axion:example/crawler_dumper",
            "axion:example/crawler_excavator", "axion:example/excavator",
            "axion:example/ferris_wheel", "axion:example/flag", "axion:example/gearbox", "axion:example/helicopter", "axion:example/jet_sled",
            "axion:example/loading_dock",
            "axion:example/mine_cart", "axion:example/moto", "axion:example/plane", "axion:example/quadruped",
            "axion:example/rail_car", "axion:example/rail_locomotive", "axion:example/raft", "axion:example/submarine",
            "axion:example/winch_rope");

    private ExemplesGameTests() {}

    /** Chaque definition d'exemple est chargée et compilée ; un refus se nomme, avec sa cause. */
    @GameTest(template = "test/plancher")
    public static void lesExemplesSeChargent(GameTestHelper helper) {
        for (String id : EXEMPLES) {
            AxionGameTests.assertLoaded(helper, id);
        }
        helper.succeed();
    }

    /**
     * T-508 (ADR-213, tranche 2) : le radeau d'exemple, posé de travers dans un bassin, revient à plat sur ses flotteurs et
     * s'enfonce de ce que ses 400 kg déplacent de leurs 1,44 m³ — leur fond à 0,139 m sous la surface ; sa traînée et son
     * amortissement dans l'eau sont des paramètres de l'instance.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 900)
    public static void adr213_leRadeauSeRedresseSurSesFlotteurs(GameTestHelper helper) {
        bassin(helper);
        double surface = 5.0;
        ObservateursDeTest.declarer(helper, new Vec3(8.0, surface, 8.0));
        // Incliné de 20° autour de l'axe z : un flotteur plonge, l'autre sort.
        float demi = (float) Math.toRadians(10.0);
        AxionEntity radeau = AssembliesDeTest.poser(helper, "axion:example/raft", new Vec3(8.0, surface + 0.2, 8.0),
                new float[] {0f, 0f, (float) Math.sin(demi), (float) Math.cos(demi)});
        radeauSeRedresse(helper, radeau);
    }

    /**
     * T-1022 (ADR-213, tranche 6) : une coque qui touche l'eau le dit aux écouteurs d'assembly, une fois par contact. Le
     * radeau d'exemple, lâché de deux blocs au-dessus de l'eau, y entre vite : l'écouteur reçoit une entrée
     * ({@code ENTERED}) à la vitesse de la chute, dans un fluide de 1 000 kg/m³, puis la suite alterne entrées et sorties
     * sans en répéter une.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 600)
    public static void adr213_unContactAvecLEauEstDitAuxEcouteurs(GameTestHelper helper) {
        bassin(helper);
        ObservateursDeTest.declarer(helper, new Vec3(8.0, 5.0, 8.0));
        AxionEntity radeau = AssembliesDeTest.poser(helper, "axion:example/raft", new Vec3(8.0, 7.0, 8.0),
                new float[] {0f, 0f, 0f, 1f});
        List<dev.axion.api.assembly.FluidContact> vus = new java.util.concurrent.CopyOnWriteArrayList<>();
        dev.axion.api.assembly.AssemblyListener ecoute = new dev.axion.api.assembly.AssemblyListener() {
            @Override
            public void fluidContact(Assembly assembly, dev.axion.api.assembly.FluidContact contact) {
                if (assembly.entity() == radeau) {
                    vus.add(contact);
                }
            }
        };
        List<dev.axion.content.ContentRegistry.ListenerEntry<dev.axion.api.assembly.AssemblyListener>> avec =
                new java.util.ArrayList<>(ContentListeners.assemblyListeners());
        dev.axion.content.ContentRegistry.ListenerEntry<dev.axion.api.assembly.AssemblyListener> entree =
                new dev.axion.content.ContentRegistry.ListenerEntry<>("essai", ecoute);
        avec.add(entree);
        ContentListeners.publishAssembly(avec);
        Runnable retirer = () -> {
            List<dev.axion.content.ContentRegistry.ListenerEntry<dev.axion.api.assembly.AssemblyListener>> restants =
                    new java.util.ArrayList<>(ContentListeners.assemblyListeners());
            restants.remove(entree);
            ContentListeners.publishAssembly(restants);
        };
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(radeau.hasPhysicalBounds(), "le radeau est simulé"))
                .thenWaitUntil(() -> helper.assertTrue(!vus.isEmpty(), "le radeau touche l'eau"))
                .thenExecute(() -> {
                    try {
                        dev.axion.api.assembly.FluidContact premier = vus.get(0);
                        helper.assertTrue(premier.kind() == dev.axion.api.assembly.FluidContact.Kind.ENTERED,
                                "d'abord une entrée : " + premier);
                        helper.assertTrue(premier.speed() > 3.0 && premier.verticalSpeed() < -3.0,
                                "à la vitesse de la chute : " + premier);
                        helper.assertTrue(premier.density() == 1000.0 && premier.immersion() > 0.0,
                                "dans l'eau : " + premier);
                    } catch (RuntimeException faute) {
                        retirer.run();
                        throw faute;
                    }
                })
                .thenIdle(300)
                .thenExecute(() -> {
                    retirer.run();
                    for (int i = 1; i < vus.size(); i++) {
                        helper.assertTrue(vus.get(i).kind() != vus.get(i - 1).kind(),
                                "entrées et sorties alternent : " + vus);
                    }
                })
                .thenSucceed();
    }

    /**
     * T-510 (ADR-213, tranche 3) : le canot d'exemple, par les gestes du joueur — il y monte au clic et pousse :
     * l'hélice, sous l'eau, pousse et le canot avance vers son avant (−Z) ; il freine : la poussée inverse l'arrête.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 900)
    public static void adr213_leCanotSeMonteEtAvanceALEau(GameTestHelper helper) {
        bassin(helper);
        ObservateursDeTest.declarer(helper, new Vec3(8.0, 5.0, 8.0));
        AxionEntity canot = AssembliesDeTest.poser(helper, "axion:example/canoe", new Vec3(8.0, 5.0, 11.0),
                new float[] {0f, 0f, 0f, 1f});
        Assembly api = AxionApi.get().assemblies().byEntity(canot).orElseThrow();
        ServerPlayer joueur = SiegesGameTests.joueur(helper, "canot");
        double[] depart = new double[1];
        dev.axion.seat.VehicleInput pousse = new dev.axion.seat.VehicleInput(1f, 0f, 0f, 0f, 0f, (byte) 0, 0);
        dev.axion.seat.VehicleInput freine = new dev.axion.seat.VehicleInput(0f, 1f, 0f, 0f, 0f, (byte) 0, 0);
        dev.axion.seat.VehicleInput[] tenue = {null};
        helper.onEachTick(() -> {
            if (tenue[0] != null && joueur.getVehicle() == canot) {
                helper.assertTrue(canot.receiveInput(joueur, 0, tenue[0]) == null, "l'entrée est reçue");
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(canot.hasPhysicalBounds() && canot.seatingKnown(),
                        "le canot est simulé"))
                .thenIdle(60)
                .thenExecute(() -> {
                    InteractionResult resultat = SiegesGameTests.cliquer(canot, joueur, 0.5f, 0.3f, 0.5f);
                    helper.assertTrue(resultat == InteractionResult.CONSUME, "le clic n'assoit pas : " + resultat);
                    helper.assertTrue(joueur.getVehicle() == canot && canot.drivenBy(joueur), "au siège pilote");
                    depart[0] = canot.getZ();
                    tenue[0] = pousse;
                })
                .thenWaitUntil(() -> {
                    helper.assertTrue(api.source("thruster.helice.thrust") > 100,
                            "l'hélice pousse dans l'eau : " + api.source("thruster.helice.thrust"));
                    helper.assertTrue(depart[0] - canot.getZ() > 2.0,
                            "le canot avance vers son avant : " + (depart[0] - canot.getZ()) + " bloc(s)");
                })
                .thenExecute(() -> tenue[0] = freine)
                .thenWaitUntil(() -> helper.assertTrue(-canot.currentVelocity(false).z < 0.2,
                        "il s'arrête : " + -canot.currentVelocity(false).z + " m/s"))
                .thenExecute(() -> {
                    tenue[0] = null;
                    joueur.stopRiding();
                })
                .thenSucceed();
    }

    /**
     * T-510 (ADR-213 D4) : posé à sec, plein gaz, le canot ne bouge pas — son hélice ne pousse que dans l'eau.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 400)
    public static void adr213_aSecLHeliceNePoussePas(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity canot = AssembliesDeTest.poser(helper, "axion:example/canoe", new Vec3(8.0, DESSUS_DALLE + 0.05, 8.0),
                new float[] {0f, 0f, 0f, 1f});
        Assembly api = AxionApi.get().assemblies().byEntity(canot).orElseThrow();
        ServerPlayer joueur = SiegesGameTests.joueur(helper, "canot_sec");
        double[] depart = new double[1];
        dev.axion.seat.VehicleInput pousse = new dev.axion.seat.VehicleInput(1f, 0f, 0f, 0f, 0f, (byte) 0, 0);
        boolean[] tenue = {false};
        helper.onEachTick(() -> {
            if (tenue[0] && joueur.getVehicle() == canot) {
                helper.assertTrue(canot.receiveInput(joueur, 0, pousse) == null, "l'entrée est reçue");
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(canot.hasPhysicalBounds() && canot.seatingKnown(),
                        "le canot est simulé"))
                .thenIdle(20)
                .thenExecute(() -> {
                    SiegesGameTests.cliquer(canot, joueur, 0.5f, 0.3f, 0.5f);
                    helper.assertTrue(joueur.getVehicle() == canot && canot.drivenBy(joueur), "au siège pilote");
                    depart[0] = canot.getZ();
                    tenue[0] = true;
                })
                .thenIdle(60)
                .thenExecute(() -> {
                    helper.assertTrue(api.source("thruster.helice.thrust") == 0.0,
                            "hors de l'eau, rien : " + api.source("thruster.helice.thrust"));
                    helper.assertTrue(Math.abs(canot.getZ() - depart[0]) < 0.05, "il ne bouge pas");
                    tenue[0] = false;
                    joueur.stopRiding();
                })
                .thenSucceed();
    }

    /**
     * T-513 (ADR-213, tranche 4) : le sous-marin d'exemple, par les gestes du joueur. Il flotte, kiosque hors de l'eau ; le
     * pilote monte au clic et tient les commandes qui remplissent ses deux ballasts : il plonge. Sous l'eau, son passager —
     * un cochon, que Minecraft fait respirer comme tout mob — ne perd pas d'air au siège étanche. Le pilote tient celles
     * qui les vident : il remonte. En surface, l'accélérateur mène l'hélice par le moteur électrique.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 4000)
    public static void adr213_leSousMarinPlongeEtRemonte(GameTestHelper helper) {
        bassin(helper, 16);
        ObservateursDeTest.declarer(helper, new Vec3(8.0, 16.0, 8.0));
        AxionEntity sousMarin = AssembliesDeTest.poser(helper, "axion:example/submarine", new Vec3(8.0, 16.2, 8.0),
                new float[] {0f, 0f, 0f, 1f});
        Assembly api = AxionApi.get().assemblies().byEntity(sousMarin).orElseThrow();
        ServerPlayer joueur = SiegesGameTests.joueur(helper, "sous_marin");
        net.minecraft.world.entity.animal.Pig cochon = helper.spawn(net.minecraft.world.entity.EntityType.PIG,
                new Vec3(8.0, 18.0, 11.0));
        int remplir = 0b0101;
        int vider = 0b1010;
        dev.axion.seat.VehicleInput[] tenue = {null};
        helper.onEachTick(() -> {
            if (tenue[0] != null && joueur.getVehicle() == sousMarin) {
                helper.assertTrue(sousMarin.receiveInput(joueur, 0, tenue[0]) == null, "l'entrée est reçue");
            }
        });
        int[] sousLEau = {0};
        double[] surface = new double[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(sousMarin.hasPhysicalBounds() && sousMarin.seatingKnown(),
                        "le sous-marin est simulé"))
                .thenIdle(200)
                .thenExecute(() -> {
                    surface[0] = api.source("body.depth");
                    helper.assertTrue(surface[0] > 0.8 && surface[0] < 1.4,
                            "à vide, il flotte, la coque dans l'eau et le kiosque dehors : profondeur " + surface[0]);
                    helper.assertTrue(api.source("body.fluid_density") == 1000.0,
                            "l'eau : " + api.source("body.fluid_density"));
                    helper.assertTrue(api.source("ballast.avant.level") == 0.0, "ballasts vides");
                    InteractionResult resultat = SiegesGameTests.cliquer(sousMarin, joueur, 0f, 1.4f, -0.4f);
                    helper.assertTrue(resultat == InteractionResult.CONSUME, "le clic n'assoit pas : " + resultat);
                    helper.assertTrue(joueur.getVehicle() == sousMarin && sousMarin.drivenBy(joueur), "au siège pilote");
                    helper.assertTrue(cochon.startRiding(sousMarin, true) && sousMarin.seatOf(cochon) == 1,
                            "le cochon au siège passager : " + sousMarin.seatOf(cochon));
                    tenue[0] = new dev.axion.seat.VehicleInput(0f, 0f, 0f, 0f, 0f, (byte) 0, remplir);
                })
                .thenWaitUntil(() -> {
                    helper.assertTrue(api.source("ballast.avant.level") == 1.0
                            && api.source("ballast.arriere.level") == 1.0,
                            "les ballasts se remplissent : " + api.source("ballast.avant.level"));
                    helper.assertTrue(api.source("body.depth") > surface[0] + 4.0,
                            "il plonge : profondeur " + api.source("body.depth"));
                })
                .thenExecute(() -> tenue[0] = dev.axion.seat.VehicleInput.NONE)
                .thenWaitUntil(() -> {
                    helper.assertTrue(cochon.getVehicle() == sousMarin, "le cochon reste assis");
                    helper.assertTrue(cochon.isEyeInFluidType(net.minecraftforge.common.ForgeMod.WATER_TYPE.get()),
                            "le cochon a la tête sous l'eau");
                    helper.assertTrue(cochon.getAirSupply() >= cochon.getMaxAirSupply() - 1,
                            "au siège étanche, il respire : air " + cochon.getAirSupply());
                    sousLEau[0]++;
                    helper.assertTrue(sousLEau[0] > 400, "400 ticks sous l'eau, où l'air d'un mob s'épuise en 300");
                })
                .thenExecute(() -> tenue[0] = new dev.axion.seat.VehicleInput(0f, 0f, 0f, 0f, 0f, (byte) 0, vider))
                .thenWaitUntil(() -> {
                    helper.assertTrue(api.source("ballast.avant.level") == 0.0, "les ballasts se vident");
                    helper.assertTrue(api.source("body.depth") < surface[0] + 0.3,
                            "il remonte : profondeur " + api.source("body.depth"));
                })
                .thenExecute(() -> tenue[0] = new dev.axion.seat.VehicleInput(1f, 0f, 0f, 0f, 0f, (byte) 0, 0))
                .thenWaitUntil(() -> {
                    helper.assertTrue(api.source("thruster.helice.immersion") > 0.9,
                            "l'hélice est dans l'eau : " + api.source("thruster.helice.immersion"));
                    helper.assertTrue(api.source("thruster.helice.thrust") > 200,
                            "le moteur électrique mène l'hélice : " + api.source("thruster.helice.thrust"));
                })
                .thenExecute(() -> {
                    tenue[0] = null;
                    joueur.stopRiding();
                    cochon.stopRiding();
                })
                .thenSucceed();
    }

    /** Un bassin de 12 × 12 blocs, trois de profondeur, dans des parois de verre : sa surface vers y = 5. */
    private static void bassin(GameTestHelper helper) {
        bassin(helper, 4);
    }

    /**
     * Un bassin de 12 × 12 blocs dans des parois de verre, son eau de y = 2 à {@code haut} : sa surface vers
     * {@code haut + 1}.
     */
    private static void bassin(GameTestHelper helper, int haut) {
        for (int x = 1; x <= 14; x++) {
            for (int z = 1; z <= 14; z++) {
                boolean paroi = x == 1 || x == 14 || z == 1 || z == 14;
                for (int y = 2; y <= haut + 1; y++) {
                    if (paroi) {
                        helper.setBlock(new net.minecraft.core.BlockPos(x, y, z),
                                net.minecraft.world.level.block.Blocks.GLASS);
                    } else if (y <= haut) {
                        helper.setBlock(new net.minecraft.core.BlockPos(x, y, z),
                                net.minecraft.world.level.block.Blocks.WATER);
                    }
                }
            }
        }
    }

    /** Le radeau revient à plat et flotte à la hauteur que ses flotteurs donnent ; ses réglages d'eau sont là. */
    private static void radeauSeRedresse(GameTestHelper helper, AxionEntity radeau) {
        Assembly api = AxionApi.get().assemblies().byEntity(radeau).orElseThrow();
        // Une eau de source sans eau au-dessus a 8/9 de bloc de haut : c'est à cette hauteur que le monde la pose.
        double niveau = 4.0 + 8.0 / 9.0;
        double attendu = helper.absoluteVec(new Vec3(0.0, niveau, 0.0)).y - 400.0 / 1000.0 / 1.44 * 0.5;
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(radeau.hasPhysicalBounds(), "le radeau est simulé"))
                .thenExecute(() -> {
                    Parameters parametres = api.parameters();
                    helper.assertTrue(parametres.has(Parameters.WATER_DRAG_SIDE)
                            && parametres.has(Parameters.WATER_DAMPING), "traînée et amortissement se règlent");
                    helper.assertTrue(parametres.base(Parameters.WATER_DAMPING) == 0.8,
                            "l'amortissement déclaré : " + parametres.base(Parameters.WATER_DAMPING));
                })
                .thenIdle(400)
                .thenWaitUntil(() -> {
                    org.joml.Quaternionf q = radeau.orientation();
                    org.joml.Vector3f haut = q.transform(new org.joml.Vector3f(0f, 1f, 0f));
                    double roulis = Math.toDegrees(Math.acos(Math.min(1.0, haut.y)));
                    helper.assertTrue(roulis < 2.0, "le radeau revient à plat : " + roulis + "°");
                    helper.assertTrue(Math.abs(radeau.getY() - attendu) < 0.03,
                            "il flotte sur ses flotteurs : y " + radeau.getY() + ", attendu " + attendu);
                })
                .thenSucceed();
    }

    /**
     * ADR-167 D4 : le mode sport du buggy, une variable qui règle trois paramètres — couple +30 %, limiteur +500 tr/min,
     * adhérence +20 % — et les rend à leur base quand on le coupe.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void leModeSportDuBuggy(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity entite = AssembliesDeTest.poser(helper, "axion:example/buggy", new Vec3(4.5, DESSUS_DALLE, 4.5),
                new float[] {0f, 0f, 0f, 1f});
        Assembly buggy = AxionApi.get().assemblies().byEntity(entite).orElseThrow();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(buggy.parameters().has(Parameters.ENGINE_TORQUE),
                        "le buggy est compilé"))
                .thenExecute(() -> {
                    Parameters parametres = buggy.parameters();
                    double couple = parametres.base(Parameters.ENGINE_TORQUE);
                    helper.assertTrue(parametres.value(Parameters.ENGINE_TORQUE) == couple, "mode sport coupé");
                    buggy.variables().set("sport", 1);
                    helper.assertTrue(Math.abs(parametres.value(Parameters.ENGINE_TORQUE) - couple * 1.3) < 1e-9,
                            "couple : " + parametres.value(Parameters.ENGINE_TORQUE));
                    helper.assertTrue(parametres.value(Parameters.ENGINE_MAX_RPM)
                            == parametres.base(Parameters.ENGINE_MAX_RPM) + 500, "limiteur");
                    helper.assertTrue(parametres.value(Parameters.TIRES_GRIP) == 1.2,
                            "adhérence : " + parametres.value(Parameters.TIRES_GRIP));
                    buggy.variables().set("sport", 0);
                    helper.assertTrue(parametres.value(Parameters.ENGINE_TORQUE) == couple, "coupé : la base");
                })
                .thenSucceed();
    }

    /** L'angle autour de z du corps dont {@code node} est la racine, lu dans l'état publié. */
    private static double angle(AxionEntity entite, String node) {
        int rang = AxionEntities.nodeNames(entite.definitionId()).orElseThrow().indexOf(node);
        float[] q = entite.netState().bodies().stream().filter(corps -> corps.node() == rang).findFirst()
                .orElseThrow(() -> new net.minecraft.gametest.framework.GameTestAssertException("pas de corps " + node))
                .quaternion();
        return 2 * Math.atan2(q[2], q[3]);
    }

    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void leBuggyDExempleSeMonteAuClic(GameTestHelper helper) {
        monterAuClic(helper, "axion:example/buggy", "clic_exemple");
    }

    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void leBuggyDieselDuTemoinSeMonteAuClic(GameTestHelper helper) {
        monterAuClic(helper, "example_addon:diesel_buggy", "clic_diesel");
    }

    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void leBuggyElectriqueDuTemoinSeMonteAuClic(GameTestHelper helper) {
        monterAuClic(helper, "example_addon:electric_buggy", "clic_electrique");
    }

    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void leBuggyHybrideDuTemoinSeMonteAuClic(GameTestHelper helper) {
        monterAuClic(helper, "example_addon:hybrid_buggy", "clic_hybride");
    }

    /**
     * Un buggy livré se monte au clic droit (ADR-158 D2) : un joueur vise son flanc, le rayon du serveur touche le
     * collider du châssis, et le joueur est assis au premier siège. Aucun de ses sièges n'a de collider : sans
     * interaction {@code sit} sur un node porteur, ce clic ne fait rien.
     */
    private static void monterAuClic(GameTestHelper helper, String definition, String nom) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity buggy = AssembliesDeTest.poser(helper, definition, new Vec3(4.5, DESSUS_DALLE + 0.05, 4.5),
                new float[] {0f, 0f, 0f, 1f});
        ServerPlayer joueur = SiegesGameTests.joueur(helper, nom);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(buggy.hasPhysicalBounds() && buggy.seatingKnown(),
                        "le buggy est simulé"))
                .thenIdle(20)
                .thenExecute(() -> {
                    InteractionResult resultat = SiegesGameTests.cliquer(buggy, joueur, 0.3f, 0.5f, 0.5f);
                    helper.assertTrue(resultat == InteractionResult.CONSUME,
                            definition + " : le clic sur le flanc n'assoit pas : " + resultat);
                    helper.assertTrue(joueur.getVehicle() == buggy && buggy.seatOf(joueur) == 0,
                            definition + " : au siège conducteur");
                    joueur.stopRiding();
                })
                .thenSucceed();
    }

    /**
     * T-637 (ADR-208, clôture) : le poste de manœuvre d'exemple, par les gestes du joueur — il le monte au clic ; la
     * commande 1 tenue arrête le levier sur son premier cran, relâchée puis reprise elle le mène au suivant, et il y
     * reste ; son regard est la source que suit la tourelle.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void leLevierEtLaTourelleDuPoste(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity poste = AssembliesDeTest.poser(helper, "axion:example/control_post",
                new Vec3(4.5, DESSUS_DALLE + 0.05, 4.5), new float[] {0f, 0f, 0f, 1f});
        Assembly api = AxionApi.get().assemblies().byEntity(poste).orElseThrow();
        ServerPlayer joueur = SiegesGameTests.joueur(helper, "poste");
        dev.axion.seat.Gaze vise = dev.axion.seat.Gaze.look(60, 20);
        dev.axion.seat.VehicleInput monte = new dev.axion.seat.VehicleInput(0f, 0f, 0f, 0f, 0f, (byte) 0, 1)
                .withGaze(vise);
        dev.axion.seat.VehicleInput lache = dev.axion.seat.VehicleInput.NONE.withGaze(vise);
        // Le client d'un joueur envoie son entrée à chaque tick.
        dev.axion.seat.VehicleInput[] tenue = {null};
        helper.onEachTick(() -> {
            if (tenue[0] != null && joueur.getVehicle() == poste) {
                helper.assertTrue(poste.receiveInput(joueur, 0, tenue[0]) == null, "l'entrée est reçue");
            }
        });
        int rang = 0;
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(poste.hasPhysicalBounds() && poste.seatingKnown(),
                        "le poste est simulé"))
                .thenIdle(20)
                .thenExecute(() -> {
                    InteractionResult resultat = SiegesGameTests.cliquer(poste, joueur, 0.52f, 0.4f, -0.05f);
                    helper.assertTrue(resultat == InteractionResult.CONSUME, "le clic n'assoit pas : " + resultat);
                    helper.assertTrue(joueur.getVehicle() == poste && poste.seatOf(joueur) == 0, "au siège");
                    tenue[0] = monte;
                })
                .thenIdle(30)
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(poste.variables().get(rang) - 0.25) < 1e-6,
                            "tenue, elle s'arrête sur le premier cran : " + poste.variables().get(rang));
                    tenue[0] = lache;
                })
                .thenIdle(5)
                .thenExecute(() -> tenue[0] = monte)
                .thenIdle(30)
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(poste.variables().get(rang) - 0.5) < 1e-6,
                            "reprise, elle va au suivant : " + poste.variables().get(rang));
                    helper.assertTrue(Math.abs(api.source("seat.operateur.look_yaw") - Math.PI / 3) < 1e-3,
                            "la tourelle suit ce regard : " + api.source("seat.operateur.look_yaw"));
                    tenue[0] = null;
                    joueur.stopRiding();
                })
                .thenIdle(10)
                .thenExecute(() -> helper.assertTrue(Math.abs(poste.variables().get(rang) - 0.5) < 1e-6,
                        "quitté, le levier reste où on l'a laissé : " + poste.variables().get(rang)))
                .thenSucceed();
    }

    /** Un écart d'angle ramené dans [-π, π[. */
    private static double unTour(double angle) {
        return angle - 2 * Math.PI * Math.floor((angle + Math.PI) / (2 * Math.PI));
    }

    /**
     * T-635 (ADR-201, A67) : le réducteur d'exemple, deux étages de rapport 1/3 — la roue de sortie fait un neuvième du
     * chemin du pignon moteur, dans le même sens (deux engrenages extérieurs).
     */
    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void leReducteurDExemple(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity reducteur = AssembliesDeTest.poser(helper, "axion:example/gearbox",
                new Vec3(4.5, DESSUS_DALLE + 0.05, 4.5), new float[] {0f, 0f, 0f, 1f});
        String[] roues = {"pignon_moteur", "roue_sortie"};
        double[] dernier = new double[2];
        double[] parcouru = new double[2];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(reducteur.netState() != null
                        && reducteur.netState().bodies().size() == 3, "trois roues autour du socle"))
                .thenIdle(10)
                .thenExecute(() -> {
                    for (int i = 0; i < 2; i++) {
                        dernier[i] = angle(reducteur, roues[i]);
                    }
                })
                .thenWaitUntil(() -> {
                    for (int i = 0; i < 2; i++) {
                        double a = angle(reducteur, roues[i]);
                        parcouru[i] += unTour(a - dernier[i]);
                        dernier[i] = a;
                    }
                    helper.assertTrue(Math.abs(parcouru[0]) > 4.0, "le pignon moteur a fait 4 rad : " + parcouru[0]);
                    helper.assertTrue(Math.abs(parcouru[1] - parcouru[0] / 9) < 0.15 * Math.abs(parcouru[0] / 9),
                            "la sortie fait un neuvième, même sens : moteur=" + parcouru[0] + ", sortie=" + parcouru[1]);
                })
                .thenSucceed();
    }

    /**
     * T-636 (ADR-204, tranche 2) : la luge à réaction d'exemple, par les gestes du joueur — il la monte au clic, pousse :
     * la tuyère monte au plein et la luge avance vers son avant (−Z) ; il freine : la poussée passe en inverse et la luge
     * ralentit jusqu'à l'arrêt ; il relâche : la tuyère s'éteint. La source {@code thruster.tuyere.ratio}, que suit sa
     * flamme, se lit au serveur comme une piste la lit.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 600)
    public static void laLugeAReactionSeMontePousseEtFreine(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity luge = AssembliesDeTest.poser(helper, "axion:example/jet_sled",
                new Vec3(4.5, DESSUS_DALLE + 0.05, 6.5), new float[] {0f, 0f, 0f, 1f});
        Assembly api = AxionApi.get().assemblies().byEntity(luge).orElseThrow();
        ServerPlayer joueur = SiegesGameTests.joueur(helper, "luge");
        double[] depart = new double[1];
        double[] pointe = new double[1];
        dev.axion.seat.VehicleInput pousse = new dev.axion.seat.VehicleInput(1f, 0f, 0f, 0f, 0f, (byte) 0, 0);
        dev.axion.seat.VehicleInput freine = new dev.axion.seat.VehicleInput(0f, 1f, 0f, 0f, 0f, (byte) 0, 0);
        dev.axion.seat.VehicleInput rien = new dev.axion.seat.VehicleInput(0f, 0f, 0f, 0f, 0f, (byte) 0, 0);
        // Le client d'un joueur envoie son entrée à chaque tick : muette, elle ne vaut plus rien (net.extrapolation_max_ms).
        dev.axion.seat.VehicleInput[] tenue = {null};
        helper.onEachTick(() -> {
            if (tenue[0] != null && joueur.getVehicle() == luge) {
                helper.assertTrue(luge.receiveInput(joueur, 0, tenue[0]) == null, "l'entrée est reçue");
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(luge.hasPhysicalBounds() && luge.seatingKnown(),
                        "la luge est simulée"))
                .thenIdle(20)
                .thenExecute(() -> {
                    helper.assertTrue(api.vehicle().isPresent(), "ADR-204 D4 : sans roue, c'est un véhicule");
                    InteractionResult resultat = SiegesGameTests.cliquer(luge, joueur, 0.5f, 0.3f, 0.5f);
                    helper.assertTrue(resultat == InteractionResult.CONSUME, "le clic n'assoit pas : " + resultat);
                    helper.assertTrue(joueur.getVehicle() == luge && luge.seatOf(joueur) == 0, "au siège pilote");
                    helper.assertTrue(luge.drivenBy(joueur), "ADR-204 D4 : son pilote la conduit, et la prédit");
                    depart[0] = luge.getZ();
                    tenue[0] = pousse;
                })
                .thenWaitUntil(() -> {
                    helper.assertTrue(luge.thrusterLevels().length == 2 && luge.thrusterLevels()[0] > 0.95f,
                            "la tuyère monte au plein : " + java.util.Arrays.toString(luge.thrusterLevels()));
                    // La seule direction que la poussée produit : vers −Z, au-delà du rebond d'un réveil.
                    helper.assertTrue(depart[0] - luge.getZ() > 1.5,
                            "la luge avance vers son avant : " + (depart[0] - luge.getZ()) + " bloc(s)");
                    helper.assertTrue(api.source("thruster.tuyere.ratio") > 0.95,
                            "la source de la flamme : " + api.source("thruster.tuyere.ratio"));
                    helper.assertTrue(api.source("thruster.tuyere.thrust") > 650,
                            "la poussée : " + api.source("thruster.tuyere.thrust"));
                })
                .thenExecute(() -> {
                    pointe[0] = -luge.currentVelocity(false).z;
                    tenue[0] = freine;
                })
                .thenWaitUntil(() -> {
                    helper.assertTrue(luge.thrusterLevels()[0] < -0.45f,
                            "la poussée inverse : " + luge.thrusterLevels()[0]);
                    helper.assertTrue(-luge.currentVelocity(false).z < 0.3,
                            "elle s'arrête : " + -luge.currentVelocity(false).z + " m/s, partie de " + pointe[0]);
                })
                .thenExecute(() -> tenue[0] = rien)
                .thenWaitUntil(() -> helper.assertTrue(luge.thrusterLevels()[0] == 0f,
                        "la tuyère s'éteint : " + luge.thrusterLevels()[0]))
                .thenExecute(() -> {
                    tenue[0] = null;
                    joueur.stopRiding();
                })
                .thenSucceed();
    }

    /**
     * ADR-204 D2, CAP-03 : la poussée maximale d'un propulseur se règle sur une assembly, à chaud ; sa voisine, de la même
     * definition, garde la sienne. {@code /axion sources} (D10) en donne les valeurs.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 400)
    public static void adr204_leReglageDeLaPousseeNeVautQuePourSaLuge(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity[] luges = new AxionEntity[2];
        for (int i = 0; i < 2; i++) {
            luges[i] = AssembliesDeTest.poser(helper, "axion:example/jet_sled",
                    new Vec3(4.5 + 7.0 * i, DESSUS_DALLE + 0.05, 13.0), new float[] {0f, 0f, 0f, 1f});
        }
        Assembly fiche = AxionApi.get().assemblies().byEntity(luges[0]).orElseThrow();
        Assembly reglee = AxionApi.get().assemblies().byEntity(luges[1]).orElseThrow();
        String poussee = Parameters.thrusterMaxThrust("tuyere");
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(luges[0].hasPhysicalBounds() && luges[1].hasPhysicalBounds()
                        && reglee.parameters().has(poussee), "les deux luges sont simulées"))
                .thenIdle(20)
                .thenExecute(() -> {
                    reglee.parameters().modify(new dev.axion.api.assembly.Modifier("essai:tuyere_bridee", poussee,
                            dev.axion.api.assembly.Modifier.Operation.MULTIPLY_TOTAL, -0.5));
                    var plein = new dev.axion.api.vehicle.DriverInput(1, 0, 0, 0, 0, 0);
                    fiche.vehicle().orElseThrow().drive(plein);
                    reglee.vehicle().orElseThrow().drive(plein);
                })
                .thenWaitUntil(() -> {
                    helper.assertTrue(fiche.source("thruster.tuyere.ratio") > 0.95
                            && reglee.source("thruster.tuyere.ratio") > 0.95, "les deux tuyères sont au plein");
                    double pleine = fiche.source("thruster.tuyere.thrust");
                    double bridee = reglee.source("thruster.tuyere.thrust");
                    helper.assertTrue(pleine > 660 && pleine < 701, "la luge à la fiche pousse 700 N : " + pleine);
                    helper.assertTrue(bridee > 330 && bridee < 351, "la luge réglée pousse 350 N : " + bridee);
                })
                .thenExecute(() -> {
                    var serveur = helper.getLevel().getServer();
                    int sources = serveur.getCommands().performPrefixedCommand(serveur.createCommandSourceStack(),
                            "axion sources " + luges[1].getUUID() + " thruster.");
                    helper.assertTrue(sources == 10, "D10 : les dix sources de ses deux propulseurs (ADR-213 D7 : l'immersion ;"
                            + " ADR-214 D9 : ce qu'il avale ; ADR-223 : le pas collectif ; la température seulement avec un"
                            + " bloc thermal, l'inclinaison seulement avec un rotor inclinable) : "
                            + sources);
                    fiche.vehicle().orElseThrow().drive(dev.axion.api.vehicle.DriverInput.NONE);
                    reglee.vehicle().orElseThrow().drive(dev.axion.api.vehicle.DriverInput.NONE);
                })
                .thenSucceed();
    }

    /**
     * ADR-204 D2, D5, D7 : un engin sans roue vole. Son contrôleur lit l'altitude, commande sa tuyère verticale par une
     * variable et tient son assiette par un couple nommé : il monte à sa cible et y reste.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 400)
    public static void adr204_unEnginSansRoueTientSonAltitude(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity engin = AssembliesDeTest.poser(helper, "axion:test/engin_volant",
                new Vec3(8.0, DESSUS_DALLE + 0.05, 8.0), new float[] {0f, 0f, 0f, 1f});
        Assembly api = AxionApi.get().assemblies().byEntity(engin).orElseThrow();
        double[] depart = new double[1];
        int[] tenus = {0};
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(engin.hasPhysicalBounds() && engin.seatingKnown(), "simulé"))
                .thenIdle(20)
                .thenExecute(() -> {
                    depart[0] = engin.getY();
                    api.variables().set("cible", depart[0] + 3.0);
                    api.variables().set("vol", 1);
                })
                .thenWaitUntil(() -> {
                    double ecart = engin.getY() - (depart[0] + 3.0);
                    double assiette = Math.max(Math.abs(api.source("body.pitch")), Math.abs(api.source("body.roll")));
                    tenus[0] = Math.abs(ecart) < 0.25 && assiette < 0.1 ? tenus[0] + 1 : 0;
                    helper.assertTrue(tenus[0] >= 40, "à sa cible depuis " + tenus[0] + " ticks : écart " + ecart
                            + " m, assiette " + assiette + " rad, portance "
                            + api.source("thruster.portance.ratio"));
                })
                .thenExecute(() -> api.variables().set("vol", 0))
                .thenSucceed();
    }

    /**
     * ADR-204 D8 : la luge relue « en vol » repart à la poussée qu'elle avait. Sa sauvegarde porte le niveau de sa tuyère
     * (0,9) et celui d'un propulseur que la definition n'a plus ; relue sans pilote, sa commande est nulle : sans la
     * restauration, la tuyère resterait éteinte, et c'est ce niveau gardé que le natif fait pousser dès son premier pas,
     * avant de le laisser retomber. La sauvegarde suivante réécrit le niveau de chaque tuyère, l'oublié en moins.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 300)
    public static void laLugeRelueRepartALaPousseeQuElleAvait(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity luge = AssembliesDeTest.poser(helper, "axion:example/jet_sled",
                new Vec3(4.5, DESSUS_DALLE + 0.05, 6.5), new float[] {0f, 0f, 0f, 1f});
        AxionEntity[] relue = {null};
        float[] premier = {Float.NaN};
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(luge.hasPhysicalBounds(), "la luge est simulée"))
                .thenIdle(10)
                .thenExecute(() -> {
                    net.minecraft.nbt.CompoundTag sauvegarde = new net.minecraft.nbt.CompoundTag();
                    helper.assertTrue(luge.save(sauvegarde), "sauvegarde refusée");
                    helper.assertTrue(sauvegarde.getCompound(AssemblyTags.THRUSTERS).getDouble("tuyere") == 0.0,
                            "au repos, la tuyère est sauvée éteinte : " + sauvegarde.get(AssemblyTags.THRUSTERS));
                    AssemblyTags.putThrusters(sauvegarde, java.util.Map.of("tuyere", 0.9, "ancienne", 0.5));
                    luge.discard();
                    net.minecraft.world.entity.Entity entite = net.minecraft.world.entity.EntityType
                            .loadEntityRecursive(sauvegarde, helper.getLevel(), e -> e);
                    helper.assertTrue(entite instanceof AxionEntity, "la sauvegarde ne rend pas une assembly");
                    helper.assertTrue(helper.getLevel().addFreshEntity(entite), "la luge relue n'entre pas");
                    relue[0] = (AxionEntity) entite;
                })
                .thenWaitUntil(() -> {
                    float[] niveaux = relue[0].thrusterLevels();
                    helper.assertTrue(niveaux.length == 2 && niveaux[0] != 0f, "la tuyère relue n'a rien rapporté");
                    if (Float.isNaN(premier[0])) {
                        premier[0] = niveaux[0];
                    }
                })
                .thenExecute(() -> {
                    helper.assertTrue(premier[0] > 0.7f && premier[0] <= 0.9f,
                            "D8 : elle repart à la poussée qu'elle avait, sans conducteur : " + premier[0]);
                    net.minecraft.nbt.CompoundTag tuyeres = relue[0].saveWithoutId(new net.minecraft.nbt.CompoundTag())
                            .getCompound(AssemblyTags.THRUSTERS);
                    helper.assertTrue(tuyeres.contains("tuyere") && tuyeres.contains("lacet")
                            && !tuyeres.contains("ancienne"), "chaque tuyère réécrite, l'oubliée en moins : " + tuyeres);
                })
                .thenSucceed();
    }
}
