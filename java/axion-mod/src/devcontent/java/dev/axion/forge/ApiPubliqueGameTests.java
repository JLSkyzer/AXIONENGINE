package dev.axion.forge;

import dev.axion.api.ApiVersion;
import dev.axion.api.AxionApi;
import dev.axion.api.assembly.Assembly;
import dev.axion.api.attach.AttachResult;
import dev.axion.api.physics.PhysicsService;
import dev.axion.api.physics.RayExclusion;
import dev.axion.api.content.DefinitionRef;
import dev.axion.api.physics.RayHit;
import dev.axion.forge.net.JoueurSimule;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import org.joml.Quaternionf;

/**
 * L'API publique jouée en jeu (ADR-162 D1, tranche 1d) : le fournisseur que {@code ServiceLoader} trouve, et le
 * service des assemblies tel qu'un mod tiers l'appelle — créer, retrouver par l'entité et dans un rayon, lire sa
 * definition et sa transformation, écrire ses données, la retirer ; une definition inconnue refusée.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class ApiPubliqueGameTests {

    /** Hauteur du dessus de la dalle du gabarit {@code test/plancher}, en blocs. */
    private static final double DESSUS_DALLE = 2.0;

    private ApiPubliqueGameTests() {}

    /**
     * Replace une assembly à son départ, arrêtée. Un essai qui la veut en l'air ne sait pas depuis combien de ticks
     * elle tombe quand son emprise arrive : sur une machine chargée, elle aurait touché le sol avant la mesure.
     */
    private static void replacer(Assembly assembly, Vec3 depart, Quaternionf orientation) {
        assembly.teleport(new dev.axion.api.assembly.Transform(depart, new Quaternionf(orientation), new Vec3(1, 1, 1)),
                true);
    }

    /** Les assemblies sont encore en l'air, à un bloc au moins du sol : son frottement fausserait la mesure. */
    private static void enLAir(GameTestHelper helper, Assembly... assemblies) {
        double sol = helper.absoluteVec(new Vec3(0, DESSUS_DALLE, 0)).y;
        for (Assembly one : assemblies) {
            double hauteur = one.entity().getBoundingBox().minY - sol;
            helper.assertTrue(hauteur > 1.0, "les cubes sont encore en l'air au moment de la mesure, sans frottement :"
                    + " le bas de l'un est à " + hauteur + " bloc(s) du sol");
        }
    }

    @GameTest(template = "test/plancher", timeoutTicks = 60)
    public static void lApiCreeRetrouveEtRetireUneAssembly(GameTestHelper helper) {
        AxionApi api = AxionApi.getIfReady().orElse(null);
        helper.assertTrue(api != null, "AxionApi.getIfReady() vide : aucun fournisseur trouvé par ServiceLoader");
        helper.assertTrue(api == AxionApi.get(), "AxionApi.get() ne rend pas le fournisseur mémorisé");
        helper.assertTrue(ApiVersion.CURRENT.equals(api.version()), "version " + api.version());

        Vec3 position = helper.absoluteVec(new Vec3(4.5, DESSUS_DALLE + 2.0, 4.5));
        Quaternionf quart = new Quaternionf().rotateY((float) (Math.PI / 2));
        Assembly assembly = api.assemblies().spawn(helper.getLevel(),
                new DefinitionRef(new ResourceLocation("axion", "test_cube")), position, quart);

        helper.assertTrue(assembly.isValid(), "l'assembly créée n'est pas valide");
        helper.assertTrue(assembly.entity() instanceof AxionEntity, "l'entité n'est pas une AxionEntity");
        helper.assertTrue(assembly.definition().id().toString().equals("axion:test_cube"),
                "definition " + assembly.definition());
        helper.assertTrue(assembly.id().equals(assembly.entity().getUUID()), "l'identifiant n'est pas celui de l'entité");
        helper.assertTrue(assembly.transform().position().distanceTo(position) < 1e-6,
                "position " + assembly.transform().position() + ", attendue " + position);
        helper.assertTrue(assembly.transform().rotation().equals(quart, 1e-5f),
                "orientation " + assembly.transform().rotation() + ", attendue " + quart);

        helper.assertTrue(api.assemblies().byEntity(assembly.entity())
                        .map(found -> found.id().equals(assembly.id())).orElse(false),
                "byEntity ne retrouve pas l'assembly");
        helper.assertTrue(api.assemblies().byEntity(helper.getLevel().getRandomPlayer() == null
                        ? new net.minecraft.world.entity.item.ItemEntity(helper.getLevel(), 0, 0, 0,
                                net.minecraft.world.item.ItemStack.EMPTY)
                        : helper.getLevel().getRandomPlayer()).isEmpty(),
                "byEntity rend une assembly pour une entité qui n'en est pas une");
        Collection<Assembly> proches = api.assemblies().inRange(helper.getLevel(), position, 1.0);
        helper.assertTrue(proches.stream().anyMatch(a -> a.id().equals(assembly.id())),
                "inRange ne trouve pas l'assembly à sa position");
        helper.assertTrue(api.assemblies().inRange(helper.getLevel(), position.add(0, 50, 0), 1.0).stream()
                        .noneMatch(a -> a.id().equals(assembly.id())),
                "inRange trouve l'assembly à 50 blocs de sa position");

        byte[] donnees = "atelier".getBytes(StandardCharsets.UTF_8);
        helper.assertTrue(assembly.customData().put("atelier_test", donnees), "customData refuse l'écriture");
        helper.assertTrue(assembly.customData().get("atelier_test").map(d -> Arrays.equals(d, donnees)).orElse(false),
                "customData ne rend pas ce qui a été écrit");

        boolean refusee = false;
        try {
            api.assemblies().spawn(helper.getLevel(),
                    new DefinitionRef(new ResourceLocation("axion", "test/inexistante_api")), position, quart);
        } catch (IllegalArgumentException attendu) {
            refusee = true;
        }
        helper.assertTrue(refusee, "une definition inconnue n'est pas refusée par IllegalArgumentException");

        assembly.remove();
        helper.assertTrue(!assembly.isValid(), "l'assembly retirée est encore valide");
        assembly.remove();
        helper.succeed();
    }

    /**
     * ADR-191 D3 et D4 : une definition chargée se décrit sans lire de fichier, et les registres résolus se lisent — un
     * matériau avec ce qu'il hérite de son parent, un pneu, un groupe de collision avec ce qu'il heurte.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 100)
    public static void adr191_UneDefinitionEtLesRegistresSeLisent(GameTestHelper helper) {
        var contenu = AxionApi.get().content();
        helper.assertTrue(contenu.describe("axion:test/absente").isEmpty(), "une definition inconnue");
        var balle = entree(contenu.materials(), "axion:test/balle");
        var caoutchouc = entree(contenu.materials(), "axion:rubber");
        helper.assertTrue(balle.get("friction").equals(0.8) && balle.get("restitution_combine").equals("max")
                && balle.get("density").equals(caoutchouc.get("density")), "le matériau hérite : " + balle);
        var pneu = entree(contenu.tires(), "axion:tire/test/usable");
        helper.assertTrue(((java.util.Map<?, ?>) pneu.get("wear")).get("rate").equals(0.5), "le pneu : " + pneu);
        helper.assertTrue(contenu.collisionGroups().contains(new dev.axion.api.content.CollisionGroup(
                "axion:test/fantome", java.util.Optional.of(List.of("world")))),
                "les groupes : " + contenu.collisionGroups());
        helper.succeedWhen(() -> {
            var buggy = contenu.describe("axion:example/buggy").orElseThrow();
            helper.assertTrue(buggy.kind().equals("vehicle")
                    && buggy.seats().stream().anyMatch(s -> s.name().equals("conducteur") && s.driver())
                    && buggy.wheels().size() == 4 && buggy.sockets().contains("attelage")
                    && buggy.variables().stream().anyMatch(v -> v.name().equals("sport") && v.type().equals("bool"))
                    && buggy.events().contains("capot_touche")
                    && buggy.assetPresence() == dev.axion.api.content.DefinitionDescription.AssetPresence.LOADED,
                    "le buggy : " + buggy);
        });
    }

    /**
     * ADR-191 D5 et D6 : un rayon trouve la première assembly, la pièce et le node touchés, des deux façons dont AXION le
     * lance — colliders simulés au serveur, definition posée chez un client — ; un socket se lit à sa place.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 600)
    public static void adr191_UnRayonTrouveLaPieceEtUnSocketSaPlace(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity remorque = AssembliesDeTest.poser(helper, "axion:test/remorque",
                // Tournée de 30° : l'orientation d'un socket n'est pas l'identité.
                new Vec3(8.0, DESSUS_DALLE + 0.3, 8.0), new float[] {0f, 0.25881905f, 0f, 0.9659258f});
        AxionEntity cube = AssembliesDeTest.poser(helper, "axion:test_cube", new Vec3(2.0, DESSUS_DALLE + 8.0, 2.0),
                new float[] {0f, 0f, 0f, 1f});
        // Trois formes écartées sur un même corps : le rang de la forme touchée doit désigner son node.
        AxionEntity banc = AssembliesDeTest.poser(helper, "axion:test/siege", new Vec3(8.0, DESSUS_DALLE + 0.1, 3.0),
                new float[] {0f, 0f, 0f, 1f});
        // Les corps passent par la file des créations (R-1730, R-280) : au milieu d'un lot, ils attendent leur tour. On
        // attend que les colliders répondent, puis qu'ils se posent.
        helper.startSequence().thenWaitUntil(() -> {
            for (AxionEntity assembly : List.of(remorque, cube, banc)) {
                Vec3 centre = assembly.getBoundingBox().getCenter();
                helper.assertTrue(rayonsExacts().raycast(helper.getLevel(), centre.add(0.0, 4.0, 0.0),
                        centre.add(0.0, -4.0, 0.0)).isPresent(), "pas encore de corps : " + assembly.definitionId());
            }
        }).thenExecute(() -> ForgeAxionApi.view(cube).setFrozen(true)).thenExecuteAfter(40, () -> {
            AxionApi api = AxionApi.get();
            Assembly vue = ForgeAxionApi.view(remorque);

            helper.assertTrue(vue.socketNames().equals(List.of("attelage")), "les sockets : " + vue.socketNames());
            var attelage = vue.socket("attelage").orElseThrow();
            var attendu = remorque.nodePose(remorque.sockets().named("attelage").orElseThrow().node());
            var place = attelage.worldPosition();
            helper.assertTrue(attelage.name().equals("attelage") && attelage.isValid() && attelage.misalignment() == 0f
                    && place.distance(attendu.x(), attendu.y(), attendu.z()) < 1e-9,
                    "l'attelage : " + place + " attendu " + attendu);
            var translation = attelage.worldTransform().getTranslation(new org.joml.Vector3f());
            helper.assertTrue(translation.distance((float) attendu.x(), (float) attendu.y(), (float) attendu.z())
                    < 1e-2f, "sa transformation : " + translation);
            float[] tourne = attendu.rotation();
            var rotation = attelage.worldTransform().getNormalizedRotation(new Quaternionf());
            helper.assertTrue(Math.abs(rotation.dot(new Quaternionf(tourne[0], tourne[1], tourne[2], tourne[3]))) > 1.0f - 1e-4f,
                    "son orientation : " + rotation + " attendu " + java.util.Arrays.toString(tourne));
            helper.assertTrue(vue.socket("rien").isEmpty(), "un socket non déclaré");

            var noms = AxionEntities.nodeNames(banc.definitionId()).orElseThrow();
            for (String forme : new String[] {"siege_g", "caisse", "porte_d"}) {
                var pose = banc.nodePose(noms.indexOf(forme));
                Vec3 dessus = new Vec3(pose.x(), banc.getBoundingBox().maxY + 2.0, pose.z());
                var simulee = rayonsExacts().raycast(helper.getLevel(), dessus, dessus.add(0.0, -6.0, 0.0)).orElseThrow(
                        () -> new net.minecraft.gametest.framework.GameTestAssertException("rien au-dessus de " + forme));
                var posee = AssemblyRays.posed(banc, dessus, new Vec3(0.0, -6.0, 0.0));
                helper.assertTrue(posee != null, "la definition posée ne touche pas " + forme);
                var colle = java.util.Optional.of(forme + "_collideur");
                helper.assertTrue(simulee.node().equals(colle)
                        && AssemblyRays.describe(banc, posee).node().equals(colle) && simulee.part().isEmpty(),
                        forme + " : serveur " + simulee + " ; client " + AssemblyRays.describe(banc, posee));
            }

            // Le capot de la remorque est tout entier dans l'enveloppe du châssis : vu d'en haut, c'est elle.
            int node = AxionEntities.nodeNames(remorque.definitionId()).orElseThrow().indexOf("capot");
            var capot = remorque.nodePose(node);
            Vec3 depart = new Vec3(capot.x(), remorque.getBoundingBox().maxY + 3.0, capot.z());
            Vec3 arrivee = depart.add(0.0, -8.0, 0.0);
            var touche = rayonsExacts().raycast(helper.getLevel(), depart, arrivee).orElseThrow(() ->
                    new net.minecraft.gametest.framework.GameTestAssertException("le rayon passe à travers le capot"));
            helper.assertTrue(touche.assembly().id().equals(remorque.getUUID()), "la remorque : " + touche);
            helper.assertTrue(touche.normal().y > 0.7
                    && Math.abs(touche.distance() - (depart.y - touche.point().y)) < 1e-4, "l'impact : " + touche);
            helper.assertTrue(touche.part().equals(java.util.Optional.of("chassis"))
                    && touche.node().equals(java.util.Optional.of("chassis_collider")), "la pièce : " + touche);

            // Un segment court, tout entier dans la boîte élargie de l'assembly, touche aussi.
            Vec3 ras = touche.point().add(0.0, 0.1, 0.0);
            Vec3 sous = touche.point().add(0.0, -0.1, 0.0);
            var emprise = remorque.getBoundingBox().inflate(0.25);
            helper.assertTrue(emprise.contains(ras) && emprise.contains(sous), "le segment court : " + emprise);
            helper.assertTrue(rayonsExacts().raycast(helper.getLevel(), ras, sous).isPresent(),
                    "un segment parti de la boîte ne touche rien");

            var chezLeClient = AssemblyRays.posed(remorque, depart, arrivee.subtract(depart));
            helper.assertTrue(chezLeClient != null, "la definition posée ne touche rien");
            var pose = AssemblyRays.describe(remorque, chezLeClient);
            helper.assertTrue(Math.abs(pose.distance() - touche.distance()) < 1e-3
                    && pose.node().equals(touche.node()) && pose.part().equals(touche.part())
                    && pose.normal().distanceTo(touche.normal()) < 1e-2, "client " + pose + " ; serveur " + touche);

            helper.assertTrue(rayonsExacts().raycast(helper.getLevel(), depart, arrivee, vue).isEmpty(),
                    "la remorque exclue");
            helper.assertTrue(rayonsExacts().raycast(helper.getLevel(), depart.add(20, 0, 0), arrivee.add(20, 0, 0))
                    .isEmpty(), "à côté de tout");
            // Juste au-dessus de la remorque : dans sa boîte élargie, à côté de toutes ses formes.
            var boite = remorque.getBoundingBox();
            Vec3 frole = new Vec3(boite.minX - 1.0, boite.maxY + 0.1, boite.getCenter().z);
            Vec3 plusLoin = new Vec3(boite.maxX + 1.0, boite.maxY + 0.1, boite.getCenter().z);
            helper.assertTrue(rayonsExacts().raycast(helper.getLevel(), frole, plusLoin).isEmpty(),
                    "un rayon qui frôle sans toucher");
            helper.assertTrue(AssemblyRays.posed(remorque, frole, plusLoin.subtract(frole)) == null,
                    "le même chez le client");
            helper.assertTrue(rayonsExacts().raycast(helper.getLevel(), depart, depart).isEmpty(), "un segment nul");
            for (Vec3[] segment : new Vec3[][] {{new Vec3(Double.NaN, 0, 0), arrivee},
                    {depart, new Vec3(0, Double.POSITIVE_INFINITY, 0)}}) {
                boolean refuse = false;
                try {
                    rayonsExacts().raycast(helper.getLevel(), segment[0], segment[1]);
                } catch (IllegalArgumentException attendue) {
                    refuse = true;
                }
                helper.assertTrue(refuse, "un point non fini passe : " + segment[0] + " " + segment[1]);
            }

            Vec3 dedans = touche.point().add(0.0, -0.02, 0.0);
            Vec3 descente = new Vec3(0.0, -3.0, 0.0);
            var interieur = rayonsExacts().raycast(helper.getLevel(), dedans, dedans.add(descente)).orElseThrow();
            var interieurPose = AssemblyRays.posed(remorque, dedans, descente);
            helper.assertTrue(interieur.distance() == 0.0 && interieur.normal().distanceTo(new Vec3(0, 1, 0)) < 1e-6,
                    "parti de l'intérieur : " + interieur);
            helper.assertTrue(interieurPose != null && interieurPose.distance() == 0.0
                    && interieurPose.normal().distanceTo(interieur.normal()) < 1e-6,
                    "parti de l'intérieur chez le client : " + interieurPose);

            // En biais depuis le cœur d'un pavé, la normale reste le rayon retourné : le natif n'en rend aucune pour un
            // départ dans une boîte.
            Vec3 coeur = cube.getBoundingBox().getCenter();
            Vec3 biais = new Vec3(1.0, -3.0, 0.0);
            Vec3 retourne = biais.normalize().reverse();
            var enBiais = rayonsExacts().raycast(helper.getLevel(), coeur, coeur.add(biais)).orElseThrow();
            var enBiaisPose = AssemblyRays.posed(cube, coeur, biais);
            helper.assertTrue(enBiais.distance() == 0.0 && enBiais.normal().distanceTo(retourne) < 1e-6,
                    "en biais depuis l'intérieur : " + enBiais);
            helper.assertTrue(enBiaisPose != null && enBiaisPose.normal().distanceTo(retourne) < 1e-6,
                    "en biais depuis l'intérieur chez le client : " + enBiaisPose);

            // Le cube figé posé sur le chemin : le plus près l'emporte, et exclu, la remorque revient.
            ForgeAxionApi.view(cube).teleport(new dev.axion.api.assembly.Transform(
                    new Vec3(depart.x, depart.y - 1.0, depart.z), new Quaternionf(), new Vec3(1, 1, 1)), true);
            helper.runAfterDelay(5, () -> {
                var devant = rayonsExacts().raycast(helper.getLevel(), depart.add(0, 1, 0), arrivee).orElseThrow();
                helper.assertTrue(devant.assembly().id().equals(cube.getUUID()), "le cube d'abord : " + devant);
                var derriere = rayonsExacts()
                        .raycast(helper.getLevel(), depart.add(0, 1, 0), arrivee, devant.assembly()).orElseThrow();
                helper.assertTrue(derriere.assembly().id().equals(remorque.getUUID()), "puis la remorque : " + derriere);
                remorque.discard();
                helper.assertTrue(!attelage.isValid(), "le socket d'une assembly retirée reste valide");
                helper.succeed();
            });
        });
    }

    /** ADR-193 D2, R-1774 : un rayon traverse tout l'ensemble de l'assembly exclue, dans les deux sens. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 200)
    public static void r1774_UnRayonTraverseLEnsembleDeLExclue(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity a = AssembliesDeTest.poser(
                helper, "axion:test/maillon", new Vec3(6.0, DESSUS_DALLE + 0.05, 4.0), new float[] {0f, 0f, 0f, 1f});
        AxionEntity b = AssembliesDeTest.poser(
                helper, "axion:test/maillon", new Vec3(7.2, DESSUS_DALLE + 0.05, 4.0), new float[] {0f, 0f, 0f, 1f});
        AxionEntity seul = AssembliesDeTest.poser(
                helper, "axion:test/maillon", new Vec3(11.0, DESSUS_DALLE + 0.05, 4.0), new float[] {0f, 0f, 0f, 1f});
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(
                        a.hasPhysicalBounds() && b.hasPhysicalBounds() && seul.hasPhysicalBounds(),
                        "les maillons sont simulés"))
                .thenIdle(20)
                .thenExecute(() -> {
                    var attache = ForgeAxionApi.view(a).attachments().attach("avant", ForgeAxionApi.view(b), "arriere",
                            "rope");
                    helper.assertTrue(
                            attache.status() == AttachResult.Status.ATTACHED,
                            "attachés : " + attache.message());
                })
                .thenIdle(20)
                .thenExecute(() -> {
                    var rayons = rayonsExacts();
                    Assembly vueA = ForgeAxionApi.view(a);
                    for (var cas : List.of(
                            new Cas(b, vueA, RayExclusion.ASSEMBLY, true),
                            new Cas(b, vueA, RayExclusion.ENSEMBLE, false),
                            new Cas(a, ForgeAxionApi.view(b), RayExclusion.ENSEMBLE, false),
                            new Cas(seul, vueA, RayExclusion.ENSEMBLE, true),
                            new Cas(b, null, RayExclusion.ENSEMBLE, true))) {
                        Vec3 centre = cas.visee().getBoundingBox().getCenter();
                        var touche = rayons.raycast(helper.getLevel(), centre.add(0.0, 3.0, 0.0), centre,
                                cas.exclue(), cas.portee());
                        helper.assertTrue(cas.touchee()
                                        ? touche.isPresent() && touche.get().assembly().id().equals(cas.visee().getUUID())
                                        : touche.isEmpty(),
                                "vers " + cas.visee().getX() + " sans " + cas.portee() + " : " + touche);
                    }
                })
                .thenSucceed();
    }

    /** ADR-193 D3, R-1775 : le budget du tick épuisé, le rayon ne teste que les boîtes et le dit. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 200)
    public static void r1775_LeBudgetEpuiseLeRayonSeDitApproche(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity remorque = AssembliesDeTest.poser(helper, "axion:test/remorque",
                new Vec3(8.0, DESSUS_DALLE + 0.3, 8.0), new float[] {0f, 0f, 0f, 1f});
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(remorque.hasPhysicalBounds(), "la remorque est simulée"))
                .thenIdle(20)
                .thenExecute(() -> {
                    var level = helper.getLevel();
                    var rayons = AxionApi.get().physics();
                    AABB boite = remorque.getBoundingBox();
                    Vec3 depart = new Vec3(boite.getCenter().x, boite.maxY + 3.0, boite.getCenter().z);
                    Vec3 arrivee = depart.add(0.0, -8.0, 0.0);
                    var exact = rayonsExacts().raycast(level, depart, arrivee).orElseThrow();
                    helper.assertTrue(!exact.approximate() && exact.part().isPresent(), "exact : " + exact);
                    var budget = AssemblyRays.budgetOf(false);
                    long tick = AssemblyRays.budgetTick(level);
                    try {
                        budget.spend(tick, Long.MAX_VALUE, 1);
                        var approche = rayons.raycast(level, depart, arrivee).orElseThrow();
                        helper.assertTrue(approche.approximate() && approche.node().isEmpty()
                                        && approche.part().isEmpty()
                                        && Math.abs(approche.point().y - boite.maxY) < 1e-6
                                        && approche.assembly().id().equals(remorque.getUUID()),
                                "approché : " + approche + ", boîte " + boite);
                        // Loin au-dessus : à côté, les boîtes des essais voisins seraient sur le chemin.
                        var haut = rayons.raycast(level, depart.add(0, 60, 0), depart.add(0, 52, 0));
                        helper.assertTrue(haut.isEmpty(), "loin au-dessus de tout, rien non plus : " + haut);
                    } finally {
                        // Les autres essais du même tick gardent leurs rayons exacts.
                        budget.forget();
                    }
                    var apres = rayons.raycast(level, depart, arrivee).orElseThrow();
                    helper.assertTrue(!apres.approximate(), "le budget oublié : " + apres);
                })
                .thenSucceed();
    }

    /**
     * {@return le service des rayons, le budget du tick remis à zéro avant chacun} Un essai qui juge la forme exacte ne
     * dépend pas du temps qu'ont pris les rayons précédents du tick, les siens ou ceux d'un autre essai (R-1775).
     */
    static PhysicsService rayonsExacts() {
        return new PhysicsService() {
            @Override
            public Optional<RayHit> raycast(Level level, Vec3 from, Vec3 to, Assembly excluded) {
                return raycast(level, from, to, excluded, RayExclusion.ASSEMBLY);
            }

            @Override
            public Optional<RayHit> raycast(Level level, Vec3 from, Vec3 to, Assembly excluded,
                    RayExclusion exclusion) {
                AssemblyRays.budgetOf(level.isClientSide()).forget();
                return AxionApi.get().physics().raycast(level, from, to, excluded, exclusion);
            }
        };
    }

    /** Un rayon vers {@code visee}, qui exclut {@code exclue} sur la portée donnée, et ce qu'il doit toucher. */
    private record Cas(AxionEntity visee, Assembly exclue, RayExclusion portee, boolean touchee) {}

    private static java.util.Map<String, Object> entree(List<dev.axion.api.content.RegistryEntry> entrees, String id) {
        return entrees.stream().filter(e -> e.id().equals(id)).findFirst()
                .orElseThrow(() -> new net.minecraft.gametest.framework.GameTestAssertException(
                        id + " absent de " + entrees.stream().map(dev.axion.api.content.RegistryEntry::id).toList()))
                .values();
    }

    /**
     * CAP-11 (23.2) : un mod pousse une assembly et lit sa vitesse. Au centre de masse, elle part sans tourner ; à
     * côté, elle tourne autour de la verticale, du côté et de la mesure que donne le bras de levier — même tournée d'un
     * quart de tour, ce qui prouve que le point du monde est bien ramené au corps. Les deux cubes sont en l'air, sans
     * frottement.
     */
    /**
     * ADR-191 D1 et D2 : sur un serveur qui simule, le moteur se dit en marche — nominal, ou dégradé avec sa cause sous
     * la charge des essais —, et une métrique du pas physique se lit par son nom.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 100)
    public static void adr191_LEtatEtLesMetriquesSeLisent(GameTestHelper helper) {
        AxionApi api = AxionApi.get();
        helper.runAfterDelay(5, () -> {
            helper.assertTrue(api.state() != dev.axion.api.RuntimeState.DISABLED,
                    "le moteur tourne : " + api.stateCauses());
            helper.assertTrue(api.stateCauses().isEmpty() == (api.state() == dev.axion.api.RuntimeState.READY),
                    "des causes quand, et seulement quand, il n'est pas nominal : " + api.state() + " "
                            + api.stateCauses());
            var pas = api.diagnostics().metric("axion.sim.step_ns");
            helper.assertTrue(pas.isPresent() && pas.get().kind() == dev.axion.api.diag.MetricReading.Kind.DURATION
                    && pas.get().count().orElse(0) > 0, "le pas physique est mesuré : " + pas);
            helper.assertTrue(api.diagnostics().metric("axion.inexistante").isEmpty(), "une métrique inconnue");
            helper.succeed();
        });
    }

    /** Fait naître un cube en l'air, au centre du plancher, et attend qu'il soit simulé. */
    private static Assembly cubeEnLAir(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        return AxionApi.get().assemblies().spawn(helper.getLevel(),
                new DefinitionRef(new ResourceLocation("axion", "test_cube")),
                helper.absoluteVec(new Vec3(8.0, DESSUS_DALLE + 6.0, 8.0)), new Quaternionf());
    }

    /**
     * ADR-211 D1, D10 : une vitesse maximale forcée et une vitesse imposée dans le même tick — la borne part au natif
     * avant la vitesse, qui n'est donc pas ramenée aux 300 m/s de R-180.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 100)
    public static void adr211_LaBorneDuTickPassePremier(GameTestHelper helper) {
        Assembly cube = cubeEnLAir(helper);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(((AxionEntity) cube.entity()).hasPhysicalBounds(),
                        "le cube est simulé"))
                .thenExecute(() -> {
                    cube.forceMaxSpeed("axion_test:borne", 600.0);
                    cube.setLinearVelocity(new Vec3(500, 0, 0));
                })
                .thenIdle(1)
                .thenExecute(() -> helper.assertTrue(cube.linearVelocity().length() > 450,
                        "la borne de 600 m/s valait déjà quand la vitesse de 500 m/s est partie : "
                                + cube.linearVelocity()))
                .thenSucceed();
    }

    /**
     * ADR-211 D5, T5 : au-delà de 680 m/s, le plafond de la dimension borne même une cause qui force Mach 10 ; relevé par
     * le mod de la dimension, il laisse passer 1 000 m/s.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 100)
    public static void adr211_AuDelaDe680LePlafondDeLaDimensionBorne(GameTestHelper helper) {
        Assembly cube = cubeEnLAir(helper);
        PhysicsService physique = AxionApi.get().physics();
        net.minecraft.resources.ResourceKey<Level> dimension = helper.getLevel().dimension();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(((AxionEntity) cube.entity()).hasPhysicalBounds(),
                        "le cube est simulé"))
                .thenExecute(() -> {
                    helper.assertTrue(physique.dimensionSpeedCap(helper.getLevel()).metresPerSecond() == 680,
                            "le défaut d'une dimension : " + physique.dimensionSpeedCap(helper.getLevel()));
                    cube.forceMaxSpeed("axion_test:mach10", 3400.0);
                    cube.setLinearVelocity(new Vec3(1000, 0, 0));
                })
                .thenIdle(1)
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(cube.linearVelocity().length() - 680) < 1.0,
                            "bornée au plafond de la dimension : " + cube.linearVelocity());
                    helper.assertTrue(cube.speedLimit().source() == dev.axion.api.physics.SpeedLimit.Source.DIMENSION,
                            "la source dite : " + cube.speedLimit());
                    physique.setDimensionSpeedCap(dimension, java.util.OptionalDouble.of(5000));
                    cube.setLinearVelocity(new Vec3(1000, 0, 0));
                })
                .thenIdle(1)
                .thenExecute(() -> {
                    physique.setDimensionSpeedCap(dimension, java.util.OptionalDouble.empty());
                    helper.assertTrue(Math.abs(cube.linearVelocity().length() - 1000) < 5.0,
                            "le plafond relevé laisse passer 1 000 m/s : " + cube.linearVelocity());
                })
                .thenSucceed();
    }

    /**
     * CAP-114, ADR-211 D10 : la masse, le centre de masse et l'inertie d'une assembly se lisent par l'API ; pour le cube
     * de test, une boîte pleine, le tenseur est diagonal dans son repère et symétrique ; hors du thread autoritatif, refusé.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 100)
    public static void adr211_LaMasseEtLInertieSeLisent(GameTestHelper helper) {
        Assembly cube = cubeEnLAir(helper);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(((AxionEntity) cube.entity()).hasPhysicalBounds(),
                        "le cube est simulé"))
                .thenExecute(() -> {
                    dev.axion.api.physics.MassProperties masse = cube.massProperties().orElseThrow();
                    helper.assertTrue(masse.mass() > 0, "une masse : " + masse);
                    helper.assertTrue(masse.centerOfMass().distanceTo(cube.transform().position()) < 1.0,
                            "le centre de masse est dans le cube : " + masse.centerOfMass());
                    org.joml.Matrix3dc i = masse.inertia();
                    helper.assertTrue(i.m00() > 0 && i.m11() > 0 && i.m22() > 0, "une inertie positive : " + i);
                    helper.assertTrue(Math.abs(i.m01() - i.m10()) < 1e-6 * i.m00(), "symétrique : " + i);
                    try {
                        java.util.concurrent.CompletableFuture.supplyAsync(cube::massProperties).join();
                        helper.fail("lue hors du thread autoritatif sans refus");
                    } catch (java.util.concurrent.CompletionException refus) {
                        helper.assertTrue(refus.getCause() instanceof IllegalStateException, "refusée : "
                                + refus.getCause());
                    }
                })
                .thenSucceed();
    }

    /** ADR-211 D4 : la vitesse maximale se lit au serveur sur le thread autoritatif, nulle part ailleurs. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 100)
    public static void adr211_LaVitesseMaximaleSeLitSurLeThreadAutoritatif(GameTestHelper helper) {
        Assembly cube = cubeEnLAir(helper);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(((AxionEntity) cube.entity()).hasPhysicalBounds(),
                        "le cube est simulé"))
                .thenExecute(() -> {
                    helper.assertTrue(cube.speedLimit().metresPerSecond() == 300, "R-180 : " + cube.speedLimit());
                    java.util.concurrent.CompletableFuture<Object> ailleurs =
                            java.util.concurrent.CompletableFuture.supplyAsync(cube::speedLimit);
                    try {
                        ailleurs.join();
                        helper.fail("lue hors du thread autoritatif sans refus");
                    } catch (java.util.concurrent.CompletionException refus) {
                        helper.assertTrue(refus.getCause() instanceof IllegalStateException,
                                "refusée : " + refus.getCause());
                    }
                })
                .thenSucceed();
    }

    @GameTest(template = "test/plancher_16", timeoutTicks = 100)
    public static void cap11_UnModPousseUneAssemblyEtLitSaVitesse(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionApi api = AxionApi.get();
        DefinitionRef cube = new DefinitionRef(new ResourceLocation("axion", "test_cube"));
        Vec3 departDroit = helper.absoluteVec(new Vec3(4.0, DESSUS_DALLE + 5.0, 8.0));
        Vec3 departDecale = helper.absoluteVec(new Vec3(11.0, DESSUS_DALLE + 5.0, 8.0));
        Quaternionf quart = new Quaternionf().rotateY((float) (Math.PI / 2));
        Assembly droit = api.assemblies().spawn(helper.getLevel(), cube, departDroit, new Quaternionf());
        Assembly decale = api.assemblies().spawn(helper.getLevel(), cube, departDecale, quart);
        // Le côté du cube, lu à l'orientation identité.
        double[] cote = {0.0};
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(((AxionEntity) droit.entity()).hasPhysicalBounds()
                        && ((AxionEntity) decale.entity()).hasPhysicalBounds(), "les cubes sont simulés"))
                .thenExecute(() -> {
                    replacer(droit, departDroit, new Quaternionf());
                    replacer(decale, departDecale, quart);
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    cote[0] = droit.entity().getBoundingBox().getXsize();
                    droit.applyImpulse(new Vec3(0, 0, 3000), null);
                    Vec3 point = decale.transform().position().add(0.5 * cote[0], 0, 0);
                    decale.applyImpulse(new Vec3(0, 0, 3000), point);
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    enLAir(helper, droit, decale);
                    Vec3 v = droit.linearVelocity();
                    helper.assertTrue(v.z > 0.05 && Math.abs(v.x) < 0.02, "le cube poussé au centre part droit : " + v);
                    helper.assertTrue(droit.angularVelocity().length() < 0.05,
                            "sans tourner : " + droit.angularVelocity());
                    Vec3 u = decale.linearVelocity();
                    Vec3 w = decale.angularVelocity();
                    helper.assertTrue(Math.abs(u.z - v.z) < 0.1 * v.z, "la même impulsion, la même vitesse : " + u);
                    // Cube plein : I = m c² / 6 ; bras c / 2 vers +X, impulsion vers +Z : ω = -3 v / c autour de Y.
                    double attendu = -3.0 * u.z / cote[0];
                    helper.assertTrue(Math.abs(w.y - attendu) < 0.2 * Math.abs(attendu),
                            "il tourne de " + w.y + " rad/s, attendu " + attendu + " (côté " + cote[0] + ")");
                    droit.remove();
                    decale.remove();
                })
                .thenSucceed();
    }

    /**
     * ADR-183 D1 (CAP-11) : une force et un couple donnés à chaque tick poussent et font tourner ; la même poussée en une
     * impulsion donne la même vitesse ; arrêtés, ils ne persistent pas. Les cubes sont en l'air, sans frottement : replacés
     * à leur départ avant la poussée, et contrôlés en l'air à la mesure.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 100)
    public static void adr183_UneForceTenueUnTickPousseEtNePersistePas(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionApi api = AxionApi.get();
        DefinitionRef cube = new DefinitionRef(new ResourceLocation("axion", "test_cube"));
        Assembly[] cubes = new Assembly[3];
        Vec3[] departs = new Vec3[cubes.length];
        for (int i = 0; i < cubes.length; i++) {
            departs[i] = helper.absoluteVec(new Vec3(3.0 + 5.0 * i, DESSUS_DALLE + 12.0, 8.0));
            cubes[i] = api.assemblies().spawn(helper.getLevel(), cube, departs[i], new Quaternionf());
        }
        // Les ticks de poussée restants ; la force vaut F × 0,05 s à chacun.
        int[] poussees = {0};
        helper.onEachTick(() -> {
            if (poussees[0] > 0) {
                poussees[0]--;
                cubes[0].applyForce(new Vec3(0, 0, 6000), null);
                cubes[2].applyTorque(new Vec3(0, 1500, 0));
            }
        });
        double[] avant = new double[2];
        helper.startSequence()
                .thenWaitUntil(() -> {
                    for (Assembly one : cubes) {
                        helper.assertTrue(((AxionEntity) one.entity()).hasPhysicalBounds(), "les cubes sont simulés");
                    }
                })
                .thenExecute(() -> {
                    for (int i = 0; i < cubes.length; i++) {
                        replacer(cubes[i], departs[i], new Quaternionf());
                    }
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    poussees[0] = 10;
                    cubes[1].applyImpulse(new Vec3(0, 0, 3000), null);
                })
                .thenIdle(13)
                .thenExecute(() -> {
                    Vec3 force = cubes[0].linearVelocity();
                    Vec3 impulsion = cubes[1].linearVelocity();
                    helper.assertTrue(impulsion.z > 0.05 && Math.abs(force.z - impulsion.z) < 0.1 * impulsion.z,
                            "dix ticks de 6000 N valent 3000 N·s : " + force + " pour " + impulsion);
                    helper.assertTrue(cubes[2].angularVelocity().y > 0.1,
                            "le couple fait tourner : " + cubes[2].angularVelocity());
                    avant[0] = force.z;
                    avant[1] = cubes[2].angularVelocity().y;
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    enLAir(helper, cubes);
                    helper.assertTrue(Math.abs(cubes[0].linearVelocity().z - avant[0]) < 0.02 * avant[0],
                            "la force ne persiste pas : " + cubes[0].linearVelocity().z + " après " + avant[0]);
                    helper.assertTrue(Math.abs(cubes[2].angularVelocity().y - avant[1]) < 0.05 * avant[1],
                            "le couple ne persiste pas : " + cubes[2].angularVelocity().y + " après " + avant[1]);
                    boolean refuse = false;
                    try {
                        cubes[0].applyForce(new Vec3(Double.NaN, 0, 0), null);
                    } catch (IllegalArgumentException attendu) {
                        refuse = true;
                    }
                    helper.assertTrue(refuse, "une force non finie est refusée");
                    for (Assembly one : cubes) {
                        one.remove();
                    }
                })
                .thenSucceed();
    }

    /**
     * ADR-173 D1 (CAP-43) : au serveur, un mod lit les sources procédurales d'une assembly par leur nom
     * ({@code Assembly.source}), et un contrôleur de même ({@code VehicleView.source}) — le monde au point de
     * l'assembly, son véhicule, ses variables ; un nom inconnu lève.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void adr173_LesSourcesSeLisentAuServeur(GameTestHelper helper) {
        Assembly assembly = AxionApi.get().assemblies().spawn(helper.getLevel(),
                new DefinitionRef(new ResourceLocation("axion", "test/vehicule_controle")),
                helper.absoluteVec(new Vec3(4.5, DESSUS_DALLE + 0.6, 4.5)), new Quaternionf());
        AxionEntity entity = (AxionEntity) assembly.entity();
        helper.succeedWhen(() -> {
            dev.axion.entity.VehicleSnapshot vue = entity.vehicleSnapshot();
            helper.assertTrue(vue != null && entity.netState() != null, "le véhicule n'est pas encore simulé");
            net.minecraft.server.level.ServerLevel monde = helper.getLevel();
            float heure = dev.axion.render.ProceduralTracks.worldTime(monde.getDayTime());
            helper.assertTrue(Math.abs(assembly.source("world.time") - heure) < 1e-6,
                    "world.time " + assembly.source("world.time") + ", attendu " + heure);
            helper.assertTrue(Math.abs(assembly.source("world.rain") - monde.getRainLevel(1f)) < 1e-6,
                    "world.rain " + assembly.source("world.rain"));
            int ciel = monde.getBrightness(net.minecraft.world.level.LightLayer.SKY, entity.blockPosition());
            helper.assertTrue(assembly.source("world.sky_light") == ciel,
                    "world.sky_light " + assembly.source("world.sky_light") + ", attendu " + ciel);
            helper.assertTrue(assembly.source("var.compteur") == vue.variable("compteur"),
                    "var.compteur " + assembly.source("var.compteur") + ", attendu " + vue.variable("compteur"));
            helper.assertTrue(vue.source("world.time") == assembly.source("world.time"),
                    "le contrôleur et le mod lisent la même heure");
            helper.assertTrue(Math.abs(vue.source("engine.rpm") - vue.rpm()) < 5.0,
                    "engine.rpm " + vue.source("engine.rpm") + ", régime de la vue " + vue.rpm());
            boolean refusee = false;
            try {
                assembly.source("meteo.pluie");
            } catch (IllegalArgumentException attendu) {
                refusee = attendu.getMessage().contains("meteo.pluie");
            }
            helper.assertTrue(refusee, "un nom inconnu ne lève pas IllegalArgumentException en se nommant");
        });
    }

    /**
     * ADR-190 D3 (CAP-11) : ce qu'un mod écrit sous son espace de noms part aux clients qui suivent l'assembly — au
     * début du suivi, puis quand les octets changent, une fois. Un autre espace de noms reste au serveur, une valeur
     * au-delà de {@code net.max_synced_custom_bytes} est refusée sans rien changer, un retrait part comme tel, et qui
     * commence à suivre plus tard reçoit la valeur du moment.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void adr190_LesDonneesDUnModArriventAQuiSuitLAssembly(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        Assembly assembly = AxionApi.get().assemblies().spawn(helper.getLevel(),
                new DefinitionRef(new ResourceLocation("axion", "test_cube")),
                helper.absoluteVec(new Vec3(4.5, DESSUS_DALLE + 0.6, 4.5)), new Quaternionf());
        int entite = assembly.entity().getId();
        helper.assertTrue(assembly.customData().put("axion", octets("un")), "écriture avant tout suivi refusée");
        helper.assertTrue(assembly.customData().put("atelier_test", new byte[2048]),
                "le plafond d'envoi ne vaut pas pour un espace de noms qui ne part pas");
        JoueurSimule premier = JoueurSimule.rejoindre(
                helper.getLevel(), "donnees_premier", helper.absoluteVec(new Vec3(4.0, DESSUS_DALLE, 7.0)));
        List<String> chezLePremier = new ArrayList<>();
        List<String> chezLeSecond = new ArrayList<>();
        JoueurSimule[] second = {null};
        int[] etape = {0};
        int[] depuis = {0};
        helper.onEachTick(() -> {
            premier.tick();
            relever(premier, entite, chezLePremier);
            if (second[0] != null) {
                second[0].tick();
                relever(second[0], entite, chezLeSecond);
            }
            if (etape[0] == 0 && chezLePremier.equals(List.of("un"))) {
                helper.assertTrue(assembly.customData().put("axion", octets("deux")), "changement refusé");
                etape[0] = 1;
            } else if (etape[0] == 1 && chezLePremier.equals(List.of("un", "deux"))) {
                helper.assertTrue(assembly.customData().put("axion", octets("deux")), "écriture identique refusée");
                helper.assertTrue(!assembly.customData().put("axion", new byte[1025]),
                        "une valeur de plus de net.max_synced_custom_bytes est admise");
                helper.assertTrue(assembly.customData().get("axion").map(d -> Arrays.equals(d, octets("deux")))
                        .orElse(false), "le refus a changé la valeur");
                depuis[0] = (int) helper.getTick();
                etape[0] = 2;
            } else if (etape[0] == 2 && helper.getTick() >= depuis[0] + 10) {
                helper.assertTrue(chezLePremier.equals(List.of("un", "deux")),
                        "ni l'écriture identique ni la refusée ne repartent : " + chezLePremier);
                second[0] = JoueurSimule.rejoindre(
                        helper.getLevel(), "donnees_second", helper.absoluteVec(new Vec3(5.0, DESSUS_DALLE, 7.0)));
                etape[0] = 3;
            } else if (etape[0] == 3 && chezLeSecond.equals(List.of("deux"))) {
                assembly.customData().remove("axion");
                etape[0] = 4;
            } else if (etape[0] == 4 && chezLePremier.equals(List.of("un", "deux", "(retiré)"))
                    && chezLeSecond.equals(List.of("deux", "(retiré)"))) {
                etape[0] = 5;
            }
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(etape[0] == 5, "étape " + etape[0] + ", premier " + chezLePremier
                    + ", second " + chezLeSecond);
            premier.quitter();
            second[0].quitter();
            assembly.remove();
        });
    }

    private static byte[] octets(String texte) {
        return texte.getBytes(StandardCharsets.UTF_8);
    }

    /** Ajoute à un relevé les données reçues d'une entité, sous « axion » ; tout autre espace de noms s'y nomme. */
    private static void relever(JoueurSimule joueur, int entite, List<String> releve) {
        for (dev.axion.net.CustomDataMessage.Entry entree : joueur.drainDonneesDeMods()) {
            if (entree.entity() != entite) {
                continue;
            }
            String valeur = entree.data() == null ? "(retiré)" : new String(entree.data(), StandardCharsets.UTF_8);
            releve.add(entree.namespace().equals("axion") ? valeur : entree.namespace() + " : " + valeur);
        }
    }
}
