package dev.axion.forge;

import com.mojang.logging.LogUtils;
import dev.axion.asset.DefinitionCompiler;
import dev.axion.definition.Definition;
import dev.axion.definition.DefinitionRegistry;
import dev.axion.diag.EntityMetrics;
import dev.axion.net.AnimationLayers;
import dev.axion.net.CorrectionMessage;
import dev.axion.physics.AssemblyStateReport;
import dev.axion.physics.BodyBounds;
import dev.axion.physics.BodyLedger;
import dev.axion.physics.BodyState;
import dev.axion.physics.BodyStateFlags;
import dev.axion.physics.JointState;
import dev.axion.physics.LoadQueue;
import dev.axion.physics.SimCommandProvider;
import dev.axion.physics.SimCommandStream;
import dev.axion.physics.SimStateSink;
import dev.axion.physics.VehicleReport;
import dev.axion.physics.WheelReport;
import dev.axion.world.DimensionId;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.event.level.ExplosionEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import org.joml.Quaternionf;
import org.slf4j.Logger;

/**
 * Boucle d'exécution des assemblies (intégration C-40 ↔ C-50) : relie chaque
 * {@link AxionEntity} liée à un corps physique natif, et lui réapplique l'état simulé.
 *
 * <ul>
 *   <li>À l'apparition d'une entité liée (serveur) : lui attribue un handle, et met en file une
 *       commande {@code CREATE_ASSEMBLY} qui nomme sa definition compilée par son empreinte
 *       (étape 1 du pas, C-40 ; ADR-156 D4). Le natif en tient corps, joints et colliders : Java
 *       ne lit plus l'asset côté serveur.
 *   <li>Chaque tick : les commandes en file (création, retrait) sont émises via
 *       {@link SimCommandProvider}, puis l'entrée du siège {@code driver} de chaque véhicule, quand elle a
 *       changé (ADR-159 D8).
 *   <li>Fin de tick : les {@code BodyState} collectés repositionnent et orientent les entités
 *       par handle, et leurs {@code BodyBounds} calent leur hitbox (R-702, ADR-120)
 *       ({@link SimStateSink}).
 *   <li>À la disparition d'une entité : {@code REMOVE_ASSEMBLY}.
 *   <li>Chaque tick, avant les commandes : une assembly sortie sans être retirée — son tronçon
 *       caché —, puis suivie de nouveau sans signal d'entrée, reçoit un nouveau corps
 *       ({@link BodyLedger}) ; sans quoi elle resterait figée.
 * </ul>
 *
 * <p>Seul {@code dev.axion.forge} touche Minecraft (R-401). Le corps est créé avec
 * l'orientation sauvegardée de l'entité ({@code axion:rot}, identité pour une entité neuve).
 * L'index de son handle est l'identifiant réseau de l'entité (ADR-121), valable le temps de
 * la session : la persistance de l'état natif est un sujet distinct (C-52, M4).
 */
public final class AssemblyRuntime implements SimCommandProvider, SimStateSink {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Génération de handle fixe pour la session (l'index suffit à distinguer). */
    public static final int GENERATION = 1;

    /** Aucun node de masque : les commandes de l'API animent tous les nodes. */
    private static final int[] NO_MASK = new int[0];

    private final Supplier<DefinitionRegistry> definitions;
    /** Le résumé de la compilation d'une definition, par identifiant ; vide tant qu'elle l'attend. */
    private final Function<String, Optional<DefinitionCompiler.Summary>> compiled;
    /**
     * {@code modules.joints} : faux, les joints des definitions sont ignorés, avec un avertissement
     * par definition, et leurs corps déclarés restent séparés (ADR-151 D5).
     */
    private final boolean joints;
    /** Definitions dont les joints ignorés ont déjà été signalés : une fois chacune. */
    private final Set<String> jointsIgnored = new HashSet<>();

    /**
     * Index de handle → entité dotée d'un corps : route l'application des états, évite une
     * double création, route le retrait, et garde de côté les assemblies cachées qui peuvent
     * revenir. L'index est l'identifiant réseau de l'entité (ADR-121) : unique dans une
     * session de serveur, jamais réemployé, et connu du client — qui retrouve ainsi le corps
     * natif de chaque entité qu'il dessine sans donnée de plus.
     */
    private final BodyLedger<AxionEntity> ledger = new BodyLedger<>();
    /** Commandes de création/retrait en attente d'émission au prochain tick. */
    private final Deque<Pending> pending = new ArrayDeque<>();
    /** Entités dont une emprise aberrante a déjà été signalée : une fois chacune. */
    private final Set<Integer> implausibleBounds = new HashSet<>();
    /**
     * Norme de la vitesse du dernier état de chaque corps, en m/s : elle élargit le rayon
     * d'influence où les entités vanilla deviennent des proxies (R-614, ADR-123 §7).
     */
    private final Map<Integer, Double> speeds = new HashMap<>();
    /**
     * Node racine du corps racine de chaque assembly (ADR-151 D2) : son état pose l'entité ; les
     * états des autres corps la complètent.
     */
    private final Map<Integer, Integer> rootNodes = new HashMap<>();

    /**
     * L'état d'animation que le natif a reçu de chaque assembly dotée d'un corps (ADR-155, tranche 4) : à
     * chaque tick, ce qui a changé depuis part en {@code ANIMATE_ASSEMBLY}. Un corps créé repart du repos, et
     * reçoit l'état entier.
     */
    private final Map<Integer, AnimationLayers> animationSent = new HashMap<>();

    /**
     * Ce que le natif a reçu du siège {@code driver} de chaque véhicule doté d'un corps (ADR-159 D8) : une entrée
     * ne part que si elle a changé. Un corps créé repart sans conducteur, ce que le natif suppose.
     */
    private final Map<Integer, AxionEntity.DriverInput> driveSent = new HashMap<>();
    /** Les assemblies dont le natif sait qu'un joueur tient les commandes (ADR-192 D5). */
    private final Set<Integer> pilotedSent = new HashSet<>();
    /** L'entité que le natif tient pour menant chaque assembly (ADR-235 D8) ; absente, personne. */
    private final Map<Integer, Integer> authorSent = new HashMap<>();

    /**
     * La vitesse maximale effective que le natif a reçue de chaque assembly dotée d'un corps, en m/s (ADR-211 D6) : elle
     * ne repart que si elle change. Un corps créé la reçoit à son premier tick.
     */
    private final Map<Integer, Float> speedSent = new HashMap<>();

    /**
     * L'échelle des distances propre que le natif a reçue de chaque assembly dotée d'un corps (A181) : elle ne repart que
     * si elle change ; un corps créé la reçoit à son premier tick.
     */
    private final dev.axion.physics.AssemblyDistanceScaleSync distanceScaleSent =
            new dev.axion.physics.AssemblyDistanceScaleSync();

    /** La table de paramètres et sa version que le natif a reçues, par handle (ADR-167 D6). */
    private final Map<Integer, ParametersSent> parametersSent = new HashMap<>();

    /** Une table de paramètres envoyée : elle-même, et sa version. */
    private record ParametersSent(dev.axion.entity.AssemblyParameters table, long version, long controlVersion,
            long controllers) {}

    /**
     * Le couple de chaque roue que le natif a reçu des contrôleurs de chaque véhicule (ADR-167 D9) : il le garde d'un
     * tick à l'autre, et repart de zéro à chaque création.
     */
    private final Map<Integer, float[]> torquesSent = new HashMap<>();
    /** Les couples de chenille que le natif a reçus par assembly (ADR-217 D3) ; absent : aucun, ou tous nuls. */
    private final Map<Integer, float[]> trackTorquesSent = new HashMap<>();

    /** La dernière commande des propulseurs partie au natif, par assembly (ADR-204 D3). */
    private final Map<Integer, float[]> thrustersSent = new HashMap<>();

    /**
     * La consigne de chaque moteur de joint commandé partie au natif (ADR-216 D3), par assembly dont le corps la
     * connaît ; une source illisible ne se dit qu'une fois par definition.
     */
    private final dev.axion.physics.MotorSync motorsSent = new dev.axion.physics.MotorSync();
    private final Set<String> motorSourcesIgnored = new HashSet<>();

    /**
     * Les charges portées parties au natif (ADR-217 D7), à plat, par assembly dont le corps les connaît ; une source
     * illisible ne se dit qu'une fois par definition.
     */
    private final dev.axion.physics.LoadSync loadsSent = new dev.axion.physics.LoadSync();
    private final dev.axion.physics.WaterSync waterSent = new dev.axion.physics.WaterSync();
    private final dev.axion.physics.PropellerSync propellersSent = new dev.axion.physics.PropellerSync();
    private final dev.axion.physics.GimbalSync gimbalsSent = new dev.axion.physics.GimbalSync();
    /** Ce que le natif a reçu des roues escamotables de chaque assembly (CAP-100, ADR-228). */
    private final dev.axion.physics.RetractSync retractsSent = new dev.axion.physics.RetractSync();
    private final Set<String> retractSourcesIgnored = new HashSet<>();
    private final Set<String> loadSourcesIgnored = new HashSet<>();

    /**
     * Les commandes des surfaces mobiles parties au natif (ADR-216 D6), par assembly dont le corps les connaît ; une source
     * illisible ne se dit qu'une fois par definition.
     */
    private final dev.axion.physics.SurfaceSync movingSurfacesSent = new dev.axion.physics.SurfaceSync();
    /** La commande des pattes que le monde natif a reçue de chaque marcheur (ADR-219 D9). */
    private final dev.axion.physics.LegSync legCommandsSent = new dev.axion.physics.LegSync();
    private final java.util.Set<String> legSourcesIgnored = new java.util.HashSet<>();
    private final Set<String> movingSurfaceSourcesIgnored = new HashSet<>();

    /** Les voies de modèle posées au natif et leurs commandes (ADR-218 D2, D6). */
    private final dev.axion.physics.ModelRailSync railsSent = new dev.axion.physics.ModelRailSync();
    private final Set<String> railFaults = new HashSet<>();

    /** La commande des propulseurs lus de leur source à ce tick, en attente d'envoi (ADR-204 D2). */
    private final Map<Integer, float[]> thrusterCommands = new HashMap<>();

    /** Les rotors de chaque assembly dont un cyclique se lit à une source, lus ce tick (ADR-214 D5). */
    private final Map<Integer, List<dev.axion.definition.Rotors.Rotor>> rotorOrders = new HashMap<>();

    /** La commande et les facteurs de chaque surface à incidence lus ce tick, par assembly (ADR-214 D4). */
    private final Map<Integer, float[]> surfaceEntries = new HashMap<>();

    /** Ce que le natif a reçu des surfaces à incidence de chaque assembly ({@code SET_SURFACES}, ADR-214 D4). */
    private final Map<Integer, float[]> surfacesSent = new HashMap<>();

    /** La commande du brûleur et le volume de chaque enveloppe lus ce tick, par assembly (ADR-214 D7). */
    private final Map<Integer, float[]> envelopeEntries = new HashMap<>();

    /** Ce que le natif a reçu des enveloppes de chaque assembly ({@code SET_ENVELOPES}, ADR-214 D7). */
    private final Map<Integer, float[]> envelopesSent = new HashMap<>();

    /** Fait tourner les contrôleurs de véhicule et mesure leur coût (ADR-167 D9, R-1770). */
    private final dev.axion.entity.ControllerRunner controllers;

    /** Les créations en attente, avancées sous {@code persistence.max_load_ns_per_tick} (R-1730). */
    private final LoadQueue<AxionEntity> loading = new LoadQueue<>(System::nanoTime);

    /** {@code persistence.max_load_ns_per_tick}, en nanosecondes. */
    private final long loadBudgetNs;

    /** {@code budgets.submit_ns} : ce que la part native des créations d'un tick ne dépasse pas (ADR-192 D9). */
    private final long submitBudgetNs;

    /** {@code physics.wet_rise_seconds} et {@code physics.wet_dry_seconds} : le mouillé suit la pluie (ADR-176 D5). */
    private final double wetRiseSeconds;

    private final double wetDrySeconds;

    /** Ticks entre deux lectures de la pluie : un véhicule se mouille en secondes, pas en ticks. */
    private static final int WET_PERIOD = 10;

    /** La durée de la dernière soumission native, que la file rapporte à ses créations. */
    private final LongSupplier lastSubmitNs;

    /**
     * Les assemblies dont la definition attend encore sa compilation (ADR-156 D3) — en solo, la pompe
     * d'assets du tick l'avance : remises en file après chaque passage de la file, jamais pendant.
     */
    private final List<AxionEntity> awaiting = new ArrayList<>();

    /** {@code server.allow_client_prediction} : sans elle, aucun état ne s'exporte, aucune correction ne part. */
    private final boolean predictionAllowed;
    /** Assemblies reliées par tick à leur definition rechargée (ADR-175 D5). */
    private final int rebindPerTick;

    /** Ce qui envoie la correction d'un conducteur (ADR-168 D4) : le canal, en fin de tick. */
    private final BiConsumer<ServerPlayer, byte[]> corrections;

    /**
     * Le sol d'une assembly est-il au natif, à jour (C-38) ? Les tuiles le disent ; sans elles, toujours.
     */
    private Predicate<AxionEntity> groundReady = assembly -> true;

    /** Les assemblies dont le natif exporte l'état complet, à chaque collecte (ADR-168 D1). */
    private final Set<Integer> exporting = new HashSet<>();

    /** Les véhicules qui ont avancé au dernier tick : le natif rapporte le motopropulseur des seuls éveillés. */
    private final Set<Integer> advanced = new HashSet<>();

    private record Pending(
            boolean create,
            int index,
            long dimension,
            double[] position,
            float[] rotation,
            long definition,
            SimCommandStream.Restored restored,
            boolean asleep,
            boolean engineRunning,
            List<SensorCommand> sensors,
            byte[] legs) {}

    /** Un capteur déclaré à poser avec le corps (ADR-174 D5). */
    private record SensorCommand(int index, int bodyNode, float[] frame, int shape, float[] size) {}

    /**
     * La registry et les compilations sont lues à chaque création de corps : un {@code /reload} ou un
     * {@code /axion assets reload} en installe de nouvelles, que la création suivante prend.
     *
     * @param definitions definitions courantes (résolution par identifiant) : celles que leur
     *     compilation a refusées n'y sont plus (ADR-156 D5)
     * @param compiled le résumé de la compilation d'une definition, par identifiant ; vide tant
     *     qu'elle attend son asset ou sa compilation
     * @param joints {@code modules.joints} : faux, les joints des definitions sont ignorés
     * @param loadBudgetNs {@code persistence.max_load_ns_per_tick}, en nanosecondes
     * @param submitBudgetNs {@code budgets.submit_ns}, en nanosecondes ; {@code 0} : sans limite
     * @param wetRiseSeconds {@code physics.wet_rise_seconds} (ADR-176 D5)
     * @param wetDrySeconds {@code physics.wet_dry_seconds} (ADR-176 D5)
     * @param lastSubmitNs la durée de la dernière soumission native
     * @param controllerLimits le budget des contrôleurs de véhicule ({@code [vehicle]}, ADR-167 D9)
     * @param predictionAllowed {@code server.allow_client_prediction} (ADR-168 D8)
     * @param rebindPerTick {@code content.rebind_per_tick} : assemblies reliées par tick à leur definition rechargée
     *     (ADR-175 D5)
     * @param corrections ce qui envoie la correction d'un conducteur (ADR-168 D4)
     */
    public AssemblyRuntime(
            Supplier<DefinitionRegistry> definitions,
            Function<String, Optional<DefinitionCompiler.Summary>> compiled,
            boolean joints,
            long loadBudgetNs,
            long submitBudgetNs,
            double wetRiseSeconds,
            double wetDrySeconds,
            LongSupplier lastSubmitNs,
            dev.axion.entity.ControllerRunner.Limits controllerLimits,
            boolean predictionAllowed,
            int rebindPerTick,
            BiConsumer<ServerPlayer, byte[]> corrections) {
        this.definitions = definitions;
        this.compiled = compiled;
        this.joints = joints;
        this.loadBudgetNs = loadBudgetNs;
        this.submitBudgetNs = submitBudgetNs;
        this.wetRiseSeconds = wetRiseSeconds;
        this.wetDrySeconds = wetDrySeconds;
        this.lastSubmitNs = lastSubmitNs;
        this.controllers = new dev.axion.entity.ControllerRunner(controllerLimits, System::nanoTime);
        this.predictionAllowed = predictionAllowed;
        this.rebindPerTick = rebindPerTick;
        this.corrections = corrections;
        MinecraftForge.EVENT_BUS.register(this);
    }

    /**
     * @param ready vrai quand les tuiles de ce qu'une assembly occupe en tête sont bâties et à jour ; sa création
     *     attend ce moment
     */
    void groundReadyWhen(Predicate<AxionEntity> ready) {
        this.groundReady = ready;
    }

    /**
     * Apparition d'une entité (serveur) : met en file la création de son corps natif, que la file des
     * chargements fait partir sous budget (R-1730).
     */
    @SubscribeEvent
    public void onJoin(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide() || !(event.getEntity() instanceof AxionEntity assembly)) {
            return;
        }
        // R-500 : une entrée, et une erreur si elle entre inerte (R-704).
        EntityMetrics.GLOBAL.joined(assembly.isInert());
        if (!ledger.hasBody(handleIndexOf(assembly))) {
            loading.offer(assembly);
        }
        // ADR-187 D1 : les mods apprennent son apparition, créée ou relue.
        AssemblyEvents.added(assembly, event.loadedFromDisk());
    }

    /**
     * Met en file la création du corps d'une assembly liée, à sa position et à son orientation
     * — sauvegardée ({@code axion:rot}, §22.2) pour une entité qui entre, simulée pour une
     * entité qui revient : un corps tombé sur le flanc le reste.
     *
     * <p>Sa definition compilée dit tout le reste (ADR-156 D4) : son corps racine, que l'entité
     * suit, ses joints, ses clips. Une definition qui attend sa compilation met l'assembly de côté,
     * remise en file au passage suivant ; une definition refusée n'est plus dans la registry.
     *
     * @return vrai si un corps est demandé ; faux pour une assembly inerte, sans definition, ou
     *     dont la definition attend encore sa compilation
     */
    private boolean createBody(AxionEntity assembly, Level level) {
        if (assembly.isInert()) {
            return false;
        }
        // ADR-189 : une instance à l'échelle lit la variante de sa definition, compilée sous son propre identifiant.
        String compiledId = assembly.compiledId();
        boolean scaled = !compiledId.equals(assembly.definitionId());
        Definition definition = scaled
                ? AxionEntities.held(compiledId).map(dev.axion.definition.HeldDefinition::definition).orElse(null)
                : definitions.get().get(compiledId).orElse(null);
        if (definition == null) {
            if (scaled && definitions.get().get(assembly.definitionId()).isPresent()) {
                awaiting.add(assembly);
            }
            return false;
        }
        DefinitionCompiler.Summary summary = compiled.apply(definition.id().toString()).orElse(null);
        if (summary == null) {
            awaiting.add(assembly);
            return false;
        }
        if (!joints && definition.root().has("joints") && jointsIgnored.add(definition.id().toString())) {
            LOGGER.warn("AXION : modules.joints est désactivé ; les joints de {} sont ignorés", definition.id());
        }
        // C-38 : son sol d'abord. Les tuiles de ce qu'elle occupe en tête encore en file — absentes, ou tenues mais
        // périmées par une invalidation —, son corps tomberait au travers d'un sol que le natif ignore (essai du
        // 2026-12-08 : cent assemblies posées d'un coup). Elle attend leur tour, remise en file au passage suivant.
        double[] position = {assembly.getX(), assembly.getY(), assembly.getZ()};
        Quaternionf saved = assembly.bodyRotation();
        float[] rotation = {saved.x(), saved.y(), saved.z(), saved.w()};
        assembly.expectBounds(birthBounds(assembly, summary, definition.id().toString(), position, rotation));
        if (!groundReady.test(assembly)) {
            awaiting.add(assembly);
            return false;
        }
        int index = handleIndexOf(assembly);
        long dimension = DimensionId.of(level.dimension().location().toString());
        rootNodes.put(index, summary.rootNode());
        assembly.resetJoints(summary.joints());
        // 22.4, ADR-153 D3, D4 : une assembly lue d'une sauvegarde naît endormie, et l'état que son
        // NBT garde lui est rendu s'il correspond encore à ses corps et à ses joints.
        boolean asleep = assembly.takeLoadedFromSave();
        PersistedState persisted = assembly.takeSavedState().orElse(null);
        // ADR-175 D4 : l'instance tient dès lors la definition dont ce corps natif est créé.
        dev.axion.definition.HeldDefinition held = assembly.hold(summary);
        SimCommandStream.Restored restored =
                persisted == null ? null : restoredOf(persisted, summary, definition.id().toString(), held);
        if (restored != null) {
            assembly.restoreJoints(restored.joints());
        }
        // ADR-219 D8 : et la marche qu'il avait, patte par patte ; sans corps restaurés, il naît au repos.
        byte[] walk = restored == null ? null : walkOf(persisted, assembly);
        assembly.setWalkState(walk);
        // ADR-155, tranche 4 d'ADR-156 : l'animation Java joue les clips du résumé, par leur nom.
        // ADR-174 D4 : et ses nodes, que nomme le masque d'une couche.
        assembly.animation().bind(summary.clips(), held != null ? held.nodeNames()
                : AxionEntities.nodeNames(definition.id().toString()).orElse(List.of()));
        // ADR-198 D1, D2 : le moteur que son corps précédent — ou sa sauvegarde — faisait tourner tourne encore.
        pending.add(new Pending(true, index, dimension, position, rotation, definition.hash(), restored, asleep,
                assembly.savedEngineRunning(), sensorsOf(assembly, definition), walk));
        ledger.attach(index, assembly);
        return true;
    }

    /**
     * {@return la place que les corps d'une assembly prendront, relative à sa position (R-644)} Chacun où sa sauvegarde le
     * garde, ou à sa pose de repos ; {@code null} si le résumé ne dit pas leur emprise.
     */
    private static BodyBounds birthBounds(AxionEntity assembly, DefinitionCompiler.Summary summary, String definitionId,
            double[] position, float[] rotation) {
        List<double[]> positions = new ArrayList<>();
        List<float[]> rotations = new ArrayList<>();
        dev.axion.definition.BodyRests rests =
                AxionEntities.bodyRests(definitionId).orElse(dev.axion.definition.BodyRests.NONE);
        SimCommandStream.Restored restored = assembly.savedState().map(state -> {
            List<String> nodeNames = AxionEntities.nodeNames(definitionId).orElse(List.of());
            return StateMatching.match(state, bodyNames(summary.roots(), nodeNames), null, 0, nodeNames, rests).restored();
        }).orElse(null);
        if (restored != null) {
            for (SimCommandStream.RestoredBody body : restored.bodies()) {
                positions.add(body.position());
                rotations.add(body.rotation());
            }
        } else {
            positions.add(position);
            rotations.add(rotation);
            for (int rank = 1; rank < rests.rests().size(); rank++) {
                dev.axion.definition.BodyRests.Rest rest = rests.rests().get(rank);
                double[] moved = rest == null ? null : dev.axion.definition.BodyRests.rotate(rotation, rest.offset());
                positions.add(moved == null ? null : new double[] {
                    position[0] + moved[0], position[1] + moved[1], position[2] + moved[2]});
                rotations.add(rest == null ? rotation
                        : dev.axion.definition.BodyRests.multiply(rotation, rest.rotation()));
            }
        }
        return BodyBounds.placed(summary.extents(), positions, rotations, position);
    }

    /** Le nom du node racine de chaque corps autre que le corps racine, dans l'ordre de la definition (ADR-175 D1). */
    private static List<String> bodyNames(int[] roots, List<String> nodeNames) {
        List<String> names = new ArrayList<>(roots.length);
        for (int rootNode : Arrays.copyOfRange(roots, 1, roots.length)) {
            names.add(StateMatching.nameOf(nodeNames, rootNode));
        }
        return names;
    }

    /**
     * Les capteurs que la definition déclare (ADR-174 D5), chacun sur le corps de son node, au repère de ce node dans
     * ce corps. Un capteur dont le node n'a pas de corps se journalise et ne se pose pas.
     */
    private List<SensorCommand> sensorsOf(AxionEntity assembly, Definition definition) {
        dev.axion.definition.Sensors sensors = dev.axion.definition.Sensors.of(definition.root());
        if (assembly.resetSensors(sensors.declared().stream().map(dev.axion.definition.Sensors.Sensor::name).toList())) {
            settlingSensors.add(assembly);
        }
        if (sensors.declared().isEmpty()) {
            return List.of();
        }
        dev.axion.definition.HeldDefinition held = assembly.held();
        List<String> nodes = held != null ? held.nodeNames()
                : AxionEntities.nodeNames(definition.id().toString()).orElse(List.of());
        List<SensorCommand> commands = new ArrayList<>();
        for (int rank = 0; rank < sensors.declared().size(); rank++) {
            dev.axion.definition.Sensors.Sensor sensor = sensors.declared().get(rank);
            float[] frame = assembly.socketFrame(nodes.indexOf(sensor.node()));
            if (frame == null) {
                LOGGER.warn("AXION : {} — le capteur « {} » : le node « {} » n'a pas de corps, il n'est pas posé",
                        definition.id(), sensor.name(), sensor.node());
                continue;
            }
            commands.add(new SensorCommand(rank, (int) frame[0], java.util.Arrays.copyOfRange(frame, 1, 8),
                    sensor.shape() == dev.axion.definition.Sensors.Shape.SPHERE ? SimCommandStream.SENSOR_SPHERE
                            : SimCommandStream.SENSOR_BOX, sensor.size()));
        }
        return commands;
    }

    /**
     * L'état restauré de {@code CREATE_ASSEMBLY} (ADR-153 D3, ADR-175 D1, D2) : le corps racine à la pose et aux
     * vitesses de la racine sauvegardée, chaque autre corps et chaque joint à l'état du même nom ({@link StateMatching}).
     * Un corps nouveau prend sa pose de repos, relative à la racine ; ce qui a disparu est dit (E-7012), une fois.
     * {@code null}, avec un avertissement, seulement si un corps nouveau ne sait pas où se poser : l'assembly repart de
     * sa pose de repos.
     */
    private static SimCommandStream.Restored restoredOf(
            PersistedState saved, DefinitionCompiler.Summary summary, String definitionId,
            dev.axion.definition.HeldDefinition held) {
        int[] roots = summary.roots();
        // ADR-175 D1, D2 : chaque corps et chaque joint se rapproche par son nom ; ce qui manque se dit (E-7012).
        List<String> nodeNames = held != null ? held.nodeNames()
                : AxionEntities.nodeNames(definitionId).orElse(List.of());
        List<String> bodyNames = bodyNames(roots, nodeNames);
        dev.axion.definition.Definition definition = held != null ? held.definition()
                : AxionEntities.definitions().get(definitionId).orElse(null);
        StateMatching.Outcome outcome = StateMatching.match(saved, bodyNames,
                StateMatching.jointNames(definition == null ? null : definition.root(), summary.joints()),
                summary.joints(), nodeNames,
                held != null ? held.bodyRests()
                        : AxionEntities.bodyRests(definitionId).orElse(dev.axion.definition.BodyRests.NONE));
        if (outcome.restored() == null) {
            LOGGER.warn("AXION : E-7012 l'état sauvegardé d'une assembly de {} n'est pas restauré : {} ; elle repart de"
                    + " sa pose de repos", definitionId, outcome.refusal());
            return null;
        }
        if (!outcome.lost().isEmpty() || !outcome.fresh().isEmpty() || outcome.legacy()) {
            LOGGER.warn("AXION : E-7012 l'état sauvegardé d'une assembly de {} est restauré en partie{} : perdu — {} ;"
                    + " nouveau, à sa pose de repos — {}", definitionId,
                    outcome.legacy() ? " (état d'avant les noms, rapproché par les index d'alors)" : "",
                    outcome.lost().isEmpty() ? "rien" : String.join(", ", outcome.lost()),
                    outcome.fresh().isEmpty() ? "rien" : String.join(", ", outcome.fresh()));
        }
        return outcome.restored();
    }

    /**
     * {@return l'état de marche à rendre au natif (ADR-219 D8), chaque patte et l'allure rapprochées par leur nom ;
     * {@code null} sans} Ce qui a disparu ou qui est nouveau est dit (E-7012), une fois.
     */
    private static byte[] walkOf(PersistedState saved, AxionEntity assembly) {
        WalkState.Outcome outcome = WalkState.match(saved.walk(), assembly.legSpec().legs(), assembly.legSpec().gaits());
        if (!outcome.lost().isEmpty() || !outcome.fresh().isEmpty()) {
            LOGGER.warn("AXION : E-7012 la marche sauvegardée d'une assembly de {} est restaurée en partie : perdu — {} ;"
                    + " nouveau, à son repos — {}", assembly.definitionId(),
                    outcome.lost().isEmpty() ? "rien" : String.join(", ", outcome.lost()),
                    outcome.fresh().isEmpty() ? "rien" : String.join(", ", outcome.fresh()));
        }
        return outcome.state();
    }

    /**
     * Fin de suivi d'une entité (serveur) : retire son corps natif. Retirée du monde, elle est
     * oubliée ; seulement cachée — {@code setRemoved} pose la raison du retrait avant de
     * prévenir le gestionnaire d'entités, qui seul émet cette sortie (bytecode lu) —, elle est
     * mise de côté, et retrouve un corps si on la suit de nouveau.
     */
    @SubscribeEvent
    public void onLeave(EntityLeaveLevelEvent event) {
        if (event.getLevel().isClientSide() || !(event.getEntity() instanceof AxionEntity assembly)) {
            return;
        }
        EntityMetrics.GLOBAL.left();
        releaseBody(assembly, assembly.getRemovalReason() != null, assembly.getRemovalReason() == null);
    }

    /**
     * Un monde qui se ferme en cours de partie — une dimension qu'un mod décharge — ne retire pas ses entités : ses
     * assemblies sont dites déchargées aux mods (R-1777), puis ce pont les lâche (R-2411). À l'arrêt du serveur, elles
     * sont dites avant que ce pont ferme.
     */
    @SubscribeEvent
    public void onExplosion(ExplosionEvent.Detonate event) {
        if (event.getLevel().isClientSide()) {
            return;
        }
        // Les dégâts d'une explosion de Minecraft ne portent pas son centre (`DamageSource.getSourcePosition` est nul sans entité
        // source) : l'événement part avant la boucle de dégâts, il le donne aux assemblies qu'elle va frapper (R-705, 13.2).
        net.minecraft.world.phys.Vec3 center = event.getExplosion().getPosition();
        long tick = event.getLevel().getGameTime();
        for (net.minecraft.world.entity.Entity entity : event.getAffectedEntities()) {
            if (entity instanceof AxionEntity assembly) {
                assembly.noteExplosion(center, tick);
            }
        }
    }

    @SubscribeEvent
    public void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof net.minecraft.server.level.ServerLevel level) {
            AssemblyEvents.closed(level);
            levelClosed(level);
        }
    }

    /**
     * Lâche tout ce qui tient les assemblies d'un monde qui se ferme (R-2411) : leur corps natif est rendu — l'état de
     * chacune est déjà dans le NBT que la sauvegarde du monde a écrit, un monde rouvert les relit —, leurs attaches
     * suspendues, et ni le registre, ni les files, ni les attaches à rétablir ne retiennent plus l'entité, donc le monde.
     * Sans quoi un monde fermé n'est jamais ramassé : le registre des corps, clé de ce pont jusqu'à l'arrêt du serveur,
     * garde ses entités, qui gardent leur monde.
     */
    private void levelClosed(net.minecraft.server.level.ServerLevel level) {
        AuthoritativeThread.require();
        Predicate<AxionEntity> owned = assembly -> assembly.level() == level;
        for (AxionEntity assembly : ledger.bodiesWhere(owned)) {
            releaseBody(assembly, true, false);
        }
        ledger.forget(owned);
        loading.forget(owned);
        awaiting.removeIf(owned);
        settlingSensors.removeIf(owned);
        AttachmentRuntime attachments = AttachmentRuntime.current();
        if (attachments != null) {
            attachments.levelClosed(level);
        }
    }

    /**
     * Visite les assemblies dotées d'un corps, par index de handle croissant, avec la norme de
     * la vitesse de leur dernier état (nulle avant le premier).
     *
     * @param visitor reçoit l'entité et sa vitesse, en m/s
     */
    public void forEachBody(BiConsumer<AxionEntity, Double> visitor) {
        ledger.forEachBody((index, entity) -> visitor.accept(entity, speeds.getOrDefault(index, 0.0)));
    }

    /**
     * {@return l'assembly dotée du corps de ce handle, ou {@code null}}
     *
     * @param index index du handle
     * @param generation génération du handle : {@link #GENERATION} pour une assembly de la session
     */
    public AxionEntity assembly(int index, int generation) {
        return generation == GENERATION ? ledger.entity(index) : null;
    }

    /** Les assemblies dont le corps neuf doit confirmer ce que leurs capteurs reprenaient (ADR-174 D5). */
    private final java.util.Set<AxionEntity> settlingSensors = new java.util.LinkedHashSet<>();

    /**
     * Ferme la réconciliation des capteurs de chaque assembly dont le corps neuf a rapporté son état : appelé après
     * les événements de capteurs de la collecte, qui viennent après ses états (R-1010).
     */
    void settleSensors() {
        java.util.Iterator<AxionEntity> each = settlingSensors.iterator();
        while (each.hasNext()) {
            AxionEntity assembly = each.next();
            if (assembly.isRemoved() || !assembly.sensorsSettling()) {
                each.remove();
            } else if (assembly.simulated()) {
                each.remove();
                assembly.settleSensors();
            }
        }
    }

    /**
     * {@return ce qui nomme une assembly dans le journal des faits de simulation : sa
     * definition, sa position et sa dimension, ou son seul index si elle n'a plus de corps}
     *
     * @param index index du handle
     */
    public String describe(int index) {
        AxionEntity entity = ledger.entity(index);
        if (entity == null) {
            return "l'assembly #" + index;
        }
        return String.format(
                Locale.ROOT,
                "l'assembly #%d (%s) en %.1f %.1f %.1f, %s",
                index,
                entity.definitionId(),
                entity.getX(),
                entity.getY(),
                entity.getZ(),
                entity.level().dimension().location());
    }

    /**
     * {@return l'index du handle natif d'une assembly : l'identifiant réseau de son entité}
     *
     * <p>Le même des deux côtés (ADR-121) : le serveur crée le corps sous cet index, le client
     * y retrouve le corps de chaque entité qu'il dessine, sous la génération
     * {@link #GENERATION}.
     *
     * @param assembly entité de l'assembly
     */
    public static int handleIndexOf(AxionEntity assembly) {
        return assembly.getId();
    }

    /** Aucune assembly dotée d'un corps ou à suivre, aucune création en file, aucune commande en attente. */
    @Override
    public boolean quiet() {
        return ledger.bodies() == 0 && ledger.aside() == 0 && loading.size() == 0 && awaiting.isEmpty() && pending.isEmpty();
    }

    @Override
    public SimCommandStream commandsForTick(long tick) {
        rebind();
        reconcile();
        // R-1730, ADR-153 D4 : la soumission du tick précédent portait les créations de la file ; son coût
        // fait celui d'une création, et la file avance sous le budget du chargement et celui de la soumission
        // (R-280, ADR-192 D9), jamais sous son plancher de créations.
        loading.submitted(lastSubmitNs.getAsLong());
        loading.drain(loadBudgetNs, submitBudgetNs, assembly -> !assembly.isRemoved()
                && !ledger.hasBody(handleIndexOf(assembly))
                && createBody(assembly, assembly.level()));
        // ADR-156 D3, C-38 : ce qui attend sa definition ou son sol reste en file et garde son tour.
        loading.requeue(awaiting);
        awaiting.clear();
        EntityMetrics.GLOBAL.bodies(ledger.bodies());
        SimCommandStream stream = new SimCommandStream();
        Pending cmd;
        // La frontière applique les créations d'un flux avant ses retraits (ADR-171, 8e) : une assembly retirée puis
        // recréée dans le même tick — son chunk quitte le suivi et y revient — y naîtrait, puis serait retirée, et
        // Java la croirait encore dotée d'un corps. Sa création part au tick suivant, après le retrait.
        java.util.Set<Integer> removedNow = new java.util.HashSet<>();
        List<Pending> later = new ArrayList<>();
        while ((cmd = pending.poll()) != null) {
            if (cmd.create() && removedNow.contains(cmd.index())) {
                later.add(cmd);
                continue;
            }
            if (!cmd.create()) {
                removedNow.add(cmd.index());
            }
            if (cmd.create()) {
                stream.createAssembly(cmd.index(), GENERATION, cmd.dimension(), cmd.position(), cmd.rotation(),
                        cmd.definition(), cmd.restored(), cmd.asleep(), cmd.engineRunning());
                // ADR-174 D5 : ses capteurs, après sa création — la frontière applique les créations d'un flux d'abord.
                for (SensorCommand sensor : cmd.sensors()) {
                    stream.setSensor(cmd.index(), GENERATION, sensor.index(), sensor.bodyNode(), sensor.frame(),
                            sensor.shape(), sensor.size());
                }
                // ADR-219 D8 : la marche que sa sauvegarde gardait, de même.
                if (cmd.legs() != null) {
                    stream.resumeLegs(cmd.index(), GENERATION, cmd.legs());
                }
                animationSent.put(cmd.index(), AnimationLayers.NONE);
                // ADR-240 D3 : un corps neuf naît à plat, ou avec le champ qu'on lui rend ; les clients le reçoivent en entier.
                dev.axion.forge.net.AxionNetwork.deformationChanged(cmd.index());
            } else {
                stream.removeAssembly(cmd.index(), GENERATION);
                animationSent.remove(cmd.index());
            }
            driveSent.remove(cmd.index());
            pilotedSent.remove(cmd.index());
            authorSent.remove(cmd.index());
            parametersSent.remove(cmd.index());
            speedSent.remove(cmd.index());
            distanceScaleSent.forget(cmd.index());
            torquesSent.remove(cmd.index());
            trackTorquesSent.remove(cmd.index());
            thrustersSent.remove(cmd.index());
            surfacesSent.remove(cmd.index());
            envelopesSent.remove(cmd.index());
            motorsSent.forget(cmd.index());
            loadsSent.forget(cmd.index());
            waterSent.forget(cmd.index());
            propellersSent.forget(cmd.index());
            gimbalsSent.forget(cmd.index());
            retractsSent.forget(cmd.index());
            movingSurfacesSent.forget(cmd.index());
            legCommandsSent.forget(cmd.index());
            railsSent.forget(cmd.index());
            // Le natif oublie l'export d'une assembly retirée ; une assembly créée part sans.
            exporting.remove(cmd.index());
        }
        pending.addAll(later);
        animate(stream);
        // ADR-167 D9 : les contrôleurs lisent l'état du début du tick, avant que les entrées partent au natif.
        control(stream);
        drive(stream);
        pilots(stream);
        // Le gel d'abord : une impulsion du même tick pousse une assembly qu'on vient de rendre au moteur.
        freezes(stream);
        // ADR-211 D6 : les bornes avant les vitesses imposées du même tick, corps nés ce tick compris ; sinon une vitesse
        // imposée au-delà de l'ancienne borne y serait ramenée.
        speeds(stream);
        distanceScales(stream);
        velocities(stream);
        pairExclusions(stream);
        impulses(stream);
        moves(stream);
        jams(stream);
        damageScales(stream);
        births(stream);
        hits(stream);
        drives(stream);
        energy(stream);
        thrusters(stream);
        surfaces(stream);
        envelopes(stream);
        temperatures(stream);
        motors(stream);
        loads(stream);
        water(stream);
        retractions(stream);
        movingSurfaces(stream);
        legCommands(stream);
        rails(stream);
        wear(stream);
        weather(stream, tick);
        tune(stream, tick);
        export(stream);
        // ADR-246 : le niveau et la distance que le rendu a calculés pour le champ de déformation de chaque assembly.
        dev.axion.physics.DeformCommands.shared().drain(tick, stream, GENERATION);
        // ADR-173 D1 : au pas suivant, les sources liront l'entrée de celui-ci, véhicule endormi compris.
        ledger.forEachBody((index, assembly) -> assembly.inputStepped());
        return stream;
    }

    /**
     * Pousse au natif la vitesse maximale effective de chaque assembly dotée d'un corps (ADR-211 D1, D6), quand elle a
     * changé ou que son corps vient de naître, et l'annonce aux joueurs qui la suivent (D7). Elle se recompose à chaque
     * tick : la definition, le fichier de l'administrateur, les causes de l'API et le plafond de la dimension peuvent
     * chacun changer.
     */
    private void speeds(SimCommandStream stream) {
        dev.axion.lifecycle.AxionRuntime runtime = RuntimeAccess.get();
        if (runtime == null) {
            return;
        }
        Map<String, Double> file = runtime.vehicleSpeeds();
        ledger.forEachBody((index, assembly) -> {
            double cap = runtime.speedCaps().cap(assembly.level().dimension().location().toString()).metresPerSecond();
            float now = (float) assembly.speedLimit(file, cap).metresPerSecond();
            assembly.announceSpeedLimit(now);
            Float sent = speedSent.get(index);
            if (sent == null || sent != now) {
                stream.setSpeedLimit(index, GENERATION, now);
                speedSent.put(index, now);
            }
        });
    }

    /**
     * Pousse au natif l'échelle des distances propre de chaque assembly dotée d'un corps (A181, CAP-117), quand elle a
     * changé ou que son corps vient de naître, et l'annonce aux joueurs qui la suivent. Les dimensions où une assembly
     * porte une échelle plus grande que 1 sont retenues : leur relief part au natif (A178).
     */
    private void distanceScales(SimCommandStream stream) {
        dev.axion.lifecycle.AxionRuntime runtime = RuntimeAccess.get();
        Map<Integer, java.util.Optional<dev.axion.api.physics.DistanceScale>> wanted = new java.util.TreeMap<>();
        Set<String> scaled = new java.util.TreeSet<>();
        ledger.forEachBody((index, assembly) -> {
            java.util.Optional<dev.axion.api.physics.DistanceScale> own = assembly.ownDistanceScale();
            assembly.announceOwnDistanceScale(own);
            wanted.put(index, own);
            if (own.isPresent() && !own.get().isNone()) {
                scaled.add(assembly.level().dimension().location().toString());
            }
        });
        distanceScaleSent.encode(wanted, GENERATION, stream);
        if (runtime != null) {
            runtime.distanceScales().assemblyScaled(scaled);
        }
    }

    /**
     * Demande au natif l'état complet de chaque véhicule qu'un joueur conduit (ADR-168 D1, D4), tant que le serveur
     * permet la prédiction : sa correction en part à chaque tick. Le conducteur parti, l'export cesse.
     */
    private void export(SimCommandStream stream) {
        // ADR-171 D7 : l'ensemble du véhicule conduit est prédit avec lui ; l'état de chacun de ses membres part dans
        // la même correction.
        Set<Integer> members = new HashSet<>();
        if (predictionAllowed) {
            ledger.forEachBody((index, assembly) -> {
                if (assembly.correctedDriver() != null) {
                    for (AxionEntity member : ensembleMembers(assembly)) {
                        members.add(handleIndexOf(member));
                    }
                }
            });
        }
        ledger.forEachBody((index, assembly) -> {
            boolean wanted = predictionAllowed && (assembly.correctedDriver() != null || members.contains(index));
            if (wanted == exporting.contains(index)) {
                return;
            }
            stream.setStateExport(index, GENERATION, wanted);
            if (wanted) {
                exporting.add(index);
            } else {
                exporting.remove(index);
            }
        });
    }

    /** {@return le coût mesuré de chaque contrôleur appelé pendant la session, et son état (ADR-167 D10)} */
    public List<dev.axion.entity.ControllerRunner.Cost> controllerCosts() {
        return controllers.costs();
    }

    /**
     * Fait tourner les contrôleurs de chaque véhicule doté d'un corps (ADR-167 D9) : leurs modificateurs et leurs
     * écritures de variables s'appliquent à l'entité, le couple de chaque roue part au natif quand il a changé, leurs
     * forces sur les corps à chaque tick où il y en a (ADR-204 D7). Un véhicule dont on a retiré les contrôleurs repart
     * sans leurs sorties.
     */
    private void control(SimCommandStream stream) {
        ledger.forEachBody((index, assembly) -> {
            // ADR-216 D2 : la commande d'un contrôleur vaut son tick.
            assembly.controllerJoints(Map.of());
            assembly.controllerLegs(dev.axion.definition.LegCommands.Orders.NONE);
            List<dev.axion.definition.VehicleExtensions.Controller> attached = assembly.runnableControllers();
            // ADR-204 D2 : un propulseur lié à une source se commande ici, sur l'état du début du tick, comme un
            // contrôleur.
            if (assembly.commandsThrusters()) {
                dev.axion.entity.VehicleSnapshot sources = assembly.vehicleSnapshot();
                if (sources != null) {
                    thrusterCommands.put(index, assembly.thrusterCommands(sources::source));
                }
            }
            // ADR-214 D5 : le cyclique d'un rotor lié à une source se lit de même.
            if (assembly.commandsRotors()) {
                dev.axion.entity.VehicleSnapshot sources = assembly.vehicleSnapshot();
                rotorOrders.put(index, dev.axion.definition.Rotors.commanded(assembly.rotors(),
                        sources == null ? source -> 0.0 : sources::source));
            }
            // ADR-214 D4 : la commande d'une surface liée à une source se lit de même, avec ses facteurs d'instance.
            if (!assembly.surfaceNames().isEmpty()) {
                dev.axion.entity.VehicleSnapshot sources = assembly.vehicleSnapshot();
                float[] entries = assembly.surfaceEntries(
                        sources == null ? source -> 0.0 : sources::source, assembly.parameters());
                if (entries != null) {
                    surfaceEntries.put(index, entries);
                }
            }
            // ADR-214 D7 : la commande du brûleur d'une enveloppe se lit de même, avec son volume d'instance.
            if (!assembly.envelopeNames().isEmpty()) {
                dev.axion.entity.VehicleSnapshot sources = assembly.vehicleSnapshot();
                float[] entries = assembly.envelopeEntries(
                        sources == null ? source -> 0.0 : sources::source, assembly.parameters());
                if (entries != null) {
                    envelopeEntries.put(index, entries);
                }
            }
            if (attached.isEmpty() && !torquesSent.containsKey(index) && !trackTorquesSent.containsKey(index)) {
                dev.axion.entity.AssemblyParameters table = assembly.parameters();
                if (table != null) {
                    table.control(List.of());
                }
                assembly.controllerForces(List.of());
                return;
            }
            dev.axion.entity.VehicleSnapshot view = assembly.vehicleSnapshot();
            if (view == null) {
                return;
            }
            dev.axion.entity.ControllerRunner.Outcome outcome = controllers.run(attached, view,
                    assembly.declaredBodyNames(), assembly.jointTable(), assembly.legSpec(), assembly.trackNames());
            assembly.applyControl(outcome);
            // ADR-204 D7 : les forces valent le prochain pas, et s'oublient ; elles partent à chaque tick où il y en a.
            if (!outcome.forces().isEmpty()) {
                stream.setBodyForces(index, GENERATION, SimCommandStream.BodyForce.of(outcome.forces()));
            }
            assembly.controllerForces(outcome.forces());
            float[] torques = outcome.torques();
            float[] sent = torquesSent.get(index);
            boolean silent = sent == null && allZero(torques);
            if (!silent && (sent == null || !java.util.Arrays.equals(sent, torques))) {
                stream.setWheelTorques(index, GENERATION, torques);
            }
            if (allZero(torques)) {
                torquesSent.remove(index);
            } else {
                torquesSent.put(index, torques);
            }
            // ADR-217 D3 : le couple de chaque chenille vaut jusqu'à la suivante ; il ne part que s'il change.
            float[] trackTorques = outcome.trackTorques();
            float[] trackSent = trackTorquesSent.get(index);
            boolean trackSilent = trackSent == null && allZero(trackTorques);
            if (!trackSilent && (trackSent == null || !java.util.Arrays.equals(trackSent, trackTorques))) {
                stream.setTrackTorques(index, GENERATION, trackTorques);
            }
            if (allZero(trackTorques)) {
                trackTorquesSent.remove(index);
            } else {
                trackTorquesSent.put(index, trackTorques);
            }
        });
    }

    /**
     * Pousse au natif la commande de chaque propulseur lié à une source, quand elle a changé, et le niveau que Java tient
     * d'une assembly relue d'une sauvegarde ou dont le corps a été recréé (ADR-204 D3, D8) : {@code SET_THRUSTERS}, après
     * la création, avant son premier pas.
     */
    private void thrusters(SimCommandStream stream) {
        ledger.forEachBody((index, assembly) -> {
            float[] commands = thrusterCommands.remove(index);
            float[] sent = thrustersSent.get(index);
            boolean push = assembly.takeThrusterPush();
            if (commands == null) {
                commands = sent != null ? sent : new float[assembly.thrusterNames().size()];
            }
            if (commands.length == 0 || (!push && java.util.Arrays.equals(commands, sent))
                    || (!push && sent == null && allZero(commands))) {
                return;
            }
            stream.setThrusters(index, GENERATION, commands, push ? assembly.trackedThrusterLevels() : null);
            thrustersSent.put(index, commands);
        });
    }

    /**
     * Pousse au natif la commande et les facteurs d'instance de chaque surface à incidence quand ils ont changé
     * (ADR-214 D4, CAP-96) : {@code SET_SURFACES}, après la création, avant son premier pas. Les valeurs de la fiche (rien
     * de commandé, facteurs à 1) ne partent pas vers un corps neuf, qui naît avec elles.
     */
    private void surfaces(SimCommandStream stream) {
        ledger.forEachBody((index, assembly) -> {
            float[] entries = surfaceEntries.remove(index);
            if (entries == null) {
                return;
            }
            float[] sent = surfacesSent.get(index);
            if (java.util.Arrays.equals(entries, sent) || (sent == null && atRest(entries))) {
                return;
            }
            stream.setSurfaces(index, GENERATION, entries);
            surfacesSent.put(index, entries);
        });
    }

    /**
     * Pousse au natif la commande du brûleur et le volume de chaque enveloppe quand ils ont changé (ADR-214 D7) :
     * {@code SET_ENVELOPES}, après la création, avant son premier pas. Les valeurs de la fiche (brûleurs éteints,
     * volumes déclarés) ne partent pas vers un corps neuf, qui naît avec elles.
     */
    private void envelopes(SimCommandStream stream) {
        ledger.forEachBody((index, assembly) -> {
            float[] entries = envelopeEntries.remove(index);
            float[] sent = envelopesSent.get(index);
            if (entries == null || java.util.Arrays.equals(entries, sent)
                    || (sent == null && java.util.Arrays.equals(entries, assembly.envelopeRest()))) {
                return;
            }
            stream.setEnvelopes(index, GENERATION, entries);
            envelopesSent.put(index, entries);
        });
    }

    /**
     * Rend au natif, une fois, les températures qu'une sauvegarde a gardées (ADR-214 D6, D7) : {@code SET_TEMPERATURES},
     * après la création, avant le premier pas : un moteur et une montgolfière relus repartent chauds.
     */
    private void temperatures(SimCommandStream stream) {
        ledger.forEachBody((index, assembly) -> {
            float[][] kept = assembly.takeTemperaturePush();
            if (kept != null) {
                stream.setTemperatures(index, GENERATION, kept[0], kept[1]);
            }
        });
    }

    /** {@return vrai si chaque surface est sans commande et à ses facteurs de fiche} */
    private static boolean atRest(float[] entries) {
        for (int at = 0; at < entries.length; at += 3) {
            if (entries[at] != 0f || entries[at + 1] != 1f || entries[at + 2] != 1f) {
                return false;
            }
        }
        return true;
    }

    /**
     * Calcule les charges portées de chaque assembly et pousse au natif la liste qui a changé (ADR-217 D7) :
     * {@code SET_LOADS}. Une charge pèse sur le corps qui porte son node ; le natif en recompose masse, centre de masse et
     * inertie, et la suspension s'enfonce (D8).
     */
    private void loads(SimCommandStream stream) {
        ledger.forEachBody((index, assembly) -> {
            List<SimCommandStream.Load> loads = assembly.loadEntries(source -> {
                if (loadSourcesIgnored.add(assembly.definitionId() + ' ' + source)) {
                    LOGGER.warn("AXION : {} — la source « {} » d'une charge ne se lit pas ou n'est pas finie ; le niveau"
                            + " précédent tient", assembly.definitionId(), source);
                }
            });
            if (loads == null) {
                return;
            }
            loadsSent.encode(Map.of(index, loads), GENERATION, stream);
        });
    }

    /**
     * Pousse au natif le bloc {@code water} de chaque assembly qui en déclare un, quand il a changé (ADR-213 D2) :
     * {@code SET_WATER}, après la création d'un corps et à chaque réglage de sa traînée ou de son amortissement.
     */
    private void water(SimCommandStream stream) {
        ledger.forEachBody((index, assembly) -> {
            dev.axion.definition.Water.Wire wire = assembly.waterWire();
            if (wire != null) {
                waterSent.encode(Map.of(index, wire), GENERATION, stream);
            }
            // ADR-213 D4 : l'hélice des propulseurs, à la création du corps.
            propellersSent.encode(Map.of(index, assembly.propellers()), GENERATION, stream);
            // ADR-213 D5 : la poussée vectorielle des propulseurs, de même.
            gimbalsSent.encode(Map.of(index, assembly.gimbals()), GENERATION, stream);
            // ADR-214 D5 : le rotor, avec la commande de ses cycliques à source quand il en a.
            List<dev.axion.definition.Rotors.Rotor> rotors = rotorOrders.remove(index);
            propellersSent.encodeRotors(Map.of(index, rotors != null ? rotors : assembly.rotors()), GENERATION, stream);
        });
    }

    /**
     * Pousse au natif l'escamotage des roues de chaque assembly à la création de son corps, puis ce que la source de chaque
     * roue demande quand cela change (CAP-100, ADR-228) : {@code SET_WHEEL_RETRACTS} et {@code SET_RETRACTIONS}, qui rend
     * aussi la position gardée par une sauvegarde ou par le corps précédent. Après les contrôleurs, comme les moteurs de
     * joints : une variable qu'un contrôleur écrit range la roue au même tick.
     */
    private void retractions(SimCommandStream stream) {
        ledger.forEachBody((index, assembly) -> {
            retractsSent.geometry(stream, index, GENERATION, assembly.retracts());
            float[] orders = assembly.retractionOrders(retractsSent.last(index), () -> assembly.sources(), source -> {
                if (retractSourcesIgnored.add(assembly.definitionId() + ' ' + source)) {
                    LOGGER.warn("AXION : {} — la source « {} » d'une roue escamotable ne se lit pas ou n'est pas finie ; la"
                            + " commande précédente tient", assembly.definitionId(), source);
                }
            });
            if (orders.length > 0) {
                retractsSent.commands(stream, index, GENERATION, orders, assembly.takeRetractionPush());
            }
        });
    }

    /**
     * Lit la commande de chaque surface mobile à sa source et pousse au natif celles qui ont changé (ADR-216 D6) :
     * {@code SET_MOVING_SURFACES}. Le natif réveille ce qui touche une surface dont la commande change.
     */
    private void movingSurfaces(SimCommandStream stream) {
        ledger.forEachBody((index, assembly) -> {
            float[] commands = assembly.surfaceCommands(source -> {
                if (movingSurfaceSourcesIgnored.add(assembly.definitionId() + ' ' + source)) {
                    LOGGER.warn("AXION : {} — la source « {} » d'une surface mobile ne se lit pas ou n'est pas finie ;"
                            + " la commande précédente tient", assembly.definitionId(), source);
                }
            });
            movingSurfacesSent.send(stream, index, GENERATION, commands);
        });
    }

    /**
     * Calcule la commande des pattes de chaque marcheur — les demandes des contrôleurs de ce tick, puis les sources de la
     * definition — et pousse au natif celles qui ont changé (ADR-219 D9) : {@code SET_LEG_COMMAND}.
     */
    private void legCommands(SimCommandStream stream) {
        ledger.forEachBody((index, assembly) -> {
            if (!assembly.legSpec().declared()) {
                return;
            }
            dev.axion.definition.LegCommands.Command command = assembly.serverLegCommand(legCommandsSent.last(index),
                    source -> {
                        if (legSourcesIgnored.add(assembly.definitionId() + ' ' + source)) {
                            LOGGER.warn("AXION : {} — la source « {} » de la commande des pattes ne se lit pas ou n'est pas"
                                    + " finie ; la valeur précédente tient", assembly.definitionId(), source);
                        }
                    });
            legCommandsSent.send(stream, index, GENERATION, command);
        });
    }

    /**
     * Calcule la consigne de chaque moteur de joint commandé — contrôleur, API, source, definition (ADR-216 D2) — et
     * pousse au natif celles qui ont changé (D3) : {@code SET_JOINT_MOTORS}. Le premier envoi à un corps les porte
     * toutes, avec la position que la sauvegarde ou le corps précédent leur a laissée.
     */
    private void motors(SimCommandStream stream) {
        if (!joints) {
            return;
        }
        ledger.forEachBody((index, assembly) -> {
            List<dev.axion.definition.JointMotors.Motor> motors = assembly.commandedMotors();
            if (motors.isEmpty()) {
                assembly.appliedJointOrders(new dev.axion.definition.JointMotors.Order[0]);
                return;
            }
            dev.axion.definition.JointMotors.Order[] orders = dev.axion.definition.JointMotors.orders(motors,
                    motorsSent.last(index), AxionEntity.parameterReader(assembly.parameters()),
                    assembly.heldJointCommands(), assembly.controllerJoints(), () -> assembly.sources(), source -> {
                        if (motorSourcesIgnored.add(assembly.definitionId() + ' ' + source)) {
                            LOGGER.warn("AXION : {} — la source « {} » d'un moteur de joint ne se lit pas ou n'est pas"
                                    + " finie ; la consigne précédente tient", assembly.definitionId(), source);
                        }
                    });
            motorsSent.send(stream, index, GENERATION, orders, assembly::jointMotorPosition);
            assembly.appliedJointOrders(orders);
        });
    }

    /**
     * Pose au natif les voies de modèle d'un corps neuf, puis leurs commandes quand elles changent (ADR-218 D2, D6) :
     * {@code SET_RAIL_TRACK}. Les commandes sont annoncées aux clients, dont le monde prédit pose les mêmes voies.
     */
    private void rails(SimCommandStream stream) {
        ledger.forEachBody((index, assembly) -> {
            dev.axion.definition.ModelRails rails = assembly.modelRails();
            if (rails.isEmpty()) {
                return;
            }
            int[] controls = assembly.railControls(source -> {
                if (railFaults.add(assembly.definitionId() + ' ' + source)) {
                    LOGGER.warn("AXION : {} — la source « {} » d'une section ou d'un aiguillage ne se lit pas :"
                            + " il est arrêté, ou sur sa première branche", assembly.definitionId(), source);
                }
            });
            railsSent.send(stream, DimensionId.of(assembly.level().dimension().location().toString()), index, GENERATION,
                    rails, assembly::railGeometry, controls, track -> {
                        if (railFaults.add(assembly.definitionId() + ' ' + track.name())) {
                            LOGGER.warn("AXION : {} — la voie « {} » n'a pas tous ses points sur un même corps de"
                                    + " l'asset : elle n'est pas posée", assembly.definitionId(), track.name());
                        }
                    });
        });
    }

    private static boolean allZero(float[] values) {
        for (float value : values) {
            if (value != 0f) {
                return false;
            }
        }
        return true;
    }

    /**
     * Envoie les téléportations (ADR-183 D2) aux corps qui existent ; une assembly sans corps a déjà sa pose. Chaque membre de
     * l'ensemble a laissé ce qu'il portait en arrivant ({@code AxionEntity.arrive}) ; ce qui s'est posé sur lui depuis, à
     * l'arrivée, y reste.
     */
    private void moves(SimCommandStream stream) {
        ledger.forEachBody((index, assembly) -> {
            AxionEntity.Move move = assembly.takeMove();
            if (move == null) {
                return;
            }
            stream.moveAssembly(index, GENERATION, move.position(), move.rotation(), move.reset());
        });
    }

    /**
     * Envoie les coups que les assemblies ont reçus (R-705) : un impact ponctuel, ou une explosion que le natif échantillonne
     * sur l'enveloppe (13.2).
     */
    /**
     * Ce que chaque assembly reçoit une fois son corps né (ADR-241) : le champ et l'état de dommage de sa sauvegarde, rendus au
     * natif d'abord ; l'état de départ de sa definition — la santé de ses parts, puis ses impacts — si elle naît ici (CAP-129).
     * Avant les coups du tick : un coup n'arrive jamais sur un état que la sauvegarde n'a pas encore rendu.
     */
    private void births(SimCommandStream stream) {
        ledger.forEachBody((index, assembly) -> {
            assembly.restoreFieldIfDue();
            assembly.takeInitialState().ifPresent(start -> {
                java.util.List<String> names = assembly.damagePartNames();
                start.health().forEach((part, fraction) -> {
                    int rank = names.indexOf(part);
                    if (rank >= 0) {
                        stream.setPartHealth(index, GENERATION, rank, false, fraction);
                    }
                });
                Quaternionf turn = assembly.bodyRotation();
                for (dev.axion.definition.InitialState.Impact impact : start.impacts()) {
                    org.joml.Vector3f point = turn.transform(new org.joml.Vector3f((float) impact.point()[0],
                            (float) impact.point()[1], (float) impact.point()[2]));
                    org.joml.Vector3f normal = turn.transform(new org.joml.Vector3f(impact.normal()[0],
                            impact.normal()[1], impact.normal()[2]));
                    stream.externalImpact(index, GENERATION,
                            new double[] {assembly.getX() + point.x, assembly.getY() + point.y, assembly.getZ() + point.z},
                            new float[] {normal.x, normal.y, normal.z}, impact.energy(), 0f, 0f,
                            dev.axion.definition.DamageSources.NO_SOURCE, ORIGIN_API, dev.axion.definition.DamageSources.BLUNT,
                            0);
                }
            });
        });
    }

    /** L'origine « API » d'un impact (ADR-236 D9), dans l'ordre d'{@code ImpactOrigin}. */
    private static final int ORIGIN_API = 4;

    private void hits(SimCommandStream stream) {
        ledger.forEachBody((index, assembly) -> {
            for (DamageIntake.Hit taken : assembly.takeHits()) {
                // ADR-243 D2 : les écouteurs jugent le coup avant qu'il parte ; refusé, il ne part pas, et son ticket le dit.
                DamageIntake.Hit hit = DamageHub.judge(assembly, taken);
                if (hit == null) {
                    continue;
                }
                if (hit.explosion()) {
                    long dimension = DimensionId.of(assembly.level().dimension().location().toString());
                    stream.queueExplosion(dimension, hit.point(), hit.energy(), hit.diameter(), hit.author(),
                            hit.sourceId());
                } else {
                    stream.externalImpact(index, GENERATION, hit.point(), hit.normal(), hit.energy(), hit.area(),
                            hit.mass(), hit.sourceId(), hit.origin(), hit.flags(), hit.author());
                }
                if (hit.ticket() != null) {
                    tracked.computeIfAbsent(assembly, key -> new ArrayList<>()).add(hit);
                }
            }
            // ADR-243 D6 : la santé que l'API a voulu poser.
            for (float[] request : assembly.takePartHealth()) {
                stream.setPartHealth(index, GENERATION, (int) request[0], false, request[1]);
            }
            // ADR-243 D3 : le jugement des écouteurs sur les chocs physiques de ce tick.
            float gate = DamageHub.physicalFactor(assembly);
            if (gate < 1f) {
                stream.setDamageGate(index, GENERATION, gate);
            }
        });
    }

    /** Ce que le natif sait des multiplicateurs de dégâts de chaque dimension (ADR-243 D4). */
    private final dev.axion.damage.DamageScales.Sent damageScalesSent = new dev.axion.damage.DamageScales.Sent();

    /**
     * Pousse au natif les multiplicateurs de dégâts de chaque dimension où une assembly a un corps, quand ils ont changé : la
     * configuration et le fichier de l'administrateur peuvent changer à tout moment, et une dimension neuve part du réglage
     * neutre du natif.
     */
    private void damageScales(SimCommandStream stream) {
        dev.axion.lifecycle.AxionRuntime runtime = RuntimeAccess.get();
        if (runtime == null) {
            return;
        }
        DamageHub.configure(runtime);
        Set<String> dimensions = new java.util.TreeSet<>();
        ledger.forEachBody((index, assembly) -> dimensions.add(assembly.level().dimension().location().toString()));
        for (String dimension : dimensions) {
            dev.axion.damage.DamageScales scales = runtime.damageScales(dimension);
            if (damageScalesSent.changed(DimensionId.of(dimension), scales)) {
                stream.setDamageScales(DimensionId.of(dimension), scales.deform(), scales.health(), scales.tear());
            }
        }
    }

    /** Les coups d'un ticket d'API que le natif répartit ce tick, par assembly, résolus à la fin du tick (ADR-243 D5). */
    private final Map<AxionEntity, List<DamageIntake.Hit>> tracked = new LinkedHashMap<>();

    /** Ce que les transferts du tick précédent ont fait naître comme impacts, par assembly : ils ne se retransmettent pas. */
    private final Map<AxionEntity, Integer> transferred = new java.util.HashMap<>();
    private long transferredTick = -2;

    /** L'origine « appel de l'API » d'{@code ImpactOrigin} et la nature « contondant » : celles des impacts transférés. */
    private static final int TRANSFER_ORIGIN = 4;
    private static final int TRANSFER_FLAGS = 2;

    /**
     * Fait passer l'énergie des impacts du tick par les attaches ({@code transfer.damage}, ADR-243 D11) : chaque assembly
     * atteinte reçoit un impact de l'énergie qui lui arrive, au socket de l'attache, au nom du même auteur. Les impacts que ces
     * transferts ont fait naître au tick d'avant se reconnaissent à leur origine et à leur nature, et ne se retransmettent pas :
     * l'énergie ne tourne pas dans une boucle d'attaches.
     */
    private void transferDamage(long tick, dev.axion.physics.ImpactReport.Section impacts) {
        Map<AxionEntity, Integer> echo = tick == transferredTick + 1 ? new java.util.HashMap<>(transferred)
                : new java.util.HashMap<>();
        transferred.clear();
        transferredTick = tick;
        AttachmentRuntime attachments = AttachmentRuntime.current();
        dev.axion.lifecycle.AxionRuntime runtime = RuntimeAccess.get();
        if (attachments == null || runtime == null || impacts.reports().isEmpty()) {
            return;
        }
        Map<AxionEntity, net.minecraft.world.phys.Vec3> arrival = new java.util.HashMap<>();
        dev.axion.damage.DamageTransfers<AxionEntity> walker = new dev.axion.damage.DamageTransfers<>(from -> {
            List<dev.axion.damage.DamageTransfers.Edge<AxionEntity>> edges = new ArrayList<>();
            for (AttachmentRuntime.DamageTransfer transfer : attachments.damageTransfers(from)) {
                arrival.putIfAbsent(transfer.to(), transfer.at());
                edges.add(new dev.axion.damage.DamageTransfers.Edge<>(transfer.to(), transfer.fraction()));
            }
            return edges;
        }, attachments.maxChain(), runtime.outcome().config().getFloat("damage.min_impact_energy"));
        for (dev.axion.physics.ImpactReport impact : impacts.reports()) {
            AxionEntity entity = impact.handleGeneration() == GENERATION ? ledger.entity(impact.handleIndex()) : null;
            if (entity == null || entity.isRemoved() || !(impact.energy() > 0.0)) {
                continue;
            }
            if (impact.source() == TRANSFER_ORIGIN && impact.flags() == TRANSFER_FLAGS) {
                int left = echo.getOrDefault(entity, 0);
                if (left > 0) {
                    echo.put(entity, left - 1);
                    continue;
                }
            }
            for (dev.axion.damage.DamageTransfers.Delivery<AxionEntity> delivery
                    : walker.propagate(entity, impact.energy())) {
                net.minecraft.world.phys.Vec3 at = arrival.getOrDefault(delivery.to(), delivery.to().position());
                net.minecraft.world.phys.Vec3 toward = entity.position().subtract(at);
                net.minecraft.world.phys.Vec3 normal = toward.lengthSqr() < 1.0e-12
                        ? new net.minecraft.world.phys.Vec3(0.0, 1.0, 0.0) : toward.normalize();
                delivery.to().queueHit(new DamageIntake.Hit(false, new double[] {at.x, at.y, at.z},
                        new float[] {(float) normal.x, (float) normal.y, (float) normal.z}, (float) delivery.energy(), 0f,
                        SimCommandStream.NO_SOURCE, TRANSFER_ORIGIN, TRANSFER_FLAGS, impact.author(),
                        "axion:attachment"));
                transferred.merge(delivery.to(), 1, Integer::sum);
            }
        }
    }

    @Override
    public boolean hasPendingDamage() {
        return !tracked.isEmpty();
    }

    /** Envoie les joints qu'une étape de part grippe (ADR-236 D12) aux corps qui existent, une fois chacun. */
    private void jams(SimCommandStream stream) {
        ledger.forEachBody((index, assembly) -> {
            for (AxionEntity.Jam jam : assembly.takeJams()) {
                stream.jamJoint(index, GENERATION, jam.joint(), jam.misalignment());
                assembly.commandMisalignment(jam.joint(), jam.misalignment());
            }
        });
    }

    /** Envoie les gels (ADR-183 D3) aux corps qui existent : à chaque changement, et à chaque corps recréé. */
    private void freezes(SimCommandStream stream) {
        ledger.forEachBody((index, assembly) -> {
            if (assembly.takeFrozenPush()) {
                stream.setFrozen(index, GENERATION, assembly.isFrozen());
            }
            // ADR-218 D10 : poser sur la voie, ou dérailler, comme l'API l'a demandé.
            switch (assembly.takeRailRequest()) {
                case 1 -> stream.placeOnRail(index, GENERATION);
                case 2 -> stream.derail(index, GENERATION);
                default -> { }
            }
            // ADR-218 D6 : l'inverseur d'une rame relue, une fois ses bogies nés.
            if (assembly.takeRailReverse()) {
                stream.setRailReverse(index, GENERATION, true);
            }
        });
    }

    /** Envoie les poses où mener les assemblies figées (ADR-183 D4) aux corps qui existent. */
    private void drives(SimCommandStream stream) {
        ledger.forEachBody((index, assembly) -> {
            AxionEntity.Move drive = assembly.takeDrive();
            if (drive != null) {
                stream.setKinematic(index, GENERATION, drive.position(), drive.rotation());
            }
            // ADR-204 D7 : un corps nommé, après le corps racine qui mène tout ; il arrive à sa propre pose.
            assembly.takeBodyDrives().forEach((body, move) ->
                    stream.setKinematic(index, GENERATION, body, move.position(), move.rotation()));
        });
    }

    /**
     * Envoie les vitesses que les mods imposent (ADR-211 D10, CAP-114) aux corps qui existent, avant les impulsions du
     * même tick, qui s'y ajoutent ; une assembly sans corps garde la sienne.
     */
    private void velocities(SimCommandStream stream) {
        ledger.forEachBody((index, assembly) -> {
            float[][] imposed = assembly.takeImposedVelocity();
            if (imposed != null) {
                stream.setAssemblyVelocity(index, GENERATION, imposed[0], imposed[1]);
            }
        });
    }

    /**
     * Envoie les écarts de collision que l'API a demandés (ADR-214 D10, CAP-98) dès que les deux assemblies ont un
     * corps ; les autres attendent.
     */
    private void pairExclusions(SimCommandStream stream) {
        ledger.forEachBody((index, assembly) -> {
            for (AxionEntity.PairExclusionRequest request : assembly.takePairExclusions(
                    partner -> ledger.hasBody(handleIndexOf(partner)))) {
                dev.axion.api.attach.Release release = request.release();
                stream.setPairExclusion(index, GENERATION, handleIndexOf(request.partner()), GENERATION,
                        (float) release.margin(), release.clearTicks(), release.maxTicks());
            }
        });
    }

    /**
     * Envoie les impulsions des mods (CAP-11) à chaque corps qui existe ; les autres assemblies les gardent. Les forces
     * et les couples valent ce tick (ADR-183 D1) : sans corps, ils se perdent.
     */
    private void impulses(SimCommandStream stream) {
        ledger.forEachBody((index, assembly) -> {
            for (AxionEntity.Push impulse : assembly.takeImpulses()) {
                stream.impulse(index, GENERATION, impulse.body(), impulse.vector(), impulse.local());
            }
            for (AxionEntity.Push push : assembly.takePushes()) {
                if (push.torque()) {
                    stream.torque(index, GENERATION, push.body(), push.vector());
                } else {
                    stream.force(index, GENERATION, push.body(), push.vector(), push.local());
                }
            }
        });
    }

    /**
     * Pousse au natif l'énergie que Java tient d'une assembly relue d'une sauvegarde, ou dont le corps a été recréé
     * (ADR-176 D3) : {@code SET_ENERGY}, après la création, avant son premier pas ; il ne réveille pas.
     */
    private void energy(SimCommandStream stream) {
        ledger.forEachBody((index, assembly) -> {
            if (assembly.takeEnergyPush()) {
                stream.setEnergy(index, GENERATION, assembly.energyAmounts());
            }
        });
    }

    /**
     * Pousse au natif l'usure des pneus que Java tient d'une assembly relue d'une sauvegarde, ou dont le corps a été
     * recréé (ADR-176 D4) : un {@code SET_WEAR} par roue, après la création, avant son premier pas ; il ne réveille pas.
     */
    private void wear(SimCommandStream stream) {
        ledger.forEachBody((index, assembly) -> {
            if (assembly.takeWearPush()) {
                for (int wheel = 0; wheel < assembly.wheelNodes().size(); wheel++) {
                    stream.setWear(index, GENERATION, wheel, assembly.wheelWear(wheel));
                }
            }
        });
    }

    /**
     * Le mouillé de chaque véhicule suit la pluie qu'il reçoit, lue toutes les {@value #WET_PERIOD} ticks (ADR-176 D5), et part au
     * natif quand il change ou que son corps est recréé : {@code SET_WET}, qui ne réveille pas.
     */
    private void weather(SimCommandStream stream, long tick) {
        boolean read = tick % WET_PERIOD == 0;
        ledger.forEachBody((index, assembly) -> {
            if (assembly.wheelNodes().isEmpty()) {
                return;
            }
            if (read) {
                assembly.stepWetness(WET_PERIOD / 20.0, wetRiseSeconds, wetDrySeconds);
            }
            if (assembly.takeWetPush()) {
                stream.setWet(index, GENERATION, (float) assembly.wetness());
            }
        });
    }

    /**
     * Pousse au natif les paramètres réglés de chaque assembly dotée d'un corps, quand ils ont changé (ADR-167 D6) :
     * le natif les garde d'un tick à l'autre, et repart de sa base à chaque création. Une assembly à sa base n'envoie
     * rien à sa création. La liste posée se date du tick où elle prend effet, pour les snapshots (D8).
     */
    private void tune(SimCommandStream stream, long tick) {
        ledger.forEachBody((index, assembly) -> {
            dev.axion.entity.AssemblyParameters table = assembly.parameters();
            if (table == null) {
                return;
            }
            ParametersSent sent = parametersSent.get(index);
            boolean posed = sent == null || sent.table() != table || sent.version() != table.version()
                    || sent.controllers() != assembly.controllersVersion();
            boolean changed = sent == null ? table.tuned() : posed || sent.controlVersion() != table.controlVersion();
            if (changed) {
                stream.setParameters(index, GENERATION, table.fields(SimCommandStream.PARAMETER_FIELDS),
                        table.gearTable());
            }
            // Les sorties des contrôleurs ne partent pas aux joueurs (D9) : seule la liste posée se date.
            if (sent == null ? !table.modifiers().isEmpty() || assembly.controllersVersion() != 0 : posed) {
                assembly.parametersInEffect(tick);
            }
            parametersSent.put(index, new ParametersSent(table, table.version(), table.controlVersion(),
                    assembly.controllersVersion()));
        });
    }

    /**
     * Pousse au natif l'entrée du siège {@code driver} de chaque véhicule, quand elle a changé (ADR-159 D8) : le
     * natif la garde d'un tick à l'autre. Une definition sans siège {@code driver} n'envoie rien : son véhicule
     * reste sans conducteur, frein de stationnement serré (Q3).
     */
    private void drive(SimCommandStream stream) {
        ledger.forEachBody((index, assembly) -> {
            AxionEntity.DriverInput now = assembly.driverInput();
            if (now == null || now.equals(driveSent.getOrDefault(index, AxionEntity.DriverInput.ABSENT))) {
                return;
            }
            stream.setVehicleInput(index, GENERATION, now.input(), now.present());
            driveSent.put(index, now);
        });
    }

    /**
     * Dit au natif, à chaque changement, si un joueur tient le siège {@code driver} d'une assembly (ADR-192 D5) :
     * au palier {@code SAFE}, elles seules restent simulées. Un corps créé part sans pilote.
     */
    private void pilots(SimCommandStream stream) {
        ledger.forEachBody((index, assembly) -> {
            boolean now = assembly.pilotedByPlayer();
            if (now ? pilotedSent.add(index) : pilotedSent.remove(index)) {
                stream.setPiloted(index, GENERATION, now);
            }
            // ADR-235 D8 : joueur ou mob, qui tient le siège est l'auteur des chocs que l'engin porte.
            Entity driver = assembly.driverEntity();
            int author = driver == null ? 0 : driver.getId();
            if (author != authorSent.getOrDefault(index, 0)) {
                stream.setImpactAuthor(index, GENERATION, author);
                authorSent.put(index, author);
            }
        });
    }

    /**
     * Pousse au natif ce qui a changé dans l'animation de chaque assembly dotée d'un corps (ADR-155) : les
     * commandes que le client rejoue aussi, si bien que les deux natifs les reçoivent identiques (R-1430).
     */
    private void animate(SimCommandStream stream) {
        ledger.forEachBody((index, assembly) -> {
            AnimationLayers sent = animationSent.get(index);
            AnimationLayers state = assembly.animation().state();
            if (sent == null || sent == state) {
                return;
            }
            for (AnimationLayers.Change change : state.changesFrom(sent)) {
                stream.animateAssembly(index, GENERATION, change.tick(), change.action(), change.layer(),
                        change.clip(), change.weight(), change.fade(), change.speed(), change.origin(),
                        change.mask().isEmpty() ? NO_MASK
                                : change.mask().stream().mapToInt(Integer::intValue).toArray());
            }
            animationSent.put(index, state);
        });
    }

    /**
     * Relie à leur definition rechargée les assemblies vivantes dont elle a changé (ADR-175 D5) : au plus
     * {@code content.rebind_per_tick} par tick, par index de handle croissant, les autres au tick suivant. Chacune garde son
     * état, rapproché de la nouvelle definition par nom ; son corps natif est retiré, et recréé au tick suivant par la
     * réconciliation — la frontière applique les créations d'un flux avant ses retraits, la sienne attend donc ce retrait.
     */
    private void rebind() {
        List<AxionEntity> due = new ArrayList<>();
        ledger.forEachBody((index, entity) -> {
            if (due.size() < rebindPerTick && entity.needsRebind()) {
                due.add(entity);
            }
        });
        if (due.isEmpty()) {
            return;
        }
        long start = System.nanoTime();
        for (AxionEntity assembly : due) {
            assembly.rebind();
            releaseBody(assembly, false, false);
            LOGGER.info("AXION : assembly {} reliée à la definition rechargée {}", assembly.getUUID(),
                    assembly.definitionId());
        }
        EntityMetrics.GLOBAL.rebound(due.size(), System.nanoTime() - start);
    }

    /**
     * Retire le corps natif d'une assembly : sortie du monde ({@code removed}) ou simple fin de suivi, ou reliure
     * (ADR-175 D5) ; ses attaches le suivent.
     *
     * @return vrai si elle avait un corps
     */
    private boolean releaseBody(AxionEntity assembly, boolean removed, boolean untracked) {
        int index = handleIndexOf(assembly);
        boolean detached = ledger.detach(index, assembly, removed);
        EntityMetrics.GLOBAL.bodies(ledger.bodies());
        if (!detached) {
            return false;
        }
        implausibleBounds.remove(index);
        speeds.remove(index);
        rootNodes.remove(index);
        pending.add(new Pending(false, index, 0L, null, null, 0L, null, false, false, List.of(), null));
        // Son corps natif part, et ses attaches avec lui (REMOVE_ASSEMBLY) : sans être détruite, elle les retrouve
        // quand on la suit de nouveau et que le natif l'a recréée (ADR-171, 8e). Son état aussi (ADR-153 D3).
        if (!removed) {
            assembly.keepStateForNextBody();
            if (untracked) {
                assembly.keepFieldForNextBody();
            }
            assembly.carrySensors();
        }
        assembly.forgetSimulation();
        AttachmentRuntime attachments = AttachmentRuntime.current();
        if (attachments != null) {
            attachments.bodyRemoved(assembly, untracked);
        }
        return true;
    }

    /**
     * Rend un corps aux assemblies cachées que le monde suit de nouveau, sans qu'aucune entrée
     * ne l'ait signalé. Le monde suit une entité tant que {@code getEntity} la trouve : ce
     * dernier ne lit que les entités suivies, que le suivi ajoute et que sa fin retire (bytecode
     * lu). Les commandes de retrait, mises en file à la sortie, partent avant ces créations.
     */
    private void reconcile() {
        List<Map.Entry<Integer, AxionEntity>> returning = ledger.reconcile(new BodyLedger.Probe<>() {
            @Override
            public boolean removed(AxionEntity entity) {
                return entity.isRemoved();
            }

            @Override
            public boolean tracked(int index, AxionEntity entity) {
                return entity.level().getEntity(index) == entity;
            }
        });
        for (Map.Entry<Integer, AxionEntity> entry : returning) {
            AxionEntity assembly = entry.getValue();
            if (createBody(assembly, assembly.level())) {
                LOGGER.debug("AXION : assembly {} suivie de nouveau sans entrée, corps recréé", assembly.getUUID());
            }
        }
    }

    /**
     * L'état complet de chaque véhicule exporté (ADR-168 D4) : la correction de son conducteur, à chaque tick où il a
     * avancé. Endormi, il ne change plus, mais son conducteur attend encore de lui l'acquittement de ses entrées : une
     * correction par seconde ({@link AxionEntity#SLEEPING_CORRECTION_TICKS}, précision 6e).
     */
    @Override
    public void applyAssemblyStates(long tick, List<AssemblyStateReport> exported) {
        AuthoritativeThread.require();
        Map<Integer, byte[]> states = new HashMap<>();
        for (AssemblyStateReport report : exported) {
            if (report.handleGeneration() == GENERATION) {
                states.put(report.handleIndex(), report.state());
            }
        }
        for (AssemblyStateReport report : exported) {
            if (report.handleGeneration() != GENERATION) {
                continue;
            }
            AxionEntity assembly = ledger.entity(report.handleIndex());
            if (assembly == null) {
                continue;
            }
            ServerPlayer driver = assembly.correctedDriver();
            if (driver != null && heldFrozen(assembly)) {
                // ADR-183 D3 : figé, il ne se prédit pas ; son conducteur le sait et suit les snapshots.
                CorrectionMessage release = assembly.releaseCorrection(tick,
                        new CorrectionMessage.State(report.handleIndex(), report.state()));
                if (release != null) {
                    corrections.accept(driver, release.encode());
                }
                continue;
            }
            if (!advanced.contains(report.handleIndex()) && !assembly.sleepingCorrectionDue(tick)) {
                continue;
            }
            if (driver != null) {
                // Le véhicule d'abord, puis chaque membre de son ensemble dont l'état est là (ADR-168 D7, ADR-171 D7).
                List<CorrectionMessage.State> correction = new ArrayList<>();
                correction.add(new CorrectionMessage.State(report.handleIndex(), report.state()));
                for (AxionEntity member : ensembleMembers(assembly)) {
                    byte[] state = states.get(handleIndexOf(member));
                    if (state != null) {
                        correction.add(new CorrectionMessage.State(handleIndexOf(member), state));
                    }
                }
                corrections.accept(driver, assembly.correction(tick, correction).encode());
            }
        }
    }

    /** {@return vrai si le véhicule, ou une assembly de son ensemble, est figé} */
    private boolean heldFrozen(AxionEntity vehicle) {
        return vehicle.isFrozen() || ensembleMembers(vehicle).stream().anyMatch(AxionEntity::isFrozen);
    }

    /**
     * {@return les autres membres de l'ensemble d'une assembly (ADR-171 D7) : celles que des attaches lui relient, de
     * proche en proche, dotées d'un corps, en ordre d'identifiant ; vide sans attache}
     */
    private List<AxionEntity> ensembleMembers(AxionEntity assembly) {
        AttachmentRuntime attachments = AttachmentRuntime.current();
        if (attachments == null || !(assembly.level() instanceof net.minecraft.server.level.ServerLevel level)) {
            return List.of();
        }
        List<AxionEntity> members = new ArrayList<>();
        for (java.util.UUID uuid : attachments.ensemble(assembly)) {
            if (!uuid.equals(assembly.getUUID()) && level.getEntity(uuid) instanceof AxionEntity member
                    && ledger.hasBody(handleIndexOf(member))) {
                members.add(member);
            }
        }
        members.sort(java.util.Comparator.comparingInt(AssemblyRuntime::handleIndexOf));
        return members;
    }

    @Override
    public void applyThrusters(long tick, List<dev.axion.physics.ThrusterReport> thrusters) {
        AuthoritativeThread.require();
        // ADR-204 D3 : comme les roues, retenu sur l'entité ; un véhicule endormi garde le dernier état.
        for (dev.axion.physics.ThrusterReport thruster : thrusters) {
            AxionEntity entity = thruster.handleGeneration() == GENERATION ? ledger.entity(thruster.handleIndex()) : null;
            if (entity != null) {
                entity.setThrusterState(thruster.index(), thruster.thrust(), thruster.level(), thruster.rpm());
            }
        }
    }

    @Override
    public void applyBogies(long tick, List<dev.axion.physics.BogieReport> bogies) {
        AuthoritativeThread.require();
        // ADR-218 D10 : retenu sur l'entité, comme les propulseurs.
        for (dev.axion.physics.BogieReport bogie : bogies) {
            AxionEntity entity = bogie.handleGeneration() == GENERATION ? ledger.entity(bogie.handleIndex()) : null;
            if (entity != null) {
                RailEvents.tell(entity, entity.setBogieState(bogie), bogie);
            }
        }
    }

    @Override
    public void applyTracks(long tick, List<dev.axion.physics.TrackReport> tracks) {
        AuthoritativeThread.require();
        // ADR-217 D6 : retenu sur l'entité, comme les bogies.
        for (dev.axion.physics.TrackReport track : tracks) {
            AxionEntity entity = track.handleGeneration() == GENERATION ? ledger.entity(track.handleIndex()) : null;
            if (entity != null) {
                entity.setTrackState(track);
            }
        }
    }

    @Override
    public void applySurfaces(long tick, List<dev.axion.physics.SurfaceReport> surfaces) {
        AuthoritativeThread.require();
        // ADR-214 D4 : retenu sur l'entité, comme les bogies.
        for (dev.axion.physics.SurfaceReport surface : surfaces) {
            AxionEntity entity = surface.handleGeneration() == GENERATION ? ledger.entity(surface.handleIndex()) : null;
            if (entity != null) {
                entity.setSurfaceState(surface);
            }
        }
    }

    @Override
    public void applyEnvelopes(long tick, List<dev.axion.physics.EnvelopeReport> envelopes) {
        AuthoritativeThread.require();
        // ADR-214 D7 : retenu sur l'entité, comme les surfaces.
        for (dev.axion.physics.EnvelopeReport envelope : envelopes) {
            AxionEntity entity = envelope.handleGeneration() == GENERATION ? ledger.entity(envelope.handleIndex()) : null;
            if (entity != null) {
                entity.setEnvelopeState(envelope);
            }
        }
    }

    @Override
    public void applyThermals(long tick, List<dev.axion.physics.ThermalReport> thermals) {
        AuthoritativeThread.require();
        // ADR-214 D6 : retenu sur l'entité, comme les enveloppes.
        for (dev.axion.physics.ThermalReport thermal : thermals) {
            AxionEntity entity = thermal.handleGeneration() == GENERATION ? ledger.entity(thermal.handleIndex()) : null;
            if (entity != null) {
                entity.setThermalState(thermal);
            }
        }
    }

    @Override
    public void applyWakes(long tick, List<dev.axion.physics.WakeReport> wakes) {
        AuthoritativeThread.require();
        // ADR-214 D8 : retenu sur l'entité, comme les températures.
        for (dev.axion.physics.WakeReport wake : wakes) {
            AxionEntity entity = wake.handleGeneration() == GENERATION ? ledger.entity(wake.handleIndex()) : null;
            if (entity != null) {
                entity.setWakeReduction(wake.reduction());
            }
        }
    }

    @Override
    public void applyWalkers(long tick, List<dev.axion.physics.AssemblyStateReport> walkers) {
        AuthoritativeThread.require();
        // ADR-219 D8 : retenu sur l'entité, que sa sauvegarde écrit ; un marcheur endormi garde le dernier.
        for (dev.axion.physics.AssemblyStateReport walker : walkers) {
            AxionEntity entity = walker.handleGeneration() == GENERATION ? ledger.entity(walker.handleIndex()) : null;
            if (entity != null) {
                entity.setWalkState(walker.state());
            }
        }
    }

    @Override
    public void applyFollow(long tick, dev.axion.physics.FollowSource source) {
        AuthoritativeThread.require();
        // CAP-124, ADR-242 D3 : ce que la tôle emporte, relu une fois par assembly qui la suit.
        ledger.forEachBody((index, assembly) -> assembly.pollFollow(index, GENERATION, source));
    }

    @Override
    public void applyDamage(long tick, dev.axion.physics.PartDamageReport.Section damage,
            dev.axion.physics.ImpactReport.Section impacts) {
        AuthoritativeThread.require();
        // ADR-236 D7, D12 : la santé des parts d'abord — leurs étapes, les paramètres, les actions —, par assembly dans l'ordre
        // du natif.
        Map<AxionEntity, List<dev.axion.physics.PartDamageReport>> parts = new LinkedHashMap<>();
        for (dev.axion.physics.PartDamageReport report : damage.reports()) {
            AxionEntity entity = report.handleGeneration() == GENERATION ? ledger.entity(report.handleIndex()) : null;
            if (entity != null) {
                parts.computeIfAbsent(entity, key -> new ArrayList<>()).add(report);
            }
        }
        parts.forEach((entity, reports) -> DamageHub.stagesChanged(tick, entity, entity.applyPartDamage(reports)));
        // ADR-243 D5, D7 : les tickets que ce tick résout, puis ce qu'il y a de gros dans le journal.
        if (!tracked.isEmpty()) {
            Map<AxionEntity, List<DamageIntake.Hit>> resolving = new LinkedHashMap<>(tracked);
            tracked.clear();
            DamageHub.resolveTickets(resolving, parts);
        }
        DamageHub.journal(tick, parts);
        // CAP-15, T-895 : l'énergie que les assemblies encaissent passe par les attaches qui le déclarent.
        transferDamage(tick, impacts);
        // ADR-249 : ce que l'overlay `impacts` montre sur le serveur intégré ; un seul test quand il est éteint (R-2280).
        if (dev.axion.debug.ImpactTrail.SHARED.isOn()) {
            traceImpacts(impacts);
        }
        // CAP-21 : ce que l'assembly frappée fait à ses occupants, déclaré par sa definition.
        for (dev.axion.physics.ImpactReport impact : impacts.reports()) {
            AxionEntity entity = impact.handleGeneration() == GENERATION ? ledger.entity(impact.handleIndex()) : null;
            if (entity != null) {
                OccupantImpacts.apply(entity, impact);
            }
        }
    }

    /** Les impacts résolus d'un tick, au point du monde, pour l'overlay {@code impacts}. */
    private void traceImpacts(dev.axion.physics.ImpactReport.Section impacts) {
        long now = System.nanoTime();
        for (dev.axion.physics.ImpactReport impact : impacts.reports()) {
            AxionEntity entity = impact.handleGeneration() == GENERATION ? ledger.entity(impact.handleIndex()) : null;
            if (entity != null) {
                dev.axion.debug.ImpactTrail.SHARED.add(new dev.axion.debug.ImpactTrail.Impact(
                        entity.level().dimension().location().toString(), 0, dev.axion.debug.ImpactTrail.WORLD,
                        impact.x(), impact.y(), impact.z(), impact.normalX(), impact.normalY(), impact.normalZ(),
                        impact.energy(), now));
            }
        }
    }

    @Override
    public void applyDeformNet(long tick, List<dev.axion.physics.DeformNetBlock> blocks) {
        AuthoritativeThread.require();
        Set<AxionEntity> struck = new java.util.LinkedHashSet<>();
        for (dev.axion.physics.DeformNetBlock block : blocks) {
            AxionEntity entity = block.handleGeneration() == GENERATION ? ledger.entity(block.handleIndex()) : null;
            if (entity != null) {
                dev.axion.forge.net.AxionNetwork.queueImpacts(block);
                struck.add(entity);
            }
        }
        // ADR-243 D17 : une fois par assembly, quel que soit le nombre de chocs et de régions.
        if (!ContentListeners.damageListeners().isEmpty()) {
            for (AxionEntity entity : struck) {
                dev.axion.api.assembly.Assembly view = ForgeAxionApi.view(entity);
                ContentListeners.notify(ContentListeners.damageListeners(), listener -> listener.deformed(view),
                        "une tôle déformée");
            }
        }
    }

    @Override
    public void applyLegs(long tick, List<dev.axion.physics.LegReport> legs) {
        AuthoritativeThread.require();
        // ADR-219 D5 : le natif rapporte toutes les pattes d'un marcheur éveillé à chaque tick ; endormi, il garde les
        // dernières.
        Map<AxionEntity, List<dev.axion.net.LegsMessage.Leg>> walkers = new LinkedHashMap<>();
        for (dev.axion.physics.LegReport leg : legs) {
            AxionEntity entity = leg.handleGeneration() == GENERATION ? ledger.entity(leg.handleIndex()) : null;
            if (entity != null && leg.index() < dev.axion.net.LegsMessage.MAX_LEGS) {
                walkers.computeIfAbsent(entity, key -> new ArrayList<>())
                        .add(new dev.axion.net.LegsMessage.Leg(leg.index(), leg.flags(), leg.phase(), leg.gait(),
                                leg.points(), leg.target(),
                                RuntimeAccess.get().physicsMaterialRank(leg.material())));
            }
        }
        walkers.forEach(AxionEntity::setLegStates);
    }

    @Override
    public void applyCouplings(long tick, List<dev.axion.physics.CouplingState> couplings) {
        AuthoritativeThread.require();
        // ADR-201 D2 : comme les joints, retenu sur l'entité ; un couplage endormi garde son dernier état.
        for (dev.axion.physics.CouplingState coupling : couplings) {
            AxionEntity entity = coupling.handleGeneration() == GENERATION ? ledger.entity(coupling.handleIndex()) : null;
            if (entity != null) {
                entity.setCouplingState(coupling);
            }
        }
    }

    @Override
    public void applyStates(long tick, List<BodyState> states, List<BodyBounds> bounds, List<JointState> joints,
            List<WheelReport> wheels, List<VehicleReport> vehicles) {
        AuthoritativeThread.require();
        long start = System.nanoTime();
        // ADR-151 D8 : l'état de chaque joint rapporté, retenu sur son entité avant que son état réseau
        // ne se calcule ; le natif tait ceux d'une assembly endormie, qui gardent le leur.
        for (JointState joint : joints) {
            AxionEntity entity = joint.handleGeneration() == GENERATION ? ledger.entity(joint.handleIndex()) : null;
            if (entity != null) {
                entity.setJointState(joint);
            }
        }
        // ADR-159 D9 : l'état de chaque roue, comme les joints ; un véhicule endormi garde le sien.
        for (WheelReport wheel : wheels) {
            AxionEntity entity = wheel.handleGeneration() == GENERATION ? ledger.entity(wheel.handleIndex()) : null;
            if (entity != null) {
                entity.setWheelState(wheel.index(), wheel.onGround(), wheel.spinSpeed(), wheel.compression(),
                        wheel.steerAngle(), wheel.slipLong(), wheel.slipLat(), wheel.wear(), wheel.material(),
                        wheel.retraction());
                entity.setWheelJammed(wheel.index(), wheel.jammed());
            }
        }
        // ADR-163 D1 : le motopropulseur de chaque véhicule éveillé ; un véhicule endormi garde le sien.
        advanced.clear();
        for (VehicleReport vehicle : vehicles) {
            AxionEntity entity = vehicle.handleGeneration() == GENERATION ? ledger.entity(vehicle.handleIndex()) : null;
            if (entity != null) {
                entity.setVehicleState(vehicle);
                advanced.add(vehicle.handleIndex());
            }
        }
        // ADR-120 : l'emprise de rang i est celle de l'état de rang i. Sans emprises (natif
        // antérieur au schéma 1 de SIM_OUT), les hitbox restent provisoires.
        boolean withBounds = bounds.size() == states.size();
        // ADR-151 D2 : les états d'une assembly, regroupés dans l'ordre du natif ; celui de son corps
        // racine pose l'entité.
        Map<Integer, List<Integer>> ranks = new LinkedHashMap<>();
        for (int i = 0; i < states.size(); i++) {
            BodyState state = states.get(i);
            if (state.handleGeneration() == GENERATION) {
                ranks.computeIfAbsent(state.handleIndex(), key -> new ArrayList<>()).add(i);
            }
        }
        for (Map.Entry<Integer, List<Integer>> group : ranks.entrySet()) {
            int handle = group.getKey();
            AxionEntity entity = ledger.entity(handle);
            if (entity == null) {
                continue;
            }
            List<Integer> own = group.getValue();
            int rootNode = rootNodes.getOrDefault(handle, 0);
            int i = -1;
            List<AxionEntity.BodyPose> secondary = new ArrayList<>(own.size());
            List<Boolean> suspended = new ArrayList<>(own.size());
            for (int rank : own) {
                BodyState other = states.get(rank);
                if (i < 0 && other.node() == rootNode) {
                    i = rank;
                    continue;
                }
                double[] o = other.position();
                float[] r = other.rotation();
                secondary.add(new AxionEntity.BodyPose(other.node(), o[0], o[1], o[2],
                        new Quaternionf(r[0], r[1], r[2], r[3]), other.linearVelocity(), other.angularVelocity()));
                suspended.add((other.flags() & BodyStateFlags.SUSPENDED) != 0);
                // ADR-204 D5 : le contact avec le monde et l'immersion de chaque corps.
                float wasWet = entity.setBodyEnvironment(false, other.node(), other.flags(), other.immersion());
                AssemblyEvents.fluidContact(entity, other.node(), wasWet, other.immersion(), other.position(),
                        other.linearVelocity());
            }
            entity.setSecondaryBodies(secondary, suspended);
            if (i < 0) {
                // Le natif rapporte toujours le corps racine d'une assembly à plusieurs corps, fût-il
                // statique (ADR-151 D8) : sans lui, rien à poser.
                continue;
            }
            BodyState state = states.get(i);
            float wasWet = entity.setBodyEnvironment(true, state.node(), state.flags(), state.immersion());
            AssemblyEvents.fluidContact(entity, state.node(), wasWet, state.immersion(), state.position(),
                    state.linearVelocity());
            // ADR-207 D5 : l'échelle effective des distances de son ensemble, au dernier tick.
            entity.setDistanceScale(state.distanceScale());
            // L'orientation et le mouvement avant la position : la poser peut sortir l'entité de la zone que le monde suit, et
            // son corps part alors aussitôt, l'état que l'entité retient rendu au suivant (ADR-153 D3, amendement A420).
            float[] q = state.rotation();
            entity.setBodyRotation(q[0], q[1], q[2], q[3]);
            float[] v = state.linearVelocity();
            entity.takeMotion(v, state.angularVelocity(), (state.flags() & BodyStateFlags.SLEEPING) != 0,
                    (state.flags() & BodyStateFlags.SUSPENDED) != 0);
            double[] p = state.position();
            // Position autoritaire du natif (coords monde recomposées par l'origine flottante).
            // Appliquée en fin de tick, elle prime sur toute position vanilla. Une entité déjà à sa place n'est pas reposée :
            // Forge charge le chunk de toute position posée, et un engin garé retenait ainsi le sien pour toujours (T-1715).
            if (entity.getX() != p[0] || entity.getY() != p[1] || entity.getZ() != p[2]) {
                entity.setPos(p[0], p[1], p[2]);
            }
            if (ledger.entity(handle) == entity) {
                speeds.put(handle, Math.sqrt((double) v[0] * v[0] + (double) v[1] * v[1] + (double) v[2] * v[2]));
            }
            if (withBounds) {
                applyBounds(entity, BodyBounds.union(states, bounds, own, p));
            }
            // ADR-150 D6 : l'état que les snapshots portent, une fois position, orientation et emprise
            // posées.
            entity.updateNetState(v, state.angularVelocity());
            // R-649 : hors de la zone où ses entités tournent, elle emmène elle-même ses passagers.
            entity.carryPassengersWithoutTick();
        }
        // R-500 : la durée de l'application des états, côté entité.
        EntityMetrics.GLOBAL.applied(System.nanoTime() - start);
        // Les corps sont à leur pose neuve : ce qu'ils portent les y suit, avant que les événements du tick ne le touchent.
        ServerCarry.followStep();
    }

    /**
     * Cale la hitbox d'une entité sur l'emprise de son corps (R-702), après contrôle : une
     * donnée venue du natif reste une donnée externe. Aberrante, elle est ignorée pour ce
     * tick, la précédente gardée, et l'écart dit une seule fois par entité.
     */
    private void applyBounds(AxionEntity entity, BodyBounds bounds) {
        if (bounds.isPlausible()) {
            entity.setBodyBounds(bounds.min(), bounds.max());
            return;
        }
        if (implausibleBounds.add(entity.getId())) {
            LOGGER.warn(
                    "AXION : emprise aberrante ignorée pour l'assembly {} — min {}, max {}",
                    entity.getUUID(),
                    Arrays.toString(bounds.min()),
                    Arrays.toString(bounds.max()));
        }
    }

    /** Se désabonne du bus d'événements et oublie les assemblies (arrêt du serveur). */
    public void close() {
        MinecraftForge.EVENT_BUS.unregister(this);
        ledger.clear();
        speeds.clear();
        rootNodes.clear();
        animationSent.clear();
        driveSent.clear();
        pilotedSent.clear();
        authorSent.clear();
        torquesSent.clear();
        trackTorquesSent.clear();
        motorsSent.clear();
        parametersSent.clear();
        speedSent.clear();
        distanceScaleSent.clear();
        exporting.clear();
        advanced.clear();
    }
}
