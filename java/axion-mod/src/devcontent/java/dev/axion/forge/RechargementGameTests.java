package dev.axion.forge;

import dev.axion.content.RegisteredContent;
import dev.axion.api.content.ContentKind;
import dev.axion.asset.AssetSource;
import dev.axion.lifecycle.AxionRuntime;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * Un rechargement des données atteint les assemblies qui apparaissent après lui. Contenu de
 * développement, jamais empaqueté (R-1790).
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class RechargementGameTests {

    /** Le dessus de la dalle du gabarit {@code plancher}, en coordonnées du test. */
    private static final double DESSUS_DALLE = 2.0;

    /** Une definition que seul le rechargement du test apporte. */
    private static final String AJOUTEE = "axion:test/ajoutee_au_rechargement";

    private static final String CHEMIN = "axion:axion/definitions/test/ajoutee_au_rechargement.json";

    /** Le cube de test, sous un autre nom. */
    private static final byte[] DEFINITION =
            "{\"schema\": 1, \"asset\": \"axion:models/test/cube.gltf\", \"kind\": \"rigid_object\"}"
                    .getBytes(StandardCharsets.UTF_8);

    private static final org.slf4j.Logger JOURNAL = com.mojang.logging.LogUtils.getLogger();

    private RechargementGameTests() {}

    /**
     * Les definitions rechargées après le démarrage du serveur — un {@code /reload} — sont celles
     * que lit la boucle de l'entité : une assembly d'une definition que seul le rechargement apporte
     * prend un corps, tombe et repose sur la dalle. Lue dans le registre du démarrage, la definition
     * manquerait, et l'assembly resterait immobile, sans corps.
     */
    // Un lot à lui : RegistreReseauGameTests recharge aussi le registre des definitions, au même tick de
    // départ ; ce cube, créé par la file des chargements à la fin du tick (R-1730), y perdrait la sienne.
    @GameTest(template = "test/plancher", batch = "rechargement_definitions", timeoutTicks = 200)
    public static void uneDefinitionAjouteeParUnRechargementPrendCorps(GameTestHelper helper) {
        AxionRuntime runtime = RuntimeAccess.get();
        helper.assertTrue(runtime != null && runtime.outcome() != null, "AXION n'est pas chargé");
        AssetSource courantes = RegisteredContent.source(ContentKind.DEFINITION);
        AssetSource avecUneDePlus = new AssetSource() {
            @Override
            public List<String> list() {
                List<String> paths = new ArrayList<>(courantes.list());
                paths.add(CHEMIN);
                return paths;
            }

            @Override
            public byte[] read(String path) throws IOException {
                return CHEMIN.equals(path) ? DEFINITION.clone() : courantes.read(path);
            }
        };
        runtime.onDefinitionReload(avecUneDePlus);
        helper.assertTrue(runtime.definitions().get(AJOUTEE).isPresent(), AJOUTEE + " refusée au rechargement");

        AxionEntity cube = AssembliesDeTest.poser(
                helper, AJOUTEE, new Vec3(4.5, DESSUS_DALLE + 3.0, 4.5), new float[] {0f, 0f, 0f, 1f});
        double sol = helper.absoluteVec(new Vec3(0, DESSUS_DALLE, 0)).y;
        helper.succeedWhen(() -> {
            helper.assertTrue(
                    Math.abs(cube.getY() - sol) < 0.05,
                    "l'assembly est à y = " + cube.getY() + ", la dalle à " + sol
                            + " : sans corps, la boucle de l'entité lit des definitions d'avant le rechargement");
            // Les autres tests retrouvent les definitions enregistrées, sans celle du test.
            runtime.onDefinitionReload(courantes);
        });
    }

    /**
     * ADR-175 D4 : une assembly vivante garde la definition dont son corps est né. Un rechargement qui recompile la
     * même definition en fait de nouveaux objets — document, sièges, réglage — ; l'assembly, elle, lit toujours les
     * siens : Java ne mêle plus la definition d'avant et celle d'après.
     */
    @GameTest(template = "test/plancher", batch = "rechargement_definitions", timeoutTicks = 300)
    public static void adr175_UneInstanceGardeSaDefinitionApresUnRechargement(GameTestHelper helper) {
        AxionRuntime runtime = RuntimeAccess.get();
        helper.assertTrue(runtime != null && runtime.outcome() != null, "AXION n'est pas chargé");
        AssetSource courantes = RegisteredContent.source(ContentKind.DEFINITION);
        AxionEntity assembly = AssembliesDeTest.poser(
                helper, "axion:test/siege", new Vec3(4.5, DESSUS_DALLE, 4.5), new float[] {0f, 0f, 0f, 1f});
        dev.axion.definition.HeldDefinition[] avant = {null};
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds() && assembly.held() != null,
                        "l'assembly est simulée, sa definition tenue"))
                .thenExecute(() -> {
                    avant[0] = assembly.held();
                    runtime.onDefinitionReload(courantes);
                })
                .thenWaitUntil(() -> helper.assertTrue(AxionEntities.held("axion:test/siege").isPresent(),
                        "la definition rechargée est recompilée"))
                .thenExecute(() -> {
                    dev.axion.definition.HeldDefinition apres = AxionEntities.held("axion:test/siege").orElseThrow();
                    helper.assertTrue(apres.seating() != avant[0].seating() && apres.definition() != avant[0].definition()
                            && apres.summary() != avant[0].summary(),
                            "le rechargement a bien produit d'autres objets");
                    helper.assertTrue(assembly.held() == avant[0], "l'assembly tient toujours sa definition d'avant");
                    helper.assertTrue(assembly.declaredSeating() == avant[0].seating(),
                            "ses sièges sont ceux d'avant, non ceux du rechargement");
                })
                .thenSucceed();
    }

    /** Le siège de test, révision 2 : ses sièges ont changé de rang, le passager passe devant. */
    private static final String SIEGE_REVISE = """
            {
              "schema": 7,
              "asset": "axion:models/test/siege.gltf",
              "kind": "rigid_object",
              "revision": 2,
              "seats": [
                { "name": "passager", "node": "siege_d",
                  "exit_offsets": [ [0.0, 0.0, 1.5], [0.0, 0.0, -1.5] ] },
                { "name": "conducteur", "node": "siege_g", "role": "driver",
                  "exit_offsets": [ [2.0, 0.0, 0.0], [-1.0, 0.0, 0.0] ],
                  "controls": [ "throttle", "steer" ] }
              ],
              "interaction": [ { "node": "porte_d", "action": "sit", "seat": "passager" } ]
            }
            """;

    private static final String CHEMIN_SIEGE = "axion:axion/definitions/test/siege.json";

    /**
     * ADR-175 D5 : une definition rechargée avec un autre contenu relie les assemblies vivantes. Celle-ci prend la
     * definition nouvelle sans changer de place, et son occupant garde son siège par nom : « conducteur » était au
     * rang 0, il est au rang 1.
     */
    // Un lot à lui : les tests d'un même lot tournent ensemble, et chacun recharge les definitions — l'autre verrait la sienne
    // revenir sous ses pieds.
    @GameTest(template = "test/plancher", batch = "rechargement_reliure", timeoutTicks = 400)
    public static void adr175_UnRechargementRelieLesAssembliesVivantesEtGardeLeursOccupants(GameTestHelper helper) {
        AxionRuntime runtime = RuntimeAccess.get();
        helper.assertTrue(runtime != null && runtime.outcome() != null, "AXION n'est pas chargé");
        AssetSource courantes = RegisteredContent.source(ContentKind.DEFINITION);
        AssetSource revisee = new AssetSource() {
            @Override
            public List<String> list() {
                return courantes.list();
            }

            @Override
            public byte[] read(String path) throws IOException {
                return CHEMIN_SIEGE.equals(path)
                        ? SIEGE_REVISE.getBytes(StandardCharsets.UTF_8)
                        : courantes.read(path);
            }
        };
        AxionEntity assembly = AssembliesDeTest.poser(
                helper, "axion:test/siege", new Vec3(4.5, DESSUS_DALLE, 4.5), new float[] {0f, 0f, 0f, 1f});
        net.minecraft.server.level.ServerPlayer joueur = SiegesGameTests.joueur(helper, "relie");
        dev.axion.definition.HeldDefinition[] avant = {null};
        Vec3[] place = {null};
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds() && assembly.held() != null,
                        "l'assembly est simulée, sa definition tenue"))
                .thenIdle(20)
                .thenExecute(() -> {
                    helper.assertTrue(assembly.sit(joueur, 0), "le joueur s'assoit au siège conducteur");
                    helper.assertTrue(assembly.definitionRevision() == 1, "elle lit la révision 1");
                    avant[0] = assembly.held();
                    place[0] = assembly.position();
                    runtime.onDefinitionReload(revisee);
                })
                .thenWaitUntil(() -> helper.assertTrue(assembly.held() != avant[0] && assembly.hasPhysicalBounds(),
                        "l'assembly est reliée à la definition rechargée"))
                .thenIdle(5)
                .thenExecute(() -> {
                    helper.assertTrue(assembly.held().seating().seats().get(0).name().equals("passager"),
                            "elle lit les sièges de la révision 2");
                    helper.assertTrue(assembly.definitionRevision() == 2,
                            "elle lit la révision 2 : " + assembly.definitionRevision());
                    helper.assertTrue(joueur.getVehicle() == assembly, "le joueur est toujours à bord");
                    helper.assertTrue(assembly.seatOf(joueur) == 1,
                            "il garde son siège « conducteur », devenu le rang 1 : " + assembly.seatOf(joueur));
                    helper.assertTrue(assembly.position().distanceTo(place[0]) < 0.1,
                            "elle n'a pas bougé : " + assembly.position().distanceTo(place[0]));
                    joueur.stopRiding();
                    // Les autres tests retrouvent les definitions enregistrées.
                    runtime.onDefinitionReload(courantes);
                })
                .thenSucceed();
    }

    /**
     * ADR-178 et ADR-175 D5 : un support tient le rang d'un corps de la definition où il est né. À la reliure, il meurt —
     * la collision en refait un contre la definition nouvelle, qui peut avoir moins de corps.
     */
    // Un lot à lui, comme le test des occupants.
    @GameTest(template = "test/plancher", batch = "rechargement_portage", timeoutTicks = 400)
    public static void adr178_UnRechargementOublieLeSupportDeLaDefinitionDAvant(GameTestHelper helper) {
        AxionRuntime runtime = RuntimeAccess.get();
        helper.assertTrue(runtime != null && runtime.outcome() != null, "AXION n'est pas chargé");
        AssetSource courantes = RegisteredContent.source(ContentKind.DEFINITION);
        AssetSource revisee = new AssetSource() {
            @Override
            public List<String> list() {
                return courantes.list();
            }

            @Override
            public byte[] read(String path) throws IOException {
                return CHEMIN_SIEGE.equals(path)
                        ? SIEGE_REVISE.getBytes(StandardCharsets.UTF_8)
                        : courantes.read(path);
            }
        };
        AxionEntity assembly = AssembliesDeTest.poser(
                helper, "axion:test/siege", new Vec3(4.5, DESSUS_DALLE, 4.5), new float[] {0f, 0f, 0f, 1f});
        net.minecraft.world.entity.animal.Pig cochon =
                net.minecraft.world.entity.EntityType.PIG.create(helper.getLevel());
        dev.axion.definition.HeldDefinition[] avant = {null};
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds() && assembly.held() != null,
                        "l'assembly est simulée, sa definition tenue"))
                .thenIdle(20)
                .thenExecute(() -> {
                    cochon.setNoAi(true);
                    helper.getLevel().addFreshEntity(cochon);
                    cochon.moveTo(assembly.getX(), assembly.getY() + 2.0, assembly.getZ(), 0f, 0f);
                    cochon.move(net.minecraft.world.entity.MoverType.SELF, new Vec3(0.0, -2.0, 0.0));
                    helper.assertTrue(CarrySupports.of(cochon) != null, "le cochon repose sur la caisse");
                    avant[0] = assembly.held();
                    runtime.onDefinitionReload(revisee);
                })
                .thenWaitUntil(() -> helper.assertTrue(assembly.held() != avant[0] && assembly.hasPhysicalBounds(),
                        "l'assembly est reliée à la definition rechargée"))
                .thenIdle(2)
                .thenExecute(() -> {
                    boolean oublie = CarrySupports.of(cochon) == null;
                    // Les autres tests retrouvent les definitions enregistrées.
                    runtime.onDefinitionReload(courantes);
                    cochon.discard();
                    helper.assertTrue(oublie, "le support né sur la definition d'avant est oublié");
                })
                .thenSucceed();
    }

    /** Le siège de test avec des variables, révision 1. */
    private static final String SIEGE_NOMME = """
            {
              "schema": 7,
              "asset": "axion:models/test/siege.gltf",
              "kind": "rigid_object",
              "variables": { "phare": { "type": "int", "min": 0, "max": 10, "persist": true },
                             "klaxon": { "type": "bool" } },
              "seats": [ { "name": "conducteur", "node": "siege_g", "role": "driver" },
                         { "name": "passager", "node": "siege_d" } ]
            }
            """;

    /** La révision 2 : les deux variables et le siège passager changent de nom, par une migration. */
    private static final String SIEGE_RENOMME = """
            {
              "schema": 7,
              "asset": "axion:models/test/siege.gltf",
              "kind": "rigid_object",
              "revision": 2,
              "migrations": [ { "from": 1, "rename": {
                  "variables": { "phare": "feux", "klaxon": "trompe" }, "seats": { "passager": "copilote" } } } ],
              "variables": { "feux": { "type": "int", "min": 0, "max": 10, "persist": true },
                             "trompe": { "type": "bool" } },
              "seats": [ { "name": "conducteur", "node": "siege_g", "role": "driver" },
                         { "name": "copilote", "node": "siege_d" } ]
            }
            """;

    /** La révision 2 du siège à deux variables : une troisième, que les états reliés portent en plus. */
    private static final String SIEGE_A_TROIS_VARIABLES = """
            {
              "schema": 7,
              "asset": "axion:models/test/siege.gltf",
              "kind": "rigid_object",
              "revision": 2,
              "variables": { "phare": { "type": "int", "min": 0, "max": 10, "persist": true },
                             "klaxon": { "type": "bool" },
                             "essuie": { "type": "bool" } },
              "seats": [ { "name": "conducteur", "node": "siege_g", "role": "driver" },
                         { "name": "passager", "node": "siege_d" } ]
            }
            """;

    /**
     * ADR-175 D5, CAP-33 : un client reçoit le registre rechargé avant tout état de la forme nouvelle. Un état se décode
     * contre la definition que le client tient : arrivé avant le registre, il se lirait contre l'ancienne. Le joueur
     * simulé passe par le vrai canal ; chaque état reçu dit combien de registres le client avait alors appliqués.
     */
    @GameTest(template = "test/plancher", batch = "rechargement_ordre", timeoutTicks = 400)
    public static void adr175_LeRegistreRechargeArriveAvantLesEtatsRelies(GameTestHelper helper) {
        AxionRuntime runtime = RuntimeAccess.get();
        helper.assertTrue(runtime != null && runtime.outcome() != null, "AXION n'est pas chargé");
        AssetSource courantes = RegisteredContent.source(ContentKind.DEFINITION);
        recharger(runtime, avecLeSiege(courantes, SIEGE_NOMME));
        dev.axion.forge.net.JoueurSimule joueur = dev.axion.forge.net.JoueurSimule.rejoindre(helper.getLevel(),
                "sim-ordre", helper.absoluteVec(new Vec3(4.5, DESSUS_DALLE, 6.5)));
        AxionEntity[] assembly = {null};
        int[] registresAuRechargement = {-1};
        List<dev.axion.forge.net.JoueurSimule.Recu> recus = new ArrayList<>();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(AxionEntities.held("axion:test/siege")
                        .filter(held -> held.definition().root().has("variables")).isPresent(),
                        "la révision 1 est compilée"))
                .thenExecute(() -> assembly[0] = AssembliesDeTest.poser(
                        helper, "axion:test/siege", new Vec3(4.5, DESSUS_DALLE, 4.5), new float[] {0f, 0f, 0f, 1f}))
                .thenWaitUntil(() -> {
                    joueur.tick();
                    recus.addAll(joueur.drainRecus());
                    helper.assertTrue(recus.stream().anyMatch(recu -> recu.handle() == assembly[0].getId()
                            && recu.state().variables().count() == 2), "le client reçoit l'assembly à deux variables");
                })
                .thenExecute(() -> {
                    registresAuRechargement[0] = joueur.registres().size();
                    recus.clear();
                    recharger(runtime, avecLeSiege(courantes, SIEGE_A_TROIS_VARIABLES));
                })
                .thenWaitUntil(() -> {
                    joueur.tick();
                    recus.addAll(joueur.drainRecus());
                    helper.assertTrue(recus.stream().anyMatch(recu -> recu.handle() == assembly[0].getId()
                            && recu.state().variables().count() == 3), "le client reçoit l'assembly reliée");
                })
                .thenExecute(() -> {
                    List<String> fautes = joueur.journal().stream()
                            .filter(ligne -> ligne.startsWith("E-") || ligne.contains("inattendu")).toList();
                    dev.axion.forge.net.JoueurSimule.Recu premier = recus.stream()
                            .filter(recu -> recu.handle() == assembly[0].getId()
                                    && recu.state().variables().count() == 3)
                            .findFirst().orElseThrow();
                    joueur.quitter();
                    assembly[0].discard();
                    // Les autres tests retrouvent les definitions enregistrées.
                    runtime.onDefinitionReload(courantes);
                    helper.assertTrue(premier.registres() > registresAuRechargement[0],
                            "le premier état relié est arrivé avec " + premier.registres()
                                    + " registre(s) appliqué(s), autant qu'avant le rechargement : "
                                    + registresAuRechargement[0]);
                    helper.assertTrue(fautes.isEmpty(), "le client simulé a relevé : " + fautes);
                })
                .thenSucceed();
    }

    /** Ce que fait le rechargement des definitions côté serveur ({@code AxionForgeEntrypoint}) : le registre repart. */
    private static void recharger(AxionRuntime runtime, AssetSource definitions) {
        dev.axion.net.ServerSnapshot avant = runtime.netSnapshot();
        runtime.onDefinitionReload(definitions);
        dev.axion.forge.net.AxionNetwork.onRegistryReloaded(avant, runtime.netSnapshot());
    }

    private static AssetSource avecLeSiege(AssetSource courantes, String definition) {
        return new AssetSource() {
            @Override
            public List<String> list() {
                return courantes.list();
            }

            @Override
            public byte[] read(String path) throws IOException {
                return CHEMIN_SIEGE.equals(path) ? definition.getBytes(StandardCharsets.UTF_8) : courantes.read(path);
            }
        };
    }

    /**
     * ADR-175 D3 et D5 : les renommages d'une migration valent aussi à chaud. L'assembly vivante reprend ses variables —
     * gardées ou non — et le siège de son occupant sous leurs nouveaux noms, comme une sauvegarde relue.
     */
    @GameTest(template = "test/plancher", batch = "rechargement_noms", timeoutTicks = 400)
    public static void adr175_AChaudLesVariablesEtLeSiegeSuiventLeursNouveauxNoms(GameTestHelper helper) {
        AxionRuntime runtime = RuntimeAccess.get();
        helper.assertTrue(runtime != null && runtime.outcome() != null, "AXION n'est pas chargé");
        AssetSource courantes = RegisteredContent.source(ContentKind.DEFINITION);
        runtime.onDefinitionReload(avecLeSiege(courantes, SIEGE_NOMME));
        net.minecraft.server.level.ServerPlayer joueur = SiegesGameTests.joueur(helper, "renomme");
        AxionEntity[] assembly = {null};
        dev.axion.definition.HeldDefinition[] avant = {null};
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(AxionEntities.held("axion:test/siege")
                        .filter(held -> held.definition().root().has("variables")).isPresent(),
                        "la révision 1 est compilée"))
                .thenExecute(() -> assembly[0] = AssembliesDeTest.poser(
                        helper, "axion:test/siege", new Vec3(4.5, DESSUS_DALLE, 4.5), new float[] {0f, 0f, 0f, 1f}))
                .thenWaitUntil(() -> helper.assertTrue(assembly[0].hasPhysicalBounds() && assembly[0].held() != null,
                        "l'assembly est simulée, sa definition tenue"))
                .thenIdle(20)
                .thenExecute(() -> {
                    helper.assertTrue(assembly[0].sit(joueur, 1), "le joueur s'assoit au siège passager");
                    dev.axion.entity.AssemblyVariables variables = assembly[0].variables();
                    variables.set(variables.declared().indexOf("phare"), 7, "essai");
                    variables.set(variables.declared().indexOf("klaxon"), 1, "essai");
                    avant[0] = assembly[0].held();
                    runtime.onDefinitionReload(avecLeSiege(courantes, SIEGE_RENOMME));
                })
                .thenWaitUntil(() -> helper.assertTrue(
                        assembly[0].held() != avant[0] && assembly[0].hasPhysicalBounds(), "l'assembly est reliée"))
                .thenIdle(2)
                .thenExecute(() -> {
                    dev.axion.entity.AssemblyVariables variables = assembly[0].variables();
                    int feux = variables.declared().indexOf("feux");
                    int trompe = variables.declared().indexOf("trompe");
                    double[] lu = {feux < 0 ? -1 : variables.get(feux), trompe < 0 ? -1 : variables.get(trompe)};
                    int siege = assembly[0].seatOf(joueur);
                    joueur.stopRiding();
                    assembly[0].discard();
                    // Les autres tests retrouvent les definitions enregistrées.
                    runtime.onDefinitionReload(courantes);
                    helper.assertTrue(lu[0] == 7 && lu[1] == 1,
                            "les variables suivent leur nom : feux " + lu[0] + ", trompe " + lu[1]);
                    helper.assertTrue(siege == 1, "le passager reste à son siège, renommé « copilote » : " + siege);
                })
                .thenSucceed();
    }

    /**
     * ADR-175 D4, D5 : un modèle qui change sous la même definition relie aussi les assemblies vivantes ; sans quoi leur
     * corps natif et leurs sièges restent ceux de l'ancien modèle, quand le jeu dessine le nouveau. Ici le node du siège
     * conducteur passe de x = -2 à x = -3.
     */
    @GameTest(template = "test/plancher", batch = "rechargement_modele", timeoutTicks = 600)
    public static void adr175_UnModeleQuiChangeRelieLesAssemblies(GameTestHelper helper) {
        AxionRuntime runtime = RuntimeAccess.get();
        helper.assertTrue(runtime != null && runtime.outcome() != null, "AXION n'est pas chargé");
        AssetSource modeles = RegisteredContent.source(ContentKind.MODEL);
        AssetSource deplace = new AssetSource() {
            @Override
            public List<String> list() {
                return modeles.list();
            }

            @Override
            public byte[] read(String path) throws IOException {
                byte[] lu = modeles.read(path);
                if (!path.endsWith("models/test/siege.gltf")) {
                    return lu;
                }
                com.google.gson.JsonObject modele = com.google.gson.JsonParser
                        .parseString(new String(lu, StandardCharsets.UTF_8)).getAsJsonObject();
                for (com.google.gson.JsonElement node : modele.getAsJsonArray("nodes")) {
                    if ("siege_g".equals(node.getAsJsonObject().get("name").getAsString())) {
                        node.getAsJsonObject().add("translation",
                                com.google.gson.JsonParser.parseString("[-3.0, 0.0, 0.0]"));
                    }
                }
                return modele.toString().getBytes(StandardCharsets.UTF_8);
            }
        };
        AxionEntity assembly = AssembliesDeTest.poser(
                helper, "axion:test/siege", new Vec3(4.5, DESSUS_DALLE, 4.5), new float[] {0f, 0f, 0f, 1f});
        dev.axion.definition.HeldDefinition[] avant = {null};
        double[] siege = new double[2];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds() && assembly.held() != null,
                        "l'assembly est simulée, sa definition tenue"))
                .thenIdle(20)
                .thenExecute(() -> {
                    siege[0] = assembly.seatPose(0).x() - assembly.getX();
                    avant[0] = assembly.held();
                    runtime.onAssetReload(deplace);
                })
                .thenWaitUntil(() -> helper.assertTrue(
                        assembly.held() != avant[0] && assembly.hasPhysicalBounds(), "l'assembly est reliée au modèle"))
                .thenIdle(2)
                .thenExecute(() -> {
                    siege[1] = assembly.seatPose(0).x() - assembly.getX();
                    assembly.discard();
                    // Les autres tests retrouvent les modèles enregistrés.
                    runtime.onAssetReload(modeles);
                })
                .thenWaitUntil(() -> helper.assertTrue(AxionEntities.held("axion:test/siege").isPresent(),
                        "le modèle d'origine est recompilé"))
                .thenExecute(() -> helper.assertTrue(
                        Math.abs(siege[0] + 2.0) < 0.05 && Math.abs(siege[1] + 3.0) < 0.05,
                        "le siège suit le modèle : " + siege[0] + " puis " + siege[1]))
                .thenSucceed();
    }

    private static final String MAILLON_B = "axion:test/maillon_b";

    private static final String CHEMIN_MAILLON_B = "axion:axion/definitions/test/maillon_b.json";

    /** Un second maillon, que seul ce test recharge : sa révision et ses migrations. */
    private static AssetSource avecLeMaillonB(AssetSource courantes, int revision, String migrations) {
        String definition = "{\"schema\": 7, \"asset\": \"axion:models/test/maillon.gltf\", \"kind\": \"rigid_object\","
                + " \"physics\": {\"mass\": 20.0}, \"revision\": " + revision + ", \"migrations\": [" + migrations
                + "], \"sockets\": [{\"name\": \"avant\", \"accepts\": [\"rope\"]}, {\"name\": \"arriere\","
                + " \"accepts\": [\"rope\"]}]}";
        return new AssetSource() {
            @Override
            public List<String> list() {
                List<String> chemins = new ArrayList<>(courantes.list());
                chemins.add(CHEMIN_MAILLON_B);
                return chemins;
            }

            @Override
            public byte[] read(String path) throws IOException {
                return CHEMIN_MAILLON_B.equals(path) ? definition.getBytes(StandardCharsets.UTF_8)
                        : courantes.read(path);
            }
        };
    }

    /** {@return le socket de l'autre que tient la seule attache d'une assembly, ou ce qui manque} */
    private static String attacheeA(AxionEntity assembly) {
        java.util.List<dev.axion.api.attach.Attachments.Attachment> attaches =
                ForgeAxionApi.view(assembly).attachments().list();
        return attaches.size() == 1 ? attaches.get(0).otherSocket() : attaches.size() + " attache(s)";
    }

    /**
     * ADR-179 : une attache suit le crochet que l'autre assembly renomme — à chaud, puis alors que l'assembly qui la
     * garde était déchargée pendant le renommage suivant. Chaque révision échange les noms de ses deux crochets : chercher
     * le nom gardé tel quel accrocherait l'autre.
     */
    @GameTest(template = "test/plancher_16", batch = "rechargement_attache", timeoutTicks = 600)
    public static void adr179_UneAttacheSuitLeCrochetRenomme(GameTestHelper helper) {
        AxionRuntime runtime = RuntimeAccess.get();
        helper.assertTrue(runtime != null && runtime.outcome() != null, "AXION n'est pas chargé");
        AssetSource courantes = RegisteredContent.source(ContentKind.DEFINITION);
        String echange = "{\"from\": %d, \"rename\": {\"sockets\": {\"avant\": \"arriere\","
                + " \"arriere\": \"avant\"}}}";
        String premier = String.format(java.util.Locale.ROOT, echange, 1);
        String second = premier + ", " + String.format(java.util.Locale.ROOT, echange, 2);
        runtime.onDefinitionReload(avecLeMaillonB(courantes, 1, ""));
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity[] a = {null};
        AxionEntity[] b = {null};
        net.minecraft.nbt.CompoundTag garde = new net.minecraft.nbt.CompoundTag();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(AxionEntities.held(MAILLON_B).isPresent(),
                        "le maillon B est compilé"))
                .thenExecute(() -> {
                    a[0] = AssembliesDeTest.poser(helper, "axion:test/maillon",
                            new Vec3(6.0, DESSUS_DALLE + 0.05, 8.0), new float[] {0f, 0f, 0f, 1f});
                    b[0] = AssembliesDeTest.poser(helper, MAILLON_B, new Vec3(9.0, DESSUS_DALLE + 0.05, 8.0),
                            new float[] {0f, 0f, 0f, 1f});
                })
                .thenWaitUntil(() -> helper.assertTrue(a[0].hasPhysicalBounds() && b[0].hasPhysicalBounds(),
                        "les deux sont simulées"))
                .thenIdle(20)
                .thenExecute(() -> {
                    dev.axion.api.attach.AttachResult attache = ForgeAxionApi.view(a[0]).attachments()
                            .attach("avant", ForgeAxionApi.view(b[0]), "arriere", "rope");
                    helper.assertTrue(attache.attached(), "attachée : " + attache.message());
                    runtime.onDefinitionReload(avecLeMaillonB(courantes, 2, premier));
                })
                .thenWaitUntil(() -> helper.assertTrue(b[0].definitionRevision() == 2
                        && "avant".equals(attacheeA(a[0])), "à chaud, l'attache suit son crochet, devenu « avant » : B à"
                        + " la révision " + b[0].definitionRevision() + ", accrochée à " + attacheeA(a[0])))
                .thenExecute(() -> {
                    // L'assembly qui garde l'attache est déchargée pendant le renommage suivant.
                    a[0].saveWithoutId(garde);
                    garde.putString("id", net.minecraft.world.entity.EntityType.getKey(a[0].getType()).toString());
                    a[0].remove(net.minecraft.world.entity.Entity.RemovalReason.UNLOADED_TO_CHUNK);
                    runtime.onDefinitionReload(avecLeMaillonB(courantes, 3, second));
                })
                .thenWaitUntil(() -> helper.assertTrue(b[0].definitionRevision() == 3, "B est à la révision 3"))
                .thenIdle(2)
                .thenExecute(() -> {
                    a[0] = (AxionEntity) net.minecraft.world.entity.EntityType.loadEntityRecursive(garde,
                            helper.getLevel(), entite -> entite);
                    helper.assertTrue(helper.getLevel().addFreshEntity(a[0]), "elle revient au monde");
                })
                .thenWaitUntil(() -> helper.assertTrue("arriere".equals(attacheeA(a[0])),
                        "au retour, l'attache suit son crochet, redevenu « arriere » : " + attacheeA(a[0])))
                .thenExecute(() -> {
                    ForgeAxionApi.view(a[0]).attachments().detach("avant");
                    a[0].discard();
                    b[0].discard();
                    runtime.onDefinitionReload(courantes);
                })
                .thenSucceed();
    }

    /** Combien d'assemblies le test de coût relie d'un coup. */
    private static final int POUR_LE_COUT = 24;

    /**
     * ADR-175 D5, le coût : {@value #POUR_LE_COUT} assemblies vivantes d'une definition qui change sont reliées à raison de
     * {@code content.rebind_per_tick} par tick, toutes, et ce que coûte un tick de reliure se mesure — la valeur est
     * écrite au journal, c'est elle que consigne l'ADR.
     */
    // Un lot à lui, comme le test des occupants.
    @GameTest(template = "test/plancher", batch = "rechargement_cout", timeoutTicks = 600)
    public static void adr175_LaReliureDeNAssembliesSeFaitParTickEtSeMesure(GameTestHelper helper) {
        AxionRuntime runtime = RuntimeAccess.get();
        helper.assertTrue(runtime != null && runtime.outcome() != null, "AXION n'est pas chargé");
        AssetSource courantes = RegisteredContent.source(ContentKind.DEFINITION);
        AssetSource revisee = new AssetSource() {
            @Override
            public List<String> list() {
                return courantes.list();
            }

            @Override
            public byte[] read(String path) throws IOException {
                return CHEMIN_SIEGE.equals(path)
                        ? SIEGE_REVISE.getBytes(StandardCharsets.UTF_8)
                        : courantes.read(path);
            }
        };
        List<AxionEntity> lot = new ArrayList<>();
        for (int i = 0; i < POUR_LE_COUT; i++) {
            lot.add(AssembliesDeTest.poser(helper, "axion:test/siege",
                    new Vec3(2.5 + (i % 4) * 1.5, DESSUS_DALLE + 2.0 + (i / 4) * 2.5, 2.5 + (i % 3) * 1.5),
                    new float[] {0f, 0f, 0f, 1f}));
        }
        dev.axion.diag.JavaMetrics.Metric reliees = dev.axion.diag.JavaMetrics.GLOBAL
                .counter(dev.axion.diag.EntityMetrics.PREFIX + "rebound", "count");
        dev.axion.diag.JavaMetrics.Metric duree = dev.axion.diag.JavaMetrics.GLOBAL
                .gauge(dev.axion.diag.EntityMetrics.PREFIX + "rebind_ns", "ns");
        long[] depart = {0L};
        long[] pire = {0L};
        int[] ticks = {0};
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(
                        lot.stream().allMatch(a -> a.hasPhysicalBounds() && a.held() != null),
                        "les assemblies sont simulées"))
                .thenExecute(() -> {
                    depart[0] = reliees.value();
                    runtime.onDefinitionReload(revisee);
                })
                .thenWaitUntil(() -> {
                    if (duree.value() > pire[0]) {
                        pire[0] = duree.value();
                    }
                    ticks[0]++;
                    helper.assertTrue(lot.stream().allMatch(a -> a.definitionRevision() == 2),
                            "les " + POUR_LE_COUT + " assemblies sont reliées à la révision 2");
                })
                .thenExecute(() -> {
                    long n = reliees.value() - depart[0];
                    helper.assertTrue(n >= POUR_LE_COUT, "au moins " + POUR_LE_COUT + " reliures comptées : " + n);
                    helper.assertTrue(lot.stream().noneMatch(AxionEntity::isInert), "aucune n'est devenue inerte");
                    JOURNAL.info("AXION : MESURE reliure — {} assemblies reliées, au plus {} µs"
                            + " pour un tick (content.rebind_per_tick = {}), {} ticks d'attente", n, pire[0] / 1000,
                            runtime.outcome().config().getInt("content.rebind_per_tick"), ticks[0]);
                    lot.forEach(AxionEntity::discard);
                    runtime.onDefinitionReload(courantes);
                })
                .thenSucceed();
    }
}
