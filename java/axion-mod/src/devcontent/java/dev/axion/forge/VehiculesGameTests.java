package dev.axion.forge;

import com.mojang.authlib.GameProfile;
import dev.axion.forge.net.JoueurSimule;
import dev.axion.net.AssemblyState;
import dev.axion.net.Fragments;
import dev.axion.net.InputMessage;
import dev.axion.seat.VehicleInput;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * ADR-159, tranche 2 : un véhicule sur de vrais blocs (T-320, T-326, D3) ; tranche 3 : il se conduit par les
 * entrées de son conducteur.
 *
 * <p>La definition {@code test/vehicule} a pour origine le contact des roues au repos (§6.5) : posé,
 * ressorts comprimés de leur charge, son origine est au niveau du sol. Son avant est son -Z.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class VehiculesGameTests {

    /** Le dessus de la dalle du gabarit {@code plancher}, en coordonnées du test. */
    private static final double DESSUS_DALLE = 2.0;

    private static final float[] IDENTITE = {0f, 0f, 0f, 1f};

    private static final Vec3 CENTRE = new Vec3(4.5, DESSUS_DALLE, 4.5);

    private VehiculesGameTests() {}

    private static AxionEntity poser(GameTestHelper helper, double hauteur) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        return AssembliesDeTest.poser(helper, "axion:test/vehicule", CENTRE.add(0, hauteur, 0), IDENTITE);
    }

    private static double hauteur(GameTestHelper helper, AxionEntity assembly) {
        return helper.relativeVec(assembly.position()).y - DESSUS_DALLE;
    }

    /** T-320 : sur de vrais blocs, il repose à sa compression d'équilibre, sans s'enfoncer ni dériver. */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void t320ReposeSurSesRoues(GameTestHelper helper) {
        AxionEntity assembly = poser(helper, 0.1);
        helper.startSequence()
                .thenIdle(120)
                .thenExecute(() -> {
                    double h = hauteur(helper, assembly);
                    helper.assertTrue(Math.abs(h) < 0.03, "hauteur " + h + " : le modèle doit être posé au sol");
                    Vec3 ici = helper.relativeVec(assembly.position());
                    helper.assertTrue(Math.abs(ici.x - CENTRE.x) < 0.02 && Math.abs(ici.z - CENTRE.z) < 0.02,
                            "dérive : " + ici);
                })
                .thenSucceed();
    }

    /**
     * ADR-159 D9 : au repos, la compression publiée de chaque roue est nulle : la roue est où le modèle la
     * dessine.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void auReposLaCompressionPublieeEstNulle(GameTestHelper helper) {
        AxionEntity assembly = poser(helper, 0.1);
        helper.startSequence()
                .thenIdle(120)
                .thenExecute(() -> {
                    AssemblyState.Wheels roues = assembly.netState().wheels();
                    helper.assertTrue(roues.count() == 4, "roues publiées : " + roues.count());
                    for (int roue = 0; roue < roues.count(); roue++) {
                        helper.assertTrue(Math.abs(roues.compression(roue)) < 0.08,
                                "compression publiée de la roue " + roue + " : " + roues.compression(roue));
                        helper.assertTrue(roues.onGround(roue), "roue " + roue + " en l'air");
                    }
                })
                .thenSucceed();
    }

    /** T-326 : une chute de dix blocs finit posée sur ses roues, sans rebond ni vitesse folle. */
    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void t326ChuteDeDixBlocs(GameTestHelper helper) {
        AxionEntity assembly = poser(helper, 10.0);
        double[] plusBasEnsuite = {Double.MAX_VALUE};
        boolean[] touche = {false};
        helper.onEachTick(() -> {
            double h = hauteur(helper, assembly);
            helper.assertTrue(Double.isFinite(h) && h <= 10.5, "hauteur " + h);
            if (h < 1.0) {
                touche[0] = true;
            }
            if (touche[0]) {
                plusBasEnsuite[0] = Math.min(plusBasEnsuite[0], h);
                helper.assertTrue(h < 3.0, "rebond à " + h);
            }
        });
        helper.startSequence()
                .thenIdle(260)
                .thenExecute(() -> {
                    double h = hauteur(helper, assembly);
                    helper.assertTrue(touche[0], "jamais arrivé au sol");
                    helper.assertTrue(Math.abs(h) < 0.05, "fin à " + h);
                    helper.assertTrue(plusBasEnsuite[0] > -0.6, "écrasé à " + plusBasEnsuite[0]);
                })
                .thenSucceed();
    }

    /**
     * ADR-159 D3 : un véhicule endormi ne touche pas le sol par son châssis ; les blocs qui disparaissent
     * sous ses roues le réveillent quand même, et il tombe.
     */
    /** Un joueur factice de Forge, hors de la liste des joueurs : assis, il est tické par son véhicule. */
    private static ServerPlayer figurant(GameTestHelper helper, String nom) {
        UUID uuid = UUID.nameUUIDFromBytes(("axion-vehicule:" + nom).getBytes(StandardCharsets.UTF_8));
        ServerPlayer joueur = FakePlayerFactory.get(helper.getLevel(), new GameProfile(uuid, nom));
        joueur.stopRiding();
        joueur.getPersistentData().remove(AxionEntity.REMEMBERED_SEAT);
        return joueur;
    }

    /**
     * ADR-159, tranche 3, par le vrai canal des entrées (C2S_Input, comme {@code SiegesGameTests}) : un passager qui
     * accélère n'a aucun effet, un conducteur assis sans rien commander laisse le véhicule libre ; au volant,
     * l'accélérateur le fait avancer vers son -Z ; les entrées arrêtées et le siège libéré, le frein de
     * stationnement l'arrête (D8, Q3).
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 500)
    public static void auVolantLAccelerateurLeFaitAvancerEtSansConducteurIlSArrete(GameTestHelper helper) {
        Vec3 depart = new Vec3(8.0, DESSUS_DALLE, 12.5);
        ObservateursDeTest.declarer(helper, depart);
        AxionEntity vehicule = AssembliesDeTest.poser(helper, "axion:test/vehicule", depart, IDENTITE);
        // Un nom à lui : un joueur simulé du même nom, dans un test voisin, aurait le même UUID, et Minecraft
        // déconnecterait l'un des deux.
        JoueurSimule simule = JoueurSimule.rejoindre(
                helper.getLevel(), "volant_vehicule", helper.absoluteVec(new Vec3(2.0, DESSUS_DALLE, 12.5)));
        ServerPlayer conducteur = figurant(helper, "conducteur");
        VehicleInput plein = new VehicleInput(1f, 0f, 0f, 0f, 0f, (byte) 0, 0);
        // L'entrée envoyée à chaque tick, et sa séquence ; aucune tant qu'elle est nulle.
        VehicleInput[] envoyee = {null};
        int[] sequence = {0};
        helper.onEachTick(() -> {
            simule.tick();
            int siege = vehicule.seatOf(simule.joueur());
            if (envoyee[0] != null && siege >= 0) {
                sequence[0]++;
                simule.envoyer(Fragments.split(
                        new InputMessage(sequence[0], vehicule.getId(), siege, envoyee[0]).encode(), 0).get(0));
            }
        });
        Vec3[] repere = new Vec3[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(vehicule.hasPhysicalBounds(), "le véhicule est simulé"))
                .thenIdle(30)
                .thenExecute(() -> {
                    helper.assertTrue(vehicule.reseat(conducteur, "conducteur"), "un conducteur, sans entrée");
                    helper.assertTrue(vehicule.reseat(simule.joueur(), "passager"), "le joueur, passager");
                    envoyee[0] = plein;
                    repere[0] = vehicule.position();
                })
                .thenIdle(30)
                .thenExecute(() -> {
                    helper.assertTrue(vehicule.seatInput(1).throttle() == 1f,
                            "l'accélérateur du passager est reçu : " + vehicule.seatInput(1));
                    double ecart = vehicule.position().distanceTo(repere[0]);
                    helper.assertTrue(ecart < 0.05, "D8 : un passager ne conduit pas ; déplacement " + ecart);
                    envoyee[0] = null;
                    conducteur.stopRiding();
                    simule.joueur().stopRiding();
                    helper.assertTrue(vehicule.reseat(simule.joueur(), "conducteur"), "le joueur, au volant");
                    envoyee[0] = plein;
                    repere[0] = vehicule.position();
                })
                .thenIdle(30)
                .thenExecute(() -> {
                    Vec3 parcouru = vehicule.position().subtract(repere[0]);
                    helper.assertTrue(parcouru.z < -1.0, "il avance vers son -Z : " + parcouru);
                    helper.assertTrue(Math.abs(parcouru.x) < 0.2 * -parcouru.z, "tout droit : " + parcouru);
                    envoyee[0] = null;
                    simule.joueur().stopRiding();
                    repere[0] = vehicule.position();
                })
                .thenIdle(60)
                .thenExecute(() -> {
                    double glisse = vehicule.position().distanceTo(repere[0]);
                    helper.assertTrue(glisse < 4.0, "freiné après " + glisse + " bloc(s)");
                    repere[0] = vehicule.position();
                })
                .thenIdle(20)
                .thenExecute(() -> {
                    double encore = vehicule.position().distanceTo(repere[0]);
                    helper.assertTrue(encore < 0.02, "Q3 : sans conducteur, il est arrêté ; encore " + encore);
                    simule.quitter();
                })
                .thenSucceed();
    }

    /**
     * ADR-159 D3 : les blocs retirés sous un véhicule endormi le font tomber — son châssis ne touche pas le sol, Rapier
     * ne le réveillerait pas.
     *
     * <p>« Un véhicule au repos dort » (D3), sans délai fixé : le test attend qu'il dorme, dans son délai, puis retire
     * le plancher au tick même. Toute tuile qui change à portée de ses roues le réveille, et la sienne est une section
     * 16³ que partagent les gabarits voisins du lot, où Minecraft pose une balise au chargement et à la fin de chaque
     * test : jugé à un tick fixe, il était parfois réveillé par un voisin, à quelques ticks de se rendormir.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void lesBlocsRetiresSousUnVehiculeEndormiLeFontTomber(GameTestHelper helper) {
        AxionEntity assembly = poser(helper, 0.1);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.netSleeping(), "il devrait dormir"))
                .thenExecute(() -> {
                    for (int x = 0; x < 9; x++) {
                        for (int z = 0; z < 9; z++) {
                            helper.setBlock(new BlockPos(x, 1, z), Blocks.AIR);
                        }
                    }
                })
                .thenWaitUntil(() -> helper.assertTrue(hauteur(helper, assembly) < -0.6,
                        "toujours suspendu : " + hauteur(helper, assembly)))
                .thenSucceed();
    }

    /**
     * ADR-176 D1 : un moteur à démarreur ne donne rien tant que son contact n'est pas mis ; le contact mis, le
     * démarreur tourne puis le moteur emporte le véhicule ; le contact coupé, il s'arrête. Le contact est la variable
     * que la definition nomme, écrite ici par l'API, comme la commande d'un siège l'écrirait.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 500)
    public static void adr176_UnMoteurADemarreurAttendLeContactPuisTourneEtSArrete(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity vehicule = AssembliesDeTest.poser(helper, "axion:test/vehicule_demarreur",
                new Vec3(4.5, DESSUS_DALLE + 0.6, 4.5), new float[] {0f, 0f, 0f, 1f});
        Vec3[] depart = {null};
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(vehicule.hasPhysicalBounds() && vehicule.ignitionVariable() >= 0,
                        "le véhicule est simulé, son contact est une variable"))
                .thenIdle(20)
                .thenExecute(() -> {
                    depart[0] = vehicule.position();
                    vehicule.drive(new dev.axion.api.vehicle.DriverInput(1.0, 0, 0, 0, 0, 1));
                })
                .thenIdle(60)
                .thenExecute(() -> {
                    helper.assertTrue(vehicule.position().distanceTo(depart[0]) < 0.3,
                            "plein gaz, contact coupé : il n'avance pas (" + vehicule.position().distanceTo(depart[0]) + ")");
                    helper.assertTrue(vehicule.sources().applyAsDouble("engine.running") == 0.0, "le moteur est arrêté");
                    vehicule.variables().set(vehicule.ignitionVariable(), 1.0, "test");
                })
                .thenIdle(80)
                .thenExecute(() -> {
                    helper.assertTrue(vehicule.position().distanceTo(depart[0]) > 1.0,
                            "contact mis : il roule (" + vehicule.position().distanceTo(depart[0]) + ")");
                    helper.assertTrue(vehicule.sources().applyAsDouble("engine.running") == 1.0, "le moteur tourne");
                    vehicule.variables().set(vehicule.ignitionVariable(), 0.0, "test");
                })
                .thenWaitUntil(() -> helper.assertTrue(vehicule.sources().applyAsDouble("engine.running") == 0.0,
                        "contact coupé : le moteur s'arrête"))
                .thenSucceed();
    }

    /**
     * ADR-176 D3 : l'énergie d'une definition arrive au natif (section du véhicule de {@code DEFN}) : le réservoir est
     * plein à la création, la batterie aussi, et un moteur qui tourne brûle du carburant, que le rapport du natif
     * rend en litres.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void adr176_LeNatifConnaitLEnergieDeLaDefinitionEtLaBrule(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity vehicule = AssembliesDeTest.poser(helper, "axion:test/vehicule_reservoir",
                new Vec3(4.5, DESSUS_DALLE + 0.6, 4.5), new float[] {0f, 0f, 0f, 1f});
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(vehicule.hasPhysicalBounds() && vehicule.ignitionVariable() >= 0,
                        "le véhicule est simulé"))
                .thenExecute(() -> {
                    vehicule.variables().set(vehicule.ignitionVariable(), 1.0, "test");
                    vehicule.drive(new dev.axion.api.vehicle.DriverInput(0.5, 0, 0, 0, 0, 1));
                })
                .thenWaitUntil(() -> helper.assertTrue(vehicule.vehicleReport() != null
                        && vehicule.vehicleReport().store(0) > 0f && vehicule.vehicleReport().store(0) < 40f
                        && vehicule.vehicleReport().store(vehicule.energySpec().batteryStore()) > 0.5f
                        && vehicule.vehicleReport().store(vehicule.energySpec().batteryStore()) <= 1f,
                        "le natif a brûlé du carburant sur un réservoir de 40 litres : " + vehicule.vehicleReport()))
                .thenSucceed();
    }

    /**
     * ADR-176 D2, D3 : un réservoir plein pèse sa masse à sec plus celle de son carburant — la cause {@code axion:energy}
     * du paramètre {@code mass}, d'origine « moteur », qui ne se sauvegarde pas — et cette masse est celle du corps natif.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void adr176_LeCarburantPeseSurLaMasseDeLAssembly(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity vehicule = AssembliesDeTest.poser(helper, "axion:test/vehicule_reservoir",
                new Vec3(4.5, DESSUS_DALLE + 0.6, 4.5), new float[] {0f, 0f, 0f, 1f});
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(vehicule.hasPhysicalBounds() && vehicule.parameters() != null,
                        "le véhicule est simulé"))
                .thenExecute(() -> {
                    dev.axion.entity.AssemblyParameters table = vehicule.parameters();
                    int masse = table.tuning().indexOf(dev.axion.api.assembly.Parameters.MASS);
                    helper.assertTrue(masse >= 0, "la definition déclare physics.mass");
                    helper.assertTrue(Math.abs(table.value(masse) - (340.0 + 30.0)) < 1e-6,
                            "340 kg à sec + 40 l × 0,75 : " + table.value(masse));
                    helper.assertTrue(table.applied().stream().anyMatch(a -> a.modifier().cause().equals("axion:energy")
                            && a.origin().equals(dev.axion.entity.AssemblyParameters.ENGINE) && a.active()),
                            "la cause du moteur se voit");
                    helper.assertTrue(table.modifiers().isEmpty(), "et ne se sauvegarde pas");
                    helper.assertTrue(vehicule.fuel() == 40.0 && vehicule.battery() == 1.0, "plein à la création");
                })
                .thenSucceed();
    }

    /**
     * T-345, ADR-217 D1 à D4 : un véhicule déclaré par ses chenilles ({@code vehicle.tracks}, schéma 17) naît monté sur
     * elles : posé, il tient sur ses échantillons (ses galets n'ont plus de collider) ; plein gaz, il avance ; à l'arrêt,
     * {@code steer} seul le fait pivoter sur place.
     */
    @GameTest(batch = "chenilles", template = "test/plancher_16", timeoutTicks = 400)
    public static void t345_UnVehiculeAChenillesRouleEtPivote(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity engin = AssembliesDeTest.poser(helper, "axion:test/vehicule_chenilles",
                new Vec3(8.0, DESSUS_DALLE + 1.0, 12.0), IDENTITE);
        // Le même buggy sur ses roues, mêmes nodes et même suspension : la hauteur de référence.
        AxionEntity roues = AssembliesDeTest.poser(helper, "axion:test/vehicule_assiette",
                new Vec3(3.0, DESSUS_DALLE + 1.0, 3.0), IDENTITE);
        Vec3[] depart = {null};
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(engin.hasPhysicalBounds() && roues.hasPhysicalBounds(),
                        "les engins sont simulés"))
                .thenIdle(60)
                .thenExecute(() -> {
                    double ecart = engin.getY() - roues.getY();
                    helper.assertTrue(Math.abs(ecart) < 0.1,
                            "il tient sur ses échantillons à la hauteur du buggy sur roues : écart " + ecart);
                    depart[0] = engin.position();
                    engin.drive(new dev.axion.api.vehicle.DriverInput(1.0, 0, 0, 0, 0, 1));
                })
                .thenIdle(40)
                .thenExecute(() -> {
                    double avance = engin.position().distanceTo(depart[0]);
                    helper.assertTrue(avance > 1.0, "plein gaz, il avance : " + avance + " bloc");
                    // Le frein à main : la pédale, à l'arrêt, passerait la boîte automatique en marche arrière.
                    engin.drive(new dev.axion.api.vehicle.DriverInput(0, 0, 0, 0, 1.0, 1));
                })
                .thenIdle(60)
                .thenExecute(() -> {
                    depart[0] = engin.position();
                    engin.drive(new dev.axion.api.vehicle.DriverInput(0, 0, 1.0, 0, 0, 1));
                })
                .thenIdle(40)
                .thenExecute(() -> {
                    double lacet = ForgeAxionApi.view(engin).angularVelocity().y;
                    double glisse = engin.position().distanceTo(depart[0]);
                    helper.assertTrue(Math.abs(lacet) > 0.2, "steer seul, il pivote : " + lacet + " rad/s");
                    helper.assertTrue(glisse < 0.6, "sur place : " + glisse + " bloc");
                })
                .thenSucceed();
    }

    /**
     * ADR-217 D3, D6, CAP-61 : un contrôleur pose un couple sur le barbotin d'une chenille par son nom, sans gaz
     * ni conducteur : l'engin avance, et la vue typée rend la vitesse de chaque bande, son chemin, le contact et la
     * compression de ses galets — les mêmes valeurs que les sources {@code track.<nom>.*} ; un nom inconnu est refusé.
     */
    @GameTest(batch = "chenilles", template = "test/plancher_16", timeoutTicks = 400)
    public static void adr217_UnControleurCommandeLesChenillesParLeurNom(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity engin = AssembliesDeTest.poser(helper, "axion:test/vehicule_chenilles",
                new Vec3(8.0, DESSUS_DALLE + 1.0, 12.0), IDENTITE);
        Vec3[] depart = {null};
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(engin.hasPhysicalBounds(), "l'engin est simulé"))
                .thenIdle(60)
                .thenExecute(() -> {
                    depart[0] = engin.position();
                    dev.axion.api.vehicle.VehicleControl vehicule = ForgeAxionApi.view(engin).vehicle().orElseThrow();
                    helper.assertTrue(vehicule.state().tracks().size() == 2, "deux chenilles, lues par la vue : "
                            + vehicule.state().tracks().size());
                    vehicule.attach("axion:test/chenilles");
                    // Un mod qui conduit lâche le frein de stationnement : aucune pédale, aucun volant, et seul le couple
                    // des contrôleurs mène les barbotins.
                    engin.drive(new dev.axion.api.vehicle.DriverInput(0, 0, 0, 0, 0, 1));
                })
                // Dès qu'il a avancé d'un mètre, avant d'atteindre le bord de la dalle (16 blocs) : un engin tombé n'a plus de charge.
                .thenWaitUntil(() -> helper.assertTrue(engin.position().distanceTo(depart[0]) > 1.0,
                        "le couple des contrôleurs le fait avancer, sans gaz : " + engin.position().distanceTo(depart[0])))
                .thenExecute(() -> {
                    java.util.List<dev.axion.api.vehicle.TrackView> chenilles =
                            ForgeAxionApi.view(engin).vehicle().orElseThrow().state().tracks();
                    for (dev.axion.api.vehicle.TrackView chenille : chenilles) {
                        helper.assertTrue(chenille.speed() > 0.3, chenille.name() + " : sa bande tourne, "
                                + chenille.speed() + " m/s");
                        helper.assertTrue(chenille.travel() > 0.5, chenille.name() + " : son chemin, " + chenille.travel());
                        helper.assertTrue(chenille.onGround() && chenille.load() > 1000.0,
                                chenille.name() + " : elle porte " + chenille.load() + " N");
                        helper.assertTrue(!chenille.compression().isEmpty()
                                && chenille.compression().values().stream().allMatch(c -> Math.abs(c) <= 1.0),
                                chenille.name() + " : compressions bornées " + chenille.compression());
                    }
                    // La source procédurale est la même lecture que la vue typée.
                    double source = ForgeAxionApi.view(engin).vehicle().orElseThrow().state()
                            .source("track." + chenilles.get(0).name() + ".speed");
                    helper.assertTrue(Math.abs(source - chenilles.get(0).speed()) < 0.5,
                            "la source dit " + source + ", la vue " + chenilles.get(0).speed());
                })
                .thenSucceed();
    }

    /**
     * T-342, ADR-217 D7, D8 : une charge posée par l'API pèse sur le véhicule et l'enfonce ; relâchée, il remonte. Deux
     * buggys au repos côte à côte ; l'un reçoit 340 kg, sa propre masse, sur le siège : sa suspension, qui garde la
     * raideur du véhicule à vide, double à peu près sa compression. Une masse hors de [0 ; max_mass] est refusée.
     */
    @GameTest(batch = "charge_portee", template = "test/plancher_16", timeoutTicks = 400)
    public static void t342_UneChargePoseeParLApiEnfonceLeVehicule(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity temoin = AssembliesDeTest.poser(helper, "axion:test/vehicule_charge",
                new Vec3(4.0, DESSUS_DALLE + 1.0, 8.0), IDENTITE);
        AxionEntity charge = AssembliesDeTest.poser(helper, "axion:test/vehicule_charge",
                new Vec3(12.0, DESSUS_DALLE + 1.0, 8.0), IDENTITE);
        double[] repos = new double[2];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(temoin.hasPhysicalBounds() && charge.hasPhysicalBounds(),
                        "les véhicules sont simulés"))
                .thenIdle(80)
                .thenExecute(() -> {
                    repos[0] = temoin.getY();
                    repos[1] = charge.getY();
                    dev.axion.api.assembly.Loads loads = ForgeAxionApi.view(charge).loads();
                    helper.assertTrue(loads.names().equals(java.util.List.of("caisse")), "la charge déclarée");
                    boolean refuse = false;
                    try {
                        loads.set("caisse", 341.0);
                    } catch (IllegalArgumentException attendu) {
                        refuse = true;
                    }
                    helper.assertTrue(refuse, "au-delà de max_mass, refusé");
                    loads.set("caisse", 340.0);
                    helper.assertTrue(loads.mass("caisse") == 340.0 && loads.level("caisse") == 1.0,
                            "la masse tenue se relit");
                })
                .thenIdle(80)
                .thenExecute(() -> {
                    double temoinDescend = repos[0] - temoin.getY();
                    double descend = repos[1] - charge.getY();
                    helper.assertTrue(Math.abs(temoinDescend) < 0.005, "le témoin ne bouge pas : " + temoinDescend);
                    helper.assertTrue(descend > 0.03, "chargé de sa masse, il s'enfonce : " + descend + " bloc");
                    ForgeAxionApi.view(charge).loads().release("caisse");
                })
                .thenIdle(80)
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(repos[1] - charge.getY()) < 0.01,
                            "relâché, il remonte : " + (repos[1] - charge.getY()));
                    // La masse pleine est un paramètre : réglée au double, la même masse est un demi-niveau, et une
                    // masse que la fiche refusait passe.
                    charge.parameters().modify(new dev.axion.api.assembly.Modifier("essai:benne",
                            "load.caisse.max_mass", dev.axion.api.assembly.Modifier.Operation.ADD, 340.0),
                            dev.axion.entity.AssemblyParameters.API);
                    dev.axion.api.assembly.Loads loads = ForgeAxionApi.view(charge).loads();
                    helper.assertTrue(loads.maxMass("caisse") == 680.0, "max_mass réglée : " + loads.maxMass("caisse"));
                    loads.set("caisse", 340.0);
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    dev.axion.api.assembly.Assembly vue = ForgeAxionApi.view(charge);
                    helper.assertTrue(vue.source("load.caisse.mass") == 340.0,
                            "source load.caisse.mass : " + vue.source("load.caisse.mass"));
                    helper.assertTrue(Math.abs(vue.source("load.caisse.level") - 0.5) < 1e-6,
                            "source load.caisse.level : " + vue.source("load.caisse.level"));
                    helper.assertTrue(java.util.Arrays.equals(charge.announcedLoadMasses(), new float[] {340f}),
                            "la masse annoncée aux clients : " + java.util.Arrays.toString(charge.announcedLoadMasses()));
                })
                .thenSucceed();
    }

    /**
     * CAP-34, ADR-167 D6, ADR-176 D2 : la masse réglée et le carburant pèsent sur le corps que la physique meut, même
     * pour une assembly d'un seul corps. Trois véhicules en l'air reçoivent la même impulsion : le témoin, le même chargé
     * de sa propre masse, qui part deux fois moins vite, et celui au réservoir plein — 370 kg au lieu de 340.
     *
     * <p>Dans son lot : ajouté au lot par défaut, il en redécoupait les lots de 100.
     */
    @GameTest(batch = "masse_reglee", template = "test/plancher_16", timeoutTicks = 200)
    public static void cap34_LaMasseRegleeEtLeCarburantPesentSurLeCorps(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity temoin = AssembliesDeTest.poser(helper, "axion:test/vehicule",
                new Vec3(3.0, DESSUS_DALLE + 6.0, 8.0), IDENTITE);
        AxionEntity charge = AssembliesDeTest.poser(helper, "axion:test/vehicule",
                new Vec3(8.0, DESSUS_DALLE + 6.0, 8.0), IDENTITE);
        AxionEntity plein = AssembliesDeTest.poser(helper, "axion:test/vehicule_reservoir",
                new Vec3(13.0, DESSUS_DALLE + 6.0, 8.0), IDENTITE);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(temoin.hasPhysicalBounds() && charge.hasPhysicalBounds()
                        && plein.hasPhysicalBounds() && charge.parameters() != null, "les véhicules sont simulés"))
                .thenExecute(() -> {
                    charge.parameters().modify(new dev.axion.api.assembly.Modifier("essai:lest",
                            dev.axion.api.assembly.Parameters.MASS, dev.axion.api.assembly.Modifier.Operation.ADD,
                            340.0), dev.axion.entity.AssemblyParameters.API);
                })
                // Le réglage part au pas physique suivant : l'impulsion vient après lui.
                .thenIdle(3)
                .thenExecute(() -> {
                    for (AxionEntity vehicule : new AxionEntity[] {temoin, charge, plein}) {
                        ForgeAxionApi.view(vehicule).applyImpulse(new Vec3(0.0, 0.0, 1000.0), null);
                    }
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    double libre = ForgeAxionApi.view(temoin).linearVelocity().z;
                    double lourd = ForgeAxionApi.view(charge).linearVelocity().z;
                    double carburant = ForgeAxionApi.view(plein).linearVelocity().z;
                    helper.assertTrue(libre > 2.0, "le témoin part : " + libre + " m/s");
                    helper.assertTrue(Math.abs(lourd / libre - 0.5) < 0.01,
                            "chargé de sa masse, deux fois moins vite : " + lourd + " m/s contre " + libre);
                    helper.assertTrue(Math.abs(carburant / libre - 340.0 / 370.0) < 0.01,
                            "30 kg de carburant : " + carburant + " m/s contre " + libre);
                })
                .thenSucceed();
    }

    /**
     * ADR-176 D3 : le plein par l'API ({@code Assembly.energy().refuel}) et par l'action de contenu {@code refuel} : plein,
     * un réservoir n'accepte rien ; après avoir brûlé, il se remplit jusqu'à sa capacité, et le natif reçoit le plein
     * sans qu'on touche au véhicule.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 500)
    public static void adr176_LeCarburantSeVerseParLAPiEtParUneAction(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity vehicule = AssembliesDeTest.poser(helper, "axion:test/vehicule_reservoir",
                new Vec3(4.5, DESSUS_DALLE + 0.6, 4.5), new float[] {0f, 0f, 0f, 1f});
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(vehicule.hasPhysicalBounds() && vehicule.ignitionVariable() >= 0,
                        "le véhicule est simulé"))
                .thenExecute(() -> {
                    helper.assertTrue(vehicule.refuel(10.0) == 0.0, "plein, il n'accepte rien");
                    helper.assertTrue(vehicule.fuel() == 40.0, "toujours 40 l");
                    vehicule.variables().set(vehicule.ignitionVariable(), 1.0, "test");
                    vehicule.drive(new dev.axion.api.vehicle.DriverInput(0.5, 0, 0, 0, 0, 1));
                })
                .thenWaitUntil(() -> helper.assertTrue(vehicule.fuel() < 39.9995, "il a brûlé : " + vehicule.fuel()))
                .thenExecute(() -> {
                    double manque = 40.0 - vehicule.fuel();
                    double entre = vehicule.refuel(100.0);
                    helper.assertTrue(Math.abs(entre - manque) < 1e-9, "il n'entre que ce qui manque : " + entre);
                    helper.assertTrue(vehicule.fuel() == 40.0, "plein : " + vehicule.fuel());
                    helper.assertTrue(vehicule.refuel(0.0) == 0.0, "zéro litre, zéro entré");
                })
                .thenWaitUntil(() -> helper.assertTrue(vehicule.vehicleReport() != null
                        && vehicule.vehicleReport().store(0) > 39.99f,
                        "le natif a reçu le plein : " + vehicule.vehicleReport()))
                .thenExecute(() -> {
                    // L'action de contenu verse comme l'API.
                    java.util.List<dev.axion.definition.Seating.NodeAction> plein = java.util.List.of(
                            dev.axion.definition.Seating.NodeAction.refuel(7.0));
                    double avant = vehicule.fuel();
                    helper.assertTrue(avant > 39.0, "il a un peu brûlé depuis : " + avant);
                    vehicule.runActions(plein, "test");
                    helper.assertTrue(vehicule.fuel() == 40.0, "le plein de l'action : " + vehicule.fuel());
                })
                .thenSucceed();
    }

    /** ADR-176 D3 : {@code /axion energy} voit l'énergie, verse sans dépasser la capacité, et pose la batterie. */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void adr176_LaCommandeEnergyVoitVerseEtPose(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity vehicule = AssembliesDeTest.poser(helper, "axion:test/vehicule_reservoir",
                new Vec3(4.5, DESSUS_DALLE + 0.6, 4.5), new float[] {0f, 0f, 0f, 1f});
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(vehicule.hasPhysicalBounds() && vehicule.ignitionVariable() >= 0,
                        "le véhicule est simulé"))
                .thenExecute(() -> {
                    net.minecraft.server.MinecraftServer serveur = helper.getLevel().getServer();
                    String cible = "axion energy " + vehicule.getUUID();
                    String vu = String.join(" | ", ParametresGameTests.commande(serveur, cible));
                    helper.assertTrue(vu.contains("carburant : 40.000 / 40.000 l (100.0 %)")
                            && vu.contains("masse du carburant : 30.00 kg") && vu.contains("batterie : 1.000 / 1.000"),
                            "ce que la commande voit : " + vu);
                    String pose = String.join(" | ", ParametresGameTests.commande(serveur, cible + " battery 0.25"));
                    helper.assertTrue(vehicule.battery() == 0.25 && pose.contains("batterie : 0.250 / 1.000"),
                            "la batterie posée : " + vehicule.battery() + " ; " + pose);
                    String verse = String.join(" | ", ParametresGameTests.commande(serveur, cible + " refuel 100"));
                    helper.assertTrue(vehicule.fuel() == 40.0 && verse.contains("40.000 / 40.000 l"),
                            "jamais plus que la capacité : " + vehicule.fuel() + " ; " + verse);
                    vehicule.discard();
                })
                .thenSucceed();
    }

    /**
     * ADR-176, « Ensemble » (grille d'ADR-160 D7) : deux véhicules à réservoir attelés ne se partagent rien. Celui qui
     * tire brûle son carburant ; celui qui est tiré, contact coupé, garde le sien au litre près ; chacun pèse sa masse à
     * sec plus son propre carburant, et le plein de l'un ne touche pas l'autre.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 400)
    public static void adr176_DeuxReservoirsAttelesNeSePartagentRien(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 9.0));
        AxionEntity tracteur = AssembliesDeTest.poser(helper, "axion:test/vehicule_reservoir_attelage",
                new Vec3(8.0, DESSUS_DALLE + 0.6, 8.0), IDENTITE);
        AxionEntity tire = AssembliesDeTest.poser(helper, "axion:test/vehicule_reservoir_attelage",
                new Vec3(8.0, DESSUS_DALLE + 0.6, 13.0), IDENTITE);
        Vec3[] departs = {null, null};
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(tracteur.hasPhysicalBounds() && tire.hasPhysicalBounds()
                        && tracteur.ignitionVariable() >= 0 && tracteur.parameters() != null && tire.parameters() != null,
                        "les deux véhicules sont simulés"))
                .thenIdle(20)
                .thenExecute(() -> {
                    dev.axion.api.attach.AttachResult corde = ForgeAxionApi.view(tracteur).attachments().attach(
                            "attelage", ForgeAxionApi.view(tire), "attelage", "rope");
                    helper.assertTrue(corde.attached(), "la corde : " + corde.message());
                    departs[0] = tracteur.position();
                    departs[1] = tire.position();
                    // Sans conducteur le frein de stationnement reste serré : une entrée neutre le relâche.
                    tire.drive(dev.axion.api.vehicle.DriverInput.NONE);
                    tracteur.variables().set(tracteur.ignitionVariable(), 1.0, "test");
                    tracteur.drive(new dev.axion.api.vehicle.DriverInput(0.5, 0, 0, 0, 0, 1));
                })
                .thenWaitUntil(() -> helper.assertTrue(tracteur.fuel() < 39.9995
                        && tire.position().distanceTo(departs[1]) > 0.5,
                        "le premier brûle et tire le second : " + tracteur.fuel() + " l, "
                                + tire.position().distanceTo(departs[1]) + " bloc(s)"))
                .thenExecute(() -> {
                    tracteur.drive(new dev.axion.api.vehicle.DriverInput(0, 1.0, 0, 0, 0, 1));
                    helper.assertTrue(tire.fuel() == 40.0, "le tiré n'a rien brûlé : " + tire.fuel());
                    helper.assertTrue(masse(tire) == 370.0, "340 kg à sec + ses 40 l × 0,75 : " + masse(tire));
                    helper.assertTrue(masse(tracteur) > 369.5 && masse(tracteur) <= 370.0,
                            "le sien, au cran près : " + masse(tracteur));
                    helper.assertTrue(tire.refuel(5.0) == 0.0, "le tiré est plein");
                    double entre = tracteur.refuel(100.0);
                    helper.assertTrue(entre > 0.0 && tracteur.fuel() == 40.0 && tire.fuel() == 40.0,
                            "le plein du premier n'en prend rien au second : " + entre);
                    tracteur.discard();
                    tire.discard();
                })
                .thenSucceed();
    }

    /**
     * ADR-182 D1, D2 : une réserve typée refuse un autre type, comme un versement sans type et {@code refuel(litres)} ; son
     * débit borne ce qui entre sur un tick, quel que soit le nombre de versements et leur origine ; le véhicule pèse la
     * somme de ses réserves, et le natif brûle la réserve que le moteur nomme.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void adr182_UnPleinDUnAutreTypeEstRefuseEtLeDebitEstBorne(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity vehicule = AssembliesDeTest.poser(helper, "axion:test/vehicule_energies",
                new Vec3(4.5, DESSUS_DALLE + 0.6, 4.5), IDENTITE);
        net.minecraft.resources.ResourceLocation gazole = new net.minecraft.resources.ResourceLocation("axion", "diesel");
        net.minecraft.resources.ResourceLocation eau = new net.minecraft.resources.ResourceLocation("axion", "water");
        java.util.List<dev.axion.definition.Seating.NodeAction> action =
                java.util.List.of(dev.axion.definition.Seating.NodeAction.fill(null, "axion:water", 5.0));
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(vehicule.hasPhysicalBounds() && vehicule.ignitionVariable() >= 0
                        && vehicule.parameters() != null, "le véhicule est simulé"))
                .thenExecute(() -> {
                    dev.axion.api.assembly.Energy energie = ForgeAxionApi.view(vehicule).energy();
                    helper.assertTrue(energie.stores().stream().map(dev.axion.api.assembly.EnergyStore::name).toList()
                            .equals(java.util.List.of("gazole", "eau", "battery")), "les réserves de la definition");
                    dev.axion.api.assembly.EnergyStore reservoir = energie.store("gazole").orElseThrow();
                    dev.axion.api.assembly.EnergyStore citerne = energie.store("eau").orElseThrow();
                    helper.assertTrue(reservoir.carrier().orElseThrow().equals(gazole) && reservoir.amount() == 40.0
                            && citerne.amount() == 100.0, "pleines à la création");
                    reservoir.set(10.0);
                    citerne.set(0.0);
                    helper.assertTrue(reservoir.fill(new net.minecraft.resources.ResourceLocation("axion", "petrol"), 5.0)
                            == 0.0, "un autre type n'entre pas");
                    helper.assertTrue(reservoir.fill(null, 5.0) == 0.0 && vehicule.refuel(5.0) == 0.0,
                            "ni sans type, ni par refuel(litres)");
                    helper.assertTrue(reservoir.fill(gazole, 5.0) == 5.0 && energie.fuel() == 15.0,
                            "le bon type entre : " + reservoir.amount());
                    helper.assertTrue(citerne.fill(eau, 50.0) == 1.0, "20 par seconde : 1 sur un tick");
                    helper.assertTrue(citerne.fill(eau, 50.0) == 0.0, "le débit du tick est pris");
                    vehicule.runActions(action, "test");
                    helper.assertTrue(citerne.amount() == 1.0, "l'action de contenu aussi : " + citerne.amount());
                })
                .thenIdle(1)
                .thenExecute(() -> {
                    vehicule.runActions(action, "test");
                    helper.assertTrue(vehicule.storeAmount(1) == 2.0,
                            "au tick suivant, l'action verse un tick de débit : " + vehicule.storeAmount(1));
                    // 340 kg à sec, 15 l de gazole à 0,75 et 2 d'eau à 1 kg, chacun au cran de 1/255 de sa capacité.
                    helper.assertTrue(Math.abs(masse(vehicule) - (340.0 + 11.25 + 2.0)) < 0.25,
                            "la masse suit les réserves : " + masse(vehicule));
                    vehicule.variables().set(vehicule.ignitionVariable(), 1.0, "test");
                    vehicule.drive(new dev.axion.api.vehicle.DriverInput(0.5, 0, 0, 0, 0, 1));
                })
                .thenWaitUntil(() -> helper.assertTrue(vehicule.fuel() < 14.9995 && vehicule.fuel() > 14.9
                        && vehicule.storeAmount(1) == 2.0,
                        "le natif brûle le gazole reçu, pas l'eau : " + vehicule.fuel() + " ; " + vehicule.storeAmount(1)))
                .thenSucceed();
    }

    /**
     * ADR-182 D1, D2, Q5 : une remorque citerne, sans moteur, pèse ce qu'elle porte ; {@code /axion energy} la liste, verse
     * un type qu'elle accepte, au débit déclaré, et refuse le reste.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void adr182_UneRemorqueCiterneSansMoteurPeseSonContenu(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity remorque = AssembliesDeTest.poser(helper, "axion:test/remorque_citerne",
                new Vec3(4.5, DESSUS_DALLE + 0.6, 4.5), IDENTITE);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(remorque.hasPhysicalBounds() && remorque.parameters() != null,
                        "la remorque est simulée"))
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(masse(remorque) - 300.0) < 1e-6,
                            "100 kg à vide et 200 d'eau : " + masse(remorque));
                    ForgeAxionApi.view(remorque).energy().store("citerne").orElseThrow().set(0.0);
                    helper.assertTrue(Math.abs(masse(remorque) - 100.0) < 1e-6, "vide : " + masse(remorque));
                    net.minecraft.server.MinecraftServer serveur = helper.getLevel().getServer();
                    String cible = "axion energy " + remorque.getUUID();
                    String vu = String.join(" | ", ParametresGameTests.commande(serveur, cible));
                    helper.assertTrue(vu.contains("citerne (axion:water, 5.0000 par seconde au plus) : 0.000 / 200.000"),
                            "ce que la commande voit : " + vu);
                    String sansType = String.join(" | ", ParametresGameTests.commande(serveur, cible + " refuel 3"));
                    helper.assertTrue(sansType.contains("indiquer le type"), "sans type : " + sansType);
                    String autre = String.join(" | ",
                            ParametresGameTests.commande(serveur, cible + " refuel 3 axion:diesel"));
                    helper.assertTrue(autre.contains("aucune réserve"), "un autre type : " + autre);
                    helper.assertTrue(remorque.storeAmount(0) == 0.0, "rien n'est entré : " + remorque.storeAmount(0));
                    String eau = String.join(" | ",
                            ParametresGameTests.commande(serveur, cible + " refuel 3 axion:water"));
                    helper.assertTrue(remorque.storeAmount(0) == 0.25 && eau.contains("0.250 / 200.000"),
                            "au débit du tick : " + remorque.storeAmount(0) + " ; " + eau);
                    remorque.discard();
                })
                .thenSucceed();
    }

    /**
     * ADR-182 D3 : un véhicule sans moteur à combustion roule sur sa batterie quand sa variable autorise le moteur, la
     * récupération la remplit au lever de pied, et le moteur coupé ne donne ni ne prend rien. La source
     * {@code motor.<nom>.power} et la commande le disent.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 600)
    public static void adr182_LeVehiculeElectriqueRouleSurSaBatterieEtRecupere(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 9.0));
        AxionEntity vehicule = AssembliesDeTest.poser(helper, "axion:test/vehicule_electrique",
                new Vec3(8.0, DESSUS_DALLE + 0.6, 13.0), IDENTITE);
        Vec3[] depart = {null};
        double[] contenu = {0.0};
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(vehicule.hasPhysicalBounds() && vehicule.motorVariables().size() == 1
                        && vehicule.variables() != null, "le véhicule est simulé"))
                .thenIdle(20)
                .thenExecute(() -> {
                    helper.assertTrue(vehicule.ignitionVariable() < 0, "pas de démarreur : pas de contact de moteur");
                    depart[0] = vehicule.position();
                    vehicule.variables().set(vehicule.motorVariables().get(0), 1.0, "test");
                    vehicule.drive(new dev.axion.api.vehicle.DriverInput(0.6, 0, 0, 0, 0, 1));
                })
                .thenWaitUntil(() -> helper.assertTrue(vehicule.vehicleReport() != null
                        && vehicule.vehicleReport().motors().power(0) > 0f
                        && vehicule.vehicleReport().motors().rpm(0) > 100f
                        && vehicule.storeAmount(0) < 1.9999 && vehicule.position().distanceTo(depart[0]) > 2.0,
                        "il roule sur sa batterie : " + vehicule.storeAmount(0) + " kWh, "
                                + vehicule.vehicleReport()))
                .thenExecute(() -> {
                    helper.assertTrue(vehicule.vehicleReport().rpm() == 0f, "aucun moteur à combustion");
                    double puissance = ForgeAxionApi.view(vehicule).source("motor.arriere.power");
                    helper.assertTrue(puissance > 0.0, "la source dit la puissance : " + puissance);
                    String vu = String.join(" | ", ParametresGameTests.commande(helper.getLevel().getServer(),
                            "axion energy " + vehicule.getUUID()));
                    helper.assertTrue(vu.contains("traction (axion:electricity") && vu.contains("tirée par le moteur arriere"),
                            "ce que la commande voit : " + vu);
                    // La batterie à moitié : de la place pour récupérer.
                    vehicule.setStore(0, 1.0);
                    contenu[0] = 1.0;
                    vehicule.drive(dev.axion.api.vehicle.DriverInput.NONE);
                })
                .thenWaitUntil(() -> helper.assertTrue(vehicule.vehicleReport().motors().power(0) < 0f
                        && vehicule.storeAmount(0) > contenu[0],
                        "il récupère : " + vehicule.storeAmount(0) + " kWh, " + vehicule.vehicleReport()))
                .thenExecute(() -> {
                    vehicule.variables().set(vehicule.motorVariables().get(0), 0.0, "test");
                    vehicule.drive(new dev.axion.api.vehicle.DriverInput(0.6, 0, 0, 0, 0, 1));
                })
                .thenIdle(5)
                .thenExecute(() -> contenu[0] = vehicule.storeAmount(0))
                .thenIdle(10)
                .thenExecute(() -> {
                    helper.assertTrue(vehicule.vehicleReport().motors().power(0) == 0f
                            && vehicule.storeAmount(0) == contenu[0],
                            "coupé, il ne donne ni ne prend : " + vehicule.storeAmount(0));
                    vehicule.discard();
                })
                .thenSucceed();
    }

    /**
     * ADR-182 D4 : sous son seuil, le prolongateur démarre et charge la batterie en brûlant son carburant, sans entraîner
     * les roues, puis s'arrête au seuil haut ; le paramètre {@code motor.<nom>.torque} à zéro coupe le moteur électrique,
     * et sa cause retirée le rend.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 600)
    public static void adr182_LeProlongateurChargeLaBatterieEtUnParametreCoupeLeMoteur(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 9.0));
        AxionEntity vehicule = AssembliesDeTest.poser(helper, "axion:test/vehicule_hybride",
                new Vec3(8.0, DESSUS_DALLE + 0.6, 13.0), IDENTITE);
        Vec3[] depart = {null};
        double[] carburant = {0.0};
        String couple = dev.axion.api.assembly.Parameters.motorTorque("arriere");
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(vehicule.hasPhysicalBounds() && vehicule.parameters() != null
                        && vehicule.variables() != null && vehicule.motorVariables().size() == 1,
                        "le véhicule est simulé"))
                .thenIdle(20)
                .thenExecute(() -> {
                    vehicule.setStore(0, 0.005);
                    carburant[0] = vehicule.storeAmount(1);
                    depart[0] = vehicule.position();
                    // Un coup de frein le réveille ; le prolongateur le tient éveillé tant qu'il charge.
                    vehicule.drive(new dev.axion.api.vehicle.DriverInput(0, 1.0, 0, 0, 0, 1));
                })
                .thenIdle(2)
                .thenExecute(() -> vehicule.drive(dev.axion.api.vehicle.DriverInput.NONE))
                .thenWaitUntil(() -> helper.assertTrue(vehicule.vehicleReport() != null
                        && (vehicule.vehicleReport().flags() & dev.axion.physics.VehicleReport.RUNNING) != 0
                        && vehicule.storeAmount(0) > 0.008 && vehicule.storeAmount(1) < carburant[0],
                        "le prolongateur charge : " + vehicule.storeAmount(0) + " kWh, " + vehicule.vehicleReport()))
                .thenWaitUntil(() -> helper.assertTrue(
                        (vehicule.vehicleReport().flags() & dev.axion.physics.VehicleReport.RUNNING) == 0
                                && vehicule.storeAmount(0) >= 0.025,
                        "il s'arrête au seuil haut : " + vehicule.storeAmount(0) + " kWh, " + vehicule.vehicleReport()))
                .thenExecute(() -> {
                    helper.assertTrue(vehicule.storeAmount(0) < 0.03, "pas bien au-delà : " + vehicule.storeAmount(0));
                    helper.assertTrue(vehicule.position().distanceTo(depart[0]) < 0.3,
                            "les roues ne sont pas entraînées : " + vehicule.position().distanceTo(depart[0]));
                    ForgeAxionApi.view(vehicule).parameters().modify(new dev.axion.api.assembly.Modifier("essai:coupe",
                            couple, dev.axion.api.assembly.Modifier.Operation.MULTIPLY_TOTAL, -1.0));
                    vehicule.variables().set(vehicule.motorVariables().get(0), 1.0, "test");
                    depart[0] = vehicule.position();
                    vehicule.drive(new dev.axion.api.vehicle.DriverInput(0.8, 0, 0, 0, 0, 1));
                })
                .thenIdle(20)
                .thenExecute(() -> {
                    helper.assertTrue(vehicule.position().distanceTo(depart[0]) < 0.3
                            && vehicule.vehicleReport().motors().power(0) == 0f,
                            "coupé par son paramètre : " + vehicule.position().distanceTo(depart[0]) + " bloc(s), "
                                    + vehicule.vehicleReport());
                    ForgeAxionApi.view(vehicule).parameters().remove("essai:coupe");
                })
                .thenWaitUntil(() -> helper.assertTrue(vehicule.position().distanceTo(depart[0]) > 1.0,
                        "rendu, il avance : " + vehicule.position().distanceTo(depart[0])))
                .thenExecute(vehicule::discard)
                .thenSucceed();
    }

    /**
     * ADR-182 D2 : un véhicule endormi qu'on recharge le montre aux joueurs sans se réveiller — la jauge d'une voiture
     * garée à la borne monte. La batterie n'a pas de masse : rien ne le réveille.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void adr182_UnPleinALArretSeVoitSansReveillerLeVehicule(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity vehicule = AssembliesDeTest.poser(helper, "axion:test/vehicule_energies",
                new Vec3(4.5, DESSUS_DALLE + 0.6, 4.5), IDENTITE);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(vehicule.netState() != null && vehicule.netState().sleeping()
                        && vehicule.netState().vehicle().storeRatio(2) > 0.99f, "garé, endormi, batterie pleine"))
                .thenIdle(10)
                .thenExecute(() -> vehicule.setStore(2, 0.25))
                .thenIdle(5)
                .thenExecute(() -> helper.assertTrue(vehicule.netState().sleeping()
                        && Math.abs(vehicule.netState().vehicle().storeRatio(2) - 0.25f) < 0.01f,
                        "endormi, la jauge suit : " + vehicule.netState().vehicle().storeRatio(2) + ", dort "
                                + vehicule.netState().sleeping()))
                .thenSucceed();
    }

    /**
     * ADR-158 D3 : au serveur, un passager qui n'est pas un joueur tourne avec le véhicule qui tourne, comme dans un
     * bateau ; les joueurs, eux, tournent chez eux.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 300)
    public static void unCochonAssisTourneAvecLeVehicule(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 9.0));
        AxionEntity vehicule = AssembliesDeTest.poser(helper, "axion:test/vehicule",
                new Vec3(8.0, DESSUS_DALLE + 0.6, 12.0), IDENTITE);
        net.minecraft.world.entity.animal.Pig cochon =
                net.minecraft.world.entity.EntityType.PIG.create(helper.getLevel());
        // Au départ de la conduite : le regard du cochon, l'avant du siège, le corps du cochon.
        float[] depart = {0f, 0f, 0f};
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(vehicule.hasPhysicalBounds() && vehicule.seatingKnown(),
                        "le véhicule est simulé"))
                .thenExecute(() -> {
                    cochon.setNoAi(true);
                    helper.getLevel().addFreshEntity(cochon);
                    cochon.moveTo(vehicule.getX(), vehicule.getY() + 1.0, vehicule.getZ(), 30f, 0f);
                    helper.assertTrue(vehicule.reseat(cochon, "passager"),
                            "le cochon est assis à la place du passager");
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    depart[0] = cochon.getYRot();
                    depart[1] = lacet(vehicule);
                    depart[2] = cochon.yBodyRot;
                    vehicule.drive(new dev.axion.api.vehicle.DriverInput(0.5, 0, 1.0, 0, 0, 1));
                })
                .thenWaitUntil(() -> helper.assertTrue(
                        Math.abs(net.minecraft.util.Mth.wrapDegrees(lacet(vehicule) - depart[1])) > 25f,
                        "le véhicule tourne : " + lacet(vehicule) + " contre " + depart[1]))
                .thenExecute(() -> {
                    float vehiculeA = net.minecraft.util.Mth.wrapDegrees(lacet(vehicule) - depart[1]);
                    float cochonA = net.minecraft.util.Mth.wrapDegrees(cochon.getYRot() - depart[0]);
                    helper.assertTrue(Math.abs(net.minecraft.util.Mth.wrapDegrees(vehiculeA - cochonA)) < 8f,
                            "le cochon tourne avec lui : " + cochonA + " degrés contre " + vehiculeA);
                    float corpsA = net.minecraft.util.Mth.wrapDegrees(cochon.yBodyRot - depart[2]);
                    helper.assertTrue(Math.abs(net.minecraft.util.Mth.wrapDegrees(vehiculeA - corpsA)) < 8f,
                            "son corps aussi : " + corpsA + " degrés contre " + vehiculeA);
                    vehicule.discard();
                    cochon.discard();
                })
                .thenSucceed();
    }

    /** {@return le lacet de Minecraft, en degrés, de l'avant du siège conducteur} */
    private static float lacet(AxionEntity vehicule) {
        dev.axion.seat.SeatPlacement.Pose siege = vehicule.seatPose(0);
        org.joml.Quaternionf q = new org.joml.Quaternionf(siege.rotation()[0], siege.rotation()[1],
                siege.rotation()[2], siege.rotation()[3]);
        org.joml.Vector3f avant = q.transform(new org.joml.Vector3f(0f, 0f, -1f));
        return (float) Math.toDegrees(Math.atan2(-avant.x, avant.z));
    }

    private static double masse(AxionEntity vehicule) {
        dev.axion.entity.AssemblyParameters table = vehicule.parameters();
        return table.value(table.tuning().indexOf(dev.axion.api.assembly.Parameters.MASS));
    }

    /**
     * ADR-176 D4 : le profil de pneu d'une roue arrive au natif ({@code wear.rate} de {@code axion:tire/test/usable}) : plein
     * gaz de l'arrêt, les roues motrices patinent et s'usent, plus que les roues avant, qui roulent ; le rapport du natif
     * en porte l'usure.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void adr176_LePneuQuiPatineSUse(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity vehicule = AssembliesDeTest.poser(helper, "axion:test/vehicule_pneus",
                new Vec3(4.5, DESSUS_DALLE + 0.6, 4.5), new float[] {0f, 0f, 0f, 1f});
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(vehicule.hasPhysicalBounds() && vehicule.wheelNodes().size() == 4,
                        "le véhicule est simulé"))
                .thenExecute(() -> vehicule.drive(new dev.axion.api.vehicle.DriverInput(1.0, 0, 0, 0, 0, 1)))
                .thenWaitUntil(() -> helper.assertTrue(vehicule.wheelWear(2) > 0.001f && vehicule.wheelWear(3) > 0.001f,
                        "les roues motrices s'usent : " + vehicule.wheelWear(2) + ", " + vehicule.wheelWear(3)))
                .thenExecute(() -> {
                    helper.assertTrue(vehicule.wheelWear(2) > vehicule.wheelWear(0),
                            "plus que les roues avant, qui roulent : " + vehicule.wheelWear(2) + " contre "
                                    + vehicule.wheelWear(0));
                    helper.assertTrue(vehicule.wheelWear(2) <= 1f, "bornée à 1");
                    vehicule.drive(dev.axion.api.vehicle.DriverInput.NONE);
                })
                .thenSucceed();
    }

    /**
     * ADR-176 D4 : un pneu usé se change — par l'API ({@code setWear}), par l'action de contenu {@code set_wear} et par
     * {@code /axion wear} —, et le natif reçoit le changement sans que le véhicule soit réveillé.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 600)
    public static void adr176_UnPneuUseSeChangeParLAPiLActionEtLaCommande(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity vehicule = AssembliesDeTest.poser(helper, "axion:test/vehicule_pneus",
                new Vec3(4.5, DESSUS_DALLE + 0.6, 4.5), new float[] {0f, 0f, 0f, 1f});
        dev.axion.api.assembly.Assembly api = dev.axion.api.AxionApi.get().assemblies().byEntity(vehicule).orElseThrow();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(vehicule.hasPhysicalBounds() && vehicule.wheelNodes().size() == 4,
                        "le véhicule est simulé"))
                .thenExecute(() -> vehicule.drive(new dev.axion.api.vehicle.DriverInput(1.0, 0, 0, 0, 0, 1)))
                .thenWaitUntil(() -> helper.assertTrue(vehicule.wheelWear(2) > 0.05f,
                        "le pneu arrière gauche s'est usé : " + vehicule.wheelWear(2)))
                .thenExecute(() -> {
                    vehicule.drive(dev.axion.api.vehicle.DriverInput.NONE);
                    // 1. L'API : un pneu neuf.
                    api.vehicle().orElseThrow().setWear("roue_arriere_gauche", 0.0);
                    helper.assertTrue(vehicule.wheelWear(2) == 0f, "l'API a changé le pneu : " + vehicule.wheelWear(2));
                    helper.assertTrue(api.vehicle().orElseThrow().state().wheels().get(2).wear() == 0.0,
                            "et la vue de l'API le dit");
                    try {
                        api.vehicle().orElseThrow().setWear("roue_inconnue", 0.5);
                        helper.fail("une roue inconnue doit être refusée");
                    } catch (IllegalArgumentException attendu) {
                        // refusée, nommée
                    }
                    // 2. L'action de contenu, sur toutes les roues.
                    vehicule.runActions(java.util.List.of(dev.axion.definition.Seating.NodeAction.setWear(null, 0.5)),
                            "test");
                    for (int roue = 0; roue < 4; roue++) {
                        helper.assertTrue(vehicule.wheelWear(roue) == 0.5f, "l'action pose 0,5 sur la roue " + roue);
                    }
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    // Le natif a reçu le changement : il repart des 0,5 — le véhicule roule encore sur son élan, l'usure a
                    // pu monter depuis, jamais redescendre ni revenir à l'usure d'avant.
                    helper.assertTrue(vehicule.wheelWear(2) >= 0.5f - 0.01f,
                            "le natif tient au moins les 0,5 : " + vehicule.wheelWear(2));
                    // 3. La commande d'administration.
                    var serveur = helper.getLevel().getServer();
                    serveur.getCommands().performPrefixedCommand(serveur.createCommandSourceStack(),
                            "axion wear " + vehicule.getUUID() + " reset");
                    helper.assertTrue(vehicule.wheelWear(0) == 0f && vehicule.wheelWear(3) == 0f,
                            "/axion wear reset : des pneus neufs : " + vehicule.wheelWear(0));
                    serveur.getCommands().performPrefixedCommand(serveur.createCommandSourceStack(),
                            "axion wear " + vehicule.getUUID() + " set roue_avant_droite 0.75");
                    helper.assertTrue(Math.abs(vehicule.wheelWear(1) - 0.75f) < 1e-6f,
                            "/axion wear set : " + vehicule.wheelWear(1));
                })
                .thenSucceed();
    }

    /**
     * ADR-181 : sur la glace tassée, chaque roue dit le matériau qu'elle touche, à l'API et par la commande des pneus,
     * avec la route sèche ; un véhicule en l'air n'en dit aucun.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 300)
    public static void adr181_ChaqueRoueDitLeMateriauQuElleTouche(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        for (int x = 0; x <= 8; x++) {
            for (int z = 0; z <= 8; z++) {
                helper.setBlock(new BlockPos(x, (int) DESSUS_DALLE - 1, z), Blocks.PACKED_ICE);
            }
        }
        AxionEntity pose = AssembliesDeTest.poser(helper, "axion:test/vehicule",
                new Vec3(4.5, DESSUS_DALLE + 0.6, 4.5), IDENTITE);
        AxionEntity enLAir = AssembliesDeTest.poser(helper, "axion:test/vehicule",
                new Vec3(4.5, DESSUS_DALLE + 8.0, 4.5), IDENTITE);
        var glace = java.util.Optional.of(new net.minecraft.resources.ResourceLocation("axion", "ice"));
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(enLAir.hasPhysicalBounds() && enLAir.vehicleSnapshot() != null,
                        "le véhicule en l'air est simulé"))
                .thenExecute(() -> {
                    var roues = enLAir.vehicleSnapshot().wheels();
                    helper.assertTrue(roues.stream().noneMatch(roue -> roue.grounded() || roue.surface().isPresent()),
                            "en l'air, aucun matériau : " + roues);
                    String vu = String.join(" | ", ParametresGameTests.commande(helper.getLevel().getServer(),
                            "axion wear " + enLAir.getUUID()));
                    helper.assertTrue(vu.contains("en l'air"), "la commande le dit : " + vu);
                    enLAir.discard();
                })
                .thenWaitUntil(() -> {
                    var api = dev.axion.api.AxionApi.get().assemblies().byEntity(pose).orElseThrow();
                    var roues = api.vehicle().orElseThrow().state().wheels();
                    helper.assertTrue(roues.size() == 4 && roues.stream().allMatch(
                            roue -> roue.grounded() && roue.surface().equals(glace)), "sur la glace : " + roues);
                })
                .thenExecute(() -> {
                    String vu = String.join(" | ", ParametresGameTests.commande(helper.getLevel().getServer(),
                            "axion wear " + pose.getUUID()));
                    helper.assertTrue(vu.contains("sur axion:ice") && vu.contains("route : mouillée à 0 %"),
                            "ce que la commande dit : " + vu);
                })
                .thenSucceed();
    }

    /**
     * ADR-176 D5 : le mouillé d'un véhicule suit la pluie qu'il reçoit, lue à sa position — ciel visible, biome non froid. À
     * l'air libre il se mouille en {@code physics.wet_rise_seconds} ; sous un toit, au même instant, il reste sec ; sans
     * pluie, il sèche. Un mod lit le mouillé de chacun par {@code VehicleView.wet()} (CAP-20).
     * Dans son propre batch : la pluie vaut pour toute la dimension, elle mouillerait les essais qui tournent en même
     * temps ({@link MeteoDesGameTests}).
     */
    @GameTest(template = "test/plancher", batch = "pluie_mouille", timeoutTicks = 600)
    public static void adr176_LaPluieMouilleUnVehiculeALAirLibreEtPasSousUnToit(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity dehors = AssembliesDeTest.poser(helper, "axion:test/vehicule_pneus",
                new Vec3(2.5, DESSUS_DALLE + 0.6, 4.5), IDENTITE);
        AxionEntity dessous = AssembliesDeTest.poser(helper, "axion:test/vehicule_pneus",
                new Vec3(7.5, DESSUS_DALLE + 0.6, 4.5), IDENTITE);
        // Un toit de pierre à trois blocs au-dessus de la dalle, sur le second seulement.
        for (int x = 5; x <= 9; x++) {
            for (int z = 2; z <= 7; z++) {
                helper.setBlock(new BlockPos(x, (int) DESSUS_DALLE + 2, z), Blocks.STONE);
            }
        }
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(dehors.hasPhysicalBounds() && dessous.hasPhysicalBounds(),
                        "les deux véhicules sont simulés"))
                .thenExecute(() -> {
                    helper.assertTrue(dehors.wetness() == 0.0 && dessous.wetness() == 0.0, "secs au départ");
                    helper.getLevel().setWeatherParameters(0, 12000, true, false);
                })
                .thenWaitUntil(() -> helper.assertTrue(dehors.wetness() >= 1.0,
                        "à l'air libre il se mouille : " + dehors.wetness()))
                .thenExecute(() -> {
                    helper.assertTrue(dessous.wetness() == 0.0, "sous un toit il reste sec : " + dessous.wetness());
                    // CAP-20 : un mod le lit par l'API, sur la vue du véhicule.
                    double vuDehors = dev.axion.api.AxionApi.get().assemblies().byEntity(dehors).orElseThrow().vehicle()
                            .orElseThrow().state().wet();
                    double vuDessous = dev.axion.api.AxionApi.get().assemblies().byEntity(dessous).orElseThrow()
                            .vehicle().orElseThrow().state().wet();
                    helper.assertTrue(vuDehors >= 1.0 && vuDessous == 0.0,
                            "l'API rend le mouillé de chacun : " + vuDehors + ", " + vuDessous);
                    // Plus de pluie : il sèche, en physics.wet_dry_seconds (30 s) ; deux demi-minutes le vident.
                    helper.getLevel().setWeatherParameters(12000, 0, false, false);
                })
                .thenWaitUntil(() -> helper.assertTrue(!helper.getLevel().isRaining(), "la pluie s'arrête"))
                .thenExecute(() -> {
                    double avant = dehors.wetness();
                    dehors.stepWetness(15.0, 2.0, 30.0);
                    helper.assertTrue(dehors.wetness() < avant, "il sèche : " + avant + " puis " + dehors.wetness());
                    dehors.stepWetness(15.0, 2.0, 30.0);
                    helper.assertTrue(dehors.wetness() == 0.0, "tout à fait sec : " + dehors.wetness());
                })
                .thenSucceed();
    }

    /**
     * ADR-176 D5, la preuve d'effet : sous la même pluie, le véhicule à l'air libre freine plus mal que son jumeau sous un toit.
     * Les deux prennent la même vitesse (le moteur ne patine pas) ; freinés ensemble, le mouillé garde plus de vitesse au bout
     * du même temps.
     * Dans son propre batch : la pluie vaut pour toute la dimension, elle mouillerait les essais qui tournent en même
     * temps ({@link MeteoDesGameTests}).
     */
    @GameTest(template = "test/plancher_16", batch = "pluie_freinage", timeoutTicks = 900)
    public static void adr176_SousLaPluieOnFreineMoinsBien(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity dehors = AssembliesDeTest.poser(helper, "axion:test/vehicule",
                new Vec3(3.5, DESSUS_DALLE + 0.6, 14.5), IDENTITE);
        AxionEntity dessous = AssembliesDeTest.poser(helper, "axion:test/vehicule",
                new Vec3(11.5, DESSUS_DALLE + 0.6, 14.5), IDENTITE);
        // Un toit de pierre à trois blocs au-dessus de la dalle, sur la moitié du second seulement.
        for (int x = 8; x <= 14; x++) {
            for (int z = 0; z <= 15; z++) {
                helper.setBlock(new BlockPos(x, (int) DESSUS_DALLE + 2, z), Blocks.STONE);
            }
        }
        dev.axion.api.vehicle.DriverInput frein = new dev.axion.api.vehicle.DriverInput(0, 1.0, 0, 0, 0, 0);
        double[] lancee = new double[2];
        // Chacun tient 5 m/s : mouillé, le moteur patine plus longtemps, il ne faut pas comparer deux vitesses de départ.
        boolean[] tient = {false};
        helper.onEachTick(() -> {
            if (tient[0]) {
                dehors.drive(new dev.axion.api.vehicle.DriverInput(vitesse(dehors) < 5.0 ? 1.0 : 0.0, 0, 0, 0, 0, 1));
                dessous.drive(new dev.axion.api.vehicle.DriverInput(vitesse(dessous) < 5.0 ? 1.0 : 0.0, 0, 0, 0, 0, 1));
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(dehors.hasPhysicalBounds() && dessous.hasPhysicalBounds(),
                        "les deux véhicules sont simulés"))
                .thenExecute(() -> helper.getLevel().setWeatherParameters(0, 12000, true, false))
                .thenWaitUntil(() -> helper.assertTrue(dehors.wetness() >= 1.0 && dessous.wetness() == 0.0,
                        "l'un mouillé, l'autre sec : " + dehors.wetness() + ", " + dessous.wetness()))
                .thenExecute(() -> tient[0] = true)
                .thenIdle(60)
                .thenExecute(() -> {
                    lancee[0] = vitesse(dehors);
                    lancee[1] = vitesse(dessous);
                    helper.assertTrue(Math.abs(lancee[0] - 5.0) < 0.7 && Math.abs(lancee[1] - 5.0) < 0.7,
                            "ils tiennent 5 m/s : " + lancee[0] + ", " + lancee[1]);
                    tient[0] = false;
                    dehors.drive(frein);
                    dessous.drive(frein);
                })
                .thenIdle(8)
                .thenExecute(() -> {
                    double mouille = vitesse(dehors);
                    double sec = vitesse(dessous);
                    helper.assertTrue(mouille > sec + 0.2,
                            "sous la pluie il garde plus de vitesse après le même freinage : " + mouille + " contre " + sec);
                    dehors.drive(dev.axion.api.vehicle.DriverInput.NONE);
                    dessous.drive(dev.axion.api.vehicle.DriverInput.NONE);
                    helper.getLevel().setWeatherParameters(12000, 0, false, false);
                })
                .thenSucceed();
    }

    private static double vitesse(AxionEntity vehicule) {
        return dev.axion.api.AxionApi.get().assemblies().byEntity(vehicule).orElseThrow().vehicle().orElseThrow()
                .state().speed();
    }

    /** Le buggy aux roues escamotables : devant elles basculent, derrière elles glissent ; la variable {@code train} les mène. */
    private static AxionEntity poserLeTrain(GameTestHelper helper, double hauteur) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        return AssembliesDeTest.poser(helper, "axion:test/vehicule_train", CENTRE.add(0, hauteur, 0), IDENTITE);
    }

    private static void train(AxionEntity vehicule, boolean range) {
        dev.axion.entity.AssemblyVariables variables = vehicule.variables();
        variables.set(variables.declared().indexOf("train"), range ? 1 : 0, "test");
    }

    /** Toutes les roues à cette position, au serveur comme dans l'état que les clients reçoivent. */
    private static void toutesA(GameTestHelper helper, AxionEntity vehicule, float position) {
        AssemblyState.Wheels roues = vehicule.netState() == null ? null : vehicule.netState().wheels();
        helper.assertTrue(roues != null && roues.count() == 4, "les roues sont publiées");
        for (int roue = 0; roue < 4; roue++) {
            helper.assertTrue(vehicule.wheelRetraction(roue) == position && roues.retraction(roue) == position,
                    "roue " + roue + " à " + vehicule.wheelRetraction(roue) + ", publiée " + roues.retraction(roue)
                            + ", attendu " + position);
        }
    }

    /**
     * CAP-100 : au sol, le train commandé rangé attend ({@code hold}) et le véhicule reste sur ses roues ; en chute, il se
     * range et le véhicule se pose sur son ventre, aucune roue au sol ; la commande levée, il ressort et soulève le
     * véhicule à sa hauteur de repos.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 500)
    public static void cap100_leTrainSeRangeEnVolEtSeRessortAuSol(GameTestHelper helper) {
        AxionEntity auSol = poserLeTrain(helper, 0.1);
        AxionEntity[] enVol = {null};
        double[] ventre = {0};
        helper.startSequence()
                .thenIdle(60)
                .thenExecute(() -> {
                    toutesA(helper, auSol, 0f);
                    train(auSol, true);
                })
                .thenIdle(40)
                .thenExecute(() -> {
                    toutesA(helper, auSol, 0f);
                    helper.assertTrue(auSol.wheelRetractionOrder(0) == 1f, "la commande est lue, la roue attend");
                    helper.assertTrue(Math.abs(hauteur(helper, auSol)) < 0.03, "il reste sur ses roues : "
                            + hauteur(helper, auSol));
                    auSol.discard();
                    enVol[0] = poserLeTrain(helper, 10.0);
                })
                .thenWaitUntil(() -> helper.assertTrue(enVol[0].variables() != null, "variables posées"))
                .thenExecute(() -> train(enVol[0], true))
                .thenIdle(120)
                .thenExecute(() -> {
                    toutesA(helper, enVol[0], 1f);
                    ventre[0] = hauteur(helper, enVol[0]);
                    helper.assertTrue(ventre[0] < -0.05 && ventre[0] > -0.6, "posé sur le ventre : " + ventre[0]);
                    for (int roue = 0; roue < 4; roue++) {
                        helper.assertTrue(!enVol[0].wheelGrounded(roue), "roue rangée " + roue + " au sol");
                    }
                    helper.assertTrue(ForgeAxionApi.view(enVol[0]).vehicle().orElseThrow()
                            .state().wheels().get(0).retraction() == 1.0, "l'API publique la dit rangée");
                    train(enVol[0], false);
                })
                .thenIdle(100)
                .thenExecute(() -> {
                    toutesA(helper, enVol[0], 0f);
                    helper.assertTrue(Math.abs(hauteur(helper, enVol[0])) < 0.05,
                            "ressorties, les roues le soulèvent : " + hauteur(helper, enVol[0]));
                    helper.assertTrue(enVol[0].wheelGrounded(0) && enVol[0].wheelGrounded(3), "sur ses roues");
                })
                .thenSucceed();
    }

    /**
     * T-1232, ADR-173 D1 : une source lit l'entrée du pas d'avant, que le véhicule dorme ou non. Endormi, il lisait celle du
     * tick même et partait un pas avant le monde prédit du conducteur : une fausse prédiction à chaque départ arrêté.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void t1232_uneSourceLitLEntreeDuPasDAvantMemeEndormi(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity endormi = AssembliesDeTest.poser(helper, "axion:test/vehicule_train_pilote", CENTRE, IDENTITE);
        AxionEntity[] eveille = {null};
        java.util.List<String> lus = new java.util.ArrayList<>();
        Runnable lire = () -> lus.add(endormi.wheelRetractionOrder(0) + "/" + eveille[0].wheelRetractionOrder(0));
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(endormi.netState() != null && endormi.asleep(), "il s'endort"))
                .thenExecute(() -> eveille[0] = AssembliesDeTest.poser(helper, "axion:test/vehicule_train_pilote",
                        CENTRE.add(0, 40.0, 0), IDENTITE))
                .thenWaitUntil(() -> helper.assertTrue(eveille[0].netState() != null && !eveille[0].asleep(),
                        "l'autre tombe, éveillé"))
                .thenIdle(3)
                .thenExecute(() -> {
                    helper.assertTrue(endormi.asleep(), "le premier dort toujours");
                    endormi.drive(new dev.axion.api.vehicle.DriverInput(1.0, 0, 0, 0, 0, 1));
                    eveille[0].drive(new dev.axion.api.vehicle.DriverInput(1.0, 0, 0, 0, 0, 1));
                    lire.run();
                })
                .thenExecuteAfter(1, lire)
                .thenExecuteAfter(1, lire)
                .thenExecuteAfter(1, lire)
                .thenExecuteAfter(1, () -> {
                    lire.run();
                    helper.assertTrue(lus.stream().allMatch(lu -> lu.equals("0.0/0.0") || lu.equals("1.0/1.0"))
                            && lus.get(4).equals("1.0/1.0"), "endormi/éveillé, la même commande à chaque tick : " + lus);
                    endormi.discard();
                    eveille[0].discard();
                })
                .thenSucceed();
    }

    /**
     * CAP-100, CAP-38 : sauvegardé train rangé, le véhicule relu a ses roues rangées dès son premier état publié, avant même
     * que le natif ne rapporte une roue, et reste sur son ventre.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 500)
    public static void cap100_leTrainRangeSurvitALaSauvegarde(GameTestHelper helper) {
        AxionEntity vehicule = poserLeTrain(helper, 6.0);
        AxionEntity[] relu = {null};
        double[] ventre = {0};
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(vehicule.variables() != null, "variables posées"))
                .thenExecute(() -> train(vehicule, true))
                .thenIdle(120)
                .thenExecute(() -> {
                    toutesA(helper, vehicule, 1f);
                    ventre[0] = hauteur(helper, vehicule);
                    net.minecraft.nbt.CompoundTag sauvegarde = new net.minecraft.nbt.CompoundTag();
                    helper.assertTrue(vehicule.save(sauvegarde), "sauvegarde refusée");
                    net.minecraft.nbt.CompoundTag gardees = sauvegarde.getCompound(AssemblyTags.RETRACTIONS);
                    helper.assertTrue(gardees.getAllKeys().size() == 4
                            && gardees.getDouble("roue_avant_gauche") == 1.0, "par nom de roue : " + gardees);
                    vehicule.discard();
                    net.minecraft.world.entity.Entity entite = net.minecraft.world.entity.EntityType
                            .loadEntityRecursive(sauvegarde, helper.getLevel(), e -> e);
                    helper.assertTrue(entite instanceof AxionEntity, "la sauvegarde ne rend pas une assembly");
                    relu[0] = (AxionEntity) entite;
                    helper.assertTrue(helper.getLevel().addFreshEntity(relu[0]), "l'assembly relue n'entre pas");
                })
                .thenWaitUntil(() -> helper.assertTrue(relu[0].netState() != null, "premier état publié"))
                .thenExecute(() -> toutesA(helper, relu[0], 1f))
                .thenIdle(60)
                .thenExecute(() -> {
                    toutesA(helper, relu[0], 1f);
                    helper.assertTrue(Math.abs(hauteur(helper, relu[0]) - ventre[0]) < 0.03,
                            "il reste sur son ventre : " + hauteur(helper, relu[0]) + " contre " + ventre[0]);
                    train(relu[0], false);
                })
                .thenIdle(100)
                .thenExecute(() -> {
                    toutesA(helper, relu[0], 0f);
                    helper.assertTrue(Math.abs(hauteur(helper, relu[0])) < 0.05, "ressorti : " + hauteur(helper, relu[0]));
                })
                .thenSucceed();
    }
}
