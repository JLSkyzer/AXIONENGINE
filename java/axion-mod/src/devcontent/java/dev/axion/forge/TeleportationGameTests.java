package dev.axion.forge;

import dev.axion.api.assembly.Assembly;
import dev.axion.api.attach.AttachResult;
import dev.axion.api.attach.AttachmentListener;
import dev.axion.content.ContentRegistry.AttachmentListenerEntry;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/** ADR-183 D2 (CAP-34) : une assembly se téléporte avec ce qui lui est attaché. */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class TeleportationGameTests {

    /** Le dessus de la dalle du gabarit, en coordonnées du test. */
    private static final double DESSUS_DALLE = 2.0;

    private static final float[] DROIT = {0f, 0f, 0f, 1f};

    private static final String MAILLON = "axion:test/maillon";

    private TeleportationGameTests() {}

    /** Après chaque lot par défaut : un joueur simulé qu'un test a laissé ne pèse pas sur les lots suivants. */
    @net.minecraft.gametest.framework.AfterBatch(batch = "defaultBatch")
    public static void aucunJoueurSimuleNeSurvitAuLot(net.minecraft.server.level.ServerLevel monde) {
        int restes = dev.axion.forge.net.JoueurSimule.quitterLesRestants();
        if (restes > 0) {
            org.slf4j.LoggerFactory.getLogger("AXION test").warn("{} joueur(s) simulé(s) laissé(s) par le lot", restes);
        }
    }

    /**
     * {@code /axion tp} pose le maillon tracteur à la position demandée, tourné au lacet demandé ; l'attelé le suit à sa
     * place relative, la corde tient, et l'ancre à un bloc est défaite, cause {@code teleported}.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 200)
    public static void adr183_laCommandeTeleporteLEnsembleEtDefaitLesAncres(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity a = AssembliesDeTest.poser(helper, MAILLON, new Vec3(4.5, DESSUS_DALLE + 0.05, 4.0), DROIT);
        AxionEntity b = AssembliesDeTest.poser(helper, MAILLON, new Vec3(4.5, DESSUS_DALLE + 0.05, 6.0), DROIT);
        BlockPos ancre = helper.absolutePos(new BlockPos(4, (int) DESSUS_DALLE + 4, 8));
        MinecraftServer serveur = helper.getLevel().getServer();
        List<String> causes = new ArrayList<>();
        List<AttachmentListenerEntry> avant = AttachmentRuntime.publishedListeners();
        AttachmentListener ecouteur = new AttachmentListener() {
            @Override
            public void detached(Assembly assembly, String socket, java.util.Optional<Assembly> other,
                    String otherSocket, String cause) {
                if (assembly.entity() == a || assembly.entity() == b) {
                    causes.add(cause);
                }
            }
        };
        Vec3 arrivee = helper.absoluteVec(new Vec3(10.5, DESSUS_DALLE + 0.3, 10.5));
        Vec3[] ecart = new Vec3[1];
        org.joml.Quaternionf[] avantLeSaut = new org.joml.Quaternionf[1];
        helper.startSequence()
                // La création native s'étale sous budget (R-1730) : la scène attend que les deux corps existent.
                .thenWaitUntil(() -> helper.assertTrue(a.hasPhysicalBounds() && b.hasPhysicalBounds(), "simulés"))
                .thenIdle(10)
                .thenExecute(() -> {
                    List<AttachmentListenerEntry> avec = new ArrayList<>(avant);
                    avec.add(new AttachmentListenerEntry("essai", ecouteur));
                    AttachmentRuntime.publishListeners(avec);
                    AttachResult corde = ForgeAxionApi.view(a).attachments()
                            .attach("avant", ForgeAxionApi.view(b), "arriere", "rope");
                    helper.assertTrue(corde.status() == AttachResult.Status.ATTACHED, "corde : " + corde.message());
                    AttachResult ancrage = ForgeAxionApi.view(b).attachments()
                            .anchor("avant", ancre.getX(), ancre.getY(), ancre.getZ());
                    helper.assertTrue(ancrage.status() == AttachResult.Status.ATTACHED, "ancre : " + ancrage.message());
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    ecart[0] = b.position().subtract(a.position());
                    avantLeSaut[0] = a.orientation();
                    String commande = String.format(java.util.Locale.ROOT, "axion tp %s %.3f %.3f %.3f 90",
                            a.getUUID(), arrivee.x, arrivee.y, arrivee.z);
                    List<String> reponse = ParametresGameTests.commande(serveur, commande);
                    helper.assertTrue(reponse.size() == 1 && reponse.get(0).contains("téléportée"), "réponse : " + reponse);
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    double a1 = a.position().subtract(arrivee).horizontalDistance();
                    helper.assertTrue(a1 < 0.3, "le tracteur est arrivé : à " + a1 + " bloc");
                    // Le mouvement de la racine : de son orientation d'avant à celle du lacet 90, droite.
                    org.joml.Quaternionf tour = new org.joml.Quaternionf().rotationY((float) (Math.PI / 2))
                            .mul(new org.joml.Quaternionf(avantLeSaut[0]).conjugate());
                    org.joml.Vector3f tourne = tour.transform(new org.joml.Vector3f(
                            (float) ecart[0].x, (float) ecart[0].y, (float) ecart[0].z));
                    Vec3 attendu = new Vec3(tourne.x, tourne.y, tourne.z);
                    Vec3 relatif = b.position().subtract(a.position());
                    helper.assertTrue(relatif.distanceTo(attendu) < 0.4,
                            "l'attelé le suit, à sa place relative tournée : " + relatif + " pour " + attendu);
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    try {
                        double a2 = a.position().subtract(arrivee).horizontalDistance();
                        helper.assertTrue(a2 < 1.0, "le tracteur reste à l'arrivée : à " + a2 + " bloc");
                        helper.assertTrue(ForgeAxionApi.view(a).attachments().list().size() == 1, "la corde tient");
                        helper.assertTrue(ForgeAxionApi.view(b).attachments().list().size() == 1,
                                "l'ancre est défaite : " + ForgeAxionApi.view(b).attachments().list());
                        helper.assertTrue(causes.contains("teleported"), "cause : " + causes);
                    } finally {
                        AttachmentRuntime.publishListeners(avant);
                    }
                    a.discard();
                    b.discard();
                })
                .thenSucceed();
    }

    /**
     * Téléportée avant que le moteur ne simule ses membres (leur création native s'étale sous budget, R-1730),
     * l'assembly emmène quand même ce qui lui est attaché, d'un même mouvement.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 200)
    public static void adr183_unEnsembleSansCorpsSeTeleporteEnsemble(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        Vec3 saut = new Vec3(6.0, 0.25, 6.0);
        AxionEntity[] paire = new AxionEntity[2];
        Vec3[] attendus = new Vec3[2];
        helper.startSequence()
                // Un rechargement d'un lot voisin peut laisser la definition en cours de compilation : les sockets sont ceux
                // de la definition compilée, que le maillon lit dès son apparition (le corps natif, lui, vient après).
                .thenWaitUntil(() -> helper.assertTrue(AxionEntities.held(MAILLON).isPresent(),
                        "la definition du maillon est compilée"))
                .thenExecute(() -> {
                    // Dans le même tick que leur apparition : aucun corps natif.
                    AxionEntity a = AssembliesDeTest.poser(helper, MAILLON,
                            new Vec3(4.5, DESSUS_DALLE + 0.05, 4.0), DROIT);
                    AxionEntity b = AssembliesDeTest.poser(helper, MAILLON,
                            new Vec3(4.5, DESSUS_DALLE + 0.05, 6.0), DROIT);
                    paire[0] = a;
                    paire[1] = b;
                    AttachResult corde = ForgeAxionApi.view(a).attachments()
                            .attach("avant", ForgeAxionApi.view(b), "arriere", "rope");
                    helper.assertTrue(corde.status() == AttachResult.Status.ATTACHED, "corde : " + corde.message());
                    attendus[0] = a.position().add(saut);
                    attendus[1] = b.position().add(saut);
                    ForgeAxionApi.view(a).teleport(new dev.axion.api.assembly.Transform(attendus[0], a.orientation(),
                            new Vec3(1, 1, 1)), true);
                    helper.assertTrue(b.position().distanceTo(attendus[1]) < 1.0e-3,
                            "l'attelé suit aussitôt : " + b.position() + " pour " + attendus[1]);
                })
                .thenWaitUntil(() -> helper.assertTrue(paire[0].hasPhysicalBounds() && paire[1].hasPhysicalBounds(),
                        "simulés"))
                .thenIdle(10)
                .thenExecute(() -> {
                    for (int i = 0; i < 2; i++) {
                        double ecart = paire[i].position().subtract(attendus[i]).horizontalDistance();
                        helper.assertTrue(ecart < 0.5, "le maillon " + i + " est à l'arrivée : à " + ecart + " bloc");
                    }
                    helper.assertTrue(ForgeAxionApi.view(paire[0]).attachments().list().size() == 1, "la corde tient");
                    paire[0].discard();
                    paire[1].discard();
                })
                .thenSucceed();
    }

    /**
     * Téléportée au loin avec son conducteur, l'assembly l'emmène : il reste à son siège, et elle reste suivie à
     * l'arrivée. Sans quoi le chunk d'arrivée, tenu cinq ticks par la téléportation, se décharge avec elle.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 200)
    public static void adr183_leConducteurSuitSonVehiculeAuLoin(GameTestHelper helper) {
        AxionEntity assembly = AssembliesDeTest.poser(helper, "axion:test/vehicule",
                new Vec3(8.0, DESSUS_DALLE + 0.1, 8.0), DROIT);
        dev.axion.forge.net.JoueurSimule[] conducteur = new dev.axion.forge.net.JoueurSimule[1];
        helper.onEachTick(() -> {
            if (conducteur[0] != null && conducteur[0].connecte()) {
                conducteur[0].tick();
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds(), "simulée"))
                .thenExecute(() -> {
                    conducteur[0] = dev.axion.forge.net.JoueurSimule.rejoindre(helper.getLevel(), "conducteur_tp",
                            helper.absoluteVec(new Vec3(5.0, DESSUS_DALLE, 8.0)));
                    helper.assertTrue(assembly.reseat(conducteur[0].joueur(), "conducteur"), "assis au volant");
                })
                .thenIdle(10)
                .thenExecute(() -> ForgeAxionApi.view(assembly).teleport(new dev.axion.api.assembly.Transform(
                        assembly.position().add(1000.0, 1.0, 0.0), assembly.orientation(), new Vec3(1, 1, 1)), true))
                .thenIdle(40)
                .thenExecute(() -> {
                    try {
                        helper.assertTrue(!assembly.isRemoved(), "suivie à l'arrivée : " + assembly.getRemovalReason());
                        helper.assertTrue(conducteur[0].joueur().getVehicle() == assembly, "le conducteur reste assis : "
                                + conducteur[0].joueur().getVehicle());
                        double ecart = conducteur[0].joueur().position().distanceTo(assembly.position());
                        helper.assertTrue(ecart < 6.0, "il est avec elle : à " + ecart + " blocs");
                    } finally {
                        conducteur[0].quitter();
                        assembly.discard();
                    }
                })
                .thenSucceed();
    }

    /**
     * T-1218 (ADR-183, précision du 2026-12-26) : tant qu'un joueur est à bord, le chunk de l'assembly est tenu, et il ne
     * l'est plus une fois le joueur descendu. Le ticket de téléportation de Minecraft, seul à tenir le chunk d'arrivée
     * avant celui du joueur, expire à cinq ticks : l'essai attend le double.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 200)
    public static void adr183_unConducteurTientLeChunkDeSonVehicule(GameTestHelper helper) {
        AxionEntity assembly = AssembliesDeTest.poser(helper, "axion:test/vehicule",
                new Vec3(8.0, DESSUS_DALLE + 0.1, 8.0), DROIT);
        dev.axion.forge.net.JoueurSimule[] conducteur = new dev.axion.forge.net.JoueurSimule[1];
        helper.onEachTick(() -> {
            if (conducteur[0] != null && conducteur[0].connecte()) {
                conducteur[0].tick();
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds(), "simulée"))
                .thenExecute(() -> {
                    conducteur[0] = dev.axion.forge.net.JoueurSimule.rejoindre(helper.getLevel(), "conducteur_tient",
                            helper.absoluteVec(new Vec3(5.0, DESSUS_DALLE, 8.0)));
                    helper.assertTrue(assembly.reseat(conducteur[0].joueur(), "conducteur"), "assis au volant");
                })
                .thenIdle(10)
                .thenExecute(() -> ForgeAxionApi.view(assembly).teleport(new dev.axion.api.assembly.Transform(
                        assembly.position().add(1000.0, 1.0, 0.0), assembly.orientation(), new Vec3(1, 1, 1)), true))
                .thenIdle(10)
                .thenExecute(() -> {
                    try {
                        helper.assertTrue(DriverChunkHold.held(helper.getLevel()).contains(assembly.chunkPosition()),
                                "le chunk du véhicule est tenu : " + DriverChunkHold.held(helper.getLevel()) + " pour "
                                        + assembly.chunkPosition());
                        helper.assertTrue(!assembly.isRemoved(), "suivie à l'arrivée : " + assembly.getRemovalReason());
                        conducteur[0].quitter();
                    } catch (RuntimeException refus) {
                        conducteur[0].quitter();
                        assembly.discard();
                        throw refus;
                    }
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    try {
                        // D'autres essais du lot ont leurs conducteurs : seul le chunk de ce véhicule se juge.
                        helper.assertTrue(!DriverChunkHold.held(helper.getLevel()).contains(assembly.chunkPosition()),
                                "plus de joueur à bord : son chunk n'est plus tenu, et pourtant " + assembly.chunkPosition()
                                        + " dans " + DriverChunkHold.held(helper.getLevel()));
                    } finally {
                        assembly.discard();
                    }
                })
                .thenSucceed();
    }

    /**
     * T-1218 : huit véhicules et leurs conducteurs sont téléportés au même tick, chacun à son chunk d'arrivée. Minecraft
     * ne donne le ticket de chunks d'un joueur qu'au compte-gouttes — quatre demandes en vol pour tout le serveur, chacune
     * libérée quand son chunk tourne — : les derniers n'avaient que le ticket de téléportation, expiré à cinq ticks, et
     * l'assembly se déchargeait sous son conducteur (1 véhicule sur 12 au GameTest d'un seul véhicule, simultanés).
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 200)
    public static void adr183_huitConducteursTeleportesEnsembleLesSuiventTous(GameTestHelper helper) {
        conducteursAuLoin(helper, 8, 48.0);
    }

    /**
     * Des véhicules posés côte à côte, chacun son conducteur, téléportés ensemble au loin : chacun reste suivi, son
     * conducteur à son siège. Aussi appelé par les mesures de diagnostic.
     *
     * @param helper l'essai, dont le gabarit porte au plus huit véhicules
     * @param nombre le nombre de véhicules, de 1 à 8
     * @param ecart l'écart entre deux arrivées, en blocs, vers l'est
     */
    static void conducteursAuLoin(GameTestHelper helper, int nombre, double ecart) {
        AxionEntity[] assemblies = new AxionEntity[nombre];
        dev.axion.forge.net.JoueurSimule[] conducteurs = new dev.axion.forge.net.JoueurSimule[nombre];
        for (int i = 0; i < nombre; i++) {
            assemblies[i] = AssembliesDeTest.poser(helper, "axion:test/vehicule",
                    new Vec3(4.0 + 8.0 * (i % 2), DESSUS_DALLE + 0.1, 2.5 + 3.5 * (i / 2)), DROIT);
        }
        helper.onEachTick(() -> {
            for (dev.axion.forge.net.JoueurSimule conducteur : conducteurs) {
                if (conducteur != null && conducteur.connecte()) {
                    conducteur.tick();
                }
            }
        });
        int jeton = (int) (helper.getLevel().getGameTime() & 0xFFF);
        helper.startSequence()
                .thenWaitUntil(() -> {
                    for (AxionEntity assembly : assemblies) {
                        helper.assertTrue(assembly.hasPhysicalBounds(), "simulée");
                    }
                })
                .thenExecute(() -> {
                    for (int i = 0; i < nombre; i++) {
                        conducteurs[i] = dev.axion.forge.net.JoueurSimule.rejoindre(helper.getLevel(),
                                "cl" + i + "_" + jeton, assemblies[i].position().add(-2.0, 0.0, 0.0));
                        helper.assertTrue(assemblies[i].reseat(conducteurs[i].joueur(), "conducteur"),
                                "assis au volant : " + i);
                    }
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    for (int i = 0; i < nombre; i++) {
                        ForgeAxionApi.view(assemblies[i]).teleport(new dev.axion.api.assembly.Transform(
                                assemblies[i].position().add(1000.0 + i * ecart, 1.0, 0.0), assemblies[i].orientation(),
                                new Vec3(1, 1, 1)), true);
                    }
                })
                .thenIdle(40)
                .thenExecute(() -> {
                    try {
                        for (int i = 0; i < nombre; i++) {
                            helper.assertTrue(!assemblies[i].isRemoved(),
                                    "suivie à l'arrivée, véhicule " + i + " : " + assemblies[i].getRemovalReason());
                            helper.assertTrue(conducteurs[i].joueur().getVehicle() == assemblies[i],
                                    "le conducteur " + i + " reste assis : " + conducteurs[i].joueur().getVehicle());
                        }
                    } finally {
                        for (int i = 0; i < nombre; i++) {
                            conducteurs[i].quitter();
                            assemblies[i].discard();
                        }
                    }
                })
                .thenSucceed();
    }

    /** La téléportation de Minecraft, que {@code /tp} et d'autres mods appellent, emmène l'assembly elle aussi. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 200)
    public static void adr183_leTpDeMinecraftEmmeneLAssembly(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity assembly = AssembliesDeTest.poser(helper, MAILLON, new Vec3(4.5, DESSUS_DALLE + 0.05, 4.5), DROIT);
        Vec3 arrivee = helper.absoluteVec(new Vec3(11.5, DESSUS_DALLE + 0.1, 11.5));
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds(), "simulée"))
                .thenIdle(10)
                .thenExecute(() -> helper.getLevel().getServer().getCommands().performPrefixedCommand(
                        helper.getLevel().getServer().createCommandSourceStack().withSuppressedOutput(),
                        String.format(java.util.Locale.ROOT, "tp %s %.3f %.3f %.3f", assembly.getUUID(), arrivee.x,
                                arrivee.y, arrivee.z)))
                .thenIdle(10)
                .thenExecute(() -> {
                    double ecart = assembly.position().subtract(arrivee).horizontalDistance();
                    helper.assertTrue(ecart < 0.5, "l'assembly est arrivée : à " + ecart + " bloc, en "
                            + assembly.position());
                    assembly.discard();
                })
                .thenSucceed();
    }

    /**
     * Une assembly relue puis posée ailleurs — un changement de monde recopie son NBT avant de la déplacer — garde la
     * place de ses corps autour d'elle, et ne revient pas où elle a été sauvée.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 200)
    public static void adr183_uneCopieDeplaceeGardeSesCorpsAutourDElle(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity original = AssembliesDeTest.poser(helper, "axion:test/deux_corps",
                new Vec3(4.5, DESSUS_DALLE + 0.5, 4.5), DROIT);
        Vec3 arrivee = helper.absoluteVec(new Vec3(11.5, DESSUS_DALLE + 0.5, 11.5));
        AxionEntity[] copie = new AxionEntity[1];
        Vec3[] ecart = new Vec3[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(original.hasPhysicalBounds()
                        && original.secondaryBodies().size() == 1, "simulée, à deux corps"))
                .thenIdle(20)
                .thenExecute(() -> {
                    ecart[0] = place(original.secondaryBodies().get(0)).subtract(original.position());
                    net.minecraft.nbt.CompoundTag nbt = new net.minecraft.nbt.CompoundTag();
                    original.saveWithoutId(nbt);
                    original.discard();
                    copie[0] = AxionEntities.ASSEMBLY.get().create(helper.getLevel());
                    copie[0].load(nbt);
                    copie[0].setUUID(java.util.UUID.randomUUID());
                    copie[0].moveTo(arrivee.x, arrivee.y, arrivee.z, 0f, 0f);
                    helper.assertTrue(helper.getLevel().addFreshEntity(copie[0]), "entrée au monde");
                })
                .thenWaitUntil(() -> helper.assertTrue(copie[0].hasPhysicalBounds(), "la copie est simulée"))
                .thenIdle(10)
                .thenExecute(() -> {
                    double derive = copie[0].position().subtract(arrivee).horizontalDistance();
                    helper.assertTrue(derive < 0.5, "elle reste où on l'a posée : à " + derive + " bloc");
                    Vec3 relatif = place(copie[0].secondaryBodies().get(0)).subtract(copie[0].position());
                    helper.assertTrue(relatif.distanceTo(ecart[0]) < 0.4,
                            "son second corps est autour d'elle : " + relatif + " pour " + ecart[0]);
                    copie[0].discard();
                })
                .thenSucceed();
    }

    /**
     * {@code /execute in minecraft:the_nether run tp} : Minecraft recopie l'assembly dans l'autre monde ; elle y arrive
     * à la position demandée, ses corps autour d'elle, et l'ancienne disparaît.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 1200)
    public static void adr183_unChangementDeMondeEmporteSesCorps(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity original = AssembliesDeTest.poser(helper, "axion:test/deux_corps",
                new Vec3(4.5, DESSUS_DALLE + 0.5, 4.5), DROIT);
        net.minecraft.server.level.ServerLevel nether = helper.getLevel().getServer()
                .getLevel(net.minecraft.world.level.Level.NETHER);
        Vec3 arrivee = new Vec3(8.5, 40.5, 8.5);
        dev.axion.forge.net.JoueurSimule[] temoin = new dev.axion.forge.net.JoueurSimule[1];
        AxionEntity[] copie = new AxionEntity[1];
        Vec3[] ecart = new Vec3[1];
        helper.onEachTick(() -> {
            if (temoin[0] != null && temoin[0].connecte()) {
                temoin[0].tick();
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(original.hasPhysicalBounds()
                        && original.secondaryBodies().size() == 1, "simulée, à deux corps"))
                .thenIdle(10)
                .thenExecute(() -> {
                    helper.assertTrue(nether != null, "le serveur d'essai a un nether");
                    ecart[0] = place(original.secondaryBodies().get(0)).subtract(original.position());
                    // Les chunks d'arrivée forcés et chargés : un serveur lent les générait après l'expiration du test.
                    for (int cx = -1; cx <= 1; cx++) {
                        for (int cz = -1; cz <= 1; cz++) {
                            nether.setChunkForced(cx, cz, true);
                            nether.getChunk(cx, cz);
                        }
                    }
                    // Une dalle au nether, et un témoin qui en tient les chunks.
                    for (int x = 0; x < 16; x++) {
                        for (int z = 0; z < 16; z++) {
                            nether.setBlockAndUpdate(new BlockPos(x, 39, z),
                                    net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
                        }
                    }
                    temoin[0] = dev.axion.forge.net.JoueurSimule.rejoindre(nether, "temoin_nether",
                            new Vec3(3.5, 40.0, 3.5));
                    helper.assertTrue(original.teleportTo(nether, arrivee.x, arrivee.y, arrivee.z,
                            java.util.Set.of(), original.getYRot(), 0f), "recopiée au nether");
                    helper.assertTrue(original.isRemoved(), "l'ancienne disparaît");
                })
                .thenWaitUntil(() -> {
                    java.util.UUID uuid = original.getUUID();
                    helper.assertTrue(nether.getEntity(uuid) instanceof AxionEntity, "présente au nether");
                    copie[0] = (AxionEntity) nether.getEntity(uuid);
                    helper.assertTrue(copie[0].hasPhysicalBounds(), "simulée au nether");
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    try {
                        double derive = copie[0].position().subtract(arrivee).horizontalDistance();
                        helper.assertTrue(derive < 0.5, "arrivée où demandé : à " + derive + " bloc");
                        Vec3 relatif = place(copie[0].secondaryBodies().get(0)).subtract(copie[0].position());
                        helper.assertTrue(relatif.distanceTo(ecart[0]) < 0.4,
                                "son second corps est autour d'elle : " + relatif + " pour " + ecart[0]);
                    } finally {
                        copie[0].discard();
                        temoin[0].quitter();
                        for (int cx = -1; cx <= 1; cx++) {
                            for (int cz = -1; cz <= 1; cz++) {
                                nether.setChunkForced(cx, cz, false);
                            }
                        }
                    }
                })
                .thenSucceed();
    }

    private static Vec3 place(AxionEntity.BodyPose corps) {
        return new Vec3(corps.x(), corps.y(), corps.z());
    }

    /** Une arrivée hors du monde de Minecraft est refusée, à la commande comme à l'API, et rien ne bouge. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 100)
    public static void adr183_uneArriveeHorsDuMondeEstRefusee(GameTestHelper helper) {
        AxionEntity assembly = AssembliesDeTest.poser(helper, MAILLON, new Vec3(4.5, DESSUS_DALLE + 0.05, 4.0),
                DROIT);
        helper.startSequence()
                .thenExecute(() -> {
                    Vec3 avant = assembly.position();
                    Vec3 dehors = new Vec3(0.0, 3.0e7, 0.0);
                    List<String> reponse = ParametresGameTests.commande(helper.getLevel().getServer(),
                            "axion tp " + assembly.getUUID() + " 0 30000000 0");
                    helper.assertTrue(reponse.size() == 1 && reponse.get(0).contains("hors du monde"),
                            "réponse : " + reponse);
                    Assembly vue = ForgeAxionApi.view(assembly);
                    dev.axion.api.assembly.Transform but = new dev.axion.api.assembly.Transform(dehors,
                            new org.joml.Quaternionf(), new Vec3(1, 1, 1));
                    helper.assertTrue(refuse(() -> vue.teleport(but, true)), "teleport refusée");
                    vue.setFrozen(true);
                    helper.assertTrue(refuse(() -> vue.setKinematicTransform(but)), "setKinematicTransform refusée");
                    helper.assertTrue(assembly.position().equals(avant), "rien n'a bougé : " + assembly.position());
                    assembly.discard();
                })
                .thenSucceed();
    }

    private static boolean refuse(Runnable demande) {
        try {
            demande.run();
            return false;
        } catch (IllegalArgumentException attendu) {
            return true;
        }
    }

    /** Ce qu'une assembly téléportée portait reste où il est : un cochon debout dessus ne la suit pas. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 200)
    public static void adr183_ceQueLAssemblyPortaitReste(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity assembly = AssembliesDeTest.poser(helper, "axion:test/siege",
                new Vec3(4.5, DESSUS_DALLE, 4.5), DROIT);
        Pig cochon = EntityType.PIG.create(helper.getLevel());
        Vec3 arrivee = helper.absoluteVec(new Vec3(11.5, DESSUS_DALLE + 0.1, 11.5));
        Vec3[] place = new Vec3[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds() && assembly.carryPoses(0) != null,
                        "l'assembly est simulée"))
                .thenIdle(10)
                .thenExecute(() -> {
                    cochon.setNoAi(true);
                    helper.getLevel().addFreshEntity(cochon);
                    cochon.moveTo(assembly.getX(), assembly.getY() + 2.0, assembly.getZ(), 0f, 0f);
                    cochon.move(MoverType.SELF, new Vec3(0.0, -2.0, 0.0));
                    helper.assertTrue(CarrySupports.of(cochon) != null, "le cochon repose sur elle");
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    place[0] = cochon.position();
                    ForgeAxionApi.view(assembly).teleport(new dev.axion.api.assembly.Transform(arrivee,
                            new org.joml.Quaternionf(), new Vec3(1, 1, 1)), true);
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    helper.assertTrue(assembly.position().subtract(arrivee).horizontalDistance() < 0.3,
                            "l'assembly est arrivée : " + assembly.position());
                    helper.assertTrue(cochon.position().subtract(place[0]).horizontalDistance() < 0.5,
                            "le cochon est resté : " + cochon.position() + " pour " + place[0]);
                    cochon.discard();
                    assembly.discard();
                })
                .thenSucceed();
    }
}
