package dev.axion.forge;

import com.mojang.authlib.GameProfile;
import dev.axion.api.vehicle.DriverInput;
import dev.axion.physics.SimCommandProvider;
import dev.axion.physics.SimCommandStream;
import dev.axion.world.DimensionId;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestGenerator;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.TestFunction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Un monde fermé en cours de partie est ramassé par le GC (ADR-226, R-2411).
 *
 * <p>Un mod de dimensions éphémères crée un monde après le démarrage du serveur, y fait rouler des assemblies, puis le ferme
 * dans l'ordre de {@code MinecraftServer.stopServer} — sauvegarde, {@code LevelEvent.Unload}, {@code close}, retrait de la
 * table des mondes. Rien d'AXION ne doit alors retenir ce monde : ni le registre des corps, ni l'index des assemblies, ni un
 * écouteur, ni une file. Chaque test garde une {@link WeakReference} sur le monde, appelle {@code System.gc()} à chaque tick
 * avec 50 ms d'attente, jusqu'à 20 s ; s'il n'est pas ramassé, le test dit <b>qui</b> le retient (le chemin depuis les
 * racines d'AXION et du bus de Forge, {@link ChaineDeReferences}).
 *
 * <p>Les tests sont de l'espace {@code axion_fuite} — leur nom l'est, leur gabarit est celui d'AXION — : un passage ciblé les
 * lance seuls ({@code -PessaiEspaces=axion_fuite}), sans les milliers d'autres.
 */
@GameTestHolder("axion_fuite")
@PrefixGameTestTemplate(false)
public final class FuiteDeMondeGameTests {

    private static final Logger LOGGER = LoggerFactory.getLogger("axion.fuite");

    private static final String GABARIT = "axion_fuite:plancher_16";

    /** Ce que le monde met à se faire ramasser, au plus, en millisecondes de l'horloge. */
    private static final long ATTENTE_MAX_MS = 20_000;

    /** Plein gaz, rien d'autre : l'entrée que le siège du joueur envoie à chaque tick. */
    private static final dev.axion.seat.VehicleInput PLEIN_GAZ =
            new dev.axion.seat.VehicleInput(1f, 0f, 0f, 0f, 0f, (byte) 1, dev.axion.seat.VehicleInput.IGNITION);

    private static final float[] DROIT = {0f, 0f, 0f, 1f};

    private FuiteDeMondeGameTests() {}

    /** Ce qu'un essai retient de lui-même : le monde que par une référence faible, une fois fermé. */
    private static final class Essai {
        final String nom;
        final String definition;
        ServerLevel fort;
        /** Chaque monde que l'essai a ouvert : tous doivent être ramassés. */
        final List<WeakReference<ServerLevel>> faibles = new ArrayList<>();
        AxionEntity engin;
        ServerPlayer joueur;
        /** Un cochon posé sur l'engin, que le portage tient (CarrySupports) : une entité du monde, sur son assembly. */
        Pig cochon;
        boolean porte;
        int ticksConduits;
        boolean tas;
        Vec3 depart;
        UUID identite;
        long limite;
        long debutAttente;
        String rapport;
        /** Corps et tuiles du natif avant l'ouverture du monde : de quoi lire, au journal, ce que la fermeture rend. */
        long corpsAvant = -1;
        long tuilesAvant = -1;
        /** Corps du natif à l'instant de la fermeture, ceux de l'engin compris : la fermeture doit en rendre au moins un. */
        long corpsALaFermeture = -1;

        Essai(String nom, String definition) {
            this.nom = nom;
            this.definition = definition;
        }
    }

    /** Les observateurs des mondes éphémères, par dimension : aucun n'y garde un monde, une clé et une position. */
    private static final class Observateurs implements SimCommandProvider {
        private static Observateurs actuel;
        private final java.lang.ref.WeakReference<MinecraftServer> serveur;
        private final Map<Long, double[]> positions = new ConcurrentHashMap<>();

        private Observateurs(MinecraftServer serveur) {
            this.serveur = new java.lang.ref.WeakReference<>(serveur);
        }

        static Observateurs de(MinecraftServer serveur) {
            if (actuel == null || actuel.serveur.get() != serveur) {
                actuel = new Observateurs(serveur);
                RuntimeAccess.get().addCommandProvider(actuel);
            }
            return actuel;
        }

        @Override
        public SimCommandStream commandsForTick(long tick) {
            SimCommandStream flux = new SimCommandStream();
            positions.forEach((dimension, point) -> flux.setObservers(dimension, new double[][] {point}));
            return flux;
        }
    }

    private static long jauge(String nom) {
        return dev.axion.diag.JavaMetrics.GLOBAL.gauge(nom, "count").value();
    }

    /** Le monde se ferme : plus d'observateur, comme un monde sans joueur (R-610). */
    private static void oublierObservateur(ServerLevel monde) {
        Observateurs.de(monde.getServer()).positions.remove(dimension(monde));
    }

    /**
     * Le {@code PlayerList} de vanilla garde le {@code PlayerAdvancements} de tout {@code ServerPlayer} construit, un figurant
     * compris, et les déclencheurs de succès, statiques, l'écoutent : ce suivi tient le joueur, donc son monde, jusqu'à
     * l'arrêt du serveur ou la déconnexion du joueur. Un figurant n'a pas de déconnexion : le test rend lui-même ce que sa
     * construction a laissé (rien d'AXION).
     */
    private static void oublierFigurant(MinecraftServer serveur, ServerPlayer joueur) {
        // Ses succès écoutent les déclencheurs de vanilla, statiques : sans ceci un déclencheur garde le joueur, donc son monde.
        joueur.getAdvancements().stopListening();
        for (java.lang.reflect.Field champ : net.minecraft.server.players.PlayerList.class.getDeclaredFields()) {
            if (Map.class.isAssignableFrom(champ.getType())) {
                try {
                    champ.setAccessible(true);
                    ((Map<?, ?>) champ.get(serveur.getPlayerList())).remove(joueur.getUUID());
                } catch (ReflectiveOperationException | RuntimeException ferme) {
                    LOGGER.warn("AXION fuite : {} illisible : {}", champ.getName(), ferme.toString());
                }
            }
        }
        // Forge : la connexion factice de tous les figurants est un statique, dont l'écouteur est celui du dernier figurant
        // construit — donc son monde, jusqu'au figurant suivant. Le parcours des références l'a montré (ADR-226).
        try {
            java.lang.reflect.Field factice = Class.forName("net.minecraftforge.common.util.FakePlayer$FakePlayerNetHandler")
                    .getDeclaredField("DUMMY_CONNECTION");
            factice.setAccessible(true);
            Object connexion = factice.get(null);
            for (java.lang.reflect.Field champ : connexion.getClass().getDeclaredFields()) {
                if (net.minecraft.network.PacketListener.class.isAssignableFrom(champ.getType())) {
                    champ.setAccessible(true);
                    champ.set(connexion, null);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException ferme) {
            LOGGER.warn("AXION fuite : la connexion factice de Forge reste en place : {}", ferme.toString());
        }
    }

    private static long dimension(ServerLevel monde) {
        return DimensionId.of(monde.dimension().location().toString());
    }

    /** Les tests : un monde sans engin, puis un monde où chaque famille d'engin a roulé. */
    @GameTestGenerator
    public static Collection<TestFunction> fuites() {
        List<TestFunction> tests = new ArrayList<>();
        tests.add(test("sans_engin", null, h -> cycle(h, new Essai("sans_engin", null))));
        String[][] familles = {
                {"roues", "axion:example/buggy"},
                {"deux_roues", "axion:example/moto"},
                {"chenilles", "axion:example/crawler_dumper"},
                {"rails", "axion:example/rail_locomotive"},
                {"marcheur_quadrupede", "axion:example/quadruped"},
                {"marcheur_bipede", "axion:example/biped"},
                {"avion", "axion:example/plane"},
                {"helicoptere", "axion:example/helicopter"},
                {"canoe", "axion:example/canoe"},
                {"porte", "axion:example/crate"},
                {"pelleteuse_a_joints", "axion:example/excavator"},
        };
        for (String[] famille : familles) {
            tests.add(test(famille[0], famille[1], h -> {
                Essai essai = new Essai(famille[0], famille[1]);
                essai.porte = famille[0].equals("porte");
                cycle(h, essai);
            }));
        }
        tests.add(test("rouvrir", "axion:example/buggy", FuiteDeMondeGameTests::rouvrir));
        return tests;
    }

    private static TestFunction test(String nom, String definition, java.util.function.Consumer<GameTestHelper> corps) {
        return new TestFunction("fuite_" + nom, "axion_fuite:fuite." + nom, GABARIT, Rotation.NONE, 6000, 0, true, corps);
    }

    private static ServerPlayer figurant(ServerLevel monde, String nom) {
        UUID uuid = UUID.nameUUIDFromBytes(("axion-fuite:" + nom).getBytes(StandardCharsets.UTF_8));
        ServerPlayer joueur = FakePlayerFactory.get(monde, new GameProfile(uuid, nom));
        joueur.stopRiding();
        joueur.getPersistentData().remove(AxionEntity.REMEMBERED_SEAT);
        return joueur;
    }

    /** Ouvre le monde et lui demande les chunks où l'engin roulera. */
    private static void ouvrir(GameTestHelper helper, Essai essai, String nomMonde) {
        MinecraftServer serveur = helper.getLevel().getServer();
        if (essai.corpsAvant < 0) {
            essai.corpsAvant = jauge("axion.entity.bodies");
            essai.tuilesAvant = jauge("axion.world.tiles_loaded");
        }
        essai.fort = MondeEphemere.creer(serveur, nomMonde);
        essai.faibles.add(new WeakReference<>(essai.fort));
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                essai.fort.setChunkForced(x, z, true);
                // et le ticket lui-même : un monde rouvert relit sa liste de chunks forcés sans reposer leurs tickets (c'est
                // MinecraftServer.prepareLevels qui le fait au démarrage), et setChunkForced y voit un travail déjà fait
                essai.fort.getChunkSource().updateChunkForced(new net.minecraft.world.level.ChunkPos(x, z), true);
            }
        }
    }

    private static void chunksPrets(GameTestHelper helper, Essai essai) {
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                if (!essai.fort.getChunkSource().hasChunk(x, z) && helper.getTick() % 40 == 0) {
                    LOGGER.info("AXION fuite : {} — tick {} : chunk {},{} pas encore là ({}, {} tâche(s) en attente, {} chunk(s) forcé(s))",
                            essai.nom, helper.getTick(), x, z, essai.fort.getChunkSource().gatherStats(),
                            essai.fort.getChunkSource().getPendingTasksCount(), essai.fort.getForcedChunks().size());
                }
                helper.assertTrue(essai.fort.getChunkSource().hasChunk(x, z), "chunk " + x + "," + z + " du monde éphémère");
            }
        }
    }

    /** Pose l'engin, assoit le joueur, déclare l'observateur, lance l'engin à plein gaz. */
    private static void poser(GameTestHelper helper, Essai essai) {
        ServerLevel monde = essai.fort;
        int surface = monde.getHeight(Heightmap.Types.MOTION_BLOCKING, 8, 8);
        essai.depart = new Vec3(8.5, surface + 0.5, 8.5);
        Observateurs.de(monde.getServer()).positions.put(dimension(monde),
                new double[] {essai.depart.x, essai.depart.y, essai.depart.z});
        try {
            essai.engin = AssembliesDeTest.poser(monde, essai.definition, essai.depart, DROIT);
        } catch (IllegalStateException refus) {
            throw new GameTestAssertException(refus.getMessage());
        }
        essai.identite = essai.engin.getUUID();
        LOGGER.info("AXION fuite : {} — {} posé en {}", essai.nom, essai.definition, essai.depart);
    }

    /** Assoit le joueur au siège que l'engin lui donne, et le met à plein gaz à chaque tick : c'est lui qui tient le volant. */
    private static void monter(GameTestHelper helper, Essai essai) {
        essai.joueur = figurant(essai.fort, essai.nom);
        boolean assis = essai.joueur.startRiding(essai.engin, true) && essai.engin.seatOf(essai.joueur) >= 0;
        LOGGER.info("AXION fuite : {} — joueur {}, siège {}", essai.nom, assis ? "assis" : "sans siège",
                essai.engin.seatOf(essai.joueur));
        if (assis) {
            int allumage = essai.engin.ignitionVariable();
            if (allumage >= 0) {
                essai.engin.variables().set(allumage, 1.0, "fuite");
            }
            // le joueur tient le volant : un mod ne conduit pas à sa place, l'entrée est celle de son siège, à chaque tick
            helper.onEachTick(() -> {
                AxionEntity engin = essai.engin;
                ServerPlayer joueur = essai.joueur;
                if (engin != null && joueur != null && joueur.getVehicle() == engin && engin.seatOf(joueur) >= 0) {
                    String refus = engin.receiveInput(joueur, engin.seatOf(joueur), PLEIN_GAZ);
                    if (++essai.ticksConduits % 20 == 1) {
                        LOGGER.info("AXION fuite : {} — tick {} : entrée {}, position {}, vitesse {}, corps {}", essai.nom,
                                essai.ticksConduits, refus == null ? "reçue" : "refusée (" + refus + ")", engin.position(),
                                engin.getDeltaMovement(), engin.hasPhysicalBounds());
                    }
                }
            });
        } else {
            ForgeAxionApi.view(essai.engin).vehicle().ifPresent(vehicule -> vehicule.drive(new DriverInput(1, 0, 0, 0, 0, 0)));
        }
    }

    /** Retire le joueur, arrête l'engin, ferme le monde dans l'ordre de l'arrêt du serveur ; ne garde rien de fort. */
    private static void fermer(GameTestHelper helper, Essai essai) {
        if (essai.engin != null) {
            Vec3 ecart = essai.engin.position().subtract(essai.depart);
            double parcouru = Math.hypot(ecart.x, ecart.z);
            LOGGER.info("AXION fuite : {} — {} m parcourus à l'horizontale avant la fermeture, corps {}", essai.nom,
                    String.format(java.util.Locale.ROOT, "%.1f", parcouru), essai.engin.hasPhysicalBounds());
            if (essai.joueur != null) {
                essai.joueur.stopRiding();
            }
            ForgeAxionApi.view(essai.engin).vehicle().ifPresent(vehicule -> vehicule.drive(DriverInput.NONE));
        }
        if (essai.joueur != null) {
            oublierFigurant(helper.getLevel().getServer(), essai.joueur);
        }
        oublierObservateur(essai.fort);
        essai.corpsALaFermeture = jauge("axion.entity.bodies");
        MondeEphemere.fermer(helper.getLevel().getServer(), essai.fort);
        essai.fort = null;
        essai.engin = null;
        essai.joueur = null;
        essai.cochon = null;
        essai.debutAttente = System.nanoTime();
        essai.limite = essai.debutAttente + ATTENTE_MAX_MS * 1_000_000L;
    }

    /**
     * Attend, un tick après l'autre, que le GC ramasse le monde : un {@code System.gc()} à chaque tick, les 50 ms du tick
     * pour attente.
     * Au bout de {@link #ATTENTE_MAX_MS} : l'attente cesse avec le rapport de ce qui le retient, que {@link #verdict} fait
     * échouer — une exception autre que {@code GameTestAssertException} arrêterait tout le serveur d'essai.
     */
    private static void ramasse(Essai essai) {
        System.gc();
        ServerLevel retenu = null;
        for (WeakReference<ServerLevel> faible : essai.faibles) {
            if (faible.get() != null) {
                retenu = faible.get();
                break;
            }
        }
        // Côté natif : les corps du monde fermé sont rendus, eux aussi. Les jauges sont celles de tout le jeu : un passage
        // complet les fait bouger pour d'autres raisons (engins et tuiles d'un autre essai, en parallèle). Les tuiles ne
        // sont que lues ; les corps ne sont jugés que dans un passage d'`axion_fuite` seul (`-PessaiEspaces=axion_fuite`),
        // où rien d'autre ne tourne : ils doivent y baisser depuis la fermeture.
        long corps = jauge("axion.entity.bodies");
        long tuiles = jauge("axion.world.tiles_loaded");
        boolean natifRendu = !Boolean.getBoolean("axion.fuite.natif") || essai.definition == null
                || corps < essai.corpsALaFermeture;
        if (retenu == null && natifRendu) {
            LOGGER.info("AXION fuite : {} — {} monde(s) ramassé(s) {} ms après la dernière fermeture ; corps {} (avant"
                    + " l'ouverture {}, à la fermeture {}), tuiles {} (avant l'ouverture {})", essai.nom,
                    essai.faibles.size(), (System.nanoTime() - essai.debutAttente) / 1_000_000, corps, essai.corpsAvant,
                    essai.corpsALaFermeture, tuiles, essai.tuilesAvant);
            return;
        }
        if (System.nanoTime() > essai.limite) {
            if (retenu != null) {
                List<String> chemins = ChaineDeReferences.retenues(retenu);
                essai.tas = chemins.isEmpty() && Boolean.getBoolean("axion.fuite.tas") && TAS_DEMANDE.compareAndSet(false, true);
                essai.rapport = "le monde fermé n'est pas ramassé après " + ATTENTE_MAX_MS + " ms ; ce qui le retient ("
                        + chemins.size() + " chemin(s)) :\n  " + String.join("\n  ", chemins);
            } else {
                essai.rapport = "le natif garde les corps du monde fermé : " + corps + " corps, " + essai.corpsALaFermeture
                        + " à la fermeture (" + essai.corpsAvant + " avant l'ouverture), tuiles " + tuiles + " ("
                        + essai.tuilesAvant + " avant)";
            }
            LOGGER.error("AXION fuite : {} — {}", essai.nom, essai.rapport);
            return;
        }
        throw new GameTestAssertException("le monde fermé n'est pas encore ramassé");
    }

    /** L'état du gestionnaire d'entités d'un monde pour le chunk 0,0 : ce qu'il sait de sa visibilité et de son chargement. */
    private static String gestionnaire(ServerLevel monde) {
        StringBuilder etat = new StringBuilder();
        try {
            java.lang.reflect.Field champ = ServerLevel.class.getDeclaredField("entityManager");
            champ.setAccessible(true);
            Object gestionnaire = champ.get(monde);
            long cle = net.minecraft.world.level.ChunkPos.asLong(0, 0);
            for (java.lang.reflect.Field f : gestionnaire.getClass().getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                f.setAccessible(true);
                Object valeur = f.get(gestionnaire);
                if (valeur instanceof it.unimi.dsi.fastutil.longs.Long2ObjectMap<?> carte) {
                    etat.append(f.getName()).append('=').append(carte.get(cle)).append('/').append(carte.size()).append(' ');
                } else if (valeur instanceof java.util.Queue<?> file) {
                    etat.append(f.getName()).append("=file ").append(file.size()).append(' ');
                }
            }
        } catch (ReflectiveOperationException | RuntimeException illisible) {
            etat.append("illisible : ").append(illisible);
        }
        return etat + "suivi " + monde.isPositionEntityTicking(new net.minecraft.core.BlockPos(8, 0, 8));
    }

    /** Ce que le dossier du monde éphémère contient : de quoi voir si ses entités ont été écrites. */
    private static String fichiers(MinecraftServer serveur) {
        java.nio.file.Path dossier = serveur.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                .resolve("dimensions").resolve("axion_fuite").resolve("fuite_rouvrir");
        try (java.util.stream.Stream<java.nio.file.Path> tous = java.nio.file.Files.walk(dossier)) {
            List<String> vus = new ArrayList<>();
            tous.filter(java.nio.file.Files::isRegularFile).forEach(f -> {
                try {
                    vus.add(dossier.relativize(f) + "=" + java.nio.file.Files.size(f));
                } catch (java.io.IOException illisible) {
                    vus.add(f + "=?");
                }
            });
            return vus.toString();
        } catch (java.io.IOException | RuntimeException illisible) {
            return "dossier illisible : " + illisible;
        }
    }

    private static final java.util.concurrent.atomic.AtomicBoolean TAS_DEMANDE = new java.util.concurrent.atomic.AtomicBoolean();

    /** Le parcours n'a rien vu : copie des objets vivants du tas, pour chercher hors ligne ce qui retient le monde. */
    private static void copierLeTas(String nom) {
        try {
            java.nio.file.Path fichier = java.nio.file.Path.of(System.getProperty("user.dir")).resolve("fuite-tas.hprof");
            java.nio.file.Files.deleteIfExists(fichier);
            java.lang.management.ManagementFactory.getPlatformMXBean(com.sun.management.HotSpotDiagnosticMXBean.class)
                    .dumpHeap(fichier.toString(), true);
            LOGGER.info("AXION fuite : {} — copie du tas dans {}", nom, fichier);
        } catch (java.io.IOException | RuntimeException impossible) {
            LOGGER.error("AXION fuite : la copie du tas échoue : {}", impossible.toString());
        }
    }

    /** Le verdict de l'essai : échoue, avec le rapport, si le monde fermé n'a pas été ramassé. */
    private static void verdict(Essai essai) {
        if (essai.tas) {
            copierLeTas(essai.nom);
        }
        if (essai.rapport != null) {
            throw new GameTestAssertException(essai.rapport);
        }
    }

    /** Un monde créé, un engin qui roule, un joueur assis, puis la fermeture : le monde doit être ramassé. */
    private static void cycle(GameTestHelper helper, Essai essai) {
        var sequence = helper.startSequence()
                .thenExecute(() -> ouvrir(helper, essai, "fuite_" + essai.nom))
                .thenWaitUntil(() -> chunksPrets(helper, essai));
        if (essai.definition != null) {
            sequence = sequence
                    .thenExecute(() -> poser(helper, essai))
                    .thenWaitUntil(() -> helper.assertTrue(essai.engin.hasPhysicalBounds() && essai.engin.seatingKnown(),
                            "l'engin est simulé"))
                    .thenExecute(() -> monter(helper, essai))
                    .thenWaitUntil(() -> helper.assertTrue(!essai.porte || essai.engin.carryPoses(0) != null,
                            "l'engin porte"));
            if (essai.porte) {
                sequence = sequence
                        .thenExecute(() -> {
                            essai.cochon = EntityType.PIG.create(essai.fort);
                            essai.cochon.setNoAi(true);
                            essai.fort.addFreshEntity(essai.cochon);
                            essai.cochon.moveTo(essai.engin.getX(), essai.engin.getY() + 2.0, essai.engin.getZ(), 0f, 0f);
                            essai.cochon.move(MoverType.SELF, new Vec3(0.0, -2.0, 0.0));
                            helper.assertTrue(CarrySupports.of(essai.cochon) != null, "le cochon repose sur la caisse");
                        })
                        .thenIdle(10);
            }
            sequence = sequence.thenIdle(100);
        }
        sequence.thenExecute(() -> fermer(helper, essai))
                .thenWaitUntil(() -> ramasse(essai))
                .thenExecute(() -> verdict(essai))
                .thenSucceed();
    }

    /**
     * Pas de régression : un monde fermé puis rouvert (même dimension) rend l'engin tel que son monde l'a sauvegardé, et il
     * est simulé de nouveau.
     */
    private static void rouvrir(GameTestHelper helper) {
        Essai essai = new Essai("rouvrir", "axion:example/buggy");
        Vec3[] pose = new Vec3[1];
        helper.startSequence()
                .thenExecute(() -> ouvrir(helper, essai, "fuite_rouvrir"))
                .thenWaitUntil(() -> chunksPrets(helper, essai))
                // il roule : il est sauvegardé en mouvement, comme un engin que son monde perd en route
                .thenExecute(() -> poser(helper, essai))
                .thenWaitUntil(() -> helper.assertTrue(essai.engin.hasPhysicalBounds() && essai.engin.seatingKnown(),
                        "l'engin est simulé"))
                .thenExecute(() -> monter(helper, essai))
                .thenIdle(30)
                .thenExecute(() -> {
                    pose[0] = essai.engin.position();
                    LOGGER.info("AXION fuite : rouvrir — l'engin {} est {}, sauvegardé : {}", essai.identite,
                            essai.engin.isRemoved() ? "retiré" : "vivant", essai.engin.save(new net.minecraft.nbt.CompoundTag()));
                    essai.joueur.stopRiding();
                    oublierFigurant(helper.getLevel().getServer(), essai.joueur);
                    ForgeAxionApi.view(essai.engin).vehicle().ifPresent(vehicule -> vehicule.drive(DriverInput.NONE));
                    oublierObservateur(essai.fort);
                    MondeEphemere.fermer(helper.getLevel().getServer(), essai.fort);
                    essai.fort = null;
                    essai.engin = null;
                    essai.joueur = null;
                })
                .thenExecute(() -> {
                    ouvrir(helper, essai, "fuite_rouvrir");
                    Observateurs.de(essai.fort.getServer()).positions.put(dimension(essai.fort),
                            new double[] {essai.depart.x, essai.depart.y, essai.depart.z});
                })
                .thenWaitUntil(() -> chunksPrets(helper, essai))
                .thenWaitUntil(() -> {
                    AxionEntity retrouve = essai.fort.getEntity(essai.identite) instanceof AxionEntity a ? a : null;
                    if (retrouve == null) {
                        List<String> vus = new ArrayList<>();
                        essai.fort.getAllEntities().forEach(e -> vus.add(e.getType().toShortString() + "@" + e.blockPosition()));
                        helper.fail("l'engin sauvegardé revient avec le monde rouvert : " + vus.size() + " entité(s) dans le monde rouvert "
                                + vus + ", chunk 0,0 " + essai.fort.getChunkSource().hasChunk(0, 0) + ", entités chargées "
                                + essai.fort.areEntitiesLoaded(net.minecraft.world.level.ChunkPos.asLong(0, 0)) + ", "
                                + essai.fort.getChunkSource().gatherStats() + ", gestionnaire " + gestionnaire(essai.fort)
                                + ", fichiers " + fichiers(helper.getLevel().getServer()));
                    }
                    essai.engin = retrouve;
                })
                .thenWaitUntil(() -> helper.assertTrue(essai.engin.hasPhysicalBounds(),
                        "l'engin rouvert reprend un corps simulé"))
                .thenExecute(() -> {
                    double ecart = essai.engin.position().subtract(pose[0]).length();
                    helper.assertTrue(ecart < 6.0, "il repart de là où le monde l'avait laissé, à " + ecart + " m");
                    essai.joueur = null;
                    oublierObservateur(essai.fort);
                    essai.corpsALaFermeture = jauge("axion.entity.bodies");
                    MondeEphemere.fermer(helper.getLevel().getServer(), essai.fort);
                    essai.fort = null;
                    essai.engin = null;
                    essai.debutAttente = System.nanoTime();
                    essai.limite = essai.debutAttente + ATTENTE_MAX_MS * 1_000_000L;
                })
                .thenWaitUntil(() -> ramasse(essai))
                .thenExecute(() -> verdict(essai))
                .thenSucceed();
    }
}
