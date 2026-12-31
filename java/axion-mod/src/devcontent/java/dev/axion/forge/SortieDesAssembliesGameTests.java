package dev.axion.forge;

import dev.axion.api.assembly.Assembly;
import dev.axion.api.assembly.AssemblyListener;
import dev.axion.content.ContentRegistry.ListenerEntry;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.PortalInfo;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.util.ITeleporter;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * ADR-187 D1 (précision du 2026-12-17) : toute sortie d'une assembly d'un monde est dite une fois et une seule, avec sa
 * cause, par quelque voie qu'elle sorte — son tronçon, {@code /kill}, l'API, un changement de monde, la fermeture du
 * monde.
 *
 * <p>Chaque test a son lot : la liste des écouteurs est globale, un test voisin qui la remettrait retirerait celui d'un
 * autre.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class SortieDesAssembliesGameTests {

    private static final String CAISSE = "axion:test/siege";

    private static final double DESSUS_DALLE = 2.0;

    private static final float[] DROIT = {0f, 0f, 0f, 1f};

    private SortieDesAssembliesGameTests() {}

    /** Ce qu'un écouteur a entendu, dans l'ordre. */
    private static final class Journal implements AssemblyListener {
        private record Vu(UUID uuid, Entity entity, String dit) {}

        private final List<Vu> vus = new ArrayList<>();
        /** Ce qu'une sortie a pu lire de son assembly. */
        private final List<String> lu = new ArrayList<>();

        @Override
        public void added(Assembly assembly, Cause cause) {
            vus.add(new Vu(assembly.id(), assembly.entity(), "ajoutée " + cause));
        }

        @Override
        public void removed(Assembly assembly, Cause cause) {
            vus.add(new Vu(assembly.id(), assembly.entity(), "retirée " + cause));
            lu.add(assembly.definition().id() + " en " + assembly.transform().position());
        }

        void ecouter() {
            List<ListenerEntry<AssemblyListener>> avec = new ArrayList<>(ContentListeners.assemblyListeners());
            avec.add(new ListenerEntry<>("essai", this));
            ContentListeners.publishAssembly(avec);
        }

        void finir() {
            ContentListeners.publishAssembly(EcouteursDeTest.sans(ContentListeners.assemblyListeners(), this));
        }

        /** {@return ce qui a été dit de cette entité} */
        List<String> de(Entity entity) {
            return vus.stream().filter(vu -> vu.entity() == entity).map(Vu::dit).toList();
        }

        /** {@return ce qui a été dit de cet identifiant, avec le monde de chaque entité} */
        List<String> de(UUID uuid) {
            return vus.stream().filter(vu -> vu.uuid().equals(uuid))
                    .map(vu -> vu.dit() + " " + vu.entity().level().dimension().location().getPath()).toList();
        }
    }

    private static AxionEntity caisse(GameTestHelper helper, double x, double z) {
        return AssembliesDeTest.poser(helper, CAISSE, new Vec3(x, DESSUS_DALLE + 1.0, z), DROIT);
    }

    private static void attendre(GameTestHelper helper, List<String> dits, List<String> attendus, String quand) {
        helper.assertTrue(dits.equals(attendus), quand + " : " + dits + " au lieu de " + attendus);
    }

    /**
     * Le déchargement ordinaire d'un tronçon : Minecraft cesse d'abord de suivre ses entités, sans raison de retrait,
     * puis les retire. Cachée puis revue, l'assembly n'est ni retirée ni ajoutée ; déchargée, elle est dite
     * {@code UNLOADED} une fois ; relue, {@code LOADED}.
     */
    @GameTest(template = "test/plancher_16", batch = "sortie_troncon", timeoutTicks = 2400)
    public static void adr187_UnTronconQuiSeDechargeDitLaSortieUneFois(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        ServerLevel level = helper.getLevel();
        Journal journal = new Journal();
        journal.ecouter();
        AxionEntity assembly = caisse(helper, 4.5, 4.5);
        UUID uuid = assembly.getUUID();
        ChunkPos[] troncon = {null};
        FullChunkStatus[] statut = {null};
        AxionEntity[] relue = {null};
        int[] etape = {0};
        helper.onEachTick(() -> {
            if (etape[0] == 0 && assembly.simulated()) {
                troncon[0] = new ChunkPos(assembly.blockPosition());
                statut[0] = PersistanceGameTests.statut(level, troncon[0]);
                PersistanceGameTests.suivre(level, troncon[0], FullChunkStatus.INACCESSIBLE);
                PersistanceGameTests.suivre(level, troncon[0], statut[0]);
                attendre(helper, journal.de(assembly), List.of("ajoutée CREATED"), "cachée puis revue");
                etape[0] = 1;
            } else if (etape[0] == 1 && assembly.simulated()) {
                PersistanceGameTests.suivre(level, troncon[0], FullChunkStatus.INACCESSIBLE);
                etape[0] = 2;
            } else if (etape[0] == 2 && assembly.isRemoved()) {
                PersistanceGameTests.suivre(level, troncon[0], statut[0]);
                etape[0] = 3;
            } else if (etape[0] == 3 && level.getEntity(uuid) instanceof AxionEntity entite && entite != assembly) {
                relue[0] = entite;
                etape[0] = 4;
            }
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(etape[0] == 4, "étape " + etape[0] + ", dit : " + journal.de(assembly));
            try {
                attendre(helper, journal.de(assembly), List.of("ajoutée CREATED", "retirée UNLOADED"), "déchargée");
                attendre(helper, journal.de(relue[0]), List.of("ajoutée LOADED"), "relue");
                helper.assertTrue(!journal.lu.isEmpty(), "lisible à sa sortie");
                relue[0].discard();
                attendre(helper, journal.de(relue[0]), List.of("ajoutée LOADED", "retirée DESTROYED"), "détruite");
                attendre(helper, journal.de(assembly), List.of("ajoutée CREATED", "retirée UNLOADED"), "rien de plus");
            } finally {
                journal.finir();
                relue[0].discard();
            }
        });
    }

    /** Retirée par l'API ou tuée pendant que son tronçon est caché : dite {@code DESTROYED}, une fois. */
    @GameTest(template = "test/plancher_16", batch = "sortie_cachee", timeoutTicks = 600)
    public static void adr187_UneAssemblyCacheeRetireeEstDiteDetruite(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        ServerLevel level = helper.getLevel();
        Journal journal = new Journal();
        journal.ecouter();
        AxionEntity parApi = caisse(helper, 4.5, 4.5);
        AxionEntity parKill = caisse(helper, 4.5, 9.5);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(parApi.simulated() && parKill.simulated(), "simulées"))
                .thenExecute(() -> {
                    List<ChunkPos> troncons = new ArrayList<>();
                    List<FullChunkStatus> statuts = new ArrayList<>();
                    for (AxionEntity assembly : List.of(parApi, parKill)) {
                        ChunkPos troncon = new ChunkPos(assembly.blockPosition());
                        if (!troncons.contains(troncon)) {
                            troncons.add(troncon);
                            statuts.add(PersistanceGameTests.statut(level, troncon));
                        }
                    }
                    try {
                        troncons.forEach(t -> PersistanceGameTests.suivre(level, t, FullChunkStatus.INACCESSIBLE));
                        attendre(helper, journal.de(parApi), List.of("ajoutée CREATED"), "seulement cachée");
                        Assembly vue = ForgeAxionApi.view(parApi);
                        vue.remove();
                        vue.remove();
                        parKill.kill();
                        parKill.discard();
                        attendre(helper, journal.de(parApi), List.of("ajoutée CREATED", "retirée DESTROYED"), "API");
                        attendre(helper, journal.de(parKill), List.of("ajoutée CREATED", "retirée DESTROYED"), "kill");
                    } finally {
                        for (int i = 0; i < troncons.size(); i++) {
                            PersistanceGameTests.suivre(level, troncons.get(i), statuts.get(i));
                        }
                        journal.finir();
                        parApi.discard();
                        parKill.discard();
                    }
                })
                .thenSucceed();
    }

    /** {@code /kill}, l'API, et le joueur qui l'emporte en partant : chacune dite une fois, avec sa cause. */
    @GameTest(template = "test/plancher_16", batch = "sortie_voies", timeoutTicks = 200)
    public static void adr187_KillApiEtDepartDuJoueurSontDitsUneFois(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        ServerLevel level = helper.getLevel();
        Journal journal = new Journal();
        journal.ecouter();
        AxionEntity parCommande = caisse(helper, 4.5, 3.5);
        AxionEntity parApi = caisse(helper, 4.5, 8.5);
        AxionEntity avecJoueur = caisse(helper, 4.5, 13.5);
        helper.startSequence()
                .thenIdle(5)
                .thenExecute(() -> {
                    try {
                        level.getServer().getCommands().performPrefixedCommand(
                                level.getServer().createCommandSourceStack().withSuppressedOutput(),
                                "kill " + parCommande.getUUID());
                        ForgeAxionApi.view(parApi).remove();
                        avecJoueur.setRemoved(Entity.RemovalReason.UNLOADED_WITH_PLAYER);
                    } catch (RuntimeException faute) {
                        journal.finir();
                        throw faute;
                    }
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    try {
                        attendre(helper, journal.de(parCommande), List.of("ajoutée CREATED", "retirée DESTROYED"),
                                "/kill");
                        attendre(helper, journal.de(parApi), List.of("ajoutée CREATED", "retirée DESTROYED"), "API");
                        attendre(helper, journal.de(avecJoueur), List.of("ajoutée CREATED", "retirée UNLOADED"),
                                "le joueur part");
                    } finally {
                        journal.finir();
                    }
                })
                .thenSucceed();
    }

    /**
     * Les deux voies d'un changement de monde — un portail, qui ajoute la copie avant de retirer l'originale, et
     * {@code /tp}, qui fait l'inverse — disent {@code LEFT_DIMENSION} dans l'ancien monde puis {@code CREATED} dans le
     * nouveau, dans cet ordre.
     */
    @GameTest(template = "test/plancher_16", batch = "sortie_monde", timeoutTicks = 600)
    public static void adr187_UnChangementDeMondeDitLeDepartAvantLArrivee(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        ServerLevel nether = helper.getLevel().getServer().getLevel(Level.NETHER);
        helper.assertTrue(nether != null, "le serveur d'essai a un nether");
        ChunkPos arrivee = new ChunkPos(40, 40);
        // Chargé d'emblée, et aucune attente sur ses entités : le serveur d'essai tourne sans pause, et leur lecture, qui se
        // fait en temps réel, dépassait à machine chargée le délai compté en ticks.
        nether.setChunkForced(arrivee.x, arrivee.z, true);
        nether.getChunk(arrivee.x, arrivee.z);
        Journal journal = new Journal();
        journal.ecouter();
        AxionEntity parPortail = caisse(helper, 4.5, 4.5);
        AxionEntity parCommande = caisse(helper, 4.5, 9.5);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(parPortail.simulated() && parCommande.simulated(), "simulées"))
                .thenExecute(() -> {
                    Vec3 ici = new Vec3(arrivee.getMiddleBlockX(), 100.0, arrivee.getMiddleBlockZ());
                    try {
                        Entity copie = parPortail.changeDimension(nether, new ITeleporter() {
                            @Override
                            public PortalInfo getPortalInfo(Entity entity, ServerLevel destination,
                                    Function<ServerLevel, PortalInfo> defaut) {
                                return new PortalInfo(ici, Vec3.ZERO, entity.getYRot(), entity.getXRot());
                            }
                        });
                        helper.assertTrue(copie != null && parCommande.teleportTo(nether, ici.x + 4.0, ici.y, ici.z,
                                java.util.Set.of(), parCommande.getYRot(), 0f), "recopiées au nether");
                        List<String> attendus = List.of("ajoutée CREATED overworld", "retirée LEFT_DIMENSION overworld",
                                "ajoutée CREATED the_nether");
                        attendre(helper, journal.de(parPortail.getUUID()), attendus, "portail");
                        attendre(helper, journal.de(parCommande.getUUID()), attendus, "/tp");
                    } finally {
                        journal.finir();
                        for (AxionEntity assembly : List.of(parPortail, parCommande)) {
                            if (nether.getEntity(assembly.getUUID()) instanceof AxionEntity copie) {
                                copie.discard();
                            }
                        }
                        nether.setChunkForced(arrivee.x, arrivee.z, false);
                    }
                })
                .thenSucceed();
    }

    /**
     * T-1715 : posée et que plus rien ne charge, une assembly part avec son chunk. Reposée à sa place à chaque tick, elle le
     * rechargeait elle-même, et un parc de véhicules garés restait en mémoire jusqu'à l'arrêt du serveur.
     */
    @GameTest(template = "test/plancher_16", batch = "sortie_chunk", timeoutTicks = 600)
    public static void t1715_UneAssemblyGareePartAvecSonChunk(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        // Loin de tout essai et de tout joueur ; le monde plat y a son sol.
        ChunkPos loin = new ChunkPos(-700, 700);
        level.setChunkForced(loin.x, loin.z, true);
        level.getChunk(loin.x, loin.z);
        Journal journal = new Journal();
        journal.ecouter();
        int sol = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING,
                loin.getMiddleBlockX(), loin.getMiddleBlockZ());
        AxionEntity garee = AssembliesDeTest.poser(level, CAISSE,
                Vec3.atBottomCenterOf(loin.getMiddleBlockPosition(sol)), DROIT);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(garee.simulated(), "simulée"))
                .thenIdle(100)
                .thenExecute(() -> {
                    helper.assertTrue(level.getChunkSource().getChunkNow(loin.x, loin.z) != null, "chargé tant qu'on le force");
                    level.setChunkForced(loin.x, loin.z, false);
                })
                .thenWaitUntil(() -> {
                    helper.assertTrue(level.getChunkSource().getChunkNow(loin.x, loin.z) == null, "son chunk se décharge");
                    attendre(helper, journal.de(garee), List.of("ajoutée CREATED", "retirée UNLOADED"), "elle part avec lui");
                })
                .thenExecute(journal::finir)
                .thenSucceed();
    }

    /**
     * Un monde qui se ferme — l'arrêt du serveur, une dimension qu'un mod décharge — ne retire pas ses entités : ses
     * assemblies sont dites {@code UNLOADED}, une fois.
     */
    @GameTest(template = "test/plancher_16", batch = "sortie_fermeture", timeoutTicks = 600)
    public static void adr187_UnMondeQuiSeFermeDitSesAssembliesDechargees(GameTestHelper helper) {
        ServerLevel nether = helper.getLevel().getServer().getLevel(Level.NETHER);
        helper.assertTrue(nether != null, "le serveur d'essai a un nether");
        ChunkPos loin = new ChunkPos(60, -60);
        nether.setChunkForced(loin.x, loin.z, true);
        nether.getChunk(loin.x, loin.z);
        Journal journal = new Journal();
        journal.ecouter();
        AxionEntity[] assembly = {null};
        helper.startSequence()
                .thenExecute(() -> {
                    BlockPos centre = loin.getMiddleBlockPosition(100);
                    assembly[0] = AssembliesDeTest.poser(nether, CAISSE, Vec3.atBottomCenterOf(centre), DROIT);
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    try {
                        List<String> fermee = List.of("ajoutée CREATED", "retirée UNLOADED");
                        MinecraftForge.EVENT_BUS.post(new LevelEvent.Unload(nether));
                        attendre(helper, journal.de(assembly[0]), fermee, "le monde se ferme");
                        MinecraftForge.EVENT_BUS.post(new LevelEvent.Unload(nether));
                        assembly[0].discard();
                        attendre(helper, journal.de(assembly[0]), fermee, "une fois seulement");
                    } finally {
                        journal.finir();
                        assembly[0].discard();
                        nether.setChunkForced(loin.x, loin.z, false);
                    }
                })
                .thenSucceed();
    }
}
