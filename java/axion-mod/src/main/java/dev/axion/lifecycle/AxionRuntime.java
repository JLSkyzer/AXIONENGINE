package dev.axion.lifecycle;

import dev.axion.asset.AssetCache;
import dev.axion.asset.AssetRegistry;
import dev.axion.asset.AssetSource;
import dev.axion.asset.DefinitionCompiler;
import dev.axion.asset.NativeAssetCompiler;
import dev.axion.asset.NativeDefinitionCompiler;
import dev.axion.bootstrap.AxionBootstrap;
import dev.axion.bootstrap.BootstrapOutcome;
import dev.axion.bootstrap.NativeApi;
import dev.axion.config.ConfigSchema;
import dev.axion.config.ConfigSchema.Scope;
import dev.axion.definition.BlockMaterialMappings;
import dev.axion.definition.CollisionGroupRegistry;
import dev.axion.definition.Definition;
import dev.axion.definition.DefinitionCompilation;
import dev.axion.definition.DefinitionRegistry;
import dev.axion.definition.DefinitionRules;
import dev.axion.definition.PhysicsMaterialTable;
import dev.axion.definition.PhysicsMaterials;
import dev.axion.api.physics.DistanceScale;
import dev.axion.api.physics.DistanceScaleSetting;
import dev.axion.definition.DimensionScales;
import dev.axion.definition.TireProfiles;
import dev.axion.definition.VehicleExtensions;
import dev.axion.physics.CollectResult;
import dev.axion.physics.DegradationGauges;
import dev.axion.physics.DistanceScaleTable;
import dev.axion.physics.IdleGate;
import dev.axion.physics.NativeSimulation;
import dev.axion.physics.SimCommandProvider;
import dev.axion.physics.SimCommandStream;
import dev.axion.physics.SimEventSink;
import dev.axion.physics.SimStateSink;
import dev.axion.physics.SimulationJournal;
import dev.axion.physics.SimulationTrace;
import dev.axion.physics.StepBreakdown;
import dev.axion.debug.DevMode;
import dev.axion.diag.AssetCacheMetrics;
import dev.axion.diag.DefinitionMetrics;
import dev.axion.diag.JavaMetrics;
import dev.axion.net.DetProfile;
import dev.axion.net.NativeNetCompression;
import dev.axion.net.NetCompression;
import dev.axion.net.RegistryContent;
import dev.axion.net.RemoteRegistry;
import dev.axion.net.ServerPeer;
import dev.axion.net.ServerRegistry;
import dev.axion.net.ServerSnapshot;
import dev.axion.platform.PlatformAdapter;
import dev.axion.render.RenderCapabilities;
import dev.axion.world.BlockMaterials;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiFunction;
import java.util.function.IntFunction;

/**
 * Cycle de vie d'AXION, indépendant de la plateforme (C-01).
 *
 * <p>Cette classe reçoit les transitions que l'intégration Forge lui transmet et
 * décide quoi faire. Elle ne connaît pas Forge : c'est ce qui la rend testable,
 * et ce qui permet à R-401 de tenir — seul {@code dev.axion.forge} importe
 * {@code net.minecraftforge}.
 *
 * <p>Chaque transition passe par un {@link HookGuard} : une exception levée ici
 * ne doit jamais remonter jusqu'à la distribution d'un événement, sous peine
 * d'interrompre le travail des autres mods (R-400).
 */
public final class AxionRuntime {

    /** Taille maximale d'une source, qui borne aussi les fichiers voisins gardés (ADR-139). */
    private static final String MAX_SOURCE_BYTES = "assets.max_source_bytes";

    private static final String MAX_CUSTOM_BYTES = "persistence.max_custom_bytes";

    private final Map<String, HookGuard> guards = new LinkedHashMap<>();
    private final BiFunction<PlatformAdapter, Properties, BootstrapOutcome> bootstrap;
    private final NativeApi nativeApi;
    private final List<String> transitions = new ArrayList<>();

    private LifecyclePhase phase = LifecyclePhase.UNLOADED;
    private PlatformAdapter platform;
    private BootstrapOutcome outcome;
    private boolean shuttingDown;
    /**
     * Registres remplacés d'un bloc à chaque rechargement, et lus depuis le thread de rendu
     * client (ADR-119 §8) : {@code volatile}, pour que ce thread voie le registre publié et non
     * une référence périmée ou à moitié construite.
     */
    private volatile AssetRegistry assets;
    /**
     * Registre d'assets de ce client (ADR-150 D3) : ses resource packs, puis ses mods, compilés chez
     * lui, en solo comme en multijoueur. {@code null} sur un serveur dédié, ou avant le premier
     * rechargement des ressources du client. Son cache est le sien, {@value #CLIENT_CACHE_DIR} : un
     * cache s'ouvre seul sur son répertoire, et le serveur intégré tient le sien.
     */
    private volatile AssetRegistry clientAssets;
    /** Les definitions acceptées aux étapes 1 à 3 : chargées, ou reçues d'un serveur distant. */
    private volatile DefinitionRegistry loadedDefinitions = DefinitionRegistry.empty();
    /**
     * Celles que lisent l'apparition, le rendu et les commandes : les chargées, moins celles que leur
     * compilation a refusées (étape 4 de C-27, ADR-156 D5).
     */
    private volatile DefinitionRegistry definitions = DefinitionRegistry.empty();
    /** La compilation des definitions par le natif (ADR-156) ; créée avec le premier rechargement. */
    private volatile DefinitionCompilation compilation;
    private volatile PhysicsMaterials physicsMaterials = PhysicsMaterials.empty();
    /** Table des matériaux de la session (ADR-149) : index stables, renvoyée au natif quand elle change. */
    private final PhysicsMaterialTable materialTable = new PhysicsMaterialTable();
    /** Les échelles des distances par dimension, de leurs trois sources (ADR-207 D5, CAP-113), et ce que le natif en a reçu. */
    private final DistanceScaleTable distanceScales = new DistanceScaleTable();
    /** L'environnement de chaque dimension, de ses trois sources (ADR-214 D1, CAP-83), et ce que le natif en a reçu. */
    private final dev.axion.physics.EnvironmentTable environments = new dev.axion.physics.EnvironmentTable();
    /** Les zones d'environnement que les mods déclarent, par dimension (ADR-214 D3), et ce que le natif en a reçu. */
    private final dev.axion.physics.ZoneTable zones = new dev.axion.physics.ZoneTable(() -> hasNativeRuntime()
            ? (int) outcome.config().getInt("physics.environment_max_zones") : 0);
    /** L'environnement que le serveur a annoncé à ce client, pour son monde prédit (ADR-214 D1). */
    private final dev.axion.physics.ClientEnvironment clientEnvironment = new dev.axion.physics.ClientEnvironment();

    /** Le plafond de vitesse de chaque dimension, de ses trois sources (ADR-211 D5). */
    private final dev.axion.physics.SpeedCapTable speedCaps = new dev.axion.physics.SpeedCapTable();

    /** Ce que chaque dimension a de terrain, de ses trois sources (ADR-212 D6). */
    private final dev.axion.world.TerrainTable terrains = new dev.axion.world.TerrainTable();

    /** Le terrain de sa dimension que le serveur a annoncé à ce client, pour son monde prédit (ADR-212 D7). */
    private final dev.axion.world.TerrainTable clientTerrains = new dev.axion.world.TerrainTable();

    /** La vitesse maximale par type ou {@code type/sous-type}, du fichier de l'administrateur (ADR-211 D3). */
    private volatile java.util.Map<String, Double> vehicleSpeeds = java.util.Map.of();
    /** L'échelle des distances que le serveur a annoncée à ce client, pour son monde prédit (ADR-207 D5). */
    private final dev.axion.physics.ClientDistanceScale clientDistanceScale = new dev.axion.physics.ClientDistanceScale();
    /** Les échelles que les mods enregistrent, au dernier rechargement : la source « contenu ». */
    private volatile DimensionScales dimensionScales = DimensionScales.empty();
    /** Les densités des fluides de leurs trois sources, au serveur (ADR-213 D3). */
    private final dev.axion.physics.FluidDensityTable fluidDensities = new dev.axion.physics.FluidDensityTable();
    /** Les densités des fluides que le serveur a annoncées à ce client (ADR-213 D3). */
    private final dev.axion.physics.FluidDensityTable clientFluidDensities = new dev.axion.physics.FluidDensityTable();
    private volatile dev.axion.definition.FluidDensities fluidDensityContent = dev.axion.definition.FluidDensities.empty();
    private volatile BlockMaterials blockMaterials = BlockMaterials.empty();
    private volatile CollisionGroupRegistry collisionGroups = CollisionGroupRegistry.empty();
    /** Un registre des groupes a déjà été chargé : le suivant qui diffère se journalise. */
    private boolean collisionGroupsLoaded;

    /** Textes des matériaux physiques du dernier rechargement, pour le registre réseau (ADR-150 D5). */
    private SortedMap<String, byte[]> materialTexts = new TreeMap<>();
    /** Textes des groupes de collision du dernier rechargement, pour le registre réseau (ADR-150 D5). */
    private SortedMap<String, byte[]> groupTexts = new TreeMap<>();

    /** Les pneus du dernier rechargement (ADR-159 Q1), et leurs textes pour le registre réseau. */
    private volatile TireProfiles tires = TireProfiles.empty();
    private SortedMap<String, byte[]> tireTexts = new TreeMap<>();
    /** Les textes des correspondances bloc → matériau lues : le registre les envoie aux clients (ADR-168 D6). */
    private SortedMap<String, byte[]> blockMaterialTexts = new TreeMap<>();
    /** Les sources de dégâts lues (ADR-236 D10), et leurs textes, que le registre réseau porte (D11). */
    private volatile dev.axion.definition.DamageSources damageSources = dev.axion.definition.DamageSources.empty();
    private SortedMap<String, byte[]> damageSourceTexts = new TreeMap<>();
    /**
     * Ce que le serveur envoie à chaque connexion (ADR-150 D4, D5), rebâti après chaque rechargement
     * des definitions ; {@code null} sans runtime natif ou hors d'un serveur. {@code volatile} : Forge
     * le lit sur un thread de Netty, à l'arrivée d'un client.
     */
    private volatile ServerSnapshot netSnapshot;
    /**
     * {@code axion-server.toml} du serveur qui tourne, lu à son premier besoin et oublié à son arrêt : un serveur
     * intégré démarre chez un client, dont l'amorçage ne lit que la portée du client. Ses défauts sans fichier.
     */
    private volatile dev.axion.config.AxionConfig serverConfig;
    /** Les definitions tenues viennent d'un serveur distant (ADR-150 D5) : la déconnexion les oublie. */
    private volatile boolean remoteDefinitions;
    /** Les connexions en cours, vues du serveur, par joueur : leur mode de réplication (5.12bis). */
    private final Map<String, ServerPeer> peers = new ConcurrentHashMap<>();

    /**
     * Capacités du backend de rendu du client (R-1493), posées par la passe de rendu à chaque
     * choix de backend ; {@code null} sur un serveur dédié, ou tant qu'aucun monde client n'a
     * été chargé. {@code volatile} : posées sur le thread de rendu, lues par
     * {@code /axion status} sur le thread du serveur intégré.
     */
    private volatile RenderCapabilities renderCapabilities;

    /**
     * Ce qui détient des handles natifs hors du runtime (cache de maillages client, R-321) et
     * doit les rendre avant la fermeture du contexte (R-322). Appelés dans {@link #shutdown()},
     * sur le thread qui arrête — d'où une liste sûre entre threads.
     */
    private final List<Runnable> nativeReleasers = new CopyOnWriteArrayList<>();

    /** Pilote du cycle de simulation (IF-03), créé au premier tick opérationnel. */
    private NativeSimulation simulation;
    /**
     * Budget de la simulation ({@code budgets.sim_ns_per_tick}), en ns : lu avec le pilote, comme
     * le natif le lit à l'ouverture du contexte, dont il ne change plus.
     */
    private long simBudgetNs;

    /** La simulation est en pause (ADR-243 D10) : le serveur continue, le natif n'avance plus. */
    private volatile boolean simPaused;

    /** Les pas que la pause laisse encore passer, un par tick. */
    private volatile int simSteps;

    /** Le budget que l'administrateur a posé par {@code /axion sim budget}, en ns ; -1 : celui de la configuration. */
    private volatile long simBudgetOverrideNs = -1L;

    /** {@code budgets.idle_hook_ns} : ce que coûte le hook de tick quand rien n'est simulé. */
    private long idleHookBudgetNs;

    /** Le dernier tick n'a simulé ni corps ni événement. */
    private boolean lastTickIdle;

    /** Ce qui fait d'un tick à vide un tick sans simulation, et dit son coût (ADR-192 D9) ; né avec le pilote. */
    private IdleGate idleGate;

    /** INV-19 : le hook de tick à vide, mesuré côté Java (ADR-133 D1). */
    private static final JavaMetrics.Budget IDLE_HOOK =
            JavaMetrics.GLOBAL.budget("budgets.idle_hook_ns", "ns");
    /** R-500 : l'activité du cache d'assets (C-25), à travers les rechargements. */
    private static final AssetCacheMetrics ASSET_CACHE_METRICS = new AssetCacheMetrics(JavaMetrics.GLOBAL);
    /** Répertoire du cache d'assets du serveur, sous {@code <gameDir>/axion/}. */
    static final String SERVER_CACHE_DIR = "cache";
    /** Répertoire du cache d'assets du client, sous {@code <gameDir>/axion/} (ADR-150 D3). */
    static final String CLIENT_CACHE_DIR = "client-cache";
    /** R-500 : les rechargements des definitions (C-27). */
    private static final DefinitionMetrics DEFINITION_METRICS = new DefinitionMetrics(JavaMetrics.GLOBAL);
    /** Trace de la simulation en cours d'écriture ({@code /axion debug trace}), ou {@code null}. */
    private SimulationTrace trace;
    /** Fichier de la trace en cours, ou {@code null}. */
    private Path tracePath;
    /**
     * Sources des commandes de tick (tuiles du monde C-38, assemblies C-40), posées par la
     * couche Forge quand un serveur démarre. Vide → cycle à vide (aucune commande). Les flux
     * sont fusionnés dans l'ordre d'ajout.
     */
    private final List<SimCommandProvider> commandProviders = new ArrayList<>();
    /**
     * Puits des états collectés (boucle C-40 ↔ C-50), posé par la couche Forge. Absent → les
     * états ne sont pas réappliqués (aucune entité à piloter).
     */
    private SimStateSink stateSink;
    /**
     * Puits des événements collectés (R-1010), posé par la couche Forge : effets sur les entités
     * vanilla (R-614, ADR-123 §7). Absent → les événements ne touchent aucune entité.
     */
    private SimEventSink eventSink;
    /** Ce qui lit le résultat entier d'un tick, après les états et les événements : les attaches (ADR-171 D6). */
    private final List<java.util.function.Consumer<CollectResult>> collectListeners =
            new java.util.concurrent.CopyOnWriteArrayList<>();
    /**
     * Faits de simulation du tick (FM-20, R-180, FM-21, FM-22, R-1880, R-281), que la couche
     * Forge journalise après chaque tick ({@link #drainSimulationJournal()}). Il survit aux
     * serveurs successifs d'un client, comme le contexte natif dont il suit le palier, et
     * repart à neuf avec un nouveau contexte.
     */
    private SimulationJournal simulationJournal = new SimulationJournal();
    /** L'export des métriques s'est-il montré illisible pendant un relevé de palier ? Dit une fois. */
    private boolean gaugesUnreadableNoted;

    /**
     * Le cycle de simulation était-il sain au tick précédent ? Sert à ne
     * journaliser qu'aux transitions (sain ↔ refusé), jamais à chaque tick.
     */
    private boolean simulationHealthy = true;

    /** La panne du contexte natif, {@code null} tant qu'il répond (25.7). */
    private volatile String nativeFault;

    /** Crée un runtime qui démarre AXION par la séquence normale. */
    public AxionRuntime() {
        this(AxionRuntime::defaultBootstrap, NativeApi.real());
    }

    /**
     * Crée un runtime dont la séquence de démarrage est fournie.
     *
     * <p>La surface native l'est aussi : l'arrêt doit pouvoir fermer le
     * contexte, et un test qui ne charge aucune bibliothèque ne peut pas passer
     * par la vraie.
     *
     * @param bootstrap séquence à exécuter au passage en {@code SETUP}
     */
    public AxionRuntime(BiFunction<PlatformAdapter, Properties, BootstrapOutcome> bootstrap) {
        this(bootstrap, NativeApi.real());
    }

    /**
     * Crée un runtime dont la séquence de démarrage et la surface native sont
     * fournies.
     *
     * @param bootstrap séquence à exécuter au passage en {@code SETUP}
     * @param nativeApi surface native, employée pour fermer le contexte
     */
    public AxionRuntime(
            BiFunction<PlatformAdapter, Properties, BootstrapOutcome> bootstrap,
            NativeApi nativeApi) {
        this.bootstrap = bootstrap;
        this.nativeApi = nativeApi;
    }

    private static BootstrapOutcome defaultBootstrap(
            PlatformAdapter platform, Properties properties) {
        return AxionBootstrap.start(
                platform.isClient() ? Scope.CLIENT : Scope.SERVER,
                platform.gameDir(),
                platform.configDir(),
                properties,
                dev.axion.bootstrap.NativeLoader::load,
                NativeApi.real());
    }

    /**
     * Signale que le mod vient d'être construit.
     *
     * @param platform vue sur la plateforme hôte
     */
    public void onConstructed(PlatformAdapter platform) {
        guard("construct").run(() -> {
            if (!transitionTo(LifecyclePhase.CONSTRUCTED)) {
                return;
            }
            this.platform = platform;
            transitions.add("plateforme : " + platform.platformName()
                    + " / Minecraft " + platform.minecraftVersion());
        });
    }

    /**
     * Signale la phase de préparation commune : c'est là qu'AXION démarre.
     *
     * @param systemProperties propriétés système, source des surcharges
     *     {@code -Daxion.*}
     */
    public void onSetup(Properties systemProperties) {
        guard("setup").run(() -> {
            if (!transitionTo(LifecyclePhase.SETUP)) {
                return;
            }
            outcome = bootstrap.apply(platform, systemProperties);
            // R-1762, R-673 : les impacts que décrivent les mods tiers se bornent au
            // plafond de cette configuration, pas à celui du registre.
            dev.axion.damage.BoundedImpactSpecs.bind(outcome.config());
            transitions.add(outcome.summary());
        });
    }

    /** Signale que tous les mods sont chargés. */
    public void onLoadComplete() {
        guard("loadComplete").run(() -> transitionTo(LifecyclePhase.LOAD_COMPLETE));
    }

    /** Signale qu'un serveur démarre. */
    public void onServerStarting() {
        guard("serverStarting").run(() -> transitionTo(LifecyclePhase.RUNNING_SERVER));
    }

    /**
     * Signale un tick du client.
     *
     * <p>C'est le premier tick qui fait entrer en {@code RUNNING_CLIENT} : un
     * client tourne dès que sa boucle de jeu tourne, et aucun événement de
     * Forge ne dit cela plus tôt sans mentir — {@code FMLClientSetupEvent}
     * précède {@code LOAD_COMPLETE} et décrirait un client qui charge encore.
     *
     * <p>Les ticks suivants ne changent pas de phase et ne consignent rien : une transition
     * refusée par tick remplirait le journal des transitions sans fin. Ils font avancer la
     * compilation des modèles du client (ADR-150 D3), sous le budget
     * {@code budgets.asset_ns_per_tick}, comme le tick serveur celle du serveur (R-521).
     */
    public void onClientTick() {
        guard("clientTick").run(() -> {
            if (phase == LifecyclePhase.LOAD_COMPLETE) {
                transitionTo(LifecyclePhase.RUNNING_CLIENT);
            }
            AssetRegistry registry = clientAssets;
            if (registry != null && hasNativeRuntime()) {
                long budget = outcome.config().getInt("budgets.asset_ns_per_tick");
                long start = System.nanoTime();
                if (!registry.isSettled()) {
                    registry.pump(budget);
                }
                if (remoteDefinitions) {
                    pumpDefinitions(registry, DefinitionCompilation.remaining(budget, System.nanoTime() - start));
                }
            }
        });
    }

    /**
     * Signale un rechargement de ressources (C-20 étape 1).
     *
     * <p>Le registre et le cache sont <strong>recréés</strong> sur la nouvelle
     * source. R-520 — seuls les assets dont la clé a changé sont recompilés —
     * tient par le cache sur disque : à l'ouverture, il s'accorde aux fichiers
     * rangés par les rechargements précédents (R-561), et chaque asset inchangé
     * y est repris sans passer par le compilateur.
     *
     * @param source sources énumérées par le gestionnaire de ressources
     * @return le nombre d'assets à recompiler
     */
    public int onAssetReload(AssetSource source) {
        // Le runtime natif suffit ; la phase, non. Forge émet le rechargement
        // des ressources **avant** le démarrage du serveur, donc avant
        // `RUNNING_SERVER` : exiger une phase en cours ferait passer la
        // découverte à côté à chaque démarrage, sans qu'aucune erreur ne le
        // dise. C'est le premier lancement réel qui l'a montré.
        if (!hasNativeRuntime()) {
            return 0;
        }
        int changed = 0;
        HookGuard guard = guard("assetReload");
        guard.run(() -> {
            AssetRegistry registry = newAssetRegistry(source, SERVER_CACHE_DIR, ASSET_CACHE_METRICS);
            ASSET_CACHE_METRICS.enabled(registry.cache() != null);

            // Publié une fois découvert : un lecteur d'un autre thread ne voit jamais un registre
            // vide entre deux rechargements.
            int aCompiler = registry.discover();
            assets = registry;
            requestScaledAssets(loadedDefinitions);
            transitions.add(aCompiler + " asset(s) à compiler, " + reused(registry) + " repris du cache");
            // ADR-156 D3 : une definition se compile contre l'asset du registre en vigueur.
            if (!remoteDefinitions) {
                recompileDefinitions(loadedDefinitions);
            }
        });
        if (assets != null) {
            changed = (int) assets.entries().stream()
                    .filter(entry -> entry.state().isPending())
                    .count();
        }
        return changed;
    }

    /**
     * Signale un rechargement des ressources du client (ADR-150 D3).
     *
     * <p>Les assets ne passent jamais par le réseau (R-1640) : le client compile ses modèles chez
     * lui, depuis ses resource packs puis depuis ses mods, en solo comme en multijoueur. Le registre
     * est recréé sur la nouvelle source, comme celui du serveur ; sa compilation avance aux ticks du
     * client ({@link #onClientTick()}).
     *
     * @param source modèles énumérés côté client
     * @return le nombre d'assets à compiler
     */
    public int onClientAssetReload(AssetSource source) {
        if (!hasNativeRuntime()) {
            return 0;
        }
        int[] pending = {0};
        guard("clientAssetReload").run(() -> {
            AssetRegistry registry =
                    newAssetRegistry(source, CLIENT_CACHE_DIR, AssetCache.Observer.NONE);
            // Publié une fois découvert : le rendu, qui lit depuis son thread, ne voit jamais un
            // registre vide entre deux rechargements — ce qui ferait clignoter tous les maillages
            // vers leur boîte de repli.
            pending[0] = registry.discover();
            clientAssets = registry;
            requestScaledAssets(loadedDefinitions);
            // ADR-156 D5 : un client distant compile contre ses propres assets.
            if (remoteDefinitions) {
                recompileDefinitions(loadedDefinitions);
            }
            transitions.add("client : " + pending[0] + " asset(s) à compiler, " + reused(registry)
                    + " repris du cache");
        });
        return pending[0];
    }

    /**
     * Crée un registre d'assets sur une source, adossé à un cache sous {@code <gameDir>/axion/}.
     *
     * @param source sources énumérées
     * @param cacheDir répertoire du cache, sous {@code <gameDir>/axion/}
     * @param observer destinataire de l'activité du cache
     */
    private AssetRegistry newAssetRegistry(AssetSource source, String cacheDir, AssetCache.Observer observer) {
        // R-563, INV-10 : le cache vit sous `<gameDir>/axion/`, jamais dans une sauvegarde. Un cache
        // rangé dans un monde le ferait grossir de données reconstructibles et le rendrait non
        // transportable.
        // §31.3 : en mode développeur seulement, le cache peut être désactivé — chaque asset se
        // recompile alors, ce qui vérifie le compilateur sans soupçonner le cache.
        boolean cacheDisabled = DevMode.assetCacheDisabled();
        AssetCache cache = cacheDisabled
                ? null
                : new AssetCache(
                        platform.gameDir().resolve("axion").resolve(cacheDir),
                        outcome.config().getInt("assets.cache_max_bytes"),
                        observer,
                        System::nanoTime);
        if (cacheDisabled) {
            transitions.add("cache d'assets désactivé (mode développeur, "
                    + DevMode.ASSET_CACHE_PROPERTY + "=false)");
        }
        return new AssetRegistry(
                source,
                new NativeAssetCompiler(outcome.context()),
                dev.axion.asset.CompilerVersion.CURRENT,
                dev.axion.bridge.NativeBridge.EXPECTED_ABI_VERSION,
                System::nanoTime,
                cache);
    }

    /** {@return le nombre d'assets d'un registre repris de son cache} */
    private static long reused(AssetRegistry registry) {
        return registry.entries().stream()
                .filter(entry -> entry.state() == dev.axion.asset.AssetState.CACHED)
                .count();
    }

    /**
     * Attend la compilation des assets, sans dépasser un délai (R-521).
     *
     * <p>La barrière du démarrage d'un serveur dédié. Au-delà du délai, les
     * assets encore en attente sont désactivés : un serveur qui ne démarre
     * jamais est pire qu'un serveur auquel il manque une pièce.
     *
     * @param timeoutNanos délai maximal, en nanosecondes
     * @return vrai si tout a abouti dans le délai
     */
    public boolean awaitAssets(long timeoutNanos) {
        if (assets == null) {
            return true;
        }
        boolean[] settled = {true};
        guard("assetBarrier").run(() -> {
            settled[0] = assets.awaitSettled(timeoutNanos);
            // ADR-156 D3 : la barrière peut attendre ; les definitions s'y compilent toutes, et le
            // journal dit combien, et en combien de temps.
            long compileStart = System.nanoTime();
            pumpDefinitions(assets, 0);
            DefinitionCompilation compiling = compilation;
            if (compiling != null) {
                transitions.add(String.format(java.util.Locale.ROOT,
                        "%d definition(s) compilée(s), %d refusée(s) à la compilation, en %.1f ms",
                        compiling.compiledCount(), compiling.refusedCount(),
                        (System.nanoTime() - compileStart) / 1e6));
            }
            long prets = assets.entries().stream()
                    .filter(entry -> entry.state().isUsable())
                    .count();
            // Le dire même quand tout va bien : un silence ne distingue pas un
            // travail réussi d'un travail qui n'a pas eu lieu, et c'est
            // précisément ce qui a caché une découverte muette au premier
            // démarrage réel.
            transitions.add(prets + " asset(s) prêt(s) sur " + assets.entries().size());
            // Les refus et avertissements suivent par le journal des assets (ADR-148), que la
            // couche Forge vide après la barrière comme après chaque tick.
        });
        return settled[0];
    }

    /**
     * Signale un tick du thread autoritatif.
     *
     * <p>Le tick fait avancer les compilations d'assets sous le budget
     * {@code budgets.asset_ns_per_tick} (R-521). Tant qu'aucune assembly
     * n'existe, il ne coûte que ce passage : {@code budgets.idle_hook_ns}
     * plafonne précisément cela.
     */
    public void onTick() {
        guard("tick").run(() -> {
            if (!isOperational()) {
                return;
            }
            long started = System.nanoTime();
            AssetRegistry registry = assets;
            if (registry != null) {
                long budget = outcome.config().getInt("budgets.asset_ns_per_tick");
                if (!registry.isSettled()) {
                    registry.pump(budget);
                }
                // ADR-156 D3 : les definitions dont l'asset est prêt se compilent dans le reste du budget.
                if (!remoteDefinitions) {
                    pumpDefinitions(registry, DefinitionCompilation.remaining(budget, System.nanoTime() - started));
                }
            }
            driveSimulation();
            // INV-19 : un tick sans corps ni événement ne coûte que ce passage, que
            // `budgets.idle_hook_ns` plafonne.
            if (lastTickIdle) {
                long now = System.nanoTime();
                IDLE_HOOK.report(now - started, idleHookBudgetNs);
                if (idleGate != null) {
                    idleGate.idleTick(now - started, now).ifPresent(line -> simulationJournal.note(true, line));
                }
            }
        });
    }

    /** {@return vrai si aucun asset ni aucune definition du serveur n'attend sa compilation} */
    private boolean assetsSettled() {
        AssetRegistry registry = assets;
        DefinitionCompilation compiling = compilation;
        return (registry == null || registry.isSettled())
                && (remoteDefinitions || compiling == null || compiling.isSettled());
    }

    /**
     * Déroule un tick du cycle de simulation (IF-03) sur le thread autoritatif.
     *
     * <p>Tant qu'aucune assembly n'existe ({@code CREATE_ASSEMBLY} attend C-32),
     * le cycle avance à vide : aucune commande soumise, zéro état, zéro événement
     * — mais toute la frontière {@code submit}→{@code collect}→lecture est
     * traversée à chaque tick, et le bilan d'allocations reste équilibré (R-322).
     * L'application des états aux entités et l'envoi de commandes de dimension
     * arrivent avec la création de corps.
     *
     * <p>Un tick dont la dernière récolte était vide et qui n'a rien à porter au natif ni à en suivre — ni commande, ni
     * assembly, ni attache, ni tuile, ni asset en compilation, ni table des matériaux changée, ni trace, ni dégradation
     * en cours — se passe de tout cela ({@link IdleGate}, ADR-192 D9).
     *
     * <p>Un {@code collect} refusé n'est jamais un abandon silencieux (R-281) ; il
     * est journalisé, mais seulement à la transition sain → refusé, pour ne pas
     * inonder les diagnostics à chaque tick.
     *
     * <p>Les événements du tick vont, après les états, au journal des faits de simulation
     * (ADR-123 §8, §11) puis au puits Forge (R-1010). Le drapeau {@code AXION_SIM_DEGRADED} dit
     * seulement « pas {@code NORMAL} » : tant qu'il est levé, et au tick qui le baisse, le palier
     * et sa cause se relèvent dans les jauges natives (R-1880). Aux ticks nominaux, rien de tout
     * cela ne coûte.
     *
     * <p>Le cycle natif est chronométré : au-delà du budget de la simulation, le journal dit le
     * tick lent avec le pas qui l'explique (C-15), lu dans l'export pour les seuls ticks lents.
     */
    private void driveSimulation() {
        // ADR-243 D10 : /axion sim pause arrête le pas natif ; step <n> en laisse passer n, un par tick.
        if (simPaused) {
            if (simSteps <= 0) {
                return;
            }
            simSteps--;
        }
        if (idleGate != null && simulationHealthy && trace == null && simulationJournal.degradationLevel() == 0
                && !materialTable.changed() && !distanceScales.pending()
                && !environments.pending(defaultGravity()) && !zones.pending() && assetsSettled()
                && idleGate.skippable(commandProviders, false)) {
            // ADR-192 D9 : rien à porter au natif ni à en suivre.
            lastTickIdle = true;
            return;
        }
        if (simulation == null) {
            simulation = new NativeSimulation(outcome.context());
            // Une session native neuve n'a pas reçu la table des matériaux (ADR-149).
            materialTable.markChanged();
            distanceScales.markChanged();
            environments.markChanged();
            zones.markChanged();
            simBudgetNs = simBudgetOverrideNs >= 0 ? simBudgetOverrideNs : outcome.config().getInt("budgets.sim_ns_per_tick");
            idleHookBudgetNs = outcome.config().getInt("budgets.idle_hook_ns");
            idleGate = new IdleGate(idleHookBudgetNs);
        }
        long tick = platform.currentTick();
        // Étape 1 (C-40) : les commandes de tick viennent des fournisseurs Forge branchés
        // (tuiles du monde C-38, assemblies C-40), fusionnés dans l'ordre. Sans fournisseur,
        // le cycle avance à vide. Le délai reste nul.
        SimCommandStream commands = new SimCommandStream();
        // ADR-149 D1 : la table des matériaux quand elle a changé — démarrage, rechargement. Le natif
        // résout de nouveau ce qui est posé, et ce que les fournisseurs créent dans le même flux.
        PhysicsMaterialTable.Encoded table = materialTable.takeIfChanged();
        if (table != null) {
            commands.setPhysicsMaterials(table.entries(), table.count());
        }
        // ADR-207 D5 : l'échelle des distances des dimensions dont le réglage a changé, avant que les corps n'avancent.
        distanceScales.encodeChanges(commands);
        // ADR-214 D1 : l'environnement des dimensions dont un réglage a changé, de même.
        environments.encodeChanges(commands, defaultGravity());
        // ADR-214 D2 : l'horloge des rafales, au tick du serveur.
        java.util.Set<String> clocked = environments.encodeClock(commands, tick, defaultGravity());
        // ADR-214 D3 : les zones des mods, après l'environnement qu'elles changent, et l'horloge de leurs rafales.
        zones.encodeChanges(commands);
        zones.encodeClock(commands, tick, clocked);
        for (SimCommandProvider provider : commandProviders) {
            commands.merge(provider.commandsForTick(tick));
        }
        long started = System.nanoTime();
        CollectResult result = simulation.tick(tick, commands, 0L);
        long cycleNs = System.nanoTime() - started;
        lastTickIdle = result.bodies().isEmpty() && result.events().isEmpty();
        idleGate.collected(result);
        // Étape 15 (C-40) : les états collectés sont réappliqués aux entités liées via le
        // puits Forge (boucle C-40 ↔ C-50). Absent → rien à piloter.
        if (stateSink != null) {
            // ADR-204 D3 : les propulseurs avant les états, qui calculent l'état réseau du véhicule.
            if (!result.thrusters().isEmpty()) {
                stateSink.applyThrusters(tick, result.thrusters());
            }
            // ADR-218 D10 : les bogies aussi, avant les états.
            if (!result.bogies().isEmpty()) {
                stateSink.applyBogies(tick, result.bogies());
            }
            // ADR-217 D6 : les chenilles, avant les états, comme les bogies.
            if (!result.tracks().isEmpty()) {
                stateSink.applyTracks(tick, result.tracks());
            }
            // ADR-219 D5 : la pose des pattes, que le réseau envoie après le snapshot.
            if (!result.legs().isEmpty()) {
                stateSink.applyLegs(tick, result.legs());
            }
            // ADR-214 D4 : les surfaces à incidence, avant les états, comme les bogies.
            if (!result.surfaces().isEmpty()) {
                stateSink.applySurfaces(tick, result.surfaces());
            }
            // ADR-214 D7 : les enveloppes, avant les états, comme les surfaces.
            if (!result.envelopes().isEmpty()) {
                stateSink.applyEnvelopes(tick, result.envelopes());
            }
            // ADR-214 D6 : la température du moteur et des propulseurs, avant les états.
            if (!result.thermals().isEmpty()) {
                stateSink.applyThermals(tick, result.thermals());
            }
            // ADR-214 D8 : le sillage subi, avant les états.
            if (!result.wakes().isEmpty()) {
                stateSink.applyWakes(tick, result.wakes());
            }
            // ADR-219 D8 : l'état de marche des marcheurs, que leur sauvegarde garde, avant les états.
            if (!result.walkers().isEmpty()) {
                stateSink.applyWalkers(tick, result.walkers());
            }
            // C-41, ADR-235 : ce que les impacts du tick ont compté.
            dev.axion.diag.ImpactMetrics.GLOBAL.tick(result.impacts());
            // C-35, ADR-236 : ce que le dommage a compté, puis ce que les parts atteintes et les impacts font au jeu.
            dev.axion.diag.DamageMetrics.GLOBAL.tick(result.damage());
            if (!result.damage().reports().isEmpty() || !result.impacts().reports().isEmpty()
                    || stateSink.hasPendingDamage()) {
                stateSink.applyDamage(tick, result.damage(), result.impacts());
            }
            // ADR-240 D3 : les impacts que les champs ont pris, pour les clients distants.
            if (!simulation.deformNet().isEmpty()) {
                stateSink.applyDeformNet(tick, simulation.deformNet());
            }
            // CAP-124, ADR-242 D3 : ce que la tôle emporte, relu avant les états, que les poses composent.
            if (simulation != null) {
                stateSink.applyFollow(tick, simulation::followOf);
            }
            stateSink.applyStates(
                    tick, result.bodies(), result.bounds(), result.joints(), result.wheels(), result.vehicles());
            if (!result.states().isEmpty()) {
                stateSink.applyAssemblyStates(tick, result.states());
            }
            if (!result.couplings().isEmpty()) {
                stateSink.applyCouplings(tick, result.couplings());
            }
        }
        // R-1010 : les événements, sur ce thread, après les états — une entité liée est déjà à sa
        // place quand un effet la touche. Les faits qu'ils portent vont au journal d'abord : un
        // puits qui lèverait ne les ferait pas taire.
        if (!result.events().isEmpty()) {
            simulationJournal.recordEvents(tick, result.events());
            if (eventSink != null) {
                eventSink.applyEvents(tick, result.events());
            }
        }
        for (java.util.function.Consumer<CollectResult> listener : collectListeners) {
            listener.accept(result);
        }
        if (result.ok()) {
            simulationJournal.recordCycle(
                    tick, cycleNs, simBudgetNs, () -> StepBreakdown.parse(nativeMetrics()));
        }
        if (trace != null && result.ok()) {
            try {
                trace.record(tick, result.bodies(), result.events());
            } catch (IOException failure) {
                simulationJournal.note(true, "trace de la simulation interrompue au tick " + tick
                        + " : " + failure.getMessage());
                stopTrace();
            }
        }
        if (result.ok() && (result.degraded() || simulationJournal.degradationLevel() != 0)) {
            readDegradation(tick);
        }
        if (!result.ok() && nativeFault == null
                && (result.code() == dev.axion.bridge.NativeBridge.E_PANIC || simulation.contextRefused(tick))) {
            recordNativeFault(result.code());
        }
        if (result.ok() != simulationHealthy) {
            simulationHealthy = result.ok();
            simulationJournal.note(!result.ok(), result.ok()
                    ? "cycle de simulation rétabli au tick " + tick
                    : "collect refusé au tick " + tick + " (code " + result.code() + ")");
        }
    }

    /**
     * 25.7 : un contexte natif qui ne répond plus — une panic l'a empoisonné — désactive AXION jusqu'au redémarrage. La
     * panne se journalise une fois, avec ce que le natif en dit (R-311 le laisse lire).
     *
     * @param code le code du cycle refusé
     */
    private void recordNativeFault(int code) {
        String said;
        try {
            said = nativeApi.lastErrorMessage(outcome.context());
        } catch (RuntimeException | UnsatisfiedLinkError failure) {
            said = failure.toString();
        }
        nativeFault = "E-2000 : le contexte natif ne répond plus (code " + code + ")"
                + (said == null || said.isBlank() ? "" : " — " + said)
                + " ; AXION est désactivé jusqu'au redémarrage";
        simulationJournal.note(true, nativeFault);
    }

    /** {@return la panne du contexte natif, vide tant qu'il répond} */
    public Optional<String> nativeFault() {
        return Optional.ofNullable(nativeFault);
    }

    /**
     * Relève le palier de dégradation et le p95 dans les jauges natives (SM-02, R-1880) ; le
     * journal dit chaque changement de palier avec sa cause.
     *
     * @param tick numéro du tick
     */
    private void readDegradation(long tick) {
        DegradationGauges gauges = DegradationGauges.parse(nativeMetrics());
        if (gauges == null) {
            if (!gaugesUnreadableNoted) {
                gaugesUnreadableNoted = true;
                simulationJournal.note(true, "palier de dégradation illisible dans l'export des"
                        + " métriques au tick " + tick + " : ses transitions ne peuvent être"
                        + " journalisées tant qu'il le reste (R-1880)");
            }
            return;
        }
        simulationJournal.recordDegradation(tick, gauges.level(), gauges.p95Ns(), simBudgetNs);
    }

    /** {@return l'export des métriques natives, ou {@code null} s'il n'a pu être lu} */
    private String nativeMetrics() {
        try {
            return nativeApi.metricsJson(outcome.context());
        } catch (RuntimeException | UnsatisfiedLinkError failure) {
            return null;
        }
    }

    /**
     * Ajoute une source de commandes de tick, branchée par la couche Forge au démarrage d'un
     * serveur (tuiles du monde C-38, assemblies C-40). Les flux sont fusionnés dans l'ordre
     * d'ajout.
     *
     * @param provider fournisseur de commandes par tick
     */
    public void addCommandProvider(SimCommandProvider provider) {
        this.commandProviders.add(provider);
    }

    /**
     * Ajoute un libérateur de handles natifs, appelé à l'arrêt avant la fermeture du contexte
     * (R-321, R-322).
     *
     * <p>Le contexte natif d'un client vit jusqu'à la fin du processus, et l'arrêt peut avoir
     * lieu sur le thread du serveur intégré : celui qui détient des handles ne peut donc pas
     * compter sur ses propres événements pour les rendre à temps.
     *
     * @param releaser rend tous les handles détenus ; appelé à l'arrêt, depuis le thread qui
     *     arrête
     */
    public void addNativeReleaser(Runnable releaser) {
        nativeReleasers.add(releaser);
    }

    /** Retire toutes les sources de commandes (arrêt du serveur). */
    public void clearCommandProviders() {
        this.commandProviders.clear();
    }

    /**
     * Pose (ou retire, avec {@code null}) le puits des états collectés (boucle C-40 ↔ C-50).
     *
     * @param sink puits d'états, ou {@code null} pour le retirer
     */
    public void setStateSink(SimStateSink sink) {
        this.stateSink = sink;
    }

    /**
     * Ajoute un lecteur du résultat entier de chaque tick, appelé après les états et les événements, sur le thread
     * autoritatif : les attaches y lisent leurs rapports et leurs événements (ADR-171 D6).
     *
     * @param listener le lecteur
     */
    public void addCollectListener(java.util.function.Consumer<CollectResult> listener) {
        collectListeners.add(java.util.Objects.requireNonNull(listener, "listener"));
    }

    /**
     * Retire un lecteur ajouté par {@link #addCollectListener}.
     *
     * @param listener le lecteur
     */
    public void removeCollectListener(java.util.function.Consumer<CollectResult> listener) {
        collectListeners.remove(listener);
    }

    /**
     * Pose (ou retire, avec {@code null}) le puits des événements collectés (R-1010).
     *
     * @param sink puits d'événements, ou {@code null} pour le retirer
     */
    public void setEventSink(SimEventSink sink) {
        this.eventSink = sink;
    }

    /**
     * Pose (ou retire, avec {@code null}) ce qui nomme une assembly dans le journal des faits de
     * simulation : un groupe nominal, « l'assembly … », que la couche Forge tire de l'entité
     * (definition, position). Sans lui, l'index du handle seul.
     *
     * @param describer index de handle → description, ou {@code null}
     */
    public void setAssemblyDescriber(IntFunction<String> describer) {
        simulationJournal.setDescriber(describer);
    }

    /**
     * {@return les faits de simulation consignés depuis l'appel précédent, puis les oublie}
     *
     * <p>Appelé par la couche Forge après chaque tick, qui les journalise : le runtime ne
     * journalise pas lui-même. Liste vide, sans allocation, quand rien n'est arrivé.
     */
    public List<SimulationJournal.Entry> drainSimulationJournal() {
        return simulationJournal.drain();
    }

    /**
     * {@return les diagnostics d'assets consignés depuis l'appel précédent, puis les oublie}
     *
     * <p>ADR-148 : refus, avertissements de compilation et soucis du cache, chacun une fois. La
     * couche Forge les journalise après la barrière de démarrage et après chaque tick serveur —
     * ceux d'un rechargement compris. Liste vide sans registre d'assets.
     */
    public List<String> drainAssetJournal() {
        AssetRegistry registry = assets;
        List<String> lines = new ArrayList<>(registry == null ? List.of() : registry.drainJournal());
        lines.addAll(drainDefinitionJournal());
        return lines;
    }

    /**
     * {@return les diagnostics des assets du client consignés depuis l'appel précédent, puis les
     * oublie}
     *
     * <p>Même journal qu'{@link #drainAssetJournal()} (ADR-148), pour le registre du client (ADR-150
     * D3) ; la couche Forge le vide à chaque tick du client. Liste vide sans registre client.
     */
    public List<String> drainClientAssetJournal() {
        AssetRegistry registry = clientAssets;
        List<String> lines = new ArrayList<>(registry == null ? List.of() : registry.drainJournal());
        lines.addAll(drainDefinitionJournal());
        return lines;
    }

    /** {@return les refus et avertissements de la compilation des definitions (ADR-156), une fois chacun} */
    private List<String> drainDefinitionJournal() {
        DefinitionCompilation compiling = compilation;
        return compiling == null ? List.of() : compiling.drainJournal();
    }

    /**
     * Fait dire au journal de simulation les ticks lents qu'il compte encore (C-15). Appelé par
     * la couche Forge à l'arrêt d'un serveur, avant de vider le journal : la ligne qui les
     * rapporte attendait la minute suivante, et l'arrêt les aurait tus.
     */
    public void flushSimulationJournal() {
        simulationJournal.flushPendingSlowTicks();
    }

    /**
     * Commence à tracer la simulation dans {@code file} (C-71, {@code /axion debug trace on}) :
     * une ligne par corps et par tick, une par événement ({@link SimulationTrace}). Remplace une
     * trace en cours, qui est fermée d'abord.
     *
     * @param file fichier CSV à créer ; ses répertoires le sont au besoin
     * @throws IOException si le fichier ne peut être créé
     */
    public void startTrace(Path file) throws IOException {
        stopTrace();
        // Absolu d'abord : un nom de fichier nu n'a pas de parent, et c'est le dossier courant.
        Files.createDirectories(file.toAbsolutePath().getParent());
        trace = new SimulationTrace(Files.newBufferedWriter(file, StandardCharsets.UTF_8));
        tracePath = file;
        simulationJournal.note(false, "trace de la simulation ouverte : " + file);
    }

    /**
     * Arrête la trace en cours et ferme son fichier ; le journal dit où elle est.
     *
     * @return le nombre de lignes écrites, ou -1 s'il n'y avait pas de trace
     */
    public long stopTrace() {
        if (trace == null) {
            return -1L;
        }
        long lines = trace.lines();
        try {
            trace.close();
        } catch (IOException failure) {
            simulationJournal.note(true, "trace de la simulation mal fermée : " + failure.getMessage());
        }
        simulationJournal.note(false, "trace de la simulation fermée : " + lines + " ligne(s) dans "
                + tracePath);
        trace = null;
        tracePath = null;
        return lines;
    }

    /**
     * Écrit dans la trace en cours, s'il y en a une, les sections de collision du monde posées et
     * retirées à ce tick (C-38) : elles précèdent les états du tick qu'elles servent.
     *
     * @param tick numéro du tick
     * @param tiles sections posées et retirées, dans l'ordre de leurs commandes
     * @param pending sections encore en file après ce tick
     */
    public void traceTiles(long tick, List<SimulationTrace.Tile> tiles, int pending) {
        if (trace == null) {
            return;
        }
        try {
            trace.recordTiles(tick, tiles, pending);
        } catch (IOException failure) {
            simulationJournal.note(true, "trace de la simulation interrompue au tick " + tick
                    + " : " + failure.getMessage());
            stopTrace();
        }
    }

    /** {@return le rang du palier de dégradation de la simulation, 0 pour {@code NORMAL}} */
    public int degradationLevel() {
        return simulationJournal.degradationLevel();
    }

    /** {@return le p95 du tick de simulation au dernier relevé, en ns, ou -1 sans relevé} */
    public long degradationP95Ns() {
        return simulationJournal.lastP95Ns();
    }

    /** Met la simulation en pause : le natif n'avance plus, le serveur et les entités continuent (ADR-243 D10). */
    public void pauseSimulation() {
        simPaused = true;
    }

    /** Reprend la simulation : les pas en attente sont oubliés. */
    public void resumeSimulation() {
        simPaused = false;
        simSteps = 0;
    }

    /**
     * Laisse passer {@code count} pas natifs, un par tick, puis revient à la pause ; met la simulation en pause d'abord si elle
     * ne l'était pas.
     *
     * @param count le nombre de pas, au moins 1
     */
    public void stepSimulation(int count) {
        if (count < 1) {
            throw new IllegalArgumentException("un nombre de pas d'au moins 1 attendu, pas " + count);
        }
        simPaused = true;
        simSteps = count;
    }

    /** {@return vrai si la simulation est en pause} */
    public boolean simulationPaused() {
        return simPaused;
    }

    /** {@return le nombre de pas que la pause laisse encore passer} */
    public int simulationStepsPending() {
        return simSteps;
    }

    /**
     * Pose le budget du tick de simulation que le journal et les paliers jugent, à la place de {@code
     * budgets.sim_ns_per_tick}, jusqu'au prochain redémarrage ou à {@link #clearSimulationBudget()}. Le natif garde celui de
     * sa configuration (ADR-243 D10).
     *
     * @param nanoseconds le budget, en ns ; 0 : sans limite
     */
    public void overrideSimulationBudget(long nanoseconds) {
        if (nanoseconds < 0) {
            throw new IllegalArgumentException("un budget de 0 ns ou plus attendu, pas " + nanoseconds);
        }
        simBudgetOverrideNs = nanoseconds;
        simBudgetNs = nanoseconds;
    }

    /** Rend au budget de la simulation la valeur de la configuration. */
    public void clearSimulationBudget() {
        simBudgetOverrideNs = -1L;
        simBudgetNs = outcome.config().getInt("budgets.sim_ns_per_tick");
    }

    /** {@return le budget du tick de simulation que les paliers jugent, en ns ; 0 tant que rien n'est simulé} */
    public long degradationBudgetNs() {
        return simBudgetNs;
    }

    /**
     * {@return le délai de la barrière de démarrage, en nanosecondes}
     *
     * <p>Zéro lorsqu'il n'y a rien à attendre : sans runtime natif, aucun asset
     * n'a été découvert, et attendre reviendrait à retarder le démarrage pour
     * rien.
     */
    public long assetStartupTimeoutNanos() {
        if (assets == null || !hasNativeRuntime()) {
            return 0;
        }
        long seconds = outcome.config().getInt("assets.startup_timeout_s");
        return seconds * 1_000_000_000L;
    }

    /**
     * {@return la taille au-delà de laquelle un fichier voisin n'est pas gardé au
     * rechargement, en octets : {@code assets.max_source_bytes} (ADR-139)}
     *
     * <p>Sans runtime natif, rien ne sera compilé ; la valeur par défaut du registre
     * borne quand même ce que le rechargement retient.
     */
    public long maxSiblingBytes() {
        return commonLimit(MAX_SOURCE_BYTES);
    }

    /**
     * {@return le plafond des données personnalisées d'une assembly, en octets :
     * {@code persistence.max_custom_bytes} (ADR-153 D7)} Sans runtime natif, la valeur
     * par défaut du registre.
     */
    public long maxCustomBytes() {
        return commonLimit(MAX_CUSTOM_BYTES);
    }

    /**
     * {@return le plafond de l'état sauvegardé d'une assembly, en octets : {@code persistence.max_bytes_per_assembly}
     * (ADR-241 D3), {@code 0} sans plafond} Sans runtime natif, la valeur par défaut du registre.
     */
    public int maxBytesPerAssembly() {
        return (int) Math.min(Integer.MAX_VALUE, commonLimit("persistence.max_bytes_per_assembly"));
    }

    /**
     * {@return l'accès au champ de déformation et à l'état de dommage que la sauvegarde lit et rend (ADR-241), ou {@code null}
     * sans runtime natif}
     */
    public dev.axion.persist.NativeFieldIo fieldIo() {
        return hasNativeRuntime() ? new dev.axion.persist.NativeFieldIo(outcome.context()) : null;
    }

    /**
     * {@return le plafond d'un espace de noms de données envoyé aux clients, en octets :
     * {@code net.max_synced_custom_bytes} (ADR-190 D3)} Sans runtime natif, la valeur par défaut du registre.
     */
    public long maxSyncedCustomBytes() {
        return commonLimit("net.max_synced_custom_bytes");
    }

    /** {@return une option entière commune : celle de la configuration chargée, sinon son défaut} */
    private long commonLimit(String path) {
        if (hasNativeRuntime()) {
            return outcome.config().getInt(path);
        }
        return ConfigSchema.COMMON_OPTIONS.stream()
                .filter(option -> option.path().equals(path))
                .map(option -> (Long) option.defaultValue())
                .findFirst()
                .orElseThrow();
    }

    /**
     * Charge les matériaux physiques d'un rechargement de données (DM-07, R-171, ADR-145).
     *
     * <p>Avant les mappages bloc → matériau et les definitions, qui les nomment. Les refus sont
     * journalisés un par un (R-580), et ce que la résolution a supposé une fois par matériau
     * (R-1038).
     *
     * @param source ressources sous {@code axion/physics_materials}
     * @return le nombre de matériaux acceptés
     */
    public int onPhysicsMaterialReload(AssetSource source) {
        // Même condition que les definitions : sans runtime natif, rien ne les consomme.
        if (!hasNativeRuntime()) {
            return 0;
        }
        guard("physicsMaterialReload").run(() -> {
            PhysicsMaterials loaded = PhysicsMaterials.load(source);
            physicsMaterials = loaded;
            materialTexts = ServerRegistry.read(source);
            // ADR-149 D1 : la table suit le registre, et le tick suivant la renvoie au natif.
            materialTable.update(loaded);
            transitions.add(loaded.ids().size() + " matériau(x) physique(s) chargé(s), "
                    + loaded.refusals().size() + " refusé(s)");
            loaded.refusals().forEach(transitions::add);
            loaded.notes().forEach(transitions::add);
        });
        return physicsMaterials.ids().size();
    }

    /** {@return le registre des matériaux physiques, vide avant tout rechargement} */
    public PhysicsMaterials physicsMaterials() {
        return physicsMaterials;
    }

    /**
     * {@return l'index d'un matériau physique dans la table de la session (ADR-149)} Un matériau non
     * déclaré vaut l'acier générique (R-1032).
     *
     * @param id identifiant {@code <ns>:<chemin>}
     */
    public int physicsMaterialIndex(String id) {
        return materialTable.indexOf(id);
    }

    /**
     * {@return l'identifiant du matériau d'un index de la table de la session (ADR-181), {@code null} pour l'acier
     * générique et un index hors table}
     *
     * @param index index que le natif rapporte
     */
    public String physicsMaterialId(int index) {
        return materialTable.idAt(index);
    }

    /**
     * {@return le rang, à partir de 1, du matériau d'un index parmi les identifiants du registre ; 0 sans matériau} Un
     * index est propre à sa session ; le rang est le même au serveur et chez un client du même registre (ADR-219 D9).
     *
     * @param index index que le natif rapporte
     */
    public int physicsMaterialRank(int index) {
        return materialTable.rankOf(index);
    }

    /**
     * {@return l'identifiant du matériau de ce rang ({@link #physicsMaterialRank}), {@code null} pour 0 ou hors registre}
     *
     * @param rank le rang, à partir de 1
     */
    public String physicsMaterialOfRank(int rank) {
        return materialTable.idOfRank(rank);
    }

    /**
     * {@return la table des matériaux physiques, encodée pour le natif, si elle a changé depuis la dernière prise ;
     * {@code null} sinon} Chez un client distant, son monde prédit la prend (ADR-168 D1) ; au serveur, le cycle de
     * simulation.
     */
    public PhysicsMaterialTable.Encoded takePhysicsMaterialsIfChanged() {
        return materialTable.takeIfChanged();
    }

    /** Marque la table des matériaux physiques à renvoyer : une session native neuve ne l'a pas reçue (ADR-149). */
    public void markPhysicsMaterialsChanged() {
        materialTable.markChanged();
    }

    /**
     * Charge les mappages bloc → matériau d'un rechargement de données (§11.4, R-643, ADR-145),
     * contre les matériaux physiques chargés juste avant. Les tuiles construites ensuite en
     * prennent le contact ; une tuile déjà construite garde le sien jusqu'à sa reconstruction.
     *
     * @param source ressources sous {@code axion/block_materials}
     */
    public void onBlockMaterialReload(AssetSource source) {
        if (!hasNativeRuntime()) {
            return;
        }
        guard("blockMaterialReload").run(() -> {
            BlockMaterialMappings.Result loaded = BlockMaterialMappings.load(source, physicsMaterials);
            blockMaterials = loaded.mapping();
            blockMaterialTexts = ServerRegistry.read(source);
            transitions.add("mappage bloc → matériau chargé, " + loaded.refusals().size()
                    + " entrée(s) refusée(s), " + loaded.notes().size() + " remplacée(s)");
            loaded.refusals().forEach(transitions::add);
            loaded.notes().forEach(transitions::add);
        });
    }

    /** {@return le mappage bloc → matériau, celui du solveur avant tout rechargement} */
    public BlockMaterials blockMaterials() {
        return blockMaterials;
    }

    /**
     * Charge les groupes de collision tiers d'un rechargement de données (R-980, ADR-132 A1).
     *
     * <p>Avant les definitions, qui les nomment. Le registre vaut pour les corps créés après lui :
     * un corps vivant garde le filtre posé à sa création, comme il garde la definition qui l'a
     * créé. Un rechargement qui change le registre le dit, pour qu'un écart entre deux corps de
     * même definition se comprenne. Les refus sont journalisés un par un (R-580).
     *
     * @param source ressources sous {@code axion/collision_groups}
     * @return le nombre de groupes tiers acceptés
     */
    public int onCollisionGroupReload(AssetSource source) {
        // Même condition que les definitions : sans runtime natif, aucun corps à filtrer.
        if (!hasNativeRuntime()) {
            return 0;
        }
        guard("collisionGroupReload").run(() -> {
            CollisionGroupRegistry loaded = CollisionGroupRegistry.load(source);
            if (collisionGroupsLoaded && !loaded.fingerprint().equals(collisionGroups.fingerprint())) {
                transitions.add("registre des groupes de collision changé : les corps vivants gardent"
                        + " le filtre de leur création, les corps créés ensuite prennent le nouveau");
            }
            collisionGroups = loaded;
            collisionGroupsLoaded = true;
            groupTexts = ServerRegistry.read(source);
            transitions.add(loaded.ids().size() + " groupe(s) de collision tiers chargé(s), "
                    + loaded.refusals().size() + " refusé(s)");
            loaded.refusals().forEach(transitions::add);
        });
        return collisionGroups.ids().size();
    }

    /**
     * Charge les pneus d'un rechargement de données (ADR-159 Q1), avant les definitions qui les nomment.
     *
     * @param source ressources sous {@code axion/tires}
     */
    public void onTireReload(AssetSource source) {
        if (!hasNativeRuntime()) {
            return;
        }
        guard("tireReload").run(() -> {
            TireProfiles loaded = TireProfiles.load(source);
            tires = loaded;
            tireTexts = ServerRegistry.read(source);
            transitions.add(loaded.ids().size() + " pneu(s) chargé(s), " + loaded.refusals().size() + " refusé(s)");
            loaded.refusals().forEach(transitions::add);
        });
    }

    /**
     * Charge les sources de dégâts d'un rechargement de données (ADR-236 D10, CAP-40), avant les definitions : leurs textes
     * partent aussi au registre réseau, dont l'empreinte est celle du handshake.
     *
     * @param source ressources sous {@code axion/damage_sources}
     */
    public void onDamageSourceReload(AssetSource source) {
        guard("damageSourceReload").run(() -> {
            dev.axion.definition.DamageSources loaded = dev.axion.definition.DamageSources.load(source);
            damageSources = loaded;
            damageSourceTexts = ServerRegistry.read(source);
            transitions.add(loaded.size() + " source(s) de dégâts chargée(s), " + loaded.refusals().size() + " refusée(s)");
            loaded.refusals().forEach(transitions::add);
        });
    }

    /** {@return les sources de dégâts que les mods ont enregistrées, par type de dégâts de Minecraft (R-1120)} */
    public dev.axion.definition.DamageSources damageSources() {
        return damageSources;
    }

    /**
     * Charge les échelles des distances que les mods enregistrent (ADR-207 D5, CAP-113) : la source « contenu », la plus
     * faible des trois.
     *
     * @param source ressources sous {@code axion/dimensions}
     */
    public void onDimensionScaleReload(AssetSource source) {
        if (!hasNativeRuntime()) {
            return;
        }
        guard("dimensionScaleReload").run(() -> {
            DimensionScales loaded = DimensionScales.load(source);
            dimensionScales = loaded;
            distanceScales.replace(DistanceScaleSetting.Source.CONTENT, loaded.scales());
            environments.replace(DistanceScaleSetting.Source.CONTENT, loaded.environments());
            speedCaps.replace(DistanceScaleSetting.Source.CONTENT, loaded.speedCaps());
            terrains.replace(DistanceScaleSetting.Source.CONTENT, loaded.terrains());
            transitions.add(loaded.scales().size() + " échelle(s), " + loaded.environments().size()
                    + " environnement(s), " + loaded.speedCaps().size() + " plafond(s) de vitesse et "
                    + loaded.terrains().size() + " terrain(s) de dimension chargé(s), " + loaded.refusals().size()
                    + " refusé(s)");
            loaded.refusals().forEach(transitions::add);
        });
    }

    /**
     * Pose ce que le fichier de surcharges du serveur dit des échelles des distances : la source « serveur », la plus
     * forte (ADR-207 Q3).
     *
     * @param scales l'échelle de chaque dimension que le fichier règle, {@code <ns>:<chemin>}
     */
    public void onServerDistanceScales(java.util.Map<String, DistanceScale> scales) {
        distanceScales.replace(DistanceScaleSetting.Source.SERVER, scales);
    }

    /**
     * Pose ce que le fichier de surcharges du serveur dit de l'environnement des dimensions : la source « serveur », la
     * plus forte (ADR-214 D1).
     *
     * @param environments l'environnement de chaque dimension que le fichier règle, {@code <ns>:<chemin>}
     */
    public void onServerEnvironments(java.util.Map<String, dev.axion.api.physics.DimensionEnvironment> environments) {
        this.environments.replace(DistanceScaleSetting.Source.SERVER, environments);
    }

    /**
     * {@return {@code physics.gravity}, en m/s² : la gravité d'une dimension que personne ne règle} Sans natif, la valeur
     * par défaut du schéma : rien ne la lit alors pour la physique.
     */
    public double defaultGravity() {
        return hasNativeRuntime() ? outcome.config().getFloat("physics.gravity")
                : dev.axion.config.ConfigSchema.COMMON_OPTIONS.stream()
                        .filter(option -> option.path().equals("physics.gravity"))
                        .mapToDouble(option -> ((Number) option.defaultValue()).doubleValue()).findFirst().orElseThrow();
    }

    /** {@return les zones d'environnement que les mods déclarent, par dimension (ADR-214 D3)} */
    public dev.axion.physics.ZoneTable zones() {
        return zones;
    }

    /**
     * {@return l'environnement résolu d'une dimension au serveur, ses zones comprises (ADR-214 D1 à D3)}
     *
     * @param dimension la dimension, {@code <ns>:<chemin>}
     */
    public dev.axion.physics.EnvironmentTable.Resolved environmentOf(String dimension) {
        return environments.resolved(dimension, defaultGravity()).withZones(zones.zones(dimension));
    }

    /** {@return l'environnement de chaque dimension, de ses trois sources (ADR-214 D1)} */
    public dev.axion.physics.EnvironmentTable environments() {
        return environments;
    }

    /** {@return l'environnement que le serveur a annoncé à ce client (ADR-214 D1)} */
    public dev.axion.physics.ClientEnvironment clientEnvironment() {
        return clientEnvironment;
    }

    /**
     * Charge les densités de fluide que les mods enregistrent (ADR-213 D3) : la source « contenu », la plus faible des
     * trois.
     *
     * @param source ressources sous {@code axion/fluids}
     */
    public void onFluidDensityReload(AssetSource source) {
        guard("fluidDensityReload").run(() -> {
            dev.axion.definition.FluidDensities loaded = dev.axion.definition.FluidDensities.load(source);
            fluidDensityContent = loaded;
            fluidDensities.replace(dev.axion.api.physics.FluidDensitySetting.Source.CONTENT, loaded.densities());
            transitions.add(loaded.densities().size() + " densité(s) de fluide chargée(s), " + loaded.refusals().size()
                    + " refusée(s)");
            loaded.refusals().forEach(transitions::add);
        });
    }

    /**
     * Pose ce que le fichier de surcharges du serveur dit des densités des fluides : la source « serveur », la plus forte
     * (ADR-213 D3).
     *
     * @param densities la densité de chaque type de fluide que le fichier règle, {@code <ns>:<chemin>}
     */
    public void onServerFluidDensities(java.util.Map<String, Float> densities) {
        fluidDensities.replace(dev.axion.api.physics.FluidDensitySetting.Source.SERVER, densities);
    }

    /** {@return les densités des fluides de leurs trois sources, au serveur} */
    public dev.axion.physics.FluidDensityTable fluidDensities() {
        return fluidDensities;
    }

    /** {@return les densités des fluides que le serveur a annoncées à ce client} */
    public dev.axion.physics.FluidDensityTable clientFluidDensities() {
        return clientFluidDensities;
    }

    /** {@return les densités de fluide que les mods ont enregistrées, et ce qui en a été refusé} */
    public dev.axion.definition.FluidDensities fluidDensityContent() {
        return fluidDensityContent;
    }

    /**
     * Pose ce que le fichier de surcharges du serveur dit des vitesses (ADR-211) : le plafond de chaque dimension, la
     * source « serveur » (D5), et la vitesse maximale par type et sous-type (D3).
     *
     * @param caps le plafond de chaque dimension que le fichier règle, {@code <ns>:<chemin>}, en m/s
     * @param byCategory la vitesse maximale par type ou {@code type/sous-type}, en m/s
     */
    public void onServerSpeeds(java.util.Map<String, Double> caps, java.util.Map<String, Double> byCategory) {
        speedCaps.replace(DistanceScaleSetting.Source.SERVER, caps);
        vehicleSpeeds = java.util.Map.copyOf(byCategory);
    }

    /** Les surcharges des multiplicateurs de dégâts de chaque dimension, du fichier de l'administrateur (ADR-243 D4). */
    private volatile java.util.Map<String, dev.axion.damage.DamageScales.Override> damageScaleOverrides =
            java.util.Map.of();

    /**
     * Retient les multiplicateurs de dégâts que le fichier de surcharges règle par dimension ; ils remplacent, clé par clé, ceux
     * de la configuration (ADR-243 D4).
     *
     * @param overrides la surcharge de chaque dimension que le fichier règle, {@code <ns>:<chemin>}
     */
    public void onServerDamageScales(java.util.Map<String, dev.axion.damage.DamageScales.Override> overrides) {
        damageScaleOverrides = java.util.Map.copyOf(overrides);
    }

    /**
     * {@return les multiplicateurs de dégâts en vigueur dans une dimension : la configuration, remplacée par la surcharge du
     * fichier de l'administrateur}
     *
     * @param dimension l'identifiant de la dimension, {@code <ns>:<chemin>}
     */
    public dev.axion.damage.DamageScales damageScales(String dimension) {
        return dev.axion.damage.DamageScales.of(outcome().config()).with(damageScaleOverrides.get(dimension));
    }

    /** {@return le plafond de vitesse de chaque dimension, de ses trois sources (ADR-211 D5)} */
    public dev.axion.physics.SpeedCapTable speedCaps() {
        return speedCaps;
    }

    /** {@return ce que chaque dimension a de terrain, de ses trois sources (ADR-212 D6)} */
    public dev.axion.world.TerrainTable terrains() {
        return terrains;
    }

    /**
     * {@return le terrain que le serveur a annoncé à ce client pour sa dimension (ADR-212 D7)} La source « serveur »
     * porte la seule dimension annoncée.
     */
    public dev.axion.world.TerrainTable clientTerrains() {
        return clientTerrains;
    }

    /** {@return la vitesse maximale par type ou {@code type/sous-type} que le fichier de l'administrateur règle} */
    public java.util.Map<String, Double> vehicleSpeeds() {
        return vehicleSpeeds;
    }

    /**
     * {@return les grappes de simulation d'une dimension, ou aucune si le natif n'est pas en service (ADR-207 D6)}
     *
     * @param dimension la dimension, {@code <ns>:<chemin>}
     */
    public dev.axion.bridge.SimClusters clusters(String dimension) {
        if (!isOperational()) {
            return dev.axion.bridge.SimClusters.NONE;
        }
        try {
            return nativeApi.clusters(outcome.context(), dev.axion.world.DimensionId.of(dimension));
        } catch (RuntimeException | UnsatisfiedLinkError failure) {
            transitions.add("table des grappes impossible : " + failure);
            return dev.axion.bridge.SimClusters.NONE;
        }
    }

    /**
     * {@return la masse, le centre de masse monde et le tenseur d'inertie monde d'une assembly, ses corps dynamiques
     * réunis (ADR-211 D10, CAP-114) ; vide si le natif n'est pas en service ou ne la connaît pas}
     *
     * @param index rang de son handle
     * @param generation génération de son handle
     */
    public java.util.Optional<double[]> assemblyMass(int index, int generation) {
        if (!isOperational()) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.ofNullable(nativeApi.assemblyMass(outcome.context(), index, generation));
    }

    /** {@return l'échelle des distances que le serveur a annoncée à ce client (ADR-207 D5)} */
    public dev.axion.physics.ClientDistanceScale clientDistanceScale() {
        return clientDistanceScale;
    }

    /** {@return les échelles des distances par dimension, de leurs trois sources} */
    public DistanceScaleTable distanceScales() {
        return distanceScales;
    }

    /** {@return les échelles de dimension que les mods ont enregistrées, et ce qui en a été refusé} */
    public DimensionScales dimensionScales() {
        return dimensionScales;
    }

    /** {@return le registre des groupes de collision tiers, les réservés seuls avant tout rechargement} */
    public CollisionGroupRegistry collisionGroups() {
        return collisionGroups;
    }

    /**
     * Charge les definitions d'un rechargement de données (C-27).
     *
     * <p>La registry est reconstruite d'un bloc puis remplacée : une entité en
     * cours d'apparition ne voit jamais un mélange de l'ancienne et de la
     * nouvelle. Les refus sont journalisés un par un (R-580).
     *
     * @param source ressources sous {@code axion/definitions}
     * @return le nombre de definitions acceptées
     */
    public int onDefinitionReload(AssetSource source) {
        // Même condition que les assets, pour la même raison : le rechargement
        // précède le démarrage du serveur, et une definition ne sert à rien
        // sans runtime natif pour l'instancier.
        if (!hasNativeRuntime()) {
            return 0;
        }
        guard("definitionReload").run(() -> {
            AssetRegistry known = assets;
            DefinitionRules rules = new DefinitionRules(
                    outcome.config().getBoolean("modules.vehicles"),
                    path -> known != null && known.entry(path) != null,
                    outcome.config().getBoolean("content.examples"),
                    collisionGroups,
                    physicsMaterials,
                    tires,
                    VehicleExtensions.current());
            long start = System.nanoTime();
            DefinitionRegistry loaded = DefinitionRegistry.load(source, rules);
            long nanos = System.nanoTime() - start;
            // ADR-156 D3 : l'étape 4 attend les assets ; la pompe du tick ou la barrière la fait.
            loadedDefinitions = loaded;
            recompileDefinitions(loaded);
            DEFINITION_METRICS.reloaded(
                    loaded.size(), loaded.refusals().size(), nanos, sourceBytes(source));
            transitions.add(loaded.size() + " definition(s) chargée(s), "
                    + loaded.refusals().size() + " refusée(s)");
            loaded.refusals().forEach(transitions::add);
            loaded.warnings().forEach(transitions::add);
            rebuildNetSnapshot(loaded, ServerRegistry.read(source));
        });
        return definitions.size();
    }

    /**
     * Rebâtit ce que le serveur envoie à chaque connexion (ADR-150 D4, D5) : son handshake, et le
     * registre des données qu'il vient de recharger — dans l'ordre de Minecraft, les definitions
     * viennent après les matériaux et les groupes.
     *
     * <p>Un échec n'interrompt pas le rechargement : les definitions sont chargées, seuls les clients
     * distants s'en trouvent privés, et le journal le dit.
     */
    private void rebuildNetSnapshot(DefinitionRegistry loaded, SortedMap<String, byte[]> definitionTexts) {
        try {
            RegistryContent.Builder registry =
                    ServerRegistry.collect(materialTexts, groupTexts, tireTexts, blockMaterialTexts, damageSourceTexts, loaded,
                            definitionTexts);
            ServerSnapshot snapshot = ServerSnapshot.build(outcome.config(), serverConfig(), registry.build(),
                    registry.excluded(),
                    DetProfile.ofThisBinary(), new NativeNetCompression(outcome.context()),
                    dev.axion.net.RequiredMod.of(
                            dev.axion.content.RegisteredContent.required(loaded.controllerOwners())),
                    List.copyOf(loaded.namedControllers()));
            netSnapshot = snapshot;
            transitions.add(snapshot.describe());
            snapshot.notes().forEach(transitions::add);
        } catch (RuntimeException | LinkageError failure) {
            netSnapshot = null;
            transitions.add("instantané réseau non bâti : " + failure
                    + " ; aucun client ne pourra se connecter avec AXION");
        }
    }

    /**
     * {@return ce que le serveur envoie à chaque connexion (ADR-150 D4, D5)} {@code null} sans runtime
     * natif, avant le premier rechargement des definitions, ou hors d'un serveur.
     */
    public ServerSnapshot netSnapshot() {
        return netSnapshot;
    }

    /**
     * {@return {@code axion-server.toml}, la configuration propre au serveur qui tourne (ADR-168 D8)} Lue à son premier
     * besoin dans le répertoire de configuration du jeu, avec les surcharges {@code -Daxion.*} ; ses problèmes vont au
     * journal des transitions. Le serveur suivant la relit.
     */
    public dev.axion.config.AxionConfig serverConfig() {
        dev.axion.config.AxionConfig loaded = serverConfig;
        if (loaded == null) {
            loaded = dev.axion.config.ConfigLoader.load(Scope.SERVER, platform.configDir(), System.getProperties());
            loaded.issues().forEach(issue -> transitions.add(issue.path() + " — " + issue.message()));
            serverConfig = loaded;
        }
        return loaded;
    }

    /**
     * Applique chez ce client le registre reçu d'un serveur distant (ADR-150 D5) : ses definitions
     * deviennent celles que lit le rendu. Seule une connexion distante en reçoit un ; une connexion
     * locale partage les definitions du serveur intégré (ADR-118).
     *
     * <p>Appelé depuis le thread de Netty de la connexion : rien n'est ajouté aux transitions, et la
     * registry est publiée d'un bloc, par un champ {@code volatile}.
     *
     * @param registry registre reçu, empreintes vérifiées
     * @return les lignes à journaliser
     */
    public List<String> applyRemoteRegistry(RegistryContent registry) {
        RemoteRegistry.Loaded loaded = RemoteRegistry.load(registry);
        remoteDefinitions = true;
        // ADR-168 D1 : les matériaux du serveur, avant les definitions qui les indexent ; le monde prédit en reçoit
        // la table.
        physicsMaterials = loaded.materials();
        materialTable.update(loaded.materials());
        // ADR-168 D6 : les correspondances bloc → matériau du serveur, pour les tuiles du monde prédit.
        blockMaterials = loaded.blockMaterials();
        loadedDefinitions = loaded.definitions();
        recompileDefinitions(loaded.definitions());
        return loaded.journal();
    }

    /**
     * Oublie, à la déconnexion, les definitions reçues d'un serveur distant : celles d'un serveur ne
     * valent pas pour le suivant, qui peut ne rien envoyer. Celles d'un monde solo restent, elles sont
     * au serveur intégré.
     */
    public void onRemoteDisconnect() {
        if (remoteDefinitions) {
            remoteDefinitions = false;
            physicsMaterials = PhysicsMaterials.empty();
            materialTable.update(PhysicsMaterials.empty());
            blockMaterials = BlockMaterials.empty();
            loadedDefinitions = DefinitionRegistry.empty();
            recompileDefinitions(DefinitionRegistry.empty());
        }
    }

    /**
     * {@return la compression réseau du natif, ou {@code null} si le runtime natif est inactif} Le
     * registre reçu ne peut alors pas se lire.
     */
    public NetCompression netCompression() {
        return hasNativeRuntime() ? new NativeNetCompression(outcome.context()) : null;
    }

    /**
     * {@return l'empreinte déterministe de ce binaire (5.12bis), ou {@link DetProfile#UNKNOWN} si le
     * runtime natif est inactif ou la refuse}
     */
    public DetProfile detProfile() {
        if (!hasNativeRuntime()) {
            return DetProfile.UNKNOWN;
        }
        try {
            return DetProfile.ofThisBinary();
        } catch (RuntimeException | LinkageError failure) {
            return DetProfile.UNKNOWN;
        }
    }

    /**
     * Retient une connexion entrée en jeu, pour le statut (5.12bis).
     *
     * @param player identifiant du joueur, jamais affiché (R-442)
     * @param peer ce que le serveur sait de sa connexion
     */
    public void onPeerJoined(String player, ServerPeer peer) {
        peers.put(player, peer);
    }

    /**
     * Oublie une connexion fermée.
     *
     * @param player identifiant du joueur
     */
    public void onPeerLeft(String player) {
        peers.remove(player);
    }

    /** {@return les connexions en cours, vues du serveur} */
    public List<ServerPeer> peers() {
        return List.copyOf(peers.values());
    }

    /**
     * {@return les octets des sources que le rechargement retient en mémoire} Une ressource
     * illisible ne compte pas : elle n'est pas retenue.
     */
    private static long sourceBytes(AssetSource source) {
        long total = 0;
        for (String path : source.list()) {
            try {
                total += source.read(path).length;
            } catch (IOException unreadable) {
                // Déjà signalée par le rechargement ; rien n'est retenu pour elle.
            }
        }
        return total;
    }

    /**
     * Repart d'une registry de definitions : le registre natif oublie ce qu'il tenait, et chacune
     * attend de nouveau sa compilation (ADR-156 D3). Sans runtime natif, rien ne se compile : la
     * registry est lue telle quelle, et aucune assembly ne s'instancie de toute façon.
     */
    private void recompileDefinitions(DefinitionRegistry registry) {
        if (!hasNativeRuntime()) {
            definitions = registry;
            return;
        }
        requestScaledAssets(registry);
        DefinitionCompilation compiling = compilation;
        if (compiling == null) {
            compiling = new DefinitionCompilation(
                    new NativeDefinitionCompiler(outcome.context()),
                    outcome.config().getBoolean("modules.joints"),
                    this::physicsMaterialIndex);
            compiling.maxVariants((int) outcome.config().getInt("content.max_scale_variants"));
            compilation = compiling;
        }
        compiling.reset(registry);
        requestVariantAssets(compiling);
        definitions = compiling.effective();
    }

    /**
     * Prend la variante d'échelle d'une definition pour une instance (ADR-189 D2) et demande aux registres d'assets
     * l'asset à cette échelle.
     *
     * @param baseId identifiant de la definition de base
     * @param factor le facteur d'instance, de 0,1 à 10
     * @return l'identifiant de la definition à lire : la définition elle-même à 1, sinon sa variante
     * @throws DefinitionCompilation.VariantRefusal si la definition est inconnue, le facteur hors bornes, ou le plafond
     *     {@code content.max_scale_variants} atteint
     */
    public String acquireScale(String baseId, double factor) {
        DefinitionCompilation compiling = compilation;
        if (compiling == null) {
            throw new DefinitionCompilation.VariantRefusal("aucune definition n'est compilée");
        }
        String id = compiling.acquire(baseId, factor);
        requestVariantAssets(compiling);
        return id;
    }

    /**
     * {@return les identifiants des variantes d'échelle en vie d'une definition de base, dans l'ordre (ADR-189 D2)}
     *
     * @param baseId la definition de base
     */
    public List<String> scaleVariantsOf(String baseId) {
        DefinitionCompilation compiling = compilation;
        return compiling == null ? List.of() : compiling.variantDefinitions().stream().map(Definition::id)
                .filter(id -> Definition.baseOf(id).equals(baseId)).sorted().toList();
    }

    /** {@return le nombre de variantes d'échelle en vie, que tiennent les instances (ADR-189 D2)} */
    public int scaleVariantCount() {
        DefinitionCompilation compiling = compilation;
        return compiling == null ? 0 : compiling.variantCount();
    }

    /**
     * Rend une variante d'échelle que prenait une instance (ADR-189 D2).
     *
     * @param id ce que {@link #acquireScale} a rendu
     */
    public void releaseScale(String id) {
        DefinitionCompilation compiling = compilation;
        if (compiling != null) {
            compiling.release(id);
        }
    }

    /** Demande aux registres d'assets l'asset de chaque variante d'échelle en vie ; une demande déjà faite ne coûte rien. */
    private void requestVariantAssets(DefinitionCompilation compiling) {
        AssetRegistry server = assets;
        AssetRegistry client = clientAssets;
        for (Definition variant : compiling.variantDefinitions()) {
            if (variant.scale() != 1.0) {
                if (server != null) {
                    server.scaled(variant.asset(), variant.scale());
                }
                if (client != null) {
                    client.scaled(variant.asset(), variant.scale());
                }
            }
        }
    }

    /**
     * Demande aux registres d'assets les variantes que lisent les definitions à l'échelle (ADR-188 D6) : l'asset d'une
     * definition qui échelonne se compile à son échelle, sous son propre chemin. Une demande ne crée pas l'entrée :
     * elle se crée au prochain passage du registre, sur son thread (les definitions d'un serveur arrivent par celui
     * de la connexion). Sans échelle, rien n'est demandé.
     */
    private void requestScaledAssets(DefinitionRegistry registry) {
        AssetRegistry server = assets;
        AssetRegistry client = clientAssets;
        for (String id : registry.ids()) {
            registry.get(id).ifPresent(definition -> {
                if (definition.scale() != 1.0) {
                    if (server != null) {
                        server.scaled(definition.asset(), definition.scale());
                    }
                    if (client != null) {
                        client.scaled(definition.asset(), definition.scale());
                    }
                }
            });
        }
    }

    /**
     * Compile les definitions dont l'asset est prêt (ADR-156 D3), sous un budget ; {@code 0} pour
     * toutes. Une definition refusée quitte la registry effective.
     */
    private void pumpDefinitions(AssetRegistry registry, long budgetNanos) {
        DefinitionCompilation compiling = compilation;
        if (compiling == null || compiling.isSettled()) {
            return;
        }
        if (compiling.pump(path -> registry.isAwaited(path)
                        ? DefinitionCompilation.AssetStatus.waiting()
                        : DefinitionCompilation.AssetStatus.of(registry.entry(path)),
                budgetNanos, System::nanoTime)) {
            definitions = compiling.effective();
        }
    }

    /**
     * {@return le résumé de la compilation d'une definition (ADR-156 D4) : le node racine de chaque
     * corps, ses joints, l'animation serveur} Vide tant qu'elle attend son asset, ou si elle a été
     * refusée.
     *
     * @param id identifiant de la definition
     */
    public Optional<DefinitionCompiler.Summary> compiledDefinition(String id) {
        DefinitionCompilation compiling = compilation;
        return compiling == null ? Optional.empty() : compiling.summary(id);
    }

    /**
     * {@return tout ce qu'une assembly lit d'une definition compilée, d'une même compilation (ADR-175 D4)} Vide tant
     * qu'elle attend son asset, ou si elle a été refusée.
     *
     * @param id identifiant de la definition
     */
    public Optional<dev.axion.definition.HeldDefinition> heldDefinition(String id) {
        DefinitionCompilation compiling = compilation;
        return compiling == null ? Optional.empty() : compiling.held(id);
    }

    /**
     * {@return la pose de repos de chaque corps d'une definition compilée (ADR-175 D2)} Vide tant qu'elle attend son
     * asset, ou si elle a été refusée.
     *
     * @param id identifiant de la definition
     */
    public Optional<dev.axion.definition.BodyRests> bodyRests(String id) {
        DefinitionCompilation compiling = compilation;
        return compiling == null ? Optional.empty() : compiling.bodyRests(id);
    }

    /**
     * {@return l'empreinte du modèle compilé d'une definition (ADR-175 D5)} Vide tant qu'elle attend son asset, ou si
     * elle a été refusée.
     *
     * @param id identifiant de la definition
     */
    public Optional<String> assetStamp(String id) {
        DefinitionCompilation compiling = compilation;
        return compiling == null ? Optional.empty() : compiling.assetStamp(id);
    }

    /**
     * {@return le nom de chaque node de l'asset d'une definition compilée, dans son ordre (ADR-174 D4)} Vide tant
     * qu'elle attend son asset, ou si elle a été refusée.
     *
     * @param id identifiant de la definition
     */
    public Optional<List<String>> assetNodeNames(String id) {
        DefinitionCompilation compiling = compilation;
        return compiling == null ? Optional.empty() : compiling.nodeNames(id);
    }

    /**
     * {@return les sièges et les interactions d'une definition compilée (ADR-158 D1)} Vide tant qu'elle
     * attend son asset, ou si elle a été refusée.
     *
     * @param id identifiant de la definition
     */
    public Optional<dev.axion.definition.Seating> seating(String id) {
        DefinitionCompilation compiling = compilation;
        return compiling == null ? Optional.empty() : compiling.seating(id);
    }

    /**
     * {@return les paramètres réglables d'une definition compilée (ADR-167 D1)} Vide tant qu'elle attend son asset,
     * ou si elle a été refusée.
     *
     * @param id identifiant de la definition
     */
    public Optional<dev.axion.definition.Tuning> tuning(String id) {
        DefinitionCompilation compiling = compilation;
        return compiling == null ? Optional.empty() : compiling.tuning(id);
    }

    /**
     * Lance un rayon contre les seuls colliders d'une assembly (ADR-158 D2), sur le fil du serveur.
     *
     * @param index index du handle de l'assembly
     * @param generation génération du handle
     * @param ray origine monde, direction, portée
     * @param out l'impact : {@code out[0]} vaut {@code -1} si rien n'est touché
     * @return {@code OK}, un code d'erreur sinon — {@code E_INVALID_HANDLE} sans runtime natif
     */
    public int raycastAssembly(int index, int generation, double[] ray, double[] out) {
        if (!hasNativeRuntime()) {
            return dev.axion.bridge.NativeBridge.E_INVALID_HANDLE;
        }
        return dev.axion.bridge.NativeBridge.raycastAssembly(outcome.context(), index, generation, ray, out);
    }

    /**
     * {@return le délai au-delà duquel les dernières entrées d'un siège ne valent plus, en millisecondes
     * ({@code net.extrapolation_max_ms}, ADR-158 D4)} Nul sans runtime natif.
     */
    public long inputTimeoutMillis() {
        return hasNativeRuntime() ? outcome.config().getInt("net.extrapolation_max_ms") : 0L;
    }

    /**
     * Dit si une boîte touche un collider solide d'une assembly (ADR-158 D5), sur le fil du serveur.
     *
     * @param dimension dimension
     * @param box coin minimal, coin maximal, en coordonnées monde absolues
     * @return vrai si elle en touche un ; faux sans runtime natif, où aucune assembly n'existe
     */
    public boolean boxTouchesAssembly(long dimension, double[] box) {
        return hasNativeRuntime() && dev.axion.bridge.NativeBridge.touchesAssembly(outcome.context(), dimension, box) > 0;
    }

    /**
     * Balaie une boîte contre les colliders d'une definition posée (ADR-178 D1) ; sur le fil qui bouge l'entité.
     *
     * @param definition empreinte de la definition
     * @param mode {@link dev.axion.bridge.NativeBridge#COLLIDE_SWEEP} ou {@link dev.axion.bridge.NativeBridge#COLLIDE_PENETRATION}
     * @param poses la pose monde de chaque corps, 7 valeurs chacun
     * @param poseCount le nombre de corps
     * @param input la boîte, puis le déplacement : 9 valeurs
     * @param out la réponse : 8 valeurs
     * @return le code de l'ABI ; {@code -1} sans runtime natif, où aucune assembly n'existe
     */
    public int collideBox(long definition, int mode, double[] poses, int poseCount, double[] input, double[] out) {
        return hasNativeRuntime()
                ? dev.axion.bridge.NativeBridge.collideBox(outcome.context(), definition, mode, poses, poseCount, input, out)
                : -1;
    }

    /**
     * Comme {@link #collideBox}, contre les formes d'une assembly du serveur (ADR-238 D6) : celles que sa déformation a
     * refaites, sinon celles de sa definition.
     *
     * @param index l'index du handle de l'assembly
     * @param generation sa génération
     * @param definition empreinte de sa definition
     * @param mode balayage ou enfoncement
     * @param poses la pose monde de chaque corps, 7 valeurs chacun
     * @param poseCount le nombre de corps
     * @param input la boîte, puis le déplacement : 9 valeurs
     * @param out la réponse : 8 valeurs
     * @return le code de l'ABI ; {@code -1} sans runtime natif
     */
    public int collideAssembly(int index, int generation, long definition, int mode, double[] poses, int poseCount,
            double[] input, double[] out) {
        return hasNativeRuntime()
                ? dev.axion.bridge.NativeBridge.collideBox(outcome.context(), index, generation, definition, mode, poses,
                        poseCount, input, out)
                : -1;
    }

    /** {@return {@code physics.player_proxy_mass}, en kg (ADR-178 D6) ; 0 sans runtime natif} */
    public double playerProxyMass() {
        return hasNativeRuntime() ? outcome.config().getFloat("physics.player_proxy_mass") : 0.0;
    }

    /** {@return {@code physics.entity_density}, en kg/m³ (ADR-210 D2) ; 0 sans runtime natif} */
    public double entityDensity() {
        return hasNativeRuntime() ? outcome.config().getFloat("physics.entity_density") : 0.0;
    }

    /** {@return vrai si les assemblies poussent les entités vanilla : {@code physics.entity_push} (R-614)} */
    public boolean entityPush() {
        return hasNativeRuntime() && outcome.config().getBoolean("physics.entity_push");
    }

    /** {@return {@code physics.push_speed_max}, en m/s (ADR-178 D5) ; 0 sans runtime natif} */
    public double pushSpeedMax() {
        return hasNativeRuntime() ? outcome.config().getFloat("physics.push_speed_max") : 0.0;
    }

    /** {@return {@code net.carry_tolerance}, en blocs (ADR-178 D4) ; 0,25 sans runtime natif} */
    public double carryTolerance() {
        return hasNativeRuntime() ? outcome.config().getFloat("net.carry_tolerance") : 0.25;
    }

    /** {@return {@code physics.carry_max_entities} (ADR-178 D2) ; 0 sans runtime natif} */
    public long carryMaxEntities() {
        return hasNativeRuntime() ? outcome.config().getInt("physics.carry_max_entities") : 0L;
    }

    /** {@return {@code net.interpolation_delay_ms}, ce que le client ajoute au retard des poses qu'il dessine} */
    public long interpolationDelayMillis() {
        return hasNativeRuntime() ? outcome.config().getInt("net.interpolation_delay_ms") : 0L;
    }

    /** {@return vrai si les entités sont arrêtées par les assemblies : {@code physics.player_carry} (ADR-178 D7)} */
    public boolean playerCarry() {
        return hasNativeRuntime() && outcome.config().getBoolean("physics.player_carry");
    }

    /**
     * {@return la registry des definitions, vide avant tout rechargement} Celles que leur compilation
     * a refusées n'y sont plus (ADR-156 D5).
     */
    public DefinitionRegistry definitions() {
        return definitions;
    }

    /** {@return le registre d'assets du serveur, ou {@code null} avant tout rechargement} */
    public AssetRegistry assets() {
        return assets;
    }

    /**
     * {@return le registre d'assets de ce client (ADR-150 D3), ou {@code null} sur un serveur dédié
     * et avant le premier rechargement des ressources du client}
     *
     * <p>C'est lui que lit le rendu : un client dessine ce qu'il a compilé, jamais ce qu'a compilé
     * le serveur, en solo comme en multijoueur.
     */
    public AssetRegistry clientAssets() {
        return clientAssets;
    }

    /**
     * Retient les capacités du backend de rendu que le client vient de choisir (R-1493).
     *
     * @param capabilities capacités du backend retenu
     */
    public void setRenderCapabilities(RenderCapabilities capabilities) {
        renderCapabilities = capabilities;
    }

    /**
     * {@return les capacités du backend de rendu du client, ou {@code null} sur un serveur
     * dédié et tant qu'aucun monde client n'a été chargé}
     */
    public RenderCapabilities renderCapabilities() {
        return renderCapabilities;
    }

    /**
     * Signale qu'un serveur s'arrête.
     *
     * <p>Rien ne se ferme ni ne se vide encore : la dernière sauvegarde du monde, que Minecraft fait après cet événement,
     * lit la tôle et l'état des pièces au natif (R-2286, ADR-251). Fermé ici, un serveur dédié écrivait ceux de la
     * sauvegarde automatique d'avant. La suite est dans {@link #onServerStopped}.
     */
    public void onServerStopping() {
        guard("serverStopping").run(() -> {
            // L'instantané et les connexions étaient ceux de ce serveur ; le suivant rebâtit les siens.
            netSnapshot = null;
            serverConfig = null;
            peers.clear();
            transitionTo(processIsEnding() ? LifecyclePhase.STOPPING : LifecyclePhase.RUNNING_CLIENT);
        });
    }

    /**
     * Signale qu'un serveur s'est arrêté, sa dernière sauvegarde faite (R-2286, ADR-251). Forge le dit aussi d'un serveur
     * tombé en erreur, qui n'a pas dit qu'il s'arrêtait.
     *
     * <p>Sur un serveur dédié, la fin de la session est la fin du processus : le runtime natif se ferme ici.
     * <strong>Sur un client, non</strong> — revenir au menu principal arrête le serveur intégré sans quitter le jeu, et le
     * monde suivant a besoin du même contexte natif ; le fermer laissait AXION mort pour tout le reste de la session. Ce que
     * ce serveur simulait, en revanche, finit avec lui : ses corps, son terrain et ses champs de déformation se retrouvaient
     * dans le monde suivant, où un engin rouvert naissait sur son propre fantôme.
     */
    public void onServerStopped() {
        guard("serverStopped").run(() -> {
            if (processIsEnding()) {
                shutdown();
                return;
            }
            if (!hasNativeRuntime()) {
                return;
            }
            // Le pilote du serveur suivant est neuf : il rend au natif les matériaux, les échelles, l'environnement et les zones.
            simulation = null;
            int code = nativeApi.resetSimulation(outcome.context());
            transitions.add("simulation native vidée, code " + code);
        });
    }

    /**
     * Signale que le jeu s'arrête, client comme serveur dédié.
     *
     * <p>Il n'y a rien à faire ici quand un serveur tourne encore : la fin de
     * session doit avoir lieu pendant que le contexte natif existe, faute de
     * quoi rien ne pourrait plus être persisté à l'arrêt. Rien non plus quand
     * le cycle est déjà refermé — c'est le cas courant du serveur dédié, dont
     * Forge émet les deux événements dans cet ordre. Ce n'est donc pas une
     * transition inattendue, et la journaliser comme telle inquiéterait pour
     * rien.
     */
    public void onGameShuttingDown() {
        guard("gameShuttingDown").run(() -> {
            shuttingDown = true;
            if (phase == LifecyclePhase.RUNNING_SERVER
                    || !phase.canTransitionTo(LifecyclePhase.STOPPING)) {
                return;
            }
            shutdown();
        });
    }

    /**
     * Indique si l'arrêt du serveur en cours est aussi celui du processus.
     *
     * <p>Le drapeau seul suffirait si {@code GameShuttingDownEvent} arrivait
     * toujours ; l'absence de client est la seconde raison, et elle est
     * indépendante : un serveur dédié qui s'arrête ne rouvrira pas de monde.
     */
    private boolean processIsEnding() {
        return shuttingDown || platform == null || !platform.isClient();
    }

    /** Relâche le runtime natif et ramène le cycle en {@code UNLOADED}. */
    private void shutdown() {
        // L'index du cache est écrit avant tout le reste : il évite de
        // parcourir l'arborescence au prochain démarrage, et le perdre ne coûte
        // qu'un cache qui se remplit de nouveau.
        if (assets != null && assets.cache() != null) {
            assets.cache().writeIndex();
        }
        if (clientAssets != null && clientAssets.cache() != null) {
            clientAssets.cache().writeIndex();
        }
        // Une trace encore ouverte se ferme, complète : le journal de simulation va être
        // remplacé, c'est le journal des transitions qui le dit.
        long traced = stopTrace();
        if (traced >= 0) {
            transitions.add("trace de la simulation fermée à l'arrêt : " + traced + " ligne(s)");
        }
        if (phase != LifecyclePhase.STOPPING && !transitionTo(LifecyclePhase.STOPPING)) {
            return;
        }
        if (outcome != null && outcome.isReady()) {
            // R-321 : les handles détenus hors du runtime sont rendus avant la fermeture, sans
            // quoi le bilan qui suit les compterait comme oubliés. Un libérateur qui échoue
            // n'empêche ni les autres ni la fermeture.
            for (Runnable releaser : nativeReleasers) {
                try {
                    releaser.run();
                } catch (RuntimeException failure) {
                    transitions.add("libération native impossible : " + failure);
                }
            }
            try {
                // R-322 : l'arrêt journalise le bilan des allocations ; il
                // doit donc avoir lieu, même si le jeu se ferme brutalement
                // après.
                int code = nativeApi.close(outcome.context());
                transitions.add("contexte natif fermé, code " + code);
            } catch (Throwable failure) {
                // Une fermeture qui échoue ne doit pas laisser le cycle bloqué
                // en STOPPING : l'arrêt doit toujours aboutir, quitte à
                // abandonner des ressources que le processus va de toute façon
                // rendre en se terminant.
                transitions.add("fermeture du contexte natif impossible : " + failure);
            }
        }
        outcome = null;
        // Le pilote de simulation référençait le contexte qu'on vient de fermer :
        // un redémarrage en recréera un sur le nouveau contexte.
        simulation = null;
        idleGate = null;
        simulationHealthy = true;
        // Un nouveau contexte a un gouverneur neuf, au palier NORMAL : le journal qui suivait
        // l'ancien n'a plus rien à comparer.
        simulationJournal = new SimulationJournal();
        gaugesUnreadableNoted = false;
        transitionTo(LifecyclePhase.UNLOADED);
    }

    /**
     * {@return la durée de la dernière soumission native des commandes du tick, en nanosecondes, ou 0
     * sans simulation} Le budget de chargement en tire le coût natif d'une création (R-1730, ADR-153 D4).
     */
    public long lastSubmitNanos() {
        NativeSimulation current = simulation;
        return current == null ? 0L : current.lastSubmitNanos();
    }

    /**
     * {@return l'export JSON des métriques natives et de celles que Java mesure (ADR-133 D1),
     * ou {@code null} si le runtime n'est pas opérationnel}
     *
     * <p>R-502. Un runtime inactif n'a pas de métriques à donner : rendre un
     * document vide laisserait croire qu'il n'a rien mesuré, alors qu'il n'a
     * rien pu mesurer.
     */
    public String metricsJson() {
        if (!isOperational()) {
            return null;
        }
        try {
            // ADR-133 D1 : les métriques que Java mesure entrent dans le même export.
            return JavaMetrics.GLOBAL.merge(nativeApi.metricsJson(outcome.context()));
        } catch (RuntimeException | UnsatisfiedLinkError failure) {
            // Un export qui échoue ne doit pas remonter jusqu'à la commande :
            // R-400 veut qu'aucun hook ne lève, et une commande de diagnostic
            // encore moins.
            transitions.add("export des métriques impossible : " + failure);
            return null;
        }
    }

    /** {@return le répertoire de jeu, ou {@code null} avant la construction} */
    public java.nio.file.Path gameDir() {
        return platform == null ? null : platform.gameDir();
    }

    /**
     * {@return vrai si le runtime natif est démarré}
     *
     * <p>Indépendamment de la phase : certains travaux — la découverte
     * d'assets, notamment — ont lieu avant qu'un serveur ne tourne.
     */
    private boolean hasNativeRuntime() {
        return outcome != null && outcome.isReady();
    }

    /**
     * {@return vrai si le runtime natif est utilisable en ce moment}
     */
    public boolean isOperational() {
        return outcome != null && outcome.isReady() && phase.isRunning() && nativeFault == null;
    }

    /** {@return la phase courante} */
    public LifecyclePhase phase() {
        return phase;
    }

    /** {@return l'issue du démarrage, ou {@code null} s'il n'a pas eu lieu} */
    public BootstrapOutcome outcome() {
        return outcome;
    }

    /** {@return les gardes de hook, pour le diagnostic} */
    public Map<String, HookGuard> guards() {
        return Map.copyOf(guards);
    }

    /**
     * {@return le journal des transitions et des faits notables}
     */
    public List<String> transitions() {
        return List.copyOf(transitions);
    }

    private HookGuard guard(String name) {
        return guards.computeIfAbsent(name, HookGuard::new);
    }

    private boolean transitionTo(LifecyclePhase next) {
        if (!phase.canTransitionTo(next)) {
            // Une transition inattendue n'interrompt rien : elle est constatée
            // et le cycle continue depuis où il en est. FM-03 traite le cas
            // d'un PRE sans POST de la même façon.
            transitions.add("transition ignorée : " + phase + " -> " + next);
            return false;
        }
        transitions.add(phase + " -> " + next);
        phase = next;
        return true;
    }
}
