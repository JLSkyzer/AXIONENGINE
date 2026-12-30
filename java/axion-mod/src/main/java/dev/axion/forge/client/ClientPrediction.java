package dev.axion.forge.client;

import com.mojang.logging.LogUtils;
import dev.axion.AxionMod;
import dev.axion.asset.DefinitionCompiler;
import dev.axion.config.AxionConfig;
import dev.axion.definition.Definition;
import dev.axion.forge.AxionEntity;
import dev.axion.forge.RuntimeAccess;
import dev.axion.forge.TerrainColumns;
import dev.axion.forge.net.AxionNetwork;
import dev.axion.lifecycle.AxionRuntime;
import dev.axion.net.AssemblyState;
import dev.axion.net.CorrectionMessage;
import dev.axion.net.CorrectionRate;
import dev.axion.net.EnsembleState;
import dev.axion.net.Interpolation;
import dev.axion.net.PredictedStates;
import dev.axion.net.PredictedTrack;
import dev.axion.net.Prediction;
import dev.axion.net.ServerHandshake;
import dev.axion.physics.AssemblyStateReport;
import dev.axion.physics.AssemblyStateView;
import dev.axion.physics.BodyState;
import dev.axion.physics.NativeSimulation;
import dev.axion.physics.PredictedWorld;
import dev.axion.physics.SentParameters;
import dev.axion.physics.SimCommandStream;
import dev.axion.seat.VehicleInput;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.Connection;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.level.ChunkEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Quaternionf;
import org.slf4j.Logger;

/**
 * Le client qui prédit le véhicule qu'il conduit (ADR-168, tranche 6c) : son monde prédit, sa boucle, et ce qui les
 * permet ou les coupe (D8).
 *
 * <ul>
 *   <li>Le monde prédit s'ouvre à la première correction reçue pour le véhicule dont le joueur tient le siège
 *       {@code driver}, et en reprend l'état ; il se ferme quand le joueur en sort, ou que la prédiction est
 *       coupée.</li>
 *   <li>Une assembly prédite qui change de facteur d'échelle est refaite sur sa variante sans que le monde se ferme ;
 *       une definition remplacée ou rechargée le rouvre (ADR-189 D4).</li>
 *   <li>Chaque entrée envoyée s'y applique aussitôt ({@link Prediction#advance}) ; chaque correction se réconcilie
 *       ({@link Prediction#reconcile}).</li>
 *   <li>Il ne s'ouvre pas sur une connexion en mémoire (un contexte natif par processus, R-450 : le client y partage
 *       celui du serveur intégré), sans {@code net.prediction}, quand le serveur ne la permet pas, quand la simulation
 *       du client n'est pas celle que le serveur annonce, au-delà de {@code net.prediction_max_ping}, ou tant que le
 *       client n'a pas les chunks où se trouve le véhicule, ou pas compilé les assemblies voisines.</li>
 * </ul>
 *
 * <p>Le journal dit chaque changement : monde ouvert, fermé, prédiction coupée et sa cause, rétablie.
 *
 * <p>Thread du client seul : les corrections reçues sur Netty y sont repassées.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class ClientPrediction {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** La boucle de la connexion : la latence et les heures d'envoi valent pour elle. {@code null} sans connexion. */
    private static Prediction loop;
    private static PredictedWorld world;
    private static ClientTiles tiles;
    /** Chunks du client relus à chaque pas en direct pour le relief de l'échelle des distances (ADR-207 D5, A178). */
    private static final int TERRAIN_REFRESH_PER_STEP = 16;
    /** Les autres assemblies et les entités vanilla proches, en proxies (ADR-168, précision 6c-C2). */
    private static ClientProxies proxies;
    private static AxionEntity vehicle;
    private static int rootNode;
    /** Ce sur quoi le véhicule et chaque membre sont bâtis dans le monde prédit (ADR-189 D4). */
    private static final dev.axion.net.PredictedBuilds builds = new dev.axion.net.PredictedBuilds();
    /** Le dernier pas du monde prédit. */
    private static PredictedWorld.Step lastStep;
    /** L'état du corps racine au dernier pas qui l'a rapporté : un corps endormi ne l'est plus. */
    private static BodyState lastRoot;
    /** Vrai pendant le pas d'une entrée neuve : il porte les tuiles ; un pas rejoué, non. */
    private static boolean liveStep;
    /** La piste prédite du véhicule, que son entité affiche (ADR-168 D2). */
    private static PredictedTrack track;
    /**
     * Les membres de l'ensemble du véhicule prédits avec lui (ADR-171 D7) : leur piste dessinée et le node racine de leur
     * corps racine, par identifiant réseau.
     */
    private static final java.util.Map<Integer, Member> members = new java.util.TreeMap<>();
    /** Les assemblies exclues des proxies : les membres, et ceux qui viennent de quitter l'ensemble, un pas de plus. */
    private static final java.util.Set<Integer> notProxies = new java.util.HashSet<>();
    private static final java.util.Set<Integer> leaving = new java.util.HashSet<>();
    /** Les attaches posées dans le monde prédit, par identifiant au serveur. */
    private static final java.util.Set<Integer> attached = new java.util.HashSet<>();

    /** Ce que les corrections ont porté de l'ensemble, pour les essais. */
    private static long ensembleCorrections;
    private static long ensembleMulti;
    private static long ensembleBytes;
    private static long ensembleMaxBytes;
    private static long ensembleMaxMembers;

    /** Un membre prédit : son entité, sa piste, le node racine de son corps racine. */
    private record Member(AxionEntity entity, PredictedTrack track, int rootNode, SentParameters sent) {}
    /** Ce que les pistes fermées ont téléporté et lissé de plus grand, depuis la connexion. */
    private static long trackSnaps;
    private static double trackLargestCorrection;
    /** Les variables prédites du véhicule (ADR-168 D6) ; {@code null} s'il n'en déclare pas. */
    private static dev.axion.entity.PredictedVariables variables;
    /** Le siège d'où part l'entrée du conducteur, -1 avant la première. */
    private static int drivingSeat = -1;
    /** Les derniers paramètres envoyés au monde prédit (ADR-168 D6) ; {@code null} avant le premier envoi. */
    private static float[] sentFields;
    private static float[] sentGears;
    /** La vitesse maximale effective que le monde prédit a reçue du véhicule et de chaque membre (ADR-211 D7). */
    private static final dev.axion.physics.SpeedLimitSync speedLimits = new dev.axion.physics.SpeedLimitSync();
    /** L'échelle des distances propre que le monde prédit a reçue du véhicule et de chaque membre (A181). */
    private static final dev.axion.physics.AssemblyDistanceScaleSync ownScales =
            new dev.axion.physics.AssemblyDistanceScaleSync();

    /** Les charges portées que le monde prédit a reçues, par handle (ADR-217 D7). */
    private static final dev.axion.physics.LoadSync loads = new dev.axion.physics.LoadSync();
    private static final dev.axion.physics.WaterSync water = new dev.axion.physics.WaterSync();
    private static final dev.axion.physics.PropellerSync propellers = new dev.axion.physics.PropellerSync();
    private static final dev.axion.physics.GimbalSync gimbals = new dev.axion.physics.GimbalSync();
    /** Ce qui coule à travers les attaches du monde prédit (ADR-229, CAP-102). */
    private static final dev.axion.physics.FeedSync feeds = new dev.axion.physics.FeedSync();
    /** Ce que le monde prédit a reçu des roues escamotables, par handle (CAP-100, ADR-228). */
    private static final dev.axion.physics.RetractSync retracts = new dev.axion.physics.RetractSync();
    /** Les commandes des surfaces mobiles que le monde prédit a reçues, par handle (ADR-216 D6). */
    private static final dev.axion.physics.SurfaceSync surfaceCommands = new dev.axion.physics.SurfaceSync();
    /** Les voies que portent le véhicule et ses membres, telles que le monde prédit les a reçues (ADR-218 D9). */
    private static final dev.axion.physics.ModelRailSync modelRails = new dev.axion.physics.ModelRailSync();
    /** La commande des pattes que le monde prédit a reçue de chaque marcheur (ADR-219 D9). */
    private static final dev.axion.physics.LegSync legCommands = new dev.axion.physics.LegSync();
    /** Ce que les contrôleurs du véhicule ont demandé des pattes à ce pas (ADR-219 D9). */
    private static dev.axion.definition.LegCommands.Orders controllerLegs =
            dev.axion.definition.LegCommands.Orders.NONE;
    /** Les consignes des moteurs de joint que le monde prédit a reçues, par handle (ADR-216 D3). */
    private static final dev.axion.physics.MotorSync motors = new dev.axion.physics.MotorSync();
    /** Les commandes des contrôleurs du véhicule prédit pour ce tick, par nom de joint (ADR-216 D2). */
    private static java.util.Map<String, dev.axion.api.assembly.JointCommand> controllerJoints = java.util.Map.of();
    /** Les contrôleurs du véhicule prédit (ADR-168 D6, CAP-40). */
    private static dev.axion.entity.PredictedControl control;
    /** Le bloc d'état de la fin du tick précédent : celui du dernier pas, ou celui du serveur juste restauré. */
    private static byte[] stateBefore;
    /** Le nombre de pas gardés : plus que ce qu'une correction fait rejouer. */
    private static final int BODIES_KEPT = 128;
    /** Les corps de chaque pas prédit, par séquence : où sont posées, avant un pas, les entités portées (R-717). */
    private static final dev.axion.physics.BodyTrail trail = new dev.axion.physics.BodyTrail(BODIES_KEPT);
    /**
     * L'entrée de chaque pas prédit, par séquence : les sources d'un pas lisent l'état du début du tick, donc l'entrée
     * du pas d'avant (ADR-173 D1, {@link dev.axion.entity.PredictedControl#sourceInput}).
     */
    private static final java.util.TreeMap<Long, VehicleInput> appliedInputs = new java.util.TreeMap<>();
    /** La séquence du pas prédit en cours : {@code -1} hors d'un pas. */
    private static long stepSequence = -1;
    /** La collecte du tick précédent, quand il a été un pas prédit ; {@code null} juste après une restauration. */
    private static dev.axion.physics.CollectResult resultBefore;
    /** La compression de repos de chaque roue, relevée sur les pas prédits ; {@code null} avant le premier. */
    private static float[] settled;
    /**
     * ADR-181 : les matériaux sous chaque roue, pas à pas ; le bloc d'état restauré ne les porte pas, et un rejeu repart
     * de ceux du pas acquitté.
     */
    private static final dev.axion.entity.SurfaceHistory surfaces = new dev.axion.entity.SurfaceHistory();
    /** Les derniers couples de roue envoyés au monde prédit ; {@code null} : aucun, ou tous nuls. */
    private static float[] sentTorques;
    /** Les derniers couples de chenille envoyés au monde prédit (ADR-217 D3) ; {@code null} : aucun, ou tous nuls. */
    private static float[] sentTrackTorques;

    /** La dernière commande des propulseurs liés à une source envoyée au monde prédit (ADR-204 D2), {@code null} sans. */
    private static float[] sentThrusters;

    /** Ce que le monde prédit a reçu des surfaces à incidence du véhicule ({@code SET_SURFACES}, ADR-214 D4). */
    private static float[] sentSurfaces;

    /** Ce que le monde prédit a reçu des enveloppes du véhicule ({@code SET_ENVELOPES}, ADR-214 D7). */
    private static float[] sentEnvelopes;
    /** Vrai après une restauration : le natif tient les couples du serveur, les prochains partent quoi qu'ils vaillent. */
    private static boolean torquesUnknown;
    /**
     * La cadence des entrées au serveur, lue dans les corrections : ses ticks qui ont avancé sans entrée neuve, et les
     * entrées qu'il a passées d'un coup. Le monde prédit fait un pas par entrée ; chacun de ces écarts le décale d'un
     * tick.
     */
    private static long lastCorrectionTick = -1;
    private static long lastCorrectionSequence = -1;
    /** Le tick du serveur que le pas prédit en cours représente (ADR-214 D2) ; -1 avant la première correction. */
    private static long stepServerTick = -1;

    /**
     * {@return le tick du serveur qui applique l'entrée {@code sequence}} : le serveur en applique une par tick, dans
     * l'ordre (ADR-168 D3) ; -1 avant la première correction.
     */
    static long serverTickOf(long sequence) {
        return lastCorrectionTick < 0 || lastCorrectionSequence < 0 ? -1
                : lastCorrectionTick + (sequence - lastCorrectionSequence);
    }
    private static long starvedTicks;
    private static long skippedInputs;
    /**
     * La cadence que le client tient au serveur (ADR-168 D3, révisé le 2026-11-14) ; {@code null} sans véhicule prédit.
     * Ses ajustements comptent depuis la connexion.
     */
    private static dev.axion.net.InputPacing pacing;
    private static long pacingAdded;
    private static long pacingWithheld;
    /** La dernière entrée partie, et sa séquence : la prochaine se dit tranquille si elle lui est égale. */
    private static VehicleInput lastSent;
    private static long lastSentSequence = -1;
    /** L'heure du dernier tick qui a envoyé, et les envois encore à marquer en retard après un à-coup du client. */
    private static long lastSendNanos;
    private static int lateSends;
    /** La profondeur de la file au serveur, lue dans la dernière correction ; -1 sans. */
    private static int lastQueued = -1;
    /**
     * Un tick du client parti plus d'un tick et demi après le précédent : le client a tardé — une image lente — et
     * Minecraft rattrape les ticks manqués d'un coup.
     */
    private static final long LATE_GAP_NANOS = 75_000_000L;
    /** Le début de la cause d'une coupure pour latence (D8) : son retour se juge sous une marge. */
    private static final String PING_REFUSAL = "latence de ";
    /** La cause d'une coupure faute du terrain : le chunk arrive après le véhicule, ou n'est plus chez le client. */
    private static final String BLIND_REFUSAL = "le client n'a pas encore le chunk où se trouve le véhicule";

    /** La cause d'une ouverture retenue : une voisine serait absente du monde prédit, une voie comprise. */
    private static final String UNCOMPILED_REFUSAL =
            "la definition d'une assembly voisine n'est pas encore compilée chez ce client";

    /** Une correction reçue avant les chunks où se trouve le véhicule, ou avant la definition compilée d'une voisine. */
    private record Awaiting(Connection connection, CorrectionMessage correction) {}

    /**
     * La dernière correction que cette attente a retenue, reprise à chaque tick du client ; {@code null} sans. Un
     * véhicule endormi n'en reçoit qu'une par seconde : sans elle, la prédiction s'ouvrirait jusqu'à une seconde après le
     * chunk.
     */
    private static Awaiting awaiting;
    /** D8 : le taux de corrections qui démentent la prédiction, sur une fenêtre glissante ; un par connexion. */
    private static CorrectionRate correctionRate = new CorrectionRate();
    /** Une correction acceptée sans rejeu depuis le dernier pas : le pas suivant reprend la piste (R-1682, 6e). */
    private static boolean acceptedSinceStep;
    /** Les corrections acceptées sans rejeu depuis la connexion : la durée de leur réconciliation, les pas en attente. */
    private static final java.util.List<long[]> acceptances = new java.util.ArrayList<>();
    /** Vrai quand une restauration n'a pu recoudre un joint : le monde prédit se recrée à la correction suivante. */
    private static boolean irreconcilable;
    /** La dernière cause journalisée d'une prédiction coupée ; vide si elle ne l'est pas. */
    private static String refusal = "";
    /** L'état du véhicule de la dernière correction réconciliée. */
    private static byte[] lastServerState;
    /** Qui regarde chaque comparaison de la boucle ; les essais y mesurent l'écart. */
    private static java.util.function.BiConsumer<byte[], byte[]> observer = (predicted, server) -> {};
    /** Qui regarde chaque acquittement, prédiction ouverte ou coupée ; les essais y lisent d'où vient la latence. */
    private static java.util.function.Consumer<Acknowledgement> acknowledgements = read -> {};

    /**
     * Un acquittement reçu, et ce que la latence en a fait.
     *
     * @param serverTick le tick du serveur de la correction
     * @param sequence la séquence acquittée, -1 sans
     * @param queued les entrées que la file du siège tenait à ce tick, -1 sans
     * @param pingMillis la latence du lien, lissée, que {@code net.prediction_max_ping} juge
     * @param latencyMillis la latence lissée, attente dans la file comprise
     * @param receivedNanos l'heure de la réception, à {@link System#nanoTime}
     */
    public record Acknowledgement(long serverTick, long sequence, int queued, double pingMillis,
            double latencyMillis, long receivedNanos) {}

    /** R-500, CAP-53 : ce que la prédiction fait, et le temps qu'elle prend au fil principal. */
    private static final dev.axion.net.PredictionMetrics METRICS =
            new dev.axion.net.PredictionMetrics(dev.axion.diag.JavaMetrics.GLOBAL);

    /** Le monde prédit vu de la boucle : l'observateur à chaque pas, les tuiles au pas d'une entrée neuve. */
    private static final Prediction.World PORT = new Prediction.World() {
        @Override
        public byte[] step(long sequence, VehicleInput input) {
            return step(sequence, input, !liveStep);
        }

        @Override
        public byte[] step(long sequence, VehicleInput input, boolean replay) {
            double[] at = predictedPosition();
            SimCommandStream around = new SimCommandStream()
                    .setObservers(world.dimension(), new double[][] {at});
            // ADR-214 D2 : l'horloge des rafales au tick du serveur que ce pas représente, en direct comme au rejeu —
            // le serveur applique une entrée par tick (ADR-168 D3).
            stepServerTick = serverTickOf(sequence);
            stepSequence = sequence;
            ClientLevel here = Minecraft.getInstance().level;
            AxionRuntime clockRuntime = RuntimeAccess.get();
            if (here != null && clockRuntime != null) {
                around.merge(clockRuntime.clientEnvironment().clock(here.dimension().location().toString(),
                        world.dimension(), stepServerTick));
            }
            if (liveStep) {
                AxionRuntime runtime = RuntimeAccess.get();
                dev.axion.definition.PhysicsMaterialTable.Encoded materials = runtime.takePhysicsMaterialsIfChanged();
                if (materials != null) {
                    world.materials(materials);
                }
                around.merge(tiles.tick(vehicle, at[0], at[1], at[2], predictedSpeed()));
                ClientLevel level = Minecraft.getInstance().level;
                if (level != null) {
                    // ADR-207 D5 : l'échelle des distances que le serveur a dite pour cette dimension, comme lui.
                    String levelName = level.dimension().location().toString();
                    around.merge(runtime.clientDistanceScale().takeIfChanged(levelName, world.dimension()));
                    // ADR-207 D5, A178 : le relief des chunks du client, que l'échelle juge comme le serveur juge le sien ;
                    // un client n'apprend aucun changement de bloc : ses chunks se relisent chacun à son tour.
                    dev.axion.api.physics.DistanceScale scale = runtime.clientDistanceScale().effective(levelName);
                    // A181 : une échelle propre au véhicule ou à un membre fait compter le relief et les voisins jusqu'à
                    // son `far`, comme celle de la dimension.
                    double reach = scale.isNone() ? 0.0 : scale.far();
                    java.util.List<AxionEntity> own = new java.util.ArrayList<>();
                    own.add(vehicle);
                    members.values().forEach(member -> own.add(member.entity()));
                    for (AxionEntity entity : own) {
                        dev.axion.api.physics.DistanceScale theirs = entity.ownDistanceScale().orElse(null);
                        if (theirs != null && !theirs.isNone()) {
                            reach = Math.max(reach, theirs.far());
                        }
                    }
                    TerrainColumns.CLIENT.refresh(world.dimension(), TERRAIN_REFRESH_PER_STEP);
                    TerrainColumns.CLIENT.encode(around,
                            reach <= 0.0 ? java.util.Set.of() : java.util.Set.of(world.dimension()),
                            (dimension, x, z) -> TerrainColumns.column(level, x, z));
                    // ADR-214 D1 : l'environnement que le serveur a dit, sinon celui d'une dimension qu'il ne règle pas,
                    // de la gravité de son handshake : jamais celle du client.
                    ServerHandshake server = serverHandshake();
                    if (server != null) {
                        around.merge(runtime.clientEnvironment().takeIfChanged(level.dimension().location().toString(),
                                world.dimension(), server.gravity()));
                    }
                    java.util.Set<AxionEntity> together = new java.util.HashSet<>();
                    together.add(vehicle);
                    members.values().forEach(member -> together.add(member.entity()));
                    // ADR-207 D5, A178 : à l'échelle, les autres assemblies que le client connaît sont posées jusqu'à `far`,
                    // pour que l'échelle les voie comme le serveur ; les entités restent au rayon des proxies.
                    around.merge(proxies.select(level, vehicle, predictedSpeed(),
                            runtime.outcome().config().getFloat("net.prediction_proxy_radius"),
                            reach, notProxies, together));
                }
            }
            // ADR-168 D6 : les commandes du siège basculent les variables prédites au pas même, avant la physique,
            // dans l'ordre du serveur (ses entrées, puis ses variables). ADR-208 D2 : ses axes avancent d'un pas, et les
            // contrôles qu'ils mènent valent leur position, dans un rejeu comme en direct.
            VehicleInput driven = input;
            if (variables != null && drivingSeat >= 0) {
                dev.axion.definition.Seating seating = vehicle.declaredSeating();
                if (seating != null && drivingSeat < seating.seats().size()) {
                    driven = variables.drive(sequence, drivingSeat, seating.seats().get(drivingSeat), input);
                }
            }
            // ADR-168 D6 : les contrôleurs, sur l'état du début de ce tick, avant les paramètres — leurs écritures de
            // variables et leurs modificateurs en font partie, comme au serveur.
            around.merge(control(driven));
            // ADR-168 D6 : les paramètres que le serveur composerait avec les variables de ce pas — un mode basculé
            // règle le couple au pas même. L'état restauré ne les porte pas : le natif garde les derniers envoyés.
            around.merge(parameters());
            // ADR-216 D3 : la consigne des moteurs de joint, calculée comme au serveur après les contrôleurs et les
            // paramètres de ce pas ; seules celles qui changent partent.
            around.merge(jointMotors(driven));
            // CAP-100 : les roues escamotables, commandées comme au serveur après les contrôleurs de ce pas.
            around.merge(retractions(driven));
            // ADR-219 D9 : la commande des pattes, calculée comme au serveur après les contrôleurs de ce pas.
            around.merge(legCommands(driven));
            // ADR-240 D10 : le serveur retient l'ensemble devant un terrain pas prêt ; le monde prédit l'arrête comme lui.
            if (vehicle.heldByTerrain()) {
                float[] still = {0f, 0f, 0f};
                around.setAssemblyVelocity(world.handle(), PredictedWorld.GENERATION, still, still);
                members.keySet().forEach(id -> around.setAssemblyVelocity(id, PredictedWorld.GENERATION, still, still));
            }
            around.merge(proxies.carriers());
            // Les proxies au tick du serveur où s'applique l'entrée de ce pas, rejeu compris.
            long stepTick = loop.serverTickOf(sequence);
            if (stepTick >= 0) {
                around.merge(proxies.poses(stepTick, loop.lastServerTick(),
                        (assembly, node) -> bodiesBefore(sequence, assembly, node)));
            }
            // ADR-176 D1 : le contact est la variable prédite que le démarreur lit ; le natif prédit le reçoit comme le serveur.
            int ignitionVariable = vehicle.ignitionVariable();
            VehicleInput stepped = variables != null && ignitionVariable >= 0
                    && ignitionVariable < variables.values().length
                    ? driven.withIgnition(variables.values()[ignitionVariable] != 0.0)
                    : driven;
            // ADR-182 D3 : les moteurs électriques autorisés, de même, d'après les variables prédites.
            double[] predicted = variables == null ? null : variables.values();
            stepped = stepped.withMotors(dev.axion.definition.ElectricMotors.enabled(vehicle.motorVariables(),
                    rank -> predicted != null && rank < predicted.length ? predicted[rank] : 0.0));
            // ADR-207 D4 : un pas de rejeu ne rebase pas le monde prédit ; celui en direct qui suit le fait.
            lastStep = world.step(stepped, around, replay);
            appliedInputs.put(sequence, driven);
            while (appliedInputs.size() > BODIES_KEPT) {
                appliedInputs.pollFirstEntry();
            }
            trail.stepped(sequence, PredictedWorld.GENERATION, lastStep.result().bodies());
            for (BodyState state : lastStep.result().bodies()) {
                if (state.handleIndex() == world.handle() && state.handleGeneration() == PredictedWorld.GENERATION
                        && state.node() == rootNode) {
                    lastRoot = state;
                }
            }
            // ADR-219 D8 : les pattes de ce pas, pour le véhicule et chaque membre de l'ensemble.
            vehicle.predictLegs(PredictedStates.legs(lastStep.result(), world.handle(), PredictedWorld.GENERATION,
                    RuntimeAccess.get()::physicsMaterialRank));
            for (java.util.Map.Entry<Integer, Member> entry : members.entrySet()) {
                entry.getValue().entity().predictLegs(
                        PredictedStates.legs(lastStep.result(), entry.getKey(), PredictedWorld.GENERATION,
                                RuntimeAccess.get()::physicsMaterialRank));
            }
            // ADR-168 D2 : la pose de ce pas, au tick de son entrée ; un pas rejoué réécrit le sien.
            AssemblyState pose = PredictedStates.of(lastStep.result(), world.handle(), PredictedWorld.GENERATION,
                    rootNode, driven, variables == null ? vehicle.receivedVariables()
                            : AssemblyState.VariableValues.of(variables.values()), vehicle.energySpec(),
                    vehicle.receivedWet());
            if (pose != null) {
                pose = pose.withVehicle(pose.vehicle().held(vehicle.heldByTerrain()));
            }
            boolean afterAcceptance = liveStep && acceptedSinceStep;
            double now = vehicle.localMillis(System.nanoTime());
            if (pose != null) {
                advance(track, sequence, pose, now, afterAcceptance);
            }
            // ADR-171 D7 : chaque membre de l'ensemble a sa piste, au même tick que le véhicule.
            for (java.util.Map.Entry<Integer, Member> entry : members.entrySet()) {
                Member member = entry.getValue();
                AssemblyState memberPose = PredictedStates.of(lastStep.result(), entry.getKey(),
                        PredictedWorld.GENERATION, member.rootNode(), VehicleInput.NONE,
                        member.entity().receivedVariables());
                if (memberPose != null) {
                    advance(member.track(), sequence, memberPose, now, afterAcceptance);
                }
            }
            if (afterAcceptance) {
                acceptedSinceStep = false;
            }
            if (lastStep.state() != null) {
                stateBefore = lastStep.state().state();
                float[] rest = dev.axion.entity.PredictedControl.settled(stateBefore, lastStep.result(), world.handle(),
                        PredictedWorld.GENERATION);
                if (rest != null) {
                    settled = rest;
                }
            }
            resultBefore = lastStep.result();
            surfaces.step(sequence, dev.axion.entity.PredictedControl.surfaces(resultBefore, world.handle(),
                    PredictedWorld.GENERATION, vehicle.wheelNodes().size(), RuntimeAccess.get()::physicsMaterialId,
                    surfaces.current()));
            // Un joint rompu ici, intact au serveur, ne se recoud pas : le monde prédit se recrée (6a, IRRECONCILABLE).
            if (lastStep.state() != null && lastStep.state().status() == AssemblyStateReport.IRRECONCILABLE) {
                irreconcilable = true;
            }
            if (lastStep.state() == null) {
                return null;
            }
            // L'état de l'ensemble : le véhicule, puis chaque membre dans l'ordre de la correction (ADR-171 D7).
            List<EnsembleState.Member> ensemble = new java.util.ArrayList<>();
            ensemble.add(new EnsembleState.Member(world.handle(), lastStep.state().state()));
            for (Integer member : members.keySet()) {
                AssemblyStateReport report = lastStep.members().get(member);
                if (report != null) {
                    ensemble.add(new EnsembleState.Member(member, report.state()));
                }
            }
            return EnsembleState.encode(ensemble);
        }

        @Override
        public void restore(long sequence, byte[] ensembleState) {
            List<EnsembleState.Member> ensemble;
            try {
                ensemble = EnsembleState.decode(ensembleState);
            } catch (dev.axion.net.MalformedPacketException malformed) {
                return;
            }
            if (ensemble.isEmpty()) {
                return;
            }
            byte[] state = ensemble.get(0).state();
            world.restore(state);
            for (EnsembleState.Member member : ensemble.subList(1, ensemble.size())) {
                if (members.containsKey(member.entity())) {
                    world.restore(member.entity(), member.state());
                }
            }
            // Ce que l'ensemble porte repart, lui aussi, des poses du serveur (T-1206).
            trail.restore(sequence);
            // Le premier pas rejoué voit l'état du serveur ; le natif reprend aussi ses couples de roue.
            stateBefore = state.clone();
            resultBefore = null;
            torquesUnknown = true;
            motors.invalidate();
            surfaceCommands.invalidate();
            retracts.invalidate();
            legCommands.invalidate();
            surfaces.restore(sequence);
            if (variables != null) {
                variables.restore(sequence);
            }
        }

        @Override
        public boolean agrees(long sequence) {
            return variables == null || variables.agrees(sequence);
        }
    };

    private ClientPrediction() {}

    /** Branche la réception des corrections : appelé à la préparation du client. */
    static void install() {
        AxionNetwork.installClientCorrections(ClientPrediction::onCorrection);
    }

    /** Sur le thread de Netty : la correction passe au thread du client. */
    private static void onCorrection(Connection connection, CorrectionMessage correction) {
        // Précision 6e : datée à sa réception, sur ce fil ; le thread du client peut être figé.
        long received = System.nanoTime();
        Minecraft.getInstance().execute(() -> handle(connection, correction, received));
    }

    private static void handle(Connection connection, CorrectionMessage correction, long received) {
        try {
            correct(connection, correction, received);
        } catch (RuntimeException | LinkageError failure) {
            LOGGER.error("AXION : prédiction : correction non traitée — {}", failure.toString());
            close();
        }
    }

    private static void correct(Connection connection, CorrectionMessage correction, long received) {
        awaiting = null;
        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer player = minecraft.player;
        ClientLevel level = minecraft.level;
        if (player == null || level == null) {
            return;
        }
        Prediction prediction = loop(connection);
        // D8 : la latence se mesure avant tout, même prédiction coupée : c'est elle qui dit quand la rétablir.
        prediction.acknowledged(correction.serverTick(), correction.appliedSequence(), correction.queued(),
                received);
        acknowledgements.accept(new Acknowledgement(correction.serverTick(), correction.appliedSequence(),
                correction.queued(), prediction.pingMillis(), prediction.latencyMillis(), received));
        AxionEntity assembly = level.getEntity(correction.entity()) instanceof AxionEntity found ? found : null;
        if (assembly == null || player.getVehicle() != assembly || !assembly.drivenBy(player)) {
            close();
            return;
        }
        String why = refusal(connection, prediction);
        if (why.isEmpty() && blind(correction, assembly, level, prediction)) {
            why = BLIND_REFUSAL;
            awaiting = new Awaiting(connection, correction);
        } else if (why.isEmpty() && vehicle != assembly && !neighboursCompiled(assembly, level)) {
            why = UNCOMPILED_REFUSAL;
            awaiting = new Awaiting(connection, correction);
        }
        report(why);
        if (!why.isEmpty()) {
            correctionRate.whileCut();
            close();
            return;
        }
        if (vehicle != assembly && !open(assembly, level)) {
            return;
        }
        if (!followDefinitions(prediction, level)) {
            return;
        }
        lastServerState = correction.states().get(0).bytes();
        followEnsemble(level, correction);
        List<EnsembleState.Member> serverEnsemble = new java.util.ArrayList<>();
        long bytes = 0;
        for (CorrectionMessage.State state : correction.states()) {
            serverEnsemble.add(new EnsembleState.Member(state.entity(), state.bytes()));
            hear(correction, state);
            bytes += state.bytes().length;
        }
        ensembleCorrections++;
        ensembleBytes += bytes;
        ensembleMaxBytes = Math.max(ensembleMaxBytes, bytes);
        ensembleMaxMembers = Math.max(ensembleMaxMembers, members.size());
        if (correction.states().size() > 1) {
            ensembleMulti++;
        }
        lastQueued = correction.queued();
        if (pacing != null) {
            pacing.onCorrection(correction.appliedSequence(), correction.queued());
        }
        if (lastCorrectionTick >= 0 && correction.appliedSequence() >= 0 && lastCorrectionSequence >= 0) {
            long ticks = correction.serverTick() - lastCorrectionTick;
            long inputs = correction.appliedSequence() - lastCorrectionSequence;
            if (ticks > inputs) {
                starvedTicks += ticks - inputs;
            } else if (inputs > ticks) {
                skippedInputs += inputs - ticks;
            }
        }
        lastCorrectionTick = correction.serverTick();
        lastCorrectionSequence = correction.appliedSequence();
        if (variables != null) {
            variables.correction(correction.variables().values(), correction.variables().mask());
        }
        long divergedBefore = prediction.replays() + prediction.accepted();
        long reconciledBefore = divergedBefore + prediction.matches();
        Prediction.Reconciliation done =
                prediction.reconcile(PORT, correction.serverTick(), correction.appliedSequence(),
                        EnsembleState.encode(serverEnsemble));
        METRICS.reconciled(done);
        // R-1682, précision 6e : acceptée sans rejeu, le monde prédit repart en retard ; son pas suivant se lisse.
        if (done.outcome() == Prediction.Outcome.ACCEPTED) {
            acceptedSinceStep = true;
            if (acceptances.size() < 32) {
                acceptances.add(new long[] {done.nanos(), prediction.pending()});
            }
        }
        if (prediction.replays() + prediction.accepted() + prediction.matches() > reconciledBefore) {
            correctionRate.record(correction.appliedSequence(), prediction.replays() + prediction.accepted() > divergedBefore);
        }
        recreateIfIrreconcilable();
    }

    /**
     * ADR-189 D4 : une assembly du monde prédit lit une autre definition que celle sur laquelle elle y est bâtie. Un
     * facteur d'échelle qui change la refait sur sa variante, au même rang : la boucle, la piste, les tuiles et les
     * proxies restent, la correction en cours rend l'état du serveur et rejoue les entrées en attente, et l'écart à
     * l'écran se résorbe comme un rejeu. Un autre document — rechargé ou remplacé — peut changer les variables, les
     * sièges et les roues : le monde prédit se rouvre.
     *
     * @return faux s'il s'est rouvert sans pouvoir l'être : la correction n'a plus de monde
     */
    private static boolean followDefinitions(Prediction prediction, ClientLevel level) {
        List<Integer> changed = builds.outdated(id -> predictedEntity(id).readDefinition());
        if (changed.isEmpty()) {
            return true;
        }
        for (int id : changed) {
            if (!builds.rescaled(id, predictedEntity(id).readDefinition())) {
                AxionEntity driven = vehicle;
                close();
                // Les voisines rechargées avec lui se recompilent aussi : la correction suivante le rouvrira.
                return neighboursCompiled(driven, level) && open(driven, level);
            }
        }
        AxionRuntime runtime = RuntimeAccess.get();
        boolean rebuilt = false;
        for (int id : changed) {
            AxionEntity entity = predictedEntity(id);
            Definition definition = entity.readDefinition();
            DefinitionCompiler.Summary summary = runtime.compiledDefinition(definition.id()).orElse(null);
            if (summary == null) {
                // La variante n'est pas encore compilée chez ce client : la correction suivante la refera.
                continue;
            }
            if (!rebuilt) {
                // Les attaches d'un corps retiré partent avec lui : toutes se défont, et se reposent à la longueur et aux
                // repères que la correction en cours rend (followEnsemble).
                attached.forEach(world::detach);
                attached.clear();
                feeds.clear();
                rebuilt = true;
            }
            Quaternionf rotation = entity.orientation();
            double[] position = {entity.getX(), entity.getY(), entity.getZ()};
            float[] facing = {rotation.x(), rotation.y(), rotation.z(), rotation.w()};
            if (entity == vehicle && lastRoot != null) {
                position = lastRoot.position();
                facing = lastRoot.rotation();
            }
            world.recreate(id, position, facing, definition.hash());
            builds.built(id, definition);
            if (entity == vehicle) {
                rootNode = summary.rootNode();
                forgetBodyState();
            } else {
                members.put(id, new Member(entity, members.get(id).track(), summary.rootNode(), new SentParameters()));
                // Refait, le membre naît à la borne de sa definition : la sienne repart.
                speedLimits.forget(id);
                ownScales.forget(id);
                loads.forget(id);
                water.forget(id);
                propellers.forget(id);
                gimbals.forget(id);
                retracts.forget(id);
                motors.forget(id);
                surfaceCommands.forget(id);
                modelRails.forget(id);
                legCommands.forget(id);
            }
            LOGGER.info("AXION : prédiction : entité {} refaite sur {}", id, definition.id());
        }
        if (rebuilt) {
            prediction.invalidate();
        }
        return true;
    }

    /** {@return le véhicule prédit, ou le membre de ce rang} */
    private static AxionEntity predictedEntity(int id) {
        return id == vehicle.getId() ? vehicle : members.get(id).entity();
    }

    /** Ce que le monde prédit tenait du corps du véhicule : un corps neuf repart des paramètres et des couples. */
    private static void forgetBodyState() {
        sentFields = null;
        sentGears = null;
        speedLimits.forget(world.handle());
        ownScales.forget(world.handle());
        loads.forget(world.handle());
        water.forget(world.handle());
        propellers.forget(world.handle());
        gimbals.forget(world.handle());
        retracts.forget(world.handle());
        motors.forget(world.handle());
        surfaceCommands.forget(world.handle());
        modelRails.forget(world.handle());
        legCommands.forget(world.handle());
        stateBefore = null;
        resultBefore = null;
        settled = null;
        sentTorques = null;
        sentTrackTorques = null;
        sentThrusters = null;
        sentSurfaces = null;
        sentEnvelopes = null;
        torquesUnknown = false;
    }

    /** Un joint que la restauration n'a pu recoudre : le monde prédit se ferme, et se rouvre à la correction suivante. */
    private static void recreateIfIrreconcilable() {
        if (irreconcilable) {
            LOGGER.info("AXION : prédiction : l'état du serveur ne se restaure pas sur le monde prédit (joint rompu ici,"
                    + " intact au serveur) : monde prédit recréé");
            close();
        }
    }

    /**
     * Les entrées d'un tick partent (ADR-168 D3) : une d'ordinaire. Pour le véhicule prédit, le client tient la
     * profondeur de la file de son siège au serveur ({@link dev.axion.net.InputPacing}) : il en envoie deux, et fait
     * deux pas prédits, quand la file s'est trouvée vide ; aucune, et aucun pas, quand elle a tenu une entrée de trop.
     * Le saut d'un tick que cela fait à l'écran se résorbe comme une correction.
     *
     * @param connection la connexion
     * @param assembly le véhicule
     * @param seat le siège d'où elles partent
     * @param input l'entrée du tick
     */
    static void sendInputs(Connection connection, AxionEntity assembly, int seat, VehicleInput input) {
        boolean paced = pacing != null && world != null && vehicle == assembly;
        int count = 1;
        Interpolation.Pose shown = null;
        if (paced) {
            if (track != null) {
                pacing.tickShift(track.tickShift());
            }
            count = pacing.inputsThisTick(lastSentSequence + 1, input.quietAfter(lastSent));
            if (count != 1 && track != null) {
                shown = track.lastShown(assembly.localMillis(System.nanoTime()));
                if (count > 1) {
                    pacingAdded++;
                } else {
                    pacingWithheld++;
                }
            }
        }
        lastSent = input;
        long now = System.nanoTime();
        if (lastSendNanos != 0 && now - lastSendNanos > LATE_GAP_NANOS) {
            // Ce tick, et ceux que Minecraft rattrape juste après, partent en retard.
            lateSends = (int) Math.min(64, Math.round((now - lastSendNanos) / (dev.axion.net.ServerClock.TICK_MILLIS * 1e6)));
        }
        lastSendNanos = now;
        for (int i = 0; i < count; i++) {
            // ADR-208 D4 : une entrée doublée ne double pas le mouvement de la souris.
            VehicleInput sent = i == 0 ? input : input.withGaze(input.gaze().withoutMouse());
            long sequence = AxionNetwork.sendInput(connection, assembly.getId(), seat, sent, paced);
            if (sequence >= 0) {
                lastSentSequence = sequence;
                if (lateSends > 0 && pacing != null) {
                    pacing.sentLate(sequence);
                }
            }
            onInputSent(connection, assembly, seat, sent, sequence);
        }
        if (lateSends > 0) {
            lateSends--;
        }
        if (shown != null && track != null) {
            track.blendFrom(shown, 0.0, assembly.localMillis(System.nanoTime()));
        }
    }

    /**
     * Une entrée vient de partir (ADR-168 D3) : son heure compte pour la latence ; si le véhicule est prédit, elle s'y
     * applique aussitôt, bornée comme le serveur la borne.
     *
     * @param connection la connexion
     * @param assembly le véhicule
     * @param seat le siège d'où elle part
     * @param input l'entrée envoyée
     * @param sequence sa séquence, non signée
     */
    static void onInputSent(Connection connection, AxionEntity assembly, int seat, VehicleInput input, long sequence) {
        if (sequence < 0) {
            return;
        }
        Prediction prediction = loop(connection);
        prediction.sent(sequence, System.nanoTime());
        if (world == null || vehicle != assembly) {
            return;
        }
        String why = refusal(connection, prediction);
        report(why);
        if (!why.isEmpty()) {
            close();
            return;
        }
        liveStep = true;
        drivingSeat = seat;
        try {
            long before = System.nanoTime();
            prediction.advance(PORT, sequence, assembly.sanitizedInput(seat, input));
            METRICS.advanced(System.nanoTime() - before);
            recreateIfIrreconcilable();
        } catch (RuntimeException | LinkageError failure) {
            LOGGER.error("AXION : prédiction : pas non fait — {}", failure.toString());
            close();
        } finally {
            liveStep = false;
        }
    }

    /**
     * Chaque tick du client : un joueur qui ne conduit plus le véhicule prédit le ferme.
     *
     * @param player le joueur local
     */
    static void tick(LocalPlayer player) {
        if (vehicle != null && (vehicle.isRemoved() || player.getVehicle() != vehicle || !vehicle.drivenBy(player))) {
            close();
        }
        Awaiting held = awaiting;
        if (held != null) {
            handle(held.connection(), held.correction(), System.nanoTime());
        }
    }

    /** La déconnexion : le monde prédit se ferme, la boucle de la connexion s'oublie. */
    static void reset() {
        close();
        loop = null;
        awaiting = null;
        refusal = "";
        correctionRate = new CorrectionRate();
        lastSent = null;
        lastSentSequence = -1;
        lastSendNanos = 0;
        lateSends = 0;
        lastQueued = -1;
        pacingAdded = 0;
        pacingWithheld = 0;
        trackSnaps = 0;
        trackLargestCorrection = 0;
        acceptances.clear();
    }

    /** Une colonne se charge chez le client : les tuiles qui la couvrent se recoupent. */
    @SubscribeEvent
    public static void onChunkLoad(ChunkEvent.Load event) {
        if (tiles != null && event.getLevel() == Minecraft.getInstance().level) {
            tiles.chunkLoaded(event.getChunk().getPos().x, event.getChunk().getPos().z);
        }
    }

    /**
     * Pose qui regarde chaque comparaison d'une correction à la prédiction, pour la boucle courante et les suivantes.
     *
     * @param watcher appelé avec l'état prédit pour la séquence acquittée ({@code null} sans) et celui du serveur
     */
    public static void observe(java.util.function.BiConsumer<byte[], byte[]> watcher) {
        observer = watcher;
        if (loop != null) {
            loop.observe(watcher);
        }
    }

    /**
     * Pose qui regarde chaque acquittement reçu du serveur, prédiction ouverte ou coupée.
     *
     * @param watcher appelé sur le thread du client, après la mesure de la latence
     */
    public static void observeAcknowledgements(java.util.function.Consumer<Acknowledgement> watcher) {
        acknowledgements = watcher;
    }

    /** {@return le coût et l'état des contrôleurs que ce client prédit ; vide sans monde prédit} */
    public static List<dev.axion.entity.ControllerRunner.Cost> controllerCosts() {
        return control == null ? List.of() : control.costs();
    }

    /** {@return la boucle de la connexion courante, {@code null} sans} Les essais y lisent latence et corrections. */
    public static Prediction loop() {
        return loop;
    }

    /** {@return la séquence de la dernière entrée partie, -1 avant la première} Les essais y datent l'appui. */
    public static long lastSentSequence() {
        return lastSentSequence;
    }

    /** {@return la cause d'une prédiction coupée (D8), vide si elle ne l'est pas} Les essais la citent. */
    public static String refusal() {
        return refusal;
    }

    /** {@return vrai si un monde prédit est ouvert} */
    public static boolean predicting() {
        return world != null;
    }

    /** {@return le dernier pas du monde prédit, {@code null} sans} */
    public static PredictedWorld.Step lastStep() {
        return lastStep;
    }

    /** {@return le nombre de proxies posés : assemblies, puis entités vanilla ; zéros sans monde prédit} */
    public static int[] proxyCounts() {
        return proxies == null ? new int[2] : new int[] {proxies.assemblyCount(), proxies.entityCount()};
    }

    /** {@return les proxies d'entités tels que le dernier pas, rejoué ou neuf, les a posés} Les essais les lisent. */
    public static List<SimCommandStream.EntityProxy> entityProxies() {
        return proxies == null ? List.of() : List.copyOf(proxies.posed());
    }

    /** {@return la definition sur laquelle le véhicule du monde prédit est bâti, {@code null} sans} Les essais la lisent. */
    public static String openedDefinition() {
        return world == null ? null : builds.id(vehicle.getId());
    }

    /** {@return les proxies d'assemblies bâtis sur une definition qui n'est plus celle de leur assembly} */
    public static int staleProxies() {
        return proxies == null ? 0 : proxies.stale();
    }

    /** {@return le véhicule prédit, {@code null} sans} */
    public static AxionEntity vehicle() {
        return vehicle;
    }

    /**
     * {@return ce que les corrections ont porté de l'ensemble (ADR-171 D7), pour les essais : corrections reçues,
     * corrections à plusieurs états, octets d'états au total et au plus dans une correction, membres prédits au plus}
     */
    public static long[] ensembleStats() {
        return new long[] {ensembleCorrections, ensembleMulti, ensembleBytes, ensembleMaxBytes, ensembleMaxMembers};
    }

    /** {@return l'état du véhicule de la dernière correction réconciliée, copie ; {@code null} sans} */
    public static byte[] lastServerState() {
        return lastServerState == null ? null : lastServerState.clone();
    }

    /** {@return le monde prédit ouvert, {@code null} sans} Les essais y mesurent un rejeu. */
    public static PredictedWorld world() {
        return world;
    }

    private static Prediction loop(Connection connection) {
        if (loop == null) {
            AxionRuntime runtime = RuntimeAccess.get();
            AxionConfig config = runtime.outcome().config();
            double position = config.getFloat("net.prediction_tolerance_position_m");
            double rotation = config.getFloat("net.prediction_tolerance_rotation_rad");
            double velocity = config.getFloat("net.prediction_tolerance_velocity_ms");
            double energy = config.getFloat("net.prediction_tolerance_energy");
            double wear = config.getFloat("net.prediction_tolerance_wear");
            double wet = config.getFloat("net.prediction_tolerance_wet");
            // D5 : deux mondes natifs ne calculent pas au bit près ; un bloc d'état illisible ne vaut jamais l'autre.
            // ADR-171 D7 : l'état comparé est celui de l'ensemble, membre à membre ; l'observateur des essais voit le
            // véhicule seul, comme avant.
            loop = new Prediction(System::nanoTime, config.getInt("net.prediction_replay_budget_ns"),
                    EnsembleState.tolerance((predicted, server) -> {
                        AssemblyStateView.Errors errors = AssemblyStateView.errors(predicted, server);
                        return errors != null && errors.within(position, rotation, velocity, energy, wear, wet);
                    }));
            loop.observe((predicted, server) -> observer.accept(vehicleOf(predicted), vehicleOf(server)));
        }
        return loop;
    }

    /** {@return le handshake du serveur de la connexion du client, ou {@code null} sans connexion ni handshake} */
    private static ServerHandshake serverHandshake() {
        net.minecraft.client.multiplayer.ClientPacketListener listener = Minecraft.getInstance().getConnection();
        return listener == null ? null : AxionNetwork.clientServer(listener.getConnection());
    }

    /** {@return pourquoi la prédiction est coupée (D8), vide si elle ne l'est pas} */
    private static String refusal(Connection connection, Prediction prediction) {
        AxionRuntime runtime = RuntimeAccess.get();
        if (runtime == null || !runtime.isOperational()) {
            return "runtime natif inactif";
        }
        if (connection.isMemoryConnection()) {
            return "connexion en mémoire : le client partage le natif du serveur intégré (R-450)";
        }
        AxionConfig config = runtime.outcome().config();
        if (!config.getBoolean("net.prediction")) {
            return "net.prediction est faux";
        }
        ServerHandshake server = AxionNetwork.clientServer(connection);
        if (server == null || !server.predictionEnabled()) {
            return "le serveur ne la permet pas (server.allow_client_prediction)";
        }
        // ADR-214 D1 : la gravité ne se compare plus ; le monde prédit reçoit celle du serveur, par dimension.
        if (server.fixedDt() != (float) config.getFloat("sim.fixed_dt")
                || server.maxSubsteps() != config.getInt("sim.max_substeps")) {
            return "la simulation du client n'est pas celle du serveur (sim.fixed_dt " + server.fixedDt()
                    + ", sim.max_substeps " + server.maxSubsteps() + ")";
        }
        long maxPing = config.getInt("net.prediction_max_ping");
        // D8, précision 6e : coupée par sa latence, la prédiction ne se rouvre que sous une part du seuil — sans
        // marge, elle se coupait et se rouvrait au seuil même.
        boolean cutByPing = refusal.startsWith(PING_REFUSAL);
        double limit = cutByPing ? maxPing * config.getFloat("net.prediction_reenable_ratio") : maxPing;
        // A385 : le ping juge le lien ; l'attente d'une rafale dans la file du siège n'en est pas.
        if (prediction.pingMillis() > limit) {
            return String.format(java.util.Locale.ROOT, PING_REFUSAL + "%.0f ms, au-delà de %s (%.0f ms)",
                    prediction.pingMillis(), cutByPing
                            ? "net.prediction_reenable_ratio × net.prediction_max_ping" : "net.prediction_max_ping",
                    limit);
        }
        double maxCorrections = config.getFloat("net.prediction_max_corrections");
        if (correctionRate.cut(maxCorrections)) {
            return String.format(java.util.Locale.ROOT, "%.0f %% des %d dernières corrections ont démenti la"
                    + " prédiction, au-delà de net.prediction_max_corrections (%.0f %%) ; elle se retente dans %d"
                    + " corrections", correctionRate.cutRate() * 100, CorrectionRate.WINDOW, maxCorrections * 100,
                    CorrectionRate.WINDOW);
        }
        return "";
    }

    /**
     * {@return vrai si le véhicule, ou un membre de son ensemble, touche à l'état du serveur une section dont le client n'a
     * pas le chunk, ou en touchera une d'ici le présent du client} Elle serait pleine dans le monde prédit (R-640), et le
     * véhicule en serait expulsé : à l'arrivée d'un joueur, et après une téléportation, le véhicule précède souvent son
     * chunk (bond du 2026-12-23).
     */
    private static boolean blind(CorrectionMessage correction, AxionEntity assembly, ClientLevel level,
            Prediction prediction) {
        ClientTiles ground = vehicle == assembly ? tiles : new ClientTiles(level, RuntimeAccess.get());
        double ahead = Math.max(0.0, prediction.latencyMillis()) / 1000.0;
        for (CorrectionMessage.State state : correction.states()) {
            double[] position = AssemblyStateView.position(state.bytes());
            AssemblyStateView.Root root = AssemblyStateView.root(state.bytes());
            if (position != null && root != null && level.getEntity(state.entity()) instanceof AxionEntity body
                    && ground.blind(body, position, root.linear(), ahead)) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@return vrai si ce client a compilé la definition de chaque assembly à portée des proxies} Une voisine non compilée
     * n'a pas de proxy : une voie manquait au monde prédit, et l'engin posé dessus tombait à travers jusqu'à la correction
     * suivante (A295). Une definition refusée n'est plus au registre : elle ne fait pas attendre. Ne vaut qu'à l'ouverture :
     * une voisine qui arrive ensuite ne coupe rien.
     */
    private static boolean neighboursCompiled(AxionEntity assembly, ClientLevel level) {
        AxionRuntime runtime = RuntimeAccess.get();
        double radius = runtime.outcome().config().getFloat("net.prediction_proxy_radius");
        for (AxionEntity other : level.getEntitiesOfClass(AxionEntity.class, assembly.getBoundingBox().inflate(radius),
                other -> other != assembly && other.isAlive())) {
            Definition definition = other.readDefinition();
            if (definition != null && runtime.compiledDefinition(definition.id()).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    /** Dit au journal un changement de cause, une fois par changement (D8). */
    private static void report(String why) {
        if (why.equals(refusal)) {
            return;
        }
        if (why.isEmpty()) {
            LOGGER.info("AXION : prédiction rétablie");
        } else {
            LOGGER.info("AXION : prédiction coupée — {}", why);
        }
        refusal = why;
    }

    /** Une piste avance d'un pas : le pas d'une entrée neuve, le premier après une acceptation, ou un pas rejoué. */
    private static void advance(PredictedTrack track, long sequence, AssemblyState pose, double now,
            boolean afterAcceptance) {
        if (afterAcceptance) {
            track.advanceAfterAcceptance(sequence, pose, now);
        } else if (liveStep) {
            track.advance(sequence, pose, now);
        } else {
            track.replay(sequence, pose, now);
        }
    }

    /** {@return l'état du véhicule dans l'état d'un ensemble ; l'état tel quel s'il est illisible} */
    private static byte[] vehicleOf(byte[] ensembleState) {
        if (ensembleState == null) {
            return null;
        }
        try {
            List<EnsembleState.Member> ensemble = EnsembleState.decode(ensembleState);
            return ensemble.isEmpty() ? ensembleState : ensemble.get(0).state();
        } catch (dev.axion.net.MalformedPacketException malformed) {
            return ensembleState;
        }
    }

    /**
     * Le monde prédit suit l'ensemble que porte la correction (ADR-171 D7) : un membre qui y entre est exclu des proxies,
     * puis créé dynamique au pas où son proxy est parti ; un membre qui en sort est retiré, et reste exclu des proxies un
     * pas encore. Les attaches entre ses assemblies y sont posées avec les réglages que le serveur a répliqués (Q8), et
     * défaites quand elles ne le sont plus.
     */
    private static void followEnsemble(ClientLevel level, CorrectionMessage correction) {
        notProxies.removeAll(leaving);
        leaving.clear();
        java.util.Set<Integer> wanted = new java.util.TreeSet<>();
        for (CorrectionMessage.State state : correction.states().subList(1, correction.states().size())) {
            wanted.add(state.entity());
        }
        for (Integer gone : new java.util.ArrayList<>(members.keySet())) {
            if (!wanted.contains(gone)) {
                world.removeMember(gone);
                builds.forget(gone);
                members.remove(gone).entity().predictWith(null);
                speedLimits.forget(gone);
                ownScales.forget(gone);
                loads.forget(gone);
                water.forget(gone);
                propellers.forget(gone);
                gimbals.forget(gone);
                retracts.forget(gone);
                motors.forget(gone);
                surfaceCommands.forget(gone);
                modelRails.forget(gone);
                legCommands.forget(gone);
                leaving.add(gone);
            }
        }
        AxionRuntime runtime = RuntimeAccess.get();
        for (int id : wanted) {
            notProxies.add(id);
            if (members.containsKey(id) || proxies.holds(id)
                    || !(level.getEntity(id) instanceof AxionEntity entity)) {
                continue;
            }
            Definition definition = entity.readDefinition();
            DefinitionCompiler.Summary summary = definition == null ? null
                    : runtime.compiledDefinition(definition.id().toString()).orElse(null);
            if (summary == null) {
                continue;
            }
            Quaternionf rotation = entity.orientation();
            world.addMember(id, new double[] {entity.getX(), entity.getY(), entity.getZ()},
                    new float[] {rotation.x(), rotation.y(), rotation.z(), rotation.w()}, definition.hash());
            PredictedTrack memberTrack = new PredictedTrack(Interpolation.of(runtime.outcome().config()));
            members.put(id, new Member(entity, memberTrack, summary.rootNode(), new SentParameters()));
            builds.built(id, definition);
            entity.predictWith(memberTrack);
        }
        // Les attaches entre le véhicule et ses membres prédits, et celles d'un membre au monde.
        java.util.Set<Integer> present = new java.util.HashSet<>(members.keySet());
        present.add(vehicle.getId());
        java.util.Set<Integer> still = new java.util.HashSet<>();
        for (int id : present) {
            AxionEntity from = id == vehicle.getId() ? vehicle : members.get(id).entity();
            for (AssemblyState.Link link : from.receivedLinks().links()) {
                if (!link.anchored() && !present.contains(link.other()) || link.setting().id() == 0) {
                    continue;
                }
                still.add(link.setting().id());
                if (attached.contains(link.setting().id())) {
                    continue;
                }
                SimCommandStream.AttachRequest request = request(from, link, level);
                if (request != null) {
                    world.attach(request);
                    attached.add(link.setting().id());
                }
            }
        }
        for (Integer gone : new java.util.ArrayList<>(attached)) {
            if (!still.contains(gone)) {
                world.detach(gone);
                attached.remove(gone);
                feeds.forget(gone);
            }
        }
    }

    /**
     * Ce qui coule à travers les attaches du monde prédit (ADR-229, CAP-102), résolu comme au serveur : les deux
     * definitions, les paramètres annoncés, et pour le véhicule ses variables du tick.
     */
    private static void encodeFeeds(SimCommandStream out) {
        if (attached.isEmpty()) {
            feeds.clear();
            return;
        }
        java.util.Map<Integer, dev.axion.definition.EnergyFeeds.Wire> wanted = new java.util.TreeMap<>();
        java.util.Set<Integer> present = new java.util.TreeSet<>(members.keySet());
        present.add(vehicle.getId());
        for (int id : present) {
            AxionEntity from = predictedEntity(id);
            for (AssemblyState.Link link : from.receivedLinks().links()) {
                if (link.anchored() || !attached.contains(link.setting().id()) || !present.contains(link.other())) {
                    continue;
                }
                AxionEntity other = predictedEntity(link.other());
                List<dev.axion.definition.SocketTable.Spec> mine = from.sockets().sockets();
                List<dev.axion.definition.SocketTable.Spec> theirs = other.sockets().sockets();
                if (link.socket() < mine.size() && link.otherSocket() < theirs.size()) {
                    wanted.put(link.setting().id(), dev.axion.forge.AttachmentRuntime.feedsBetween(from,
                            mine.get(link.socket()), tableOf(from), other, theirs.get(link.otherSocket()),
                            tableOf(other)));
                }
            }
        }
        feeds.encode(wanted, out);
    }

    /** {@return les paramètres d'une assembly prédite, aux variables que son monde prédit tient ce tick} */
    private static dev.axion.entity.AssemblyParameters tableOf(AxionEntity entity) {
        return entity.predictedParameters(entity == vehicle ? tickVariables() : receivedValues(entity));
    }

    /** {@return la commande qui pose dans le monde prédit l'attache répliquée {@code link} ; {@code null} sans repère} */
    private static SimCommandStream.AttachRequest request(AxionEntity from, AssemblyState.Link link, ClientLevel level) {
        List<dev.axion.definition.SocketTable.Spec> sockets = from.sockets().sockets();
        if (link.socket() >= sockets.size()) {
            return null;
        }
        float[] aFrame = from.socketFrame(sockets.get(link.socket()).node());
        if (aFrame == null) {
            return null;
        }
        int bIndex = 0;
        int bGeneration = 0;
        int bNode = 0;
        float[] bFrame = new float[7];
        double[] anchor = new double[3];
        if (link.anchored()) {
            anchor = new double[] {link.anchorX(), link.anchorY(), link.anchorZ()};
        } else {
            if (!(level.getEntity(link.other()) instanceof AxionEntity other)
                    || link.otherSocket() >= other.sockets().sockets().size()) {
                return null;
            }
            float[] frame = other.socketFrame(other.sockets().sockets().get(link.otherSocket()).node());
            if (frame == null) {
                return null;
            }
            bIndex = other.getId();
            bGeneration = PredictedWorld.GENERATION;
            bNode = (int) frame[0];
            bFrame = java.util.Arrays.copyOfRange(frame, 1, 8);
        }
        AssemblyState.Setting setting = link.setting();
        return new SimCommandStream.AttachRequest(setting.id(), link.kind(), from.getId(), PredictedWorld.GENERATION,
                (int) aFrame[0], java.util.Arrays.copyOfRange(aFrame, 1, 8), bIndex, bGeneration, bNode, bFrame,
                anchor, setting.maxForce(), setting.maxTorque(), setting.cone(), setting.length(),
                setting.minLength(), setting.maxLength(), setting.speed());
    }

    private static boolean open(AxionEntity assembly, ClientLevel level) {
        close();
        AxionRuntime runtime = RuntimeAccess.get();
        Definition definition = assembly.readDefinition();
        DefinitionCompiler.Summary summary = definition == null ? null
                : runtime.compiledDefinition(definition.id().toString()).orElse(null);
        if (summary == null) {
            return false;
        }
        runtime.markPhysicsMaterialsChanged();
        runtime.clientDistanceScale().markChanged();
        runtime.clientEnvironment().markChanged();
        // ADR-207 D5, A178 : un monde prédit neuf n'a reçu aucun relief.
        TerrainColumns.CLIENT.markChanged();
        tiles = new ClientTiles(level, runtime);
        dev.axion.forge.RailOverlay.publishClient(tiles.rails(), tiles.dimension());
        proxies = new ClientProxies(runtime, tiles.dimension());
        Quaternionf rotation = assembly.orientation();
        world = PredictedWorld.open(new NativeSimulation(runtime.outcome().context()),
                runtime.takePhysicsMaterialsIfChanged(), assembly.getId(), tiles.dimension(),
                new double[] {assembly.getX(), assembly.getY(), assembly.getZ()},
                new float[] {rotation.x(), rotation.y(), rotation.z(), rotation.w()}, definition.hash());
        vehicle = assembly;
        rootNode = summary.rootNode();
        builds.built(assembly.getId(), definition);
        lastStep = null;
        lastRoot = null;
        trail.clear();
        appliedInputs.clear();
        irreconcilable = false;
        track = new PredictedTrack(Interpolation.of(runtime.outcome().config()));
        pacing = new dev.axion.net.InputPacing();
        variables = predictedVariables(assembly);
        forgetBodyState();
        surfaces.clear();
        AxionConfig config = runtime.outcome().config();
        control = new dev.axion.entity.PredictedControl(new dev.axion.entity.ControllerRunner.Limits(
                config.getInt("vehicle.controller_budget_ns"), (int) config.getInt("vehicle.controller_strikes")),
                System::nanoTime);
        if (variables != null) {
            // Le garde du serveur (ADR-167 D4) : une bascule qui sortirait un paramètre de ses bornes est refusée.
            variables.variables().guard((index, next) -> {
                dev.axion.entity.AssemblyParameters table = assembly.predictedParameters(variables.values());
                return table == null ? null : table.refusal(index, next);
            });
        }
        assembly.predictWith(track);
        loop.reset();
        LOGGER.info("AXION : prédiction : monde prédit ouvert pour {} (entité {})", definition.id(), assembly.getId());
        return true;
    }

    private static void close() {
        if (world == null) {
            return;
        }
        PredictedWorld closing = world;
        ClientTiles released = tiles;
        ClientProxies releasedProxies = proxies;
        dev.axion.forge.RailOverlay.publishClient(null, 0L);
        world = null;
        tiles = null;
        proxies = null;
        if (vehicle != null) {
            vehicle.predictWith(null);
        }
        if (vehicle != null) {
            vehicle.predictView(null);
        }
        for (Member member : members.values()) {
            member.entity().predictWith(null);
        }
        members.clear();
        speedLimits.clear();
        ownScales.clear();
        loads.clear();
        water.clear();
        propellers.clear();
        gimbals.clear();
        retracts.clear();
        motors.clear();
        surfaceCommands.clear();
        modelRails.clear();
        legCommands.clear();
        controllerLegs = dev.axion.definition.LegCommands.Orders.NONE;
        controllerJoints = java.util.Map.of();
        builds.clear();
        notProxies.clear();
        leaving.clear();
        attached.clear();
        feeds.clear();
        vehicle = null;
        acceptedSinceStep = false;
        if (track != null) {
            trackSnaps += track.snaps();
            trackLargestCorrection = Math.max(trackLargestCorrection, track.largestCorrection());
        }
        track = null;
        pacing = null;
        variables = null;
        control = null;
        stateBefore = null;
        resultBefore = null;
        settled = null;
        surfaces.clear();
        sentTorques = null;
        sentTrackTorques = null;
        sentThrusters = null;
        sentSurfaces = null;
        sentEnvelopes = null;
        irreconcilable = false;
        lastStep = null;
        lastRoot = null;
        trail.clear();
        appliedInputs.clear();
        if (loop != null) {
            loop.reset();
        }
        try {
            // ADR-207 D5, A178 : le relief part avec le monde prédit ; un monde solo ouvert ensuite n'en hérite pas.
            closing.close(released.releaseAll().merge(releasedProxies.releaseAll())
                    .setTerrainColumns(released.dimension(), true, new int[0]));
            TerrainColumns.CLIENT.markChanged();
        } catch (RuntimeException | LinkageError failure) {
            LOGGER.error("AXION : prédiction : monde prédit mal fermé — {}", failure.toString());
        }
        LOGGER.info("AXION : prédiction : monde prédit fermé");
    }

    /**
     * {@return les variables prédites d'un véhicule, parties de celles que son dernier snapshot porte ; {@code null} s'il
     * n'en déclare pas}
     */
    private static dev.axion.entity.PredictedVariables predictedVariables(AxionEntity assembly) {
        dev.axion.definition.Seating seating = assembly.declaredSeating();
        if (seating == null || seating.variables().size() == 0) {
            return null;
        }
        AssemblyState.VariableValues received = assembly.receivedVariables();
        double[] values = new double[seating.variables().size()];
        long mask = 0L;
        if (received.count() == values.length) {
            for (int i = 0; i < values.length; i++) {
                values[i] = received.value(i);
            }
            mask = received.mask();
        }
        return new dev.axion.entity.PredictedVariables(seating.variables(), values, mask);
    }

    /** {@return les variables du tick : prédites, ou reçues pour un véhicule qui n'en prédit pas} */
    private static double[] tickVariables() {
        return variables != null ? variables.values() : receivedValues(vehicle);
    }

    /** {@return les variables reçues pour cette assembly, une par variable déclarée} */
    private static double[] receivedValues(AxionEntity assembly) {
        AssemblyState.VariableValues received = assembly.receivedVariables();
        double[] values = new double[received.count()];
        for (int i = 0; i < values.length; i++) {
            values[i] = received.value(i);
        }
        return values;
    }

    /** {@return les regards de la trame prédite ; vide sans sièges compilés} */
    private static float[] predictedGazes(VehicleInput input) {
        dev.axion.definition.Seating seating = vehicle.declaredSeating();
        return seating == null ? new float[0]
                : SeatAim.gazes(seating.seats(), localSeat(vehicle), input.gaze(), vehicle.receivedReadings());
    }

    /**
     * Les contrôleurs du véhicule prédit, pour un tick (ADR-168 D6, ADR-167 D9) : sur l'état du début du tick, après
     * l'entrée ; leurs écritures vont aux variables prédites, leurs modificateurs aux paramètres prédits, leurs couples
     * au monde prédit. La vue est aussi celle que {@code VehicleControl.state()} rend au client.
     *
     * @param input l'entrée du tick
     * @return l'envoi des couples de roue, s'ils ont changé ; vide sinon
     */
    /**
     * La trame des sources lues par un contrôleur prédit (ADR-173 D1) : l'état du tick prédit — roues, régime, vitesse,
     * entrée, variables —, ce que le client sait du reste du véhicule — charge et drapeaux dessinés, sièges, attaches —
     * et son propre niveau au point du véhicule. Un écart avec le serveur est une fausse prédiction ordinaire.
     */
    private static dev.axion.render.ProceduralTracks.Frame predictedFrame(dev.axion.entity.VehicleSnapshot view,
            double[] values, VehicleInput input) {
        List<dev.axion.net.Interpolation.WheelPose> wheels = new java.util.ArrayList<>(view.wheels().size());
        // ADR-176 D4 : l'usure du pneu est celle que le serveur a envoyée, comme la charge et les drapeaux du moteur.
        java.util.List<dev.axion.net.Interpolation.WheelPose> shownWheels = vehicle.renderPose(1f).wheels();
        int rank = 0;
        for (dev.axion.api.vehicle.WheelView wheel : view.wheels()) {
            float wear = rank < shownWheels.size() ? shownWheels.get(rank).wear() : 0f;
            rank++;
            wheels.add(new dev.axion.net.Interpolation.WheelPose((float) wheel.compression(), (float) wheel.spin(),
                    (float) wheel.steer(), wheel.grounded(), wear, (float) wheel.retraction()));
        }
        dev.axion.net.Interpolation.VehiclePose shown = vehicle.renderPose(1f).vehicle();
        // Les sources lisent l'état du début du tick, comme au serveur (ADR-173 D1) : l'entrée du pas d'avant, et la
        // direction que le natif a posée à ce pas-là, non celle que le conducteur demande à celui-ci.
        dev.axion.physics.VehicleReport report = resultBefore == null ? null
                : dev.axion.net.PredictedStates.vehicleReport(resultBefore, world.handle(), PredictedWorld.GENERATION);
        VehicleInput read = dev.axion.entity.PredictedControl.sourceInput(appliedInputs.get(stepSequence - 1), input,
                report == null ? null : report.steer());
        dev.axion.net.Interpolation.VehiclePose pose = new dev.axion.net.Interpolation.VehiclePose(
                dev.axion.entity.PredictedControl.sourceRpm((float) view.rpm()),
                shown.load(), view.gear(), shown.flags(), read.throttle(), read.brake(), read.steer(),
                read.handbrake(), (float) Math.abs(view.speed()), (float) view.speed(), shown.store0(),
                shown.store1(), shown.store2(), shown.store3(), shown.wet(), shown.motors(), shown.thrusters(),
                read.pitch(), read.roll(), read.yaw(), shown.shaftRpm());
        float[] floats = new float[values.length];
        // ADR-174 D2 : une variable par siège ne se prédit pas ; elle se lit telle que le serveur l'a envoyée.
        dev.axion.net.AssemblyState.VariableValues received = vehicle.receivedVariables();
        float[][] seats = new float[values.length][];
        for (int i = 0; i < values.length; i++) {
            if (received.perSeat(i)) {
                seats[i] = received.seats()[i];
            } else {
                floats[i] = (float) values[i];
            }
        }
        long mask = values.length == 64 ? -1L : (1L << values.length) - 1L;
        net.minecraft.world.level.Level level = vehicle.level();
        net.minecraft.core.BlockPos at = net.minecraft.core.BlockPos.containing(vehicle.getX(), vehicle.getY(),
                vehicle.getZ());
        long tick = level.getGameTime();
        return new dev.axion.render.ProceduralTracks.Frame(wheels, vehicle.wheelSpin().angles(), pose,
                new dev.axion.net.AssemblyState.VariableValues(values.length, mask, floats, seats),
                vehicle.seatsOccupied(), tick * dev.axion.net.ServerClock.TICK_MILLIS / 1000.0,
                dev.axion.render.ProceduralTracks.worldTime(level.getDayTime()),
                level.getBrightness(net.minecraft.world.level.LightLayer.SKY, at), level.getRainLevel(1f),
                vehicle.socketReadings(), localSeat(vehicle), vehicle.sensorState())
                // ADR-208 D4 : le regard du siège prédit est celui de l'entrée de ce pas ; les autres, reçus du serveur.
                .withGazes(predictedGazes(input))
                .withParameters(() -> dev.axion.render.ProceduralTracks.ParameterValues.of(
                        vehicle.predictedParameters(values)))
                .withMotion(() -> vehicle.withWater(predictedMotion().withEnvironment(vehicle.environmentHere(),
                        stepServerTick).withLoads(vehicle.announcedLoadMasses())
                        .withMovingSurfaces(vehicle.movingSurfaceReadings())
                        .withLegStates(vehicle.currentLegs(), vehicle.legSpec().legs().size())),
                        resultBefore != null ? java.util.Map.of() : vehicle.receivedReadings());
    }

    /**
     * Les corps et les joints que lit un contrôleur prédit (ADR-204 D5) : ceux du dernier pas prédit, comme au serveur ;
     * après une restauration, sans pas encore, ceux que le client dessine, les lectures reçues en plus.
     */
    private static dev.axion.render.Motion predictedMotion() {
        dev.axion.definition.Definition definition = vehicle.readDefinition();
        // ADR-216 D4 : la consigne appliquée est la dernière envoyée au monde prédit, comme celle du serveur.
        java.util.Map<Integer, dev.axion.render.Motion.Setpoint> setpoints =
                dev.axion.render.Motion.setpoints(vehicle.commandedMotors(), motors.last(world.handle()));
        if (resultBefore == null || definition == null) {
            return vehicle.seenMotion(vehicle.renderPose(1f)).withSetpoints(setpoints);
        }
        return dev.axion.net.PredictedStates.motion(resultBefore, world.handle(), PredictedWorld.GENERATION, rootNode,
                dev.axion.render.Motion.bodyNodes(definition.root(), vehicle.assetNodeNames()),
                dev.axion.render.Motion.jointCount(definition.root()))
                .withSetpoints(setpoints)
                // ADR-215 D7 : l'équilibre du pas prédit, comme au serveur.
                .withBalance(dev.axion.net.PredictedStates.vehicleReport(resultBefore, world.handle(),
                        PredictedWorld.GENERATION), dev.axion.render.Motion.balanceDeclared(definition.root()))
                // ADR-218 D10 : les bogies du pas prédit, comme au serveur.
                .withBogies(dev.axion.net.PredictedStates.bogieReports(resultBefore, world.handle(),
                        PredictedWorld.GENERATION))
                // ADR-217 D6 : les chenilles du pas prédit, comme au serveur.
                .withTracks(dev.axion.net.PredictedStates.trackReports(resultBefore, world.handle(),
                        PredictedWorld.GENERATION))
                // ADR-214 D4 : les surfaces à incidence du pas prédit, comme au serveur.
                .withSurfaces(dev.axion.net.PredictedStates.surfaceReports(resultBefore, world.handle(),
                        PredictedWorld.GENERATION))
                // ADR-214 D7 : les enveloppes du pas prédit, comme au serveur.
                .withEnvelopes(dev.axion.net.PredictedStates.envelopeReports(resultBefore, world.handle(),
                        PredictedWorld.GENERATION))
                // ADR-214 D6 : la température du moteur et des propulseurs du pas prédit, comme au serveur.
                .withThermals(dev.axion.net.PredictedStates.thermalReports(resultBefore, world.handle(),
                        PredictedWorld.GENERATION))
                // ADR-214 D8 : le sillage subi au pas prédit, comme au serveur.
                .withWake(dev.axion.net.PredictedStates.wakeReduction(resultBefore, world.handle(),
                        PredictedWorld.GENERATION));
    }

    /** {@return le siège qu'occupe le joueur local dans cette assembly, -1 sans} Ce que lit {@code var.<nom>}. */
    static int localSeat(AxionEntity assembly) {
        net.minecraft.world.entity.player.Player local = net.minecraft.client.Minecraft.getInstance().player;
        return local == null ? -1 : assembly.seatOf(local);
    }

    private static SimCommandStream control(VehicleInput input) {
        SimCommandStream out = new SimCommandStream();
        controllerJoints = java.util.Map.of();
        controllerLegs = dev.axion.definition.LegCommands.Orders.NONE;
        double[] values = tickVariables();
        dev.axion.entity.AssemblyParameters table = vehicle.predictedParameters(values);
        if (table == null) {
            return out;
        }
        List<dev.axion.definition.VehicleExtensions.Controller> attached = vehicle.runnableControllers();
        if (attached.isEmpty() && sentTorques == null && sentTrackTorques == null && !torquesUnknown
                && !vehicle.commandsThrusters()
                && vehicle.surfaceNames().isEmpty() && vehicle.envelopeNames().isEmpty()
                && !vehicle.commandsRotors()) {
            table.control(List.of());
            return out;
        }
        dev.axion.entity.VehicleSnapshot view = predictedView(values, table, input);
        if (view == null) {
            return out;
        }
        dev.axion.entity.VehicleSnapshot seen = view;
        // ADR-219 D9 : les pattes aussi, aux poses du dernier pas prédit : un contrôleur lit la même vue qu'au serveur.
        view = view.withSources(vehicle.sources(() -> predictedFrame(seen, values, input)))
                .withLegs(vehicle.legSpec().legs(), vehicle.legSpec().gaits(),
                        () -> vehicle.legContacts(predictedMotion().bodies()));
        vehicle.predictView(view);
        dev.axion.entity.ControllerRunner.Outcome outcome =
                control.run(attached, view, vehicle.declaredBodyNames(), vehicle.jointTable(), vehicle.legSpec(), vehicle.trackNames());
        // R-1770 : un contrôleur désactivé chez ce client se nomme à son journal, comme au serveur.
        for (String line : outcome.journal()) {
            try (var ignored = dev.axion.diag.LogCapture.blaming(outcome.modOf(line).orElse(""))) {
                LOGGER.warn("AXION : prédiction : {}", line);
            }
        }
        controllerJoints = outcome.joints();
        controllerLegs = outcome.legs();
        if (variables != null) {
            for (dev.axion.entity.ControllerRunner.Write write : outcome.writes()) {
                int index = variables.variables().declared().indexOf(write.variable());
                if (index >= 0) {
                    try {
                        variables.variables().set(index, write.value(), "contrôleur " + write.controller());
                    } catch (IllegalArgumentException refused) {
                        // Le serveur l'écarte de même, et le dit : rien à journaliser ici.
                    }
                }
            }
            table = vehicle.predictedParameters(variables.values());
        }
        table.control(outcome.modifiers());
        float[] torques = outcome.torques();
        boolean zero = true;
        for (float torque : torques) {
            zero &= torque == 0f;
        }
        boolean silent = sentTorques == null && zero && !torquesUnknown;
        if (!silent && (sentTorques == null || torquesUnknown || !java.util.Arrays.equals(sentTorques, torques))) {
            out.setWheelTorques(world.handle(), PredictedWorld.GENERATION, torques);
        }
        sentTorques = zero ? null : torques;
        // ADR-217 D3 : le couple de chaque chenille, posé au monde prédit comme au serveur.
        float[] trackTorques = outcome.trackTorques();
        boolean trackZero = true;
        for (float torque : trackTorques) {
            trackZero &= torque == 0f;
        }
        boolean trackSilent = sentTrackTorques == null && trackZero && !torquesUnknown;
        if (!trackSilent && (sentTrackTorques == null || torquesUnknown
                || !java.util.Arrays.equals(sentTrackTorques, trackTorques))) {
            out.setTrackTorques(world.handle(), PredictedWorld.GENERATION, trackTorques);
        }
        sentTrackTorques = trackZero ? null : trackTorques;
        // ADR-204 D7 : les forces des contrôleurs sur les corps, posées au monde prédit comme au serveur ; elles valent
        // le prochain pas, et partent à chaque tick où il y en a.
        if (!outcome.forces().isEmpty()) {
            out.setBodyForces(world.handle(), PredictedWorld.GENERATION,
                    SimCommandStream.BodyForce.of(outcome.forces()));
        }
        vehicle.controllerForces(outcome.forces());
        // ADR-204 D2 : la commande de chaque propulseur lié à une source, lue comme au serveur sur l'état du début du tick.
        float[] commands = vehicle.thrusterCommands(view::source);
        if (commands != null && (torquesUnknown || !java.util.Arrays.equals(sentThrusters, commands))) {
            out.setThrusters(world.handle(), PredictedWorld.GENERATION, commands, null);
            sentThrusters = commands;
        }
        // ADR-214 D4 : la commande et les facteurs de chaque surface à incidence, comme au serveur.
        float[] surfaces = vehicle.surfaceEntries(view::source, table);
        if (surfaces != null && (torquesUnknown || !java.util.Arrays.equals(sentSurfaces, surfaces))) {
            out.setSurfaces(world.handle(), PredictedWorld.GENERATION, surfaces);
            sentSurfaces = surfaces;
        }
        // ADR-214 D7 : la commande du brûleur et le volume de chaque enveloppe, comme au serveur.
        float[] envelopes = vehicle.envelopeEntries(view::source, table);
        if (envelopes != null && (torquesUnknown || !java.util.Arrays.equals(sentEnvelopes, envelopes))) {
            out.setEnvelopes(world.handle(), PredictedWorld.GENERATION, envelopes);
            sentEnvelopes = envelopes;
        }
        // ADR-214 D5 : le cyclique d'un rotor lié à une source, lu comme au serveur.
        if (vehicle.commandsRotors()) {
            propellers.encodeRotors(java.util.Map.of(world.handle(),
                    dev.axion.definition.Rotors.commanded(vehicle.rotors(), view::source)),
                    PredictedWorld.GENERATION, out);
        }
        torquesUnknown = false;
        return out;
    }

    /**
     * {@return la vue du véhicule prédit au début du tick ; {@code null} avant tout état} Après un pas prédit, sa
     * collecte, comme au serveur ; après une restauration, le bloc du serveur.
     */
    private static dev.axion.entity.VehicleSnapshot predictedView(double[] values,
            dev.axion.entity.AssemblyParameters table, VehicleInput input) {
        if (resultBefore != null) {
            return dev.axion.entity.PredictedControl.view(resultBefore, world.handle(), PredictedWorld.GENERATION,
                    rootNode, vehicle.wheelNodes(), variableNames(), values, table, input, surfaces.current(),
                    vehicle.receivedWet());
        }
        return stateBefore == null ? null
                : dev.axion.entity.PredictedControl.view(stateBefore, settled, vehicle.wheelNodes(), variableNames(),
                        values, table, input, surfaces.current());
    }

    /**
     * {@return l'envoi au monde prédit des consignes des moteurs de joint de ce pas qui ont changé (ADR-216 D3) ; vide
     * sinon} La règle du serveur : pour le véhicule, les commandes de ses contrôleurs, celles que l'API a annoncées, ses
     * sources prédites et ses paramètres prédits ; pour chaque autre assembly de l'ensemble, les commandes annoncées, ses
     * sources telles que le client les connaît et ses paramètres — ses contrôleurs ne se prédisent pas.
     */
    private static SimCommandStream jointMotors(VehicleInput input) {
        SimCommandStream out = new SimCommandStream();
        double[] values = tickVariables();
        jointMotors(out, world.handle(), vehicle, vehicle.predictedParameters(values), controllerJoints, () -> {
            dev.axion.entity.AssemblyParameters table = vehicle.predictedParameters(values);
            dev.axion.entity.VehicleSnapshot view = table == null ? null : predictedView(values, table, input);
            return view == null ? name -> Double.NaN
                    : vehicle.sources(() -> predictedFrame(view, values, input));
        });
        members.forEach((id, member) -> {
            AxionEntity entity = member.entity();
            jointMotors(out, id, entity, entity.predictedParameters(receivedValues(entity)), java.util.Map.of(),
                    () -> entity.sources(() -> memberFrame(id, entity, member.rootNode())));
        });
        return out;
    }

    /**
     * {@return l'envoi au monde prédit de la commande des pattes de ce pas, si elle a changé (ADR-219 D9) ; vide sinon} La
     * règle du serveur : pour le véhicule, les demandes de ses contrôleurs et ses sources prédites ; pour chaque autre
     * assembly de l'ensemble, ses sources telles que le client les connaît — ses contrôleurs ne se prédisent pas.
     */
    private static SimCommandStream legCommands(VehicleInput input) {
        SimCommandStream out = new SimCommandStream();
        if (vehicle.legSpec().declared()) {
            double[] values = tickVariables();
            legCommands.send(out, world.handle(), PredictedWorld.GENERATION,
                    vehicle.legCommand(legCommands.last(world.handle()), controllerLegs, () -> {
                        dev.axion.entity.AssemblyParameters table = vehicle.predictedParameters(values);
                        dev.axion.entity.VehicleSnapshot view = table == null ? null : predictedView(values, table, input);
                        return view == null ? name -> Double.NaN
                                : vehicle.sources(() -> predictedFrame(view, values, input));
                    }, source -> { }));
        }
        members.forEach((id, member) -> {
            AxionEntity entity = member.entity();
            if (entity.legSpec().declared()) {
                legCommands.send(out, id, PredictedWorld.GENERATION, entity.legCommand(legCommands.last(id),
                        dev.axion.definition.LegCommands.Orders.NONE,
                        () -> entity.sources(() -> memberFrame(id, entity, member.rootNode())), source -> { }));
            }
        });
        return out;
    }

    /**
     * {@return l'envoi au monde prédit de l'escamotage des roues de l'ensemble (CAP-100, ADR-228) ; vide si rien ne change}
     * La règle du serveur : pour le véhicule, ses sources prédites ; pour chaque autre assembly de l'ensemble, ses sources
     * telles que le client les connaît. La position vient du bloc d'état restauré, jamais d'ici.
     */
    private static SimCommandStream retractions(VehicleInput input) {
        SimCommandStream out = new SimCommandStream();
        retractions(out, world.handle(), vehicle, () -> {
            double[] values = tickVariables();
            dev.axion.entity.AssemblyParameters table = vehicle.predictedParameters(values);
            dev.axion.entity.VehicleSnapshot view = table == null ? null : predictedView(values, table, input);
            return view == null ? name -> Double.NaN
                    : vehicle.sources(() -> predictedFrame(view, values, input));
        });
        members.forEach((id, member) -> {
            AxionEntity entity = member.entity();
            retractions(out, id, entity, () -> entity.sources(() -> memberFrame(id, entity, member.rootNode())));
        });
        return out;
    }

    private static void retractions(SimCommandStream out, int handle, AxionEntity assembly,
            java.util.function.Supplier<java.util.function.ToDoubleFunction<String>> sources) {
        retracts.geometry(out, handle, PredictedWorld.GENERATION, assembly.retracts());
        // Une source illisible est ignorée : le serveur, lui, le dit au journal.
        retracts.commands(out, handle, PredictedWorld.GENERATION,
                assembly.retractionOrders(retracts.last(handle), sources, source -> { }), null);
    }

    private static void jointMotors(SimCommandStream out, int handle, AxionEntity assembly,
            dev.axion.entity.AssemblyParameters table,
            java.util.Map<String, dev.axion.api.assembly.JointCommand> controllers,
            java.util.function.Supplier<java.util.function.ToDoubleFunction<String>> sources) {
        List<dev.axion.definition.JointMotors.Motor> commanded = assembly.commandedMotors();
        if (commanded.isEmpty()) {
            return;
        }
        // Une source illisible est ignorée : le serveur, lui, le dit au journal.
        dev.axion.definition.JointMotors.Order[] orders = dev.axion.definition.JointMotors.orders(commanded,
                motors.last(handle), AxionEntity.parameterReader(table), assembly.announcedJointCommands(), controllers,
                sources, source -> { });
        // La position d'un corps prédit neuf vient du bloc d'état restauré, pas d'une consigne.
        motors.send(out, handle, PredictedWorld.GENERATION, orders, joint -> Double.NaN);
    }

    /**
     * La trame des sources d'un membre de l'ensemble : ce que le client en dessine, ses corps et ses joints du dernier
     * pas prédit.
     */
    private static dev.axion.render.ProceduralTracks.Frame memberFrame(int handle, AxionEntity entity,
            int memberRootNode) {
        AxionEntity.RenderPose pose = entity.renderPose(1f);
        net.minecraft.world.level.Level level = entity.level();
        net.minecraft.core.BlockPos at = net.minecraft.core.BlockPos.containing(pose.x(), pose.y(), pose.z());
        return new dev.axion.render.ProceduralTracks.Frame(pose.wheels(), entity.wheelSpin().angles(), pose.vehicle(),
                pose.variables(), entity.seatsOccupied(),
                level.getGameTime() * dev.axion.net.ServerClock.TICK_MILLIS / 1000.0,
                dev.axion.render.ProceduralTracks.worldTime(level.getDayTime()),
                level.getBrightness(net.minecraft.world.level.LightLayer.SKY, at), level.getRainLevel(1f),
                entity.socketReadings(), localSeat(entity), entity.sensorState())
                .withParameters(() -> dev.axion.render.ProceduralTracks.ParameterValues.of(
                        entity.predictedParameters(receivedValues(entity))))
                .withMotion(() -> memberMotion(handle, entity, memberRootNode)
                                .withEnvironment(entity.environmentHere(), stepServerTick)
                                .withLoads(entity.announcedLoadMasses())
                                .withMovingSurfaces(entity.movingSurfaceReadings())
                                .withLegStates(entity.currentLegs(), entity.legSpec().legs().size()),
                        resultBefore != null ? java.util.Map.of() : entity.receivedReadings());
    }

    /** {@return les corps et les joints d'un membre : ceux du dernier pas prédit, sinon ceux que le client dessine} */
    private static dev.axion.render.Motion memberMotion(int handle, AxionEntity entity, int memberRootNode) {
        dev.axion.definition.Definition definition = entity.readDefinition();
        java.util.Map<Integer, dev.axion.render.Motion.Setpoint> setpoints =
                dev.axion.render.Motion.setpoints(entity.commandedMotors(), motors.last(handle));
        if (resultBefore == null || definition == null) {
            return entity.seenMotion(entity.renderPose(1f)).withSetpoints(setpoints);
        }
        return dev.axion.net.PredictedStates.motion(resultBefore, handle, PredictedWorld.GENERATION, memberRootNode,
                dev.axion.render.Motion.bodyNodes(definition.root(), entity.assetNodeNames()),
                dev.axion.render.Motion.jointCount(definition.root())).withSetpoints(setpoints);
    }

    /** {@return les noms des variables du véhicule prédit, dans l'ordre de sa definition} */
    private static List<String> variableNames() {
        dev.axion.definition.Seating seating = vehicle.declaredSeating();
        return seating == null ? List.of() : seating.variables().declared().stream()
                .map(dev.axion.definition.Variables.Variable::name).toList();
    }

    /**
     * {@return l'envoi au monde prédit des paramètres de ce pas, s'ils ont changé depuis le dernier ; vide sinon} Ceux
     * du véhicule, composés sur les variables prédites ou sur celles reçues s'il n'en prédit pas, puis ceux de chaque
     * autre assembly de l'ensemble (ADR-204 D4), sur ses variables reçues : la masse d'une remorque chargée pèse sur
     * le véhicule qui la tire, au monde prédit comme au serveur.
     */
    private static SimCommandStream parameters() {
        SimCommandStream out = new SimCommandStream();
        // ADR-211 D7 : la vitesse maximale effective que le serveur a annoncée borne le véhicule prédit et chaque membre
        // de son ensemble comme les siens ; le monde prédit ne connaît sinon que celle de leur definition.
        java.util.Map<Integer, Float> announced = new java.util.TreeMap<>();
        announced.put(world.handle(), vehicle.announcedSpeedLimit());
        members.forEach((id, member) -> announced.put(id, member.entity().announcedSpeedLimit()));
        speedLimits.encode(announced, PredictedWorld.GENERATION, out);
        // A181 : l'échelle des distances propre que le serveur a annoncée, au véhicule et à chaque membre, comme au serveur.
        java.util.Map<Integer, java.util.Optional<dev.axion.api.physics.DistanceScale>> ownScale = new java.util.TreeMap<>();
        ownScale.put(world.handle(), vehicle.ownDistanceScale());
        members.forEach((id, member) -> ownScale.put(id, member.entity().ownDistanceScale()));
        ownScales.encode(ownScale, PredictedWorld.GENERATION, out);
        // ADR-217 D7 : les charges portées que le serveur a annoncées pèsent au monde prédit comme au serveur, sur le
        // véhicule et sur chaque membre de son ensemble.
        java.util.Map<Integer, List<SimCommandStream.Load>> carried = new java.util.TreeMap<>();
        List<SimCommandStream.Load> own = vehicle.loadEntriesOf(vehicle.announcedLoadMasses());
        if (own != null) {
            carried.put(world.handle(), own);
        }
        members.forEach((id, member) -> {
            List<SimCommandStream.Load> theirs = member.entity().loadEntriesOf(member.entity().announcedLoadMasses());
            if (theirs != null) {
                carried.put(id, theirs);
            }
        });
        loads.encode(carried, PredictedWorld.GENERATION, out);
        // ADR-213 D2 : les flotteurs, la traînée et l'amortissement dans l'eau, avec les paramètres que le serveur annonce.
        java.util.Map<Integer, dev.axion.definition.Water.Wire> hulls = new java.util.TreeMap<>();
        dev.axion.definition.Water.Wire hull = vehicle.waterWire();
        if (hull != null) {
            hulls.put(world.handle(), hull);
        }
        members.forEach((id, member) -> {
            dev.axion.definition.Water.Wire theirs = member.entity().waterWire();
            if (theirs != null) {
                hulls.put(id, theirs);
            }
        });
        water.encode(hulls, PredictedWorld.GENERATION, out);
        // ADR-213 D4 : l'hélice des propulseurs du véhicule et de son ensemble, comme au serveur.
        java.util.Map<Integer, List<dev.axion.definition.Propellers.Propeller>> blades = new java.util.TreeMap<>();
        blades.put(world.handle(), vehicle.propellers());
        members.forEach((id, member) -> blades.put(id, member.entity().propellers()));
        propellers.encode(blades, PredictedWorld.GENERATION, out);
        // ADR-213 D5 : la poussée vectorielle de ces mêmes propulseurs.
        java.util.Map<Integer, List<dev.axion.definition.Gimbals.Gimbal>> vectored = new java.util.TreeMap<>();
        vectored.put(world.handle(), vehicle.gimbals());
        members.forEach((id, member) -> vectored.put(id, member.entity().gimbals()));
        gimbals.encode(vectored, PredictedWorld.GENERATION, out);
        encodeFeeds(out);
        // ADR-214 D5 : le rotor, lui aussi ; celui d'un véhicule dont un cyclique se lit à une source part de `control`,
        // avec sa commande lue sur l'état du début du tick.
        java.util.Map<Integer, List<dev.axion.definition.Rotors.Rotor>> spinning = new java.util.TreeMap<>();
        if (!vehicle.commandsRotors()) {
            spinning.put(world.handle(), vehicle.rotors());
        }
        members.forEach((id, member) -> spinning.put(id, member.entity().rotors()));
        propellers.encodeRotors(spinning, PredictedWorld.GENERATION, out);
        // ADR-216 D6 : les surfaces mobiles du véhicule et de chaque membre de son ensemble tournent à la commande que le
        // serveur a annoncée ; celles des proxies, par ClientProxies.
        surfaceCommands.send(out, world.handle(), PredictedWorld.GENERATION, vehicle.announcedSurfaceCommands());
        members.forEach((id, member) -> surfaceCommands.send(out, id, PredictedWorld.GENERATION,
                member.entity().announcedSurfaceCommands()));
        // ADR-218 D9 : et les voies que porte leur modèle, aux commandes annoncées.
        sendRails(out, world.handle(), vehicle);
        members.forEach((id, member) -> sendRails(out, id, member.entity()));
        for (java.util.Map.Entry<Integer, Member> entry : members.entrySet()) {
            AxionEntity entity = entry.getValue().entity();
            dev.axion.entity.AssemblyParameters table = entity.predictedParameters(receivedValues(entity));
            if (table != null) {
                entry.getValue().sent().send(out, entry.getKey(), PredictedWorld.GENERATION,
                        table.fields(SimCommandStream.PARAMETER_FIELDS), table.gearTable(), table.tuned());
            }
        }
        double[] values = tickVariables();
        dev.axion.entity.AssemblyParameters table = vehicle.predictedParameters(values);
        if (table == null) {
            return out;
        }
        float[] fields = table.fields(SimCommandStream.PARAMETER_FIELDS);
        float[] gears = table.gearTable();
        if (!java.util.Arrays.equals(fields, sentFields) || !java.util.Arrays.equals(gears, sentGears)) {
            out.setParameters(world.handle(), PredictedWorld.GENERATION, fields, gears);
            sentFields = fields;
            sentGears = gears;
        }
        return out;
    }

    private static void sendRails(SimCommandStream out, int handle, AxionEntity entity) {
        modelRails.send(out, world.dimension(), handle, PredictedWorld.GENERATION, entity.modelRails(),
                entity::railGeometry, entity.announcedRailControls(), track -> {});
    }

    /** {@return la masse des charges portées que le monde prédit a reçues pour le véhicule, en kg ; 0 sans} */
    public static double sentLoadMass() {
        return world == null ? 0.0 : loads.mass(world.handle());
    }

    /** {@return les paramètres envoyés au monde prédit en dernier, copie ; {@code null} avant} Les essais les lisent. */
    public static float[] sentParameters() {
        return sentFields == null ? null : sentFields.clone();
    }

    /** {@return la compression de repos de chaque roue du véhicule prédit, relevée ; {@code null} avant} */
    public static float[] settled() {
        return settled == null ? null : settled.clone();
    }

    /**
     * {@return la cadence des entrées au serveur depuis la connexion : ses ticks avancés sans entrée neuve, puis les
     * entrées qu'il a passées d'un coup}
     */
    public static long[] inputCadence() {
        return new long[] {starvedTicks, skippedInputs};
    }

    /** {@return la profondeur de la file au serveur, lue dans la dernière correction ; -1 sans} */
    public static int lastQueued() {
        return lastQueued;
    }

    /**
     * {@return les ajustements de la cadence depuis la connexion (ADR-168 D3, révisé le 2026-11-14) : les ticks à deux
     * entrées, puis ceux à aucune}
     */
    public static long[] pacingAdjustments() {
        return new long[] {pacingAdded, pacingWithheld};
    }

    /**
     * {@return les 32 premières corrections acceptées sans rejeu depuis la connexion (R-1682) : la durée de leur
     * réconciliation en nanosecondes, puis les pas en attente} Une copie.
     */
    public static java.util.List<long[]> acceptances() {
        return java.util.List.copyOf(acceptances);
    }

    /**
     * {@return ce que la piste prédite a fait de ses écarts depuis la connexion (D5) : les téléportations au-delà de
     * {@code net.snap_threshold}, puis le plus grand écart lissé, en blocs}
     */
    public static double[] trackCorrections() {
        long snaps = trackSnaps + (track == null ? 0 : track.snaps());
        double largest = Math.max(trackLargestCorrection, track == null ? 0 : track.largestCorrection());
        return new double[] {snaps, largest};
    }

    /** {@return les variables prédites du véhicule prédit, {@code null} sans} */
    public static dev.axion.entity.PredictedVariables predictedVariables() {
        return variables;
    }

    /** {@return l'état prédit du corps racine du véhicule, {@code null} avant le premier pas qui l'a rapporté} */
    public static BodyState predictedRoot() {
        return lastRoot;
    }

    /**
     * Les poses d'un corps d'une assembly prédite avant un pas : après le pas d'avant, et après celui d'avant lui, comme
     * le serveur lit ses deux derniers ticks ; après une correction, celles du serveur ({@link dev.axion.physics.BodyTrail}).
     * {@code null} si elles ne sont pas gardées.
     */
    private static double[][] bodiesBefore(long sequence, AxionEntity assembly, int node) {
        return trail.before(sequence, assembly == vehicle ? world.handle() : assembly.getId(), node);
    }

    /** Garde les poses que le serveur dit du véhicule ou d'un membre après cette entrée, rejouée ou non. */
    private static void hear(CorrectionMessage correction, CorrectionMessage.State state) {
        Member member = members.get(state.entity());
        AxionEntity entity = state.entity() == vehicle.getId() ? vehicle : member == null ? null : member.entity();
        DefinitionCompiler.Summary summary = entity == null ? null
                : RuntimeAccess.get().compiledDefinition(entity.definitionId().toString()).orElse(null);
        if (summary != null) {
            trail.heard(correction.serverTick(), correction.appliedSequence(),
                    entity == vehicle ? world.handle() : state.entity(), summary.roots(), state.bytes());
        }
    }

    /** {@return la position prédite du véhicule, celle de son entité avant le premier pas} */
    private static double[] predictedPosition() {
        return lastRoot == null ? new double[] {vehicle.getX(), vehicle.getY(), vehicle.getZ()} : lastRoot.position();
    }

    private static double predictedSpeed() {
        if (lastRoot == null) {
            return 0.0;
        }
        float[] v = lastRoot.linearVelocity();
        return Math.sqrt((double) v[0] * v[0] + (double) v[1] * v[1] + (double) v[2] * v[2]);
    }
}
