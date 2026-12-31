package dev.axion.lifecycle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.asset.AssetSource;
import dev.axion.bootstrap.BootstrapOutcome;
import dev.axion.bootstrap.BootstrapOutcome.Phase;
import dev.axion.bootstrap.BootstrapOutcome.Reason;
import dev.axion.config.ConfigLoader;
import dev.axion.config.ConfigSchema.Scope;
import dev.axion.platform.PlatformAdapter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** T-100..T-103 — cycle de vie du mod, indépendamment de la plateforme (C-01). */
class AxionRuntimeTest {

    @TempDir
    Path gameDir;

    /** Plateforme simulée : c'est tout ce que le moteur voit de son hôte. */
    private record FakePlatform(Path dir, boolean client) implements PlatformAdapter {
        @Override
        public String platformName() {
            return "test-1";
        }

        @Override
        public String minecraftVersion() {
            return "1.20.1";
        }

        @Override
        public boolean isModLoaded(String modid) {
            return false;
        }

        @Override
        public boolean isAuthoritativeThread() {
            return true;
        }

        @Override
        public boolean isClient() {
            return client;
        }

        @Override
        public long currentTick() {
            return 0;
        }

        @Override
        public void runOnAuthoritativeThread(Runnable work) {
            work.run();
        }

        @Override
        public Path gameDir() {
            return dir;
        }

        @Override
        public Path configDir() {
            return dir;
        }
    }

    /** Surface native simulée, qui note les contextes qu'on lui demande de fermer. */
    private static class RecordingNative implements dev.axion.bootstrap.NativeApi {
        private final List<Long> closed = new java.util.ArrayList<>();
        private final List<Long> emptied = new java.util.ArrayList<>();

        @Override
        public int resetSimulation(long context) {
            emptied.add(context);
            return 0;
        }

        @Override
        public int abiVersion() {
            return 1;
        }

        @Override
        public long initialize(byte[] configCbor, int side) {
            return 1L;
        }

        @Override
        public int close(long context) {
            closed.add(context);
            return 0;
        }

        @Override
        public java.nio.ByteBuffer acquire(long context, int kind, long minCapacity) {
            return java.nio.ByteBuffer.allocateDirect((int) minCapacity);
        }

        @Override
        public int release(long context, int kind, int generation) {
            return 0;
        }

        @Override
        public String lastErrorMessage(long context) {
            return "";
        }

        @Override
        public String metricsJson(long context) {
            return "{}";
        }
    }

    private BootstrapOutcome ready() {
        return new BootstrapOutcome(
                Phase.READY,
                42L,
                ConfigLoader.load(Scope.COMMON, gameDir, new Properties()),
                null,
                "",
                120L,
                List.of());
    }

    private BootstrapOutcome disabled() {
        return new BootstrapOutcome(
                Phase.DISABLED,
                0L,
                ConfigLoader.load(Scope.COMMON, gameDir, new Properties()),
                Reason.NATIVE_UNAVAILABLE,
                "natif absent",
                -1L,
                List.of());
    }

    @Test
    @DisplayName("T-100 : cycle de vie nominal d'un serveur")
    void cycleNominalServeur() {
        RecordingNative api = new RecordingNative();
        AxionRuntime runtime = new AxionRuntime((platform, properties) -> ready(), api);
        assertEquals(LifecyclePhase.UNLOADED, runtime.phase());

        runtime.onConstructed(new FakePlatform(gameDir, false));
        assertEquals(LifecyclePhase.CONSTRUCTED, runtime.phase());

        runtime.onSetup(new Properties());
        assertEquals(LifecyclePhase.SETUP, runtime.phase());
        assertNotNull(runtime.outcome());
        // Rien ne tourne encore : le démarrage a réussi, mais aucun monde
        // n'existe.
        assertFalse(runtime.isOperational());

        runtime.onLoadComplete();
        runtime.onServerStarting();
        assertEquals(LifecyclePhase.RUNNING_SERVER, runtime.phase());
        assertTrue(runtime.isOperational());

        runtime.onTick();
        runtime.onTick();

        // T-1760 : la dernière sauvegarde, entre les deux événements, lit encore la tôle au natif (R-2286).
        runtime.onServerStopping();
        assertEquals(LifecyclePhase.STOPPING, runtime.phase());
        assertEquals(List.of(), api.closed, "contexte fermé avant la dernière sauvegarde");
        assertNotNull(runtime.fieldIo(), "la dernière sauvegarde ne lit plus la tôle");

        runtime.onServerStopped();
        assertEquals(LifecyclePhase.UNLOADED, runtime.phase());
        assertEquals(List.of(), api.emptied, "le contexte se ferme : il n'y a rien à vider");
        assertNull(runtime.outcome(), "l'issue devrait être relâchée à l'arrêt");
        assertFalse(runtime.isOperational());
        // Le contexte natif doit être rendu, et une seule fois : c'est lui qui
        // porte le bilan des allocations (R-322).
        assertEquals(List.of(42L), api.closed, "contexte natif non fermé à l'arrêt");
    }

    @Test
    @DisplayName("T-1515 : pause, pas à pas et budget de la simulation — états et refus (ADR-243 D10)")
    void pauseEtPasAPas() {
        AxionRuntime runtime = new AxionRuntime((platform, properties) -> ready(), new RecordingNative());
        runtime.onConstructed(new FakePlatform(gameDir, false));
        runtime.onSetup(new Properties());
        assertFalse(runtime.simulationPaused());
        assertEquals(0, runtime.simulationStepsPending());

        runtime.pauseSimulation();
        assertTrue(runtime.simulationPaused());
        assertEquals(0, runtime.simulationStepsPending(), "en pause, rien n'est en attente");

        runtime.stepSimulation(3);
        assertTrue(runtime.simulationPaused(), "un pas à pas remet en pause quand il a fini, il ne reprend pas");
        assertEquals(3, runtime.simulationStepsPending());
        assertThrows(IllegalArgumentException.class, () -> runtime.stepSimulation(0));
        assertThrows(IllegalArgumentException.class, () -> runtime.stepSimulation(-2));
        assertEquals(3, runtime.simulationStepsPending(), "un refus ne change rien");

        runtime.resumeSimulation();
        assertFalse(runtime.simulationPaused());
        assertEquals(0, runtime.simulationStepsPending(), "reprendre oublie les pas en attente");

        runtime.stepSimulation(1);
        assertTrue(runtime.simulationPaused(), "un pas sur une simulation en marche la met d'abord en pause");
    }

    @Test
    @DisplayName("T-1515 : le budget jugé se pose et se rend ; un budget négatif est refusé")
    void budgetDeLaSimulation() {
        AxionRuntime runtime = new AxionRuntime((platform, properties) -> ready(), new RecordingNative());
        runtime.onConstructed(new FakePlatform(gameDir, false));
        runtime.onSetup(new Properties());
        long configure = runtime.outcome().config().getInt("budgets.sim_ns_per_tick");
        runtime.overrideSimulationBudget(123_456L);
        assertEquals(123_456L, runtime.degradationBudgetNs());
        runtime.overrideSimulationBudget(0L);
        assertEquals(0L, runtime.degradationBudgetNs(), "0 : sans limite");
        assertThrows(IllegalArgumentException.class, () -> runtime.overrideSimulationBudget(-1L));
        assertEquals(0L, runtime.degradationBudgetNs());
        runtime.clearSimulationBudget();
        assertEquals(configure, runtime.degradationBudgetNs());
    }

    @Test
    @DisplayName("Une fermeture native qui échoue n'empêche pas l'arrêt d'aboutir")
    void fermetureNativeQuiEchoue() {
        dev.axion.bootstrap.NativeApi fautif = new RecordingNative() {
            @Override
            public int close(long context) {
                throw new UnsatisfiedLinkError("bibliothèque déjà déchargée");
            }
        };
        AxionRuntime runtime = new AxionRuntime((platform, properties) -> ready(), fautif);

        runtime.onConstructed(new FakePlatform(gameDir, false));
        runtime.onSetup(new Properties());
        runtime.onLoadComplete();
        runtime.onServerStarting();
        runtime.onServerStopping();
        runtime.onServerStopped();

        // Rester bloqué en STOPPING empêcherait tout redémarrage propre.
        assertEquals(LifecyclePhase.UNLOADED, runtime.phase());
        assertTrue(
                runtime.transitions().stream().anyMatch(line -> line.contains("impossible")),
                () -> "échec de fermeture non consigné : " + runtime.transitions());
    }

    @Test
    @DisplayName("R-321 : les handles détenus hors du runtime sont rendus avant la fermeture")
    void lesLiberateursPassentAvantLaFermeture() {
        List<String> ordre = new java.util.ArrayList<>();
        RecordingNative api = new RecordingNative() {
            @Override
            public int close(long context) {
                ordre.add("fermeture");
                return super.close(context);
            }
        };
        AxionRuntime runtime = new AxionRuntime((platform, properties) -> ready(), api);
        runtime.addNativeReleaser(() -> {
            throw new IllegalStateException("libérateur fautif");
        });
        runtime.addNativeReleaser(() -> ordre.add("libération"));

        runtime.onConstructed(new FakePlatform(gameDir, false));
        runtime.onSetup(new Properties());
        runtime.onLoadComplete();
        runtime.onServerStarting();
        runtime.onServerStopping();
        runtime.onServerStopped();

        // Un handle encore vivant à la fermeture compterait comme oublié (R-322) ; un
        // libérateur fautif n'empêche ni les autres ni la fermeture.
        assertEquals(List.of("libération", "fermeture"), ordre);
        assertTrue(
                runtime.transitions().stream().anyMatch(line -> line.contains("libérateur fautif")),
                () -> "échec de libération non consigné : " + runtime.transitions());
    }

    @Test
    @DisplayName("T-101 : un démarrage désactivé laisse le cycle se dérouler")
    void cycleAvecDemarrageDesactive() {
        AxionRuntime runtime = new AxionRuntime((platform, properties) -> disabled());

        runtime.onConstructed(new FakePlatform(gameDir, false));
        runtime.onSetup(new Properties());
        runtime.onLoadComplete();
        runtime.onServerStarting();

        // Le mod suit son cycle normalement : c'est le jeu qui doit rester
        // jouable, pas AXION qui doit fonctionner à tout prix.
        assertEquals(LifecyclePhase.RUNNING_SERVER, runtime.phase());
        assertFalse(runtime.isOperational(), "opérationnel malgré un natif absent");

        runtime.onTick();
        runtime.onServerStopping();
        runtime.onServerStopped();
        assertEquals(LifecyclePhase.UNLOADED, runtime.phase());
    }

    @Test
    @DisplayName("T-102 : une transition inattendue est constatée, pas subie")
    void transitionInattendueIgnoree() {
        AxionRuntime runtime = new AxionRuntime((platform, properties) -> ready());

        // Un tick avant toute construction : rien ne doit se produire, et
        // surtout rien ne doit remonter.
        runtime.onTick();
        assertEquals(LifecyclePhase.UNLOADED, runtime.phase());

        // Un setup sans construction préalable ne fait pas avancer le cycle.
        runtime.onSetup(new Properties());
        assertEquals(LifecyclePhase.UNLOADED, runtime.phase());
        assertNull(runtime.outcome(), "le démarrage a eu lieu hors séquence");

        assertTrue(
                runtime.transitions().stream().anyMatch(line -> line.contains("ignorée")),
                () -> "transition non signalée : " + runtime.transitions());

        // Le cycle reprend normalement dès que l'ordre est respecté.
        runtime.onConstructed(new FakePlatform(gameDir, false));
        runtime.onSetup(new Properties());
        assertEquals(LifecyclePhase.SETUP, runtime.phase());
    }

    @Test
    @DisplayName("T-103 : un démarrage qui échoue n'interrompt pas le cycle")
    void demarrageQuiLeveUneException() {
        AtomicInteger appels = new AtomicInteger();
        AxionRuntime runtime = new AxionRuntime((platform, properties) -> {
            appels.incrementAndGet();
            throw new IllegalStateException("démarrage fautif");
        });

        runtime.onConstructed(new FakePlatform(gameDir, false));
        // Ne doit rien lever : le garde absorbe, et le mod reste chargé.
        runtime.onSetup(new Properties());

        assertEquals(1, appels.get());
        assertNull(runtime.outcome());
        assertFalse(runtime.isOperational());
        // Le hook a bien enregistré l'incident.
        assertEquals(1, runtime.guards().get("setup").consecutiveFailures());
        assertFalse(runtime.guards().get("setup").isDisabled(), "désactivé dès le premier échec");

        // La suite du cycle continue de se dérouler normalement : Forge émet
        // LoadComplete puis ServerStarting quoi qu'il soit arrivé au setup.
        runtime.onLoadComplete();
        runtime.onServerStarting();
        assertEquals(LifecyclePhase.RUNNING_SERVER, runtime.phase());
    }

    @Test
    @DisplayName("Un client peut ouvrir un monde local : la transition est admise")
    void clientPuisServeurIntegre() {
        AxionRuntime runtime = new AxionRuntime((platform, properties) -> ready());

        runtime.onConstructed(new FakePlatform(gameDir, true));
        runtime.onSetup(new Properties());
        runtime.onLoadComplete();
        runtime.onClientTick();
        assertEquals(LifecyclePhase.RUNNING_CLIENT, runtime.phase());

        // Ouvrir un monde solo démarre un serveur intégré sans quitter le
        // client.
        runtime.onServerStarting();
        assertEquals(LifecyclePhase.RUNNING_SERVER, runtime.phase());
        assertTrue(runtime.isOperational());
    }


    @Test
    @DisplayName("Revenir au menu principal ne ferme pas le runtime natif, et vide sa simulation (T-1759, R-2286)")
    void retourAuMenuPrincipal() {
        RecordingNative api = new RecordingNative();
        AxionRuntime runtime = new AxionRuntime((platform, properties) -> ready(), api);

        runtime.onConstructed(new FakePlatform(gameDir, true));
        runtime.onSetup(new Properties());
        runtime.onLoadComplete();
        runtime.onClientTick();
        runtime.onServerStarting();
        assertTrue(runtime.isOperational());

        // Quitter un monde solo arrête le serveur intégré. Le jeu, lui,
        // continue de tourner : fermer le contexte natif ici laissait AXION
        // mort pour tout le reste de la session, sans qu'aucune erreur ne le
        // signale. Le premier lancement réel du client l'a montré.
        runtime.onServerStopping();
        assertEquals(LifecyclePhase.RUNNING_CLIENT, runtime.phase());
        assertNotNull(runtime.outcome(), "l'issue du démarrage a été relâchée");
        assertEquals(List.of(), api.closed, "contexte natif fermé au retour au menu");
        // T-1759 : la dernière sauvegarde, entre les deux événements, lit encore la tôle au natif ; ensuite tout part.
        assertEquals(List.of(), api.emptied, "simulation vidée avant la dernière sauvegarde");
        runtime.onServerStopped();
        assertEquals(List.of(42L), api.emptied, "le monde suivant retrouverait les engins et le terrain de celui-ci");

        // Le monde suivant retrouve un moteur opérationnel.
        runtime.onServerStarting();
        assertEquals(LifecyclePhase.RUNNING_SERVER, runtime.phase());
        assertTrue(runtime.isOperational(), "AXION est resté inactif au second monde");

        // Et c'est bien l'arrêt du jeu qui rend le contexte, une seule fois.
        runtime.onGameShuttingDown();
        runtime.onServerStopping();
        assertEquals(List.of(), api.closed, "fenêtre fermée en pleine partie : le monde se sauve encore");
        runtime.onServerStopped();
        assertEquals(LifecyclePhase.UNLOADED, runtime.phase());
        assertEquals(List.of(42L), api.closed, "contexte natif non rendu à l'arrêt du jeu");
        assertEquals(List.of(42L), api.emptied, "le contexte se ferme : il n'y a rien à vider");
    }

    @Test
    @DisplayName("Quitter le jeu depuis le menu principal rend le contexte natif")
    void arretDepuisLeMenuPrincipal() {
        RecordingNative api = new RecordingNative();
        AxionRuntime runtime = new AxionRuntime((platform, properties) -> ready(), api);

        runtime.onConstructed(new FakePlatform(gameDir, true));
        runtime.onSetup(new Properties());
        runtime.onLoadComplete();
        runtime.onClientTick();

        // Aucun serveur n'a jamais tourné : rien ne viendra après, la
        // fermeture a lieu tout de suite.
        runtime.onGameShuttingDown();
        assertEquals(LifecyclePhase.UNLOADED, runtime.phase());
        assertEquals(List.of(42L), api.closed, "contexte natif non rendu");
    }

    @Test
    @DisplayName("L'ordre d'arrêt d'un serveur dédié ne signale aucune anomalie")
    void ordreDArretDuServeurDedie() {
        RecordingNative api = new RecordingNative();
        AxionRuntime runtime = new AxionRuntime((platform, properties) -> ready(), api);

        runtime.onConstructed(new FakePlatform(gameDir, false));
        runtime.onSetup(new Properties());
        runtime.onLoadComplete();
        runtime.onServerStarting();

        // Forge émet ServerStopping, GameShuttingDown puis ServerStopped sur un
        // serveur dédié : c'est l'ordre courant, constaté au lancement réel.
        runtime.onServerStopping();
        runtime.onGameShuttingDown();
        runtime.onServerStopped();

        assertEquals(LifecyclePhase.UNLOADED, runtime.phase());
        assertEquals(List.of(42L), api.closed, "contexte natif fermé plusieurs fois");
        // Journaliser une « transition ignorée » ici inquiéterait pour rien :
        // il ne s'est rien passé d'inattendu.
        assertTrue(
                runtime.transitions().stream().noneMatch(line -> line.contains("ignorée")),
                () -> "arrêt nominal signalé comme anomalie : " + runtime.transitions());
    }

    @Test
    @DisplayName("Un serveur dédié tombé en erreur, qui n'a pas dit qu'il s'arrêtait, rend quand même le contexte natif (R-2286)")
    void serveurTombeEnErreur() {
        RecordingNative api = new RecordingNative();
        AxionRuntime runtime = new AxionRuntime((platform, properties) -> ready(), api);

        runtime.onConstructed(new FakePlatform(gameDir, false));
        runtime.onSetup(new Properties());
        runtime.onLoadComplete();
        runtime.onServerStarting();
        runtime.onGameShuttingDown();
        assertEquals(List.of(), api.closed);
        runtime.onServerStopped();

        assertEquals(LifecyclePhase.UNLOADED, runtime.phase());
        assertEquals(List.of(42L), api.closed, "contexte natif non rendu");
    }

    @Test
    @DisplayName("Le contexte natif n'est rendu qu'une fois")
    void fermetureIdempotente() {
        RecordingNative api = new RecordingNative();
        AxionRuntime runtime = new AxionRuntime((platform, properties) -> ready(), api);

        runtime.onConstructed(new FakePlatform(gameDir, false));
        runtime.onSetup(new Properties());
        runtime.onLoadComplete();
        runtime.onServerStarting();

        runtime.onServerStopping();
        runtime.onServerStopping();
        runtime.onServerStopped();
        runtime.onServerStopped();

        // Fermer deux fois le même contexte serait un appel natif sur un jeton
        // périmé : le cycle doit l'empêcher, pas la bibliothèque.
        assertEquals(List.of(42L), api.closed, "contexte natif fermé plusieurs fois");
        assertEquals(LifecyclePhase.UNLOADED, runtime.phase());
    }

    @Test
    @DisplayName("Les ticks du client ne remplissent pas le journal des transitions")
    void ticksClientSilencieuxApresLePremier() {
        AxionRuntime runtime = new AxionRuntime((platform, properties) -> ready());

        runtime.onConstructed(new FakePlatform(gameDir, true));
        runtime.onSetup(new Properties());
        runtime.onLoadComplete();
        runtime.onClientTick();

        int apresLePremier = runtime.transitions().size();
        for (int index = 0; index < 100; index++) {
            runtime.onClientTick();
        }

        // Une transition refusée par tick ferait grossir le journal sans fin.
        assertEquals(apresLePremier, runtime.transitions().size(),
                () -> "journal grossi par les ticks : " + runtime.transitions());
    }

    @Test
    @DisplayName("La plateforme est consignée dès la construction")
    void plateformeConsignee() {
        AxionRuntime runtime = new AxionRuntime((platform, properties) -> ready());
        runtime.onConstructed(new FakePlatform(gameDir, false));

        assertTrue(
                runtime.transitions().stream().anyMatch(line -> line.contains("test-1")),
                () -> "plateforme non consignée : " + runtime.transitions());
        assertTrue(
                runtime.transitions().stream().anyMatch(line -> line.contains("1.20.1")),
                () -> "version de Minecraft non consignée : " + runtime.transitions());
    }

    /** Groupes de collision simulés, {@code <ns>:axion/collision_groups/<nom>.json} → contenu. */
    private static AssetSource groupes(String... noms) {
        Map<String, byte[]> fichiers = new LinkedHashMap<>();
        for (String nom : noms) {
            fichiers.put("mymod:axion/collision_groups/" + nom + ".json", "{}".getBytes(StandardCharsets.UTF_8));
        }
        return new AssetSource() {
            @Override
            public List<String> list() {
                return List.copyOf(fichiers.keySet());
            }

            @Override
            public byte[] read(String path) {
                return fichiers.get(path);
            }
        };
    }

    @Test
    @DisplayName("ADR-132 A1 : le registre des groupes passe aux definitions, et un registre changé se dit")
    void registreDesGroupesDeCollision() {
        AxionRuntime runtime = new AxionRuntime((platform, properties) -> ready(), new RecordingNative());
        runtime.onConstructed(new FakePlatform(gameDir, false));
        runtime.onSetup(new Properties());

        assertEquals(1, runtime.onCollisionGroupReload(groupes("a")));
        assertEquals(List.of("mymod:a"), runtime.collisionGroups().ids());
        assertTrue(runtime.transitions().contains("1 groupe(s) de collision tiers chargé(s), 0 refusé(s)"),
                () -> "chargement non consigné : " + runtime.transitions());

        // Les definitions chargées ensuite sont validées contre ce registre, et le gardent.
        runtime.onDefinitionReload(groupes());
        assertSame(runtime.collisionGroups(), runtime.definitions().collisionGroups());

        // Un rechargement identique ne dit rien ; un registre qui change, si.
        runtime.onCollisionGroupReload(groupes("a"));
        assertTrue(runtime.transitions().stream().noneMatch(line -> line.contains("changé")),
                () -> "registre inchangé signalé : " + runtime.transitions());
        runtime.onCollisionGroupReload(groupes("a", "b"));
        assertTrue(runtime.transitions().stream().anyMatch(line -> line.contains("registre des groupes de collision changé")),
                () -> "registre changé non consigné : " + runtime.transitions());
    }

    /** Fichiers simulés, chemin de ressource → contenu. */
    private static AssetSource fichiers(Map<String, String> contenus) {
        return new AssetSource() {
            @Override
            public List<String> list() {
                return List.copyOf(contenus.keySet());
            }

            @Override
            public byte[] read(String path) {
                return contenus.get(path).getBytes(StandardCharsets.UTF_8);
            }
        };
    }

    @Test
    @DisplayName("ADR-145 : matériaux, puis mappage bloc → matériau, puis definitions qui les gardent")
    void materiauxPhysiques() {
        AxionRuntime runtime = new AxionRuntime((platform, properties) -> ready(), new RecordingNative());
        runtime.onConstructed(new FakePlatform(gameDir, false));
        runtime.onSetup(new Properties());

        assertEquals(1, runtime.onPhysicsMaterialReload(fichiers(Map.of(
                "mymod:axion/physics_materials/glace.json", "{\"friction\": 0.05}"))));
        assertTrue(runtime.physicsMaterials().knows("mymod:glace"));
        assertTrue(runtime.transitions().contains("1 matériau(x) physique(s) chargé(s), 0 refusé(s)"),
                () -> "chargement non consigné : " + runtime.transitions());

        runtime.onBlockMaterialReload(fichiers(Map.of("mymod:axion/block_materials/base.json",
                "{\"schema\": 1, \"by_block\": {\"minecraft:ice\": \"mymod:glace\"}}")));
        assertEquals(0.05f, runtime.blockMaterials().resolve("minecraft:ice", List.of()).friction());

        // Les definitions chargées ensuite sont validées contre ces matériaux, et les gardent.
        runtime.onDefinitionReload(fichiers(Map.of()));
        assertSame(runtime.physicsMaterials(), runtime.definitions().physicsMaterials());
    }

    @Test
    @DisplayName("ADR-150 D5 : le registre d'un serveur distant devient celui du rendu, et la déconnexion l'oublie")
    void leRegistreDUnServeurDistantSOublieALaDeconnexion() {
        AxionRuntime runtime = new AxionRuntime((platform, properties) -> null);
        dev.axion.net.RegistryContent registre = dev.axion.net.RegistryContent.builder()
                .add(dev.axion.net.RegistryContent.Family.DEFINITIONS, "mymod:axion/definitions/caisse.json",
                        "{\"schema\": 1, \"asset\": \"mymod:models/caisse.glb\", \"kind\": \"visual\"}"
                                .getBytes(StandardCharsets.UTF_8))
                .build();

        List<String> journal = runtime.applyRemoteRegistry(registre);
        assertEquals(List.of("mymod:caisse"), runtime.definitions().ids());
        assertTrue(journal.get(0).startsWith("registre du serveur appliqué : 1 definition(s)"), journal::toString);
        assertTrue(runtime.transitions().isEmpty(), "appelé depuis Netty : rien dans les transitions");

        runtime.onRemoteDisconnect();
        assertEquals(0, runtime.definitions().size());
        runtime.onRemoteDisconnect();
        assertEquals(0, runtime.definitions().size());
    }

    @Test
    @DisplayName("ADR-150 D4 : sans runtime natif, l'empreinte est inconnue et la compression absente")
    void sansRuntimeNatifLEmpreinteEstInconnue() {
        AxionRuntime runtime = new AxionRuntime((platform, properties) -> null);
        assertEquals(dev.axion.net.DetProfile.UNKNOWN, runtime.detProfile());
        assertNull(runtime.netCompression());
        assertNull(runtime.netSnapshot());
    }

    @Test
    @DisplayName("5.12bis : les connexions d'un serveur se comptent pour le statut, et s'oublient à son arrêt")
    void lesConnexionsSOublientALArretDuServeur() {
        AxionRuntime runtime = new AxionRuntime((platform, properties) -> ready(), new RecordingNative());
        runtime.onConstructed(new FakePlatform(gameDir, true));
        runtime.onSetup(new Properties());
        runtime.onLoadComplete();
        runtime.onServerStarting();

        runtime.onPeerJoined("a", new dev.axion.net.ServerPeer(dev.axion.net.DetProfile.UNKNOWN));
        runtime.onPeerJoined("b", new dev.axion.net.ServerPeer(dev.axion.net.DetProfile.UNKNOWN));
        runtime.onPeerLeft("a");
        assertEquals(1, runtime.peers().size());

        runtime.onServerStopping();
        assertTrue(runtime.peers().isEmpty());
        assertNull(runtime.netSnapshot());
    }

    @Test
    @DisplayName("C-71 : une trace demandée par un simple nom de fichier s'ouvre dans le dossier courant")
    void traceSansDossierParent() throws java.io.IOException {
        AxionRuntime runtime = new AxionRuntime((p, q) -> null);
        // Un nom nu n'a pas de parent : Path.getParent() est nul, et le dossier courant fait foi.
        Path nu = Path.of("axion-trace-test-" + System.nanoTime() + ".csv");
        try {
            runtime.startTrace(nu);
            assertTrue(java.nio.file.Files.exists(nu), "trace non créée");
        } finally {
            runtime.stopTrace();
            java.nio.file.Files.deleteIfExists(nu);
        }
    }
}
