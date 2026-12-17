package dev.axion.forge;

import com.mojang.authlib.GameProfile;
import dev.axion.api.AxionApi;
import dev.axion.api.assembly.Assembly;
import dev.axion.api.assembly.Modifier;
import dev.axion.api.assembly.Parameters;
import dev.axion.api.vehicle.DriverInput;
import dev.axion.api.vehicle.VehicleControl;
import dev.axion.api.vehicle.VehicleView;
import dev.axion.entity.AssemblyParameters;
import dev.axion.entity.ControllerRunner;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * ADR-167 D9 : les contrôleurs de véhicule en jeu — nommés par une fiche ou attachés par l'API, appelés à chaque tick
 * sur l'état du début du tick, leurs sorties appliquées, leur coût mesuré, désactivés quand ils fautent ; et un
 * véhicule conduit par un mod. Les contrôleurs viennent de {@link ControleursDeTest}.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class ControleursGameTests {

    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();

    /** Le dessus de la dalle des gabarits {@code plancher}, en coordonnées du test. */
    private static final double DESSUS_DALLE = 2.0;

    private static final float[] IDENTITE = {0f, 0f, 0f, 1f};

    private ControleursGameTests() {}

    private static Assembly api(AxionEntity entite) {
        return AxionApi.get().assemblies().byEntity(entite).orElseThrow();
    }

    private static VehicleControl vehicule(AxionEntity entite) {
        return api(entite).vehicle().orElseThrow(() -> new AssertionError("vehicle() vide pour un véhicule"));
    }

    private static ServerPlayer figurant(GameTestHelper helper, String nom) {
        UUID uuid = UUID.nameUUIDFromBytes(("axion-controleur:" + nom).getBytes(StandardCharsets.UTF_8));
        ServerPlayer joueur = FakePlayerFactory.get(helper.getLevel(), new GameProfile(uuid, nom));
        joueur.stopRiding();
        joueur.getPersistentData().remove(AxionEntity.REMEMBERED_SEAT);
        return joueur;
    }

    /**
     * R-1082, D9, Q6 : une fiche sans {@code powertrain} nomme ses contrôleurs ; leur couple fait rouler le véhicule
     * vers son avant, leur état vit dans une variable, et le paramètre du mod existe là, réglé pour le tick par le
     * contrôleur — l'état qu'ils lisent l'a sans leurs sorties. Sans siège {@code driver}, un mod le conduit : sans
     * conducteur, son frein de stationnement le tiendrait.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 300)
    public static void uneFicheNommeSesControleurs(GameTestHelper helper) {
        Vec3 depart = new Vec3(8.0, DESSUS_DALLE, 12.5);
        ObservateursDeTest.declarer(helper, depart);
        AxionEntity entite = AssembliesDeTest.poser(helper, "axion:test/vehicule_controle", depart, IDENTITE);
        Vec3[] repere = new Vec3[1];
        double[] compte = new double[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(entite.hasPhysicalBounds(), "le véhicule est simulé"))
                .thenExecute(() -> {
                    VehicleControl vehicule = vehicule(entite);
                    helper.assertTrue(vehicule.controllers().equals(
                            List.of("axion:test/propulsion", "axion:test/compteur")), "ceux de la fiche, dans son"
                                    + " ordre : " + vehicule.controllers());
                    Parameters parametres = api(entite).parameters();
                    helper.assertTrue(parametres.has(ControleursDeTest.GAIN), "Q6 : le paramètre du mod existe");
                    vehicule.drive(DriverInput.NONE);
                    repere[0] = entite.position();
                    compte[0] = api(entite).variables().get("compteur");
                })
                .thenIdle(40)
                .thenExecute(() -> {
                    Vec3 parcouru = entite.position().subtract(repere[0]);
                    helper.assertTrue(parcouru.z < -1.0, "R-1082 : le couple des roues le fait avancer vers son -Z : "
                            + parcouru);
                    double maintenant = api(entite).variables().get("compteur");
                    helper.assertTrue(maintenant - compte[0] >= 39 && maintenant - compte[0] <= 41,
                            "un appel par tick, son état dans la variable : " + compte[0] + " → " + maintenant);
                    Parameters parametres = api(entite).parameters();
                    helper.assertTrue(parametres.value(ControleursDeTest.GAIN) == 2.0,
                            "le gain réglé pour ce tick : " + parametres.value(ControleursDeTest.GAIN));
                    VehicleView etat = vehicule(entite).state();
                    helper.assertTrue(etat.parameter(ControleursDeTest.GAIN) == 1.0,
                            "l'état lu est composé sans les sorties des contrôleurs");
                    helper.assertTrue(etat.wheels().size() == 4 && etat.speed() > 0.5,
                            "quatre roues, une vitesse vers l'avant : " + etat.speed());
                    helper.assertTrue(etat.wheels().get(0).node().equals("roue_avant_gauche"), "dans l'ordre de la"
                            + " fiche");
                    helper.assertTrue(parametres.modifiers(ControleursDeTest.GAIN).stream().anyMatch(applied ->
                            applied.origin().equals(AssemblyParameters.CONTROLLER) && applied.active()
                                    && applied.modifier().cause().equals("axion:test/compteur")),
                            "la sortie se lit, au nom du contrôleur");
                    List<ControllerRunner.Cost> couts = AxionEntities.controllerCosts();
                    helper.assertTrue(couts.stream().anyMatch(cout -> cout.id().equals("axion:test/propulsion")
                            && cout.calls() >= 40 && !cout.disabled()), "R-1770 : son coût est mesuré : " + couts);
                    // La mesure en jeu, appels à froid compris, qui fixe avec le banc les défauts de [vehicle].
                    couts.forEach(cout -> LOGGER.info("AXION : coût mesuré du contrôleur {} : {} appels, moyenne {} ns,"
                            + " pire {} ns, dernier {} ns", cout.id(), cout.calls(), Math.round(cout.meanNanos()),
                            cout.worstNanos(), cout.lastNanos()));
                })
                .thenSucceed();
    }

    /**
     * D9, Q6 : l'API attache un contrôleur à une instance, les paramètres de son mod y apparaissent ; retiré, ils
     * disparaissent, et un modificateur posé dessus reste gardé inactif (CAP-38). Les refus se nomment.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void lApiAttacheEtRetire(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity entite = AssembliesDeTest.poser(helper, "axion:test/vehicule", new Vec3(4.5, DESSUS_DALLE, 4.5),
                IDENTITE);
        AxionEntity cube = AssembliesDeTest.poser(helper, "axion:test_cube", new Vec3(1.5, DESSUS_DALLE + 2, 1.5),
                IDENTITE);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(entite.hasPhysicalBounds(), "le véhicule est simulé"))
                .thenExecute(() -> {
                    helper.assertTrue(api(cube).vehicle().isEmpty(), "un cube n'est pas un véhicule");
                    VehicleControl vehicule = vehicule(entite);
                    Parameters parametres = api(entite).parameters();
                    helper.assertTrue(vehicule.controllers().isEmpty(), "sa fiche n'en nomme pas");
                    helper.assertTrue(!parametres.has(ControleursDeTest.GAIN), "sans contrôleur du mod, pas de gain");
                    vehicule.attach("axion:test/compteur");
                    helper.assertTrue(parametres.has(ControleursDeTest.GAIN), "Q6 : attaché, le gain existe");
                    parametres.modify(new Modifier("essai:reglage", ControleursDeTest.GAIN, Modifier.Operation.ADD,
                            3));
                    refus(helper, () -> vehicule.attach("axion:test/compteur"), "déjà attaché");
                    refus(helper, () -> vehicule.attach("inconnu:rien"), "aucun mod");
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    Parameters parametres = api(entite).parameters();
                    helper.assertTrue(parametres.value(ControleursDeTest.GAIN) == 5.0,
                            "1 + 3 posé + 1 du contrôleur : " + parametres.value(ControleursDeTest.GAIN));
                    helper.assertTrue(vehicule(entite).detach("axion:test/compteur"), "retiré");
                    helper.assertTrue(!vehicule(entite).detach("axion:test/compteur"), "plus attaché");
                    helper.assertTrue(!parametres.has(ControleursDeTest.GAIN), "retiré, le gain disparaît");
                    helper.assertTrue(parametres.modifiers().stream().anyMatch(applied ->
                            applied.modifier().cause().equals("essai:reglage") && !applied.active()),
                            "CAP-38 : le modificateur posé reste, inactif : " + parametres.modifiers());
                })
                .thenSucceed();
    }

    private static void refus(GameTestHelper helper, Runnable appel, String attendu) {
        try {
            appel.run();
        } catch (IllegalArgumentException refuse) {
            helper.assertTrue(refuse.getMessage().contains(attendu), "refus nommé : " + refuse.getMessage());
            return;
        }
        helper.fail("refus attendu : " + attendu);
    }

    /**
     * D9 : une sortie qui ferait sortir un paramètre de ses bornes est écartée pour ce tick, le paramètre garde sa
     * valeur ; un contrôleur qui lève à chaque appel est désactivé pour la session ({@code E-1011}), et le véhicule
     * roule sans ses sorties.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void lesFautesDUnControleur(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity entite = AssembliesDeTest.poser(helper, "axion:test/vehicule", new Vec3(4.5, DESSUS_DALLE, 4.5),
                IDENTITE);
        double[] couple = new double[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(entite.hasPhysicalBounds(), "le véhicule est simulé"))
                .thenExecute(() -> {
                    couple[0] = api(entite).parameters().value(Parameters.ENGINE_TORQUE);
                    vehicule(entite).attach("axion:test/excessif");
                    vehicule(entite).attach("axion:test/casse");
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    Parameters parametres = api(entite).parameters();
                    helper.assertTrue(parametres.value(Parameters.ENGINE_TORQUE) == couple[0],
                            "la sortie hors bornes est écartée : " + parametres.value(Parameters.ENGINE_TORQUE));
                    helper.assertTrue(parametres.modifiers(Parameters.ENGINE_TORQUE).stream().anyMatch(applied ->
                            applied.modifier().cause().equals("axion:test/excessif") && !applied.active()
                                    && applied.reason() != null), "écartée, avec sa raison");
                })
                .thenWaitUntil(() -> helper.assertTrue(AxionEntities.controllerCosts().stream().anyMatch(cout ->
                        cout.id().equals("axion:test/casse") && cout.disabled()
                                && cout.reason().contains("cassé exprès")), "E-1011 : désactivé au nombre de fautes"))
                .thenExecute(() -> helper.assertTrue(AxionEntities.controllerCosts().stream().noneMatch(cout ->
                        cout.id().equals("axion:test/excessif") && cout.disabled()),
                        "une sortie écartée n'est pas une faute"))
                .thenExecute(() -> {
                    var erreurs = dev.axion.api.AxionApi.get().diagnostics().recentErrors();
                    helper.assertTrue(erreurs.stream().anyMatch(erreur -> erreur.code().equals("E-1011")
                                    && erreur.message().contains("axion:test/casse")
                                    && erreur.modId().equals(java.util.Optional.of("axion"))),
                            "ADR-191 D2 : l'erreur et son mod se lisent par l'API : " + erreurs);
                })
                .thenSucceed();
    }

    /**
     * Le serveur de GameTests tourne sur une machine que d'autres travaux chargent : un contrôleur dont le thread perd
     * la main à chaque appel ne calcule pas plus, et n'est pas désactivé pour la session. Au budget par défaut, il
     * l'était à sa vingtième faute, et avec lui tous les véhicules qui le nomment (essai du 2026-12-17,
     * {@code adr204_unEnginSansRoueTientSonAltitude}).
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void unControleurQuiPerdLaMainNEstPasCoupe(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity entite = AssembliesDeTest.poser(helper, "axion:test/vehicule", new Vec3(4.5, DESSUS_DALLE, 4.5),
                IDENTITE);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(entite.hasPhysicalBounds(), "le véhicule est simulé"))
                .thenExecute(() -> vehicule(entite).attach("axion:test/preempte"))
                .thenWaitUntil(() -> {
                    ControllerRunner.Cost cout = AxionEntities.controllerCosts().stream()
                            .filter(mesure -> mesure.id().equals("axion:test/preempte")).findFirst().orElse(null);
                    helper.assertTrue(cout != null && !cout.disabled(), "désactivé par le temps mural d'une machine"
                            + " chargée : " + cout);
                    helper.assertTrue(cout.calls() >= 40, "quarante appels, deux fois les fautes tolérées : "
                            + cout.calls());
                })
                .thenSucceed();
    }

    /**
     * D9, ADR-159 D11 : un mod conduit un véhicule que personne ne conduit ; un joueur au volant reprend la main, et un
     * mod qui voudrait conduire à sa place est refusé en le nommant.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 300)
    public static void unModConduit(GameTestHelper helper) {
        Vec3 depart = new Vec3(8.0, DESSUS_DALLE, 12.5);
        ObservateursDeTest.declarer(helper, depart);
        AxionEntity entite = AssembliesDeTest.poser(helper, "axion:test/vehicule", depart, IDENTITE);
        ServerPlayer conducteur = figurant(helper, "pilote_mod");
        Vec3[] repere = new Vec3[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(entite.hasPhysicalBounds(), "le véhicule est simulé"))
                .thenIdle(20)
                .thenExecute(() -> {
                    vehicule(entite).drive(new DriverInput(1, 0, 0, 0, 0, 0));
                    repere[0] = entite.position();
                })
                .thenIdle(30)
                .thenExecute(() -> {
                    Vec3 parcouru = entite.position().subtract(repere[0]);
                    helper.assertTrue(parcouru.z < -1.0, "le mod le fait avancer vers son -Z : " + parcouru);
                    helper.assertTrue(vehicule(entite).state().input().throttle() == 1.0, "l'état lit son entrée");
                    helper.assertTrue(entite.reseat(conducteur, "conducteur"), "un joueur prend le volant");
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    try {
                        vehicule(entite).drive(DriverInput.NONE);
                        helper.fail("un mod ne conduit pas à la place d'un joueur");
                    } catch (IllegalStateException refuse) {
                        helper.assertTrue(refuse.getMessage().contains("pilote_mod"), "le refus le nomme : "
                                + refuse.getMessage());
                    }
                    conducteur.stopRiding();
                    repere[0] = entite.position();
                })
                .thenIdle(80)
                .thenExecute(() -> {
                    Vec3 avant = entite.position();
                    helper.assertTrue(vehicule(entite).state().input().equals(DriverInput.NONE),
                            "le joueur sorti, l'entrée du mod n'est pas revenue");
                    repere[0] = avant;
                })
                .thenIdle(20)
                .thenExecute(() -> helper.assertTrue(entite.position().distanceTo(repere[0]) < 0.02,
                        "Q3 : sans conducteur, frein de stationnement serré, il est arrêté"))
                .thenSucceed();
    }

    /**
     * D9 : seul un <b>joueur</b> au volant retire la conduite à un mod. Un mob assis au siège {@code driver}, avant ou après
     * le premier appel, ne la lui refuse pas, n'efface pas son entrée et ne la remplace pas par la sienne.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 300)
    public static void unMobAuVolantNArretePasLeMod(GameTestHelper helper) {
        Vec3 depart = new Vec3(8.0, DESSUS_DALLE, 12.5);
        ObservateursDeTest.declarer(helper, depart);
        AxionEntity entite = AssembliesDeTest.poser(helper, "axion:test/vehicule", depart, IDENTITE);
        Villager mob = EntityType.VILLAGER.create(helper.getLevel());
        mob.setNoAi(true);
        mob.setPos(helper.absoluteVec(depart.add(0.0, 2.0, 0.0)));
        helper.getLevel().addFreshEntity(mob);
        Vec3[] repere = new Vec3[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(entite.hasPhysicalBounds(), "le véhicule est simulé"))
                .thenIdle(20)
                .thenExecute(() -> {
                    vehicule(entite).drive(new DriverInput(1, 0, 0, 0, 0, 0));
                    helper.assertTrue(entite.reseat(mob, "conducteur"), "le mob s'assoit au volant");
                })
                .thenIdle(2)
                .thenExecute(() -> repere[0] = entite.position())
                .thenIdle(30)
                .thenExecute(() -> {
                    Vec3 parcouru = entite.position().subtract(repere[0]);
                    helper.assertTrue(vehicule(entite).state().input().throttle() == 1.0,
                            "l'entrée du mod reste : " + vehicule(entite).state().input());
                    helper.assertTrue(parcouru.z < -1.0, "il avance toujours vers son -Z : " + parcouru);
                    // Appeler de nouveau, le mob au volant, n'est pas refusé.
                    vehicule(entite).drive(new DriverInput(0.5, 0, 0, 0, 0, 0));
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    helper.assertTrue(vehicule(entite).state().input().throttle() == 0.5,
                            "la nouvelle entrée vaut : " + vehicule(entite).state().input());
                    helper.assertTrue(mob.getVehicle() == entite, "le mob est toujours assis");
                    mob.discard();
                    entite.discard();
                })
                .thenSucceed();
    }

    /**
     * D7, D8 : un contrôleur attaché par l'API se sauvegarde ({@code axion:ctrls}) et se relit avec ses modificateurs ;
     * il part aux joueurs avec eux, et le client qui en tire les paramètres de son mod (Q6) compose les valeurs du
     * serveur, au bit près — sans les sorties des contrôleurs, qui ne voyagent pas.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void unControleurAttacheSeRelitEtPart(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity entite = AssembliesDeTest.poser(helper, "axion:test/vehicule", new Vec3(4.5, DESSUS_DALLE, 4.5),
                IDENTITE);
        AxionEntity[] relue = new AxionEntity[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(entite.parameters() != null && entite.netState() != null,
                        "l'assembly est simulée"))
                .thenExecute(() -> {
                    vehicule(entite).attach("axion:test/compteur");
                    api(entite).parameters().modify(new Modifier("essai:gain", ControleursDeTest.GAIN,
                            Modifier.Operation.ADD, 2));
                })
                .thenWaitUntil(() -> helper.assertTrue(entite.netState().parameters().controllers()
                        .equals(List.of("axion:test/compteur")), "le contrôleur part aux joueurs"))
                .thenIdle(1)
                .thenExecute(() -> {
                    dev.axion.net.AssemblyState.Modifiers recus = relu(entite.netState());
                    helper.assertTrue(recus.controllers().equals(List.of("axion:test/compteur")),
                            "relu du fil : " + recus.controllers());
                    // Ce que fait le client (AxionEntity.tuning) : la table reçue, et les paramètres des mods reçus.
                    dev.axion.definition.Tuning duClient = AxionEntities.tuning("axion:test/vehicule").orElseThrow()
                            .with(dev.axion.definition.VehicleExtensions.current().parametersFor(recus.controllers()));
                    AssemblyParameters miroir = AssemblyParameters.mirror(duClient, recus, new double[0]);
                    AssemblyParameters serveur = entite.parameters();
                    helper.assertTrue(miroir.tuning().names().equals(serveur.tuning().names()), "mêmes paramètres : "
                            + miroir.tuning().names());
                    int gain = serveur.tuning().indexOf(ControleursDeTest.GAIN);
                    helper.assertTrue(serveur.value(gain) == 4.0 && serveur.uncontrolled(gain) == 3.0,
                            "au serveur, 1 + 2 posé + 1 du contrôleur : " + serveur.value(gain));
                    for (int i = 0; i < serveur.tuning().size(); i++) {
                        helper.assertTrue(Double.doubleToRawLongBits(miroir.value(i))
                                        == Double.doubleToRawLongBits(serveur.uncontrolled(i)),
                                serveur.tuning().get(i).name() + " : " + miroir.value(i) + " au client, "
                                        + serveur.uncontrolled(i) + " au serveur sans les contrôleurs");
                    }

                    net.minecraft.nbt.CompoundTag sauvegarde = new net.minecraft.nbt.CompoundTag();
                    helper.assertTrue(entite.save(sauvegarde), "sauvegarde refusée");
                    helper.assertTrue(sauvegarde.getList(AssemblyTags.CONTROLLERS, 8).size() == 1,
                            "axion:ctrls : " + sauvegarde.get(AssemblyTags.CONTROLLERS));
                    entite.discard();
                    net.minecraft.world.entity.Entity lue = net.minecraft.world.entity.EntityType.loadEntityRecursive(
                            sauvegarde, helper.getLevel(), e -> e);
                    helper.assertTrue(lue instanceof AxionEntity, "la sauvegarde ne rend pas une assembly");
                    helper.assertTrue(helper.getLevel().addFreshEntity(lue), "l'assembly relue n'entre pas");
                    relue[0] = (AxionEntity) lue;
                })
                .thenWaitUntil(() -> helper.assertTrue(relue[0].parameters() != null, "paramètres relus"))
                .thenExecute(() -> {
                    helper.assertTrue(relue[0].controllers().equals(List.of("axion:test/compteur")),
                            "le contrôleur relu : " + relue[0].controllers());
                    AssemblyParameters parametres = relue[0].parameters();
                    int gain = parametres.tuning().indexOf(ControleursDeTest.GAIN);
                    helper.assertTrue(gain >= 0 && parametres.uncontrolled(gain) == 3.0,
                            "le paramètre de son mod, avec le modificateur relu : " + parametres.applied());
                })
                .thenWaitUntil(() -> helper.assertTrue(relue[0].netState() != null && relue[0].netState().parameters()
                        .controllers().equals(List.of("axion:test/compteur")), "relu, il repart aux joueurs"))
                .thenSucceed();
    }

    /** {@return les modificateurs qu'un joueur lit de cet état, après un aller-retour sur le fil} */
    private static dev.axion.net.AssemblyState.Modifiers relu(dev.axion.net.AssemblyState etat) {
        try {
            byte[] fil = new dev.axion.net.SnapshotMessage(1, 1L, dev.axion.net.SnapshotMessage.DESCRIPTOR_VERSION,
                    List.of(dev.axion.net.SnapshotMessage.Entry.full(1, etat))).encode();
            return dev.axion.net.SnapshotMessage.decode(fil).entries().get(0).resolve(null).parameters();
        } catch (dev.axion.net.MalformedPacketException refuse) {
            throw new IllegalStateException("le snapshot se relit mal : " + refuse.getMessage(), refuse);
        }
    }
}
