package dev.axion.forge;

import com.mojang.logging.LogUtils;
import dev.axion.api.assembly.CustomData;
import dev.axion.api.assembly.JointCommand;
import dev.axion.api.assembly.JointResult;
import dev.axion.api.assembly.JointView;
import dev.axion.asset.Anatomy;
import dev.axion.asset.DefinitionCompiler;
import dev.axion.camera.ViewRig;
import dev.axion.definition.Definition;
import dev.axion.definition.InitialState;
import dev.axion.definition.Seating;
import dev.axion.diag.EntityMetrics;
import dev.axion.render.InstanceView;
import dev.axion.seat.GearRange;
import dev.axion.seat.SeatEjection;
import dev.axion.seat.SeatExit;
import dev.axion.seat.SeatOccupancy;
import dev.axion.seat.SeatPlacement;
import dev.axion.seat.VehicleInput;
import dev.axion.world.DimensionId;
import dev.axion.entity.AssemblyAnimation;
import dev.axion.entity.AssemblyVariables;
import dev.axion.entity.AssemblyBinding;
import dev.axion.entity.CustomTable;
import dev.axion.net.AnimationLayers;
import dev.axion.net.AssemblyState;
import dev.axion.net.Interpolation;
import dev.axion.net.RenderClock;
import dev.axion.physics.JointState;
import dev.axion.physics.SimCommandStream;
import dev.axion.physics.VehicleReport;
import dev.axion.render.ProceduralTracks;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.EntityInLevelCallback;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.entity.IEntityAdditionalSpawnData;
import net.minecraftforge.network.NetworkHooks;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.slf4j.Logger;

/**
 * L'entité d'une assembly (C-50, ADR-010).
 *
 * <p>N'hérite ni de {@code LivingEntity} ni de {@code VehicleEntity} (R-700) :
 * santé, montée et dégâts d'une assembly sont ceux de sa definition, pas ceux
 * d'un mob ou d'un bateau. {@code tick()} n'exécute aucune physique (R-701) : la
 * simulation est pilotée par le noyau natif (C-40) et réappliquée en fin de tick
 * serveur ; côté client, {@code tick()} y pose ce que donne l'interpolation de 21.7
 * (ADR-150 D7). L'entité porte sa definition, se sauvegarde, et se voit en debug.
 *
 * <p>Minecraft porte sa visibilité — apparition, disparition, quel joueur la voit —, le canal d'AXION
 * son état (ADR-150 D2) : position, orientation, vitesses et emprise arrivent au client par
 * {@code S2C_Snapshot}. Le suivi de position de Minecraft est tu ({@code updateInterval}) et le client
 * ignore ce qu'il enverrait encore.
 */
public final class AxionEntity extends Entity implements IEntityAdditionalSpawnData {

    private static final Logger LOGGER = LogUtils.getLogger();

    /**
     * Orientation autoritaire du corps, quaternion {@code (x, y, z, w)} (R-461), côté serveur : la
     * boucle C-40 la pose à chaque tick, le NBT la garde, et elle part au client par l'apparition puis
     * les snapshots.
     */
    private final Quaternionf bodyRotation = new Quaternionf();
    /** Les corps autres que le corps racine, à leur dernier état (serveur, ADR-151 D2). */
    private List<BodyPose> secondaryBodies = List.of();

    /**
     * Drapeaux de chaque joint de l'assembly, dans l'ordre de la definition, au dernier état que le
     * natif en a rapporté (serveur, ADR-151 D8).
     */
    private int[] jointFlags = new int[0];

    /**
     * Ce que le natif a rapporté en dernier de chaque couplage de l'assembly, par rang dans la definition (serveur,
     * ADR-201 D2) : ce que {@code /axion couplings} montre. Vide tant qu'aucun tick ne l'a rapportée éveillée.
     */
    private final java.util.TreeMap<Integer, dev.axion.physics.CouplingState> couplingStates = new java.util.TreeMap<>();

    /**
     * Le désalignement que Java a commandé en dernier à chaque joint, en blocs (serveur, ADR-153 D2) :
     * en M4, la seule source d'un grippage, que le NBT garde.
     */
    private float[] jointMisalignment = new float[0];

    /** La position du moteur commandé de chaque joint (ADR-216 D4), {@code NaN} sans (serveur). */
    private float[] jointMotorPosition = new float[0];

    /** Les moteurs commandés de la definition lue, ses joints tels qu'une commande les juge, et cette definition (ADR-216). */
    private List<dev.axion.definition.JointMotors.Motor> commandedMotors = List.of();
    private dev.axion.definition.JointMotors.Table jointTable = dev.axion.definition.JointMotors.Table.EMPTY;
    private Definition commandedDefinition;

    /**
     * La commande que l'API tient sur chaque joint, par nom (serveur, ADR-216 D2) ; gardée par nom, celle d'un joint que
     * la definition ne commande plus comprise.
     */
    private final Map<String, JointCommand> heldJointCommands = new java.util.TreeMap<>();

    /** Les commandes des contrôleurs pour ce tick, par nom de joint (serveur) ; vide sans contrôleur. */
    private Map<String, JointCommand> controllerJoints = Map.of();
    /** Ce que les contrôleurs ont demandé des pattes à ce tick : valable un tick (serveur, ADR-219 D9). */
    private dev.axion.definition.LegCommands.Orders controllerLegs = dev.axion.definition.LegCommands.Orders.NONE;
    private dev.axion.definition.LegCommands.Spec legSpec = dev.axion.definition.LegCommands.Spec.NONE;
    private Definition legSpecDefinition;

    /** La consigne que chaque moteur commandé applique, par rang de joint (serveur, ADR-216 D4). */
    private Map<Integer, dev.axion.render.Motion.Setpoint> jointSetpoints = Map.of();

    /** Les charges portées de la definition lue, et cette definition (ADR-217 D7). */
    private List<dev.axion.definition.Loads.Load> declaredLoads = List.of();
    private Definition loadsDefinition;
    private List<dev.axion.definition.Propellers.Propeller> declaredPropellers = List.of();
    private Definition propellersDefinition;
    /** La poussée vectorielle des propulseurs (ADR-213 D5, A247), relue quand la definition ou sa compilation changent. */
    private List<dev.axion.definition.Gimbals.Gimbal> declaredGimbals = List.of();
    private Definition gimbalsDefinition;
    private Object gimbalsSummary;
    private List<dev.axion.definition.Rotors.Rotor> declaredRotors = List.of();
    private Definition rotorsDefinition;
    /** Les surfaces mobiles de la definition (ADR-216 D5), relues quand elle change. */
    private List<dev.axion.definition.MovingSurfaces.Surface> declaredSurfaces = List.of();
    private Definition surfacesDefinition;
    /** La distance parcourue par chaque surface, en blocs, intégrée au tick du niveau (source {@code surface.<n>.travel}). */
    private double[] surfaceTravel = new double[0];
    private long surfaceTravelTick = Long.MIN_VALUE;
    /** Le node de chaque surface mobile parmi ceux de l'asset (ADR-216 D7), relu quand les surfaces ou la compilation changent. */
    private int[] surfaceNodes = new int[0];
    private List<dev.axion.definition.MovingSurfaces.Surface> surfaceNodesOf;
    private Object surfaceNodesSummary;

    /**
     * La masse que l'API tient sur chaque charge, par nom, en kg (serveur, ADR-217 D7) ; gardée par nom, celle d'une
     * charge que la definition ne déclare plus comprise.
     */
    private final Map<String, Double> heldLoads = new java.util.TreeMap<>();

    /** Le niveau de chaque charge au dernier calcul, dans l'ordre de la definition (serveur). */
    private double[] loadLevels = new double[0];

    /** Les ballasts de la definition que l'instance lit (ADR-213 D6), et celle-ci. */
    private List<dev.axion.definition.Ballasts.Ballast> declaredBallasts = List.of();
    private Definition ballastsDefinition;

    /** Le niveau de chaque ballast, de 0 à 1, et le niveau que sa commande demande, dans l'ordre de la definition (serveur). */
    private double[] ballastLevels = new double[0];
    private double[] ballastTargets = new double[0];

    /** Les niveaux des ballasts que la sauvegarde garde, par nom (ADR-213 D7), ceux d'un ballast retiré compris. */
    private final Map<String, Double> savedBallasts = new java.util.TreeMap<>();

    /** Compression publiée de chaque roue (serveur, ADR-159 D9), en fraction du débattement. */
    private float[] wheelCompression = new float[0];

    /** Vitesse de rotation de chaque roue (serveur, ADR-159 D9), en rad/s. */
    private float[] wheelSpin = new float[0];

    /** Braquage de chaque roue (serveur, ADR-159 D9), en radians. */
    private float[] wheelSteer = new float[0];

    /** Contact au sol de chaque roue (serveur, ADR-159 D9). */
    private boolean[] wheelGround = new boolean[0];
    /** Les roues que la tôle a grippées, au dernier rapport (CAP-124). */
    private boolean[] wheelJammed = new boolean[0];

    /** Glissement longitudinal, puis latéral en radians, de chaque roue (serveur, ADR-167 D9) : ses contrôleurs le lisent. */
    private float[] wheelSlipLong = new float[0];

    private float[] wheelSlipLat = new float[0];
    private float[] wheelWear = new float[0];
    /** CAP-100 : où en est l'escamotage de chaque roue (serveur), de 0 (sortie) à 1 (rangée). */
    private float[] wheelRetraction = new float[0];
    /** ADR-181 : l'index du matériau que le natif a rapporté sous chaque roue (serveur). */
    private int[] wheelMaterial = new int[0];

    /** L'angle de chaque roue, intégré au rendu (client, ADR-159 D9). */
    private final ProceduralTracks.Spin wheelVisualSpin = new ProceduralTracks.Spin();

    /** Ce que ses pistes lissées gardent d'une image à l'autre (client, ADR-163 D3). */
    private final ProceduralTracks.State trackState = new ProceduralTracks.State();

    /**
     * Le motopropulseur au dernier rapport du natif (serveur, ADR-163 D1) : régime, charge, rapport, drapeaux et
     * position de la direction ; {@code null} tant que le natif n'en a rapporté aucun, l'assembly n'étant alors pas
     * un véhicule.
     */
    private VehicleReport vehicleReport;
    /**
     * Le dernier rapport du natif disait son moteur tournant (ADR-198 D1) : ce que la sauvegarde et le départ de son
     * corps gardent. Un booléen, pour que la sauvegarde n'ait rien à lire du rapport (R-701).
     */
    private boolean engineRunning;

    /** Le contenu des réserves, au rang du natif (ADR-176 D3, ADR-182) ; {@code null} tant qu'on ne les a pas lues. */
    private double[] stores;
    /** L'usure des pneus gardée par la sauvegarde, par nom de roue, dans l'ordre où elle l'a écrite (ADR-176 D4). */
    private Map<String, Double> savedWheels = Map.of();
    /** Vrai une fois que l'usure de chaque roue a été lue de la sauvegarde, la definition connue. */
    private boolean wearInit;
    /** Vrai tant que le natif n'a pas reçu l'usure que Java tient ({@code SET_WEAR}). */
    private boolean wearPending;

    /** La position des roues escamotables gardée par la sauvegarde, par nom de roue (CAP-100). */
    private Map<String, Double> savedRetractions = Map.of();
    /** Vrai une fois que la position de chaque roue a été lue de la sauvegarde, la definition connue. */
    private boolean retractionInit;
    /** Vrai tant que le natif n'a pas reçu la position que Java tient ({@code SET_RETRACTIONS}). */
    private boolean retractionPending;
    /** Ce que la source de chaque roue a demandé au dernier tick (serveur) : le diagnostic le dit. */
    private float[] retractionCommands = new float[0];
    /** L'escamotage que la definition déclare, et ce qui le commande (CAP-100), mis en cache avec elle. */
    private List<dev.axion.definition.Retracts.Retract> declaredRetracts = List.of();
    private List<dev.axion.definition.JointMotors.Link> retractLinks = List.of();
    private Definition retractLinksDefinition;
    private Definition retractsDefinition;
    private Object retractsSummary;

    /** Le mouillé de la route sous le véhicule, de 0 à 1 (ADR-176 D5) ; il suit la pluie, au serveur, et ne se sauvegarde pas. */
    private double wetness;

    /** Vrai tant que le natif n'a pas reçu le mouillé que Java tient ({@code SET_WET}). */
    private boolean wetPending;
    /** L'énergie gardée par la sauvegarde, par nom de réserve, ou {@code null}. */
    private Map<String, Double> savedEnergy;
    /** Ce qu'une réserve à débit borné a reçu au tick {@link #fillTick}, par rang (ADR-182 D1). */
    private final double[] filled = new double[dev.axion.definition.EnergySpec.MAX_STORES];
    /** Le tick du jeu auquel {@link #filled} se rapporte. */
    private long fillTick = Long.MIN_VALUE;
    /** Vrai tant que le natif n'a pas reçu l'énergie que Java tient ({@code SET_ENERGY}). */
    private boolean energyPending;

    /** Le dernier rapport du natif sur chaque bogie, au rang de la definition (serveur, ADR-218 D10) ; vide sans. */
    private dev.axion.physics.BogieReport[] bogieReports = new dev.axion.physics.BogieReport[0];

    /**
     * Ce que le dernier rapport de chaque bogie dit de l'inverseur de la traction ({@code REVERSE}), au même rang. Lu
     * à la réception du rapport : la sauvegarde, que le tick de l'entité atteint, ne touche pas à la physique (R-701).
     */
    private boolean[] bogieReverse = new boolean[0];

    /**
     * Retient ce que le natif a rapporté d'un bogie (serveur, thread autoritatif, ADR-218 D10).
     *
     * @param report le rapport
     * @return le rapport précédent du même bogie, {@code null} s'il n'y en avait pas
     */
    dev.axion.physics.BogieReport setBogieState(dev.axion.physics.BogieReport report) {
        AuthoritativeThread.require();
        int index = report.index();
        if (index < 0 || index >= dev.axion.render.Motion.MAX_BOGIES) {
            return null;
        }
        if (index >= bogieReports.length) {
            bogieReports = java.util.Arrays.copyOf(bogieReports, index + 1);
            bogieReverse = java.util.Arrays.copyOf(bogieReverse, index + 1);
        }
        dev.axion.physics.BogieReport before = bogieReports[index];
        bogieReports[index] = report;
        bogieReverse[index] = report.reverse();
        return before;
    }

    /** Le dernier rapport du natif sur chaque chenille, au rang de la definition (serveur, ADR-217 D6) ; vide sans. */
    private dev.axion.physics.TrackReport[] trackReports = new dev.axion.physics.TrackReport[0];

    /**
     * Retient ce que le natif a rapporté d'une chenille (serveur, thread autoritatif, ADR-217 D6).
     *
     * @param report le rapport
     */
    void setTrackState(dev.axion.physics.TrackReport report) {
        AuthoritativeThread.require();
        int index = report.index();
        if (index < 0 || index >= dev.axion.render.Motion.MAX_TRACKS) {
            return;
        }
        if (index >= trackReports.length) {
            trackReports = java.util.Arrays.copyOf(trackReports, index + 1);
        }
        trackReports[index] = report;
    }

    /** {@return le dernier rapport du natif sur chaque chenille, au rang de la definition ; un rang sans rapport est nul} */
    public java.util.List<dev.axion.physics.TrackReport> trackReports() {
        return java.util.Collections.unmodifiableList(java.util.Arrays.asList(trackReports.clone()));
    }

    /** {@return les noms des chenilles que la definition déclare, dans leur ordre (ADR-217 D1)} */
    public java.util.List<String> trackNames() {
        Definition read = document();
        return read == null ? java.util.List.of() : dev.axion.definition.Tracks.names(read.root());
    }

    /**
     * Les bogies moteurs dont l'inverseur était en marche arrière quand l'état a été sauvegardé, par nom (ADR-218 D6) ;
     * rendu une fois au natif ({@code SET_RAIL_REVERSE}) quand ses bogies existent.
     */
    private java.util.Set<String> savedRailReverse = new java.util.TreeSet<>();
    private boolean railReversePending;

    /**
     * {@return vrai une seule fois, quand l'inverseur sauvegardé doit repartir au natif} Il attend le premier rapport
     * d'un bogie : le natif n'a alors un bogie moteur à qui le poser. Faux si aucun des noms gardés n'est celui d'un
     * bogie de la definition.
     */
    boolean takeRailReverse() {
        if (!railReversePending || java.util.Arrays.stream(bogieReports).allMatch(java.util.Objects::isNull)) {
            return false;
        }
        railReversePending = false;
        return bogieNames().stream().anyMatch(savedRailReverse::contains);
    }

    /**
     * {@return les noms des bogies moteurs à sauvegarder en marche arrière} Tant que l'état relu n'a pas été rendu au
     * natif, celui qu'il portait ; ensuite, ce que le dernier rapport de chaque bogie dit, et les noms que la definition
     * ne déclare plus.
     */
    private java.util.Set<String> railReverseToSave() {
        if (railReversePending) {
            return savedRailReverse;
        }
        java.util.Set<String> names = new java.util.TreeSet<>();
        java.util.List<String> declared = bogieNames();
        savedRailReverse.stream().filter(name -> !declared.contains(name)).forEach(names::add);
        for (int rank = 0; rank < declared.size() && rank < bogieReverse.length; rank++) {
            if (bogieReverse[rank]) {
                names.add(declared.get(rank));
            }
        }
        return names;
    }

    /** Ce que l'API a demandé aux bogies pour le prochain pas (ADR-218 D10) : 0 rien, 1 poser, 2 dérailler. */
    private int railRequest;

    /**
     * Demande au natif de poser les bogies sur la voie, ou de les faire dérailler, au prochain pas (serveur, ADR-218 D10).
     *
     * @param place vrai pour poser, faux pour dérailler
     */
    void requestRail(boolean place) {
        AuthoritativeThread.require();
        railRequest = place ? 1 : 2;
    }

    /** {@return la demande faite aux bogies (0 rien, 1 poser, 2 dérailler), et l'oublie} */
    int takeRailRequest() {
        int due = railRequest;
        railRequest = 0;
        return due;
    }

    /** Les voies que la definition porte (ADR-218 D2, tranche 3), lues pour {@link #railDefinition}. */
    private dev.axion.definition.ModelRails modelRails = dev.axion.definition.ModelRails.NONE;
    private Definition railDefinition;
    /** Ce que l'API a réglé des sections et des aiguillages sans commande, par nom ; gardé par la sauvegarde. */
    private final Map<String, Boolean> railSections = new java.util.TreeMap<>();
    private final Map<String, Integer> railSwitches = new java.util.TreeMap<>();
    /** La clé de ces réglages dans l'état gardé. */
    private static final String RAIL_CONTROLS = "axion:rail_controls";

    /** {@return les voies que la definition porte (ADR-218 D2)} */
    public dev.axion.definition.ModelRails modelRails() {
        Definition definition = document();
        if (definition != railDefinition) {
            railDefinition = definition;
            modelRails = definition == null ? dev.axion.definition.ModelRails.NONE
                    : dev.axion.definition.ModelRails.of(definition.root());
        }
        return modelRails;
    }

    /**
     * {@return la géométrie d'une voie de la definition : le corps qui la porte et ses bouts à son repère, ou
     * {@code null}} si l'assembly n'est pas compilée, qu'un point manque à l'asset ou que ses points ne sont pas sur un
     * même corps.
     *
     * @param track la voie
     */
    public dev.axion.definition.ModelRails.Geometry railGeometry(dev.axion.definition.ModelRails.Track track) {
        DefinitionCompiler.Summary summary = summaryHeld();
        if (summary == null) {
            return null;
        }
        dev.axion.asset.Anatomy anatomy = summary.anatomy();
        return dev.axion.definition.ModelRails.geometry(track, heldNodeNames(), anatomy::body, anatomy::translation,
                anatomy::rotation);
    }

    /**
     * Règle une section sans commande (ADR-218 D10) ; elle tient jusqu'au réglage suivant, sauvegarde comprise.
     *
     * @param name son nom
     * @param on en marche
     * @return faux si la definition n'a pas de section de ce nom, ou qu'une source la commande
     */
    public boolean setRailSection(String name, boolean on) {
        AuthoritativeThread.require();
        for (dev.axion.definition.ModelRails.Track track : modelRails().tracks()) {
            for (dev.axion.definition.ModelRails.Section section : track.sections()) {
                if (section.name().equals(name)) {
                    if (section.command() != null) {
                        return false;
                    }
                    railSections.put(name, on);
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Règle un aiguillage sans commande (ADR-218 D10).
     *
     * @param name son nom
     * @param branch le rang de sa branche
     * @return faux si la definition n'a pas d'aiguillage de ce nom, qu'une source le commande, ou que le rang est hors
     *     de ses branches
     */
    public boolean setRailSwitch(String name, int branch) {
        AuthoritativeThread.require();
        for (dev.axion.definition.ModelRails.Switch declared : modelRails().switches()) {
            if (declared.name().equals(name)) {
                if (declared.command() != null || branch < 0 || branch >= declared.branches().size()) {
                    return false;
                }
                railSwitches.put(name, branch);
                return true;
            }
        }
        return false;
    }

    /**
     * {@return une section est-elle en marche} : sa commande au-dessus de 0,5 ; sans commande, ce que l'API a réglé, en
     * marche sinon.
     *
     * @param section la section
     * @param sources les sources de l'assembly
     */
    public boolean railSectionActive(dev.axion.definition.ModelRails.Section section,
            java.util.function.ToDoubleFunction<String> sources) {
        if (section.command() == null) {
            return railSections.getOrDefault(section.name(), true);
        }
        return dev.axion.definition.ModelRails.active(sources.applyAsDouble(section.command()));
    }

    /**
     * {@return le rang de la branche d'un aiguillage} : sa commande arrondie et bornée ; sans commande, ce que l'API a
     * réglé, la première sinon.
     *
     * @param declared l'aiguillage
     * @param sources les sources de l'assembly
     */
    public int railSwitchBranch(dev.axion.definition.ModelRails.Switch declared,
            java.util.function.ToDoubleFunction<String> sources) {
        if (declared.command() == null) {
            return railSwitches.getOrDefault(declared.name(), 0);
        }
        return dev.axion.definition.ModelRails.branch(sources.applyAsDouble(declared.command()),
                declared.branches().size());
    }

    /**
     * {@return les commandes de ses voies à ce tick, dans l'ordre de {@link dev.axion.physics.ModelRailSync#controls}} Au
     * serveur (ADR-218 D6, D9) : elles sont annoncées aux joueurs qui suivent l'assembly, dont le monde prédit pose la même
     * voie, sections et aiguillages compris — ce qu'une source privée ou l'API commande comme le reste.
     *
     * @param ignored reçoit le nom de chaque source illisible
     */
    int[] railControls(java.util.function.Consumer<String> ignored) {
        AuthoritativeThread.require();
        java.util.function.ToDoubleFunction<String> sources = sources();
        java.util.function.ToDoubleFunction<String> guarded = name -> {
            try {
                return sources.applyAsDouble(name);
            } catch (RuntimeException unreadable) {
                ignored.accept(name);
                return Double.NaN;
            }
        };
        int[] controls = dev.axion.physics.ModelRailSync.controls(modelRails(),
                section -> railSectionActive(section, guarded), declared -> railSwitchBranch(declared, guarded));
        if (!java.util.Arrays.equals(controls, announcedRailControls())) {
            CompoundTag tag = new CompoundTag();
            tag.putIntArray(RAIL_COMMANDS_KEY, controls);
            entityData.set(RAIL_COMMANDS, tag);
        }
        return controls;
    }

    /** {@return les commandes de ses voies, telles que le serveur les a annoncées en dernier ; vide avant} */
    public int[] announcedRailControls() {
        return entityData.get(RAIL_COMMANDS).getIntArray(RAIL_COMMANDS_KEY);
    }

    /** {@return les noms des bogies que la definition déclare, dans leur ordre (ADR-218 D3)} */
    public java.util.List<String> bogieNames() {
        java.util.List<String> names = new java.util.ArrayList<>();
        Definition read = document();
        if (read != null && read.root().get("vehicle") instanceof com.google.gson.JsonObject vehicle
                && vehicle.get("rail") instanceof com.google.gson.JsonObject rail
                && rail.get("bogies") instanceof com.google.gson.JsonArray bogies) {
            for (com.google.gson.JsonElement bogie : bogies) {
                names.add(bogie instanceof com.google.gson.JsonObject declared && declared.get("name") != null
                        ? declared.get("name").getAsString() : null);
            }
        }
        return names;
    }

    /** {@return le dernier rapport du natif sur chaque bogie, au rang de la definition ; un rang sans rapport est nul} */
    public java.util.List<dev.axion.physics.BogieReport> bogieReports() {
        return java.util.Collections.unmodifiableList(java.util.Arrays.asList(bogieReports.clone()));
    }

    /** {@return le dernier rapport du natif sur le motopropulseur, ou {@code null} tant qu'il n'en a pas envoyé} */
    VehicleReport vehicleReport() {
        return vehicleReport;
    }

    /**
     * Les variables de l'assembly (serveur, ADR-163 D2) ; {@code null} tant que sa definition n'est pas compilée.
     * Voir {@link #variables()}.
     */
    private AssemblyVariables variables;

    /**
     * Les paramètres réglés de l'assembly (serveur, ADR-167), ou leur miroir chez le client (D8) ; {@code null} tant
     * que sa definition n'est pas compilée. Voir {@link #parameters()}.
     */
    private dev.axion.entity.AssemblyParameters parameters;

    /**
     * Les modificateurs en vigueur au natif, datés du tick où ils ont pris effet (serveur, ADR-167 D8) : ceux que les
     * snapshots portent. Voir {@link #parametersInEffect}.
     */
    private AssemblyState.Modifiers netParameters = AssemblyState.Modifiers.NONE;

    /** Les modificateurs du plus récent snapshot reçu (client, ADR-167 D8), et ceux dont le miroir est fait. */
    private AssemblyState.Modifiers receivedParameters = AssemblyState.Modifiers.NONE;
    /**
     * L'état du véhicule du plus récent snapshot reçu (client) : ce que la prédiction lit du carburant et du mouillé
     * (ADR-176 D3, D5). {@link #netState}, lui, n'est rempli qu'au serveur.
     */
    private AssemblyState.Vehicle receivedVehicle = AssemblyState.Vehicle.NONE;
    /** Les attaches qu'elle a posées, reçues du serveur (client, ADR-171 D7). */
    private AssemblyState.Links receivedLinks = AssemblyState.Links.NONE;

    /**
     * Les attaches reçues au client, par identifiant réseau de l'assembly qui les a posées (ADR-171 D7) : une assembly y
     * trouve celles que d'autres ont posées vers elle, pour ses sources {@code attach.*} et {@code socket.*}.
     */
    private static final Map<Integer, AssemblyState.Links> RECEIVED_LINKS =
            new java.util.concurrent.ConcurrentHashMap<>();

    private AssemblyState.Modifiers mirroredParameters;
    /** La masse du carburant sur laquelle le miroir a été composé (ADR-176 D3). */
    private double mirroredFuelMass = Double.NaN;
    private int[] mirroredDamage;
    private int[] predictedDamage;
    private double predictedFuelMass = Double.NaN;

    /** Les variables du plus récent snapshot reçu (client), et celles dont le miroir est fait (ADR-167 D4). */
    private AssemblyState.VariableValues receivedVariables = AssemblyState.VariableValues.NONE;
    /** Ce que compte chaque capteur au plus récent snapshot (client, ADR-174 D5). */
    private AssemblyState.SensorCounts receivedSensors = AssemblyState.SensorCounts.NONE;

    /** {@return ce que compte chaque capteur : au serveur, le compte courant ; au client, celui du snapshot} */
    public AssemblyState.SensorCounts sensorState() {
        return level().isClientSide() ? receivedSensors : AssemblyState.SensorCounts.of(sensorCounts());
    }

    private AssemblyState.VariableValues mirroredVariables;

    /** Les variables que les modificateurs déclarés suivent, et leur version (serveur, ADR-167 D4). */
    private AssemblyVariables variedBy;

    private long variedVersion = -1L;

    /** Le débit des refus {@code E-7010} au journal (serveur) : un par seconde au plus. */
    private final dev.axion.entity.JournalThrottle refusalJournal = new dev.axion.entity.JournalThrottle(20);

    /** Le débit des sorties de contrôleur écartées au journal (serveur) : une par seconde au plus. */
    private final dev.axion.entity.JournalThrottle controlJournal = new dev.axion.entity.JournalThrottle(20);

    /**
     * Les contrôleurs que l'API a attachés à cette instance (serveur, ADR-167 D9), dans l'ordre de l'attache : relus de
     * {@code axion:ctrls}, sauvegardés, envoyés avec les modificateurs. Au client, voir {@link #attached()}.
     */
    private final List<String> attachedControllers = new ArrayList<>();

    /**
     * Les attaches que cette assembly a posées (ADR-171 D7, R-692), vivantes ou suspendues : ce qui se sauvegarde et se
     * rétablit. Tenues par {@link AttachmentRuntime}, sur le thread autoritatif.
     */
    private final List<dev.axion.attach.AttachmentRecord> attachmentRecords = new ArrayList<>();

    /** Un numéro qui change à chaque attache ou retrait (serveur) : la liste repart alors aux joueurs. */
    private long controllersVersion;

    /**
     * La table effective des paramètres : celle de la definition, avec ceux des mods des contrôleurs que l'API a
     * attachés (Q6) ; la table compilée et les contrôleurs qui l'ont faite.
     */
    private dev.axion.definition.Tuning tuned;

    private dev.axion.definition.Tuning tunedFrom;

    private List<String> tunedWith = List.of();

    /** L'entrée qu'un mod pose au véhicule (serveur, ADR-167 D9), {@code null} sans ; un joueur au volant la fait tomber. */
    private DriverInput modDrive;

    /**
     * Le niveau signé de chaque propulseur au dernier rapport, sa poussée sur sa poussée maximale, et sa poussée en newtons
     * (serveur, ADR-204 D3) ; un véhicule endormi garde les siens.
     */
    private float[] thrusterLevels = new float[0];

    private float[] thrusterThrust = new float[0];

    /** Le régime de l'arbre de chaque propulseur au dernier rapport, en tr/min (serveur, A412) ; 0 pour un direct. */
    private float[] thrusterRpm = new float[0];

    /** Le niveau suivi de chaque propulseur direct relu d'une sauvegarde, par nom (ADR-204 D8) ; vide sans. */
    private Map<String, Double> savedThrusters = Map.of();

    /** Le niveau que Java tient doit partir au natif, avant son premier pas ({@code SET_THRUSTERS}, D8). */
    private boolean thrustersPending;

    /** Les niveaux relus ont été rangés selon la definition. */
    private boolean thrustersInit;

    /** La source qui commande chaque propulseur, {@code null} sans, et la definition qui les a données. */
    private List<String> thrusterSources = List.of();

    private Definition thrustersOf;

    /** Les nodes des roues de la definition, dans son ordre, et la definition qui les a donnés. */
    private List<String> wheelNodes = List.of();

    private Definition wheelsOf;

    /** La version des variables que {@link #netState} porte, et celles que seul le conducteur reçoit (serveur). */
    private long netVariablesVersion = -1L;

    private long driverOnly;

    /** Vitesses monde du corps racine au dernier état, en m/s et rad/s, et son sommeil (serveur). */
    private final float[] linearVelocity = new float[3];

    private final float[] angularVelocity = new float[3];

    private boolean sleeping;

    /** Vrai tant que la gestion d'activité le suspend (ADR-153), au dernier état : ses vitesses gardées sont gelées. */
    private boolean suspendedBody;

    /** Le déplacement qu'une téléportation attend d'envoyer au natif (serveur, ADR-183 D2). */
    private Move pendingMove;
    /** Figée (serveur, ADR-183 D3) : cinématique ; sauvegardée. Vrai tant qu'une des {@link #freezeCauses} tient. */
    private boolean frozen;
    /** Les causes du gel (serveur, ADR-183, question K) : chacune se retire seule. */
    private dev.axion.entity.FreezeCauses freezeCauses = new dev.axion.entity.FreezeCauses();
    /** Vrai tant que le natif n'a pas reçu le gel ({@code SET_FROZEN}). */
    private boolean frozenPending;
    /** La pose où mener l'assembly figée au prochain pas (ADR-183 D4). */
    private Move pendingDrive;
    /** Le tick de la dernière correction qui a rendu la main au conducteur d'une assembly figée. */
    private long lastReleaseTick = Long.MIN_VALUE / 2;
    /** Les forces et les couples du prochain pas (serveur, ADR-183 D1), et le tick où ils ont été demandés. */
    private final List<Push> pushes = new ArrayList<>();
    private long pushedAt;
    /** Les impulsions qu'un mod a données et qui attendent le prochain pas. */
    private final List<Push> impulses = new ArrayList<>();
    /** Les poses où mener un corps nommé de l'assembly figée au prochain pas, par rang (ADR-204 D7). */
    private final java.util.Map<Integer, Move> pendingBodyDrives = new java.util.TreeMap<>();
    /**
     * Les forces des contrôleurs posées au dernier tick, avec leur mod (ADR-204 D10) : ce que dessine l'overlay
     * {@code forces}. Une liste figée, publiée d'un bloc : le client d'une partie solo la lit sur son propre fil.
     */
    private volatile List<dev.axion.entity.ControllerRunner.Force> lastControllerForces = List.of();
    /** Le tick du monde où {@link #lastControllerForces} a été posée. */
    private volatile long controllerForcesTick = Long.MIN_VALUE;

    /**
     * Vrai dès que le natif a rapporté un état depuis la lecture du NBT (serveur) : avant, l'état gardé
     * est celui que le NBT portait, et il est réécrit tel quel.
     */
    private boolean simulated;

    /**
     * Vrai pour une entité lue d'une sauvegarde, jusqu'à la création de son assembly (serveur) : elle
     * naît endormie (22.4). Une entité liée par {@link #bind} — {@code /axion spawn} — ne l'est pas.
     */
    private boolean loadedFromSave;

    /** L'état que son NBT portait, jusqu'à la création de son assembly ; {@code null} sans état lu. */
    private PersistedState savedState;

    /**
     * Les bits des joints du plus récent snapshot reçu, son état d'animation, et son tick serveur (client,
     * ADR-151 D8, ADR-155).
     */
    private AssemblyState.JointBits receivedJoints = AssemblyState.JointBits.NONE;

    /** Les lectures du plus récent snapshot reçu (client, ADR-204 D6). */
    private AssemblyState.Readings receivedReadings = AssemblyState.Readings.NONE;

    /** La vitesse du corps racine que le plus récent snapshot porte (client, ADR-204 D5) : linéaire, angulaire. */
    private float[][] receivedVelocity = {new float[3], new float[3]};

    /**
     * Ce que le natif a rapporté du contact et de l'immersion de chaque corps au dernier tick (serveur, ADR-204 D5) :
     * {@code {drapeaux, part immergée}}, par node racine ; le corps racine sous {@link #ROOT_ENVIRONMENT}.
     */
    private final java.util.Map<Integer, float[]> bodyEnvironments = new java.util.HashMap<>();

    /** La clé du corps racine dans {@link #bodyEnvironments}. */
    private static final int ROOT_ENVIRONMENT = -1;

    /** Position, vitesse, force et couple de chaque joint au dernier rapport (serveur, ADR-204 D5), par rang. */
    private float[][] jointMotion = new float[0][];

    /** Les noms des lectures envoyées pour la definition {@link #readingsOf} (ADR-204 D6). */
    private List<String> readingNames = List.of();
    private Definition readingsOf;

    private AnimationLayers receivedAnimation = AnimationLayers.NONE;

    private long receivedJointsTick = Long.MIN_VALUE;

    /**
     * L'animation de l'assembly (serveur, C-37) : ses clips sont ceux de l'asset, posés à la création de son
     * corps ; le descripteur d'états v3 porte son état aux clients (ADR-155).
     */
    private final AssemblyAnimation animation = new AssemblyAnimation(
            () -> getServer() == null ? 0L : getServer().getTickCount(), AuthoritativeThread::require);

    /**
     * État de l'assembly tel que les snapshots le portent, côté serveur : posé à chaque tick simulé,
     * {@code null} avant le premier (ADR-150 D6).
     */
    private AssemblyState netState;
    /** Qui l'assembly porte, tel que les snapshots reçus le disent (client, ADR-184 D2). */
    private final dev.axion.net.CarriedTrack carriedTrack = new dev.axion.net.CarriedTrack();
    /** Les azimuts reçus de ses occupants debout (client, ADR-209, tranche 7). */
    private final dev.axion.net.AzimuthTrack azimuthTrack = new dev.axion.net.AzimuthTrack();
    /** Qui l'assembly porte, tel que les snapshots le disent (serveur, ADR-184 D1). */
    private AssemblyState.Carried netCarried = AssemblyState.Carried.NONE;

    /** Clés {@code axion:*} du NBT, gardées pour être réécrites telles quelles. */
    private CompoundTag stored = new CompoundTag();

    /**
     * Données personnalisées des mods ({@code axion:custom}, ADR-153 D7) : lues avec le NBT, en lecture
     * seule tant que l'entité est inerte, réécrites dans {@link #stored} à la sauvegarde si elles ont changé.
     */
    private CustomTable custom = CustomTable.read(null, AxionEntities::maxCustomBytes, true);

    private String definitionId = "";
    private boolean inert = true;

    /**
     * Pourquoi l'assembly est inerte, tel que sa lecture l'a établi : dit à son entrée dans le
     * monde si elle l'est encore ({@link #onAddedToWorld}). Sans objet une fois liée.
     */
    private String inertReason = "créée sans definition";

    /**
     * L'interpolation de 21.7 côté client (ADR-150 D7), et l'horloge de rendu de la connexion qui la
     * date : posées au premier snapshot reçu ; {@code null} avant, et côté serveur.
     */
    private Interpolation interpolation;
    /** La piste prédite du véhicule que le joueur local pilote et prédit (ADR-168 D2) ; {@code null} sinon. */
    private dev.axion.net.PredictedTrack predicted;
    /** Vrai tant que la pose affichée est celle de la piste prédite : le retour à l'interpolation se lisse. */
    private boolean showingPredicted;
    /** La dernière pose prédite affichée, d'où part le retour à l'interpolation. */
    private Interpolation.Pose lastPredictedPose;
    /** Les pattes du dernier pas prédit et de celui d'avant (client, ADR-219 D8) ; vides sans. */
    private List<dev.axion.net.LegsMessage.Leg> predictedLegs = List.of();
    private List<dev.axion.net.LegsMessage.Leg> predictedLegsBefore = List.of();
    /** Les pattes que le serveur a envoyées (client, ADR-219 D8). */
    private final dev.axion.net.LegTrack legTrack = new dev.axion.net.LegTrack();
    /** Les pattes du dernier tick éveillé (serveur, ADR-219 D5). */
    private List<dev.axion.net.LegsMessage.Leg> legStates = List.of();
    /**
     * L'état de marche que la sauvegarde garde (serveur, ADR-219 D8) : le dernier que le natif a rapporté, ou celui que
     * son corps a repris à sa création tant qu'il n'en a pas rapporté ; {@code null} sans pattes.
     */
    private byte[] walkState;
    /** La chaîne de chaque patte, et la definition tenue dont elle vient. */
    private List<dev.axion.render.LegPoses.Chain> legChains = List.of();
    private dev.axion.definition.HeldDefinition legChainsOf;

    private RenderClock clock;

    /**
     * Orientation côté client : celle du tick précédent et celle du tick courant. Le rendu interpole
     * entre les deux tant qu'aucun snapshot n'est arrivé ({@link #renderPose}).
     */
    private final Quaternionf rotationO = new Quaternionf();

    private final Quaternionf rotation = new Quaternionf();

    /**
     * Serveur : la place que ses corps prendront à leur création (R-644), relative à la position ; {@code null} tant qu'elle
     * ne se sait pas.
     */
    private dev.axion.physics.BodyBounds birthBounds;

    /**
     * Emprise courante, relative à la position — celle qu'applique {@link #makeBoundingBox}. {@code NaN} :
     * aucune. Nuls pendant la construction d'{@code Entity}, dont le premier {@code setPos} appelle déjà
     * {@link #makeBoundingBox}.
     */
    private final Vector3f boundsMin = new Vector3f(Float.NaN);

    private final Vector3f boundsMax = new Vector3f(Float.NaN);

    /**
     * Construit une entité, comme Minecraft le fait au chargement.
     *
     * @param type {@code axion:assembly}
     * @param level monde
     */
    public AxionEntity(EntityType<? extends AxionEntity> type, Level level) {
        super(type, level);
    }

    /** Lie l'entité à une definition, au schéma NBT courant. */
    void bind(Definition definition) {
        stored = AssemblyTags.bound(stored, definition.hash());
        // Inerte jusqu'ici, rien n'a pu écrire dans la table : la relire suffit à la rendre inscriptible.
        custom = AssemblyTags.custom(stored, AxionEntities::maxCustomBytes, false);
        definitionId = definition.id();
        inert = false;
        loadedFromSave = false;
        savedState = null;
        // ADR-241 D9, CAP-129 : une assembly qui naît ici reçoit l'état de départ de sa definition, une fois.
        if (InitialState.of(definition.root()).empty()) {
            stored.remove(AssemblyTags.INITIAL);
        } else {
            stored.putBoolean(AssemblyTags.INITIAL, true);
        }
    }

    /** Retient qui a posé le véhicule (ADR-241 D7) : le poseur seulement, ni clé ni propriété. */
    void placedBy(java.util.UUID placer) {
        AssemblyTags.putPlacer(stored, placer);
    }

    /** {@return qui a posé le véhicule, vide si personne — apparu par commande sans joueur, API ou monde — ou inconnu} */
    public Optional<java.util.UUID> placer() {
        return AssemblyTags.placer(stored);
    }

    /**
     * {@return l'état de départ que la definition déclare, une seule fois, quand le corps existe (serveur, ADR-241 D9)} Vide
     * pour une assembly relue d'une sauvegarde, qui porte déjà ce qu'il a produit, ou qui l'a déjà reçu.
     */
    Optional<InitialState.Declared> takeInitialState() {
        if (inert || !simulated || !stored.getBoolean(AssemblyTags.INITIAL)) {
            return Optional.empty();
        }
        stored.remove(AssemblyTags.INITIAL);
        dev.axion.definition.Definition definition = document();
        return definition == null ? Optional.empty()
                : Optional.of(InitialState.of(definition.root())).filter(declared -> !declared.empty());
    }

    /**
     * {@return l'état que la sauvegarde de l'entité a gardé, pour la création de son assembly, ou vide
     * pour une entité qui n'en sort pas} Rendu une fois : une assembly recréée plus tard part de l'état
     * courant de l'entité (ADR-153 D3, D4). Ses corps suivent la position de l'entité, si elle n'est plus
     * celle de la sauvegarde.
     */
    Optional<PersistedState> takeSavedState() {
        Optional<PersistedState> state = savedState();
        savedState = null;
        return state;
    }

    /** {@return cet état, laissé en place : ce que {@link #takeSavedState} rendra} */
    Optional<PersistedState> savedState() {
        return Optional.ofNullable(savedState).map(saved -> saved.movedTo(getX(), getY(), getZ()));
    }

    /**
     * {@return vrai si le moteur tournait quand son corps précédent est parti, ou à sa sauvegarde (ADR-198 D1)} Son
     * prochain corps naît moteur tournant (D2). Sans véhicule, le natif n'en fait rien.
     */
    boolean savedEngineRunning() {
        return !inert && PersistedState.engineRunning(stored);
    }

    /**
     * Retient l'état de marche du marcheur (serveur, ADR-219 D8) : celui que le natif rapporte à chaque tick éveillé, ou
     * celui que son corps reprend à sa création.
     *
     * @param state l'état, une patte par patte de la definition ; {@code null} : né au repos
     */
    void setWalkState(byte[] state) {
        walkState = state;
    }

    /** {@return vrai si l'entité sort d'une sauvegarde : son assembly naît endormie (22.4)} Rendu une fois. */
    boolean takeLoadedFromSave() {
        boolean loaded = loadedFromSave;
        loadedFromSave = false;
        return loaded;
    }

    /**
     * Pose l'état restauré des joints, à la création de l'assembly (serveur, ADR-153 D3) : rompus, le
     * désalignement commandé de chacun et la position de son moteur commandé (ADR-216 D4).
     *
     * @param joints un état par joint, dans l'ordre de la definition, rapproché par nom ({@link StateMatching})
     */
    void restoreJoints(List<dev.axion.physics.SimCommandStream.RestoredJoint> joints) {
        for (int i = 0; i < joints.size() && i < jointFlags.length; i++) {
            jointFlags[i] = joints.get(i).broken() ? JointState.BROKEN : 0;
            jointMisalignment[i] = joints.get(i).misalignment();
            jointMotorPosition[i] = joints.get(i).motorPosition();
        }
    }

    /** {@return les surfaces mobiles de la definition que l'instance lit (ADR-216 D5) ; vide sans definition} */
    public List<dev.axion.definition.MovingSurfaces.Surface> declaredSurfaces() {
        Definition definition = document();
        if (definition != surfacesDefinition) {
            surfacesDefinition = definition;
            declaredSurfaces = definition == null ? List.of()
                    : dev.axion.definition.MovingSurfaces.of(definition.root());
            surfaceTravel = new double[declaredSurfaces.size()];
            surfaceTravelTick = Long.MIN_VALUE;
        }
        return declaredSurfaces;
    }

    /**
     * {@return ce que la definition lit pour commander les pattes d'un marcheur, et leurs noms (ADR-219 D3, D9) ;
     * {@link dev.axion.definition.LegCommands.Spec#NONE} sans}
     */
    public dev.axion.definition.LegCommands.Spec legSpec() {
        Definition definition = document();
        if (definition != legSpecDefinition) {
            legSpecDefinition = definition;
            legSpec = definition == null ? dev.axion.definition.LegCommands.Spec.NONE
                    : dev.axion.definition.LegCommands.of(definition.root());
        }
        return legSpec;
    }

    /** Ce que les contrôleurs demandent des pattes à ce tick (serveur) : un tick, puis rien. */
    void controllerLegs(dev.axion.definition.LegCommands.Orders orders) {
        controllerLegs = orders;
    }

    /**
     * {@return la commande des pattes à ce tick (ADR-219 D3, D9)} Les demandes des contrôleurs du tick, puis les sources
     * de la definition : voir {@link dev.axion.definition.LegCommands#command}. Au serveur comme chez le client qui prédit
     * ce marcheur.
     *
     * @param previous la commande que le monde a reçue en dernier ; {@code null} : le repos
     * @param orders ce que les contrôleurs ont demandé
     * @param sources lit les sources du marcheur, à la première lecture
     * @param ignored reçoit le nom de chaque source illisible
     */
    public dev.axion.definition.LegCommands.Command legCommand(dev.axion.definition.LegCommands.Command previous,
            dev.axion.definition.LegCommands.Orders orders,
            java.util.function.Supplier<java.util.function.ToDoubleFunction<String>> sources,
            java.util.function.Consumer<String> ignored) {
        return dev.axion.definition.LegCommands.command(legSpec(), previous, orders, sources, ignored);
    }

    /** {@return la commande des pattes à ce tick, au serveur : contrôleurs de ce tick et sources} */
    dev.axion.definition.LegCommands.Command serverLegCommand(dev.axion.definition.LegCommands.Command previous,
            java.util.function.Consumer<String> ignored) {
        AuthoritativeThread.require();
        return legCommand(previous, controllerLegs, this::sources, ignored);
    }

    /**
     * {@return les pattes que ce côté connaît, du dernier pas (ADR-219 D9)} Au serveur, celles que le natif a posées ; au
     * client, celles du monde prédit pour le véhicule qu'il prédit, sinon celles du serveur.
     */
    public List<dev.axion.net.LegsMessage.Leg> currentLegs() {
        if (!level().isClientSide()) {
            return legStates;
        }
        return predicted != null && predicted.started() && !predictedLegs.isEmpty() ? predictedLegs : legTrack.latest();
    }

    /**
     * {@return la commande de chaque surface mobile à ce tick, lue à sa source, dans l'ordre de la definition ; vide sans
     * surface} Au serveur (ADR-216 D6) : la commande est annoncée aux joueurs qui suivent l'assembly, dont le monde prédit
     * pose la même vitesse sur le véhicule, les membres de son ensemble et ses proxies, et dont les sources la lisent.
     *
     * @param ignored reçoit le nom de chaque source illisible
     */
    float[] surfaceCommands(java.util.function.Consumer<String> ignored) {
        AuthoritativeThread.require();
        List<dev.axion.definition.MovingSurfaces.Surface> surfaces = declaredSurfaces();
        if (surfaces.isEmpty()) {
            return new float[0];
        }
        float[] before = announcedSurfaceCommands();
        float[] commands = dev.axion.definition.MovingSurfaces.commands(surfaces,
                before.length == surfaces.size() ? before : null, this::sources, ignored);
        if (!java.util.Arrays.equals(commands, before)) {
            CompoundTag tag = new CompoundTag();
            int[] bits = new int[commands.length];
            for (int rank = 0; rank < commands.length; rank++) {
                bits[rank] = Float.floatToIntBits(commands[rank]);
            }
            tag.putIntArray(SURFACE_COMMANDS_KEY, bits);
            entityData.set(SURFACE_COMMANDS, tag);
        }
        return commands;
    }

    /**
     * {@return la commande de chaque surface mobile, dans l'ordre de la definition, telle que le serveur l'a annoncée en
     * dernier (ADR-216 D6) ; vide avant}
     */
    public float[] announcedSurfaceCommands() {
        int[] bits = entityData.get(SURFACE_COMMANDS).getIntArray(SURFACE_COMMANDS_KEY);
        float[] commands = new float[bits.length];
        for (int rank = 0; rank < bits.length; rank++) {
            commands[rank] = Float.intBitsToFloat(bits[rank]);
        }
        return commands;
    }

    /**
     * {@return ce que la surface mobile sous une entité portée fait d'elle (ADR-216 D7, R-639)} Le collider et la face touchés
     * disent la surface ; sa vitesse, au repère de son node, se tourne par la pose du node dans le corps puis par celle du
     * corps, à la commande annoncée. Sans surface déclarée, {@link dev.axion.physics.SurfaceCarry.Drive#NONE} sans autre
     * calcul. Au serveur comme chez le client.
     *
     * @param poses la pose de chaque corps à laquelle l'entité est portée
     * @param body le rang du corps touché
     * @param collider le rang du collider touché parmi ceux de ce corps, {@code -1} inconnu
     * @param normal la normale de la face touchée, du collider vers l'entité ; {@code null} inconnue
     */
    public dev.axion.physics.SurfaceCarry.Drive surfaceDrive(double[] poses, int body, int collider, double[] normal) {
        List<dev.axion.definition.MovingSurfaces.Surface> surfaces = declaredSurfaces();
        if (surfaces.isEmpty()) {
            return dev.axion.physics.SurfaceCarry.Drive.NONE;
        }
        DefinitionCompiler.Summary summary = summaryHeld();
        if (summary == null) {
            return dev.axion.physics.SurfaceCarry.Drive.NONE;
        }
        if (surfaceNodesOf != surfaces || surfaceNodesSummary != summary) {
            surfaceNodes = dev.axion.physics.SurfaceCarry.nodes(surfaces, heldNodeNames());
            surfaceNodesOf = surfaces;
            surfaceNodesSummary = summary;
        }
        return dev.axion.physics.SurfaceCarry.resolve(surfaces, surfaceNodes, announcedSurfaceCommands(),
                summary.anatomy(), poses, body, collider, normal);
    }

    /**
     * {@return la vitesse commandée (blocs/s) puis la distance parcourue (blocs) de chaque surface mobile, à la suite,
     * telles que {@link dev.axion.render.Motion#withMovingSurfaces} les prend (ADR-216 D5) ; vide sans surface} La distance
     * s'intègre au tick du niveau sur la commande annoncée, au serveur comme chez chaque client : elle part de zéro à
     * l'apparition de l'entité, et un client la compte depuis qu'il la voit.
     */
    public double[] movingSurfaceReadings() {
        List<dev.axion.definition.MovingSurfaces.Surface> surfaces = declaredSurfaces();
        if (surfaces.isEmpty()) {
            return new double[0];
        }
        float[] commands = announcedSurfaceCommands();
        long tick = level().getGameTime();
        long elapsed = surfaceTravelTick == Long.MIN_VALUE ? 0 : Math.max(0, tick - surfaceTravelTick);
        surfaceTravelTick = tick;
        double[] readings = new double[2 * surfaces.size()];
        for (int rank = 0; rank < surfaces.size(); rank++) {
            double speed = commands.length == surfaces.size()
                    ? dev.axion.definition.MovingSurfaces.speed(surfaces.get(rank), commands[rank]) : 0.0;
            surfaceTravel[rank] += speed * elapsed * dev.axion.net.ServerClock.TICK_MILLIS / 1000.0;
            readings[2 * rank] = speed;
            readings[2 * rank + 1] = surfaceTravel[rank];
        }
        return readings;
    }

    /** {@return les charges portées de la definition que l'instance lit (ADR-217 D7) ; vide sans definition} */
    List<dev.axion.definition.Loads.Load> declaredLoads() {
        Definition definition = document();
        if (definition != loadsDefinition) {
            loadsDefinition = definition;
            declaredLoads = definition == null ? List.of() : dev.axion.definition.Loads.of(definition.root());
            loadLevels = new double[declaredLoads.size()];
        }
        return declaredLoads;
    }

    /** {@return le rang de la charge de ce nom} @throws IllegalArgumentException si la definition ne la déclare pas */
    private int loadRank(String name) {
        List<dev.axion.definition.Loads.Load> loads = declaredLoads();
        for (int rank = 0; rank < loads.size(); rank++) {
            if (loads.get(rank).name().equals(name)) {
                return rank;
            }
        }
        throw new IllegalArgumentException("charge « " + name + " » : la definition " + definitionId
                + " n'en déclare aucune");
    }

    /** {@return les noms des charges de la definition, dans son ordre (ADR-217 D7)} */
    public List<String> loadNames() {
        return declaredLoads().stream().map(dev.axion.definition.Loads.Load::name).toList();
    }

    /**
     * {@return la masse que porte une charge, en kg : celle que l'API tient, sinon celle que sa source a donnée au dernier
     * tick (ADR-217 D7)}
     *
     * @param name son nom
     * @throws IllegalArgumentException si la definition ne la déclare pas
     */
    public double loadMass(String name) {
        int rank = loadRank(name);
        dev.axion.definition.Loads.Load load = declaredLoads.get(rank);
        Double held = heldLoads.get(name);
        double max = effectiveMaxMass(load);
        return held != null ? Math.min(held, max) : loadLevels[rank] * max;
    }

    /**
     * {@return la masse d'une charge au niveau 1, en kg}
     *
     * @param name son nom
     * @throws IllegalArgumentException si la definition ne la déclare pas
     */
    public double loadMaxMass(String name) {
        return effectiveMaxMass(declaredLoads().get(loadRank(name)));
    }

    /** {@return la masse pleine d'une charge : son paramètre {@code load.<nom>.max_mass} réglé, sinon la definition} */
    private double effectiveMaxMass(dev.axion.definition.Loads.Load load) {
        dev.axion.entity.AssemblyParameters tuned = parameters();
        if (tuned != null) {
            int index = tuned.tuning().indexOf(dev.axion.api.assembly.Parameters.loadMaxMass(load.name()));
            if (index >= 0) {
                return tuned.value(index);
            }
        }
        return load.maxMass();
    }

    /**
     * Pose la masse d'une charge, qui l'emporte sur sa source jusqu'à {@link #releaseLoad} (ADR-217 D7).
     *
     * @param name son nom
     * @param kilograms de 0 à {@code max_mass}
     * @throws IllegalArgumentException si la definition ne la déclare pas, ou une masse non finie ou hors bornes : refusée,
     *     jamais tronquée
     */
    public void setLoad(String name, double kilograms) {
        double max = loadMaxMass(name);
        if (!(kilograms >= 0.0 && kilograms <= max)) {
            throw new IllegalArgumentException("charge « " + name + " » : " + kilograms + " kg hors de [0, " + max
                    + "] (max_mass)");
        }
        heldLoads.put(name, kilograms);
    }

    /**
     * Rend une charge à sa source (ADR-217 D7).
     *
     * @param name son nom
     * @return vrai si l'API la tenait
     * @throws IllegalArgumentException si la definition ne la déclare pas
     */
    public boolean releaseLoad(String name) {
        loadRank(name);
        return heldLoads.remove(name) != null;
    }

    /**
     * {@return les charges que le corps doit porter à ce tick, celles de masse nulle omises ; {@code null} sans
     * definition compilée} Le niveau de chacune vient de l'API, sinon de sa source (ADR-217 D7) ; sa masse est annoncée aux
     * joueurs qui suivent l'assembly, que leur monde prédit et leurs sources lisent.
     *
     * @param ignored reçoit le nom de chaque source illisible
     */
    List<dev.axion.physics.SimCommandStream.Load> loadEntries(java.util.function.Consumer<String> ignored) {
        AuthoritativeThread.require();
        stepBallasts(ignored);
        List<dev.axion.definition.Loads.Load> loads = declaredLoads();
        if (loads.isEmpty()) {
            return loadEntriesOf(new float[0]);
        }
        java.util.function.ToDoubleFunction<String> sources = null;
        float[] masses = new float[loads.size()];
        for (int rank = 0; rank < loads.size(); rank++) {
            dev.axion.definition.Loads.Load load = loads.get(rank);
            Double held = heldLoads.get(load.name());
            double max = effectiveMaxMass(load);
            if (held != null) {
                loadLevels[rank] = max > 0.0 ? Math.min(held, max) / max : 0.0;
            } else if (load.command() != null) {
                if (sources == null) {
                    sources = sources();
                }
                loadLevels[rank] = dev.axion.definition.Loads.level(load, loadLevels[rank], sources, ignored);
            } else {
                loadLevels[rank] = 0.0;
            }
            masses[rank] = (float) (loadLevels[rank] * max);
        }
        if (!java.util.Arrays.equals(masses, announcedLoadMasses())) {
            CompoundTag tag = new CompoundTag();
            int[] bits = new int[masses.length];
            for (int rank = 0; rank < masses.length; rank++) {
                bits[rank] = Float.floatToIntBits(masses[rank]);
            }
            tag.putIntArray(LOAD_MASSES_KEY, bits);
            entityData.set(LOAD_MASSES, tag);
        }
        return loadEntriesOf(masses);
    }

    /**
     * {@return la masse de chaque charge, en kg, dans l'ordre de la definition, telle que le serveur l'a annoncée en
     * dernier (ADR-217 D7) ; vide avant}
     */
    public float[] announcedLoadMasses() {
        int[] bits = entityData.get(LOAD_MASSES).getIntArray(LOAD_MASSES_KEY);
        float[] masses = new float[bits.length];
        for (int rank = 0; rank < bits.length; rank++) {
            masses[rank] = Float.intBitsToFloat(bits[rank]);
        }
        return masses;
    }

    /**
     * {@return les charges que portent ces masses, celles de masse nulle omises, dans le repère du corps qui porte
     * chaque node ; {@code null} sans definition compilée} Au serveur comme au monde prédit d'un client (ADR-217 D7) : le
     * niveau d'une charge, qui déplace son centre, est sa masse sur sa masse pleine.
     *
     * @param masses la masse de chaque charge, en kg, dans l'ordre de la definition
     */
    public List<dev.axion.physics.SimCommandStream.Load> loadEntriesOf(float[] masses) {
        List<dev.axion.definition.Loads.Load> loads = declaredLoads();
        List<dev.axion.definition.Ballasts.Ballast> ballasts = declaredBallasts();
        DefinitionCompiler.Summary summary = summaryHeld();
        if (loads.isEmpty() && ballasts.isEmpty()) {
            return List.of();
        }
        if (summary == null) {
            return null;
        }
        List<dev.axion.physics.SimCommandStream.Load> entries = new ArrayList<>();
        // ADR-213 D6 : l'eau des ballasts pèse par le même chemin que les charges, après elles.
        if (!ballasts.isEmpty()) {
            entries.addAll(dev.axion.definition.Ballasts.entries(ballasts, dev.axion.definition.Ballasts.mounts(
                    ballastsDefinition.root(), summary.nodes(), summary.anatomy()), announcedBallasts(BALLAST_MASSES_KEY)));
        }
        if (loads.isEmpty()) {
            return entries;
        }
        List<dev.axion.definition.Loads.Mount> mounts =
                dev.axion.definition.Loads.mounts(loadsDefinition.root(), summary.nodes(), summary.anatomy());
        for (int rank = 0; rank < loads.size() && rank < masses.length; rank++) {
            dev.axion.definition.Loads.Load load = loads.get(rank);
            dev.axion.definition.Loads.Mount mount = mounts.get(rank);
            float mass = masses[rank];
            double max = effectiveMaxMass(load);
            if (mount == null || !(mass > 0f) || !(max > 0.0)) {
                continue;
            }
            double level = Math.min(1.0, mass / max);
            entries.add(new dev.axion.physics.SimCommandStream.Load(mount.body(), mass,
                    dev.axion.definition.Loads.center(mount.translation(), mount.rotation(), load.shift(), level),
                    mount.rotation(), load.size()));
        }
        return entries;
    }

    /** {@return les ballasts de la definition que l'instance lit (ADR-213 D6) ; vide sans definition} */
    List<dev.axion.definition.Ballasts.Ballast> declaredBallasts() {
        Definition definition = document();
        if (definition != ballastsDefinition) {
            ballastsDefinition = definition;
            declaredBallasts = definition == null ? List.of() : dev.axion.definition.Ballasts.of(definition.root());
            ballastLevels = new double[declaredBallasts.size()];
            ballastTargets = new double[declaredBallasts.size()];
            for (int rank = 0; rank < ballastLevels.length; rank++) {
                Double saved = savedBallasts.get(declaredBallasts.get(rank).name());
                if (saved != null) {
                    ballastLevels[rank] = Math.max(0.0, Math.min(1.0, saved));
                    ballastTargets[rank] = ballastLevels[rank];
                }
            }
        }
        return declaredBallasts;
    }

    /** {@return les noms des ballasts de la definition, dans son ordre (ADR-213 D6)} */
    public List<String> ballastNames() {
        return declaredBallasts().stream().map(dev.axion.definition.Ballasts.Ballast::name).toList();
    }

    /**
     * Avance les ballasts d'un tick (serveur, ADR-213 D6) : chaque niveau suit sa commande au plus à son débit, et l'eau
     * embarquée pèse niveau × capacité × masse volumique du fluide autour de l'assembly — celle de l'eau hors de tout
     * fluide. Les niveaux et les masses sont annoncés aux joueurs qui suivent l'assembly : leur monde prédit pèse la
     * même eau, et leurs sources lisent le même niveau.
     *
     * @param ignored reçoit le nom de chaque source illisible
     */
    private void stepBallasts(java.util.function.Consumer<String> ignored) {
        List<dev.axion.definition.Ballasts.Ballast> ballasts = declaredBallasts();
        if (ballasts.isEmpty()) {
            return;
        }
        java.util.function.ToDoubleFunction<String> sources = sources();
        LevelFluidProbe probe = fluidProbe();
        double around = probe.density(getX(), getY(), getZ());
        double water = probe.waterDensity();
        float[] levels = new float[ballasts.size()];
        float[] masses = new float[ballasts.size()];
        double seconds = dev.axion.net.ServerClock.TICK_MILLIS / 1000.0;
        for (int rank = 0; rank < ballasts.size(); rank++) {
            dev.axion.definition.Ballasts.Ballast ballast = ballasts.get(rank);
            ballastTargets[rank] =
                    dev.axion.definition.Ballasts.target(ballast, ballastTargets[rank], sources, ignored);
            ballastLevels[rank] = dev.axion.definition.Ballasts.step(ballastLevels[rank], ballastTargets[rank],
                    ballast.rate(), seconds);
            levels[rank] = (float) ballastLevels[rank];
            masses[rank] = (float) dev.axion.definition.Ballasts.mass(ballastLevels[rank], ballast.capacity(), around,
                    water);
        }
        if (!Arrays.equals(levels, announcedBallasts(BALLAST_LEVELS_KEY))
                || !Arrays.equals(masses, announcedBallasts(BALLAST_MASSES_KEY))) {
            CompoundTag tag = new CompoundTag();
            tag.putIntArray(BALLAST_LEVELS_KEY, bitsOf(levels));
            tag.putIntArray(BALLAST_MASSES_KEY, bitsOf(masses));
            entityData.set(BALLASTS, tag);
        }
    }

    private static int[] bitsOf(float[] values) {
        int[] bits = new int[values.length];
        for (int rank = 0; rank < values.length; rank++) {
            bits[rank] = Float.floatToIntBits(values[rank]);
        }
        return bits;
    }

    /**
     * {@return ce que le serveur a annoncé en dernier des ballasts (ADR-213 D7), dans l'ordre de la definition : le
     * niveau de chacun ({@link #BALLAST_LEVELS_KEY}), ou la masse de son eau en kg ({@link #BALLAST_MASSES_KEY}) ; vide
     * avant}
     */
    private float[] announcedBallasts(String key) {
        int[] bits = entityData.get(BALLASTS).getIntArray(key);
        float[] values = new float[bits.length];
        for (int rank = 0; rank < bits.length; rank++) {
            values[rank] = Float.intBitsToFloat(bits[rank]);
        }
        return values;
    }

    /** {@return le niveau de chaque ballast, de 0 à 1, que le serveur a annoncé en dernier (ADR-213 D7) ; vide avant} */
    public float[] announcedBallastLevels() {
        return announcedBallasts(BALLAST_LEVELS_KEY);
    }

    /** {@return le fluide du niveau de ce côté (ADR-213 D7), avec les masses volumiques que ce côté règle} */
    LevelFluidProbe fluidProbe() {
        dev.axion.lifecycle.AxionRuntime runtime = RuntimeAccess.get();
        return new LevelFluidProbe(level(), runtime == null ? null
                : level().isClientSide() ? runtime.clientFluidDensities() : runtime.fluidDensities());
    }

    /**
     * {@return ce mouvement, avec ce que l'eau dit de l'assembly (ADR-213 D7)} : le niveau annoncé des ballasts, la part
     * immergée du disque de chaque propulseur à la pose de ses corps, et le fluide du niveau pour {@code body.depth} et
     * {@code body.fluid_density}. Au serveur comme au client.
     *
     * @param motion le mouvement, ses corps posés
     */
    public dev.axion.render.Motion withWater(dev.axion.render.Motion motion) {
        LevelFluidProbe probe = fluidProbe();
        Definition definition = document();
        DefinitionCompiler.Summary summary = summaryHeld();
        float[] thrusters = new float[0];
        if (definition != null && summary != null
                && !dev.axion.definition.Thrusters.declared(definition.root()).isEmpty()) {
            thrusters = dev.axion.definition.Propellers.immersions(definition.root(),
                    dev.axion.definition.Propellers.mounts(definition.root(), summary.nodes(), summary.anatomy()),
                    motion::body, probe);
        }
        return motion.withWater(new dev.axion.render.Motion.Water(announcedBallastLevels(), thrusters, probe));
    }

    /**
     * Fait respirer l'occupant de chaque siège étanche (ADR-213 D8) : avant son tick, que Minecraft fait après celui de
     * l'assembly, il regagne l'air que ce tick lui retirera sous l'eau, et plus. Des deux côtés, pour que la jauge d'air
     * du joueur ne descende pas entre deux annonces.
     */
    private void breatheSealedSeats() {
        Definition definition = document();
        if (definition == null || getPassengers().isEmpty()) {
            return;
        }
        boolean[] sealed = dev.axion.definition.Water.sealedSeats(definition.root());
        for (Entity passenger : getPassengers()) {
            int seat = seatOf(passenger);
            if (passenger instanceof LivingEntity living && seat >= 0 && seat < sealed.length && sealed[seat]) {
                living.setAirSupply(dev.axion.definition.Water.sealedAir(living.getAirSupply(),
                        living.getMaxAirSupply()));
            }
        }
    }

    /**
     * {@return ce que le bloc {@code water} de la definition envoie au natif, ses paramètres réglés (ADR-213 D2) ;
     * {@code null} sans bloc, sans definition ou avant sa compilation} Au serveur comme au monde prédit d'un client, qui
     * lit les paramètres que le serveur annonce.
     */
    public dev.axion.definition.Water.Wire waterWire() {
        Definition definition = document();
        if (definition == null || !dev.axion.definition.Water.declared(definition.root())) {
            return null;
        }
        DefinitionCompiler.Summary summary = summaryHeld();
        if (summary == null) {
            return null;
        }
        dev.axion.entity.AssemblyParameters tuned = parameters();
        return dev.axion.definition.Water.wire(definition.root(),
                dev.axion.definition.Water.mounts(definition.root(), summary.nodes(), summary.anatomy()), name -> {
                    if (tuned == null) {
                        return Double.NaN;
                    }
                    int index = tuned.tuning().indexOf(name);
                    return index >= 0 ? tuned.value(index) : Double.NaN;
                });
    }

    /** {@return l'hélice des propulseurs de la definition (ADR-213 D4) ; vide sans definition ni hélice déclarée} */
    public List<dev.axion.definition.Propellers.Propeller> propellers() {
        Definition definition = document();
        if (definition != propellersDefinition) {
            propellersDefinition = definition;
            declaredPropellers = definition == null ? List.of()
                    : dev.axion.definition.Propellers.of(definition.root());
        }
        return declaredPropellers;
    }

    /**
     * {@return la poussée vectorielle des propulseurs de la definition (ADR-213 D5, A247), l'axe de chacune dans le
     * repère de son corps ; vide sans definition, sans compilation ou sans propulseur orientable}
     */
    public List<dev.axion.definition.Gimbals.Gimbal> gimbals() {
        Definition definition = document();
        DefinitionCompiler.Summary summary = summaryHeld();
        if (definition != gimbalsDefinition || summary != gimbalsSummary) {
            gimbalsDefinition = definition;
            gimbalsSummary = summary;
            declaredGimbals = definition == null || summary == null ? List.of()
                    : dev.axion.definition.Gimbals.of(definition.root(),
                            dev.axion.definition.Propellers.mounts(definition.root(), summary.nodes(),
                                    summary.anatomy()));
        }
        return declaredGimbals;
    }

    /**
     * {@return l'escamotage des roues de la definition (CAP-100, ADR-228), dans le repère du corps qui porte chacune ; vide
     * sans definition, sans compilation ou sans roue escamotable} Une charnière portée par un autre corps que la roue
     * s'écarte, et se dit une fois.
     */
    public List<dev.axion.definition.Retracts.Retract> retracts() {
        Definition definition = document();
        DefinitionCompiler.Summary summary = summaryHeld();
        if (definition != retractsDefinition || summary != retractsSummary) {
            retractsDefinition = definition;
            retractsSummary = summary;
            declaredRetracts = definition == null || summary == null ? List.of()
                    : dev.axion.definition.Retracts.of(definition.root(), summary.nodes(), summary.anatomy(),
                            (path, message) -> LOGGER.warn("AXION : {} — {} : {}", definitionId(), path, message));
        }
        return declaredRetracts;
    }

    /** {@return ce qui commande l'escamotage de chaque roue} La definition suffit : la sauvegarde s'en sert (R-701). */
    private List<dev.axion.definition.JointMotors.Link> retractLinks() {
        Definition definition = document();
        if (definition != retractLinksDefinition) {
            retractLinksDefinition = definition;
            retractLinks = definition == null ? List.of()
                    : dev.axion.definition.Retracts.commands(definition.root());
        }
        return retractLinks;
    }

    /**
     * {@return ce que la source de chaque roue escamotable demande, de 0 (sortie) à 1 (rangée), dans l'ordre des roues ; vide
     * si aucune ne s'escamote} La même règle au serveur et au monde prédit (CAP-100).
     *
     * @param previous les commandes que le monde tient, {@code null} pour un corps neuf : une source illisible y laisse la
     *     roue où elle est
     * @param sources construit le lecteur des sources
     * @param ignored reçoit le nom de chaque source illisible
     */
    public float[] retractionOrders(float[] previous,
            java.util.function.Supplier<java.util.function.ToDoubleFunction<String>> sources,
            java.util.function.Consumer<String> ignored) {
        List<dev.axion.definition.JointMotors.Link> links = retractLinks();
        if (links.isEmpty()) {
            return new float[0];
        }
        float[] held = previous;
        if (held == null) {
            held = new float[links.size()];
            for (int wheel = 0; wheel < held.length; wheel++) {
                held[wheel] = wheelRetraction(wheel);
            }
        }
        float[] orders = dev.axion.definition.Retracts.commands(links, held, sources, ignored);
        retractionCommands = orders;
        return orders;
    }

    /**
     * {@return ce que la source d'une roue escamotable demandait au dernier tick, de 0 à 1 ; {@code NaN} pour une roue qui ne
     * s'escamote pas} Serveur seulement.
     *
     * @param wheel le rang de la roue dans la definition
     */
    public float wheelRetractionOrder(int wheel) {
        List<dev.axion.definition.JointMotors.Link> links = retractLinks();
        return wheel >= 0 && wheel < links.size() && links.get(wheel) != null
                && wheel < retractionCommands.length ? retractionCommands[wheel] : Float.NaN;
    }

    /** {@return le rotor et la courbe d'entrée des propulseurs de la definition (ADR-214 D5) ; vide sans}, commandes à 0 */
    public List<dev.axion.definition.Rotors.Rotor> rotors() {
        Definition definition = document();
        if (definition != rotorsDefinition) {
            rotorsDefinition = definition;
            declaredRotors = definition == null ? List.of()
                    : dev.axion.definition.Rotors.of(definition.root());
        }
        return declaredRotors;
    }

    /** {@return vrai si un cyclique de la definition se lit à une source (ADR-214 D5)} */
    public boolean commandsRotors() {
        return rotors().stream().anyMatch(rotor -> rotor.flags() != 0);
    }

    /** {@return les moteurs commandés de la definition que l'instance lit (ADR-216 D1) ; vide sans definition} */
    public List<dev.axion.definition.JointMotors.Motor> commandedMotors() {
        readJoints();
        return commandedMotors;
    }

    /** {@return les joints de la definition tels qu'une commande les juge ; aucun sans definition} */
    public dev.axion.definition.JointMotors.Table jointTable() {
        readJoints();
        return jointTable;
    }

    private void readJoints() {
        Definition definition = document();
        if (definition != commandedDefinition) {
            commandedDefinition = definition;
            commandedMotors = definition == null ? List.of() : dev.axion.definition.JointMotors.of(definition.root());
            jointTable = definition == null ? dev.axion.definition.JointMotors.Table.EMPTY
                    : dev.axion.definition.JointMotors.Table.of(definition.root());
        }
    }

    /**
     * {@return un joint à cet instant (serveur, ADR-216 D2) ; vide si la definition ne le déclare pas}
     *
     * @param name son nom
     */
    java.util.Optional<JointView> jointView(String name) {
        Definition definition = document();
        return definition == null ? java.util.Optional.empty()
                : dev.axion.render.SourceReader.view(definition.root(), serverMotion(), name);
    }

    /**
     * Commande le moteur d'un joint par l'API (serveur, ADR-216 D2) : la commande remplace celle qu'elle tenait, et vaut
     * au tick qui suit.
     *
     * @param name le nom du joint
     * @param command les grandeurs commandées
     * @return ce qu'elle est devenue ; refusée, rien ne change
     */
    JointResult driveJoint(String name, JointCommand command) {
        AuthoritativeThread.require();
        dev.axion.definition.JointMotors.Table table = jointTable();
        int rank = table.names().indexOf(name);
        boolean broken = rank >= 0 && rank < jointFlags.length && (jointFlags[rank] & JointState.BROKEN) != 0;
        JointResult result = table.judge(name, command, broken, parameterReader(parameters()));
        if (result == JointResult.APPLIED) {
            heldJointCommands.put(name, command);
            announceJointCommands();
        }
        return result;
    }

    /**
     * Rend un joint aux sources et à la definition (serveur, ADR-216 D2).
     *
     * @param name le nom du joint
     * @return {@link JointResult#RELEASED}, {@link JointResult#NOT_HELD}, ou le refus
     */
    JointResult releaseJoint(String name) {
        AuthoritativeThread.require();
        JointResult refused = jointTable().holding(name);
        if (refused != null) {
            return refused;
        }
        if (heldJointCommands.remove(name) == null) {
            return JointResult.NOT_HELD;
        }
        announceJointCommands();
        return JointResult.RELEASED;
    }

    /** {@return les commandes que l'API tient, par nom de joint (serveur)} */
    Map<String, JointCommand> heldJointCommands() {
        return heldJointCommands;
    }

    /** {@return les commandes de l'API que le serveur a annoncées, par nom de joint : celles du monde prédit} */
    public Map<String, JointCommand> announcedJointCommands() {
        return AssemblyTags.jointCommandsOf(entityData.get(JOINT_COMMANDS));
    }

    private void announceJointCommands() {
        if (!level().isClientSide()) {
            entityData.set(JOINT_COMMANDS, AssemblyTags.jointCommandsTag(heldJointCommands));
        }
    }

    /** {@return les commandes des contrôleurs pour ce tick, par nom de joint (serveur)} */
    Map<String, JointCommand> controllerJoints() {
        return controllerJoints;
    }

    /**
     * Retient les commandes des contrôleurs pour ce tick (serveur, ADR-216 D2).
     *
     * @param joints la commande de chaque joint, par nom
     */
    void controllerJoints(Map<String, JointCommand> joints) {
        controllerJoints = joints;
    }

    /**
     * Retient la consigne que chaque moteur commandé applique à ce tick (serveur, ADR-216 D4).
     *
     * @param orders leurs consignes, dans l'ordre des moteurs commandés
     */
    void appliedJointOrders(dev.axion.definition.JointMotors.Order[] orders) {
        jointSetpoints = dev.axion.render.Motion.setpoints(commandedMotors(), orders);
    }

    /**
     * {@return la valeur composée d'un paramètre de l'instance par son nom, {@code NaN} s'il n'existe pas}
     *
     * @param table les paramètres, {@code null} sans
     */
    public static java.util.function.ToDoubleFunction<String> parameterReader(
            dev.axion.entity.AssemblyParameters table) {
        return name -> {
            int index = table == null ? -1 : table.tuning().indexOf(name);
            return index < 0 ? Double.NaN : table.value(index);
        };
    }

    /**
     * {@return la position que le moteur commandé d'un joint a rapportée en dernier, ou qu'une sauvegarde lui rend
     * (ADR-216 D4) ; {@code NaN} : aucune}
     *
     * @param joint rang du joint dans la definition
     */
    float jointMotorPosition(int joint) {
        return joint >= 0 && joint < jointMotorPosition.length ? jointMotorPosition[joint] : Float.NaN;
    }

    /**
     * L'occupant de chaque siège (ADR-158 D3), sous la clé {@code s} : le client place lui-même ses
     * passagers à chaque tick, et doit savoir qui est assis où. Minecraft ne transporte que la liste des
     * passagers, dans leur ordre de montée.
     */
    private static final EntityDataAccessor<CompoundTag> SEATS =
            SynchedEntityData.defineId(AxionEntity.class, EntityDataSerializers.COMPOUND_TAG);

    /** Clé de la table des occupants dans {@link #SEATS}. */
    private static final String SEATS_KEY = "s";

    /**
     * Le facteur d'échelle voulu de l'instance (ADR-189 D4) : le client en tire la variante d'asset et de definition qu'il
     * lit, et garde l'ancienne jusqu'à ce qu'elle soit prête.
     */
    private static final EntityDataAccessor<Float> SCALE =
            SynchedEntityData.defineId(AxionEntity.class, EntityDataSerializers.FLOAT);

    /** La distance de dessin que l'instance règle (ADR-194 D3) ; -1 sans. */
    private static final EntityDataAccessor<Float> RENDER_DISTANCE =
            SynchedEntityData.defineId(AxionEntity.class, EntityDataSerializers.FLOAT);

    /** Le biais de LOD que l'instance règle (ADR-194 D3) ; 127 sans. */
    private static final EntityDataAccessor<Byte> LOD_BIAS =
            SynchedEntityData.defineId(AxionEntity.class, EntityDataSerializers.BYTE);

    /** Le réglage de dessin de l'instance : posé au serveur, annoncé au client. */
    private InstanceView view = InstanceView.NONE;

    /**
     * La masse de chaque charge portée, en kg, dans l'ordre de la definition (ADR-217 D7), sous la clé
     * {@link #LOAD_MASSES_KEY} en bits de {@code float} : posée au serveur, annoncée au client, dont le monde prédit et les
     * sources la lisent.
     */
    private static final EntityDataAccessor<CompoundTag> LOAD_MASSES =
            SynchedEntityData.defineId(AxionEntity.class, EntityDataSerializers.COMPOUND_TAG);

    /** Clé des masses dans {@link #LOAD_MASSES}. */
    private static final String LOAD_MASSES_KEY = "m";

    /**
     * Les ballasts (ADR-213 D7) : le niveau de chacun sous {@link #BALLAST_LEVELS_KEY} et la masse de son eau sous
     * {@link #BALLAST_MASSES_KEY}, en bits de {@code float}, dans l'ordre de la definition — posés au serveur, annoncés
     * au client, dont le monde prédit et les sources les lisent.
     */
    private static final EntityDataAccessor<CompoundTag> BALLASTS =
            SynchedEntityData.defineId(AxionEntity.class, EntityDataSerializers.COMPOUND_TAG);

    /** Clé des niveaux dans {@link #BALLASTS}. */
    private static final String BALLAST_LEVELS_KEY = "l";

    /** Clé des masses dans {@link #BALLASTS}. */
    private static final String BALLAST_MASSES_KEY = "m";

    /**
     * La commande de chaque surface mobile, dans l'ordre de la definition (ADR-216 D6), sous la clé
     * {@link #SURFACE_COMMANDS_KEY} en bits de {@code float} : posée au serveur, annoncée au client, dont le monde prédit et
     * les sources la lisent.
     */
    private static final EntityDataAccessor<CompoundTag> SURFACE_COMMANDS =
            SynchedEntityData.defineId(AxionEntity.class, EntityDataSerializers.COMPOUND_TAG);

    /**
     * Les commandes des voies que porte le modèle (ADR-218 D6, D9), sous la clé {@link #RAIL_COMMANDS_KEY} : posées au
     * serveur, annoncées au client, dont le monde prédit les pose.
     */
    private static final EntityDataAccessor<CompoundTag> RAIL_COMMANDS =
            SynchedEntityData.defineId(AxionEntity.class, EntityDataSerializers.COMPOUND_TAG);

    /** Clé des commandes dans {@link #RAIL_COMMANDS}. */
    private static final String RAIL_COMMANDS_KEY = "c";

    /** Clé des commandes dans {@link #SURFACE_COMMANDS}. */
    private static final String SURFACE_COMMANDS_KEY = "c";

    /**
     * Les commandes que l'API tient sur les joints (ADR-216 D3), à la forme de {@code axion:joint_commands} : posées au
     * serveur, annoncées au client qui prédit la même consigne.
     */
    private static final EntityDataAccessor<CompoundTag> JOINT_COMMANDS =
            SynchedEntityData.defineId(AxionEntity.class, EntityDataSerializers.COMPOUND_TAG);

    /** La vitesse maximale effective de l'instance, en m/s (ADR-211 D7) : posée au serveur, annoncée au client. */
    private static final EntityDataAccessor<Float> SPEED_LIMIT =
            SynchedEntityData.defineId(AxionEntity.class, EntityDataSerializers.FLOAT);

    /**
     * L'échelle des distances propre qui l'emporte (A181, CAP-117), posée au serveur et annoncée au client : une table vide
     * sans réglage, sinon {@code {scale, axes, near, far}} ({@link AssemblyTags#distanceScaleAnnouncement}).
     */
    private static final EntityDataAccessor<CompoundTag> OWN_DISTANCE_SCALE =
            SynchedEntityData.defineId(AxionEntity.class, EntityDataSerializers.COMPOUND_TAG);

    /** L'échelle des distances propre que des causes posent par l'API (serveur, A181) ; sauvegardée. */
    private dev.axion.entity.OwnDistanceScales ownDistanceScales = new dev.axion.entity.OwnDistanceScales();

    /** Les vitesses que des causes forcent par l'API (serveur, ADR-211 D4) ; sauvegardées. */
    private dev.axion.entity.ForcedSpeeds forcedSpeeds = new dev.axion.entity.ForcedSpeeds();

    /** La definition dont {@link #declaredSpeed} et {@link #speedCategory} sont lus ; {@code null} avant la lecture. */
    private Definition speedDefinition;

    /** {@code physics.max_speed} de la definition (ADR-211 D2). */
    private java.util.OptionalDouble declaredSpeed = java.util.OptionalDouble.empty();

    /** {@code category} de la definition (ADR-211 D2), ou {@code null}. */
    private dev.axion.physics.SpeedLimits.Category speedCategory;

    /**
     * Clé, dans les données persistantes d'un joueur, du nom du siège qu'il occupe (ADR-158 D3) : à son
     * retour, {@link SeatReturns} le lui rend.
     */
    static final String REMEMBERED_SEAT = "axion:seat";

    /** Clé, dans les mêmes données, de l'assembly où il est assis. */
    static final String REMEMBERED_ASSEMBLY = "axion:seat_assembly";

    /** Le siège qu'une montée en cours a choisi, le temps que Minecraft ajoute le passager ; -1 sans. */
    private int mountingSeat = SeatOccupancy.FREE;

    /**
     * Ticks avant de chercher de nouveau une sortie pour un joueur qui tient le sneak dans une assembly
     * sans place libre : la recherche complète ne se refait pas à chaque tick.
     */
    private static final int EXIT_RETRY_TICKS = 20;

    /**
     * Un passager qui s'en va : Minecraft le retire de l'assembly avant d'en demander la sortie, et son
     * siège serait déjà oublié.
     *
     * @param passenger identifiant d'entité
     * @param seat son siège, -1 sans
     * @param spot la place que la descente a déjà trouvée, {@code null} sans
     */
    private record Departure(int passenger, int seat, SeatExit.Spot spot) {}

    /** Un node perdu, en attente du tick suivant (R-712). */
    private record LostNode(int node, SeatEjection.Cause cause) {}

    /**
     * Une entrée reçue, bornée, et qui l'a écrite : le journal des variables la nomme. Deux entrées qui ne diffèrent
     * que du regard commandent la même chose (ADR-208 D4) : la file d'un véhicule endormi les rattrape.
     */
    private record QueuedInput(VehicleInput input, String writer) {

        @Override
        public boolean equals(Object other) {
            return other instanceof QueuedInput queued && writer.equals(queued.writer())
                    && commanding(input).equals(commanding(queued.input()));
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(commanding(input), writer);
        }

        private static VehicleInput commanding(VehicleInput input) {
            return input.withGaze(input.gaze().withoutLook());
        }
    }

    /**
     * Les entrées d'un siège (ADR-168 D3) : leur file, et celle que le dernier tick a appliquée, avec ce tick.
     */
    private static final class SeatInputs {
        final dev.axion.seat.InputQueue<QueuedInput> queue = new dev.axion.seat.InputQueue<>();
        /** L'entrée appliquée telle que reçue, avant ses axes : une compensation ne s'y ajoute qu'à la lecture. */
        VehicleInput received;
        /** La même, ses axes pris à leur position du tick où elle s'est appliquée. */
        VehicleInput applied;
        int appliedTick;
    }

    private static final int MILLIS_PER_TICK = 50;

    /** Les entrées de chaque siège, par rang : un tick les parcourt dans l'ordre des sièges. */
    private final Map<Integer, SeatInputs> seatInputs = new java.util.TreeMap<>();

    private Departure departure;

    /** Vrai pendant une éjection : elle n'est pas refusée. */
    private boolean ejecting;

    /** Tick où chaque joueur refusé pourra de nouveau chercher une sortie. */
    private final Map<Integer, Integer> exitRefusedUntil = new HashMap<>();
    /** Au serveur, le lacet du siège de chaque passager non joueur à sa dernière pose, pour le tourner avec lui. */
    private final Map<Integer, Float> riderYaw = new HashMap<>();

    /** Où était le siège de chaque passager quand Minecraft l'y a posé pour la dernière fois (A296). */
    private final Map<Integer, Vec3> riderSeat = new HashMap<>();

    /** Au serveur, l'azimut que chaque joueur debout a envoyé de son siège, par identifiant réseau (ADR-209, tranche 7). */
    private final Map<Integer, AssemblyState.SeatAzimuth> riderAzimuth = new HashMap<>();

    private final List<LostNode> lostNodes = new ArrayList<>();

    private SeatEjection lastEjection;

    /** Ce qui juge une place à la place du monde, pour les tests ; {@code null} en jeu. */
    private SeatExit.FreeSpot exitProbe;

    /** Les corps secondaires à la pose du dernier tick, relatifs au corps racine (client) ; aucun avant. */
    private List<Interpolation.BodyPose> tickBodies = List.of();

    @Override
    protected void defineSynchedData() {
        // La definition voyage dans les données d'apparition, l'état du corps dans les snapshots d'AXION
        // (ADR-150 D2). Seuls les sièges passent par Minecraft : ils changent à la montée et à la descente,
        // et la position que le suivi de Minecraft renvoie alors est ignorée ({@link #lerpTo}).
        entityData.define(SEATS, new CompoundTag());
        entityData.define(SCALE, 1.0f);
        entityData.define(RENDER_DISTANCE, InstanceView.NONE.distanceData());
        entityData.define(LOD_BIAS, InstanceView.NONE.biasData());
        entityData.define(SPEED_LIMIT, (float) dev.axion.api.physics.SpeedLimit.DEFAULT);
        entityData.define(LOAD_MASSES, new CompoundTag());
        entityData.define(BALLASTS, new CompoundTag());
        entityData.define(OWN_DISTANCE_SCALE, new CompoundTag());
        entityData.define(JOINT_COMMANDS, new CompoundTag());
        entityData.define(SURFACE_COMMANDS, new CompoundTag());
        entityData.define(RAIL_COMMANDS, new CompoundTag());
    }

    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);
        if (SCALE.equals(key) && level().isClientSide()) {
            syncClientScale();
        }
        if ((RENDER_DISTANCE.equals(key) || LOD_BIAS.equals(key)) && level().isClientSide()) {
            view = InstanceView.ofData(entityData.get(RENDER_DISTANCE), entityData.get(LOD_BIAS));
        }
    }

    /** Client : le facteur que le serveur a annoncé devient le facteur voulu, et sa variante se prend (ADR-189 D4). */
    private void syncClientScale() {
        double wanted = Definition.roundedFactor(entityData.get(SCALE));
        if (!inert && wanted != wantedScale) {
            dropWanted();
            wantedScale = wanted;
            tryWanted();
        }
    }

    /**
     * {@return les sièges, les commandes liées et les variables que la definition déclare, des deux côtés ; {@code null}
     * : inerte, ou pas encore compilée} Le client qui prédit y lit les commandes de son siège (ADR-168 D6).
     */
    public Seating declaredSeating() {
        return seating();
    }

    /** Ce que cette instance lit de sa definition, pris à la création de son corps (serveur, ADR-175 D4). */
    private dev.axion.definition.HeldDefinition held;

    /**
     * {@return tout ce que l'instance lit de sa definition, ou {@code null} : inerte, ou pas encore compilée} Pris une
     * fois, d'une même compilation, et gardé : un rechargement ne le change pas (ADR-175 D4) ; seule la reliure à la
     * definition suivante le remplace (D5).
     */
    dev.axion.definition.HeldDefinition held() {
        if (level().isClientSide()) {
            // Le client ne tient pas de corps natif de la definition : il suit celle que son registre porte, et se
            // rafraîchit quand ce registre change.
            dev.axion.definition.DefinitionRegistry registry = AxionEntities.definitions();
            if (heldRegistry != registry) {
                heldRegistry = registry;
                held = null;
                if (!inert) {
                    // ADR-175 D3 : l'identifiant reçu à l'apparition peut avoir été remplacé ; le serveur relie sans le
                    // redire, le client suit le même remplacement.
                    definitionId = registry.current(definitionId);
                }
            }
            // ADR-189 D4 : la variante d'échelle voulue prend la place de l'ancienne quand elle est compilée ; d'ici là, le
            // client dessine l'ancienne, entièrement. Le facteur annoncé avant que l'instance soit liée se relit ici.
            syncClientScale();
            if (!inert && wantedScale != scale) {
                if (wantedId == null && level().getGameTime() % 20 == 0) {
                    tryWanted();
                }
                if (wantedId != null && AxionEntities.held(wantedId).isPresent()) {
                    takeWanted();
                    held = null;
                }
            }
        }
        if (held == null && !inert) {
            held = AxionEntities.held(compiledId()).orElse(null);
        }
        return held;
    }

    /** L'identifiant dont l'instance lit sa definition : la variante à son échelle, la definition elle-même sans (ADR-189). */
    private String compiledId;

    /** Le facteur dont {@link #compiledId} est la variante : celui du corps natif, et du {@link #held}. */
    private double scale = 1.0;

    /** Le facteur voulu : celui qu'on a demandé, et que la sauvegarde garde ({@link AssemblyTags#SCALE}). */
    private double wantedScale = 1.0;

    /** La variante du facteur voulu, prise mais pas encore tenue ; {@code null} : rien n'attend, ou pas encore prise. */
    private String wantedId;

    /** Qui a demandé {@link #wantedScale} (ADR-201 D3) ; {@code null} tant que personne n'a changé l'échelle. */
    private String scaleCause;

    private boolean scalesReleased;
    private boolean scaleRefusalSaid;

    /** {@return l'identifiant dont l'instance lit sa definition compilée : sa variante d'échelle, sinon la definition} */
    String compiledId() {
        return compiledId != null ? compiledId : definitionId;
    }

    /** {@return le facteur dont l'instance tient la variante : celui de son corps, qui rattrape {@link #scale()}} */
    double heldScale() {
        return scale;
    }

    /** {@return la distance de dessin et le biais de LOD que l'instance règle pour elle seule (ADR-194)} */
    public InstanceView view() {
        return view;
    }

    /**
     * Règle la distance de dessin et le biais de LOD de l'instance (serveur, ADR-194 D1) : chaque client suivant
     * l'assembly les reçoit, la sauvegarde les garde.
     *
     * @param wanted le réglage ; {@link InstanceView#NONE} rend l'instance à sa definition
     * @throws IllegalStateException chez un client
     */
    public void setView(InstanceView wanted) {
        AuthoritativeThread.require();
        if (level().isClientSide()) {
            throw new IllegalStateException("setView : le réglage de dessin se pose au serveur");
        }
        applyView(wanted);
    }

    private void applyView(InstanceView wanted) {
        view = wanted;
        entityData.set(RENDER_DISTANCE, wanted.distanceData());
        entityData.set(LOD_BIAS, wanted.biasData());
    }

    /**
     * {@return le facteur d'échelle de l'instance (ADR-189), 1 sans} Celui qu'on lui a demandé : son corps le prend à la
     * reliure du tick suivant, quand sa variante est compilée.
     */
    public double scale() {
        return wantedScale;
    }

    /** L'échelle effective des distances de l'ensemble de cette assembly au dernier tick (ADR-207 D5) : 1 sans échelle. */
    private volatile float effectiveDistanceScale = 1f;

    /**
     * {@return l'échelle effective des distances de l'ensemble attaché de cette assembly au dernier tick (ADR-207 D5,
     * CAP-113)} Au serveur, celle que le natif a rapportée ; au client, celle que le serveur a annoncée.
     */
    public double distanceScale() {
        return effectiveDistanceScale;
    }

    /**
     * Retient l'échelle effective des distances du dernier tick (ADR-207 D5).
     *
     * @param scale {@code s_eff}, au moins 1
     */
    public void setDistanceScale(float scale) {
        effectiveDistanceScale = scale >= 1f ? scale : 1f;
    }

    /**
     * {@return l'échelle des distances propre qui l'emporte (A181, CAP-117), vide sans réglage} Au serveur, celle que les
     * causes posent ; au client, celle que le serveur a annoncée.
     */
    public java.util.Optional<dev.axion.api.physics.DistanceScale> ownDistanceScale() {
        if (level().isClientSide()) {
            return AssemblyTags.announcedDistanceScale(entityData.get(OWN_DISTANCE_SCALE));
        }
        return ownDistanceScales.inForce();
    }

    /** {@return le réglage d'échelle des distances que chaque cause pose (serveur, A181)} */
    public java.util.Map<String, dev.axion.api.physics.DistanceScale> distanceScaleCauses() {
        return ownDistanceScales.asMap();
    }

    /**
     * Pose l'échelle des distances propre au nom d'une cause (serveur, A181) ; la reposer la remplace.
     *
     * @param scale le réglage
     * @param cause {@code espace:chemin}
     * @throws IllegalArgumentException si la cause est mal formée
     * @throws IllegalStateException chez un client
     */
    public void setOwnDistanceScale(dev.axion.api.physics.DistanceScale scale, String cause) {
        AuthoritativeThread.require();
        if (level().isClientSide()) {
            throw new IllegalStateException("setDistanceScale : l'échelle des distances se règle au serveur");
        }
        ownDistanceScales.set(cause, scale);
    }

    /**
     * Retire l'échelle des distances qu'une cause posait (serveur, A181).
     *
     * @param cause la cause
     * @return vrai si elle en posait une
     * @throws IllegalStateException chez un client
     */
    public boolean clearOwnDistanceScale(String cause) {
        AuthoritativeThread.require();
        if (level().isClientSide()) {
            throw new IllegalStateException("clearDistanceScale : l'échelle des distances se règle au serveur");
        }
        return ownDistanceScales.release(cause);
    }

    /**
     * Annonce l'échelle des distances propre aux joueurs qui suivent l'assembly (serveur, A181).
     *
     * @param scale le réglage qui l'emporte, ou rien
     */
    void announceOwnDistanceScale(java.util.Optional<dev.axion.api.physics.DistanceScale> scale) {
        AuthoritativeThread.require();
        CompoundTag announced = AssemblyTags.distanceScaleAnnouncement(scale);
        if (!entityData.get(OWN_DISTANCE_SCALE).equals(announced)) {
            entityData.set(OWN_DISTANCE_SCALE, announced);
        }
    }

    /**
     * {@return la vitesse maximale effective de l'instance (CAP-107, ADR-211 D1), au serveur}
     *
     * @param file les lignes de {@code [vehicle_speeds]} du fichier de l'administrateur
     * @param dimensionCap le plafond de vitesse de sa dimension, en m/s
     */
    public dev.axion.api.physics.SpeedLimit speedLimit(java.util.Map<String, Double> file, double dimensionCap) {
        Definition definition = inert ? null : document();
        if (definition != speedDefinition) {
            speedDefinition = definition;
            declaredSpeed = definition == null ? java.util.OptionalDouble.empty()
                    : dev.axion.physics.SpeedLimits.declared(definition.root());
            speedCategory = definition == null ? null : dev.axion.physics.SpeedLimits.category(definition.root());
        }
        return dev.axion.physics.SpeedLimits.resolve(declaredSpeed, speedCategory, file, forcedSpeeds.asMap(),
                dimensionCap);
    }

    /** {@return le type et le sous-type que la definition déclare, ou {@code null} (ADR-211 D2)} */
    public dev.axion.physics.SpeedLimits.Category speedCategory() {
        Definition definition = inert ? null : document();
        return definition == null ? null : dev.axion.physics.SpeedLimits.category(definition.root());
    }

    /** {@return la vitesse maximale effective que le serveur a posée ou annoncée, en m/s (ADR-211 D7)} */
    public float announcedSpeedLimit() {
        return entityData.get(SPEED_LIMIT);
    }

    /**
     * Annonce la vitesse maximale effective aux joueurs qui suivent l'assembly (serveur, ADR-211 D7).
     *
     * @param metresPerSecond la vitesse, en m/s
     */
    void announceSpeedLimit(float metresPerSecond) {
        AuthoritativeThread.require();
        if (entityData.get(SPEED_LIMIT) != metresPerSecond) {
            entityData.set(SPEED_LIMIT, metresPerSecond);
        }
    }

    /** {@return les vitesses que des causes forcent par l'API (serveur, ADR-211 D4)} */
    public java.util.Map<String, Double> forcedSpeeds() {
        return forcedSpeeds.asMap();
    }

    /**
     * Force la vitesse maximale au nom d'une cause (serveur, ADR-211 D4) ; la reposer la remplace.
     *
     * @param cause {@code espace:chemin}
     * @param metresPerSecond la vitesse, en m/s
     * @throws IllegalArgumentException si la cause est mal formée ou la vitesse hors domaine
     * @throws IllegalStateException chez un client
     */
    public void forceMaxSpeed(String cause, double metresPerSecond) {
        AuthoritativeThread.require();
        if (level().isClientSide()) {
            throw new IllegalStateException("forceMaxSpeed : la vitesse maximale se force au serveur");
        }
        forcedSpeeds.force(cause, metresPerSecond);
    }

    /**
     * Retire la vitesse qu'une cause forçait (serveur, ADR-211 D4).
     *
     * @param cause la cause
     * @throws IllegalStateException chez un client
     */
    public void releaseMaxSpeed(String cause) {
        AuthoritativeThread.require();
        if (level().isClientSide()) {
            throw new IllegalStateException("releaseMaxSpeed : la vitesse maximale se règle au serveur");
        }
        forcedSpeeds.release(cause);
    }

    /**
     * {@return qui a demandé le facteur d'échelle (ADR-201 D3) : {@code axion:admin}, {@code axion:api} ou la cause d'un
     * mod ; {@code null} tant que personne n'a changé l'échelle de l'instance} Au serveur.
     */
    public String scaleCause() {
        return scaleCause;
    }

    /**
     * Demande un autre facteur d'échelle par l'API, sans nommer de cause : {@code axion:api}.
     *
     * @param factor le facteur
     * @see #setScale(double, String)
     */
    public void setScale(double factor) {
        setScale(factor, dev.axion.entity.Causes.API);
    }

    /**
     * Demande un autre facteur d'échelle (serveur, ADR-189 D3) : la variante de definition est prise, et l'instance est
     * reliée à elle, comme à une definition rechargée, par {@code AssemblyRuntime}.
     *
     * @param factor le facteur, de 0,1 à 10, arrondi au millième ; l'échelle de la definition le multiplie
     * @param cause qui le demande (ADR-201 D3), {@code espace:chemin} ; gardée avec le facteur
     * @throws IllegalArgumentException cause mal formée, hors bornes, ou plafond {@code content.max_scale_variants}
     *     atteint
     * @throws IllegalStateException chez un client, pour une assembly inerte, ou dont la definition n'est pas compilée
     */
    public void setScale(double factor, String cause) {
        AuthoritativeThread.require();
        dev.axion.entity.Causes.check(cause, "d'échelle");
        if (level().isClientSide()) {
            throw new IllegalStateException("setScale : l'échelle se change au serveur");
        }
        if (inert || held() == null) {
            throw new IllegalStateException("setScale : l'assembly de " + definitionId
                    + (inert ? " est inerte" : " n'a pas encore sa definition compilée"));
        }
        double wanted = Definition.roundedFactor(factor);
        if (wanted == wantedScale) {
            return;
        }
        String id = null;
        if (wanted != scale) {
            try {
                id = AxionEntities.acquireScale(definitionId, wanted);
            } catch (dev.axion.definition.DefinitionCompilation.VariantRefusal refusal) {
                throw new IllegalArgumentException(refusal.getMessage(), refusal);
            }
        }
        dropWanted();
        wantedId = id;
        wantedScale = wanted;
        scaleCause = cause;
        entityData.set(SCALE, (float) wanted);
        LOGGER.info("AXION : assembly {} de {} : échelle {} demandée par {} (tenue : {})", getUUID(), definitionId, wanted,
                cause, scale);
    }

    /** Rend la variante voulue, prise mais pas tenue. */
    private void dropWanted() {
        if (wantedId != null) {
            AxionEntities.releaseScale(wantedId);
            wantedId = null;
        }
    }

    /**
     * Prend la variante du facteur voulu, si elle ne l'est pas encore ; un refus se dit une fois, et se retente.
     *
     * @return vrai si la variante vient d'être prise
     */
    private boolean tryWanted() {
        if (wantedId != null || wantedScale == scale) {
            return false;
        }
        try {
            wantedId = AxionEntities.acquireScale(definitionId, wantedScale);
            return true;
        } catch (dev.axion.definition.DefinitionCompilation.VariantRefusal refusal) {
            if (!scaleRefusalSaid) {
                scaleRefusalSaid = true;
                LOGGER.warn("AXION : assembly {} de {} : l'échelle {} n'est pas prise, l'instance garde l'échelle {} : {}",
                        getUUID(), definitionId, wantedScale, scale, refusal.getMessage());
            }
            return false;
        }
    }

    /** La variante voulue devient celle que l'instance tient ; l'ancienne est rendue. */
    private void takeWanted() {
        AxionEntities.releaseScale(compiledId());
        compiledId = wantedId.equals(definitionId) ? null : wantedId;
        scale = wantedScale;
        wantedId = null;
    }

    /** Rend ce que l'instance tient et ce qu'elle a pris (ADR-189 D2), une fois : elle sort du monde, ou se relit. */
    private void releaseScales() {
        if (scalesReleased) {
            return;
        }
        scalesReleased = true;
        if (compiledId != null) {
            AxionEntities.releaseScale(compiledId);
        }
        dropWanted();
    }

    /**
     * Lit le facteur d'échelle gardé et prend la variante qui le sert (serveur, ADR-189 D4) : la sauvegarde a été écrite à
     * cette échelle, le corps naît donc de la variante, sans reliure. Si elle ne peut pas être prise — plafond, definition
     * pas encore là —, l'état est ramené à l'échelle de la definition, dit une fois, et l'instance garde le facteur voulu :
     * elle le retente à chaque seconde.
     */
    private void loadScale() {
        scalesReleased = false;
        scaleRefusalSaid = false;
        compiledId = null;
        scale = 1.0;
        wantedId = null;
        wantedScale = AssemblyTags.scale(stored,
                note -> LOGGER.warn("AXION : assembly {} de {} — {}", getUUID(), definitionId, note));
        scaleCause = AssemblyTags.scaleCause(stored,
                note -> LOGGER.warn("AXION : assembly {} de {} — {}", getUUID(), definitionId, note));
        if (inert || wantedScale == 1.0) {
            return;
        }
        try {
            String id = AxionEntities.acquireScale(definitionId, wantedScale);
            compiledId = id.equals(definitionId) ? null : id;
            scale = wantedScale;
        } catch (dev.axion.definition.DefinitionCompilation.VariantRefusal refusal) {
            scaleRefusalSaid = true;
            LOGGER.warn("AXION : assembly {} de {} : l'échelle {} gardée n'est pas prise, l'instance repart à l'échelle de sa"
                    + " definition et la reprendra dès que possible : {}", getUUID(), definitionId, wantedScale,
                    refusal.getMessage());
            AssemblyTags.scaleLengths(stored, 1.0 / wantedScale);
        }
        entityData.set(SCALE, (float) scale);
    }

    /** Le registre dont {@link #held} a été pris, au client. */
    private dev.axion.definition.DefinitionRegistry heldRegistry;

    /**
     * {@return vrai si une definition rechargée remplace celle que l'instance tient, et qu'elle est compilée} Son contenu
     * a changé (empreinte), ou elle porte un autre identifiant — elle en remplace une autre —, ou son modèle a changé
     * (ADR-175 D3, D5). Une definition qui n'est plus chargée ne relie rien : l'instance garde ce qu'elle tient.
     */
    boolean needsRebind() {
        dev.axion.definition.HeldDefinition tenue = held;
        if (level().isClientSide() || inert || tenue == null) {
            return false;
        }
        Definition now = AxionEntities.definitions().byHash(dev.axion.definition.DefinitionIds.hash(definitionId))
                .orElse(null);
        if (now == null) {
            return false;
        }
        // Une empreinte de modèle absente dit une compilation en cours : rien à relier encore.
        boolean changed = !(now.sha256().equals(tenue.definition().sha256()) && now.id().equals(definitionId)
                && AxionEntities.assetStamp(compiledId()).map(tenue.assetStamp()::equals).orElse(true));
        if (!changed && wantedScale != scale && wantedId == null && tickCount % 20 == 0 && tryWanted()) {
            // Reprise après un refus au chargement : les clients apprennent enfin le facteur.
            AuthoritativeThread.require();
            entityData.set(SCALE, (float) wantedScale);
        }
        if (changed && !now.id().equals(definitionId) && wantedScale != 1.0 && tickCount % 20 == 0
                && (wantedId == null || !Definition.baseOf(wantedId).equals(now.id()))) {
            // ADR-175 D3 : une definition qui en remplace une porte un autre identifiant ; sa variante, à l'échelle de
            // l'instance, se prend avant que l'instance lui soit reliée.
            try {
                String id = AxionEntities.acquireScale(now.id(), wantedScale);
                dropWanted();
                wantedId = id;
            } catch (dev.axion.definition.DefinitionCompilation.VariantRefusal refusal) {
                LOGGER.warn("AXION : assembly {} de {} : {} remplace sa definition, mais l'échelle {} n'y est pas prise : {}",
                        getUUID(), definitionId, now.id(), wantedScale, refusal.getMessage());
            }
        }
        String target = wantedId != null ? wantedId : compiledId();
        if (!changed && target.equals(compiledId())) {
            return false;
        }
        return AxionEntities.held(target).filter(compiled -> compiled.definition().sha256().equals(now.sha256()))
                .isPresent();
    }

    /**
     * Relie l'assembly à la definition rechargée (serveur, ADR-175 D5) : son état vivant est repris dans son NBT, mené de
     * sa révision à celle de la definition par les migrations (D3), relu contre la nouvelle definition — corps et joints
     * rapprochés par nom (D2) —, puis ses occupants reprennent leur siège par nom. Son corps natif est retiré et recréé
     * par l'appelant ({@code AssemblyRuntime}), qui en restaure l'état comme à un chargement.
     */
    void rebind() {
        AuthoritativeThread.require();
        Seating old = seating();
        int[] seated = old == null ? new int[0] : entityData.get(SEATS).getIntArray(SEATS_KEY).clone();
        int from = definitionRevision();
        CompoundTag snapshot = new CompoundTag();
        addAdditionalSaveData(snapshot);
        // ADR-189 D3 : changer d'échelle, c'est se relier à la variante ; les longueurs de l'état suivent le rapport des
        // facteurs, le corps racine reste où il est, les vitesses, les angles et les masses gardent leur valeur.
        double scaledFrom = Double.NaN;
        if (wantedId != null && !wantedId.equals(compiledId())) {
            double ratio = wantedScale / scale;
            AssemblyTags.scaleLengths(snapshot, ratio);
            LOGGER.info("AXION : assembly {} de {} : échelle {} → {} (état × {})", getUUID(), definitionId, scale,
                    wantedScale, ratio);
            scaledFrom = scale;
            takeWanted();
        }
        // ADR-175 D3 : ce que l'instance garde vivant — variables, modificateurs — suit les mêmes renommages que le NBT.
        reboundFrom = from;
        held = null;
        nodesRestored = false;
        // Les index des nodes sont ceux de la variante d'avant.
        nodeAuthors.clear();
        // ADR-178 : les poses gardées pour porter sont celles de la definition d'avant.
        carryHistory.clear();
        readAdditionalSaveData(snapshot);
        Seating fresh = seating();
        variables();
        parameters();
        if (old != null && fresh != null) {
            remapSeats(old, fresh, seated, from);
        }
        reboundFrom = NOT_REBOUND;
        if (!Double.isNaN(scaledFrom)) {
            AssemblyEvents.scaled(this, scaledFrom, scale);
        }
    }

    /**
     * Les occupants gardent leur siège par nom à la reliure (ADR-175 D5) : ceux dont la definition ne déclare plus le
     * siège prennent ensuite les premiers libres ; sans place, ils sont éjectés ({@link SeatEjection.Cause#NO_SEAT}).
     */
    private void remapSeats(Seating old, Seating fresh, int[] seated, int from) {
        java.util.Map<Integer, Entity> riders = new java.util.HashMap<>();
        getPassengers().forEach(passenger -> riders.put(passenger.getId(), passenger));
        // Une entrée sans passager (parti entre-temps) ne réserve aucun siège.
        int[] present = java.util.Arrays.stream(seated)
                .map(id -> riders.containsKey(id) ? id : SeatOccupancy.FREE).toArray();
        Map<String, String> names = revisions().successors("seats", from,
                old.seats().stream().map(Seating.Seat::name).toList());
        SeatOccupancy next = SeatPlacement.remap(old, fresh, present, names);
        List<Entity> lost = new ArrayList<>();
        List<SeatMove> moved = new ArrayList<>();
        for (int rank = 0; rank < present.length && rank < old.seats().size(); rank++) {
            Entity passenger = riders.get(present[rank]);
            if (passenger == null) {
                continue;
            }
            String name = old.seats().get(rank).name();
            int seat = next.seatOf(passenger.getId());
            if (seat == SeatOccupancy.FREE) {
                lost.add(passenger);
                moved.add(new SeatMove(passenger, name, null));
                continue;
            }
            // Le nom que le joueur garde pour son retour est désormais celui de ce siège.
            remember(passenger, fresh.seats().get(seat));
            String now = fresh.seats().get(seat).name();
            if (!now.equals(name)) {
                moved.add(new SeatMove(passenger, name, now));
            }
            if (!fresh.seats().get(seat).name().equals(names.get(name))) {
                LOGGER.info("AXION : assembly {}, reliure : le siège « {} » de {} n'existe plus ou est pris ; il est assis"
                        + " au siège « {} »", getUUID(), name, passenger.getName().getString(),
                        fresh.seats().get(seat).name());
            }
        }
        storeOccupancy(next);
        // ADR-174 D1, précision du 2026-12-17 : un siège que la reliure renomme ou retire change la place de son
        // occupant ; les écouteurs le savent, sans pouvoir le refuser (la definition a déjà changé). Celui qui ne trouve
        // plus de place est éjecté : sa place n'est déjà plus dans l'occupation, sa descente est dite ici.
        if (!moved.isEmpty()) {
            dev.axion.api.assembly.Assembly view = ForgeAxionApi.view(this);
            for (SeatMove move : moved) {
                if (move.to() == null) {
                    ContentListeners.notify(ContentListeners.seats(),
                            listener -> listener.exited(view, move.from(), move.passenger(), "ejected"),
                            "la descente du siège " + move.from());
                } else {
                    ContentListeners.notify(ContentListeners.seats(),
                            listener -> listener.switched(view, move.from(), move.to(), move.passenger()),
                            "le changement du siège " + move.from() + " au siège " + move.to());
                }
            }
        }
        for (Entity passenger : lost) {
            eject(passenger, SeatEjection.Cause.NO_SEAT);
        }
    }

    /**
     * Fixe ce que l'instance lit de sa definition au résumé dont son corps natif vient d'être créé : le même, d'une même
     * compilation (ADR-175 D4). Sans effet si la compilation n'est plus celle de ce résumé.
     *
     * @param summary le résumé de la compilation dont le corps natif est créé
     * @return ce que l'instance tient, ou {@code null}
     */
    dev.axion.definition.HeldDefinition hold(DefinitionCompiler.Summary summary) {
        if (!inert && (held == null || held.summary() != summary)) {
            // Le corps natif naît de ce résumé : l'instance suit la compilation dont il vient, même si un rechargement
            // l'a remplacée entre-temps.
            held = AxionEntities.held(compiledId()).filter(candidate -> candidate.summary() == summary).orElse(held);
        }
        return held();
    }

    /** {@return le document de la definition : celui que l'instance tient, sinon celui du registre, {@code null} : inerte} */
    /** {@return la révision et les migrations de la definition que l'instance lit} */
    dev.axion.definition.Revisions revisions() {
        Definition bound = document();
        return bound == null ? dev.axion.definition.Revisions.NONE : dev.axion.definition.Revisions.of(bound.root());
    }

    /** {@return le nom d'un paramètre d'avant la reliure en cours, mené par les migrations ; inchangé hors d'elle} */
    private String renamedParameter(String name) {
        if (reboundFrom == NOT_REBOUND) {
            return name;
        }
        for (dev.axion.definition.Revisions.Migration step : revisions().chain(reboundFrom)) {
            name = step.of("parameters").getOrDefault(name, name);
        }
        return name;
    }

    Definition document() {
        dev.axion.definition.HeldDefinition tenue = held();
        return tenue != null ? tenue.definition() : inert ? null : AxionEntities.definitions().get(definitionId).orElse(null);
    }

    /**
     * {@return la definition que l'instance lit, à son échelle (ADR-189) : la variante tenue si elle est à une autre échelle
     * que sa definition, sinon celle du registre ; {@code null} : inerte, ou inconnue} Ce que dessinent, prédisent et
     * affichent les clients.
     */
    public Definition readDefinition() {
        if (compiledId != null) {
            dev.axion.definition.HeldDefinition tenue = held();
            if (tenue != null) {
                return tenue.definition();
            }
        }
        return inert ? null : AxionEntities.definitions().get(definitionId).orElse(null);
    }

    DefinitionCompiler.Summary summaryHeld() {
        dev.axion.definition.HeldDefinition tenue = held();
        return tenue == null ? null : tenue.summary();
    }

    /** {@return les noms des nodes de l'asset de la definition tenue, dans leur ordre ; vide sans} */
    public List<String> assetNodeNames() {
        return heldNodeNames();
    }

    List<String> heldNodeNames() {
        dev.axion.definition.HeldDefinition tenue = held();
        return tenue == null ? List.of() : tenue.nodeNames();
    }

    /** {@return les sièges et les interactions de la definition, ou {@code null} : inerte, ou pas encore compilée} */
    private Seating seating() {
        // Lu une fois : chez le client, held() lâche ce qu'il tient quand le registre change, et le fil du serveur
        // intégré le change entre deux appels.
        dev.axion.definition.HeldDefinition tenue = held();
        return tenue == null ? null : tenue.seating();
    }

    /** {@return l'occupation des sièges, telle que la donnée synchronisée la porte} */
    private SeatOccupancy occupancy(Seating seating) {
        return SeatOccupancy.of(seating.seats().size(), entityData.get(SEATS).getIntArray(SEATS_KEY));
    }

    private void storeOccupancy(SeatOccupancy occupancy) {
        CompoundTag tag = new CompoundTag();
        tag.putIntArray(SEATS_KEY, occupancy.toArray());
        entityData.set(SEATS, tag);
    }

    /**
     * {@return le siège qu'occupe une entité dans cette assembly, -1 sans}
     *
     * @param passenger l'entité
     */
    public int seatOf(Entity passenger) {
        Seating seating = seating();
        return seating == null ? SeatOccupancy.FREE : occupancy(seating).seatOf(passenger.getId());
    }

    /**
     * {@return ce que chaque siège règle de son occupant, dans l'ordre de la definition : l'overlay {@code seats}} Vide sans
     * siège, ou avant que la definition ne soit compilée.
     */
    public List<Seating.Occupant> seatOccupants() {
        Seating seating = seating();
        return seating == null ? List.of() : seating.seats().stream().map(Seating.Seat::occupant).toList();
    }

    /**
     * {@return ce que son siège règle d'un passager (ADR-177 D1) : sa pose, son échelle, son œil} Sans siège connu, ou
     * avant que la definition ne soit compilée, c'est l'occupant que rien ne règle. Un siège à plusieurs poses (ADR-209
     * D4) le rend dans celle que dit sa variable : au serveur, sa valeur ; au client, celle du dernier snapshot.
     *
     * @param passenger l'entité
     */
    public Seating.Occupant occupantOf(Entity passenger) {
        Seating seating = seating();
        int seat = seating == null ? SeatOccupancy.FREE : occupancy(seating).seatOf(passenger.getId());
        if (seating == null || seat < 0 || seat >= seating.seats().size()) {
            return Seating.Occupant.DEFAULT;
        }
        Seating.Occupant occupant = seating.seats().get(seat).occupant();
        int variable = occupant.poseVariable();
        if (variable < 0) {
            return occupant;
        }
        if (!level().isClientSide()) {
            AssemblyVariables held = variables();
            return occupant.at(held == null || variable >= held.size() ? 0 : held.get(variable, seat));
        }
        return occupant.at(receivedVariables.seatValue(variable, seat));
    }

    /**
     * {@return de combien le passager est posé au-dessus du point de son siège} Assis, le décalage de monture de
     * Minecraft ; debout (ADR-177 D1), ses pieds sont au point du siège.
     *
     * @param passenger l'entité
     */
    public double riderOffset(Entity passenger) {
        return occupantOf(passenger).pose() == Seating.Pose.STAND ? 0.0 : passenger.getMyRidingOffset();
    }

    /**
     * Assis, ou debout : le client le règle, passager par passager, le temps de son dessin (ADR-177 D1).
     *
     * @return faux pendant le dessin d'un occupant que son siège met debout
     */
    @Override
    public boolean shouldRiderSit() {
        return !OccupantStance.standing();
    }

    /**
     * {@return l'occupation de chaque siège, dans l'ordre de la definition : la source {@code seat.<n>.occupied}
     * (ADR-163 D1)} Un siège dont l'occupant est perdu est libre. Vide sans sièges.
     */
    public boolean[] seatsOccupied() {
        Seating seating = seating();
        if (seating == null) {
            return new boolean[0];
        }
        SeatOccupancy occupancy = occupancy(seating);
        boolean[] occupied = new boolean[seating.seats().size()];
        for (int seat = 0; seat < occupied.length; seat++) {
            int occupant = occupancy.occupant(seat);
            occupied[seat] = occupant != SeatOccupancy.FREE && occupant != SeatOccupancy.LOST;
        }
        return occupied;
    }

    /**
     * Le clic droit d'un joueur (ADR-158 D2) : sur une assembly qui déclare des sièges ou des
     * interactions, le serveur lance son propre rayon, de l'œil du joueur dans sa direction de regard
     * et sur sa portée d'entité, contre les seuls colliders de l'assembly ; le collider touché donne son
     * node, puis le premier ancêtre qui porte une interaction ou un siège. Le point que le client a visé
     * n'est pas lu (R-1620). Un siège visé assoit le joueur ; une interaction joue son clip, que les
     * snapshots portent aux clients ; une action sans système ne fait rien (ADR-158 D6). La main secondaire
     * ne fait rien : la principale a déjà répondu.
     */
    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        Seating seating = seating();
        if (seating == null || hand != InteractionHand.MAIN_HAND
                || (seating.seats().isEmpty() && seating.interactions().isEmpty())) {
            return InteractionResult.PASS;
        }
        if (level().isClientSide()) {
            return InteractionResult.SUCCESS;
        }
        Seating.Target target = aim(player, seating);
        if (target == null) {
            return InteractionResult.PASS;
        }
        // ADR-218 : à un siège qui déclare ses boutons, un joueur n'actionne qu'eux, un autre siège compris.
        if (player.getVehicle() == this && dev.axion.definition.SeatButtons.declared(document().root(), seatOf(player))
                && !names(seatButtons(player), target)) {
            return InteractionResult.PASS;
        }
        if (target.seat() >= 0) {
            return sit(player, target.seat()) ? InteractionResult.CONSUME : InteractionResult.PASS;
        }
        if (target.interaction() < 0) {
            return InteractionResult.PASS;
        }
        // ADR-174 D1 : les écouteurs des interactions jugent d'abord ; le premier refus l'emporte, et se dit au joueur.
        Seating.Interaction interaction = seating.interactions().get(target.interaction());
        String node = interactionNode(target.interaction());
        dev.axion.api.assembly.Assembly view = ForgeAxionApi.view(this);
        String action = interaction.action().key();
        ContentListeners.Refusal refused = ContentListeners.firstRefusal(ContentListeners.interactions(),
                listener -> listener.allow(view, node, player, action), "l'interaction " + action + " sur " + node);
        if (refused != null) {
            refuse(player, refused);
            return InteractionResult.CONSUME;
        }
        if (!play(interaction, player)) {
            return InteractionResult.PASS;
        }
        ContentListeners.notify(ContentListeners.interactions(),
                listener -> listener.interacted(view, node, player, action), "l'interaction " + action + " sur " + node);
        fireTriggers(dev.axion.definition.AnimationTriggers.Kind.INTERACT, node);
        return InteractionResult.CONSUME;
    }

    /** {@return les nodes que ce joueur actionne de son siège (ADR-218), vide debout, sans siège ou sans liste} */
    private java.util.Set<String> seatButtons(Player player) {
        Definition definition = document();
        return definition == null || player.getVehicle() != this ? java.util.Set.of()
                : dev.axion.definition.SeatButtons.of(definition.root(), seatOf(player));
    }

    /**
     * {@return à quelle distance de son œil un joueur assis ici vise un bouton de son siège, en blocs ; {@code -1} s'il n'en
     * vise aucun} (ADR-218) Minecraft exclut de sa visée l'entité que le joueur chevauche quand l'œil en sort : le client
     * cherche ici ce que son clic toucherait, sur les poses qu'il dessine ; le serveur juge ensuite ce clic comme un autre.
     *
     * @param player le joueur
     */
    public double aimedSeatButton(Player player) {
        Seating seating = seating();
        DefinitionCompiler.Summary summary = summaryHeld();
        java.util.Set<String> buttons = seatButtons(player);
        if (seating == null || summary == null || buttons.isEmpty()) {
            return -1.0;
        }
        AssemblyRays.Touch touch = AssemblyRays.posed(this, interactionEye(player),
                player.getViewVector(1.0f).scale(player.getEntityReach()));
        Seating.Target target = touch == null ? null
                : seating.target(summary.anatomy().carrier(touch.body(), touch.collider()), summary.anatomy());
        if (target == null) {
            return -1.0;
        }
        return names(buttons, target) ? touch.distance() : -1.0;
    }

    /** {@return si cette liste nomme ce qui est visé, par le node de l'interaction ou par celui du siège} */
    private boolean names(java.util.Set<String> buttons, Seating.Target target) {
        return target.interaction() >= 0 && buttons.contains(interactionNode(target.interaction()))
                || target.seat() >= 0
                        && buttons.contains(dev.axion.definition.SeatButtons.seatNode(document().root(), target.seat()));
    }

    /** {@return le nom du node qui porte une interaction, tel que la definition le déclare ; vide sans} */
    private String interactionNode(int rank) {
        Definition definition = document();
        if (definition != null && definition.root().get("interaction") instanceof com.google.gson.JsonArray list
                && rank < list.size() && list.get(rank) instanceof com.google.gson.JsonObject declared
                && declared.get("node") != null) {
            return declared.get("node").getAsString();
        }
        return "";
    }

    /** Dit au joueur pourquoi son geste est refusé, et le journalise (ADR-174 D1). */
    private void refuse(Entity who, ContentListeners.Refusal refused) {
        if (who instanceof Player player) {
            player.displayClientMessage(net.minecraft.network.chat.Component.translatable(refused.reason()), true);
        }
        LOGGER.info("AXION : assembly {}, geste de {} refusé par {} ({})", getUUID(), who.getName().getString(),
                refused.modId(), refused.reason());
    }

    /**
     * {@return vrai si l'interaction a eu son effet : son clip joué, ou sa variable posée (ADR-163 D2)} Un clip
     * refusé — R-200 — se journalise.
     */
    /**
     * Les interactions {@code attach} et {@code detach} d'un socket (ADR-171 D4). {@code attach} prend le socket
     * compatible et libre le plus proche d'une autre assembly, ou le bloc que vise le joueur pour un socket qui s'ancre ;
     * le joueur lit ce qui a été fait, ou pourquoi rien ne l'a été.
     */
    private boolean attachOrDetach(Seating.Interaction interaction, Player player) {
        AttachmentRuntime runtime = AttachmentRuntime.current();
        if (runtime == null) {
            return false;
        }
        if (interaction.action() == Seating.Action.DETACH) {
            boolean detached = AttachmentRuntime.acting(player, () -> runtime.detach(this, interaction.socket(), "detached"));
            player.displayClientMessage(net.minecraft.network.chat.Component.translatable(
                    detached ? "axion.attach.detached" : "axion.attach.none_held", interaction.socket()), true);
            return detached;
        }
        net.minecraft.core.BlockPos target = null;
        if (player.pick(player.getBlockReach(), 1f, false) instanceof net.minecraft.world.phys.BlockHitResult hit
                && hit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK) {
            target = hit.getBlockPos();
        }
        net.minecraft.core.BlockPos aimed = target;
        dev.axion.api.attach.AttachResult result = AttachmentRuntime.acting(player, () -> runtime.interact(this,
                interaction.socket(), interaction.kinds(), interaction.distance(), aimed));
        player.displayClientMessage(net.minecraft.network.chat.Component.translatable(
                "axion.attach." + result.status().name().toLowerCase(java.util.Locale.ROOT), interaction.socket()),
                true);
        if (!result.attached()) {
            LOGGER.debug("AXION : assembly {}, attache refusée — {}", getUUID(), result.message());
        }
        return result.attached();
    }

    /**
     * Joue une interaction (serveur) : son action, puis sa liste d'actions, dans l'ordre, au même tick (ADR-174 D3).
     * La liste ne suit qu'une action qui a eu son effet ; {@code actions} n'en a pas d'autre.
     */
    private boolean play(Seating.Interaction interaction, Player player) {
        boolean done = interaction.action() == Seating.Action.ACTIONS
                || (interaction.action() == Seating.Action.EMIT_EVENT ? !interaction.actions().isEmpty()
                        : playAction(interaction, player));
        if (done && !interaction.actions().isEmpty()) {
            runActions(interaction.actions(), "interaction (" + player.getName().getString() + ")", player);
        }
        return done;
    }

    /**
     * Joue une interaction qu'un mod enregistre, ou {@code open_container} qu'AXION lui délègue (serveur, ADR-174 D6).
     * Une interaction que rien n'enregistre ne fait rien : la definition l'a déjà dit à son chargement.
     */
    private boolean playHandler(Seating.Interaction interaction, Player player) {
        dev.axion.definition.VehicleExtensions extensions = AxionEntities.definitions().extensions();
        java.util.Optional<dev.axion.definition.VehicleExtensions.Handler> found =
                interaction.action() == Seating.Action.OPEN_CONTAINER ? extensions.container()
                        : extensions.interaction(interaction.handler());
        if (found.isEmpty() || !(found.get().handler() instanceof dev.axion.api.assembly.InteractionHandler handler)) {
            return false;
        }
        Seating seating = seating();
        String node = interactionNode(seating == null ? -1 : seating.interactions().indexOf(interaction));
        dev.axion.api.assembly.Assembly view = ForgeAxionApi.view(this);
        return ContentListeners.call(handler, found.get().owner(), "l'interaction " + found.get().id() + " sur " + node,
                () -> handler.interact(view, node, player, interaction.parameters()), false);
    }

    /** L'état des nodes que les actions ont changé (serveur : l'autorité ; client : ce que le snapshot a porté). */
    private dev.axion.net.NodeStates nodeStates = dev.axion.net.NodeStates.NONE;
    /** Vrai une fois l'état gardé par nom relu contre la definition compilée (serveur). */
    private boolean nodesRestored;
    /** Qui a changé chaque node en dernier, au serveur, pour le diagnostic (ADR-190, Propriété) ; non sauvegardé. */
    private final java.util.Map<Integer, String> nodeAuthors = new java.util.HashMap<>();
    /** La révision d'avant, le temps d'une reliure à chaud ({@link #rebind}) ; {@link #NOT_REBOUND} hors d'elle. */
    private static final int NOT_REBOUND = -1;
    private int reboundFrom = NOT_REBOUND;

    /**
     * {@return l'état des nodes que les actions de l'assembly ont changé (ADR-174 D3)} Au serveur, l'état que son NBT
     * gardait est relu, par nom, dès que sa definition est compilée ; au client, celui du dernier snapshot.
     */
    public dev.axion.net.NodeStates nodeStates() {
        if (!nodesRestored && !level().isClientSide()) {
            Seating seating = seating();
            if (seating != null) {
                nodesRestored = true;
                java.util.Map<String, Integer> named = namedNodes();
                java.util.Map<String, AssemblyTags.SavedNode> kept = AssemblyTags.nodes(stored);
                dev.axion.net.NodeStates restored = dev.axion.net.NodeStates.NONE;
                List<String> unswapped = new ArrayList<>();
                for (java.util.Map.Entry<String, AssemblyTags.SavedNode> saved : kept.entrySet()) {
                    Integer node = named.get(saved.getKey());
                    if (node != null) {
                        AssemblyTags.SavedNode state = saved.getValue();
                        Integer swapped = state.swap() == null ? null : named.get(state.swap());
                        // ADR-190, Évolution : son remplaçant a quitté le modèle. Le remplacement tombe et le node se
                        // montre, comme rendu par swapMesh(node, null) ; caché, il ne laisserait rien à sa place. La cause
                        // d'un mod, elle, tient (CAP-39).
                        boolean gone = state.swap() != null && swapped == null;
                        if (gone) {
                            unswapped.add(saved.getKey() + " → " + state.swap());
                        }
                        List<String> causes = dev.axion.entity.NodeCauses.restore(state.hidden(), state.causes(),
                                swapped != null || seating.swapTargets().containsKey(saved.getKey()), gone);
                        restored = restored.with(new dev.axion.net.NodeStates.State(node, !causes.isEmpty(),
                                state.emissive(), state.color(), swapped == null ? -1 : swapped, causes));
                    }
                }
                List<String> unnamed = kept.keySet().stream().filter(name -> !named.containsKey(name)).toList();
                if (!unnamed.isEmpty()) {
                    LOGGER.warn("AXION : E-7012 assembly {} — état gardé de nodes que {} ne nomme plus, sans effet : {}",
                            getUUID(), definitionId, unnamed);
                }
                if (!unswapped.isEmpty()) {
                    LOGGER.warn("AXION : E-7012 assembly {} — remplacements gardés dont le node remplaçant a quitté le"
                            + " modèle de {}, retirés : {}", getUUID(), definitionId, unswapped);
                }
                // Un node de remplacement n'est pas dessiné à sa place tant qu'aucun swap_mesh ne l'y appelle ; ce que
                // le NBT gardait de lui l'emporte (il le garde aussi montré, pour ce cas).
                for (java.util.Map.Entry<String, Integer> target : seating.swapTargets().entrySet()) {
                    if (!kept.containsKey(target.getKey())) {
                        restored = restored.hide(target.getValue(), dev.axion.entity.NodeCauses.SWAP);
                    }
                }
                nodeStates = restored;
            }
        }
        return nodeStates;
    }

    /**
     * {@return l'index de chaque node de l'assembly par son nom (ADR-190 D5)} : ceux du modèle, premier du nom, puis ceux
     * que les actions de la definition nomment, tels que le natif les a résolus. Vide avant compilation.
     */
    java.util.Map<String, Integer> namedNodes() {
        Seating seating = seating();
        if (seating == null) {
            return java.util.Map.of();
        }
        java.util.Map<String, Integer> named = new java.util.LinkedHashMap<>();
        List<String> asset = heldNodeNames();
        for (int node = 0; node < asset.size(); node++) {
            if (asset.get(node) != null && !asset.get(node).isEmpty()) {
                named.putIfAbsent(asset.get(node), node);
            }
        }
        named.putAll(seating.actionNodes());
        return named;
    }

    /**
     * Note qui vient de changer un node.
     *
     * @param node son index
     * @param author le mod, ou l'action ; vide si on ne le sait pas, ce qui efface l'auteur d'avant
     */
    void noteNodeAuthor(int node, java.util.Optional<String> author) {
        author.ifPresentOrElse(who -> nodeAuthors.put(node, who), () -> nodeAuthors.remove(node));
    }

    /** {@return qui a changé ce node en dernier depuis que l'assembly est chargée, vide sans le savoir} */
    java.util.Optional<String> nodeAuthor(int node) {
        return java.util.Optional.ofNullable(nodeAuthors.get(node));
    }

    /**
     * Remplace l'état des nodes par celui qu'un mod change par l'API (serveur, ADR-190 D5) ; il part avec le snapshot
     * suivant et se sauvegarde.
     *
     * @param changed le nouvel état, calculé sur {@link #nodeStates()}
     */
    void setNodeStates(dev.axion.net.NodeStates changed) {
        nodeStates = java.util.Objects.requireNonNull(changed, "changed");
    }

    /**
     * Exécute des actions sur l'état des nodes (serveur, ADR-174 D3) : dans leur ordre, toutes au même tick ; l'état
     * part aux joueurs avec le snapshot suivant, et se sauvegarde.
     *
     * @param actions les actions
     * @param writer qui les joue, pour le journal
     */
    void runActions(List<Seating.NodeAction> actions, String writer) {
        runActions(actions, writer, null);
    }

    /**
     * Exécute des actions (serveur, ADR-174 D3, D6), comme {@link #runActions(List, String)}, une action de mod
     * comprise, à son rang.
     *
     * @param actions les actions
     * @param writer qui les joue, pour le journal
     * @param actor le joueur à l'origine de la liste, {@code null} sans
     */
    void runActions(List<Seating.NodeAction> actions, String writer, Player actor) {
        dev.axion.net.NodeStates next = nodeStates();
        // Les nodes que la liste change elle-même ; notés une fois la liste acceptée.
        List<Integer> written = new ArrayList<>();
        try {
            for (Seating.NodeAction action : actions) {
                if (action.kind() == Seating.NodeActionKind.ADDON) {
                    // L'action d'un mod voit l'état des nodes que les précédentes ont laissé, et peut le changer.
                    nodeStates = next;
                    runHandler(action, writer, actor);
                    next = nodeStates;
                    continue;
                }
                if (action.kind() == Seating.NodeActionKind.EMIT) {
                    emitEvent(action.name(), action.value(), writer);
                    continue;
                }
                if (action.kind() == Seating.NodeActionKind.REFUEL) {
                    if (Seating.NodeAction.FILL.equals(action.name())) {
                        fillAny((String) action.parameters().get("store"), (String) action.parameters().get("carrier"),
                                action.value());
                    } else {
                        refuel(action.value());
                    }
                    continue;
                }
                if (action.kind() == Seating.NodeActionKind.SET_WEAR) {
                    setWearByName(action.name().isEmpty() ? null : action.name(), action.value());
                    continue;
                }
                // ADR-236 D12 : les actions qu'une étape de part ajoute ne changent aucun node.
                if (runStageAction(action, writer)) {
                    continue;
                }
                if (action.kind() != Seating.NodeActionKind.EMIT) {
                    written.add(action.node());
                    if (action.kind() == Seating.NodeActionKind.SWAP && action.with() >= 0) {
                        written.add(action.with());
                    }
                }
                // CAP-39 : une action de definition cache et montre sous axion:action, jamais la cause d'un mod.
                next = switch (action.kind()) {
                    case HIDE -> next.hide(action.node(), dev.axion.entity.NodeCauses.ACTION);
                    case SHOW -> next.show(action.node(), dev.axion.entity.NodeCauses.ACTION);
                    case MATERIAL -> next.material(action.node(), action.emissive(), action.color());
                    case SWAP -> next.swapped(action.node(), action.with(), dev.axion.entity.NodeCauses.ACTION);
                    // Traités plus haut : un événement, un plein ou un pneu changé ne changent aucun node.
                    case EMIT, REFUEL, SET_WEAR, ADDON, SET_VARIABLE, JAM_JOINT, DISABLE_SEAT, PLAY_ANIMATION -> next;
                };
            }
        } catch (IllegalArgumentException refused) {
            // Plus de nodes touchés que le snapshot n'en porte : rien ne change, et le journal le dit.
            logRefusals(List.of("actions de " + writer + " refusées — " + refused.getMessage()));
            return;
        }
        nodeStates = next;
        written.forEach(node -> noteNodeAuthor(node, java.util.Optional.of("une action de definition")));
    }

    /** Un joint à gripper : ce que {@code jam_joint} d'une étape de part demande, envoyé au prochain tick (ADR-236 D12). */
    record Jam(int joint, float misalignment) {}

    private final List<Jam> pendingJams = new ArrayList<>();
    /** Les sièges qu'une étape de part a condamnés (ADR-236 D12) ; ce que la sauvegarde en garde vient au chantier 8. */
    private final java.util.BitSet disabledSeats = new java.util.BitSet();

    /**
     * Joue les actions que seule une étape de part porte (ADR-236 D12) : poser une variable, gripper un joint, condamner un
     * siège, jouer une animation.
     *
     * @param action l'action
     * @param writer qui la joue, pour le journal
     * @return vrai si c'en est une, jouée ; faux : elle change l'état d'un node ou relève d'un autre exécuteur
     */
    private boolean runStageAction(Seating.NodeAction action, String writer) {
        switch (action.kind()) {
            case SET_VARIABLE -> {
                AssemblyVariables held = variables();
                Seating seating = seating();
                if (held != null && seating != null && action.node() >= 0) {
                    int seats = held.declared().get(action.node()).perSeat() ? Math.max(1, seating.seats().size()) : 1;
                    try {
                        for (int seat = 0; seat < seats; seat++) {
                            held.set(action.node(), seat, action.value(), writer);
                        }
                    } catch (IllegalArgumentException refused) {
                        // ADR-167 D2 : ce que la variable règle sortirait de ses bornes ; rien ne change.
                        logRefusals(List.of(refused.getMessage() + " (" + writer + ")"));
                    }
                }
                return true;
            }
            case JAM_JOINT -> {
                if (action.node() >= 0) {
                    pendingJams.add(new Jam(action.node(), dev.axion.definition.PartStageActions.JAM_MISALIGNMENT));
                }
                return true;
            }
            case DISABLE_SEAT -> {
                disableSeat(action.node());
                return true;
            }
            case PLAY_ANIMATION -> {
                try {
                    animation.setSpeed(action.node(), 1f);
                    animation.play(action.name(), action.node(), 1f, 0f);
                } catch (IllegalArgumentException refused) {
                    LOGGER.warn("AXION : assembly {}, animation d'une étape de part refusée — {}", getUUID(),
                            refused.getMessage());
                }
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    /** Condamne un siège : plus personne n'y monte, et qui l'occupait en descend (ADR-236 D12). */
    private void disableSeat(int seat) {
        AuthoritativeThread.require();
        if (seat < 0 || disabledSeats.get(seat)) {
            return;
        }
        disabledSeats.set(seat);
        for (Entity passenger : new ArrayList<>(getPassengers())) {
            if (seatOf(passenger) == seat) {
                passenger.stopRiding();
            }
        }
    }

    /** L'étape et la santé des parts (ADR-236 D7) ; chez un client, celles que le serveur a dites (ADR-240 D9). */
    private final dev.axion.entity.PartStates partStates = new dev.axion.entity.PartStates();
    /** La santé exacte de chaque part, en fraction, par rang du {@code DEFN} (serveur, ADR-243 D6) ; 1 tant qu'aucun rapport ne dit mieux. */
    private float[] partHealth = new float[0];
    /** Ce que la tôle emporte, tel que le natif l'a publié au dernier collect (CAP-124, ADR-242) ; rien tant qu'il n'a rien dit. */
    private volatile dev.axion.entity.FollowBlock follow = dev.axion.entity.FollowBlock.NONE;
    /** Les nodes d'asset des parts du {@code DEFN}, au rang des parts, et le résumé dont ils viennent (R-940). */
    private int[] partNodes = new int[0];
    private DefinitionCompiler.Summary partNodesOf;

    /** L'origine « API » d'un impact, dans l'ordre d'{@code ImpactOrigin} du natif. */
    private static final int ORIGIN_API = 4;

    /** La definition dont on a lu les règles de dommage, et ces règles. */
    private Definition damageRulesOf;
    private dev.axion.definition.Damage.EntityRule entityRule;
    private dev.axion.definition.Damage.OccupantRule occupantRule;
    private List<dev.axion.definition.Damage.EntityRule> partEntityRules = List.of();
    private List<dev.axion.definition.Damage.OccupantRule> partOccupantRules = List.of();
    private List<String> damagedPartNames = List.of();
    private Map<String, Map<String, Map<Integer, Double>>> parameterFactors = Map.of();

    private void readDamageRules() {
        Definition definition = document();
        if (definition == damageRulesOf) {
            return;
        }
        damageRulesOf = definition;
        if (definition == null) {
            entityRule = new dev.axion.definition.Damage.EntityRule(null, null, 1.0);
            occupantRule = null;
            partEntityRules = List.of();
            partOccupantRules = List.of();
            damagedPartNames = List.of();
            parameterFactors = Map.of();
            return;
        }
        entityRule = dev.axion.definition.Damage.entitiesOrDefault(definition.root());
        occupantRule = dev.axion.definition.Damage.occupants(definition.root());
        partEntityRules = dev.axion.definition.Damage.partEntities(definition.root());
        partOccupantRules = dev.axion.definition.Damage.partOccupants(definition.root());
        damagedPartNames = dev.axion.definition.Damage.partNames(definition.root());
        parameterFactors = dev.axion.definition.Damage.parameterFactors(definition.root());
    }

    /**
     * {@return ce que l'assembly fait aux entités que cette part heurte (CAP-21, ADR-236 D12, A432)} Ce que la part ne dit pas
     * suit la règle de l'assembly ; chaque champ absent laisse le réglage du serveur.
     *
     * @param part le rang de la part du {@code DEFN} ; hors de ses parts, la règle de l'assembly
     */
    public dev.axion.definition.Damage.EntityRule damageEntities(int part) {
        readDamageRules();
        return part >= 0 && part < partEntityRules.size() ? partEntityRules.get(part) : entityRule;
    }

    /**
     * {@return ce que l'assembly fait à ceux qu'elle porte quand cette part est frappée (CAP-21, A432), {@code null} sans règle
     * déclarée}
     *
     * @param part le rang de la part du {@code DEFN} ; hors de ses parts, la règle de l'assembly
     */
    public dev.axion.definition.Damage.OccupantRule damageOccupants(int part) {
        readDamageRules();
        return part >= 0 && part < partOccupantRules.size() ? partOccupantRules.get(part) : occupantRule;
    }

    /** Le tick de jeu où le natif a reçu l'état de dommage gardé ; ses rapports ne rejouent pas les actions d'étape. */
    private long fieldRestoredAt = Long.MIN_VALUE;

    /** Le NBT garde un champ ou un état de dommage que le natif n'a pas encore reçu (ADR-241 D4). */
    private boolean fieldRestorePending;

    /** Les parts de la definition par nom, dans l'ordre du {@code DEFN} : celui où la sauvegarde les range (CAP-38). */
    List<String> damagePartNames() {
        readDamageRules();
        return damagedPartNames;
    }

    /** {@return vrai si le champ et l'état de dommage gardés attendent d'être rendus au natif (serveur)} */
    boolean fieldRestorePending() {
        return fieldRestorePending && !inert && simulated;
    }

    /**
     * {@return vrai tant que le NBT garde un état que le natif n'a pas reçu, que le corps soit né ou non} La sauvegarde ne lit
     * pas le natif alors : il rapporterait un état neuf et l'écraserait (ADR-241 D4).
     */
    boolean fieldRestoreWaiting() {
        return fieldRestorePending;
    }

    /** Rend au natif le champ et l'état de dommage gardés si le corps est né et qu'ils attendent (serveur, ADR-241 D4). */
    void restoreFieldIfDue() {
        if (fieldRestorePending()) {
            restoreField();
        }
    }

    /**
     * Rend au natif le champ et l'état de dommage que le NBT garde (serveur, ADR-241 D4) : le tick qui suit la naissance du
     * corps. Les sièges condamnés se relisent par nom ; ce que la definition ne nomme plus reste dans le NBT.
     */
    private void restoreField() {
        if (!fieldRestorePending || !FieldSaves.ready()) {
            return;
        }
        fieldRestorePending = false;
        FieldSaves.restore(this, stored);
        Seating seating = seating();
        if (seating != null) {
            List<String> names = seating.seats().stream().map(Seating.Seat::name).toList();
            for (String name : AssemblyTags.seatsOff(stored)) {
                int seat = names.indexOf(name);
                if (seat >= 0) {
                    disabledSeats.set(seat);
                }
            }
        }
    }

    /**
     * L'état de dommage vient d'être rendu au natif : l'étape de chaque part est celle que la sauvegarde gardait, et le rapport
     * qui la dit ({@link #partStates}) ne rejoue pas les actions des étapes — leurs effets (nodes cachés, variables, joints)
     * sont déjà dans la sauvegarde.
     */
    void fieldRestored() {
        fieldRestoredAt = level().getGameTime();
        syncDamageParameters();
    }

    /**
     * {@return l'étape de la part de ce rang du {@code DEFN}, {@code 0} (intacte) tant qu'aucun coup ne l'a touchée} Chez un client, la
     * dernière que le serveur a dite (ADR-240 D9).
     *
     * @param rank le rang de la part
     */
    public int partStage(int rank) {
        return partStates.stage(rank);
    }

    /**
     * {@return la santé de la part de ce rang du {@code DEFN}, de 0 à 1 ; 1 tant qu'aucun rapport ne l'a changée (serveur)}
     *
     * @param rank le rang de la part
     */
    public float partHealthOf(int rank) {
        return rank >= 0 && rank < partHealth.length ? partHealth[rank] : 1.0f;
    }

    /**
     * {@return le nom de la part de ce rang du {@code DEFN}, ou {@code "?"} si la definition ne la nomme pas}
     *
     * @param rank le rang de la part
     */
    public String partNameOf(int rank) {
        readDamageRules();
        return rank >= 0 && rank < damagedPartNames.size() ? damagedPartNames.get(rank) : "?";
    }

    /**
     * {@return les parts qui ont une santé, dans l'ordre de leur rang du {@code DEFN} (ADR-243 D6)} Vide sans definition ou
     * sans part dotée d'une {@code health}.
     */
    public List<dev.axion.api.damage.PartView> partViews() {
        Definition definition = document();
        if (definition == null) {
            return List.of();
        }
        List<dev.axion.api.damage.PartView> views = new ArrayList<>();
        int rank = 0;
        if (definition.root().get("parts") instanceof com.google.gson.JsonArray parts) {
            for (com.google.gson.JsonElement element : parts) {
                // Le rang est celui du DEFN : l'encodeur n'écrit pas une part sans root_node ni sans nom.
                if (element instanceof com.google.gson.JsonObject part && part.get("root_node") != null
                        && part.get("name") != null) {
                    if (dev.axion.definition.Damage.health(part) > 0f) {
                        views.add(new dev.axion.api.damage.PartView(part.get("name").getAsString(), rank,
                                partHealthOf(rank), partStage(rank)));
                    }
                    rank++;
                }
            }
        }
        return List.copyOf(views);
    }

    /**
     * Relit ce que la tôle emporte (CAP-124, ADR-242 D3) : une traversée de la frontière par tick, qui ne rend que l'en-tête
     * tant que rien n'a changé. Sans effet pour une definition qui ne suit pas sa tôle. Le serveur l'appelle à la fin du pas,
     * un client après le rejeu de ses champs : chacun sur ses propres entités, à son propre fil.
     *
     * @param index index du handle de l'assembly
     * @param generation génération du handle, propre au côté qui tient le champ
     * @param source d'où relire
     */
    public void pollFollow(int index, int generation, dev.axion.physics.FollowSource source) {
        Definition definition = document();
        if (definition == null || !dev.axion.definition.Follow.requested(definition.root())) {
            if (follow != dev.axion.entity.FollowBlock.NONE) {
                follow = dev.axion.entity.FollowBlock.NONE;
            }
            return;
        }
        dev.axion.entity.FollowBlock block = source.read(index, generation, follow.version());
        if (block == null || !block.unchanged()) {
            follow = block == null ? dev.axion.entity.FollowBlock.NONE : block;
        }
    }

    /** {@return ce que la tôle emporte, au dernier collect (CAP-124) ; {@link dev.axion.entity.FollowBlock#NONE} sans} */
    public dev.axion.entity.FollowBlock follow() {
        return follow;
    }

    /**
     * {@return l'écart que la déformation donne à un socket, en blocs (R-941) : la norme du décalage que sa tôle lui a
     * donné ; 0 s'il ne suit pas la tôle}
     *
     * @param node le node du socket
     */
    public float socketMisalignment(int node) {
        return follow.misalignment(node);
    }

    /**
     * {@return vrai si la pièce qui porte ce node est détruite, ou si sa tôle est rompue (R-940)} Un socket que rien ne tient
     * n'est plus valide, et ses attaches sont libérées avec un événement ; la pièce détachée (M7, C-43) suivra le même chemin.
     *
     * @param node le node du socket
     */
    public boolean carrierLost(int node) {
        DefinitionCompiler.Summary summary = summaryHeld();
        Definition definition = document();
        if (summary == null || definition == null) {
            return false;
        }
        if (partNodesOf != summary) {
            partNodes = dev.axion.definition.Follow.partNodes(definition.root(), summary.nodes());
            partNodesOf = summary;
        }
        for (int at = node; at >= 0; at = summary.anatomy().parent(at)) {
            for (int part = 0; part < partNodes.length; part++) {
                if (partNodes[part] == at) {
                    return partStage(part) >= dev.axion.definition.Damage.DESTROYED || follow.ruptured(part);
                }
            }
        }
        return false;
    }

    /**
     * Retient ce que l'étape de dommage a changé aux parts (serveur, ADR-236 D7) : leurs étapes, la cause
     * {@code axion:damage} des paramètres (CAP-39) puis les actions des étapes franchies (D12).
     *
     * @param reports les parts dont la santé a changé ce tick
     * @return ceux dont l'étape a changé, hors relecture d'une sauvegarde
     */
    List<dev.axion.physics.PartDamageReport> applyPartDamage(List<dev.axion.physics.PartDamageReport> reports) {
        readDamageRules();
        List<int[]> changes = new ArrayList<>();
        List<dev.axion.physics.PartDamageReport> told = new ArrayList<>();
        for (dev.axion.physics.PartDamageReport report : reports) {
            if (report.part() < 0 || report.part() >= dev.axion.definition.Damage.MAX_ZONES) {
                continue;
            }
            partStates.set(report.part(), report.to(), report.health());
            if (report.part() >= partHealth.length) {
                int old = partHealth.length;
                partHealth = java.util.Arrays.copyOf(partHealth, report.part() + 1);
                java.util.Arrays.fill(partHealth, old, partHealth.length, 1.0f);
            }
            partHealth[report.part()] = report.health();
            // Le rapport d'une relecture de sauvegarde (origine API, sans rang ni énergie) ne rejoue pas les actions d'étape.
            boolean restored = report.source() == ORIGIN_API && report.seq() == 0 && report.energy() == 0f
                    && level().getGameTime() - fieldRestoredAt <= 1;
            if (report.from() != report.to() && !restored) {
                changes.add(new int[] {report.part(), report.from(), report.to()});
                told.add(report);
            }
        }
        if (!changes.isEmpty()) {
            syncDamageParameters();
        }
        runStageChanges(changes);
        return told;
    }

    /** Pose la cause {@code axion:damage} des paramètres que {@code damage.parameters} nomme (CAP-39, ADR-236 D12). */
    private void syncDamageParameters() {
        dev.axion.entity.AssemblyParameters held = parameterFactors.isEmpty() ? null : parameters();
        if (held != null) {
            partStates.drive(held, parameterFactors, damagedPartNames);
        }
    }

    /** {@return l'étape et la santé des parts, ce que le réseau en envoie (ADR-240 D9)} */
    public dev.axion.entity.PartStates partStates() {
        return partStates;
    }

    /**
     * Pose l'étape et la santé que le serveur a envoyées (client, ADR-240 D9) : le miroir des paramètres se recompose avec
     * elles.
     *
     * @param parts les parts changées
     */
    public void receiveDamage(List<dev.axion.net.DamageStateMessage.Part> parts) {
        partStates.receive(parts);
    }

    /** {@return vrai si une étape de part a condamné ce siège (ADR-236 D12)} */
    public boolean seatDisabled(int seat) {
        return seat >= 0 && disabledSeats.get(seat);
    }

    /** {@return les joints que des étapes de part ont demandé de gripper, une seule fois (serveur, ADR-236 D12)} */
    List<Jam> takeJams() {
        if (pendingJams.isEmpty()) {
            return List.of();
        }
        List<Jam> taken = List.copyOf(pendingJams);
        pendingJams.clear();
        return taken;
    }

    /**
     * Joue ce que déclenchent les étapes que les parts viennent de franchir (serveur) : les animations dont le déclencheur
     * est {@code stage:<part>:<étape>} (R-1440, A418), puis les actions de {@code on_part_stage} (ADR-236 D12), qui ont le
     * dernier mot sur une même couche.
     *
     * @param changes les parts dont l'étape a changé ce tick : leur rang du {@code DEFN}, l'étape d'avant et l'étape d'après
     */
    void runStageChanges(List<int[]> changes) {
        for (int[] change : changes) {
            if (change[0] >= 0 && change[0] < damagePartNames().size()) {
                animationTriggers().entering(damagePartNames().get(change[0]), change[1], change[2]).forEach(this::play);
            }
        }
        Seating seating = seating();
        if (seating == null || seating.stages().isEmpty()) {
            return;
        }
        for (int[] change : changes) {
            List<Seating.NodeAction> actions = seating.stages().entering(change[0], change[1], change[2]);
            if (!actions.isEmpty()) {
                runActions(actions, "la part " + seating.stages().partName(change[0]) + " (étape "
                        + dev.axion.definition.Damage.STAGES.get(Math.min(change[2], dev.axion.definition.Damage.STAGES.size() - 1))
                        + ")");
            }
        }
    }

    /** Les déclencheurs des animations de la definition, relus quand elle change (ADR-174 D4). */
    private dev.axion.definition.AnimationTriggers animationTriggers = dev.axion.definition.AnimationTriggers.NONE;
    private Definition triggersOf;
    /** Les variables que des déclencheurs {@code var:} suivent : non nulle au tick d'avant. */
    private final java.util.Map<String, Boolean> triggerVariables = new java.util.HashMap<>();

    /** {@return les déclencheurs des animations que la definition de l'assembly déclare (ADR-174 D4)} */
    public dev.axion.definition.AnimationTriggers animationTriggers() {
        Definition definition = document();
        if (definition == null) {
            return dev.axion.definition.AnimationTriggers.NONE;
        }
        if (definition != triggersOf) {
            animationTriggers = dev.axion.definition.AnimationTriggers.of(definition.root());
            triggersOf = definition;
            triggerVariables.clear();
        }
        return animationTriggers;
    }

    /**
     * Joue le clip de chaque animation que ce fait déclenche (serveur, ADR-174 D4), depuis son début. Un clip refusé —
     * R-200 — se journalise.
     *
     * @param kind ce qui a eu lieu
     * @param key ce qu'il nomme
     */
    void fireTriggers(dev.axion.definition.AnimationTriggers.Kind kind, String key) {
        if (level().isClientSide()) {
            return;
        }
        animationTriggers().matching(kind, key).forEach(this::play);
    }

    /** Joue le clip d'un déclencheur, depuis son début ; refusé (R-200), il se journalise. */
    private void play(dev.axion.definition.AnimationTriggers.Trigger trigger) {
        try {
            animation.setSpeed(trigger.layer(), 1f);
            animation.play(trigger.clip(), trigger.layer(), 1f, 0f, trigger.mask());
        } catch (IllegalArgumentException refused) {
            LOGGER.warn("AXION : assembly {}, déclencheur de l'animation {} refusé — {}", getUUID(),
                    trigger.animation(), refused.getMessage());
        }
    }

    /**
     * Les déclencheurs {@code var:} (serveur, ADR-174 D4) : une variable qui devient non nulle joue le clip, revenue à 0
     * elle l'arrête. Relevé une fois par tick, après les entrées.
     */
    private void watchTriggerVariables() {
        dev.axion.definition.AnimationTriggers triggers = animationTriggers();
        AssemblyVariables held = triggers.triggers().isEmpty() ? null : variables();
        if (held == null) {
            return;
        }
        for (String name : triggers.watchedVariables()) {
            // ADR-174 D2 : var:<nom>, ou var:<nom>.<siège> pour une variable par siège.
            dev.axion.definition.Variables.Reading reading = held.declared().resolve(name, held.seats());
            if (reading == null) {
                continue;
            }
            boolean on = (reading.seat() < 0 ? held.get(reading.variable())
                    : held.get(reading.variable(), reading.seat())) != 0.0;
            Boolean before = triggerVariables.put(name, on);
            if (before == null || before == on) {
                continue;
            }
            for (dev.axion.definition.AnimationTriggers.Trigger trigger
                    : triggers.matching(dev.axion.definition.AnimationTriggers.Kind.VAR, name)) {
                try {
                    if (on) {
                        animation.setSpeed(trigger.layer(), 1f);
                        animation.play(trigger.clip(), trigger.layer(), 1f, 0f, trigger.mask());
                    } else {
                        animation.stop(trigger.layer(), 0f);
                    }
                } catch (IllegalArgumentException refused) {
                    LOGGER.warn("AXION : assembly {}, déclencheur de l'animation {} refusé — {}", getUUID(),
                            trigger.animation(), refused.getMessage());
                }
            }
        }
    }

    /** Les événements que la definition déclare, relus quand elle change. */
    private dev.axion.definition.ContentEvents contentEvents = dev.axion.definition.ContentEvents.NONE;
    private Definition eventsOf;

    /** {@return les événements de contenu que la definition de l'assembly déclare (ADR-174 D2)} */
    public dev.axion.definition.ContentEvents contentEvents() {
        Definition definition = document();
        if (definition == null) {
            return dev.axion.definition.ContentEvents.NONE;
        }
        if (definition != eventsOf) {
            contentEvents = dev.axion.definition.ContentEvents.of(definition.root());
            eventsOf = definition;
        }
        return contentEvents;
    }

    /**
     * Émet un événement de contenu (serveur, ADR-174 D2) : les écouteurs des mods le reçoivent tout de suite, et les
     * joueurs que sa déclaration désigne avec le snapshot de ce tick.
     *
     * @param event son nom
     * @param value sa valeur
     * @param writer qui l'émet, pour le journal
     * @throws IllegalArgumentException si la definition ne le déclare pas
     */
    void emitEvent(String event, double value, String writer) {
        AuthoritativeThread.require();
        dev.axion.definition.ContentEvents declared = contentEvents();
        int rank = declared.indexOf(event);
        if (rank < 0) {
            throw new IllegalArgumentException("événement « " + event + " » inconnu de " + definitionId + " ; elle"
                    + " déclare : " + String.join(", ", declared.names()));
        }
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("événement « " + event + " » : valeur " + value + " non finie");
        }
        // ADR-174, axe Diagnostic : /axion events montre les derniers.
        ContentEventLog.record(new ContentEventLog.Entry(level().getGameTime(), getUUID(), definitionId, event, value,
                writer));
        dev.axion.api.assembly.Assembly view = ForgeAxionApi.view(this);
        ContentListeners.notify(ContentListeners.events(), listener -> listener.onEvent(view, event, value),
                "l'événement " + event + " de " + writer);
        fireTriggers(dev.axion.definition.AnimationTriggers.Kind.EVENT, event);
        dev.axion.definition.ContentEvents.Replicate replicate = declared.declared().get(rank).replicate();
        if (replicate != dev.axion.definition.ContentEvents.Replicate.NONE) {
            dev.axion.forge.net.AxionNetwork.queueEvent(this, rank, value,
                    replicate == dev.axion.definition.ContentEvents.Replicate.OCCUPANTS);
        }
    }

    /** Ce qui est dans chaque capteur déclaré (ADR-174 D5) : une assembly, ou une entité, par une clé. */
    private java.util.List<java.util.Set<Long>> sensorOccupants = java.util.List.of();

    /** Les noms des capteurs dont {@link #sensorOccupants} tient le contenu, dans l'ordre de la definition. */
    private java.util.List<String> sensorNames = java.util.List.of();

    /** Son corps est parti sans qu'elle quitte le monde : le suivant reprend ce que ses capteurs tenaient. */
    private boolean sensorsCarried;

    /**
     * Ce que le corps neuf a revu dans chaque capteur depuis sa création, tant que la réconciliation est ouverte ;
     * {@code null} sinon.
     */
    private java.util.List<java.util.Set<Long>> sensorsConfirmed;

    /**
     * Son corps natif va partir sans qu'elle quitte le monde — fin de suivi, ou reliure (ADR-174 D5, précision du
     * 2026-12-08) : ce que ses capteurs tiennent passe au corps suivant, qui le confirmera ou le fera sortir.
     */
    void carrySensors() {
        sensorsCarried = true;
    }

    /**
     * Le corps se crée (serveur, ADR-174 D5). Un corps qui en remplace un autre, aux mêmes capteurs, en reprend le
     * contenu sans le redire, et ouvre une réconciliation que {@link #settleSensors} ferme ; sinon les capteurs
     * repartent vides.
     *
     * @param names les noms des capteurs que la definition déclare, dans son ordre
     * @return vrai si une réconciliation s'ouvre
     */
    boolean resetSensors(java.util.List<String> names) {
        boolean carry = sensorsCarried && names.equals(sensorNames);
        sensorsCarried = false;
        sensorNames = java.util.List.copyOf(names);
        java.util.List<java.util.Set<Long>> fresh = new ArrayList<>(names.size());
        for (int i = 0; i < names.size(); i++) {
            fresh.add(new java.util.LinkedHashSet<>());
        }
        if (carry) {
            sensorsConfirmed = fresh;
            return true;
        }
        sensorsConfirmed = null;
        sensorOccupants = fresh;
        return false;
    }

    /** {@return vrai tant que le corps neuf n'a pas confirmé ce que ses capteurs reprenaient} */
    boolean sensorsSettling() {
        return sensorsConfirmed != null;
    }

    /**
     * Le corps neuf a rapporté son premier état, et les entrées de son premier pas sont passées : ce qu'il n'a pas revu
     * dans un capteur en sort, chacun avec son événement (ADR-174 D5, précision du 2026-12-08).
     */
    void settleSensors() {
        java.util.List<java.util.Set<Long>> confirmed = sensorsConfirmed;
        if (confirmed == null) {
            return;
        }
        sensorsConfirmed = null;
        for (int sensor = 0; sensor < sensorOccupants.size() && sensor < confirmed.size(); sensor++) {
            for (long other : new ArrayList<>(sensorOccupants.get(sensor))) {
                if (!confirmed.get(sensor).contains(other)) {
                    sensorChanged(sensor, false, other);
                }
            }
        }
    }

    /**
     * Quelque chose entre dans un capteur, ou en sort (serveur, ADR-174 D5) : le compte change, et l'événement
     * {@code sensor.<nom>.enter} ou {@code sensor.<nom>.exit} part, de valeur le compte après.
     *
     * @param sensor le rang du capteur
     * @param enter vrai pour une entrée
     * @param other ce qui entre ou sort : une assembly ou une entité, par une clé
     */
    void sensorChanged(int sensor, boolean enter, long other) {
        dev.axion.definition.Sensors declared = dev.axion.definition.Sensors.of(
                java.util.Optional.ofNullable(document()).map(Definition::root).orElse(new com.google.gson.JsonObject()));
        if (sensor < 0 || sensor >= sensorOccupants.size() || sensor >= declared.declared().size()) {
            return;
        }
        java.util.Set<Long> inside = sensorOccupants.get(sensor);
        if (sensorsConfirmed != null) {
            // Réconciliation ouverte : l'entrée confirme ce qui y était, sans se redire. La sortie de ce que le corps
            // neuf n'a pas encore revu est l'adieu du corps parti — le handle est le même : settleSensors la tranchera.
            java.util.Set<Long> seen = sensorsConfirmed.get(sensor);
            if (enter) {
                seen.add(other);
            } else if (!seen.remove(other)) {
                return;
            }
        }
        if (!(enter ? inside.add(other) : inside.remove(other))) {
            return;
        }
        dev.axion.definition.Sensors.Sensor named = declared.declared().get(sensor);
        try {
            emitEvent(enter ? named.enterEvent() : named.exitEvent(), inside.size(), "capteur " + named.name());
        } catch (IllegalArgumentException refused) {
            LOGGER.warn("AXION : assembly {}, capteur {} — {}", getUUID(), named.name(), refused.getMessage());
        }
    }

    /**
     * {@return ce qui est dans un capteur déclaré, dans l'ordre d'entrée (serveur, ADR-174 D5)} Une entité qui n'est
     * plus chargée n'y figure pas.
     *
     * @param sensor le nom du capteur
     * @throws IllegalArgumentException si la definition ne le déclare pas
     */
    List<Entity> sensorOccupants(String sensor) {
        dev.axion.definition.Sensors declared = dev.axion.definition.Sensors.of(
                java.util.Optional.ofNullable(document()).map(Definition::root).orElse(new com.google.gson.JsonObject()));
        int rank = declared.indexOf(sensor);
        if (rank < 0) {
            throw new IllegalArgumentException("capteur « " + sensor + " » inconnu de " + definitionId);
        }
        List<Entity> inside = new ArrayList<>();
        if (rank < sensorOccupants.size()) {
            for (long key : sensorOccupants.get(rank)) {
                // Une entité par son identifiant réseau ; une assembly par son handle, dont l'index est le sien.
                Entity found = level().getEntity(key < 0 ? (int) (-1L - key) : (int) (key >>> 32));
                if (found != null) {
                    inside.add(found);
                }
            }
        }
        return inside;
    }

    /** {@return ce que compte chaque capteur déclaré, dans l'ordre de la definition (serveur, ADR-174 D5)} */
    public int[] sensorCounts() {
        int[] counts = new int[sensorOccupants.size()];
        for (int i = 0; i < counts.length; i++) {
            counts[i] = sensorOccupants.get(i).size();
        }
        return counts;
    }

    /**
     * Joue l'interaction de ce rang pour un joueur, comme son clic le ferait une fois jugé (serveur) : ce qu'un essai
     * appelle sans viser son node.
     *
     * @param rank le rang de l'interaction dans la definition
     * @param player le joueur
     * @return vrai si elle a eu son effet
     */
    boolean playInteraction(int rank, Player player) {
        Seating seating = seating();
        return seating != null && rank >= 0 && rank < seating.interactions().size()
                && play(seating.interactions().get(rank), player);
    }

    /** Une action qu'un mod enregistre (ADR-174 D6) ; que rien n'enregistre, elle ne fait rien. */
    private void runHandler(Seating.NodeAction action, String writer, Player actor) {
        java.util.Optional<dev.axion.definition.VehicleExtensions.Handler> found =
                AxionEntities.definitions().extensions().action(action.name());
        if (found.isEmpty() || !(found.get().handler() instanceof dev.axion.api.assembly.ActionHandler handler)) {
            return;
        }
        dev.axion.api.assembly.Assembly view = ForgeAxionApi.view(this);
        ContentListeners.call(handler, found.get().owner(), "l'action " + action.name() + " de " + writer, () -> {
            handler.perform(view, action.parameters(), actor);
            return null;
        }, null);
    }

    private boolean playAction(Seating.Interaction interaction, Player player) {
        if (interaction.action() == Seating.Action.ADDON || interaction.action() == Seating.Action.OPEN_CONTAINER) {
            return playHandler(interaction, player);
        }
        if (interaction.action() == Seating.Action.SET_VARIABLE) {
            AssemblyVariables held = interaction.variable() < 0 ? null : variables();
            if (held == null) {
                return false;
            }
            // ADR-174 D2 : une variable par siège s'écrit au siège de qui clique ; debout, il n'en a pas.
            int seat = held.declared().get(interaction.variable()).perSeat() ? seatOf(player) : 0;
            if (seat < 0) {
                logRefusals(List.of("variable par siège « " + held.declared().get(interaction.variable()).name()
                        + " » : " + player.getName().getString() + " n'est assis à aucun siège"));
                return false;
            }
            try {
                held.set(interaction.variable(), seat, interaction.value(),
                        "interaction (" + player.getName().getString() + ")");
            } catch (IllegalArgumentException refused) {
                // ADR-167 D2 : ce que la variable règle sortirait de ses bornes ; rien ne change.
                logRefusals(List.of(refused.getMessage() + " (interaction de " + player.getName().getString() + ")"));
                return false;
            }
            return true;
        }
        if ((interaction.action() == Seating.Action.ATTACH || interaction.action() == Seating.Action.DETACH)
                && interaction.socket() != null) {
            return attachOrDetach(interaction, player);
        }
        if (interaction.action() != Seating.Action.TOGGLE_ANIMATION
                && interaction.action() != Seating.Action.PLAY_ANIMATION) {
            return false;
        }
        try {
            if (interaction.action() == Seating.Action.TOGGLE_ANIMATION) {
                animation.toggle(interaction.clip(), interaction.layer());
            } else {
                animation.setSpeed(interaction.layer(), 1f);
                animation.play(interaction.clip(), interaction.layer(), 1f, 0f);
            }
            return true;
        } catch (IllegalArgumentException refused) {
            LOGGER.warn("AXION : assembly {}, interaction refusée — {}", getUUID(), refused.getMessage());
            return false;
        }
    }

    /**
     * {@return les commandes génériques qu'un siège lie (ADR-163 D2), vide sans siège de ce rang ou sans definition
     * compilée}
     *
     * @param seat rang du siège
     */
    public List<Seating.Binding> seatBindings(int seat) {
        Seating seating = seating();
        return seating == null || seat < 0 || seat >= seating.seats().size()
                ? List.of()
                : seating.seats().get(seat).bindings();
    }

    /**
     * {@return les axes d'un siège (ADR-208 D1), vide sans siège de ce rang ou sans definition compilée}
     *
     * @param seat rang du siège
     */
    public List<Seating.Axis> seatAxes(int seat) {
        Seating seating = seating();
        return seating == null || seat < 0 || seat >= seating.seats().size()
                ? List.of()
                : seating.seats().get(seat).axes();
    }

    /**
     * {@return ce siège tel que la definition le compile, {@code null} sans siège de ce rang ou sans definition}
     *
     * @param seat rang du siège
     */
    public Seating.Seat declaredSeat(int seat) {
        Seating seating = seating();
        return seating == null || seat < 0 || seat >= seating.seats().size() ? null : seating.seats().get(seat);
    }

    /** {@return vrai si ce siège envoie des entrées : un contrôle, une commande liée ou un axe (ADR-163, ADR-208)} */
    public boolean seatTakesInput(int seat) {
        Seating seating = seating();
        return seating != null && seat >= 0 && seat < seating.seats().size() && seating.seats().get(seat).takesInput();
    }

    /**
     * {@return vrai si ce passager tient le siège {@code driver} de ce véhicule : celui que son client prédit (ADR-168
     * D1)} Un véhicule l'est par sa definition, roues ou non (ADR-204 D4).
     *
     * @param passenger le passager
     */
    public boolean drivenBy(Entity passenger) {
        Seating seating = seating();
        int seat = seatOf(passenger);
        return seating != null && seat >= 0 && seat < seating.seats().size() && seating.seats().get(seat).driver()
                && declaresVehicle();
    }

    /**
     * {@return vrai si sa definition est un véhicule : {@code "kind": "vehicle"} au schéma 12, des roues avant (ADR-204
     * D1)} Faux tant qu'elle n'est pas chargée.
     */
    public boolean declaresVehicle() {
        Definition definition = document();
        return definition != null && dev.axion.definition.Thrusters.vehicle(definition.root());
    }

    /**
     * {@return l'entrée telle que le serveur la retient de ce siège (R-1110)} Le monde prédit l'applique bornée de même
     * (ADR-168 D3).
     *
     * @param seat le rang du siège
     * @param input l'entrée envoyée
     */
    public VehicleInput sanitizedInput(int seat, VehicleInput input) {
        Seating seating = seating();
        return seating == null || seat < 0 || seat >= seating.seats().size() ? VehicleInput.NONE
                : input.sanitized(seating.seats().get(seat));
    }

    /**
     * {@return les variables de l'assembly (serveur, ADR-163 D2), {@code null} si sa definition n'est pas encore
     * compilée, ou au client} Créées à la première demande, à leur défaut puis aux valeurs que la sauvegarde gardait
     * ({@code axion:vars}). Une definition recompilée les refait, en gardant la valeur de chaque variable qui existe
     * encore et l'accepte.
     */
    public AssemblyVariables variables() {
        Seating seating = level().isClientSide() ? null : seating();
        if (seating == null) {
            return null;
        }
        if (variables == null || variables.declared() != seating.variables()) {
            AssemblyVariables fresh = new AssemblyVariables(seating.variables(),
                    seating.seats().stream().map(Seating.Seat::name).toList());
            List<String> refusals = new ArrayList<>();
            if (variables != null && reboundFrom != NOT_REBOUND) {
                refusals.addAll(fresh.adopt(variables,
                        revisions().successors("variables", reboundFrom, variables.names()),
                        revisions().successors("seats", reboundFrom, variables.seats())));
            } else if (variables != null) {
                refusals.addAll(fresh.adopt(variables));
            } else {
                refusals.addAll(fresh.restore(AssemblyTags.variables(stored)));
                // ADR-174 D2 : celles de chaque siège, par son nom.
                refusals.addAll(fresh.restoreSeats(AssemblyTags.seatVariables(stored)));
            }
            for (String refusal : refusals) {
                LOGGER.warn("AXION : assembly {} — {}", getUUID(), refusal);
            }
            // ADR-175 D2 : ce que le NBT garde et que cette definition ne reprend pas se dit, une fois par definition.
            List<String> unclaimed = fresh.unclaimed(AssemblyTags.variables(stored), AssemblyTags.seatVariables(stored));
            if (!unclaimed.isEmpty()) {
                LOGGER.warn("AXION : E-7012 assembly {} — variables gardées que {} ne reprend pas, sans effet : {}",
                        getUUID(), definitionId, unclaimed);
            }
            // ADR-167 D4 : une écriture explicite se juge avec ce que la variable règle.
            fresh.guard((index, next) -> {
                dev.axion.entity.AssemblyParameters table = parameters();
                return table == null ? null : table.refusal(index, next);
            });
            variables = fresh;
        }
        return variables;
    }

    /**
     * {@return les paramètres réglés de l'assembly (ADR-167), {@code null} si sa definition n'est pas encore compilée}
     *
     * <p>Au serveur, ils sont créés à la première demande, à leur base, puis avec les modificateurs que la sauvegarde
     * gardait ({@code axion:params}). Une definition recompilée les refait, en reprenant chaque modificateur : celui
     * que ses nouvelles bornes refusent, ou qui vise un paramètre qu'elle n'a plus, reste posé mais inactif, et se dit
     * ({@code E-7011}).
     *
     * <p>Les modificateurs déclarés suivent les variables (D4) : au serveur, à chaque lecture où elles ont changé.
     *
     * <p>Au client, c'est leur miroir (D8) : les modificateurs du plus récent snapshot, rejoués sur la definition reçue
     * avec les variables reçues — les valeurs du serveur, au bit près. Il se lit ; rien ne l'écrit que le snapshot
     * suivant.
     */
    public dev.axion.entity.AssemblyParameters parameters() {
        dev.axion.definition.Tuning tuning = tuning();
        if (tuning == null) {
            return null;
        }
        if (level().isClientSide()) {
            double fuelMass = receivedFuelMass();
            if (parameters == null || parameters.tuning() != tuning || mirroredParameters != receivedParameters
                    || mirroredVariables != receivedVariables || mirroredFuelMass != fuelMass
                    || mirroredDamage != partStates.shared()) {
                double[] variables = new double[receivedVariables.count()];
                for (int i = 0; i < variables.length; i++) {
                    variables[i] = receivedVariables.value(i);
                }
                parameters = dev.axion.entity.AssemblyParameters.mirror(tuning, receivedParameters, variables);
                parameters.engineCause(dev.axion.definition.EnergySpec.MASS_CAUSE,
                        dev.axion.api.assembly.Parameters.MASS, fuelMass);
                mirroredParameters = receivedParameters;
                mirroredVariables = receivedVariables;
                mirroredFuelMass = fuelMass;
                mirroredDamage = partStates.shared();
                readDamageRules();
                partStates.drive(parameters, parameterFactors, damagedPartNames);
            }
            return parameters;
        }
        AssemblyVariables held = variables();
        if (parameters == null || parameters.tuning() != tuning) {
            dev.axion.entity.AssemblyParameters fresh = new dev.axion.entity.AssemblyParameters(tuning);
            // Les déclarés d'abord, pour que le rejeu des modificateurs relus les compte.
            if (held != null) {
                fresh.vary(held.values());
            }
            variedBy = held;
            variedVersion = held == null ? -1L : held.version();
            List<String> lines = parameters != null
                    ? fresh.adopt(parameters, this::renamedParameter)
                    : fresh.restore(AssemblyTags.parameters(stored), dev.axion.entity.AssemblyParameters.SAVE);
            for (String line : lines) {
                LOGGER.warn("AXION : E-7011 assembly {} — {}", getUUID(), line);
            }
            parameters = fresh;
            if (stores != null) {
                syncFuelMass();
            }
        } else if (held != null && (held != variedBy || held.version() != variedVersion)) {
            parameters.vary(held.values());
            variedBy = held;
            variedVersion = held.version();
        }
        return parameters;
    }

    /**
     * {@return la table des paramètres de l'assembly, {@code null} si sa definition n'est pas encore compilée} : celle
     * de sa definition, avec les paramètres des mods des contrôleurs que l'API a attachés (ADR-167 D9, Q6). Elle ne se
     * refait qu'au changement de l'une ou des autres ; une table refaite refait les paramètres, qui reprennent leurs
     * modificateurs.
     */
    /** Le dernier miroir composé sur des variables prédites, et ce sur quoi il l'a été. */
    private dev.axion.entity.AssemblyParameters predictedParameters;
    private AssemblyState.Modifiers predictedModifiers;
    private double[] predictedVariables;

    /**
     * {@return les paramètres que le serveur composerait avec ces variables (client, ADR-168 D6) ; {@code null} si la
     * definition n'est pas encore compilée} Le miroir de {@link #parameters()} — les modificateurs reçus rejoués par la
     * règle du serveur — mais sur les variables prédites : un mode basculé par le conducteur règle son couple au pas
     * même, dans le monde prédit. Recomposé seulement quand la definition, les modificateurs reçus ou les variables
     * changent.
     *
     * @param variables les variables prédites, une par variable déclarée
     */
    public dev.axion.entity.AssemblyParameters predictedParameters(double[] variables) {
        dev.axion.definition.Tuning tuning = tuning();
        if (tuning == null) {
            return null;
        }
        double fuelMass = receivedFuelMass();
        if (predictedParameters == null || predictedParameters.tuning() != tuning
                || predictedModifiers != receivedParameters || !Arrays.equals(predictedVariables, variables)
                || predictedFuelMass != fuelMass || predictedDamage != partStates.shared()) {
            predictedParameters = dev.axion.entity.AssemblyParameters.mirror(tuning, receivedParameters, variables);
            predictedParameters.engineCause(dev.axion.definition.EnergySpec.MASS_CAUSE,
                    dev.axion.api.assembly.Parameters.MASS, fuelMass);
            predictedModifiers = receivedParameters;
            predictedVariables = variables.clone();
            predictedFuelMass = fuelMass;
            predictedDamage = partStates.shared();
            readDamageRules();
            partStates.drive(predictedParameters, parameterFactors, damagedPartNames);
        }
        return predictedParameters;
    }

    /**
     * {@return la masse du carburant que le serveur a envoyée, en kg, au cran du serveur (client, ADR-176 D3)} Le natif
     * prédit la reçoit comme celui du serveur : la masse à sec plus ce que le réservoir porte ; sans réservoir ou sans
     * masse par litre, zéro.
     */
    private double receivedFuelMass() {
        dev.axion.definition.EnergySpec spec = energySpec();
        return spec.massDeclared() ? spec.massOfRatios(receivedVehicle::storeRatio) : 0.0;
    }

    private dev.axion.definition.Tuning tuning() {
        dev.axion.definition.HeldDefinition tenue = held();
        dev.axion.definition.Tuning compiled = tenue == null ? null : tenue.tuning();
        if (compiled == null) {
            return null;
        }
        List<String> attached = attached();
        if (compiled != tunedFrom || !attached.equals(tunedWith)) {
            tunedFrom = compiled;
            tunedWith = List.copyOf(attached);
            tuned = tunedWith.isEmpty() ? compiled
                    : compiled.with(dev.axion.definition.VehicleExtensions.current().parametersFor(tunedWith));
        }
        return tuned;
    }

    /**
     * {@return les nodes des roues de sa definition, dans son ordre ; vide si elle n'en a pas ou n'est pas chargée}
     */
    public List<String> wheelNodes() {
        Definition definition = document();
        if (definition != wheelsOf) {
            wheelsOf = definition;
            wheelNodes = definition == null || !(definition.root().get("wheels") instanceof com.google.gson.JsonArray
                    wheels) ? List.of()
                    : wheels.asList().stream()
                            .map(wheel -> wheel.getAsJsonObject().get("node").getAsString())
                            .toList();
        }
        return wheelNodes;
    }

    /**
     * {@return ses contrôleurs (ADR-167 D9) : ceux de sa definition, puis ceux que l'API a attachés, dans l'ordre de
     * l'attache ; vide tant que sa definition n'est pas compilée}
     */
    public List<String> controllers() {
        dev.axion.definition.Tuning tuning = tuning();
        if (tuning == null) {
            return List.of();
        }
        List<String> all = new ArrayList<>(tuning.controllers());
        for (String id : attached()) {
            // Relu d'une sauvegarde, un contrôleur que la definition nomme désormais n'y figure qu'une fois.
            if (!all.contains(id)) {
                all.add(id);
            }
        }
        return List.copyOf(all);
    }

    /**
     * {@return les contrôleurs attachés par l'API} : au serveur, ceux de l'instance ; au client, ceux du plus récent
     * snapshot (ADR-167 D8).
     */
    private List<String> attached() {
        return level().isClientSide() ? receivedParameters.controllers() : attachedControllers;
    }

    /** {@return un numéro qui change à chaque attache ou retrait d'un contrôleur par l'API (serveur)} */
    long controllersVersion() {
        return controllersVersion;
    }

    /**
     * Attache un contrôleur à cette instance (serveur, ADR-167 D9) : les paramètres de son mod y existent dès lors.
     *
     * @param id l'identifiant du contrôleur
     * @throws IllegalArgumentException si aucun mod ne l'enregistre, s'il est déjà là, si l'assembly n'est pas un
     *     véhicule (ADR-204 D4) ou porte déjà le plafond de contrôleurs
     */
    public void attachController(String id) {
        AuthoritativeThread.require();
        if (dev.axion.definition.VehicleExtensions.current().controller(id).isEmpty()) {
            throw new IllegalArgumentException("contrôleur « " + id + " » inconnu ; aucun mod ne l'enregistre");
        }
        if (!declaresVehicle()) {
            throw new IllegalArgumentException("contrôleur « " + id + " » : l'assembly de " + definitionId
                    + " n'est pas un véhicule");
        }
        List<String> present = controllers();
        if (present.contains(id)) {
            throw new IllegalArgumentException("contrôleur « " + id + " » déjà attaché à cette assembly");
        }
        if (present.size() >= dev.axion.definition.Tuning.MAX_CONTROLLERS) {
            throw new IllegalArgumentException("contrôleur « " + id + " » : l'assembly en porte déjà "
                    + dev.axion.definition.Tuning.MAX_CONTROLLERS + ", le plafond");
        }
        attachedControllers.add(id);
        controllersVersion++;
    }

    /**
     * Retire un contrôleur que l'API avait attaché (serveur, ADR-167 D9) ; ceux de la definition restent.
     *
     * @param id l'identifiant du contrôleur
     * @return vrai s'il était attaché par l'API
     */
    public boolean detachController(String id) {
        AuthoritativeThread.require();
        boolean removed = attachedControllers.remove(id);
        if (removed) {
            controllersVersion++;
        }
        return removed;
    }

    /** {@return ses contrôleurs que les mods enregistrent, dans leur ordre ; un contrôleur sans mod est passé} */
    /** La vue du véhicule prédit au début de son dernier tick (client, ADR-168 D6) ; {@code null} hors prédiction. */
    private dev.axion.entity.VehicleSnapshot predictedView;

    /**
     * Pose la vue du véhicule prédit au début de son dernier tick (client, ADR-168 D6) : {@code VehicleControl.state()}
     * la rend.
     *
     * @param view la vue ; {@code null} quand la prédiction se ferme
     */
    public void predictView(dev.axion.entity.VehicleSnapshot view) {
        predictedView = view;
    }

    /** {@return la vue du véhicule prédit au début de son dernier tick (client), {@code null} hors prédiction} */
    public dev.axion.entity.VehicleSnapshot predictedView() {
        return predictedView;
    }

    /** {@return les contrôleurs de l'instance que des mods enregistrent, dans leur ordre ; au client aussi} */
    public List<dev.axion.definition.VehicleExtensions.Controller> runnableControllers() {
        dev.axion.definition.VehicleExtensions extensions = dev.axion.definition.VehicleExtensions.current();
        List<dev.axion.definition.VehicleExtensions.Controller> found = new ArrayList<>();
        for (String id : controllers()) {
            extensions.controller(id).ifPresent(found::add);
        }
        return found;
    }

    /**
     * {@return l'état du véhicule au début du tick (serveur, ADR-167 D9), {@code null} si ce n'est pas un véhicule ou que
     * sa definition n'est pas compilée} Ses paramètres y sont composés sans les sorties des contrôleurs ; un véhicule
     * sans roue (ADR-204 D4) a une liste de roues vide.
     */
    public dev.axion.entity.VehicleSnapshot vehicleSnapshot() {
        List<String> nodes = wheelNodes();
        dev.axion.entity.AssemblyParameters table = parameters();
        if (!declaresVehicle() || table == null) {
            return null;
        }
        List<dev.axion.entity.VehicleSnapshot.Wheel> wheels = new ArrayList<>(nodes.size());
        for (int i = 0; i < nodes.size(); i++) {
            boolean known = i < wheelCompression.length;
            wheels.add(new dev.axion.entity.VehicleSnapshot.Wheel(nodes.get(i), known && wheelGround[i],
                    known ? wheelCompression[i] : 0.0, known ? wheelSpin[i] : 0.0, known ? wheelSteer[i] : 0.0,
                    known ? wheelSlipLong[i] : 0.0, known ? wheelSlipLat[i] : 0.0, wheelWear(i), wheelSurface(i),
                    wheelRetraction(i)));
        }
        AssemblyVariables held = variables();
        List<String> variableNames = held == null ? List.of()
                : held.declared().declared().stream().map(dev.axion.definition.Variables.Variable::name).toList();
        double[] variableValues = held == null ? new double[0] : held.values();
        double[] parameterValues = new double[table.tuning().size()];
        for (int i = 0; i < parameterValues.length; i++) {
            parameterValues[i] = table.uncontrolled(i);
        }
        Quaternionf q = orientation();
        double speed = Interpolation.forwardSpeed(linearVelocity, new float[] {q.x, q.y, q.z, q.w});
        DriverInput driver = driverInput();
        dev.axion.api.vehicle.DriverInput input = driver == null || !driver.present()
                ? dev.axion.api.vehicle.DriverInput.NONE
                : driver.input().toApi();
        return new dev.axion.entity.VehicleSnapshot(speed, vehicleReport == null ? 0.0 : vehicleReport.rpm(),
                vehicleReport == null ? 0 : vehicleReport.gear(), input, wheels, wetness, variableNames, variableValues,
                table.tuning().names(), parameterValues).withSources(sources())
                .withLegs(legSpec().legs(), legSpec().gaits(), () -> legContacts(serverMotion().bodies()));
    }

    /**
     * {@return les sources procédurales de l'assembly à cet instant, lues au serveur (ADR-173 D1)} : la trame se
     * construit à la première source lue, de l'état que le serveur réplique au début du tick, de toutes ses
     * variables, et du monde au point de l'assembly. Un nom inconnu lève {@link IllegalArgumentException} ; sans
     * definition, toute lecture lève {@link IllegalStateException}.
     */
    public java.util.function.ToDoubleFunction<String> sources() {
        return sources(this::sourceFrame);
    }

    /**
     * {@return les sources procédurales de l'assembly, lues dans la trame que {@code frame} construit} : la même
     * résolution des noms au serveur et au client qui prédit (ADR-173 D1).
     *
     * @param frame construit la trame, à la première source lue
     */
    public java.util.function.ToDoubleFunction<String> sources(
            java.util.function.Supplier<ProceduralTracks.Frame> frame) {
        Definition definition = document();
        if (definition == null) {
            return name -> {
                throw new IllegalStateException("source « " + name + " » : l'assembly " + getUUID()
                        + " n'a pas de definition chargée");
            };
        }
        if (sourceReader == null || sourceDefinition != definition) {
            sourceReader = new dev.axion.render.SourceReader(definition.root());
            sourceDefinition = definition;
        }
        return sourceReader.at(frame);
    }

    private dev.axion.render.SourceReader sourceReader;
    private Definition sourceDefinition;
    /** L'angle des roues pour les sources {@code wheel.<n>.spin_angle} lues au serveur, intégré à chaque lecture. */
    private final ProceduralTracks.Spin sourceSpin = new ProceduralTracks.Spin();

    /** L'entrée du conducteur au dernier pas parti au natif (serveur) ; {@code null} avant le premier. */
    private DriverInput steppedInput;

    /** Retient l'entrée du conducteur de ce pas, dont les commandes sont toutes calculées : les sources du suivant la lisent. */
    void inputStepped() {
        steppedInput = driverInput();
    }

    /** La trame des sources au serveur : l'état répliqué du début du tick, toutes les variables, le monde ici. */
    private ProceduralTracks.Frame sourceFrame() {
        AssemblyState state = netState();
        if (state != null && state.sleeping()) {
            // L'état d'un véhicule endormi se rafraîchit à chaque lecture (ADR-182 D2) : l'entrée du tick même y entrerait,
            // et la commande partirait un pas plus tôt que chez le client qui prédit, ou que s'il était éveillé.
            state = state.withVehicle(vehicleState(steppedInput == null ? driverInput() : steppedInput));
        }
        List<Interpolation.WheelPose> wheels = state == null ? List.of() : Interpolation.wheelsOf(state);
        Interpolation.VehiclePose vehicle = state == null ? Interpolation.VehiclePose.NONE
                : Interpolation.vehicleOf(state);
        AssemblyVariables held = variables();
        double[] values = held == null ? new double[0] : held.values();
        // ADR-174 D2 : chaque siège d'une variable par siège ; au serveur, aucun lecteur n'est assis.
        double[][] seats = new double[values.length][];
        for (int i = 0; i < values.length; i++) {
            if (held.declared().get(i).perSeat()) {
                seats[i] = held.seatValues(i);
            }
        }
        Level here = level();
        BlockPos at = BlockPos.containing(getX(), getY(), getZ());
        long tick = here.getGameTime();
        return new ProceduralTracks.Frame(wheels, sourceSpin.advance(tick, wheels).clone(), vehicle,
                AssemblyState.VariableValues.of(values, seats), seatsOccupied(),
                tick * dev.axion.net.ServerClock.TICK_MILLIS / 1000.0, ProceduralTracks.worldTime(here.getDayTime()),
                here.getBrightness(net.minecraft.world.level.LightLayer.SKY, at), here.getRainLevel(1f),
                socketReadings(), -1, sensorState())
                .withParameters(() -> ProceduralTracks.ParameterValues.of(parameters()))
                .withMotion(() -> withWater(serverMotion().withEnvironment(environmentHere(), environmentTick())
                        .withBalance(vehicleReport,
                        document() != null && dev.axion.render.Motion.balanceDeclared(document().root()))
                        .withLoads(announcedLoadMasses())
                        .withBogies(bogieReports())
                        .withTracks(trackReports())
                        .withSurfaces(surfaceReports())
                        .withEnvelopes(envelopeReports())
                        .withThermals(thermalReports())
                        .withWake(wakeReduction)
                        .withIngested(ingestedCounts())
                        .withMovingSurfaces(movingSurfaceReadings())
                        .withLegStates(currentLegs(), legSpec().legs().size())),
                        java.util.Map.of())
                .withGazes(gazes());
    }

    /**
     * {@return le tick du serveur de cette trame, l'horloge des rafales (ADR-214 D2)} Au serveur, le sien ; au client, celui
     * du snapshot le plus récent reçu ; -1 inconnu.
     */
    public long environmentTick() {
        if (!level().isClientSide()) {
            net.minecraft.server.MinecraftServer server = level().getServer();
            return server == null ? -1 : server.getTickCount();
        }
        return latestSnapshotTick;
    }

    /** Le tick du serveur du snapshot le plus récent reçu (client) ; -1 avant le premier. */
    private volatile long latestSnapshotTick = -1;

    /**
     * {@return l'environnement résolu de la dimension de cette assembly (ADR-214 D1)} Au serveur, celui de ses trois
     * sources ; au client, celui que le serveur a annoncé. {@code null} sans runtime, ou au client avant le handshake.
     */
    public dev.axion.physics.EnvironmentTable.Resolved environmentHere() {
        dev.axion.lifecycle.AxionRuntime runtime = RuntimeAccess.get();
        if (runtime == null) {
            return null;
        }
        String dimension = level().dimension().location().toString();
        return level().isClientSide() ? runtime.clientEnvironment().effective(dimension)
                : runtime.environmentOf(dimension);
    }

    /**
     * Applique les sorties des contrôleurs d'un tick (serveur, ADR-167 D9) : les modificateurs du tick, puis les
     * écritures de variables, chacune jugée comme une écriture de l'API. Ce que les bornes écartent se journalise, à
     * débit limité ; le couple des roues part au natif par le runtime.
     *
     * @param outcome les sorties assemblées
     */
    void applyControl(dev.axion.entity.ControllerRunner.Outcome outcome) {
        AuthoritativeThread.require();
        for (String line : outcome.journal()) {
            try (var ignored = dev.axion.diag.LogCapture.blaming(outcome.modOf(line).orElse(""))) {
                LOGGER.warn("AXION : {}", line);
            }
        }
        controllerJoints = outcome.joints();
        controllerLegs = outcome.legs();
        dev.axion.entity.AssemblyParameters table = parameters();
        List<String> lines = new ArrayList<>(table == null ? List.of() : table.control(outcome.modifiers()));
        AssemblyVariables held = outcome.writes().isEmpty() ? null : variables();
        for (dev.axion.entity.ControllerRunner.Write write : outcome.writes()) {
            int index = held == null ? -1 : held.declared().indexOf(write.variable());
            if (index < 0) {
                continue;
            }
            try {
                held.set(index, write.value(), "contrôleur " + write.controller());
            } catch (IllegalArgumentException refused) {
                lines.add("écriture du contrôleur « " + write.controller() + " » écartée : " + refused.getMessage());
            }
        }
        for (String line : lines) {
            int hushed = controlJournal.admit(tickCount);
            if (hushed >= 0) {
                LOGGER.warn("AXION : assembly {} — {}{}", getUUID(), line,
                        hushed == 0 ? "" : " (" + hushed + " sortie(s) écartée(s) tue(s) depuis la précédente)");
            }
        }
    }

    /**
     * {@return le nom du joueur qui tient le volant, {@code null} si le siège {@code driver} est libre, tenu par autre
     * chose qu'un joueur, ou absent de la definition} Un mob assis là n'est pas un conducteur (ADR-167 D9, ADR-192 D5).
     */
    String driverName() {
        return driverEntity() instanceof Player player ? player.getName().getString() : null;
    }

    /** {@return le joueur qui tient le siège {@code driver}, {@code null} sans (ADR-212 Q2 : le prévenir)} */
    net.minecraft.server.level.ServerPlayer driverPlayer() {
        return driverEntity() instanceof net.minecraft.server.level.ServerPlayer player ? player : null;
    }

    /** Le tick de jeu jusqu'où un mod a demandé le chargement de sa trajectoire (ADR-212 Q3, CAP-97) ; non sauvé. */
    private long trajectoryLeaseUntil = Long.MIN_VALUE;

    /**
     * Demande le chargement de sa trajectoire jusqu'à un tick de jeu (ADR-212 Q3) ; la demande la plus lointaine
     * l'emporte.
     *
     * @param untilGameTime le tick de jeu de la fin, exclu
     */
    void leaseTrajectory(long untilGameTime) {
        trajectoryLeaseUntil = Math.max(trajectoryLeaseUntil, untilGameTime);
    }

    /** Retire la demande de chargement de sa trajectoire (ADR-212 Q3). */
    void releaseTrajectory() {
        trajectoryLeaseUntil = Long.MIN_VALUE;
    }

    /** {@return vrai si un mod a demandé le chargement de sa trajectoire et que la demande court encore} */
    boolean trajectoryLeased() {
        return level().getGameTime() < trajectoryLeaseUntil;
    }

    /** {@return le passager qui occupe le siège {@code driver}, {@code null} sans} */
    Entity driverEntity() {
        int occupant = driverOccupant();
        if (occupant == SeatOccupancy.FREE) {
            return null;
        }
        for (Entity passenger : getPassengers()) {
            if (passenger.getId() == occupant) {
                return passenger;
            }
        }
        return null;
    }

    /** {@return l'identifiant de l'occupant du siège {@code driver}, {@link SeatOccupancy#FREE} sans} */
    private int driverOccupant() {
        Seating seating = seating();
        if (seating == null) {
            return SeatOccupancy.FREE;
        }
        for (int seat = 0; seat < seating.seats().size(); seat++) {
            if (seating.seats().get(seat).driver()) {
                int occupant = occupancy(seating).occupant(seat);
                return occupant == SeatOccupancy.LOST ? SeatOccupancy.FREE : occupant;
            }
        }
        return SeatOccupancy.FREE;
    }

    /**
     * {@return vrai si un joueur tient le siège {@code driver} (ADR-192 D5)} Roues ou non ; ni un mob ni un mod qui
     * conduit ne comptent.
     */
    boolean pilotedByPlayer() {
        return driverEntity() instanceof Player;
    }

    /**
     * {@return le joueur que la correction suit (serveur, ADR-168 D4) : celui qui tient le siège {@code driver} d'un
     * véhicule, {@code null} sans} Un mod qui conduit n'en reçoit pas : rien ne prédit chez lui.
     */
    public ServerPlayer correctedDriver() {
        int occupant = driverOccupant();
        if (occupant == SeatOccupancy.FREE || !declaresVehicle()) {
            return null;
        }
        for (Entity passenger : getPassengers()) {
            if (passenger.getId() == occupant && passenger instanceof ServerPlayer player) {
                return player;
            }
        }
        return null;
    }

    /**
     * {@return la correction de ce véhicule à ce tick (serveur, ADR-168 D4)} La séquence est celle de la dernière entrée
     * que son conducteur a appliquée ; les variables, celles qu'il reçoit, en pleine précision ; les paramètres se
     * datent du tick de leurs modificateurs, que les snapshots portent.
     *
     * @param tick le tick du serveur dont l'état est le résultat
     * @param states l'état complet exporté de chaque assembly de l'ensemble, celui-ci d'abord
     */
    public dev.axion.net.CorrectionMessage correction(long tick, List<dev.axion.net.CorrectionMessage.State> states) {
        lastCorrectionTick = tick;
        long applied = driverSequence();
        int queued = applied < 0 ? -1 : Math.max(0, Math.min(255, driverQueueDepth()));
        return new dev.axion.net.CorrectionMessage(tick, applied, queued, getId(), netParameters.tick(),
                correctionVariables(), states);
    }

    /**
     * Ticks entre deux corrections d'un véhicule endormi (ADR-168 D4, précision 6e) : une par seconde. Sans elles, le
     * conducteur d'un véhicule garé n'avait aucun acquittement : son client n'ouvrait son monde prédit qu'au premier
     * appui, un aller-retour trop tard (T-415), et ne voyait pas sa file d'entrées (D3).
     */
    public static final int SLEEPING_CORRECTION_TICKS = 20;

    /** Le tick du serveur de la dernière correction de ce véhicule. */
    private long lastCorrectionTick = Long.MIN_VALUE / 2;

    /**
     * {@return vrai si ce véhicule, endormi, doit à son conducteur une correction à ce tick : la précédente date d'au
     * moins {@link #SLEEPING_CORRECTION_TICKS}}
     *
     * @param tick le tick du serveur
     */
    public boolean sleepingCorrectionDue(long tick) {
        return tick - lastCorrectionTick >= SLEEPING_CORRECTION_TICKS;
    }

    /** {@return les variables que le conducteur reçoit : toutes, sauf {@code replicate: none} (ADR-163 D2)} */
    private dev.axion.net.CorrectionMessage.Variables correctionVariables() {
        if (variables == null || variables.size() == 0) {
            return dev.axion.net.CorrectionMessage.Variables.NONE;
        }
        long sent = 0L;
        for (int i = 0; i < variables.size(); i++) {
            if (variables.declared().get(i).replicate() != dev.axion.definition.Variables.Replicate.NONE) {
                sent |= 1L << i;
            }
        }
        return dev.axion.net.CorrectionMessage.Variables.of(variables.values(), sent);
    }

    /**
     * Conduit le véhicule à la place d'un joueur (serveur, ADR-167 D9) : l'entrée vaut jusqu'à la suivante, frein de
     * stationnement relâché — le frein à main de l'entrée le remplace. Chaque valeur est bornée à sa plage, une valeur
     * non finie compte pour zéro.
     *
     * @param input l'entrée
     * @throws IllegalStateException si un joueur tient le volant
     */
    void drive(dev.axion.api.vehicle.DriverInput input) {
        AuthoritativeThread.require();
        String holder = driverName();
        if (holder != null) {
            throw new IllegalStateException("le joueur " + holder + " tient le volant de cette assembly : un mod ne la"
                    + " conduit pas à sa place");
        }
        modDrive = new DriverInput(new VehicleInput(bounded(input.throttle(), 0f), bounded(input.brake(), 0f),
                bounded(input.steer(), -1f), bounded(input.clutch(), 0f), bounded(input.handbrake(), 0f),
                (byte) Math.max(Byte.MIN_VALUE, Math.min(Byte.MAX_VALUE, input.gear())), 0,
                bounded(input.pitch(), -1f), bounded(input.roll(), -1f), bounded(input.yaw(), -1f)), true);
    }

    /** {@return une valeur bornée à {@code [low, 1]}, zéro si elle n'est pas finie} */
    private static float bounded(double value, float low) {
        return Double.isFinite(value) ? (float) Math.max(low, Math.min(1.0, value)) : 0f;
    }

    /**
     * Journalise les écritures de variables refusées (serveur, ADR-167 D2, {@code E-7010}) : une par seconde au plus,
     * les suivantes comptées et dites avec la prochaine.
     */
    private void logRefusals(List<String> refusals) {
        for (String refusal : refusals) {
            int hushed = refusalJournal.admit(tickCount);
            if (hushed >= 0) {
                LOGGER.warn("AXION : E-7010 assembly {} — {}{}", getUUID(), refusal,
                        hushed == 0 ? "" : " (" + hushed + " refus tus depuis le précédent)");
            }
        }
    }

    /**
     * Reçoit des entrées sans séquence (serveur) : à la suite des dernières reçues de ce siège. Le canal porte une
     * séquence ({@link #receiveInput(Entity, int, long, VehicleInput)}) ; un essai qui pose les entrées lui-même, non.
     *
     * @param sender le passager qui les envoie
     * @param seat rang du siège annoncé
     * @param input les entrées, telles que reçues
     * @return la faute à journaliser, {@code null} sans
     */
    public String receiveInput(Entity sender, int seat, VehicleInput input) {
        SeatInputs inputs = seatInputs.get(seat);
        return receiveInput(sender, seat, inputs == null ? 0 : inputs.queue.lastOffered() + 1, input);
    }

    /**
     * Reçoit les entrées d'un passager (serveur, ADR-158 D4) : elles ne valent que s'il occupe ce siège, et sont
     * bornées avant d'être retenues (R-1110). Elles attendent leur tick dans la file du siège : chaque tick en applique
     * une, dans l'ordre des séquences (ADR-168 D3).
     *
     * @param sender le passager qui les envoie
     * @param seat rang du siège annoncé
     * @param sequence leur séquence, non signée : celle du canal
     * @param input les entrées, telles que reçues
     * @return la faute à journaliser, {@code null} sans ; une valeur non finie compte pour zéro, et se journalise
     */
    public String receiveInput(Entity sender, int seat, long sequence, VehicleInput input) {
        return receiveInput(sender, seat, sequence, input, false);
    }

    /**
     * Reçoit les entrées d'un passager, dont le client dit s'il règle la file de son siège (ADR-168 D3).
     *
     * @param sender le passager qui les envoie
     * @param seat rang du siège annoncé
     * @param sequence leur séquence, non signée : celle du canal
     * @param input les entrées, telles que reçues
     * @param paced vrai si son client règle la profondeur de la file
     * @return la faute à journaliser, {@code null} sans
     */
    public String receiveInput(Entity sender, int seat, long sequence, VehicleInput input, boolean paced) {
        Seating seating = seating();
        if (seating == null || seat < 0 || seat >= seating.seats().size()
                || sender.getVehicle() != this || seatOf(sender) != seat) {
            return "entrées pour un siège que le joueur n'occupe pas";
        }
        Seating.Seat declared = seating.seats().get(seat);
        QueuedInput queued = new QueuedInput(input.sanitized(declared),
                "siège " + declared.name() + " (" + sender.getName().getString() + ")");
        if (!seatInputs.computeIfAbsent(seat, key -> new SeatInputs()).queue.offer(sequence, queued, paced)) {
            return "séquence d'entrées qui ne croît pas";
        }
        return input.finite() ? null : "entrée non finie, comptée pour zéro (R-1110)";
    }

    /**
     * Chaque tick, au serveur (ADR-168 D3) : chaque siège applique une entrée de sa file, la plus ancienne ; une file
     * vide garde celle d'avant. Les commandes tenues suivent, entrée par entrée, celles que la file a sautées pour
     * rattraper comprises (ADR-163 D2).
     */
    private void tickInputs(Seating seating) {
        for (Iterator<Map.Entry<Integer, SeatInputs>> it = seatInputs.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Integer, SeatInputs> entry = it.next();
            int seat = entry.getKey();
            if (seat >= seating.seats().size()) {
                it.remove();
                continue;
            }
            SeatInputs inputs = entry.getValue();
            // Précision 6e : un véhicule endormi n'envoie pas de correction ; sa file rattrape ce qui ne le change pas —
            // tant que l'entrée appliquée vaut encore : muette au-delà de net.extrapolation_max_ms, elle ne vaut plus rien,
            // et des entrées qui lui sont égales changeraient l'état.
            dev.axion.seat.InputQueue.Step<QueuedInput> step = inputs.queue.next(sleeping && !inputSilent(seat));
            if (step == null) {
                continue;
            }
            Seating.Seat declared = seating.seats().get(seat);
            for (QueuedInput skipped : step.skipped()) {
                hold(seat, declared, skipped);
            }
            hold(seat, declared, step.applied());
            VehicleInput before = inputs.applied;
            inputs.received = step.applied().input();
            inputs.applied = withAxes(seat, inputs.received);
            inputs.appliedTick = tickCount;
            // ADR-187 D3 : les mods apprennent que l'entrée du conducteur a changé, jamais qu'elle est restée la même. Le
            // regard et la souris, qu'elle ne porte pas, ne comptent pas (ADR-208 D4).
            if (declared.driver() && (before == null
                    || !inputs.applied.withGaze(dev.axion.seat.Gaze.NONE)
                            .equals(before.withGaze(dev.axion.seat.Gaze.NONE)))) {
                AssemblyEvents.driverInput(this, seat, inputs.applied);
            }
        }
    }

    /**
     * ADR-163 D2, ADR-208 D2 : les commandes tenues d'un siège, sur la séquence de ses entrées ; ses axes avancent d'un
     * pas à chacune, les entrées rattrapées comprises.
     */
    private void hold(int seat, Seating.Seat declared, QueuedInput input) {
        AssemblyVariables held = declared.bindings().isEmpty() && declared.axes().isEmpty() ? null : variables();
        if (held != null) {
            logRefusals(held.input(seat, declared.bindings(), declared.axes(), input.input(), input.writer()));
        }
    }

    /**
     * ADR-208 D1 : l'entrée d'un siège, chaque contrôle qu'un axe mène pris à la position de l'axe — qu'une entrée
     * arrive ou non : un levier {@code progressive} reste où il est.
     */
    private VehicleInput withAxes(int seat, VehicleInput input) {
        Seating seating = seating();
        if (seating == null || seat < 0 || seat >= seating.seats().size()) {
            return input;
        }
        List<Seating.Axis> axes = seating.seats().get(seat).axes();
        AssemblyVariables held = axes.isEmpty() ? null : variables();
        return held == null ? input : input.withAxes(axes, axis -> held.get(axis.variable()));
    }

    /**
     * {@return les entrées d'un siège, à ce tick : celles que sa file a appliquées, ou aucune s'il est libre ou que
     * rien n'arrive depuis {@code net.extrapolation_max_ms} ; les contrôles que ses axes mènent valent leur position
     * (ADR-208 D1)} Les véhicules les liront (C-33).
     *
     * @param seat rang du siège
     */
    public VehicleInput seatInput(int seat) {
        return withAxes(seat, inputSilent(seat) ? VehicleInput.NONE : seatInputs.get(seat).received);
    }

    /** {@return vrai si rien n'est appliqué à ce siège, ou plus rien depuis {@code net.extrapolation_max_ms}} */
    private boolean inputSilent(int seat) {
        SeatInputs inputs = seatInputs.get(seat);
        return inputs == null || inputs.applied == null
                || (tickCount - inputs.appliedTick) * MILLIS_PER_TICK > AxionEntities.inputTimeoutMillis();
    }

    /**
     * {@return la cadence des entrées d'un siège au serveur (ADR-168 D3) : ses ticks sur une file vide, ses entrées
     * sautées pour rattraper, puis la profondeur trouvée à chaque tick ({@link dev.axion.seat.InputQueue#depths}) ;
     * {@code null} si le siège n'a jamais reçu d'entrée}
     *
     * @param seat le rang du siège
     */
    public long[] seatCadence(int seat) {
        SeatInputs inputs = seatInputs.get(seat);
        if (inputs == null) {
            return null;
        }
        long[] depths = inputs.queue.depths();
        long[] cadence = new long[2 + depths.length];
        cadence[0] = inputs.queue.starvedTotal();
        cadence[1] = inputs.queue.skippedTotal();
        System.arraycopy(depths, 0, cadence, 2, depths.length);
        return cadence;
    }

    /**
     * {@return les entrées que la file du siège {@code driver} tenait à ce tick, avant d'en prendre une (ADR-168 D3,
     * révisé le 2026-11-14) ; -1 sans} La correction la rend au conducteur, qui règle sur elle la cadence de ses envois.
     */
    public int driverQueueDepth() {
        Seating seating = seating();
        if (seating == null) {
            return -1;
        }
        for (int seat = 0; seat < seating.seats().size(); seat++) {
            if (seating.seats().get(seat).driver()) {
                SeatInputs inputs = seatInputs.get(seat);
                return inputs == null ? -1 : inputs.queue.lastDepth();
            }
        }
        return -1;
    }

    /**
     * {@return la séquence de la dernière entrée que le siège {@code driver} a appliquée (ADR-168 D3), -1 sans} La
     * correction la rend au conducteur : ce qu'il a envoyé après, il le rejoue.
     */
    public long driverSequence() {
        Seating seating = seating();
        if (seating == null) {
            return -1;
        }
        for (int seat = 0; seat < seating.seats().size(); seat++) {
            if (seating.seats().get(seat).driver()) {
                SeatInputs inputs = seatInputs.get(seat);
                return inputs == null ? -1 : inputs.queue.lastApplied();
            }
        }
        return -1;
    }

    /**
     * Chaque tick, au serveur (ADR-163 D2) : un {@code press} qui a eu son tick revient, et un siège quitté ou dont
     * les entrées se taisent relâche ses commandes {@code hold} ; ses axes restent, reviennent ou retombent selon leur
     * mode (ADR-208 D2).
     */
    private void tickVariables(Seating seating) {
        AssemblyVariables held = variables();
        if (held == null) {
            return;
        }
        held.tick();
        SeatOccupancy occupancy = occupancy(seating);
        for (int seat = 0; seat < seating.seats().size(); seat++) {
            Seating.Seat declared = seating.seats().get(seat);
            if (declared.bindings().isEmpty() && declared.axes().isEmpty()) {
                continue;
            }
            int occupant = occupancy.occupant(seat);
            String writer;
            if (occupant == SeatOccupancy.FREE || occupant == SeatOccupancy.LOST) {
                writer = "siège " + declared.name() + " (quitté)";
            } else if (inputSilent(seat)) {
                writer = "siège " + declared.name() + " (entrées tues)";
            } else {
                continue;
            }
            held.release(seat, declared.bindings(), writer);
            held.idle(seat, declared.axes(), writer);
        }
    }

    /**
     * Ce que le siège {@code driver} commande au véhicule (ADR-159 D8).
     *
     * @param input son entrée : nulle s'il est libre, muet ou que rien n'arrive depuis
     *     {@code net.extrapolation_max_ms}
     * @param present vrai s'il est occupé ; sans conducteur, le frein de stationnement est serré (Q3)
     */
    public record DriverInput(VehicleInput input, boolean present) {

        /** Siège libre : le frein de stationnement serré, ce que le natif suppose d'un véhicule neuf. */
        public static final DriverInput ABSENT = new DriverInput(VehicleInput.NONE, false);
    }

    /**
     * {@return l'entrée du siège {@code driver}, ou {@code null} si la definition n'en déclare pas} Seul ce siège
     * pilote ; les contrôles d'un passager restent lisibles par {@link #seatInput}, sans effet sur le véhicule (D8).
     * Sans joueur au volant, l'entrée qu'un mod a posée le conduit (ADR-167 D9), siège {@code driver} ou non.
     */
    public DriverInput driverInput() {
        DriverInput base = driverInputWithoutIgnition();
        int variable = ignitionVariable();
        java.util.List<Integer> motors = motorVariables();
        if (variable < 0 && motors.isEmpty()) {
            return base;
        }
        AssemblyVariables held = variables();
        if (held == null && (variable >= 0 || motors.stream().anyMatch(rank -> rank >= 0))) {
            return base;
        }
        // ADR-176 D1 : le contact est la valeur de la variable que le démarreur lit, que le conducteur soit là ou non :
        // sans conducteur, le moteur continue de tourner, et un mod ou l'API peut le couper. ADR-182 D3 : les moteurs
        // électriques autorisés suivent de même leurs variables.
        DriverInput carried = base == null ? DriverInput.ABSENT : base;
        VehicleInput input = carried.input();
        if (variable >= 0) {
            input = input.withIgnition(held.get(variable) != 0.0);
        }
        input = input.withMotors(dev.axion.definition.ElectricMotors.enabled(motors, rank -> held.get(rank)));
        return new DriverInput(input, carried.present());
    }

    /** {@return les moteurs électriques qui tirent la réserve de ce nom, dans l'ordre de la definition (ADR-182 D3)} */
    java.util.List<String> motorsDrawing(String store) {
        dev.axion.definition.Definition definition = document();
        return definition == null ? java.util.List.of() : dev.axion.definition.ElectricMotors.drawing(definition.root(), store);
    }

    /** {@return pour chaque moteur électrique, le rang de la variable qui l'autorise, -1 sans (ADR-182 D3)} */
    public java.util.List<Integer> motorVariables() {
        dev.axion.definition.HeldDefinition tenue = held();
        return tenue == null ? java.util.List.of() : tenue.motors();
    }

    /** {@return le rang de la variable que le démarreur lit comme contact (ADR-176 D1), -1 sans démarreur} */
    public int ignitionVariable() {
        dev.axion.definition.HeldDefinition tenue = held();
        return tenue == null ? -1 : tenue.ignition();
    }

    private DriverInput driverInputWithoutIgnition() {
        Seating seating = seating();
        if (seating == null) {
            return null;
        }
        for (int seat = 0; seat < seating.seats().size(); seat++) {
            if (seating.seats().get(seat).driver()) {
                int occupant = occupancy(seating).occupant(seat);
                boolean present = occupant != SeatOccupancy.FREE && occupant != SeatOccupancy.LOST;
                // Un mod conduit tant qu'aucun joueur ne tient le volant : un mob assis là n'y change rien.
                if (present && (modDrive == null || driverName() != null)) {
                    // ADR-208 D4 : ni le regard ni la souris ne mènent le véhicule ; un tour de tête ne le renvoie pas
                    // au natif.
                    return new DriverInput(seatInput(seat).withGaze(dev.axion.seat.Gaze.NONE), true);
                }
                return modDrive != null ? modDrive : DriverInput.ABSENT;
            }
        }
        return modDrive;
    }

    /** {@return les rangs de rapport que la boîte de ce véhicule accepte de son conducteur (ADR-159 D6)} */
    public GearRange gearRange() {
        return java.util.Optional.ofNullable(document()).map(definition -> GearRange.of(definition.root()))
                .orElse(GearRange.NONE);
    }

    /**
     * {@return d'où part le rayon du serveur : l'œil de Minecraft, et pour un passager de cette assembly l'œil que son
     * siège règle (ADR-177 D1), celui d'où son client regarde à la première personne} Minecraft pose un passager avant le pas
     * de la simulation : un clic, lu entre deux ticks, le trouverait un pas en arrière de la voiture. L'œil suit donc ce que
     * son siège a parcouru depuis (A296).
     */
    private Vec3 interactionEye(Player player) {
        SeatPlacement.Pose pose = player.getVehicle() == this ? seatPose(seatOf(player)) : null;
        if (pose == null) {
            return player.getEyePosition();
        }
        Vec3 seat = new Vec3(pose.x(), pose.y(), pose.z());
        Vec3 vanilla = player.getEyePosition().add(seat.subtract(riderSeat.getOrDefault(player.getId(), seat)));
        double[] eye = ViewRig.occupantEye(occupantOf(player), pose, new double[] {vanilla.x, vanilla.y, vanilla.z});
        return new Vec3(eye[0], eye[1], eye[2]);
    }

    /**
     * De combien de ticks le retard estimé d'un passager peut se tromper. Relevé à deux processus, à 100 ms : 7 ticks
     * estimés, 5 ou 6 au milieu de ceux qui atteignaient le bouton (A296).
     */
    private static final int SEEN_SPREAD = 2;

    /**
     * {@return de combien de ticks ce joueur voit cette assembly en retard quand il clique (ADR-178 D4), au plus ce qu'elle
     * garde de ses poses ; {@code -1} si elle n'en garde aucune} Le regard d'un joueur se donne dans le monde qu'il voit : jugé sur la pose du
     * moment, un clic dans une voiture qui roule tombait à côté de son bouton. Le conducteur, lui, voit son véhicule à
     * l'heure du serveur.
     */
    private int seenLag(ServerPlayer player) {
        CarrySupports.Support support = player.getVehicle() == this ? null : CarrySupports.of(player);
        int lag = support != null && support.assembly() == this && support.lag() >= 0 ? support.lag()
                : drivenBy(player) ? 0 : ServerCarry.lagOf(player);
        return Math.min(lag, carryHistory.size() - 1);
    }

    /**
     * {@return l'œil du joueur face à ces poses} Assis, ou porté, il suit le corps qui le tient : sa place dans le repère de ce
     * corps, celle que son client a dite quand sa position la confirme (ADR-185 D2), sinon celle du serveur. Ailleurs, l'œil
     * tel quel.
     */
    private Vec3 eyeAt(ServerPlayer player, Vec3 eye, double[] seen) {
        int body;
        double[] local;
        if (player.getVehicle() == this) {
            Seating seating = seating();
            DefinitionCompiler.Summary summary = summaryHeld();
            double[] now = collisionPoses();
            int seat = seatOf(player);
            if (seating == null || summary == null || now == null || seat < 0 || seat >= seating.seats().size()) {
                return eye;
            }
            body = Math.max(summary.anatomy().body(seating.seats().get(seat).node()), 0);
            local = dev.axion.entity.BodyFrame.toLocal(now, body, eye.x, eye.y, eye.z);
        } else {
            CarrySupports.Support support = CarrySupports.of(player);
            if (support == null || support.assembly() != this) {
                return eye;
            }
            double[] said = ServerCarry.said(player, support);
            double[] place = said != null ? said : support.local();
            if (place == null) {
                return eye;
            }
            double[] feet = dev.axion.entity.BodyFrame.toWorld(seen, support.body(), place);
            return eye.add(feet[0] - player.getX(), feet[1] - player.getY(), feet[2] - player.getZ());
        }
        double[] world = dev.axion.entity.BodyFrame.toWorld(seen, body, local);
        return new Vec3(world[0], world[1], world[2]);
    }

    /** {@return ce que ce regard vise sur les poses d'il y a {@code lag} ticks, {@code null} sans rien ou sans ces poses} */
    private Seating.Target aimAt(ServerPlayer player, Seating seating, DefinitionCompiler.Summary summary, Vec3 eye,
            Vec3 look, int lag) {
        double[] seen = carryPoses(lag);
        AssemblyRays.Touch touch = seen == null ? null
                : AssemblyRays.posed(this, seen, eyeAt(player, eye, seen), look.scale(player.getEntityReach()));
        return touch == null ? null
                : seating.target(summary.anatomy().carrier(touch.body(), touch.collider()), summary.anatomy());
    }

    /** {@return ce que vise le joueur, d'après le rayon du serveur, ou {@code null}} */
    private Seating.Target aim(Player player, Seating seating) {
        DefinitionCompiler.Summary summary = summaryHeld();
        if (summary == null) {
            return null;
        }
        Vec3 eye = interactionEye(player);
        Vec3 look = player.getViewVector(1.0f);
        int lag = player instanceof ServerPlayer remote ? seenLag(remote) : -1;
        if (lag >= 0) {
            // Un passager tourne avec le corps qui le tient : dans une courbe, un tick d'erreur sur son retard sort un petit
            // bouton de son regard. Les poses voisines décident alors, la plus proche d'abord ; sans virage, elles disent
            // toutes la même chose. Le retard d'un joueur porté est trouvé, pas estimé (ADR-178 D4), et le conducteur n'en a pas.
            int spread = player.getVehicle() == this && !drivenBy(player) ? SEEN_SPREAD : 0;
            Seating.Target target = aimAt((ServerPlayer) player, seating, summary, eye, look, lag);
            for (int gap = 1; target == null && gap <= spread; gap++) {
                target = aimAt((ServerPlayer) player, seating, summary, eye, look, lag - gap);
                if (target == null) {
                    target = aimAt((ServerPlayer) player, seating, summary, eye, look, lag + gap);
                }
            }
            return target;
        }
        double[] ray = {eye.x, eye.y, eye.z, look.x, look.y, look.z, player.getEntityReach()};
        double[] hit = new double[dev.axion.bridge.NativeBridge.RAY_OUTPUT];
        int code = AxionEntities.rays().cast(AssemblyRuntime.handleIndexOf(this), AssemblyRuntime.GENERATION, ray, hit);
        if (code != 0 || hit[0] < 0) {
            return null;
        }
        int node = summary.anatomy().carrier((int) hit[0], (int) hit[1]);
        return seating.target(node, summary.anatomy());
    }

    /**
     * Assoit une entité dans un siège libre (serveur) ; déjà passagère de cette assembly, elle en change.
     *
     * @param passenger l'entité
     * @param seat rang du siège
     * @return vrai si elle y est assise
     */
    boolean sit(Entity passenger, int seat) {
        return place(passenger, seat).seated();
    }

    /**
     * Assoit une entité à un siège et dit l'issue (ADR-199 D2) : ce que {@link #sit} fait d'un clic, et ce que l'API
     * demande. Les écouteurs des sièges jugent la montée ; un passager de cette assembly change de siège, jugé par
     * {@code allowSwitch} et dit par {@code switched} (ADR-174 D1, précision du 2026-12-17).
     */
    private dev.axion.api.assembly.SeatResult place(Entity passenger, int seat) {
        Seating seating = seating();
        if (seating == null || seat < 0 || seat >= seating.seats().size()) {
            return new dev.axion.api.assembly.SeatResult(dev.axion.api.assembly.SeatResult.Status.UNKNOWN_SEAT,
                    "siège de rang " + seat);
        }
        if (disabledSeats.get(seat)) {
            return new dev.axion.api.assembly.SeatResult(dev.axion.api.assembly.SeatResult.Status.REFUSED,
                    "le siège " + seating.seats().get(seat).name() + " est condamné");
        }
        SeatOccupancy occupancy = occupancy(seating);
        int occupant = occupancy.occupant(seat);
        if (occupant == passenger.getId() && passenger.getVehicle() == this) {
            return dev.axion.api.assembly.SeatResult.ok();
        }
        if (occupant != SeatOccupancy.FREE) {
            return new dev.axion.api.assembly.SeatResult(dev.axion.api.assembly.SeatResult.Status.OCCUPIED,
                    "le siège " + seating.seats().get(seat).name() + " est pris");
        }
        if (passenger.getVehicle() == this) {
            return switchSeat(passenger, seating, occupancy, seat);
        }
        if (passenger == this || passenger.isRemoved() || passenger.level() != level()) {
            return new dev.axion.api.assembly.SeatResult(dev.axion.api.assembly.SeatResult.Status.CANNOT_RIDE,
                    "l'entité ne peut pas monter dans cette assembly");
        }
        // ADR-174 D1 : les écouteurs des sièges jugent la montée.
        String name = seating.seats().get(seat).name();
        dev.axion.api.assembly.Assembly view = ForgeAxionApi.view(this);
        ContentListeners.Refusal refused = ContentListeners.firstRefusal(ContentListeners.seats(),
                listener -> listener.allowEnter(view, name, passenger), "la montée au siège " + name);
        if (refused != null) {
            refuse(passenger, refused);
            return new dev.axion.api.assembly.SeatResult(dev.axion.api.assembly.SeatResult.Status.REFUSED,
                    refused.reason());
        }
        mountingSeat = seat;
        try {
            return passenger.startRiding(this) ? dev.axion.api.assembly.SeatResult.ok()
                    : new dev.axion.api.assembly.SeatResult(dev.axion.api.assembly.SeatResult.Status.CANNOT_RIDE,
                            "Minecraft refuse la montée");
        } finally {
            mountingSeat = SeatOccupancy.FREE;
        }
    }

    /**
     * Change de siège un passager de cette assembly (ADR-174 D1, précision du 2026-12-17) : les écouteurs le jugent
     * ({@code allowSwitch}), puis le savent ({@code switched}). Un passager encore sans siège — arrivé avant que la
     * definition ne soit compilée — y monte : jugé et dit comme une montée.
     */
    private dev.axion.api.assembly.SeatResult switchSeat(Entity passenger, Seating seating, SeatOccupancy occupancy,
            int seat) {
        int from = occupancy.seatOf(passenger.getId());
        String to = seating.seats().get(seat).name();
        String left = from >= 0 && from < seating.seats().size() ? seating.seats().get(from).name() : null;
        dev.axion.api.assembly.Assembly view = ForgeAxionApi.view(this);
        ContentListeners.Refusal refused = left == null
                ? ContentListeners.firstRefusal(ContentListeners.seats(),
                        listener -> listener.allowEnter(view, to, passenger), "la montée au siège " + to)
                : ContentListeners.firstRefusal(ContentListeners.seats(),
                        listener -> listener.allowSwitch(view, left, to, passenger),
                        "le changement du siège " + left + " au siège " + to);
        if (refused != null) {
            refuse(passenger, refused);
            return new dev.axion.api.assembly.SeatResult(dev.axion.api.assembly.SeatResult.Status.REFUSED,
                    refused.reason());
        }
        if (!occupancy.sit(passenger.getId(), seat)) {
            return new dev.axion.api.assembly.SeatResult(dev.axion.api.assembly.SeatResult.Status.OCCUPIED,
                    "le siège " + to + " est pris");
        }
        storeOccupancy(occupancy);
        remember(passenger, seating.seats().get(seat));
        if (left == null) {
            ContentListeners.notify(ContentListeners.seats(), listener -> listener.entered(view, to, passenger),
                    "la montée au siège " + to);
        } else {
            ContentListeners.notify(ContentListeners.seats(),
                    listener -> listener.switched(view, left, to, passenger),
                    "le changement du siège " + left + " au siège " + to);
        }
        return dev.axion.api.assembly.SeatResult.ok();
    }

    /**
     * Une place qui change, à dire aux écouteurs des sièges une fois l'occupation rangée.
     *
     * @param passenger le passager
     * @param from le siège quitté, {@code null} pour une arrivée
     * @param to le siège pris, {@code null} pour un passager éjecté faute de place
     */
    private record SeatMove(Entity passenger, String from, String to) {}

    /**
     * {@return le rang du siège de ce nom} Une definition pas encore prête n'a aucun siège.
     *
     * @throws IllegalArgumentException si la definition n'a pas ce siège (ADR-199 D4)
     */
    private int seatNamedRank(String name) {
        Seating seating = seating();
        if (seating != null) {
            for (int i = 0; i < seating.seats().size(); i++) {
                if (seating.seats().get(i).name().equals(name)) {
                    return i;
                }
            }
        }
        throw new IllegalArgumentException("siège inconnu de " + definitionId + " : " + name);
    }

    /** {@return l'entité assise au siège de ce nom, vide s'il est libre (serveur, ADR-199 D1)} */
    Optional<Entity> occupantOf(String name) {
        int seat = seatNamedRank(name);
        int occupant = occupancy(seating()).occupant(seat);
        return occupant == SeatOccupancy.FREE ? Optional.empty()
                : getPassengers().stream().filter(passenger -> passenger.getId() == occupant).findFirst();
    }

    /**
     * {@return le regard de l'occupant du siège de ce nom (serveur, ADR-208 D4)} Vide si le siège ne le demande pas,
     * s'il est libre, ou si rien n'en arrive depuis {@code net.extrapolation_max_ms}.
     */
    Optional<dev.axion.api.assembly.SeatLook> lookOf(String name) {
        int seat = seatNamedRank(name);
        if (!seating().seats().get(seat).look() || !seatsOccupied()[seat] || inputSilent(seat)) {
            return Optional.empty();
        }
        dev.axion.seat.Gaze gaze = seatInputs.get(seat).applied.gaze();
        return Optional.of(new dev.axion.api.assembly.SeatLook(gaze.yawRadians(), gaze.pitchRadians()));
    }

    /** {@return l'issue de la demande d'asseoir {@code passenger} au siège de ce nom (serveur, ADR-199 D2)} */
    dev.axion.api.assembly.SeatResult seatNamed(String name, Entity passenger) {
        AuthoritativeThread.require();
        int seat;
        try {
            seat = seatNamedRank(name);
        } catch (IllegalArgumentException unknown) {
            return new dev.axion.api.assembly.SeatResult(dev.axion.api.assembly.SeatResult.Status.UNKNOWN_SEAT,
                    unknown.getMessage());
        }
        return place(passenger, seat);
    }

    /** Fait descendre l'occupant du siège de ce nom, sans refus possible (serveur, ADR-199 D3) ; faux s'il est libre. */
    boolean ejectSeat(String name) {
        AuthoritativeThread.require();
        Optional<Entity> occupant = occupantOf(name);
        if (occupant.isEmpty()) {
            return false;
        }
        eject(occupant.get(), SeatEjection.Cause.API);
        return true;
    }

    private void remember(Entity passenger, Seating.Seat seat) {
        if (passenger instanceof Player player) {
            player.getPersistentData().putString(REMEMBERED_SEAT, seat.name());
            player.getPersistentData().putUUID(REMEMBERED_ASSEMBLY, getUUID());
        }
    }

    /**
     * Oublie le siège d'un joueur. À sa déconnexion, Minecraft sauvegarde le joueur avant de le faire
     * descendre (bytecode de {@code PlayerList.remove} lu) : le fichier garde son siège, sa descente ne
     * l'efface que de la mémoire.
     *
     * @param passenger le joueur
     */
    static void forgetSeat(Entity passenger) {
        if (passenger instanceof Player player) {
            player.getPersistentData().remove(REMEMBERED_SEAT);
            player.getPersistentData().remove(REMEMBERED_ASSEMBLY);
        }
    }

    /**
     * Minecraft emporte avec lui le véhicule d'un joueur qui se déconnecte, s'il en est le seul passager
     * joueur, et le sauve dans le fichier du joueur. Pas une assembly : elle reste au monde, visible des
     * autres, et le joueur retrouve son siège à son retour (décision de Killian du 2026-11-09).
     */
    @Override
    public boolean hasExactlyOnePlayerPassenger() {
        return false;
    }

    /** {@return vrai si les sièges de la definition sont connus : elle est compilée (serveur)} */
    boolean seatingKnown() {
        return seating() != null;
    }

    /**
     * Rassoit un passager de force, sans le délai de Minecraft entre deux montées : le siège de ce nom s'il
     * est libre, sinon le premier libre.
     *
     * @param passenger le passager
     * @param seatName nom du siège
     * @return vrai s'il est assis
     */
    boolean reseat(Entity passenger, String seatName) {
        Seating seating = seating();
        if (seating == null) {
            return false;
        }
        int seat = SeatPlacement.seatFor(seating, occupancy(seating), seatName);
        // R-1742 : ce qui ne revient pas comme il était se dit — un siège que la definition ne déclare plus, ou pris.
        String cause = seating.seats().stream().anyMatch(declared -> declared.name().equals(seatName))
                ? "occupé" : "absent de la definition";
        if (seat == SeatOccupancy.FREE) {
            LOGGER.info("AXION : {} ne retrouve pas son siège « {} » de {} ({}) : aucun siège libre, il reste à côté",
                    passenger.getName().getString(), seatName, definitionId, cause);
            return false;
        }
        mountingSeat = seat;
        try {
            boolean seated = passenger.startRiding(this, true) && seatOf(passenger) == seat;
            String now = seating.seats().get(seat).name();
            if (seated && !now.equals(seatName)) {
                LOGGER.info("AXION : {} ne retrouve pas son siège « {} » de {} ({}) : assis au siège « {} »",
                        passenger.getName().getString(), seatName, definitionId, cause, now);
            }
            return seated;
        } finally {
            mountingSeat = SeatOccupancy.FREE;
        }
    }

    @Override
    protected boolean canAddPassenger(Entity passenger) {
        Seating seating = seating();
        return seating != null && occupancy(seating).firstFree() != SeatOccupancy.FREE;
    }

    /**
     * Un passager arrive (ADR-158 D3) : au siège que la montée a choisi ; sinon — une commande assoit une
     * entité — au premier libre. Sans siège libre, il est descendu au tick suivant (une remontée forcée ne
     * demande pas {@link #canAddPassenger}).
     */
    @Override
    protected void addPassenger(Entity passenger) {
        super.addPassenger(passenger);
        Seating seating = seating();
        if (level().isClientSide() || seating == null) {
            return;
        }
        SeatOccupancy occupancy = occupancy(seating);
        int seat = mountingSeat != SeatOccupancy.FREE && occupancy.occupant(mountingSeat) == SeatOccupancy.FREE
                ? mountingSeat
                : occupancy.firstFree();
        if (seat != SeatOccupancy.FREE && occupancy.sit(passenger.getId(), seat)) {
            storeOccupancy(occupancy);
            remember(passenger, seating.seats().get(seat));
            String name = seating.seats().get(seat).name();
            dev.axion.api.assembly.Assembly view = ForgeAxionApi.view(this);
            ContentListeners.notify(ContentListeners.seats(), listener -> listener.entered(view, name, passenger),
                    "la montée au siège " + name);
            fireTriggers(dev.axion.definition.AnimationTriggers.Kind.SEAT_ENTER, name);
        }
    }

    /**
     * Chaque tick, au serveur : un passager sans siège — arrivé avant que la definition ne soit compilée,
     * ou remonté de force dans une assembly pleine — reçoit le premier libre ; sans siège libre, il
     * descend. Un occupant qui n'est plus passager libère le sien. Puis chaque siège applique l'entrée de ce tick
     * ({@link #tickInputs}), et les variables ont le leur ({@link #tickVariables}).
     */
    private void settlePassengers() {
        Seating seating = seating();
        if (seating == null) {
            return;
        }
        applyLostNodes(seating);
        SeatOccupancy occupancy = occupancy(seating);
        boolean changed = false;
        for (int seat = 0; seat < occupancy.seats(); seat++) {
            int occupant = occupancy.occupant(seat);
            if (occupant != SeatOccupancy.FREE && occupant != SeatOccupancy.LOST
                    && getPassengers().stream().noneMatch(passenger -> passenger.getId() == occupant)) {
                occupancy.release(occupant);
                changed = true;
            }
        }
        List<Entity> unseated = new ArrayList<>();
        List<SeatMove> seatedLate = new ArrayList<>();
        for (Entity passenger : getPassengers()) {
            if (occupancy.seatOf(passenger.getId()) != SeatOccupancy.FREE) {
                continue;
            }
            int seat = occupancy.firstFree();
            if (seat != SeatOccupancy.FREE && occupancy.sit(passenger.getId(), seat)) {
                remember(passenger, seating.seats().get(seat));
                changed = true;
                seatedLate.add(new SeatMove(passenger, null, seating.seats().get(seat).name()));
            } else {
                unseated.add(passenger);
            }
        }
        if (changed) {
            storeOccupancy(occupancy);
        }
        // ADR-174 D1, précision du 2026-12-17 : le passager arrivé avant sa definition trouve son siège ; les écouteurs le
        // savent, comme d'une montée. Il est déjà monté : rien ne se refuse.
        if (!seatedLate.isEmpty()) {
            dev.axion.api.assembly.Assembly view = ForgeAxionApi.view(this);
            for (SeatMove late : seatedLate) {
                ContentListeners.notify(ContentListeners.seats(),
                        listener -> listener.entered(view, late.to(), late.passenger()), "la montée au siège " + late.to());
            }
            seatedLate.clear();
        }
        for (Entity passenger : unseated) {
            eject(passenger, SeatEjection.Cause.NO_SEAT);
        }
        if (modDrive != null && driverName() != null) {
            // ADR-167 D9 : le joueur qui prend le volant reprend la conduite ; en sortant, il ne la rend pas au mod.
            modDrive = null;
        }
        tickInputs(seating);
        watchTriggerVariables();
        tickVariables(seating);
    }

    /**
     * Un node de l'assembly est perdu (serveur, R-712) : au tick suivant, tout siège qu'il porte, lui ou un
     * descendant, éjecte son occupant et ne reçoit plus personne. La chaîne de dommage (M6) et les
     * détachements l'appelleront ; rien d'autre ne perd de node aujourd'hui.
     *
     * @param node index du node
     * @param cause {@code DETACHED} ou {@code DESTROYED}
     */
    void loseNode(int node, SeatEjection.Cause cause) {
        lostNodes.add(new LostNode(node, cause));
    }

    private void applyLostNodes(Seating seating) {
        if (lostNodes.isEmpty()) {
            return;
        }
        DefinitionCompiler.Summary summary = summaryHeld();
        if (summary == null) {
            return;
        }
        Anatomy anatomy = summary.anatomy();
        for (LostNode lost : List.copyOf(lostNodes)) {
            for (int seat = 0; seat < seating.seats().size(); seat++) {
                if (!carriedBy(anatomy, seating.seats().get(seat).node(), lost.node())) {
                    continue;
                }
                int occupant = occupancy(seating).occupant(seat);
                for (Entity passenger : getPassengers()) {
                    if (passenger.getId() == occupant) {
                        eject(passenger, lost.cause());
                    }
                }
                SeatOccupancy occupancy = occupancy(seating);
                occupancy.lose(seat);
                storeOccupancy(occupancy);
            }
        }
        lostNodes.clear();
    }

    /** {@return vrai si {@code node} est {@code carrier} ou l'un de ses descendants} */
    private static boolean carriedBy(Anatomy anatomy, int node, int carrier) {
        int current = node;
        for (int steps = 0; current >= 0 && steps <= anatomy.size(); steps++) {
            if (current == carrier) {
                return true;
            }
            current = anatomy.parent(current);
        }
        return false;
    }

    /** {@return la dernière éjection de cette assembly, {@code null} sans (serveur)} */
    SeatEjection lastEjection() {
        return lastEjection;
    }

    /**
     * Fait descendre un passager sans lui laisser le refus (R-712), à la place qu'{@link SeatExit#eject}
     * trouve.
     *
     * @param passenger le passager
     * @param cause ce qui l'éjecte
     */
    private void eject(Entity passenger, SeatEjection.Cause cause) {
        int seat = seatOf(passenger);
        Seating seating = seating();
        String name = seating != null && seat >= 0 && seat < seating.seats().size()
                ? seating.seats().get(seat).name() : null;
        ejecting = true;
        try {
            passenger.stopRiding();
        } finally {
            ejecting = false;
        }
        // Minecraft ne demande une sortie que pour une entité vivante ; les autres restent à poser.
        if (!(passenger instanceof LivingEntity) && departure != null && departure.passenger() == passenger.getId()) {
            SeatExit.Spot spot = exitSpot(passenger, departure.seat(), true);
            passenger.setPos(spot.x(), spot.y(), spot.z());
            departure = null;
        }
        lastEjection = new SeatEjection(name, passenger.getId(), cause);
        LOGGER.info("AXION : assembly {}, passager {} éjecté du siège {} ({})", getUUID(), passenger.getId(), name, cause);
    }

    /**
     * Un passager descend (serveur, {@code EntityMountEvent}). Une descente au sneak se refuse s'il n'y a
     * aucune place libre (R-711) : le joueur reste assis, et le serveur le journalise. Tout le reste — une
     * éjection, la mort, une téléportation, une commande — passe, la sortie étant alors celle d'une
     * éjection ({@link #getDismountLocationForPassenger}).
     *
     * @param passenger le passager
     * @return faux si la descente est refusée
     */
    boolean allowsDismount(Entity passenger) {
        if (level().isClientSide() || ejecting || isRemoved()
                || !(passenger instanceof ServerPlayer player) || !player.isShiftKeyDown() || player.hasDisconnected()) {
            return true;
        }
        int id = passenger.getId();
        Integer until = exitRefusedUntil.get(id);
        // Minecraft saute la pose du passager au tick d'une descente : un refus la refait.
        if (until != null && tickCount < until) {
            positionRider(passenger);
            return false;
        }
        int seat = seatOf(passenger);
        Seating seating = seating();
        if (seating != null && seat >= 0 && seat < seating.seats().size()) {
            // ADR-174 D1 : une descente voulue se juge ; une éjection, non (R-712).
            String name = seating.seats().get(seat).name();
            dev.axion.api.assembly.Assembly view = ForgeAxionApi.view(this);
            ContentListeners.Refusal refused = ContentListeners.firstRefusal(ContentListeners.seats(),
                    listener -> listener.allowExit(view, name, passenger), "la descente du siège " + name);
            if (refused != null) {
                exitRefusedUntil.put(id, tickCount + EXIT_RETRY_TICKS);
                refuse(passenger, refused);
                positionRider(passenger);
                return false;
            }
            // ADR-222 D2 : la definition peut fermer la descente d'un siège tant qu'une variable n'est pas dans ses bornes.
            dev.axion.definition.SeatGates.Gate gate = seatGate(seat);
            if (gate != null && !gate.opens(view.variables().get(gate.variable()))) {
                exitRefusedUntil.put(id, tickCount + EXIT_RETRY_TICKS);
                refuse(passenger, new ContentListeners.Refusal("axion", gate.message()));
                positionRider(passenger);
                return false;
            }
        }
        SeatExit.Spot spot = exitSpot(passenger, seat, false);
        if (spot == null) {
            exitRefusedUntil.put(id, tickCount + EXIT_RETRY_TICKS);
            LOGGER.info("AXION : assembly {}, aucune place libre pour faire descendre {} (R-711)", getUUID(), player.getName().getString());
            positionRider(passenger);
            return false;
        }
        exitRefusedUntil.remove(id);
        departure = new Departure(id, seat, spot);
        return true;
    }

    /** {@return la condition de descente du siège de ce rang (ADR-222 D2), {@code null} sans} */
    private dev.axion.definition.SeatGates.Gate seatGate(int seat) {
        Definition definition = document();
        if (definition == null || seat < 0) {
            return null;
        }
        List<dev.axion.definition.SeatGates.Gate> gates = dev.axion.definition.SeatGates.gates(definition.root());
        return seat < gates.size() ? gates.get(seat) : null;
    }

    /**
     * La sortie d'un passager (ADR-158 D5) : celle que sa descente a trouvée ; sinon — éjection, mort,
     * commande — celle d'une éjection, qui ne se refuse pas.
     */
    @Override
    public Vec3 getDismountLocationForPassenger(LivingEntity passenger) {
        Departure leaving = departure != null && departure.passenger() == passenger.getId() ? departure : null;
        departure = null;
        SeatExit.Spot spot = leaving != null && leaving.spot() != null
                ? leaving.spot()
                : exitSpot(passenger, leaving == null ? SeatOccupancy.FREE : leaving.seat(), true);
        return new Vec3(spot.x(), spot.y(), spot.z());
    }

    /**
     * {@return la place où poser un passager, {@code null} si sa descente est à refuser} Sans siège connu,
     * la recherche part de lui, sans position de sortie.
     *
     * @param passenger le passager
     * @param seat son siège, -1 sans
     * @param forced vrai pour une éjection, qui trouve toujours une place
     */
    private SeatExit.Spot exitSpot(Entity passenger, int seat, boolean forced) {
        Seating seating = seating();
        SeatPlacement.Pose pose = seatPose(seat);
        if (pose == null) {
            pose = new SeatPlacement.Pose(passenger.getX(), passenger.getY(), passenger.getZ(), new float[] {0f, 0f, 0f, 1f});
        }
        List<float[]> exits = seating != null && seat >= 0 && seat < seating.seats().size()
                ? seating.seats().get(seat).exits() : List.of();
        AABB bounds = getBoundingBox();
        int radius = SeatExit.radius(pose.x(), pose.z(), bounds.minX, bounds.minZ, bounds.maxX, bounds.maxZ);
        SeatExit.FreeSpot free = exitProbe != null ? exitProbe : (x, y, z) -> exitFree(passenger, x, y, z);
        return forced
                ? SeatExit.eject(pose, exits, radius, level().getMaxBuildHeight(), free)
                : SeatExit.descend(pose, exits, radius, free);
    }

    /**
     * {@return vrai si le passager, debout, tient à cette place : son tronçon est chargé, sa boîte ne
     * touche ni bloc solide, ni bloc qui brûle, ni collider d'assembly (ADR-158 D5)} Effleurer ne compte
     * pas : une assembly au repos s'enfonce d'un rien dans le sol, et une sortie à sa hauteur avec elle.
     */
    private boolean exitFree(Entity passenger, double x, double y, double z) {
        if (!level().isLoaded(BlockPos.containing(x, y, z))) {
            return false;
        }
        AABB core = passenger.getDimensions(Pose.STANDING).makeBoundingBox(x, y, z).deflate(1.0e-3);
        if (!level().noCollision(passenger, core)
                || level().getBlockStatesIfLoaded(core).anyMatch(WalkNodeEvaluator::isBurningBlock)) {
            return false;
        }
        return !AxionEntities.boxes().touch(DimensionId.of(level().dimension().location().toString()),
                new double[] {core.minX, core.minY, core.minZ, core.maxX, core.maxY, core.maxZ});
    }

    /**
     * Remplace le jugement du monde, pour un test.
     *
     * @param probe ce qui juge une place, {@code null} pour le monde
     */
    void exitProbe(SeatExit.FreeSpot probe) {
        exitProbe = probe;
    }

    @Override
    protected void removePassenger(Entity passenger) {
        super.removePassenger(passenger);
        riderSeat.remove(passenger.getId());
        Seating seating = seating();
        if (level().isClientSide() || seating == null) {
            return;
        }
        SeatOccupancy occupancy = occupancy(seating);
        int seat = occupancy.release(passenger.getId());
        if (seat != SeatOccupancy.FREE) {
            storeOccupancy(occupancy);
            seatInputs.remove(seat);
            if (seat < seating.seats().size()) {
                String name = seating.seats().get(seat).name();
                String cause = ejecting ? "ejected" : "dismounted";
                dev.axion.api.assembly.Assembly view = ForgeAxionApi.view(this);
                ContentListeners.notify(ContentListeners.seats(),
                        listener -> listener.exited(view, name, passenger, cause), "la descente du siège " + name);
                fireTriggers(dev.axion.definition.AnimationTriggers.Kind.SEAT_EXIT, name);
            }
        }
        exitRefusedUntil.remove(passenger.getId());
        riderYaw.remove(passenger.getId());
        riderAzimuth.remove(passenger.getId());
        forgetSeat(passenger);
        if (departure == null || departure.passenger() != passenger.getId()) {
            departure = new Departure(passenger.getId(), seat, null);
        }
    }

    /**
     * Pose un passager à son siège, à chaque tick, au serveur comme au client (ADR-158 D3) : la pose
     * monde du node {@code SEAT}, celle de son corps composée avec la sienne dans ce corps. Le node
     * marque l'assise : le passager y est posé, son décalage de monture compris. Sans siège connu, ou
     * avant que la definition ne soit compilée, Minecraft le pose comme sur toute entité.
     */
    @Override
    protected void positionRider(Entity passenger, Entity.MoveFunction move) {
        SeatPlacement.Pose pose = seatPose(seatOf(passenger));
        if (pose == null) {
            super.positionRider(passenger, move);
            return;
        }
        move.accept(passenger, pose.x(), pose.y() + riderOffset(passenger), pose.z());
        riderSeat.put(passenger.getId(), new Vec3(pose.x(), pose.y(), pose.z()));
        if (!level().isClientSide() && !(passenger instanceof Player)) {
            turnRider(passenger, pose);
        } else if (level().isClientSide() && passenger instanceof LivingEntity living) {
            // Un passager ne marche pas : debout sur un véhicule qui roule (ADR-177 D1), ses jambes suivraient ce
            // déplacement, que Minecraft anime après son tick pour un joueur distant ; assis, rien ne les dessine.
            living.walkAnimation.setSpeed(0f);
        }
    }

    /**
     * Au serveur, un passager qui n'est pas un joueur tourne de ce que son siège a tourné depuis sa dernière pose, comme
     * dans un bateau (ADR-158 D3) ; les joueurs tournent chez eux, d'image en image, et arrivent tournés.
     */
    private void turnRider(Entity passenger, SeatPlacement.Pose seat) {
        float yaw = SeatPlacement.yaw(seat.rotation());
        Float last = riderYaw.put(passenger.getId(), yaw);
        if (last == null) {
            return;
        }
        float delta = Mth.wrapDegrees(yaw - last);
        if (delta == 0f) {
            return;
        }
        passenger.setYRot(passenger.getYRot() + delta);
        if (passenger instanceof LivingEntity living) {
            living.setYBodyRot(living.yBodyRot + delta);
            living.setYHeadRot(living.getYHeadRot() + delta);
        }
    }

    /**
     * Reçoit l'azimut d'un joueur debout, dans le repère de son siège (serveur, ADR-209, tranche 7).
     *
     * @param player le joueur
     * @param azimuth le siège qu'il dit occuper, et son azimut
     * @return faux s'il n'occupe pas ce siège : rien n'est gardé
     */
    public boolean receiveAzimuth(Entity player, AssemblyState.SeatAzimuth azimuth) {
        if (player.getVehicle() != this || seatOf(player) != azimuth.seat()) {
            return false;
        }
        riderAzimuth.put(player.getId(), azimuth);
        return true;
    }

    /**
     * {@return l'azimut de chaque occupant debout dans le repère de son siège (serveur, ADR-209, tranche 7)} Celui d'un joueur
     * est celui que son client a envoyé de ce siège, inconnu d'ici là ; celui d'un autre être est l'écart de son corps au
     * lacet du siège, que {@link #turnRider} tient.
     */
    private AssemblyState.Azimuths standingAzimuths() {
        if (getPassengers().isEmpty()) {
            return AssemblyState.Azimuths.NONE;
        }
        List<AssemblyState.SeatAzimuth> standing = new ArrayList<>();
        for (Entity passenger : getPassengers()) {
            int seat = seatOf(passenger);
            if (seat < 0 || !(passenger instanceof LivingEntity living)
                    || occupantOf(passenger).pose() != Seating.Pose.STAND) {
                continue;
            }
            if (passenger instanceof Player) {
                AssemblyState.SeatAzimuth said = riderAzimuth.get(passenger.getId());
                if (said != null && said.seat() == seat) {
                    standing.add(said);
                }
                continue;
            }
            Float yaw = riderYaw.get(passenger.getId());
            if (yaw != null) {
                standing.add(new AssemblyState.SeatAzimuth(seat,
                        dev.axion.seat.StandingAzimuth.steps(living.yBodyRot - yaw)));
            }
        }
        standing.sort(java.util.Comparator.comparingInt(AssemblyState.SeatAzimuth::seat));
        return standing.isEmpty() ? AssemblyState.Azimuths.NONE : new AssemblyState.Azimuths(standing);
    }

    /**
     * {@return l'azimut reçu de l'occupant debout d'un siège, au temps de rendu de l'image en cours (client, ADR-209,
     * tranche 7), en degrés ; {@code NaN} inconnu}
     *
     * @param seat rang du siège
     */
    public float standingAzimuth(int seat) {
        return clock == null ? Float.NaN : azimuthTrack.at(seat, clock.renderMillis(clock.frameNanos()));
    }

    /**
     * {@return la pose monde d'un siège, ou {@code null} : siège inconnu, definition pas encore
     * compilée, ou corps dont la pose n'est pas connue}
     *
     * @param seat rang du siège
     */
    public SeatPlacement.Pose seatPose(int seat) {
        Seating seating = seating();
        DefinitionCompiler.Summary summary = summaryHeld();
        if (seating == null || summary == null || seat < 0 || seat >= seating.seats().size()) {
            return null;
        }
        int node = seating.seats().get(seat).node();
        return SeatPlacement.place(summary.anatomy(), node, bodyPoses(summary), follow.offset(node));
    }

    /** {@return les attaches qu'elle a posées, vivantes ou suspendues (ADR-171 D7) : la table que le serveur tient} */
    List<dev.axion.attach.AttachmentRecord> attachmentRecords() {
        return attachmentRecords;
    }

    /** {@return les attaches qu'elle a posées, telles que le client les a reçues (ADR-171 D7)} */
    public AssemblyState.Links receivedLinks() {
        return receivedLinks;
    }

    /**
     * {@return son ensemble au client (ADR-171 D7, CAP-37) : elle et les assemblies que les attaches reçues lui
     * relient, de proche en proche, présentes dans son niveau, en ordre d'identifiant réseau}
     */
    public List<AxionEntity> clientEnsemble() {
        Map<Integer, List<Integer>> posed = new java.util.HashMap<>();
        for (Map.Entry<Integer, AssemblyState.Links> origin : RECEIVED_LINKS.entrySet()) {
            List<Integer> others = new ArrayList<>();
            for (AssemblyState.Link link : origin.getValue().links()) {
                if (!link.anchored()) {
                    others.add(link.other());
                }
            }
            posed.put(origin.getKey(), others);
        }
        List<AxionEntity> members = new ArrayList<>();
        for (int id : dev.axion.attach.EnsembleLinks.members(getId(), posed)) {
            if (level().getEntity(id) instanceof AxionEntity member && !member.isRemoved()) {
                members.add(member);
            }
        }
        return members;
    }

    /**
     * {@return ce que lisent ses sources {@code attach.*} et {@code socket.*} à cette image (client, ADR-171 D7)} Pour
     * chaque socket, dans l'ordre de la definition : attaché, longueur de la corde, tension, désalignement — celles
     * qu'elle a posées et celles que d'autres ont posées vers elle.
     */
    public double[] socketReadings() {
        int count = sockets().sockets().size();
        double[] readings = new double[count * dev.axion.render.ProceduralTracks.Frame.SOCKET_READINGS];
        if (count == 0) {
            return readings;
        }
        for (AssemblyState.Link link : receivedLinks.links()) {
            read(readings, link.socket(), link);
        }
        for (Map.Entry<Integer, AssemblyState.Links> origin : RECEIVED_LINKS.entrySet()) {
            if (origin.getKey() == getId()) {
                continue;
            }
            for (AssemblyState.Link link : origin.getValue().links()) {
                if (link.other() == getId()) {
                    read(readings, link.otherSocket(), link);
                }
            }
        }
        return readings;
    }

    private static void read(double[] readings, int socket, AssemblyState.Link link) {
        int at = socket * dev.axion.render.ProceduralTracks.Frame.SOCKET_READINGS;
        if (socket < 0 || at + 3 >= readings.length) {
            return;
        }
        readings[at] = 1.0;
        readings[at + 1] = link.length() / 1000.0;
        readings[at + 2] = link.tension();
        // Le désalignement n'a de sens que pour ce qui tient deux sockets ensemble : rigid, hitch, magnet.
        boolean held = link.kind() != 2 && link.kind() != 3;
        readings[at + 3] = held ? link.distance() / 1000.0 : 0.0;
    }

    /** {@return le node de chaque capteur déclaré, dans l'ordre de la definition (ADR-174 D5) ; vide sans} */
    public int[] sensorNodes() {
        Seating seating = seating();
        return seating == null ? new int[0] : seating.sensorNodes();
    }

    /** {@return les capteurs que la definition déclare (ADR-174 D5)} */
    public dev.axion.definition.Sensors sensorTable() {
        return dev.axion.definition.Sensors.of(java.util.Optional.ofNullable(document()).map(Definition::root)
                .orElse(new com.google.gson.JsonObject()));
    }

    /** {@return les sockets d'attache de sa definition (ADR-171 D2) ; vide sans definition compilée} */
    public dev.axion.definition.SocketTable sockets() {
        Seating seating = seating();
        return seating == null ? dev.axion.definition.SocketTable.NONE : seating.sockets();
    }

    /**
     * {@return le repère d'un socket dans son corps, pour {@code ATTACH} (ADR-171 D6) : le node racine du corps, puis la
     * position {@code x, y, z} et la rotation {@code x, y, z, w} du socket dans ce corps ; {@code null} si la definition
     * n'est pas compilée ou si le node n'a pas de corps}
     *
     * @param node le node du socket
     */
    public float[] socketFrame(int node) {
        DefinitionCompiler.Summary summary = summaryHeld();
        if (summary == null || node < 0 || node >= summary.anatomy().size()) {
            return null;
        }
        dev.axion.asset.Anatomy anatomy = summary.anatomy();
        int body = anatomy.body(node);
        if (body < 0 || body >= summary.roots().length) {
            return null;
        }
        float[] t = anatomy.translation(node);
        float[] r = anatomy.rotation(node);
        return new float[] {summary.roots()[body], t[0], t[1], t[2], r[0], r[1], r[2], r[3]};
    }

    /**
     * {@return la pose monde d'un node au dernier tick (serveur), ou {@code null}} Celle d'un socket, que l'interaction
     * {@code attach} rapproche d'un autre (ADR-171 D4).
     *
     * @param node l'index du node dans l'asset
     */
    public SeatPlacement.Pose nodePose(int node) {
        DefinitionCompiler.Summary summary = summaryHeld();
        if (summary == null || node < 0 || node >= summary.anatomy().size()) {
            return null;
        }
        return SeatPlacement.place(summary.anatomy(), node, bodyPoses(summary), follow.offset(node));
    }

    /**
     * {@return la pose monde d'un siège à une image (client), ou {@code null}} Celle que donne la pose dont
     * l'assembly est dessinée à cette image, et non celle du dernier tick : Minecraft dessine une entité entre
     * ses deux derniers ticks, l'assembly l'est à l'heure de l'image, et un passager posé au tick aurait un tick
     * de retard sur son siège.
     *
     * @param seat rang du siège
     * @param shown la pose dessinée à cette image ({@link #renderPose})
     */
    public SeatPlacement.Pose seatPoseAt(int seat, RenderPose shown) {
        Seating seating = seating();
        if (seating == null || seat < 0 || seat >= seating.seats().size()) {
            return null;
        }
        return nodePoseAt(seating.seats().get(seat).node(), shown);
    }

    /**
     * {@return la pose monde d'un node à une image (client), ou {@code null} : definition pas encore compilée, node
     * inconnu, ou corps dont la pose n'est pas connue} Celle d'une vue fixe (ADR-170 D1).
     *
     * @param node l'index du node dans l'asset
     * @param shown la pose dessinée à cette image ({@link #renderPose})
     */
    public SeatPlacement.Pose nodePoseAt(int node, RenderPose shown) {
        DefinitionCompiler.Summary summary = summaryHeld();
        if (summary == null || node < 0 || node >= summary.anatomy().size()) {
            return null;
        }
        return SeatPlacement.place(summary.anatomy(), node,
                relativePoses(summary, shown.x(), shown.y(), shown.z(), shown.rotation(), shown.bodies()),
                follow.offset(node));
    }

    /**
     * {@return faux si la definition dit {@code "carry": false} (ADR-178 Q5) : elle arrête ce qui la heurte, mais ne porte
     * rien}
     */
    boolean carries() {
        Definition definition = document();
        if (definition == null) {
            return false;
        }
        com.google.gson.JsonElement carry = definition.root().get("carry");
        return carry == null || carry.getAsBoolean();
    }

    /**
     * {@return l'empreinte de la definition que le natif a compilée, la clé du balayage de collision (ADR-178 D1), ou
     * {@code 0} sans definition compilée}
     */
    long collisionKey() {
        Definition definition = document();
        return definition == null || summaryHeld() == null ? 0L : definition.hash();
    }

    /**
     * {@return la pose monde de chaque corps, à la queue leu leu : 7 valeurs chacun — position, rotation {@code xyzw}
     * —, ou {@code null} si la definition n'est pas compilée ou si la pose d'un corps n'est pas connue (ADR-178 D1)}
     * Au serveur, les états du dernier tick ; au client, la pose que le tick a prise de l'interpolation : celle que le
     * joueur voit.
     */
    public double[] collisionPoses() {
        DefinitionCompiler.Summary summary = summaryHeld();
        return summary == null ? null : flatten(bodyPoses(summary));
    }

    /** Le nombre de ticks de poses que le serveur garde pour porter un joueur à la pose que son client dessine (ADR-178 D4). */
    static final int CARRY_HISTORY = 21;

    /** Les poses des derniers ticks, la plus récente d'abord (serveur). */
    private final java.util.ArrayDeque<double[]> carryHistory = new java.util.ArrayDeque<>(CARRY_HISTORY);

    /** {@return la compilation de la definition que lisent les poses à porter ; une autre après une reliure} */
    Object carryDefinition() {
        return summaryHeld();
    }

    /** Retient les poses du tick (serveur, fin de tick). */
    void rememberCarryPoses() {
        double[] poses = collisionPoses();
        if (poses == null) {
            carryHistory.clear();
            return;
        }
        if (carryHistory.size() == CARRY_HISTORY) {
            carryHistory.removeLast();
        }
        carryHistory.addFirst(poses);
    }

    /**
     * {@return les poses d'il y a {@code lag} ticks, ou {@code null} si elles ne sont pas gardées}
     *
     * @param lag 0 pour le dernier tick
     */
    double[] carryPoses(int lag) {
        if (lag < 0 || lag >= carryHistory.size()) {
            return null;
        }
        java.util.Iterator<double[]> poses = carryHistory.iterator();
        for (int i = 0; i < lag; i++) {
            poses.next();
        }
        return poses.next();
    }

    /**
     * {@return les poses de chaque corps telles qu'une image les dessine (client), à la queue leu leu comme
     * {@link #collisionPoses}, ou {@code null} si elles ne sont pas connues} Ce qu'un joueur porté suit d'image en image
     * (ADR-178 D3).
     *
     * @param shown la pose dessinée à cette image ({@link #renderPose})
     */
    public double[] framePoses(RenderPose shown) {
        DefinitionCompiler.Summary summary = summaryHeld();
        return summary == null ? null : flatten(relativePoses(summary, shown.x(), shown.y(), shown.z(), shown.rotation(),
                shown.bodies()));
    }

    /** Les poses à la queue leu leu, 7 valeurs chacune ; {@code null} si l'une d'elles manque. */
    private static double[] flatten(List<SeatPlacement.BodyPose> bodies) {
        double[] poses = new double[bodies.size() * 7];
        for (int rank = 0; rank < bodies.size(); rank++) {
            SeatPlacement.BodyPose body = bodies.get(rank);
            if (body == null) {
                return null;
            }
            float[] q = body.rotation();
            poses[rank * 7] = body.x();
            poses[rank * 7 + 1] = body.y();
            poses[rank * 7 + 2] = body.z();
            poses[rank * 7 + 3] = q[0];
            poses[rank * 7 + 4] = q[1];
            poses[rank * 7 + 5] = q[2];
            poses[rank * 7 + 6] = q[3];
        }
        return poses;
    }

    /**
     * {@return la pose monde de chaque corps, dans l'ordre de l'assembly ; {@code null} pour un corps dont
     * la pose n'est pas connue} Au serveur, les états du dernier tick ; au client, la pose que le tick a
     * prise de l'interpolation.
     */
    private List<SeatPlacement.BodyPose> bodyPoses(DefinitionCompiler.Summary summary) {
        if (level().isClientSide()) {
            return relativePoses(summary, getX(), getY(), getZ(), rotation, tickBodies);
        }
        Quaternionf q = bodyRotation;
        SeatPlacement.BodyPose root = new SeatPlacement.BodyPose(getX(), getY(), getZ(), new float[] {q.x, q.y, q.z, q.w});
        int[] roots = summary.roots();
        List<SeatPlacement.BodyPose> poses = new ArrayList<>(roots.length);
        poses.add(root);
        for (int rank = 1; rank < roots.length; rank++) {
            poses.add(worldBody(roots[rank]));
        }
        return poses;
    }

    /**
     * {@return la pose monde de chaque corps, au client : le corps racine à la pose donnée, les autres
     * composés avec leur pose relative de l'interpolation ; {@code null} pour un corps qui n'y figure pas}
     */
    private static List<SeatPlacement.BodyPose> relativePoses(DefinitionCompiler.Summary summary, double x, double y,
            double z, Quaternionf q, List<Interpolation.BodyPose> bodies) {
        SeatPlacement.BodyPose root = new SeatPlacement.BodyPose(x, y, z, new float[] {q.x, q.y, q.z, q.w});
        int[] roots = summary.roots();
        List<SeatPlacement.BodyPose> poses = new ArrayList<>(roots.length);
        poses.add(root);
        for (int rank = 1; rank < roots.length; rank++) {
            poses.add(relativeBody(root, roots[rank], bodies));
        }
        return poses;
    }

    private SeatPlacement.BodyPose worldBody(int node) {
        BodyPose body = secondaryBody(node);
        if (body == null) {
            return null;
        }
        Quaternionf r = body.rotation();
        return new SeatPlacement.BodyPose(body.x(), body.y(), body.z(), new float[] {r.x, r.y, r.z, r.w});
    }

    private static SeatPlacement.BodyPose relativeBody(SeatPlacement.BodyPose root, int node,
            List<Interpolation.BodyPose> bodies) {
        for (Interpolation.BodyPose body : bodies) {
            if (body.node() == node) {
                return SeatPlacement.compose(root, body.offset(), body.rotation());
            }
        }
        return null;
    }

    /**
     * Cale la hitbox sur l'emprise physique du corps (serveur, fin de tick, R-702). L'emprise
     * a été contrôlée par l'appelant ; inchangée, elle n'est pas renvoyée au client.
     *
     * @param min coin minimal, relatif à la position
     * @param max coin maximal, relatif à la position
     */
    void setBodyBounds(float[] min, float[] max) {
        boundsMin.set(min[0], min[1], min[2]);
        boundsMax.set(max[0], max[1], max[2]);
        setBoundingBox(makeBoundingBox());
    }

    /**
     * Retient la place que ses corps prendront à leur création (R-644) : la hitbox provisoire n'en couvre qu'un bloc, et le sol
     * d'un engin garé à cheval sur deux chunks ne serait attendu que sous son centre.
     *
     * @param bounds l'emprise, relative à la position ; {@code null} si elle ne se sait pas
     */
    void expectBounds(dev.axion.physics.BodyBounds bounds) {
        birthBounds = bounds;
    }

    /** {@return ce qu'elle occupe dans le monde} L'emprise de ses corps, celle qu'ils prendront, ou la boîte provisoire. */
    AABB occupiedBox() {
        dev.axion.physics.BodyBounds bounds = birthBounds;
        if (hasPhysicalBounds() || bounds == null) {
            return getBoundingBox();
        }
        return new AABB(getX() + bounds.min()[0], getY() + bounds.min()[1], getZ() + bounds.min()[2],
                getX() + bounds.max()[0], getY() + bounds.max()[1], getZ() + bounds.max()[2]);
    }

    /**
     * {@return vrai si la hitbox suit l'emprise physique du corps, et non la boîte provisoire}
     */
    public boolean hasPhysicalBounds() {
        return boundsMin != null && boundsMin.isFinite() && boundsMax.isFinite();
    }

    /**
     * La hitbox vanilla : l'emprise physique courante du corps autour de sa position (R-702),
     * ou, faute d'emprise reçue, la boîte provisoire des dimensions de l'entité.
     *
     * <p>Minecraft l'appelle à chaque {@code setPos} — dès la construction d'{@code Entity},
     * avant que les champs de cette classe n'existent : d'où la garde.
     */
    @Override
    protected AABB makeBoundingBox() {
        if (!hasPhysicalBounds()) {
            return super.makeBoundingBox();
        }
        double x = getX();
        double y = getY();
        double z = getZ();
        return new AABB(
                x + boundsMin.x, y + boundsMin.y, z + boundsMin.z,
                x + boundsMax.x, y + boundsMax.y, z + boundsMax.z);
    }

    /**
     * Pose d'un corps de l'assembly autre que le corps racine (ADR-151 D2) : son node racine dans
     * l'asset, sa position monde, son orientation et ses vitesses monde.
     *
     * @param node node racine du corps
     * @param x position monde, en blocs
     * @param y idem
     * @param z idem
     * @param rotation orientation monde, copie
     * @param linear vitesse linéaire monde, en m/s
     * @param angular vitesse angulaire monde, en rad/s
     */
    public record BodyPose(
            int node, double x, double y, double z, Quaternionf rotation, float[] linear, float[] angular) {}

    /**
     * Pose les corps de l'assembly autres que le corps racine (serveur, fin de tick), dans l'ordre
     * de leurs états. Un corps que la gestion d'activité a endormi ({@code SUSPENDED}) a des vitesses
     * gelées, que son état rapporte nulles : il garde celles qu'il avait, que la sauvegarde écrit et que
     * son réveil lui rendra (ADR-153 D4).
     *
     * @param bodies les corps, à leur état du tick
     * @param suspended pour chacun, vrai s'il est endormi par la gestion d'activité
     */
    void setSecondaryBodies(List<BodyPose> bodies, List<Boolean> suspended) {
        List<BodyPose> merged = new ArrayList<>(bodies.size());
        for (int i = 0; i < bodies.size(); i++) {
            BodyPose body = bodies.get(i);
            BodyPose before = i < suspended.size() && suspended.get(i) ? secondaryBody(body.node()) : null;
            merged.add(before == null ? body : new BodyPose(body.node(), body.x(), body.y(), body.z(),
                    body.rotation(), before.linear(), before.angular()));
        }
        secondaryBodies = List.copyOf(merged);
    }

    /** {@return les corps de l'assembly autres que le corps racine, à leur dernier état} */
    List<BodyPose> secondaryBodies() {
        return secondaryBodies;
    }

    /** {@return le dernier état du corps secondaire de node racine {@code node}, ou {@code null}} */
    BodyPose secondaryBody(int node) {
        for (BodyPose body : secondaryBodies) {
            if (body.node() == node) {
                return body;
            }
        }
        return null;
    }

    /**
     * Pose les joints de l'assembly, aucun rompu ni grippé (serveur, à la création de ses corps : le
     * natif les crée intacts).
     *
     * @param count nombre de joints de la definition
     */
    void resetJoints(int count) {
        jointFlags = new int[count];
        jointMotion = new float[count][];
        jointMisalignment = new float[count];
        jointMotorPosition = new float[count];
        java.util.Arrays.fill(jointMotorPosition, Float.NaN);
        couplingStates.clear();
    }

    /**
     * Retient ce que le natif a vu d'un couplage au dernier tick (serveur, ADR-201 D2) ; un couplage d'une assembly
     * endormie garde son dernier état.
     *
     * @param state l'état rapporté
     */
    void setCouplingState(dev.axion.physics.CouplingState state) {
        couplingStates.put(state.index(), state);
    }

    /** {@return ce que le natif a rapporté en dernier de chaque couplage, par rang dans la definition (serveur)} */
    public java.util.List<dev.axion.physics.CouplingState> couplingStates() {
        return java.util.List.copyOf(couplingStates.values());
    }

    /**
     * Retient le désalignement commandé à un joint (serveur, ADR-153 D2), au moment où la commande
     * {@code JAM_JOINT} part. Un rang hors de l'assembly est ignoré.
     *
     * @param joint rang du joint dans la definition
     * @param misalignment désalignement de son ancrage, en blocs ; 0 rend ses réglages d'origine
     */
    void commandMisalignment(int joint, float misalignment) {
        if (joint >= 0 && joint < jointMisalignment.length) {
            jointMisalignment[joint] = misalignment;
        }
    }

    /**
     * Retient les drapeaux qu'un joint a au dernier tick (serveur, ADR-151 D8). Un rang hors de
     * l'assembly est ignoré.
     *
     * @param joint rang du joint dans la definition
     * @param flags ses drapeaux, rompu et grippé
     */
    void setJointFlags(int joint, int flags) {
        if (joint >= 0 && joint < jointFlags.length) {
            jointFlags[joint] = flags;
        }
    }

    /**
     * Retient l'état d'un joint que le natif a rapporté (serveur, ADR-151 D8, ADR-204 D5) : ses drapeaux, sa position,
     * sa vitesse, la force et le couple qu'il transmet. Un rang hors de l'assembly est ignoré.
     *
     * @param joint l'état rapporté
     */
    void setJointState(JointState joint) {
        setJointFlags(joint.index(), joint.flags());
        if (joint.index() >= 0 && joint.index() < jointMotorPosition.length) {
            jointMotorPosition[joint.index()] = joint.driven() ? joint.motorPosition() : Float.NaN;
        }
        if (joint.index() >= 0 && joint.index() < jointMotion.length) {
            jointMotion[joint.index()] = new float[] {joint.position(), joint.velocity(), joint.force(), joint.torque()};
        }
    }

    /**
     * Retient le contact et l'immersion d'un corps au dernier tick (serveur, ADR-204 D5).
     *
     * @param root vrai pour le corps racine
     * @param node son node racine
     * @param flags ses drapeaux ({@code BodyStateFlags})
     * @param immersion sa part immergée, de 0 à 1
     * @return sa part immergée au tick d'avant, 0 sans tick d'avant
     */
    float setBodyEnvironment(boolean root, int node, int flags, float immersion) {
        float[] before = bodyEnvironments.put(root ? ROOT_ENVIRONMENT : node, new float[] {flags, immersion});
        return before == null ? 0f : before[1];
    }

    /** {@return les drapeaux d'état des corps au dernier tick, réunis ({@code BodyStateFlags}) ; 0 sans rapport} */
    int bodyFlags() {
        int union = 0;
        for (float[] environment : bodyEnvironments.values()) {
            union |= (int) environment[0];
        }
        return union;
    }

    /**
     * {@return vrai si l'un des corps touchait une collision du monde au dernier tick (serveur, ADR-243 D5)}
     */
    public boolean touchingGround() {
        for (float[] environment : bodyEnvironments.values()) {
            if (((int) environment[0] & dev.axion.physics.BodyStateFlags.TOUCHING_GROUND) != 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@return les corps et les joints de l'assembly au dernier tick, tels que le serveur les tient (ADR-204 D5)}
     * Tout y est connu ; un corps dont le natif n'a rien rapporté manque.
     */
    private dev.axion.render.Motion serverMotion() {
        Definition definition = document();
        if (definition == null) {
            return dev.axion.render.Motion.NONE;
        }
        int[] nodes = dev.axion.render.Motion.bodyNodes(definition.root(), heldNodeNames());
        List<dev.axion.render.Motion.Body> bodies = new ArrayList<>(nodes.length);
        float ground = 0f;
        float fluid = 0f;
        for (float[] environment : bodyEnvironments.values()) {
            ground = Math.max(ground, ((int) environment[0] & dev.axion.physics.BodyStateFlags.TOUCHING_GROUND) != 0
                    ? 1f : 0f);
            fluid = Math.max(fluid, ((int) environment[0] & dev.axion.physics.BodyStateFlags.IN_FLUID) != 0 ? 1f : 0f);
        }
        for (int rank = 0; rank < nodes.length; rank++) {
            if (rank == 0) {
                bodies.add(motionBody(new double[] {getX(), getY(), getZ()}, bodyRotation, linearVelocity,
                        angularVelocity, bodyEnvironments.get(ROOT_ENVIRONMENT)));
                continue;
            }
            BodyPose other = nodes[rank] < 0 ? null : secondaryBody(nodes[rank]);
            bodies.add(other == null ? null : motionBody(new double[] {other.x(), other.y(), other.z()},
                    other.rotation(), other.linear(), other.angular(), bodyEnvironments.get(other.node())));
        }
        int count = dev.axion.render.Motion.jointCount(definition.root());
        List<dev.axion.render.Motion.Joint> joints = new ArrayList<>(count);
        for (int rank = 0; rank < count; rank++) {
            float[] motion = rank < jointMotion.length && jointMotion[rank] != null ? jointMotion[rank]
                    : new float[4];
            joints.add(new dev.axion.render.Motion.Joint(motion[0], motion[1], motion[2], motion[3],
                    rank < jointFlags.length ? jointFlags[rank] : 0));
        }
        // ADR-216 D4 : la consigne de chaque moteur commandé ; les rangs d'une reliure précédente sont ignorés.
        return new dev.axion.render.Motion(bodies, joints, ground, fluid).withSetpoints(jointSetpoints);
    }

    private static dev.axion.render.Motion.Body motionBody(double[] position, Quaternionf rotation, float[] linear,
            float[] angular, float[] environment) {
        int flags = environment == null ? 0 : (int) environment[0];
        return new dev.axion.render.Motion.Body(position, new float[] {rotation.x, rotation.y, rotation.z, rotation.w},
                linear.clone(), angular.clone(),
                (flags & dev.axion.physics.BodyStateFlags.TOUCHING_GROUND) != 0 ? 1f : 0f,
                (flags & dev.axion.physics.BodyStateFlags.IN_FLUID) != 0 ? 1f : 0f,
                environment == null ? 0f : environment[1]);
    }

    /**
     * {@return les noms des lectures que la definition fait envoyer aux autres clients (ADR-204 D6), vide sans
     * definition} Calculés une fois par definition.
     */
    public List<String> readingNames() {
        Definition definition = document();
        if (definition == null) {
            return List.of();
        }
        if (readingsOf != definition) {
            readingNames = dev.axion.render.ProceduralTracks.replicated(definition.root());
            readingsOf = definition;
        }
        return readingNames;
    }

    /**
     * {@return les lectures envoyées à cet instant (serveur, ADR-204 D6)} : chaque nom de {@link #readingNames}, lu par
     * le même code que les pistes ; une lecture sans état vaut 0.
     */
    private AssemblyState.Readings readings() {
        List<String> names = readingNames();
        if (names.isEmpty()) {
            return AssemblyState.Readings.NONE;
        }
        java.util.function.ToDoubleFunction<String> sources = sources();
        float[] values = new float[names.size()];
        for (int rank = 0; rank < values.length; rank++) {
            double value = sources.applyAsDouble(names.get(rank));
            values[rank] = Double.isFinite(value) ? (float) value : 0f;
        }
        return AssemblyState.Readings.of(values);
    }

    /**
     * {@return le regard de chaque siège, lacet puis tangage en radians (serveur, ADR-208 D4)} {@code NaN} pour un siège
     * qui ne le demande pas ; 0, droit devant, pour un siège libre ou muet, comme le reçoivent les clients.
     */
    private float[] gazes() {
        Seating seating = seating();
        if (seating == null) {
            return new float[0];
        }
        float[] gazes = new float[seating.seats().size() * 2];
        java.util.Arrays.fill(gazes, Float.NaN);
        boolean[] occupied = seatsOccupied();
        for (int seat = 0; seat < seating.seats().size(); seat++) {
            if (seating.seats().get(seat).look()) {
                dev.axion.seat.Gaze gaze = occupied[seat] && !inputSilent(seat) ? seatInputs.get(seat).applied.gaze()
                        : dev.axion.seat.Gaze.NONE;
                gazes[2 * seat] = gaze.yawRadians();
                gazes[2 * seat + 1] = gaze.pitchRadians();
            }
        }
        return gazes;
    }

    /**
     * {@return ces lectures, celles d'un regard mises à jour ; les mêmes sans changement} Une assembly endormie ne
     * repasse pas par l'état du natif, et son occupant tourne la tête.
     */
    private AssemblyState.Readings lookReadings(AssemblyState.Readings current) {
        List<String> names = readingNames();
        float[] values = current.values();
        if (values.length != names.size()) {
            return current;
        }
        java.util.function.ToDoubleFunction<String> sources = null;
        boolean changed = false;
        for (int rank = 0; rank < values.length; rank++) {
            String name = names.get(rank);
            if (name.startsWith("seat.") && (name.endsWith(".look_yaw") || name.endsWith(".look_pitch"))) {
                if (sources == null) {
                    float[] gazes = gazes();
                    Seating seating = seating();
                    sources = source -> {
                        String seat = source.substring("seat.".length(), source.lastIndexOf('.'));
                        for (int at = 0; at < seating.seats().size(); at++) {
                            if (seating.seats().get(at).name().equals(seat)) {
                                return gazes[2 * at + (source.endsWith(".look_yaw") ? 0 : 1)];
                            }
                        }
                        return Double.NaN;
                    };
                }
                double read = sources.applyAsDouble(name);
                float value = Double.isFinite(read) ? (float) read : 0f;
                changed |= Float.compare(value, values[rank]) != 0;
                values[rank] = value;
            }
        }
        return changed ? AssemblyState.Readings.of(values) : current;
    }

    /**
     * {@return ce que ce client sait des corps et des joints de l'assembly à cette pose (client, ADR-204 D6)} : la pose
     * dessinée, la vitesse du plus récent snapshot, les bits des joints ; le reste vient des lectures reçues.
     *
     * @param pose la pose dessinée
     */
    public dev.axion.render.Motion seenMotion(RenderPose pose) {
        Definition definition = document();
        if (definition == null) {
            return dev.axion.render.Motion.NONE;
        }
        Quaternionf q = pose.rotation();
        return dev.axion.render.Motion.seen(new double[] {pose.x(), pose.y(), pose.z()},
                new float[] {q.x, q.y, q.z, q.w}, receivedVelocity[0], receivedVelocity[1], pose.bodies(),
                dev.axion.render.Motion.bodyNodes(definition.root(), heldNodeNames()), receivedJoints,
                dev.axion.render.Motion.jointCount(definition.root()));
    }

    /** {@return les lectures du plus récent snapshot, par nom de source (client, ADR-204 D6)} */
    public java.util.Map<String, Float> receivedReadings() {
        return receivedReadings.named(readingNames());
    }

    /**
     * {@return l'état des joints de l'assembly (ADR-151 D8) : au serveur, le dernier que le natif a
     * rapporté ; au client, celui du plus récent snapshot reçu}
     */
    public AssemblyState.JointBits jointBits() {
        return level().isClientSide() ? receivedJoints : AssemblyState.JointBits.of(jointFlags);
    }

    /**
     * Retient l'état qu'une roue a rapporté (serveur, thread autoritatif, ADR-159 D9). Le tableau suit le
     * plus grand rang rapporté ; une roue hors de {@link AssemblyState.Wheels#MAX_WHEELS} est ignorée.
     *
     * @param wheel rang de la roue dans la definition
     * @param grounded elle touche le sol
     * @param spin vitesse de rotation, en rad/s
     * @param compression compression relative au modèle posé, en fraction du débattement
     * @param steer braquage, en radians
     * @param slipLong glissement longitudinal
     * @param slipLat glissement latéral, en radians
     * @param wear usure du pneu, de 0 à 1
     * @param material index du matériau touché
     * @param retraction position de son escamotage, de 0 à 1 (CAP-100)
     */
    void setWheelState(int wheel, boolean grounded, float spin, float compression, float steer, float slipLong,
            float slipLat, float wear, int material, float retraction) {
        AuthoritativeThread.require();
        if (wheel < 0 || wheel >= AssemblyState.Wheels.MAX_WHEELS) {
            return;
        }
        growWheels(wheel + 1);
        if (wheel >= wheelMaterial.length) {
            int known = wheelMaterial.length;
            wheelMaterial = Arrays.copyOf(wheelMaterial, wheel + 1);
            Arrays.fill(wheelMaterial, known, wheel + 1, dev.axion.physics.SimCommandStream.NO_MATERIAL);
        }
        wheelMaterial[wheel] = material;
        wheelCompression[wheel] = compression;
        wheelSpin[wheel] = spin;
        wheelSteer[wheel] = steer;
        wheelGround[wheel] = grounded;
        wheelSlipLong[wheel] = slipLong;
        wheelSlipLat[wheel] = slipLat;
        // ADR-176 D4 : tant que l'usure relue ou posée n'est pas partie au natif, un rapport ne la remplace pas.
        initWear();
        if (!wearPending) {
            wheelWear[wheel] = wear;
        }
        // CAP-100 : de même la position de son escamotage.
        initRetraction();
        if (!retractionPending) {
            wheelRetraction[wheel] = retraction;
        }
    }

    /** Agrandit les tableaux de l'état des roues à {@code count} roues au moins. */
    private void growWheels(int count) {
        if (count > wheelCompression.length) {
            wheelCompression = Arrays.copyOf(wheelCompression, count);
            wheelSpin = Arrays.copyOf(wheelSpin, count);
            wheelSteer = Arrays.copyOf(wheelSteer, count);
            wheelGround = Arrays.copyOf(wheelGround, count);
            wheelSlipLong = Arrays.copyOf(wheelSlipLong, count);
            wheelSlipLat = Arrays.copyOf(wheelSlipLat, count);
        }
        if (count > wheelWear.length) {
            wheelWear = Arrays.copyOf(wheelWear, count);
        }
        if (count > wheelRetraction.length) {
            wheelRetraction = Arrays.copyOf(wheelRetraction, count);
        }
    }

    /**
     * Donne à chaque roue escamotable la position que la sauvegarde gardait pour son nom, la première fois qu'on la lit, la
     * definition connue (CAP-100, CAP-38). Un véhicule relu endormi ne rapporte pas ses roues : leur état naît ici, pour que
     * les clients voient le train où il était. Une roue que la sauvegarde nomme et que la definition n'a plus est gardée à la
     * sauvegarde suivante (R-1710), et dite une fois (E-7012).
     */
    private void initRetraction() {
        List<String> names = wheelNodes();
        if (retractionInit || names.isEmpty()) {
            return;
        }
        retractionInit = true;
        if (savedRetractions.isEmpty()) {
            return;
        }
        List<dev.axion.definition.JointMotors.Link> links = retractLinks();
        growWheels(Math.min(names.size(), AssemblyState.Wheels.MAX_WHEELS));
        for (int rank = 0; rank < names.size() && rank < wheelRetraction.length; rank++) {
            Double saved = savedRetractions.get(names.get(rank));
            if (saved != null && rank < links.size() && links.get(rank) != null) {
                wheelRetraction[rank] = saved.floatValue();
                retractionPending = true;
            }
        }
        List<String> gone = savedRetractions.keySet().stream().filter(name -> !names.contains(name)).toList();
        if (!gone.isEmpty()) {
            LOGGER.warn("AXION : E-7012 assembly {} — escamotage gardé pour des roues que {} ne déclare plus : {}",
                    getUUID(), definitionId, gone);
        }
    }

    /**
     * {@return la position de l'escamotage d'une roue, de 0 (sortie) à 1 (rangée) (CAP-100) ; 0 sans rapport} Serveur
     * seulement.
     *
     * @param wheel le rang de la roue dans la definition
     */
    public float wheelRetraction(int wheel) {
        initRetraction();
        return wheel >= 0 && wheel < wheelRetraction.length ? wheelRetraction[wheel] : 0f;
    }

    /**
     * {@return la position de chaque roue à rendre au natif, une seule fois après une lecture ou un corps refait ;
     * {@code null} sinon}
     */
    float[] takeRetractionPush() {
        initRetraction();
        if (!retractionPending) {
            return null;
        }
        retractionPending = false;
        return Arrays.copyOf(wheelRetraction, wheelNodes().size());
    }

    /**
     * Donne à l'usure de chaque roue sa valeur de départ, la première fois qu'on la lit, la definition connue : celle que
     * la sauvegarde gardait pour son nom, 0 pour une roue nouvelle (ADR-176 D4, CAP-38). Une roue que la sauvegarde nomme
     * et que la definition n'a plus est gardée telle quelle à la sauvegarde suivante (R-1710), et dite une fois (E-7012).
     */
    private void initWear() {
        List<String> names = wheelNodes();
        if (wearInit || names.isEmpty()) {
            return;
        }
        wearInit = true;
        if (wheelWear.length < names.size()) {
            wheelWear = Arrays.copyOf(wheelWear, names.size());
        }
        for (int rank = 0; rank < names.size(); rank++) {
            Double saved = savedWheels.get(names.get(rank));
            if (saved != null) {
                wheelWear[rank] = saved.floatValue();
            }
        }
        if (!savedWheels.isEmpty()) {
            wearPending = true;
            List<String> gone = savedWheels.keySet().stream().filter(name -> !names.contains(name)).toList();
            if (!gone.isEmpty()) {
                LOGGER.warn("AXION : E-7012 assembly {} — usure gardée pour des roues que {} ne déclare plus : {}",
                        getUUID(), definitionId, gone);
            }
        }
    }

    /**
     * Pose l'usure du pneu d'une roue (ADR-176 D4) ; le natif la reçoit par {@code SET_WEAR}, sans que le véhicule soit
     * réveillé.
     *
     * @param wheel le rang de la roue dans la definition
     * @param value l'usure, de 0 à 1
     * @throws IllegalArgumentException si la roue n'existe pas, ou si l'usure n'est pas un nombre de 0 à 1
     */
    public void setWear(int wheel, double value) {
        AuthoritativeThread.require();
        initWear();
        if (wheel < 0 || wheel >= wheelNodes().size()) {
            throw new IllegalArgumentException("roue " + wheel + " : la definition en déclare " + wheelNodes().size());
        }
        if (!Double.isFinite(value) || value < 0.0 || value > 1.0) {
            throw new IllegalArgumentException("usure : un nombre de 0 à 1, et non " + value);
        }
        wheelWear[wheel] = (float) value;
        wearPending = true;
    }

    /**
     * Pose l'usure du pneu d'une roue nommée, ou de toutes (ADR-176 D4) ; l'action de contenu {@code set_wear} et l'API s'en
     * servent.
     *
     * @param wheel le node de la roue, {@code null} pour toutes
     * @param value l'usure, de 0 à 1
     * @throws IllegalArgumentException si la roue n'existe pas, ou si l'usure n'est pas de 0 à 1
     */
    public void setWearByName(String wheel, double value) {
        List<String> names = wheelNodes();
        if (wheel == null) {
            for (int rank = 0; rank < names.size(); rank++) {
                setWear(rank, value);
            }
            return;
        }
        int rank = names.indexOf(wheel);
        if (rank < 0) {
            throw new IllegalArgumentException("roue « " + wheel + " » : la definition déclare " + names);
        }
        setWear(rank, value);
    }

    /**
     * Fait suivre le mouillé du véhicule à la pluie qu'il reçoit (ADR-176 D5) : vers 1 en {@code riseSeconds} sous la pluie,
     * vers 0 en {@code drySeconds} sinon. La pluie est celle que la position reçoit — ciel visible, biome non froid —, pas
     * celle du monde : sous un toit, un véhicule sèche. L'orage compte comme la pluie. Serveur seulement.
     *
     * @param dt le temps écoulé depuis le dernier appel, en secondes
     * @param riseSeconds la durée pour devenir tout à fait mouillé
     * @param drySeconds la durée pour sécher tout à fait
     */
    void stepWetness(double dt, double riseSeconds, double drySeconds) {
        if (level().isClientSide()) {
            return;
        }
        boolean raining = level().isRainingAt(BlockPos.containing(getX(), getBoundingBox().maxY, getZ()));
        // ADR-214 D3 : la pluie et le mouillé que les zones d'un mod donnent ici, causes de plus que la pluie du ciel.
        dev.axion.physics.EnvironmentTable.Resolved here = environmentHere();
        double zoneRain = 0;
        double zoneWet = 0;
        if (here != null && !here.zones().isEmpty()) {
            dev.axion.api.physics.EnvironmentSample sample = here.sample(getX(), getY(), getZ(), -1);
            zoneRain = sample.rain();
            zoneWet = sample.wet();
        }
        double rain = Math.max(raining ? 1.0 : 0.0, zoneRain);
        double next = rain > 0 ? Math.min(1.0, wetness + rain * dt / riseSeconds)
                : Math.max(0.0, wetness - dt / drySeconds);
        next = Math.max(next, zoneWet);
        if (next != wetness) {
            wetness = next;
            wetPending = true;
        }
    }

    /** {@return le mouillé de la route sous le véhicule, de 0 (sec) à 1 (ADR-176 D5)} */
    public double wetness() {
        return wetness;
    }

    /** {@return vrai une seule fois, quand le mouillé que Java tient doit partir au natif ({@code SET_WET})} */
    boolean takeWetPush() {
        boolean push = wetPending;
        wetPending = false;
        return push;
    }

    /** {@return vrai une seule fois, quand l'usure que Java tient doit partir au natif ({@code SET_WEAR})} */
    boolean takeWearPush() {
        initWear();
        boolean push = wearPending;
        wearPending = false;
        return push;
    }

    /**
     * {@return l'identifiant du matériau que le natif a rapporté sous une roue (ADR-181), {@code null} en l'air, sans
     * rapport ou sur un sol sans matériau} Serveur seulement.
     *
     * @param wheel le rang de la roue dans la definition
     */
    public String wheelSurface(int wheel) {
        return wheel >= 0 && wheel < wheelMaterial.length && wheelGround[wheel]
                ? RuntimeAccess.get().physicsMaterialId(wheelMaterial[wheel]) : null;
    }

    /**
     * Retient qu'une roue est grippée ou non (CAP-124, R-1053), serveur, thread autoritatif.
     *
     * @param wheel le rang de la roue dans la definition
     * @param jammed la tôle qui la porte l'a grippée
     */
    void setWheelJammed(int wheel, boolean jammed) {
        AuthoritativeThread.require();
        if (wheel < 0 || wheel >= AssemblyState.Wheels.MAX_WHEELS) {
            return;
        }
        if (wheel >= wheelJammed.length) {
            wheelJammed = Arrays.copyOf(wheelJammed, wheel + 1);
        }
        wheelJammed[wheel] = jammed;
    }

    /**
     * {@return vrai si le natif a rapporté la roue grippée par la tôle qui la porte (CAP-124, R-1053) ; faux sans rapport}
     * Serveur seulement.
     *
     * @param wheel le rang de la roue dans la definition
     */
    public boolean wheelJammed(int wheel) {
        return wheel >= 0 && wheel < wheelJammed.length && wheelJammed[wheel];
    }

    /** {@return vrai si le natif a rapporté une roue au sol} */
    boolean wheelGrounded(int wheel) {
        return wheel >= 0 && wheel < wheelGround.length && wheelGround[wheel];
    }

    /**
     * {@return l'usure du pneu d'une roue, de 0 à 1, telle que le natif l'a rapportée (ADR-176 D4) ; 0 sans rapport}
     *
     * @param wheel le rang de la roue dans la definition
     */
    public float wheelWear(int wheel) {
        initWear();
        return wheel >= 0 && wheel < wheelWear.length ? wheelWear[wheel] : 0f;
    }

    /** {@return le nom de chaque propulseur de sa definition, dans son ordre ; vide sans (ADR-204 D2)} */
    public List<String> thrusterNames() {
        Definition definition = document();
        return definition == null ? List.of() : dev.axion.definition.Thrusters.names(definition.root());
    }

    /**
     * {@return la source qui commande chaque propulseur, {@code null} pour un propulseur que l'entrée du conducteur mène ;
     * vide sans propulseur (ADR-204 D2)}
     */
    private List<String> thrusterSources() {
        Definition definition = document();
        if (definition != thrustersOf) {
            thrustersOf = definition;
            thrusterSources = definition == null ? List.of() : dev.axion.definition.Thrusters.commands(definition.root());
        }
        return thrusterSources;
    }

    /** Les surfaces à incidence de la definition retenue, mises en cache avec elle (ADR-214 D4). */
    private List<String> surfaceNames = List.of();
    private List<String> surfaceSources = List.of();
    private Definition surfacesOf;

    /** Le dernier rapport du natif sur chaque surface à incidence, au rang de la definition (ADR-214 D4) ; vide sans. */
    private dev.axion.physics.SurfaceReport[] surfaceReports = new dev.axion.physics.SurfaceReport[0];

    /** {@return le nom de chaque surface à incidence, dans l'ordre de sa definition ; vide sans (ADR-214 D4)} */
    public List<String> surfaceNames() {
        cacheSurfaces();
        return surfaceNames;
    }

    private void cacheSurfaces() {
        Definition definition = document();
        if (definition != surfacesOf) {
            surfacesOf = definition;
            surfaceNames = definition == null ? List.of() : dev.axion.definition.Foils.names(definition.root());
            surfaceSources = definition == null ? List.of() : dev.axion.definition.Foils.commands(definition.root());
            surfaceReports = new dev.axion.physics.SurfaceReport[0];
        }
    }

    /**
     * {@return pour chaque surface à incidence, dans l'ordre de sa definition, sa commande et ses facteurs d'instance,
     * trois nombres à la suite ({@code SET_SURFACES}, ADR-214 D4) ; {@code null} sans surface} La commande d'une surface
     * liée à une source est lue par {@code sources} au début du tick et bornée à [−1, 1], 0 pour les autres ; une source
     * qui ne se lit pas, ou une valeur non finie, compte pour zéro. Les facteurs sont {@code surface.<n>.lift} et
     * {@code .drag} de {@code parameters}, 1 sans table. Le serveur et le client qui prédit la lisent de même.
     *
     * @param sources la lecture des sources de l'instant
     * @param parameters les paramètres de l'instance, ou {@code null}
     */
    public float[] surfaceEntries(java.util.function.ToDoubleFunction<String> sources,
            dev.axion.entity.AssemblyParameters parameters) {
        cacheSurfaces();
        if (surfaceNames.isEmpty()) {
            return null;
        }
        List<String> factors = new java.util.ArrayList<>(surfaceNames.size() * 2);
        for (String name : surfaceNames) {
            factors.add(dev.axion.api.assembly.Parameters.surfaceLift(name));
            factors.add(dev.axion.api.assembly.Parameters.surfaceDrag(name));
        }
        float[] tuned = parameters == null ? null : parameters.fields(factors);
        float[] entries = new float[surfaceNames.size() * 3];
        for (int rank = 0; rank < surfaceNames.size(); rank++) {
            String source = surfaceSources.get(rank);
            double value = 0.0;
            if (source != null) {
                try {
                    value = sources.applyAsDouble(source);
                } catch (IllegalArgumentException | IllegalStateException unreadable) {
                    value = 0.0;
                }
            }
            entries[rank * 3] = Double.isFinite(value) ? (float) Math.max(-1.0, Math.min(1.0, value)) : 0f;
            entries[rank * 3 + 1] = tuned == null || Float.isNaN(tuned[rank * 2]) ? 1f : tuned[rank * 2];
            entries[rank * 3 + 2] = tuned == null || Float.isNaN(tuned[rank * 2 + 1]) ? 1f : tuned[rank * 2 + 1];
        }
        return entries;
    }

    /**
     * Retient ce que le natif a rapporté d'une surface à incidence (serveur, thread autoritatif, ADR-214 D4).
     *
     * @param report le rapport
     */
    void setSurfaceState(dev.axion.physics.SurfaceReport report) {
        AuthoritativeThread.require();
        cacheSurfaces();
        int index = report.index();
        if (index < 0 || index >= surfaceNames.size()) {
            return;
        }
        if (index >= surfaceReports.length) {
            surfaceReports = java.util.Arrays.copyOf(surfaceReports, surfaceNames.size());
        }
        surfaceReports[index] = report;
    }

    /** {@return le dernier rapport du natif sur chaque surface à incidence, au rang de la definition ; un rang sans est nul} */
    public List<dev.axion.physics.SurfaceReport> surfaceReports() {
        return java.util.Collections.unmodifiableList(java.util.Arrays.asList(surfaceReports.clone()));
    }

    /** Les enveloppes plus légères que l'air de la definition retenue, mises en cache avec elle (ADR-214 D7). */
    private List<String> envelopeNames = List.of();
    private List<String> envelopeSources = List.of();
    private double[] envelopeVolumes = new double[0];
    private Definition envelopesOf;

    /** Le dernier rapport du natif sur chaque enveloppe, au rang de la definition (ADR-214 D7) ; vide sans. */
    private dev.axion.physics.EnvelopeReport[] envelopeReports = new dev.axion.physics.EnvelopeReport[0];

    /** {@return le nom de chaque enveloppe plus légère que l'air, dans l'ordre de sa definition ; vide sans (ADR-214 D7)} */
    public List<String> envelopeNames() {
        cacheEnvelopes();
        return envelopeNames;
    }

    private void cacheEnvelopes() {
        Definition definition = document();
        if (definition != envelopesOf) {
            envelopesOf = definition;
            envelopeNames = definition == null ? List.of() : dev.axion.definition.Envelopes.names(definition.root());
            envelopeSources = definition == null ? List.of()
                    : dev.axion.definition.Envelopes.commands(definition.root());
            envelopeVolumes = definition == null ? new double[0]
                    : dev.axion.definition.Envelopes.volumes(definition.root());
            envelopeReports = new dev.axion.physics.EnvelopeReport[0];
            envelopeTemperatures = new float[0];
        }
    }

    /**
     * {@return pour chaque enveloppe, dans l'ordre de sa definition, la commande de son brûleur et son volume effectif,
     * deux nombres à la suite ({@code SET_ENVELOPES}, ADR-214 D7) ; {@code null} sans enveloppe} La commande d'un air
     * chaud est lue par {@code sources} au début du tick et bornée à [0, 1], 0 pour un gaz porteur ; une source qui ne se
     * lit pas, ou une valeur non finie, compte pour zéro. Le volume est {@code envelope.<n>.volume} de
     * {@code parameters}, celui de la fiche sans table. Le serveur et le client qui prédit la lisent de même.
     *
     * @param sources la lecture des sources de l'instant
     * @param parameters les paramètres de l'instance, ou {@code null}
     */
    public float[] envelopeEntries(java.util.function.ToDoubleFunction<String> sources,
            dev.axion.entity.AssemblyParameters parameters) {
        cacheEnvelopes();
        if (envelopeNames.isEmpty()) {
            return null;
        }
        List<String> volumes = new java.util.ArrayList<>(envelopeNames.size());
        for (String name : envelopeNames) {
            volumes.add(dev.axion.api.assembly.Parameters.envelopeVolume(name));
        }
        float[] tuned = parameters == null ? null : parameters.fields(volumes);
        float[] entries = new float[envelopeNames.size() * 2];
        for (int rank = 0; rank < envelopeNames.size(); rank++) {
            String source = envelopeSources.get(rank);
            double value = 0.0;
            if (source != null) {
                try {
                    value = sources.applyAsDouble(source);
                } catch (IllegalArgumentException | IllegalStateException unreadable) {
                    value = 0.0;
                }
            }
            entries[rank * 2] = Double.isFinite(value) ? (float) Math.max(0.0, Math.min(1.0, value)) : 0f;
            entries[rank * 2 + 1] = tuned == null || Float.isNaN(tuned[rank])
                    ? (float) envelopeVolumes[rank] : tuned[rank];
        }
        return entries;
    }

    /**
     * {@return les entrées {@code SET_ENVELOPES} de la fiche : brûleurs éteints, volumes déclarés ; {@code null} sans
     * enveloppe} Le natif naît avec elles (ADR-214 D7).
     */
    public float[] envelopeRest() {
        cacheEnvelopes();
        if (envelopeNames.isEmpty()) {
            return null;
        }
        float[] rest = new float[envelopeNames.size() * 2];
        for (int rank = 0; rank < envelopeNames.size(); rank++) {
            rest[rank * 2 + 1] = (float) envelopeVolumes[rank];
        }
        return rest;
    }

    /**
     * Retient ce que le natif a rapporté d'une enveloppe (serveur, thread autoritatif, ADR-214 D7).
     *
     * @param report le rapport
     */
    void setEnvelopeState(dev.axion.physics.EnvelopeReport report) {
        AuthoritativeThread.require();
        cacheEnvelopes();
        int index = report.index();
        if (index < 0 || index >= envelopeNames.size()) {
            return;
        }
        if (index >= envelopeReports.length) {
            envelopeReports = java.util.Arrays.copyOf(envelopeReports, envelopeNames.size());
        }
        envelopeReports[index] = report;
        if (index >= envelopeTemperatures.length) {
            envelopeTemperatures = grownNaN(envelopeTemperatures, envelopeNames.size());
        }
        envelopeTemperatures[index] = report.temperature();
    }

    /** {@return le dernier rapport du natif sur chaque enveloppe, au rang de la definition ; un rang sans est nul} */
    public List<dev.axion.physics.EnvelopeReport> envelopeReports() {
        return java.util.Collections.unmodifiableList(java.util.Arrays.asList(envelopeReports.clone()));
    }

    /**
     * Le dernier rapport du natif sur la température du moteur (rang 0) et de chaque propulseur (rang {@code 1 + n}),
     * ADR-214 D6 ; un rang sans rapport est nul.
     */
    private dev.axion.physics.ThermalReport[] thermalReports = new dev.axion.physics.ThermalReport[0];

    /**
     * Les températures de {@link #thermalReports}, en K : ce que la sauvegarde lit (R-701, {@code tick()} et ses
     * redéfinitions n'atteignent pas {@code dev.axion.physics}). {@code NaN} sans rapport.
     */
    private float[] thermalTemperatures = new float[0];

    /** Les températures de {@link #envelopeReports}, en K, pour la même raison ; {@code NaN} sans rapport. */
    private float[] envelopeTemperatures = new float[0];

    /** La réduction de traînée que le natif a rapportée au dernier tick (ADR-214 D8), de 0 à 1 ; {@code NaN} sans rapport. */
    private float wakeReduction = Float.NaN;

    /**
     * Retient la réduction de traînée que le natif a rapportée (serveur, thread autoritatif, ADR-214 D8).
     *
     * @param reduction de 0 (hors de tout sillage) à 1
     */
    void setWakeReduction(float reduction) {
        AuthoritativeThread.require();
        wakeReduction = reduction;
    }

    /**
     * {@return la part de sa traînée que ce véhicule perd dans le sillage d'autres, de 0 à 1 ; {@code NaN} sans rapport
     * (ADR-214 D8)}
     */
    public float wakeReduction() {
        return wakeReduction;
    }

    /**
     * Les températures qu'une sauvegarde a gardées (ADR-214 D6, D7), par clé : {@code engine}, {@code thruster.<nom>},
     * {@code envelope.<nom>} ; elles partent une fois au natif ({@code SET_TEMPERATURES}), puis les rapports du natif les
     * remplacent.
     */
    private final Map<String, Double> savedTemperatures = new java.util.TreeMap<>();
    private boolean temperaturesPending;

    /** Les aspirations de la definition retenue, mises en cache avec elle (ADR-214 D9). */
    private List<dev.axion.definition.Intakes.Intake> intakeList = List.of();
    private Definition intakesOf;

    /** {@return les aspirations de ses propulseurs, dans l'ordre de la definition ; vide sans (ADR-214 D9)} */
    List<dev.axion.definition.Intakes.Intake> intakes() {
        Definition definition = document();
        if (definition != intakesOf) {
            intakesOf = definition;
            intakeList = definition == null ? List.of() : dev.axion.definition.Intakes.of(definition.root());
            if (intakeList.isEmpty()) {
                ingested = new float[0];
            }
        }
        return intakeList;
    }

    /** {@return le node de ce propulseur dans la definition, {@code ""} s'il n'en déclare pas (ADR-214 D9)} */
    String thrusterNode(int rank) {
        Definition definition = document();
        List<com.google.gson.JsonObject> thrusters = definition == null ? List.of()
                : dev.axion.definition.Thrusters.declared(definition.root());
        return rank >= 0 && rank < thrusters.size() && thrusters.get(rank).get("node") != null
                ? thrusters.get(rank).get("node").getAsString() : "";
    }

    /** {@return la vitesse du corps racine, en blocs par tick, comme la lit un mouvement d'entité (ADR-214 D9)} */
    net.minecraft.world.phys.Vec3 linearVelocityBlocksPerTick() {
        return new net.minecraft.world.phys.Vec3(linearVelocity[0] / 20.0, linearVelocity[1] / 20.0,
                linearVelocity[2] / 20.0);
    }

    /** Le nombre d'entités que chaque propulseur a avalées au dernier tick (serveur, ADR-214 D9). */
    private float[] ingested = new float[0];

    /**
     * Retient ce que chaque propulseur a avalé au dernier tick (serveur, thread autoritatif, ADR-214 D9).
     *
     * @param counts le nombre par propulseur, dans l'ordre de la definition
     */
    void setIngested(float[] counts) {
        AuthoritativeThread.require();
        ingested = counts.clone();
    }

    /** {@return le nombre d'entités que chaque propulseur a avalées au dernier tick ; vide sans aspiration (ADR-214 D9)} */
    public float[] ingestedCounts() {
        return ingested.clone();
    }

    /**
     * Retient ce que le natif a rapporté d'une température (serveur, thread autoritatif, ADR-214 D6).
     *
     * @param report le rapport
     */
    /** {@return {@code values} portée à {@code size}, les places neuves à {@code NaN} : pas de rapport} */
    private static float[] grownNaN(float[] values, int size) {
        float[] grown = java.util.Arrays.copyOf(values, size);
        java.util.Arrays.fill(grown, values.length, size, Float.NaN);
        return grown;
    }

    void setThermalState(dev.axion.physics.ThermalReport report) {
        AuthoritativeThread.require();
        int index = report.index();
        if (index < 0 || index >= dev.axion.render.Motion.MAX_THERMALS) {
            return;
        }
        if (thermalReports.length < dev.axion.render.Motion.MAX_THERMALS) {
            thermalReports = java.util.Arrays.copyOf(thermalReports, dev.axion.render.Motion.MAX_THERMALS);
        }
        thermalReports[index] = report;
        if (thermalTemperatures.length < dev.axion.render.Motion.MAX_THERMALS) {
            thermalTemperatures = grownNaN(thermalTemperatures, dev.axion.render.Motion.MAX_THERMALS);
        }
        thermalTemperatures[index] = report.temperature();
    }

    /**
     * {@return le dernier rapport du natif sur la température du moteur (rang 0) et de chaque propulseur (rang
     * {@code 1 + n}) ; un rang sans est nul (ADR-214 D6)}
     */
    public List<dev.axion.physics.ThermalReport> thermalReports() {
        return java.util.Collections.unmodifiableList(java.util.Arrays.asList(thermalReports.clone()));
    }

    /**
     * {@return la température du moteur au dernier rapport, en K ; {@code NaN} sans rapport ou sans {@code thermal}
     * (ADR-214 D6)}
     */
    public float engineTemperature() {
        return thermalReports.length > 0 && thermalReports[0] != null ? thermalReports[0].temperature() : Float.NaN;
    }

    /**
     * {@return les températures à garder, par clé ({@code engine}, {@code thruster.<nom>}, {@code envelope.<nom>}) : celles
     * que le natif a rapportées, et pour ce qu'il n'a pas rapporté, celles que la sauvegarde gardait déjà (ADR-214 D6,
     * D7)} Seul l'air chaud a une température à garder : celle d'un gaz porteur est celle de l'air.
     */
    Map<String, Double> temperaturesToSave() {
        Map<String, Double> kept = new java.util.TreeMap<>(savedTemperatures);
        Definition definition = document();
        if (definition == null) {
            return kept;
        }
        List<dev.axion.definition.Envelopes.Envelope> envelopes = dev.axion.definition.Envelopes.of(definition.root());
        for (int rank = 0; rank < envelopes.size() && rank < envelopeTemperatures.length; rank++) {
            if (envelopes.get(rank).hotAir() && !Float.isNaN(envelopeTemperatures[rank])) {
                kept.put("envelope." + envelopes.get(rank).name(), (double) envelopeTemperatures[rank]);
            }
        }
        for (dev.axion.definition.Thermals.Thermal thermal : dev.axion.definition.Thermals.of(definition.root())) {
            int slot = thermal.slot();
            if (slot < thermalTemperatures.length && !Float.isNaN(thermalTemperatures[slot])) {
                kept.put(thermal.key(), (double) thermalTemperatures[slot]);
            }
        }
        return kept;
    }

    /**
     * {@return les températures gardées à renvoyer au natif, une fois : d'abord celle de chaque enveloppe (0 pour un gaz
     * porteur), puis celle de chaque température déclarée (ADR-214 D6, D7) ; {@code null} s'il n'y a rien à renvoyer}
     */
    float[][] takeTemperaturePush() {
        if (!temperaturesPending) {
            return null;
        }
        Definition definition = document();
        if (definition == null) {
            return null;
        }
        temperaturesPending = false;
        List<dev.axion.definition.Envelopes.Envelope> envelopes = dev.axion.definition.Envelopes.of(definition.root());
        List<dev.axion.definition.Thermals.Thermal> thermals = dev.axion.definition.Thermals.of(definition.root());
        float[] hot = new float[envelopes.size()];
        float[] others = new float[thermals.size()];
        boolean any = false;
        for (int rank = 0; rank < hot.length; rank++) {
            Double saved = envelopes.get(rank).hotAir() ? savedTemperatures.get("envelope." + envelopes.get(rank).name())
                    : null;
            hot[rank] = saved == null ? 0f : saved.floatValue();
            any |= hot[rank] > 0f;
        }
        for (int rank = 0; rank < others.length; rank++) {
            Double saved = savedTemperatures.get(thermals.get(rank).key());
            others[rank] = saved == null ? 0f : saved.floatValue();
            any |= others[rank] > 0f;
        }
        return any ? new float[][] {hot, others} : null;
    }

    /** {@return vrai si sa definition lie au moins un propulseur à une source (ADR-204 D2)} */
    public boolean commandsThrusters() {
        return thrusterSources().stream().anyMatch(java.util.Objects::nonNull);
    }

    /**
     * {@return la commande de chaque propulseur que sa definition lie à une source, lue par {@code sources} au début du
     * tick, dans [-1, 1], 0 pour les autres ; {@code null} si aucun n'est lié à une source (ADR-204 D2)} Une source qui
     * ne se lit pas, ou une valeur non finie, compte pour zéro. Le serveur et le client qui prédit la lisent de même.
     *
     * @param sources la lecture des sources de l'instant
     */
    public float[] thrusterCommands(java.util.function.ToDoubleFunction<String> sources) {
        List<String> commanded = thrusterSources();
        if (commanded.stream().allMatch(java.util.Objects::isNull)) {
            return null;
        }
        float[] commands = new float[commanded.size()];
        for (int rank = 0; rank < commands.length; rank++) {
            String source = commanded.get(rank);
            if (source == null) {
                continue;
            }
            double value;
            try {
                value = sources.applyAsDouble(source);
            } catch (IllegalArgumentException | IllegalStateException unreadable) {
                value = 0.0;
            }
            commands[rank] = Double.isFinite(value) ? (float) Math.max(-1.0, Math.min(1.0, value)) : 0f;
        }
        return commands;
    }

    /**
     * Retient ce qu'un propulseur a fait au dernier sous-pas (serveur, thread autoritatif, ADR-204 D3) : sa poussée, et son
     * niveau, signé comme elle.
     *
     * @param index son rang dans la definition
     * @param thrust sa poussée, en newtons
     * @param level son niveau, {@code |poussée| / max_thrust}
     * @param rpm le régime de l'arbre qui le mène, en tr/min ; 0 pour un direct
     */
    void setThrusterState(int index, float thrust, float level, float rpm) {
        AuthoritativeThread.require();
        int count = thrusterNames().size();
        if (index < 0 || index >= count || !Float.isFinite(thrust) || !Float.isFinite(level)) {
            return;
        }
        initThrusters();
        thrusterThrust[index] = thrust;
        thrusterRpm[index] = rpm;
        thrusterLevels[index] = thrust < 0f ? -Math.abs(level) : Math.abs(level);
    }

    /**
     * {@return le niveau signé de chaque propulseur au dernier rapport, sa poussée sur sa poussée maximale (serveur,
     * ADR-204 D6)} Ce que l'état du véhicule réplique.
     */
    public float[] thrusterLevels() {
        initThrusters();
        return thrusterLevels.clone();
    }

    /** {@return la poussée de chaque propulseur au dernier rapport, en newtons, signée (serveur, ADR-204 D3)} */
    public float[] thrusterThrusts() {
        initThrusters();
        return thrusterThrust.clone();
    }

    /** {@return le régime de l'arbre de ses propulseurs au dernier rapport, en tr/min (serveur, A412) ; 0 sans arbre} */
    public float shaftRpm() {
        initThrusters();
        return dev.axion.physics.ThrusterReport.shaftRpm(thrusterRpm);
    }

    /**
     * Range une fois les niveaux de ses propulseurs selon la definition : ceux que la sauvegarde gardait pour leur nom
     * (ADR-204 D8, CAP-38), zéro pour un propulseur nouveau ; un nom que la definition n'a plus est oublié et dit au
     * journal.
     */
    private void initThrusters() {
        List<String> names = thrusterNames();
        if (thrustersInit && thrusterLevels.length == names.size()) {
            return;
        }
        if (document() == null) {
            return;
        }
        thrustersInit = true;
        thrusterLevels = new float[names.size()];
        thrusterThrust = new float[names.size()];
        thrusterRpm = new float[names.size()];
        if (savedThrusters.isEmpty()) {
            return;
        }
        boolean[] direct = dev.axion.definition.Thrusters.direct(document().root());
        double[] reverses = dev.axion.definition.Thrusters.reverses(document().root());
        for (int rank = 0; rank < names.size(); rank++) {
            Double saved = savedThrusters.get(names.get(rank));
            if (saved != null && direct[rank]) {
                double tracked = Math.max(-1.0, Math.min(1.0, saved));
                thrusterLevels[rank] = (float) (tracked < 0 ? tracked * reverses[rank] : tracked);
            }
        }
        List<String> gone = savedThrusters.keySet().stream().filter(name -> !names.contains(name)).toList();
        if (!gone.isEmpty()) {
            LOGGER.warn("AXION : assembly {} — niveau gardé pour des propulseurs que {} ne déclare plus, oublié : {}",
                    getUUID(), definitionId, gone);
        }
        thrustersPending = true;
        savedThrusters = Map.of();
    }

    /**
     * {@return le niveau suivi de chaque propulseur direct, tel que le natif le tient : son niveau signé, divisé par sa part
     * inverse en poussée inverse ; 0 pour un propulseur mené par l'arbre (ADR-204 D8)}
     */
    float[] trackedThrusterLevels() {
        initThrusters();
        Definition definition = document();
        float[] tracked = new float[thrusterLevels.length];
        if (definition == null) {
            return tracked;
        }
        boolean[] direct = dev.axion.definition.Thrusters.direct(definition.root());
        double[] reverses = dev.axion.definition.Thrusters.reverses(definition.root());
        for (int rank = 0; rank < tracked.length && rank < direct.length; rank++) {
            float level = thrusterLevels[rank];
            tracked[rank] = !direct[rank] ? 0f
                    : level >= 0f ? level : reverses[rank] > 0 ? (float) Math.max(-1.0, level / reverses[rank]) : 0f;
        }
        return tracked;
    }

    /** {@return vrai une seule fois, quand les niveaux que Java tient doivent partir au natif ({@code SET_THRUSTERS})} */
    boolean takeThrusterPush() {
        initThrusters();
        boolean push = thrustersPending;
        thrustersPending = false;
        return push;
    }

    /**
     * Retient l'état que le motopropulseur a rapporté (serveur, thread autoritatif, ADR-163 D1).
     *
     * @param report le rapport du natif
     */
    void setVehicleState(VehicleReport report) {
        AuthoritativeThread.require();
        vehicleReport = report;
        engineRunning = (report.flags() & VehicleReport.RUNNING) != 0;
        // ADR-176 D3 : le natif tient l'énergie ; ce que Java en sait vient de ses rapports. Tant que l'énergie relue
        // d'une sauvegarde n'est pas partie au natif, un rapport ne la remplace pas.
        if (energySpec().declared() && !energyPending) {
            initEnergy();
            for (int slot = 0; slot < stores.length; slot++) {
                stores[slot] = report.store(slot);
            }
            syncFuelMass();
        }
    }

    /** {@return ce que la definition déclare de réservoir et de batterie (ADR-176 D3)} */
    public dev.axion.definition.EnergySpec energySpec() {
        dev.axion.definition.HeldDefinition tenue = held();
        return tenue == null ? dev.axion.definition.EnergySpec.NONE : tenue.energy();
    }

    /**
     * Donne aux réserves leur contenu de départ, la première fois qu'on les lit : celui que la sauvegarde gardait, borné
     * aux capacités, ou le plein d'une assembly neuve (ADR-176 D3). L'énergie relue part au natif, qui naît plein.
     */
    private void initEnergy() {
        if (stores != null) {
            return;
        }
        dev.axion.definition.EnergySpec spec = energySpec();
        double[] initial = new double[dev.axion.definition.EnergySpec.MAX_STORES];
        for (int slot = 0; slot < initial.length; slot++) {
            initial[slot] = spec.capacity(slot);
        }
        if (savedEnergy != null) {
            // Par nom (ADR-182 D6) : une réserve nouvelle naît pleine ; celle que la definition n'a plus reste gardée.
            for (int slot = 0; slot < spec.stores().size(); slot++) {
                Double saved = savedEnergy.get(spec.stores().get(slot).name());
                if (saved != null) {
                    initial[slot] = Math.min(saved, spec.capacity(slot));
                }
            }
            energyPending = true;
            List<String> gone = savedEnergy.keySet().stream().filter(name -> spec.indexOf(name) < 0).toList();
            if (!gone.isEmpty() && !level().isClientSide()) {
                LOGGER.warn("AXION : E-7012 assembly {} — énergie gardée pour des réserves que {} ne déclare plus : {}",
                        getUUID(), definitionId, gone);
            }
        }
        stores = initial;
        syncFuelMass();
    }

    /** {@return le contenu à sauvegarder, par nom : les réserves de la definition, et celles qu'elle n'a plus} */
    private Map<String, Double> savedAmounts() {
        initEnergy();
        Map<String, Double> amounts = new java.util.TreeMap<>();
        if (savedEnergy != null) {
            amounts.putAll(savedEnergy);
        }
        dev.axion.definition.EnergySpec spec = energySpec();
        for (int slot = 0; slot < spec.stores().size(); slot++) {
            amounts.put(spec.stores().get(slot).name(), stores[slot]);
        }
        return amounts;
    }

    /** {@return le contenu de la réserve au rang {@code slot}, 0 sans réserve à ce rang} */
    private double stored(int slot) {
        initEnergy();
        return energySpec().capacity(slot) > 0f ? stores[slot] : 0.0;
    }

    /** {@return le contenu des 4 rangs, tel que {@code SET_ENERGY} le porte} */
    float[] energyAmounts() {
        initEnergy();
        float[] amounts = new float[stores.length];
        for (int slot = 0; slot < stores.length; slot++) {
            amounts[slot] = (float) stores[slot];
        }
        return amounts;
    }

    /** {@return le carburant restant, en litres ; 0 sans réservoir (ADR-176 D3)} */
    public double fuel() {
        return stored(energySpec().fuelStore());
    }

    /**
     * Verse du carburant dans le réservoir sans type que le moteur brûle (ADR-176 D3), jusqu'à sa capacité ; un réservoir
     * typé n'accepte rien sans type (ADR-182 D2). Le natif le reçoit par {@code SET_ENERGY}, sans que le véhicule soit
     * réveillé.
     *
     * @param litres ce qu'on verse, de 0 ou plus
     * @return ce qui est entré dans le réservoir, en litres
     * @throws IllegalArgumentException si {@code litres} est négatif ou n'est pas fini
     */
    public double refuel(double litres) {
        AuthoritativeThread.require();
        if (!Double.isFinite(litres) || litres < 0.0) {
            throw new IllegalArgumentException("litres : un nombre fini, 0 ou plus, et non " + litres);
        }
        dev.axion.definition.EnergySpec spec = energySpec();
        if (!(spec.fuelCapacity() > 0f)) {
            return 0.0;
        }
        return fillStore(spec.fuelStore(), null, litres);
    }

    /**
     * Verse une quantité d'un type dans la réserve au rang {@code slot} (ADR-182 D2) : rien pour un autre type, jamais
     * plus que sa place ni que son débit sur le tick du jeu.
     *
     * @param slot le rang de la réserve
     * @param carrier le type versé, ou {@code null}
     * @param amount ce qu'on verse, de 0 ou plus, dans l'unité de la réserve
     * @return ce qui est entré
     * @throws IllegalArgumentException si {@code amount} est négatif ou n'est pas fini
     */
    public double fillStore(int slot, String carrier, double amount) {
        AuthoritativeThread.require();
        if (!Double.isFinite(amount) || amount < 0.0) {
            throw new IllegalArgumentException("quantité : un nombre fini, 0 ou plus, et non " + amount);
        }
        dev.axion.definition.EnergySpec spec = energySpec();
        if (!(spec.capacity(slot) > 0f) || !spec.stores().get(slot).accepts(carrier)) {
            return 0.0;
        }
        initEnergy();
        double accepted = Math.min(amount, spec.capacity(slot) - stores[slot]);
        float rate = spec.stores().get(slot).maxFillRate();
        if (rate > 0f) {
            long tick = level().getGameTime();
            if (tick != fillTick) {
                java.util.Arrays.fill(filled, 0.0);
                fillTick = tick;
            }
            accepted = Math.min(accepted, rate * dev.axion.net.ServerClock.TICK_MILLIS / 1000.0 - filled[slot]);
        }
        if (!(accepted > 0.0)) {
            return 0.0;
        }
        filled[slot] += accepted;
        stores[slot] += accepted;
        energyPending = true;
        syncFuelMass();
        return accepted;
    }

    /**
     * Verse dans la réserve nommée, ou, sans nom, dans la première de la definition qui accepte ce type et où quelque
     * chose entre (ADR-182 D2).
     *
     * @param store le nom de la réserve, ou {@code null}
     * @param carrier le type versé, ou {@code null}
     * @param amount ce qu'on verse
     * @return ce qui est entré
     */
    public double fillAny(String store, String carrier, double amount) {
        dev.axion.definition.EnergySpec spec = energySpec();
        if (store != null) {
            int slot = spec.indexOf(store);
            return slot < 0 ? 0.0 : fillStore(slot, carrier, amount);
        }
        for (int slot = 0; slot < spec.stores().size(); slot++) {
            double entered = fillStore(slot, carrier, amount);
            if (entered > 0.0) {
                return entered;
            }
        }
        return 0.0;
    }

    /**
     * Pose le contenu de la réserve au rang {@code slot}, ramené à sa capacité ; sans réserve à ce rang, rien.
     *
     * @param slot le rang de la réserve
     * @param amount le contenu, de 0 ou plus
     * @throws IllegalArgumentException si {@code amount} est négatif ou n'est pas fini
     */
    public void setStore(int slot, double amount) {
        AuthoritativeThread.require();
        if (!Double.isFinite(amount) || amount < 0.0) {
            throw new IllegalArgumentException("contenu : un nombre fini, 0 ou plus, et non " + amount);
        }
        dev.axion.definition.EnergySpec spec = energySpec();
        if (!(spec.capacity(slot) > 0f)) {
            return;
        }
        initEnergy();
        stores[slot] = Math.min(spec.capacity(slot), amount);
        energyPending = true;
        syncFuelMass();
    }

    /** {@return le contenu de la réserve au rang {@code slot}, dans son unité ; 0 sans réserve à ce rang} */
    public double storeAmount(int slot) {
        return stored(slot);
    }

    /**
     * Pose la charge de la batterie (ADR-176 D3), ramenée à sa capacité ; sans batterie, rien.
     *
     * @param charge la charge, de 0 ou plus
     * @throws IllegalArgumentException si {@code charge} est négative ou n'est pas finie
     */
    public void setBattery(double charge) {
        AuthoritativeThread.require();
        if (!Double.isFinite(charge) || charge < 0.0) {
            throw new IllegalArgumentException("charge : un nombre fini, 0 ou plus, et non " + charge);
        }
        setStore(energySpec().batteryStore(), charge);
    }

    /** {@return la charge de la batterie ; 0 sans batterie (ADR-176 D3)} */
    public double battery() {
        return stored(energySpec().batteryStore());
    }

    /**
     * {@return vrai une seule fois, quand l'énergie relue d'une sauvegarde — ou celle que Java tient d'une assembly dont
     * le corps natif a été recréé — doit partir au natif} Il la reçoit par {@code SET_ENERGY}, avant son premier pas.
     */
    boolean takeEnergyPush() {
        if (!energySpec().declared()) {
            return false;
        }
        initEnergy();
        boolean push = energyPending;
        energyPending = false;
        return push;
    }

    /**
     * La masse du carburant que le réservoir porte, posée comme la cause {@code axion:energy} du paramètre {@code mass}
     * (ADR-176 D2, D3) : au cran de 1/255 de la capacité, la masse de la definition étant la masse à sec.
     */
    private void syncFuelMass() {
        dev.axion.definition.EnergySpec spec = energySpec();
        if (parameters == null || level().isClientSide() || stores == null || !spec.massDeclared()) {
            return;
        }
        parameters.engineCause(dev.axion.definition.EnergySpec.MASS_CAUSE, dev.axion.api.assembly.Parameters.MASS,
                spec.mass(stores));
    }

    /**
     * {@return l'état du véhicule pour les snapshots (serveur, ADR-163 D1)} Le motopropulseur vient du natif ;
     * l'accélérateur, le frein et le frein à main, de l'entrée du siège {@code driver}. Sans conducteur, le frein de
     * stationnement est serré, comme le natif le suppose (ADR-159 D8, Q3).
     */
    private AssemblyState.Vehicle vehicleState() {
        return vehicleState(driverInput());
    }

    /** {@return le même état, à cette entrée du conducteur ; {@code null} sans siège qui conduise} */
    private AssemblyState.Vehicle vehicleState(DriverInput driver) {
        return powertrainState(driver).held(heldByTerrain);
    }

    private AssemblyState.Vehicle powertrainState(DriverInput driver) {
        dev.axion.definition.EnergySpec energy = energySpec();
        if (vehicleReport == null && !energy.declared() && thrusterNames().isEmpty()) {
            return AssemblyState.Vehicle.NONE;
        }
        // Les réserves que Java tient : celles du dernier rapport, ou ce qu'un plein y a posé depuis, endormi compris.
        float[] ratios = new float[dev.axion.definition.EnergySpec.MAX_STORES];
        for (int slot = 0; slot < ratios.length; slot++) {
            ratios[slot] = dev.axion.net.PredictedStates.ratio((float) storeAmount(slot), energy.capacity(slot));
        }
        if (vehicleReport == null) {
            // Jamais éveillé depuis sa création ou sa lecture : garé, son énergie connue.
            return AssemblyState.Vehicle.of(0f, 0f, 0, 0, 0f, 0f, 0f, 1f, ratios, (float) wetness,
                    dev.axion.net.MotorStates.NONE, thrusterLevels());
        }
        DriverInput held = driver == null ? DriverInput.ABSENT : driver;
        VehicleInput input = held.input();
        return AssemblyState.Vehicle.of(vehicleReport.rpm(), vehicleReport.load(), vehicleReport.gear(),
                vehicleReport.flags(), input.throttle(), input.brake(), vehicleReport.steer(),
                held.present() ? input.handbrake() : 1f, ratios, (float) wetness, vehicleReport.motors(),
                thrusterLevels(), input.pitch(), input.roll(), input.yaw(), shaftRpm());
    }

    /** Le serveur retient cette assembly devant un terrain pas encore prêt (R-649). */
    private boolean heldByTerrain;

    /**
     * {@return vrai si le serveur retient cette assembly devant un terrain pas encore prêt (R-649, ADR-240 D10)} Au client, ce que
     * le dernier état reçu en dit.
     */
    public boolean heldByTerrain() {
        return level().isClientSide() ? (receivedVehicle.flags() & AssemblyState.Vehicle.HELD) != 0 : heldByTerrain;
    }

    /** Dit qu'elle est retenue ou relâchée (serveur). */
    void setHeldByTerrain(boolean held) {
        heldByTerrain = held;
    }

    /**
     * {@return le mouillé que le serveur a envoyé, de 0 à 1 (client, ADR-176 D5)} Le client ne lit pas la pluie : le natif
     * prédit le reçoit, au cran du serveur.
     */
    public float receivedWet() {
        return receivedVehicle.wet();
    }

    private AssemblyState.Wheels wheelStates() {
        initRetraction();
        return wheelCompression.length == 0
                ? AssemblyState.Wheels.NONE
                : AssemblyState.Wheels.of(wheelCompression, wheelSpin, wheelSteer, wheelGround, wheelWear,
                        wheelRetraction);
    }

    /** {@return l'état des pistes lissées de l'assembly (client, thread de rendu, ADR-163 D3)} */
    public ProceduralTracks.State trackState() {
        return trackState;
    }

    /** {@return l'angle accumulé de chaque roue pour le rendu (client, thread de rendu, ADR-159 D9)} */
    public ProceduralTracks.Spin wheelSpin() {
        return wheelVisualSpin;
    }

    /** {@return l'animation de l'assembly (serveur, C-37)} */
    public AssemblyAnimation animation() {
        return animation;
    }

    /**
     * {@return l'état d'animation de l'assembly (ADR-155) : au serveur, celui de son animation ; au client,
     * celui du plus récent snapshot reçu}
     */
    public AnimationLayers animationState() {
        return level().isClientSide() ? receivedAnimation : animation.state();
    }

    /** Pose l'orientation autoritaire du corps (serveur, fin de tick, boucle C-40). */
    void setBodyRotation(float x, float y, float z, float w) {
        bodyRotation.set(x, y, z, w);
    }

    /** {@return l'orientation autoritaire du corps, copie} */
    Quaternionf bodyRotation() {
        return new Quaternionf(bodyRotation);
    }

    /**
     * {@return l'orientation du corps racine, copie} Au serveur, l'orientation autoritaire ; au client, celle que son
     * dernier tick a prise de l'interpolation.
     */
    public Quaternionf orientation() {
        return new Quaternionf(level().isClientSide() ? rotation : bodyRotation);
    }

    /** {@return vrai dès que le natif a rapporté son état depuis sa création ou sa lecture : ses corps existent} */
    boolean simulated() {
        return simulated;
    }

    /**
     * Son corps natif va partir sans qu'elle quitte le monde — fin de suivi, ou reliure (ADR-153 D3) : ce que ce corps
     * tenait passe dans son NBT, et le suivant en part, endormi comme à un chargement (D4). Parti avant son premier
     * rapport, il n'a rien changé : ce que le NBT garde sert à nouveau.
     */
    void keepStateForNextBody() {
        if (inert) {
            return;
        }
        if (simulated) {
            persistedState().write(stored);
            PersistedState.putEngineRunning(stored, engineRunning);
        }
        savedState = PersistedState.read(stored).orElse(null);
        if (savedState != null) {
            loadedFromSave = true;
        }
    }

    /**
     * Le monde cesse de la suivre, et son corps natif va partir avec son champ et l'état de ses parts : ils passent dans son NBT, tels
     * que le natif les a encore (ADR-241 D15, R-2284). Un tronçon qui se décharge perd ses entités <em>avant</em> que Minecraft les
     * écrive : sans cela, la sauvegarde rendrait la tôle de la fois d'avant. Suivie de nouveau sans avoir été déchargée, elle les
     * rend au corps suivant. Une reliure ne passe pas par ici : {@link #rebind} vient de tout relire, par les noms neufs.
     */
    void keepFieldForNextBody() {
        if (inert || !simulated) {
            return;
        }
        saveField();
        fieldRestorePending = FieldSaves.pending(stored);
    }

    /**
     * Écrit dans le NBT le champ de déformation et l'état de dommage par nom de part, lus au natif, et les sièges qu'une étape a
     * condamnés, par nom (ADR-241). Le corps absent, le NBT garde le champ qu'il portait.
     */
    private void saveField() {
        if (simulated && !level().isClientSide()) {
            FieldSaves.save(this, stored);
        }
        Seating seating = seating();
        if (seating != null) {
            List<String> names = seating.seats().stream().map(Seating.Seat::name).toList();
            List<String> off = new ArrayList<>();
            for (int seat = disabledSeats.nextSetBit(0); seat >= 0; seat = disabledSeats.nextSetBit(seat + 1)) {
                if (seat < names.size()) {
                    off.add(names.get(seat));
                }
            }
            AssemblyTags.putSeatsOff(stored, off, names);
        }
    }

    /** Son corps natif est retiré (fin de suivi) : jusqu'à son prochain état, ses corps n'existent plus. */
    void forgetSimulation() {
        simulated = false;
        imposedVelocity.forgetEngine();
        // Le prochain corps natif naît dynamique : le gel lui est redit.
        frozenPending = frozen;
        // Le prochain corps natif naît plein : l'énergie que Java tient lui est rendue.
        if (stores != null && energySpec().declared()) {
            energyPending = true;
        }
        // De même l'usure des pneus : le corps neuf naît avec des pneus neufs.
        if (wearInit) {
            wearPending = true;
        }
        // CAP-100 : et ses roues escamotables : le corps neuf naît roues sorties.
        if (retractionInit) {
            for (float position : wheelRetraction) {
                retractionPending |= position > 0f;
            }
        }
        // Et le mouillé : le corps neuf naît sec.
        if (wetness > 0.0) {
            wetPending = true;
        }
        // ADR-204 D8 : et ses propulseurs, éteints.
        if (thrustersInit) {
            thrustersPending = true;
        }
    }

    /**
     * {@return la vitesse monde du corps racine au dernier état, en m/s ({@code angular} : de rotation, en rad/s) ;
     * nulle avant le premier état, endormie ou suspendue}
     */
    Vec3 currentVelocity(boolean angular) {
        if (!simulated || sleeping || suspendedBody) {
            return Vec3.ZERO;
        }
        float[] v = angular ? angularVelocity : linearVelocity;
        return new Vec3(v[0], v[1], v[2]);
    }

    /**
     * Garde une impulsion pour le prochain pas (CAP-11) : le point du monde est ramené au repère du corps racine, tel
     * que le dernier état l'a posé. Suspendue (ADR-153), l'assembly ne la reçoit pas : le natif la réveillerait avec
     * cette seule vitesse, et celle qu'il gèle serait perdue.
     */
    void addImpulse(Vec3 impulse, Vec3 worldPoint) {
        addImpulse(SimCommandStream.ROOT_BODY, impulse, worldPoint);
    }

    /**
     * Garde une impulsion pour le corps de rang {@code body} au prochain pas (ADR-204 D7) : le point du monde est ramené
     * au repère de ce corps, tel que le dernier état l'a posé ; sans état connu de ce corps, elle se perd.
     */
    void addImpulse(int body, Vec3 impulse, Vec3 worldPoint) {
        if (suspendedBody) {
            return;
        }
        float[] local = worldPoint == null ? null : onBody(body, worldPoint);
        if (worldPoint != null && local == null) {
            return;
        }
        impulses.add(new Push(body, false, new float[] {(float) impulse.x, (float) impulse.y, (float) impulse.z},
                local));
    }

    /**
     * {@return les noms des corps de {@code bodies} de la definition, rang par rang ; {@code null} pour un corps sans nom}
     * Vide sans definition ou sans {@code bodies}.
     */
    public List<String> declaredBodyNames() {
        Definition definition = document();
        if (definition == null || !(definition.root().get("bodies") instanceof com.google.gson.JsonArray bodies)) {
            return List.of();
        }
        List<String> names = new ArrayList<>(bodies.size());
        for (com.google.gson.JsonElement body : bodies) {
            names.add(body instanceof com.google.gson.JsonObject object
                    && object.get("name") instanceof com.google.gson.JsonPrimitive name ? name.getAsString() : null);
        }
        return java.util.Collections.unmodifiableList(names);
    }

    /**
     * {@return le rang d'un corps nommé dans {@code bodies}, {@link SimCommandStream#ROOT_BODY} pour {@code null}}
     *
     * @param name son nom, ou {@code null} pour le corps racine
     * @throws IllegalArgumentException si la definition ne le déclare pas ; le message cite les noms admis
     */
    int bodyRank(String name) {
        if (name == null) {
            return SimCommandStream.ROOT_BODY;
        }
        int rank = declaredBodyNames().indexOf(name);
        if (rank < 0) {
            throw new IllegalArgumentException("corps « " + name + " » inconnu de " + definitionId() + " ; ses corps : "
                    + String.join(", ", declaredBodyNames().stream().filter(java.util.Objects::nonNull).toList()));
        }
        return rank;
    }

    /**
     * {@return un point du monde au repère du corps de rang {@code body}, tel que le dernier état l'a posé ; {@code null}
     * si ce corps n'a pas encore d'état}
     */
    private float[] onBody(int body, Vec3 worldPoint) {
        if (body == SimCommandStream.ROOT_BODY || body == 0) {
            return onRoot(worldPoint);
        }
        Definition definition = document();
        int[] nodes = definition == null ? new int[0]
                : dev.axion.render.Motion.bodyNodes(definition.root(), heldNodeNames());
        BodyPose pose = body < nodes.length && nodes[body] >= 0 ? secondaryBody(nodes[body]) : null;
        if (pose == null) {
            return null;
        }
        Vector3f point = new Quaternionf(pose.rotation()).conjugate().transform(new Vector3f(
                (float) (worldPoint.x - pose.x()), (float) (worldPoint.y - pose.y()), (float) (worldPoint.z - pose.z())));
        return new float[] {point.x, point.y, point.z};
    }

    /** Un point du monde au repère du corps racine, tel que le dernier état l'a posé. */
    private float[] onRoot(Vec3 worldPoint) {
        Vector3f point = new Quaternionf(bodyRotation).conjugate().transform(new Vector3f(
                (float) (worldPoint.x - getX()), (float) (worldPoint.y - getY()), (float) (worldPoint.z - getZ())));
        return new float[] {point.x, point.y, point.z};
    }

    /**
     * Une impulsion, une force ou un couple demandés pour le prochain pas (ADR-183 D1, ADR-204 D7).
     *
     * @param body le rang du corps dans {@code bodies}, {@link SimCommandStream#ROOT_BODY} pour le corps racine
     * @param torque vrai pour un couple
     * @param vector le vecteur, en N·s, N ou N·m, repère monde
     * @param local le point au repère de ce corps, ou {@code null} : au centre de masse
     */
    record Push(int body, boolean torque, float[] vector, float[] local) {}

    /**
     * Un déplacement à envoyer au natif (ADR-183 D2).
     *
     * @param position la position d'arrivée du corps racine
     * @param rotation son orientation d'arrivée {@code (x, y, z, w)}
     * @param reset vrai pour arriver arrêtée
     */
    record Move(double[] position, float[] rotation, boolean reset) {}

    /**
     * Téléporte l'assembly (serveur, ADR-183 D2) : son ensemble arrive d'un même mouvement rigide au prochain pas. La
     * pose et les corps de chaque membre sont déjà posés ici, pour ceux que le moteur ne simule pas encore (leur
     * création native s'étale sous budget, R-1730) ; le natif reçoit le déplacement de chacun, identique, que ses
     * attaches natives rendent sans effet au second. Les ancres aux blocs de l'ensemble sont défaites, ce que ses membres
     * portaient reste, et les chunks d'arrivée se chargent.
     *
     * @param position la position d'arrivée du corps racine
     * @param orientation son orientation d'arrivée
     * @param reset vrai pour arriver arrêtée
     */
    void teleportAssembly(Vec3 position, Quaternionf orientation, boolean reset) {
        AuthoritativeThread.require();
        Quaternionf arrival = new Quaternionf(orientation).normalize();
        Quaternionf turn = new Quaternionf(arrival).mul(new Quaternionf(bodyRotation).conjugate());
        Vec3 from = position();
        List<AxionEntity> followers = new ArrayList<>();
        AttachmentRuntime attachments = AttachmentRuntime.current();
        if (attachments != null && level() instanceof net.minecraft.server.level.ServerLevel server) {
            attachments.detachAnchors(this);
            for (java.util.UUID member : attachments.ensemble(this)) {
                if (!member.equals(getUUID()) && server.getEntity(member) instanceof AxionEntity other) {
                    followers.add(other);
                }
            }
        }
        for (AxionEntity other : followers) {
            Vector3f offset = turn.transform(new Vector3f(
                    (float) (other.getX() - from.x), (float) (other.getY() - from.y), (float) (other.getZ() - from.z)));
            other.arrive(position.add(offset.x, offset.y, offset.z), new Quaternionf(turn).mul(other.bodyRotation),
                    turn, reset);
        }
        arrive(position, arrival, turn, reset);
    }

    /**
     * La téléportation de Minecraft, que des commandes et d'autres mods appellent : comme {@link #teleportAssembly},
     * arrêtée, dans son orientation. Sans elle, le moteur ramènerait l'entité à sa place au pas suivant.
     */
    @Override
    public void teleportTo(double x, double y, double z) {
        if (level().isClientSide()) {
            super.teleportTo(x, y, z);
            return;
        }
        teleportAssembly(new Vec3(x, y, z), orientation(), true);
    }

    /**
     * La téléportation de {@code /tp} : dans son monde, comme {@link #teleportAssembly}, arrêtée. Un lacet autre que le
     * sien — celui que {@code /tp} rend sans rotation — la pose droite et tournée vers lui. Vers un autre monde,
     * Minecraft la recopie.
     */
    @Override
    public boolean teleportTo(net.minecraft.server.level.ServerLevel target, double x, double y, double z,
            java.util.Set<net.minecraft.world.entity.RelativeMovement> relative, float yaw, float pitch) {
        if (target != level()) {
            return super.teleportTo(target, x, y, z, relative, yaw, pitch);
        }
        boolean turned = Math.abs(net.minecraft.util.Mth.wrapDegrees(yaw - getYRot())) > 0.01f;
        teleportAssembly(new Vec3(x, y, z), turned ? upright(yaw) : orientation(), true);
        return true;
    }

    /**
     * {@return l'orientation droite d'une assembly tournée vers un lacet de Minecraft} L'avant d'une assembly est son -Z
     * (6.5) : un demi-tour de plus que le lacet.
     */
    static Quaternionf upright(float yaw) {
        return new Quaternionf().rotationY((float) (Math.PI - Math.toRadians(yaw)));
    }

    /**
     * Pose cette assembly à son arrivée, ses autres corps et ses vitesses tournés de {@code turn}, et garde le
     * déplacement que le natif recevra au prochain pas.
     */
    private void arrive(Vec3 position, Quaternionf arrival, Quaternionf turn, boolean reset) {
        List<BodyPose> moved = new ArrayList<>(secondaryBodies.size());
        for (BodyPose body : secondaryBodies) {
            Vector3f offset = turn.transform(new Vector3f(
                    (float) (body.x() - getX()), (float) (body.y() - getY()), (float) (body.z() - getZ())));
            moved.add(new BodyPose(body.node(), position.x + offset.x, position.y + offset.y, position.z + offset.z,
                    new Quaternionf(turn).mul(body.rotation()), turned(turn, body.linear(), reset),
                    turned(turn, body.angular(), reset)));
        }
        secondaryBodies = List.copyOf(moved);
        System.arraycopy(turned(turn, linearVelocity, reset), 0, linearVelocity, 0, 3);
        System.arraycopy(turned(turn, angularVelocity, reset), 0, angularVelocity, 0, 3);
        bodyRotation.set(arrival);
        if (level() instanceof net.minecraft.server.level.ServerLevel server) {
            net.minecraft.world.level.ChunkPos at =
                    new net.minecraft.world.level.ChunkPos(net.minecraft.core.BlockPos.containing(position));
            server.getChunkSource().addRegionTicket(net.minecraft.server.level.TicketType.POST_TELEPORT, at, 2,
                    getId());
            // Chargé avant le saut, comme pour /tp : sinon elle quitte le suivi un instant, et ses passagers descendent.
            server.getChunk(at.x, at.z);
        }
        setPos(position);
        bringPassengers();
        releaseCarried();
        pendingMove = new Move(new double[] {position.x, position.y, position.z},
                new float[] {arrival.x, arrival.y, arrival.z, arrival.w}, reset);
    }

    /**
     * Fait suivre ses passagers aussitôt, à leurs sièges, comme le fait la téléportation de Minecraft : restés au départ,
     * ils tiendraient chargé le départ et non l'arrivée, qui se déchargerait avec elle.
     */
    private void bringPassengers() {
        for (Entity passenger : getIndirectPassengers()) {
            Entity seat = passenger.getVehicle();
            if (seat != null) {
                seat.positionRider(passenger);
            }
            // Un joueur factice (FakePlayer d'un mod) n'est pas un joueur de ce monde : les chunks ne le suivent pas, et le
            // leur faire relire lève une exception ou l'inscrit pour toujours comme observateur (T-1205).
            if (passenger instanceof ServerPlayer player && player.serverLevel().players().contains(player)) {
                player.serverLevel().getChunkSource().move(player);
            }
        }
    }

    /** Le compte de ticks de l'entité à la dernière pose reçue du natif ; {@code -1} avant la première. */
    private int ticksAtLastPose = -1;

    /**
     * Une pose du natif vient d'être appliquée (serveur) : si Minecraft n'a pas fait le tick de cette entité depuis la
     * précédente, ses passagers sont posés ici (R-649, ADR-212). Le corps avance dans tout chunk complet, mais Minecraft ne
     * fait le tick d'une entité que là où les chunks autour sont complets aussi, et lui seul emmène les passagers : sans ce
     * repli, un joueur resterait au bord de la zone qui tourne, qui se tient autour de lui et n'avancerait donc plus.
     */
    void carryPassengersWithoutTick() {
        boolean ticked = tickCount != ticksAtLastPose;
        ticksAtLastPose = tickCount;
        if (!ticked && isVehicle()) {
            bringPassengers();
            EntityMetrics.GLOBAL.carriedWithoutTick();
        }
    }

    private static float[] turned(Quaternionf turn, float[] velocity, boolean reset) {
        if (reset) {
            return new float[3];
        }
        Vector3f v = turn.transform(new Vector3f(velocity[0], velocity[1], velocity[2]));
        return new float[] {v.x, v.y, v.z};
    }

    /** Oublie les poses gardées pour porter, et les supports posés sur elle : un saut de pose ne les emporte pas. */
    void releaseCarried() {
        carryHistory.clear();
        for (net.minecraft.world.entity.Entity carried : CarrySupports.carriedBy(this)) {
            CarrySupports.clear(carried);
        }
    }

    /** {@return le déplacement qu'une téléportation attend, et l'oublie ; {@code null} sans} */
    Move takeMove() {
        Move taken = pendingMove;
        pendingMove = null;
        return taken;
    }

    /** {@return vrai si l'assembly est figée (serveur, ADR-183 D3)} */
    boolean isFrozen() {
        return frozen;
    }

    /**
     * Fige l'assembly par la cause de l'API, ou retire cette cause (serveur, ADR-183 D3) : elle ne repart que si aucune
     * autre cause ne la tient.
     *
     * @param value vrai pour la figer
     */
    void setFrozen(boolean value) {
        if (value) {
            addFreezeCause(dev.axion.entity.FreezeCauses.API);
        } else {
            removeFreezeCause(dev.axion.entity.FreezeCauses.API);
        }
    }

    /**
     * Ajoute une cause de gel (serveur, ADR-183, question K).
     *
     * @param cause {@code espace:chemin}
     * @return vrai si elle n'y était pas
     * @throws IllegalArgumentException si la cause est mal formée
     * @throws IllegalStateException si seize causes tiennent déjà l'assembly
     */
    boolean addFreezeCause(String cause) {
        AuthoritativeThread.require();
        boolean added = freezeCauses.add(cause);
        settleFrozen();
        return added;
    }

    /**
     * Retire une cause de gel (serveur, ADR-183, question K) : l'assembly repart si c'était la dernière.
     *
     * @param cause la cause
     * @return vrai si elle était tenue
     */
    boolean removeFreezeCause(String cause) {
        AuthoritativeThread.require();
        boolean removed = freezeCauses.remove(cause);
        settleFrozen();
        return removed;
    }

    /** {@return les causes du gel, dans l'ordre de leur pose ; vide si l'assembly est libre} */
    java.util.List<String> freezeCauses() {
        return freezeCauses.list();
    }

    /** Fige ou libère l'assembly selon que des causes tiennent : le natif le reçoit au prochain pas. */
    private void settleFrozen() {
        boolean value = freezeCauses.frozen();
        if (frozen == value) {
            return;
        }
        frozen = value;
        frozenPending = true;
        pendingDrive = null;
        java.util.Arrays.fill(linearVelocity, 0f);
        java.util.Arrays.fill(angularVelocity, 0f);
        secondaryBodies = secondaryBodies.stream().map(body -> new BodyPose(body.node(), body.x(), body.y(),
                body.z(), body.rotation(), new float[3], new float[3])).toList();
        lastReleaseTick = Long.MIN_VALUE / 2;
    }

    /** {@return vrai si le gel doit partir au natif, et l'oublie} */
    boolean takeFrozenPush() {
        boolean due = frozenPending;
        frozenPending = false;
        return due;
    }

    /**
     * Mène une assembly figée à une pose au prochain pas (serveur, ADR-183 D4).
     *
     * @param position la position de son corps racine
     * @param orientation son orientation
     * @throws IllegalStateException si elle n'est pas figée
     */
    void driveFrozen(Vec3 position, Quaternionf orientation) {
        driveFrozen(SimCommandStream.ROOT_BODY, position, orientation);
    }

    /**
     * Mène un corps d'une assembly figée à une pose au prochain pas (serveur, ADR-204 D7) : le corps racine y mène
     * l'assembly entière, un autre corps y va seul.
     *
     * @param body le rang du corps, {@link SimCommandStream#ROOT_BODY} pour le corps racine
     * @param position la position de ce corps
     * @param orientation son orientation
     * @throws IllegalStateException si elle n'est pas figée
     */
    void driveFrozen(int body, Vec3 position, Quaternionf orientation) {
        AuthoritativeThread.require();
        if (!frozen) {
            throw new IllegalStateException("assembly " + getUUID() + " : seule une assembly figée se mène");
        }
        Quaternionf arrival = new Quaternionf(orientation).normalize();
        Move move = new Move(new double[] {position.x, position.y, position.z},
                new float[] {arrival.x, arrival.y, arrival.z, arrival.w}, false);
        if (body == SimCommandStream.ROOT_BODY || body == 0) {
            pendingDrive = move;
        } else {
            pendingBodyDrives.put(body, move);
        }
    }

    /** {@return la pose où la mener au prochain pas, et l'oublie ; {@code null} sans} */
    Move takeDrive() {
        Move taken = pendingDrive;
        pendingDrive = null;
        return taken;
    }

    /** {@return les poses où mener chaque corps nommé au prochain pas, par rang, et les oublie (ADR-204 D7)} */
    java.util.Map<Integer, Move> takeBodyDrives() {
        if (pendingBodyDrives.isEmpty()) {
            return java.util.Map.of();
        }
        java.util.Map<Integer, Move> taken = new java.util.TreeMap<>(pendingBodyDrives);
        pendingBodyDrives.clear();
        return taken;
    }

    /**
     * Retient les forces des contrôleurs que ce tick a posées (ADR-204 D10), pour l'overlay {@code forces}.
     *
     * @param forces les forces, avec leur contrôleur et son mod
     */
    public void controllerForces(List<dev.axion.entity.ControllerRunner.Force> forces) {
        lastControllerForces = List.copyOf(forces);
        controllerForcesTick = level().getGameTime();
    }

    /**
     * {@return les forces des contrôleurs posées au dernier tick, avec leur mod (ADR-204 D10) ; vide sans, ou si elles
     * datent de plus de deux ticks : un véhicule qui n'est plus prédit, ou plus contrôlé, ne garde pas les dernières}
     */
    public List<dev.axion.entity.ControllerRunner.Force> controllerForces() {
        return level().getGameTime() - controllerForcesTick <= 2 ? lastControllerForces : List.of();
    }

    /**
     * {@return la correction qui rend la main au conducteur d'une assembly figée, ou d'un ensemble qui en compte une
     * (ADR-183 D3) : une par seconde, la première aussitôt ; {@code null} quand elle n'est pas due}
     *
     * @param tick le tick du serveur
     * @param vehicle l'état du véhicule à ce tick
     */
    dev.axion.net.CorrectionMessage releaseCorrection(long tick, dev.axion.net.CorrectionMessage.State vehicle) {
        if (tick - lastReleaseTick < SLEEPING_CORRECTION_TICKS) {
            return null;
        }
        lastReleaseTick = tick;
        return dev.axion.net.CorrectionMessage.release(tick, vehicle);
    }

    /** Garde une force pour le prochain pas, au point du monde ou au centre de masse (ADR-183 D1). */
    void addForce(Vec3 force, Vec3 worldPoint) {
        addForce(SimCommandStream.ROOT_BODY, force, worldPoint);
    }

    /**
     * Garde une force pour le corps de rang {@code body} au prochain pas (ADR-204 D7) ; avec un point, sans état connu de
     * ce corps, elle se perd.
     */
    void addForce(int body, Vec3 force, Vec3 worldPoint) {
        float[] local = worldPoint == null ? null : onBody(body, worldPoint);
        if (worldPoint != null && local == null) {
            return;
        }
        push(new Push(body, false, new float[] {(float) force.x, (float) force.y, (float) force.z}, local));
    }

    /** Garde un couple pour le prochain pas (ADR-183 D1). */
    void addTorque(Vec3 torque) {
        addTorque(SimCommandStream.ROOT_BODY, torque);
    }

    /** Garde un couple pour le corps de rang {@code body} au prochain pas (ADR-204 D7). */
    void addTorque(int body, Vec3 torque) {
        push(new Push(body, true, new float[] {(float) torque.x, (float) torque.y, (float) torque.z}, null));
    }

    /** Suspendue (ADR-153), l'assembly n'en reçoit pas ; ceux d'un tick que le natif n'a pas pris sont oubliés. */
    private void push(Push push) {
        if (suspendedBody) {
            return;
        }
        long now = level().getGameTime();
        if (now != pushedAt) {
            pushes.clear();
            pushedAt = now;
        }
        pushes.add(push);
    }

    /**
     * {@return les forces et les couples du prochain pas, et les oublie ; aucun s'ils datent de plus d'un tick}
     */
    List<Push> takePushes() {
        if (pushes.isEmpty()) {
            return List.of();
        }
        List<Push> taken = level().getGameTime() - pushedAt <= 1 ? List.copyOf(pushes) : List.of();
        pushes.clear();
        return taken;
    }

    /** Une collision à écarter entre cette assembly et une autre (ADR-214 D10, CAP-98) : l'autre, et comment. */
    record PairExclusionRequest(AxionEntity partner, dev.axion.api.attach.Release release) {}

    /** Le plus de demandes d'écart de collision qu'une assembly garde en attente de corps. */
    private static final int MAX_PAIR_EXCLUSION_REQUESTS = 64;

    /** Les écarts de collision que l'API a demandés, envoyés au natif dès que les deux corps existent. */
    private final List<PairExclusionRequest> pairExclusionRequests = new ArrayList<>();

    /**
     * Demande d'écarter la collision avec une autre assembly jusqu'à leur dégagement (ADR-214 D10) ; envoyée au natif dès
     * que les deux ont un corps. Au-delà de {@value #MAX_PAIR_EXCLUSION_REQUESTS} demandes en attente, la plus ancienne
     * est oubliée.
     */
    void requestPairExclusion(AxionEntity partner, dev.axion.api.attach.Release release) {
        if (pairExclusionRequests.size() >= MAX_PAIR_EXCLUSION_REQUESTS) {
            pairExclusionRequests.remove(0);
        }
        pairExclusionRequests.add(new PairExclusionRequest(partner, release));
    }

    /**
     * {@return les demandes d'écart dont l'autre assembly a un corps, et les oublie ; celles dont l'autre est partie sont
     * oubliées sans être rendues, les autres attendent} Celle-ci a un corps : l'appelant ne visite que celles-là. Un corps
     * né ce tick compte, et sa demande part dans le même flux que sa création : le natif applique les créations d'abord,
     * et l'écart tient dès le premier pas, avant tout contact.
     *
     * @param hasBody dit si une assembly a un corps au natif, créé ou en cours de création ce tick
     */
    List<PairExclusionRequest> takePairExclusions(java.util.function.Predicate<AxionEntity> hasBody) {
        if (pairExclusionRequests.isEmpty()) {
            return List.of();
        }
        pairExclusionRequests.removeIf(request -> request.partner().isRemoved());
        List<PairExclusionRequest> ready = new ArrayList<>();
        for (Iterator<PairExclusionRequest> each = pairExclusionRequests.iterator(); each.hasNext();) {
            PairExclusionRequest request = each.next();
            if (hasBody.test(request.partner())) {
                ready.add(request);
                each.remove();
            }
        }
        return ready;
    }

    /** La vitesse imposée au prochain pas, par l'API (ADR-211 D10) ou par l'attente de R-649. */
    private final dev.axion.world.ImposedVelocity imposedVelocity = new dev.axion.world.ImposedVelocity();

    /**
     * Impose une vitesse au prochain pas (serveur, ADR-211 D10, CAP-114) ; une imposition du même tick remplace la
     * précédente sur ce qu'elle dit. Elle attend le corps de l'assembly s'il n'existe pas encore.
     *
     * @param linear la vitesse linéaire du corps racine, en m/s, ou {@code null}
     * @param angular la vitesse angulaire, en rad/s, ou {@code null}
     */
    void imposeVelocity(float[] linear, float[] angular) {
        imposedVelocity.ask(linear, angular);
    }

    /** L'arrête au prochain pas (R-649) : une vitesse que l'API impose d'ici là ne la relance pas (A391). */
    void holdVelocity() {
        imposedVelocity.hold();
    }

    /**
     * Lui rend sa course au prochain pas, l'attente de R-649 finie.
     *
     * @param linear la vitesse linéaire, en m/s
     * @param angular la vitesse angulaire, en rad/s
     */
    void giveBackVelocity(float[] linear, float[] angular) {
        imposedVelocity.giveBack(linear, angular);
    }

    /** {@return la vitesse que l'API a demandée pendant l'attente, linéaire puis angulaire, et l'oublie ; {@code null} sans} */
    float[][] takeRefusedVelocity() {
        return imposedVelocity.takeRefused();
    }

    /** {@return la vitesse imposée en attente, linéaire puis angulaire, et l'oublie ; {@code null} sans} */
    float[][] takeImposedVelocity() {
        return imposedVelocity.take();
    }

    /** {@return les impulsions en attente, et les oublie} */
    List<Push> takeImpulses() {
        if (impulses.isEmpty()) {
            return List.of();
        }
        List<Push> taken = List.copyOf(impulses);
        impulses.clear();
        return taken;
    }

    /**
     * Retient qui l'assembly porte (serveur, ADR-184 D1) : ce que ses snapshots diront.
     *
     * @param riders les entités portées au dernier tick
     */
    void carriedOnNet(AssemblyState.Carried riders) {
        netCarried = riders;
    }

    /** {@return vrai si la physique a endormi l'assembly} */
    boolean netSleeping() {
        return sleeping;
    }

    /** Ce que le dernier snapshot reçu dit du sommeil (client). */
    private boolean receivedSleeping;

    /** {@return vrai si la physique a endormi l'assembly, au serveur ou d'après le dernier snapshot reçu} */
    public boolean asleep() {
        return level().isClientSide() ? receivedSleeping : sleeping;
    }

    /**
     * Retient le mouvement que le natif vient de rapporter (serveur, fin de tick) : son corps existe. À poser avant la
     * position : celle-ci peut faire partir le corps, et l'entité garde alors ce qu'elle tient ({@link #keepStateForNextBody}).
     *
     * @param linear vitesse linéaire monde du corps racine, en m/s
     * @param angular vitesse angulaire monde du corps racine, en rad/s
     * @param sleeping l'assembly dort
     * @param suspended le corps racine dort, endormi par la gestion d'activité ({@code SUSPENDED})
     */
    void takeMotion(float[] linear, float[] angular, boolean sleeping, boolean suspended) {
        // ADR-153 D4 : endormi par la gestion d'activité, le corps a des vitesses gelées que l'état
        // rapporte nulles ; la sauvegarde garde celles d'avant, que le réveil lui rendra.
        if (!suspended) {
            System.arraycopy(linear, 0, linearVelocity, 0, 3);
            System.arraycopy(angular, 0, angularVelocity, 0, 3);
        }
        this.sleeping = sleeping;
        suspendedBody = suspended;
        simulated = true;
    }

    /**
     * Quantifie l'état de l'assembly pour les snapshots (serveur, fin de tick, après le mouvement, la position,
     * l'orientation, l'emprise, les corps secondaires et les joints). Une position non finie ne se
     * quantifie pas : l'état précédent reste.
     *
     * <p>Chaque corps secondaire part en pose relative au corps racine, dans son repère (ADR-151 D8) :
     * tant que l'assembly bouge d'un bloc, rien ne change pour lui.
     *
     * @param linear vitesse linéaire monde du corps racine, en m/s
     * @param angular vitesse angulaire monde du corps racine, en rad/s
     */
    void updateNetState(float[] linear, float[] angular) {
        boolean bounded = hasPhysicalBounds();
        double[] root = {getX(), getY(), getZ()};
        float[] rootRotation = {bodyRotation.x, bodyRotation.y, bodyRotation.z, bodyRotation.w};
        List<AssemblyState.Body> bodies = new ArrayList<>(secondaryBodies.size());
        for (BodyPose body : secondaryBodies) {
            Quaternionf r = body.rotation();
            bodies.add(AssemblyState.Body.relative(body.node(), root, rootRotation,
                    new double[] {body.x(), body.y(), body.z()}, new float[] {r.x, r.y, r.z, r.w}));
        }
        try {
            netState = AssemblyState.of(
                    root,
                    rootRotation,
                    linear,
                    angular,
                    bounded ? new float[] {boundsMin.x, boundsMin.y, boundsMin.z} : null,
                    bounded ? new float[] {boundsMax.x, boundsMax.y, boundsMax.z} : null,
                    sleeping)
                    .with(bodies, AssemblyState.JointBits.of(jointFlags))
                    .withAnimation(animation.state())
                    .withWheels(wheelStates())
                    .withVehicle(vehicleState())
                    .withVariables(replicatedVariables())
                    .withParameters(netParameters);
            // ADR-204 D6 : les lectures que les autres clients ne calculent pas, lues sur l'état qu'on vient de poser.
            netState = netState.withReadings(readings());
        } catch (IllegalArgumentException notFinite) {
            // Le natif ramène lui-même un corps non fini dans un état valide (E-2030) ; l'état précédent
            // reste celui des snapshots d'ici là.
        }
    }

    /**
     * {@return l'état que les snapshots portent, ou {@code null} avant le premier tick simulé} Son animation
     * est la courante, même pour une assembly endormie dont le natif ne rapporte plus l'état.
     */
    public AssemblyState netState() {
        if (netState != null && netState.animation() != animation.state()) {
            netState = netState.withAnimation(animation.state());
        }
        // ADR-163 D2 : une variable posée sur une assembly endormie, que le natif ne rapporte plus, part aussi.
        if (netState != null && variables != null && variables.version() != netVariablesVersion) {
            netState = netState.withVariables(replicatedVariables());
        }
        // ADR-167 D8 : de même un réglage d'une assembly endormie.
        if (netState != null && netState.parameters() != netParameters) {
            netState = netState.withParameters(netParameters);
        }
        // ADR-208 D4 : le regard des sièges d'une assembly endormie part aussi.
        if (netState != null && !level().isClientSide() && netState.sleeping()) {
            AssemblyState.Readings looked = lookReadings(netState.readings());
            if (looked != netState.readings()) {
                netState = netState.withReadings(looked);
            }
        }
        // ADR-182 D2, ADR-176 : un plein, le mouillé ou une usure posés à un véhicule endormi partent aussi.
        if (netState != null && !level().isClientSide() && netState.sleeping()) {
            AssemblyState.Vehicle vehicle = vehicleState();
            if (!vehicle.equals(netState.vehicle())) {
                netState = netState.withVehicle(vehicle);
            }
            AssemblyState.Wheels wheels = wheelStates();
            if (!wheels.equals(netState.wheels())) {
                netState = netState.withWheels(wheels);
            }
        }
        // ADR-174 D3 : l'état des nodes, qui part aussi pour une assembly endormie.
        if (netState != null && !level().isClientSide() && !netState.nodes().equals(nodeStates())) {
            netState = netState.withNodes(nodeStates());
        }
        // ADR-174 D5 : ce que compte chaque capteur.
        if (netState != null && !level().isClientSide()) {
            AssemblyState.SensorCounts counts = AssemblyState.SensorCounts.of(sensorCounts());
            if (!counts.equals(netState.sensors())) {
                netState = netState.withSensors(counts);
            }
        }
        // ADR-184 D1 : qui elle porte, et où sur ses corps, tel que le dernier tick l'a porté.
        if (netState != null && !level().isClientSide() && !netState.carried().equals(netCarried)) {
            netState = netState.withCarried(netCarried);
        }
        // ADR-209, tranche 7 : l'azimut de ses occupants debout, dans le repère de leur siège.
        if (netState != null && !level().isClientSide()) {
            AssemblyState.Azimuths azimuths = standingAzimuths();
            if (!azimuths.equals(netState.azimuths())) {
                netState = netState.withAzimuths(azimuths);
            }
        }
        // ADR-171 D7 : les attaches qu'elle a posées, vivantes, avec leur longueur, leur écart et leur tension.
        if (netState != null && !level().isClientSide()) {
            AttachmentRuntime attachments = AttachmentRuntime.current();
            AssemblyState.Links links = attachments == null ? AssemblyState.Links.NONE : attachments.netLinks(this);
            if (!links.equals(netState.links())) {
                netState = netState.withLinks(links);
            }
        }
        return netState;
    }

    /**
     * Date les modificateurs que le natif applique désormais (serveur, ADR-167 D8) : appelé quand la liste posée part
     * au natif, avec le tick du pas qui l'applique le premier. Les snapshots la portent ensuite, datée de ce tick.
     *
     * @param tick le tick du serveur où elle prend effet
     */
    void parametersInEffect(long tick) {
        dev.axion.entity.AssemblyParameters table = parameters();
        netParameters = table == null ? AssemblyState.Modifiers.NONE : table.posed(tick, attachedControllers);
    }

    /**
     * {@return l'état que les snapshots portent à ce joueur (serveur, ADR-163 D2)} Celui de {@link #netState()}, sans
     * les variables {@code replicate: driver} s'il n'occupe pas le siège {@code driver}.
     *
     * @param player le joueur qui le recevra
     */
    public AssemblyState netStateFor(Entity player) {
        AssemblyState state = netState();
        if (state == null || variables == null || driverOnly == 0L) {
            return state;
        }
        Seating seating = seating();
        int seat = seating == null ? -1 : seatOf(player);
        boolean driver = seat >= 0 && seating.seats().get(seat).driver();
        return driver ? state : state.withVariables(state.variables().only(~driverOnly));
    }

    /**
     * {@return les variables que les snapshots portent (serveur, ADR-163 D2) : toutes celles qui partent, aux valeurs
     * du serveur} Celles de {@code replicate: none} n'y sont pas ; celles de {@code driver}, si — {@link #netStateFor}
     * les retire pour les autres joueurs.
     */
    private AssemblyState.VariableValues replicatedVariables() {
        if (variables == null || variables.size() == 0) {
            return AssemblyState.VariableValues.NONE;
        }
        long sent = 0L;
        long onlyDriver = 0L;
        for (int i = 0; i < variables.size(); i++) {
            dev.axion.definition.Variables.Replicate replicate = variables.declared().get(i).replicate();
            if (replicate != dev.axion.definition.Variables.Replicate.NONE) {
                sent |= 1L << i;
            }
            if (replicate == dev.axion.definition.Variables.Replicate.DRIVER) {
                onlyDriver |= 1L << i;
            }
        }
        driverOnly = onlyDriver;
        netVariablesVersion = variables.version();
        // ADR-174 D2 : une variable par siège part avec la valeur de chaque siège.
        double[][] seats = new double[variables.size()][];
        for (int i = 0; i < seats.length; i++) {
            if (variables.declared().get(i).perSeat()) {
                seats[i] = variables.seatValues(i);
            }
        }
        return AssemblyState.VariableValues.of(variables.values(), seats).only(sent);
    }

    /**
     * {@return les variables de contenu du plus récent snapshot reçu (client, ADR-163 D2)} La pose prédite les porte
     * telles quelles jusqu'à ce qu'elles se prédisent (ADR-168 D6, 6d).
     */
    public AssemblyState.VariableValues receivedVariables() {
        return receivedVariables;
    }

    /** {@return vrai si l'interpolation de 21.7 a commencé : un snapshot au moins est arrivé (client)} */
    public boolean interpolating() {
        return interpolation != null;
    }

    /**
     * Commence l'interpolation de 21.7, au premier snapshot reçu (client, thread du client).
     *
     * @param fresh interpolation, réglée par la configuration du client
     * @param renderClock horloge de rendu de la connexion
     */
    public void startInterpolation(Interpolation fresh, RenderClock renderClock) {
        interpolation = fresh;
        clock = renderClock;
    }

    /**
     * Reçoit l'état d'un snapshot (client, thread du client, après {@link #startInterpolation}) : il prend
     * place dans l'interpolation. Rien de Minecraft n'est touché ici : c'est {@link #tick} qui avance
     * l'entité, comme Minecraft l'appelle (INV-03).
     *
     * @param state état reconstitué
     * @param serverTick tick du serveur dont il est l'état
     */
    public void applySnapshot(AssemblyState state, long serverTick) {
        applySnapshot(state, serverTick, 1f);
    }

    /**
     * Reçoit l'état d'un snapshot avec l'échelle effective des distances de l'assembly (ADR-207 D5) : l'interpolation divise
     * sa vitesse de cette échelle pour avancer son chemin, et {@link #distanceScale()} la rend.
     *
     * @param state état reconstitué
     * @param serverTick tick du serveur dont il est l'état
     * @param distanceScale l'échelle effective des distances à ce tick, 1 sans
     */
    public void applySnapshot(AssemblyState state, long serverTick, float distanceScale) {
        latestSnapshotTick = Math.max(latestSnapshotTick, serverTick);
        long now = System.nanoTime();
        interpolation.push(serverTick, state, distanceScale, clock.renderMillis(now), clock.localMillis(now));
        if (serverTick >= receivedJointsTick) {
            setDistanceScale(distanceScale);
        }
        // ADR-151 D8, ADR-155 : les bits des joints et l'animation ne s'interpolent pas ; le plus récent état
        // du serveur prime.
        if (serverTick >= receivedJointsTick) {
            receivedJoints = state.joints();
            receivedSleeping = state.sleeping();
            receivedAnimation = state.animation();
            // ADR-167 D8 : les modificateurs non plus, ni les variables qui règlent les déclarés (D4) ; le miroir se
            // refait à la lecture suivante.
            receivedParameters = state.parameters();
            receivedVariables = state.variables();
            receivedVehicle = state.vehicle();
            // ADR-171 D7 : les attaches qu'elle a posées, telles que le serveur les a vues ; les cordes et les sources
            // attach.* les lisent.
            receivedLinks = state.links();
            // ADR-174 D3 : l'état des nodes que ses actions ont changé, tel quel ; le rendu le compose aux pistes.
            nodeStates = state.nodes();
            // ADR-174 D5 : ce que compte chaque capteur, que lit sensor.<nom>.count.
            receivedSensors = state.sensors();
            // ADR-204 D5, D6 : les lectures envoyées, et la vitesse du corps racine que lisent body.linear_speed et la vue
            // d'un corps.
            receivedReadings = state.readings();
            receivedVelocity = new float[][] {state.linearVelocity(), state.angularVelocity()};
            if (receivedLinks.links().isEmpty()) {
                RECEIVED_LINKS.remove(getId());
            } else {
                RECEIVED_LINKS.put(getId(), receivedLinks);
            }
            receivedJointsTick = serverTick;
        }
        // ADR-184 D2 : les entités portées, datées de leur tick ; leur place s'interpole au temps de rendu.
        carriedTrack.push(serverTick, state.carried());
        azimuthTrack.push(serverTick, state.azimuths());
    }

    /**
     * Les entités que l'assembly porte à un instant, et leur place sur ses corps (client, ADR-184 D2) : au même temps de
     * rendu que ce qui est dessiné d'elle.
     *
     * @param nanos l'heure locale, en nanosecondes ; {@code 0} : celle de l'image en cours
     * @return la place de chaque entité portée, par identifiant réseau ; vide sans snapshot ou sans personne
     */
    public java.util.Map<Integer, dev.axion.net.CarriedTrack.Place> carriedAt(long nanos) {
        if (clock == null || carriedTrack.empty()) {
            return java.util.Map.of();
        }
        return carriedTrack.at(clock.renderMillis(nanos == 0L ? clock.frameNanos() : nanos));
    }

    /**
     * Où dessiner une assembly à une image.
     *
     * @param x position de l'origine du corps (bas-centre de l'entité)
     * @param y position
     * @param z position
     * @param rotation orientation du corps, autour de son origine
     * @param mode comment l'interpolation de 21.7 l'a obtenue ; {@code null} avant le premier snapshot
     * @param bodies les corps autres que le corps racine, en poses relatives à lui (ADR-151 D9) ; aucun avant le
     *     premier snapshot
     * @param wheels l'état de chaque roue, dans l'ordre de la definition (ADR-159 D9) ; aucun avant le
     *     premier snapshot
     * @param vehicle l'état du véhicule et la vitesse du corps racine (ADR-163 D1) ; {@code NONE} avant le premier
     *     snapshot
     * @param variables les variables de contenu reçues (ADR-163 D2) ; {@code NONE} avant le premier snapshot
     */
    public record RenderPose(
            double x, double y, double z, Quaternionf rotation, Interpolation.Mode mode, List<Interpolation.BodyPose> bodies,
            List<Interpolation.WheelPose> wheels, Interpolation.VehiclePose vehicle,
            AssemblyState.VariableValues variables) {}

    /**
     * {@return où dessiner l'assembly à cette image (client)} C'est la pose de l'interpolation de 21.7,
     * datée de l'image et non de l'appel : toutes les passes d'une image la reçoivent identique. Avant le
     * premier snapshot, c'est celle de l'apparition, entre deux ticks.
     *
     * @param partialTick fraction du tick écoulée
     */
    public RenderPose renderPose(float partialTick) {
        if (interpolation == null) {
            return new RenderPose(Mth.lerp(partialTick, xo, getX()), Mth.lerp(partialTick, yo, getY()),
                    Mth.lerp(partialTick, zo, getZ()), rotationO.slerp(rotation, partialTick, new Quaternionf()),
                    null, List.of(), List.of(), Interpolation.VehiclePose.NONE, AssemblyState.VariableValues.NONE);
        }
        Interpolation.Pose pose = shownPose(clock.frameNanos(), partialTick, true);
        float[] q = pose.rotation();
        return new RenderPose(pose.x(), pose.y(), pose.z(), new Quaternionf(q[0], q[1], q[2], q[3]), pose.mode(),
                pose.bodies(), pose.wheels(), pose.vehicle(), pose.variables());
    }

    /**
     * La pose affichée à cet instant (client) : celle de la piste prédite pour le véhicule que le joueur local pilote et
     * prédit (ADR-168 D2), celle de l'interpolation de 21.7 sinon. Le passage de l'une à l'autre, dans les deux sens,
     * se résorbe en 200 ms, ou se téléporte au-delà de {@code net.snap_threshold}.
     *
     * @param nanos l'heure locale de l'image ou du tick
     * @param fraction la fraction de tick de l'image ; 1 au tick, où l'entité se pose à son dernier tick prédit
     * @param frame vrai pour une image dessinée, faux pour le tick de l'entité
     */
    private Interpolation.Pose shownPose(long nanos, double fraction, boolean frame) {
        double local = localMillis(nanos);
        Interpolation.Pose interpolated = interpolation.sample(clock.renderMillis(nanos), local);
        if (predicted != null && predicted.started()) {
            if (!showingPredicted) {
                predicted.blendFrom(interpolated, fraction, local);
                showingPredicted = true;
            }
            // Le tick de l'entité (fraction 1) n'est pas une image dessinée : un rejeu mesure son écart à l'écran.
            Interpolation.Pose pose = frame ? predicted.sample(fraction, local) : predicted.pose(fraction, local);
            if (pose != null) {
                lastPredictedPose = pose;
                return pose;
            }
        }
        if (showingPredicted) {
            interpolation.blend(lastPredictedPose, clock.renderMillis(nanos), local);
            showingPredicted = false;
            interpolated = interpolation.sample(clock.renderMillis(nanos), local);
        }
        return interpolated;
    }

    /**
     * Rend la pose de l'assembly à une piste prédite, ou la rend à l'interpolation (client, ADR-168 D2) : seul le
     * véhicule que le joueur local pilote et prédit en a une.
     *
     * @param track la piste ; {@code null} : retour à l'interpolation de 21.7
     */
    public void predictWith(dev.axion.net.PredictedTrack track) {
        predicted = track;
        predictedLegs = List.of();
        predictedLegsBefore = List.of();
    }

    /**
     * Pose les pattes du dernier pas prédit (client, ADR-219 D8) : le véhicule prédit se dessine avec elles, entre le pas
     * d'avant et celui-ci, comme sa pose. Un pas qui n'en rapporte pas — le marcheur dort — rend le dessin à celles du
     * serveur.
     *
     * @param legs les pattes du pas
     */
    public void predictLegs(List<dev.axion.net.LegsMessage.Leg> legs) {
        predictedLegsBefore = predictedLegs.isEmpty() ? legs : predictedLegs;
        predictedLegs = legs;
    }

    /**
     * Note les pattes que le serveur a envoyées (client, ADR-219 D8).
     *
     * @param serverTick le tick du serveur de leur snapshot
     * @param legs les pattes
     */
    public void receiveLegs(long serverTick, List<dev.axion.net.LegsMessage.Leg> legs) {
        legTrack.add(serverTick, legs);
    }

    /**
     * Retient les pattes que le natif a posées à ce tick (serveur, ADR-219 D5).
     *
     * @param legs toutes les pattes du marcheur ; copie
     */
    void setLegStates(List<dev.axion.net.LegsMessage.Leg> legs) {
        AuthoritativeThread.require();
        List<dev.axion.net.LegsMessage.Leg> before = legStates;
        legStates = List.copyOf(legs);
        tellFeet(before, legStates);
    }

    /**
     * Dit aux écouteurs les pieds qui se posent et se lèvent d'un tick à l'autre (ADR-219 D9). Un marcheur qui vient de
     * se réveiller n'a pas de tick d'avant : ses pieds posés ne comptent pas comme des pas.
     */
    private void tellFeet(List<dev.axion.net.LegsMessage.Leg> before, List<dev.axion.net.LegsMessage.Leg> after) {
        var listeners = ContentListeners.legListeners();
        if (listeners.isEmpty() || before.isEmpty() || isRemoved()) {
            return;
        }
        List<String> names = legSpec().legs();
        for (dev.axion.net.LegsMessage.Leg leg : after) {
            if (leg.index() >= names.size() || names.get(leg.index()) == null) {
                continue;
            }
            boolean was = false;
            for (dev.axion.net.LegsMessage.Leg old : before) {
                if (old.index() == leg.index()) {
                    was = (old.flags() & dev.axion.physics.LegReport.ON_GROUND) != 0;
                }
            }
            boolean is = (leg.flags() & dev.axion.physics.LegReport.ON_GROUND) != 0;
            if (was == is) {
                continue;
            }
            net.minecraft.world.phys.Vec3 foot = legFootWorld(leg);
            if (foot == null) {
                continue;
            }
            String name = names.get(leg.index());
            java.util.UUID id = getUUID();
            if (is) {
                net.minecraft.core.BlockPos ground = net.minecraft.core.BlockPos.containing(foot.x, foot.y - 0.05, foot.z);
                java.util.Optional<net.minecraft.resources.ResourceLocation> surface = java.util.Optional.ofNullable(
                        RuntimeAccess.get().physicsMaterialOfRank(leg.material()))
                        .map(net.minecraft.resources.ResourceLocation::tryParse);
                ContentListeners.notify(listeners, listener -> listener.footDown(id, name, foot, ground, surface),
                        "un pied qui se pose");
            } else {
                ContentListeners.notify(listeners, listener -> listener.footUp(id, name, foot), "un pied qui se lève");
            }
        }
    }

    /**
     * {@return les pieds du marcheur dans le monde, à ces poses de corps ; vide sans pattes ni pose} L'appui est celui du
     * dernier pas que ce côté connaît ; le point, le dernier de la chaîne, au repère du corps qui porte la patte.
     *
     * @param poses la pose de chaque corps, à la queue leu leu ({@link #framePoses}) ; {@code null} : aucune
     */
    public List<dev.axion.debug.LegFeet.Foot> legFeet(double[] poses) {
        dev.axion.definition.HeldDefinition tenue = held();
        List<String> names = legSpec().legs();
        List<dev.axion.render.LegPoses.Chain> chains = legChains();
        if (poses == null || tenue == null || tenue.summary() == null || names.isEmpty()) {
            return List.of();
        }
        List<dev.axion.debug.LegFeet.Foot> feet = new ArrayList<>();
        for (dev.axion.net.LegsMessage.Leg leg : currentLegs()) {
            if (leg.index() >= names.size() || leg.index() >= chains.size() || chains.get(leg.index()) == null) {
                continue;
            }
            int last = chains.get(leg.index()).nodes().length - 1;
            float[] points = leg.points();
            int body = tenue.summary().anatomy().body(chains.get(leg.index()).nodes()[last]);
            if (points.length < (last + 1) * 3 || body < 0 || (body + 1) * dev.axion.entity.BodyFrame.POSE > poses.length) {
                continue;
            }
            double[] world = dev.axion.entity.BodyFrame.toWorld(poses, body,
                    new double[] {points[last * 3], points[last * 3 + 1], points[last * 3 + 2]});
            feet.add(new dev.axion.debug.LegFeet.Foot(names.get(leg.index()) == null ? "" : names.get(leg.index()),
                    world, (leg.flags() & dev.axion.physics.LegReport.STANCE) != 0
                            && (leg.flags() & dev.axion.physics.LegReport.ON_GROUND) != 0));
        }
        return feet;
    }

    /**
     * {@return le point du pied d'une patte dans le monde, ou {@code null} si ce côté ne sait pas où est le corps qui la
     * porte} Le dernier point de sa chaîne, au repère du corps porteur, posé à la pose de ce corps.
     */
    private net.minecraft.world.phys.Vec3 legFootWorld(dev.axion.net.LegsMessage.Leg leg) {
        dev.axion.definition.HeldDefinition tenue = held();
        List<dev.axion.render.LegPoses.Chain> chains = legChains();
        if (tenue == null || tenue.summary() == null || leg.index() >= chains.size() || chains.get(leg.index()) == null) {
            return null;
        }
        dev.axion.render.LegPoses.Chain chain = chains.get(leg.index());
        float[] points = leg.points();
        int last = chain.nodes().length - 1;
        if (points.length < (last + 1) * 3) {
            return null;
        }
        int body = tenue.summary().anatomy().body(chain.nodes()[last]);
        List<SeatPlacement.BodyPose> poses = bodyPoses(tenue.summary());
        if (body < 0 || body >= poses.size() || poses.get(body) == null) {
            return null;
        }
        SeatPlacement.BodyPose pose = poses.get(body);
        float[] q = pose.rotation();
        org.joml.Vector3f at = new org.joml.Vector3f(points[last * 3], points[last * 3 + 1], points[last * 3 + 2])
                .rotate(new Quaternionf(q[0], q[1], q[2], q[3]));
        return new net.minecraft.world.phys.Vec3(pose.x() + at.x, pose.y() + at.y, pose.z() + at.z);
    }

    /**
     * {@return la cible du pas de chaque patte que ce côté connaît, dans le monde, et le matériau sous son pied (ADR-219
     * D9)} Vide pour une patte dont le corps porteur n'a pas de pose.
     *
     * @param bodies la pose de chaque corps, dans l'ordre de l'assembly ; {@code null} pour un corps inconnu
     */
    public List<dev.axion.entity.VehicleSnapshot.LegContact> legContacts(List<dev.axion.render.Motion.Body> bodies) {
        dev.axion.definition.HeldDefinition tenue = held();
        List<dev.axion.render.LegPoses.Chain> chains = legChains();
        if (tenue == null || tenue.summary() == null) {
            return List.of();
        }
        List<dev.axion.entity.VehicleSnapshot.LegContact> contacts = new ArrayList<>();
        for (dev.axion.net.LegsMessage.Leg leg : currentLegs()) {
            if (leg.index() >= chains.size() || chains.get(leg.index()) == null) {
                continue;
            }
            int[] nodes = chains.get(leg.index()).nodes();
            int body = tenue.summary().anatomy().body(nodes[nodes.length - 1]);
            if (body < 0 || body >= bodies.size() || bodies.get(body) == null) {
                continue;
            }
            dev.axion.render.Motion.Body pose = bodies.get(body);
            float[] q = pose.rotation();
            float[] target = leg.target();
            double[] turned = dev.axion.entity.BodyFrame.rotate(q[0], q[1], q[2], q[3], target[0], target[1], target[2]);
            contacts.add(new dev.axion.entity.VehicleSnapshot.LegContact(leg.index(),
                    new net.minecraft.world.phys.Vec3(pose.position()[0] + turned[0], pose.position()[1] + turned[1],
                            pose.position()[2] + turned[2]),
                    RuntimeAccess.get().physicsMaterialOfRank(leg.material())));
        }
        return contacts;
    }

    /** {@return les pattes du dernier tick où le marcheur était éveillé (serveur), vide sans (ADR-219 D8)} */
    public List<dev.axion.net.LegsMessage.Leg> legStates() {
        return legStates;
    }

    /**
     * {@return la pose des pistes procédurales augmentée de celle des pattes à cette image (client, ADR-219 D5) ; les
     * pistes telles quelles sans pattes} Celles du monde prédit pour le véhicule que le joueur local prédit, sinon celles
     * du serveur, interpolées au tick de rendu.
     *
     * @param tracks la pose des pistes, ou {@code null}
     * @param renderTick le tick de rendu de l'image, fraction comprise
     * @param partialTick la fraction du tick écoulée, entre les deux pas prédits
     * @param distance la distance du marcheur à la caméra, en blocs : plus il est loin, plus la pose des pattes se garde
     *     d'une image à l'autre ({@link dev.axion.render.LegPoseLod}, ADR-219 D10) ; le véhicule que le joueur prédit est
     *     toujours reposé
     */
    public dev.axion.render.ProceduralTracks.Pose legPose(dev.axion.render.ProceduralTracks.Pose tracks,
            double renderTick, float partialTick, double distance) {
        boolean own = predicted != null && predicted.started() && !predictedLegs.isEmpty();
        if (!own && legPosed != null && !dev.axion.render.LegPoseLod.due(legPosedTick, renderTick, distance)) {
            return dev.axion.render.LegPoses.merge(tracks, legPosed);
        }
        List<dev.axion.net.LegsMessage.Leg> legs = own
                ? dev.axion.net.LegTrack.between(predictedLegsBefore, predictedLegs, partialTick)
                : legTrack.at(renderTick);
        legPosed = legs.isEmpty() ? java.util.Map.of() : dev.axion.render.LegPoses.posed(legChains(), legs);
        legPosedTick = renderTick;
        legPoseRefreshed++;
        return dev.axion.render.LegPoses.merge(tracks, legPosed);
    }

    /** {@return combien de fois la pose des pattes a été recalculée, depuis que cette entité existe (client)} */
    public long legPoseRefreshes() {
        return legPoseRefreshed;
    }

    /** La pose des nodes menés par les pattes à {@link #legPosedTick}, gardée pour les images où le niveau de détail la garde. */
    private java.util.Map<Integer, float[]> legPosed;

    private double legPosedTick = Double.NaN;
    private long legPoseRefreshed;

    /** {@return la chaîne de chaque patte dans l'asset de la definition tenue (ADR-219 D5), vide sans} */
    private List<dev.axion.render.LegPoses.Chain> legChains() {
        dev.axion.definition.HeldDefinition tenue = held();
        if (tenue != legChainsOf) {
            legChainsOf = tenue;
            legChains = tenue == null || tenue.summary() == null ? List.of()
                    : dev.axion.render.LegPoses.chains(tenue.definition().root(), tenue.nodeNames(),
                            tenue.summary().anatomy());
        }
        return legChains;
    }

    /**
     * {@return la pose de l'assembly à un temps du serveur, telle que ses snapshots la donnent (client) ; {@code null}
     * avant le premier} Interpolée, ou extrapolée au plus de {@code net.extrapolation_max_ms} : un proxy du monde
     * prédit s'y pose (ADR-168, précision 6c-C2).
     *
     * @param serverMillis le temps, en millisecondes du serveur
     */
    public Interpolation.Pose poseAt(double serverMillis) {
        return interpolation == null ? null : interpolation.at(serverMillis);
    }

    /**
     * {@return le temps local de l'entité, pauses exclues, en millisecondes (client)} Celui de son horloge de rendu, sur
     * lequel sa piste prédite se date aussi.
     *
     * @param nanos l'heure locale, en nanosecondes
     */
    public double localMillis(long nanos) {
        return clock == null ? nanos / 1e6 : clock.localMillis(nanos);
    }

    /**
     * {@return l'heure à laquelle {@link #renderPose} date la pose de l'image en cours, en nanosecondes ; {@code 0} avant le
     * premier snapshot} Une mesure de ce qui est dessiné d'une image à l'autre se fait avec elle.
     */
    long frameNanos() {
        return clock == null ? 0L : clock.frameNanos();
    }

    /**
     * Ignore la position que le suivi d'entité de Minecraft enverrait encore — à la première mise à
     * jour, après une impulsion : celle d'AXION arrive par les snapshots, au 1/1024 de bloc, et les deux
     * se disputeraient l'entité (ADR-150 D2). La position d'apparition, elle, est posée par Minecraft
     * sans passer ici.
     */
    @Override
    public void lerpTo(
            double x, double y, double z, float yRot, float xRot, int steps, boolean teleport) {
        // Rien : la position vient des snapshots.
    }

    /**
     * Ce que l'overlay {@code network} montre d'une assembly (31.4).
     *
     * @param shown la pose dessinée à cette image : celle de l'interpolation de 21.7
     * @param received le dernier état reçu du serveur, tel quel
     */
    public record NetworkView(Interpolation.Pose shown, Interpolation.Pose received) {}

    /**
     * {@return ce que l'overlay {@code network} montre de l'assembly à cette image (client), ou {@code null} avant
     * le premier snapshot} La pose dessinée est celle de {@link #renderPose}, datée de l'image.
     */
    public NetworkView networkView() {
        if (interpolation == null) {
            return null;
        }
        long frame = clock.frameNanos();
        return new NetworkView(interpolation.sample(clock.renderMillis(frame), clock.localMillis(frame)),
                interpolation.latest());
    }

    /**
     * {@return vrai si sa boîte, élargie d'un bloc, couvre un chunk qui n'est pas là (R-2289)} Minecraft le demande à chaque tick,
     * avant de lire le fluide de toute la boîte. Sa propre réponse ({@code hasChunk}) compte pour là un chunk seulement demandé, et
     * la lecture arrêtait alors le serveur le temps de le générer : une assembly qui dépasse de plus de deux
     * chunks devant elle en couvre un chaque fois qu'elle avance dans un terrain neuf.
     */
    @Override
    public boolean touchingUnloadedChunk() {
        AABB box = getBoundingBox().inflate(1.0);
        int lastX = Mth.ceil(box.maxX) >> 4;
        int lastZ = Mth.ceil(box.maxZ) >> 4;
        for (int x = Mth.floor(box.minX) >> 4; x <= lastX; x++) {
            for (int z = Mth.floor(box.minZ) >> 4; z <= lastZ; z++) {
                if (level().getChunkSource().getChunkNow(x, z) == null) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * N'exécute aucune physique (R-701) : la simulation est pilotée par le noyau natif (C-40)
     * et réappliquée en fin de tick serveur. Côté client, {@code tick()} pose l'entité où
     * l'interpolation de 21.7 la place à cet instant — position, orientation, et la hitbox à son
     * emprise ; le rendu, lui, l'échantillonne à chaque image ({@link #renderPose}). Sans
     * interpolation (serveur, ou avant le premier snapshot), ce n'est que {@code super.tick()}.
     */
    @Override
    public void tick() {
        super.tick();
        rotationO.set(rotation);
        if (!level().isClientSide()) {
            settlePassengers();
            // ADR-214 D9 : l'aspiration des propulseurs, sur des entités de Minecraft.
            ThrusterIntakes.pull(this);
            BlockHarm.apply(this);
        }
        breatheSealedSeats();
        if (interpolation == null) {
            return;
        }
        Interpolation.Pose pose = shownPose(System.nanoTime(), 1.0, false);
        float[] q = pose.rotation();
        rotation.set(q[0], q[1], q[2], q[3]);
        tickBodies = pose.bodies();
        if (pose.boundsMin() != null && pose.boundsMax() != null) {
            boundsMin.set(pose.boundsMin()[0], pose.boundsMin()[1], pose.boundsMin()[2]);
            boundsMax.set(pose.boundsMax()[0], pose.boundsMax()[1], pose.boundsMax()[2]);
        }
        // setPos recalcule la hitbox autour de la position, à l'emprise ci-dessus.
        setPos(pose.x(), pose.y(), pose.z());
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        // R-1710 : un schéma antérieur se migre par une fonction explicite avant d'être lu.
        stored = AssemblyTags.migrate(AssemblyTags.extract(tag));
        simulated = false;
        railSections.clear();
        railSwitches.clear();
        if (stored.get(RAIL_CONTROLS) instanceof CompoundTag controls) {
            for (String key : controls.getAllKeys()) {
                if (key.startsWith("section:")) {
                    railSections.put(key.substring("section:".length()), controls.getBoolean(key));
                } else if (key.startsWith("switch:")) {
                    railSwitches.put(key.substring("switch:".length()), controls.getInt(key));
                }
            }
        }
        loadedFromSave = true;
        AssemblyBinding binding = AssemblyBinding.resolve(
                AssemblyTags.version(stored),
                AssemblyTags.definition(stored),
                AxionEntities.definitions());
        inert = binding.isInert();
        inertReason = binding.inertReason();
        definitionId = binding.bound().map(Definition::id).orElse(AssemblyTags.describe(stored));
        // ADR-189 D4 : le facteur d'échelle gardé, et la variante dont le corps naîtra. Une reliure à chaud (rebind) tient déjà
        // la sienne.
        if (reboundFrom == NOT_REBOUND) {
            releaseScales();
            loadScale();
        }
        // ADR-194 D4 : le réglage de dessin gardé.
        applyView(AssemblyTags.view(stored,
                note -> LOGGER.warn("AXION : assembly {} de {} — {}", getUUID(), definitionId, note)));
        // ADR-211 D4 : les vitesses forcées gardées ; une entrée illisible se lit comme absente, nommée.
        forcedSpeeds = AssemblyTags.forcedSpeeds(stored,
                note -> LOGGER.warn("AXION : assembly {} de {} — {}", getUUID(), definitionId, note));
        // A181 : l'échelle des distances propre gardée ; une entrée illisible se lit comme absente, nommée.
        ownDistanceScales = AssemblyTags.ownDistanceScales(stored,
                note -> LOGGER.warn("AXION : assembly {} de {} — {}", getUUID(), definitionId, note));
        // ADR-175 D3 : une definition qui en remplace une, ou qui a changé de révision, mène l'état à elle avant
        // qu'il soit lu : ses renommages s'appliquent aux noms que le NBT garde.
        binding.bound().ifPresent(bound -> AssemblyTags.evolve(stored, dev.axion.definition.Revisions.of(bound.root()),
                bound.sha256(), bound.hash(), note -> LOGGER.warn("AXION : assembly {} de {} — {}", getUUID(),
                        bound.id(), note)));
        // ADR-153 D3 : l'état gardé, rendu à la création de l'assembly ; ses vitesses et ses corps
        // secondaires sont aussi ceux que la sauvegarde suivante réécrit, tant que l'assembly dort.
        // ADR-176 D3 : le carburant et la batterie gardés, bornés aux capacités de la definition quand elle est connue.
        // ADR-183 D3 : relue figée, elle le redit au corps qu'on lui crée.
        freezeCauses = dev.axion.entity.FreezeCauses.restore(stored.getBoolean(AssemblyTags.FROZEN),
                AssemblyTags.freezeCauses(stored));
        frozen = freezeCauses.frozen();
        frozenPending = frozen;
        pendingDrive = null;
        savedWheels = AssemblyTags.wheels(stored);
        wheelWear = new float[0];
        wearInit = false;
        wearPending = false;
        savedRetractions = AssemblyTags.retractions(stored);
        wheelRetraction = new float[0];
        retractionInit = false;
        retractionPending = false;
        savedEnergy = AssemblyTags.energy(stored);
        stores = null;
        energyPending = false;
        // ADR-204 D8 : le niveau de chaque propulseur direct, par nom.
        savedThrusters = AssemblyTags.thrusters(stored);
        // ADR-218 D6 : l'inverseur de la traction, par nom de bogie moteur ; rendu au natif quand ses bogies existent.
        savedRailReverse = AssemblyTags.railReverse(stored);
        railReversePending = !savedRailReverse.isEmpty();
        // ADR-214 D6, D7 : la température du moteur, des propulseurs et de l'air chaud, par clé ; renvoyée une fois au natif.
        savedTemperatures.clear();
        savedTemperatures.putAll(AssemblyTags.temperatures(stored));
        temperaturesPending = !savedTemperatures.isEmpty();
        thermalReports = new dev.axion.physics.ThermalReport[0];
        thermalTemperatures = new float[0];
        envelopeTemperatures = new float[0];
        wakeReduction = Float.NaN;
        envelopeReports = new dev.axion.physics.EnvelopeReport[0];
        // ADR-217 D7 : la masse que l'API tenait sur chaque charge, par nom.
        heldLoads.clear();
        heldLoads.putAll(AssemblyTags.loads(stored));
        // ADR-213 D7 : le niveau de chaque ballast, par nom ; reposé à la première lecture de la definition, avant le
        // premier pas.
        savedBallasts.clear();
        savedBallasts.putAll(AssemblyTags.ballasts(stored));
        ballastsDefinition = null;
        // ADR-216 D4 : la commande que l'API tenait sur chaque joint, par nom.
        heldJointCommands.clear();
        heldJointCommands.putAll(AssemblyTags.jointCommands(stored));
        jointSetpoints = Map.of();
        announceJointCommands();
        thrusterLevels = new float[0];
        thrusterThrust = new float[0];
        thrusterRpm = new float[0];
        thrustersInit = false;
        thrustersPending = false;
        savedState = PersistedState.read(stored).orElse(null);
        if (savedState != null) {
            System.arraycopy(savedState.linear(), 0, linearVelocity, 0, 3);
            System.arraycopy(savedState.angular(), 0, angularVelocity, 0, 3);
            sleeping = savedState.sleeping();
            List<BodyPose> bodies = new ArrayList<>(savedState.bodies().size());
            for (PersistedState.Body body : savedState.bodies()) {
                float[] r = body.rotation();
                bodies.add(new BodyPose(body.node(), body.x(), body.y(), body.z(),
                        new Quaternionf(r[0], r[1], r[2], r[3]), body.linear(), body.angular()));
            }
            secondaryBodies = List.copyOf(bodies);
        }
        custom = AssemblyTags.custom(stored, AxionEntities::maxCustomBytes, inert);
        // ADR-167 D7 : un contrôleur dont aucun mod ne s'enregistre plus reste attaché, inactif, et se dit (CAP-38).
        attachedControllers.clear();
        attachedControllers.addAll(AssemblyTags.controllers(stored));
        // ADR-171 D7 : les attaches posées, rétablies quand l'assembly entre au monde (onAddedToWorld).
        attachmentRecords.clear();
        attachmentRecords.addAll(AssemblyTags.attachments(stored));
        // Relus, ils partent aux joueurs dès la création du corps, comme une attache.
        controllersVersion = attachedControllers.isEmpty() ? 0 : 1;
        for (String id : attachedControllers) {
            if (dev.axion.definition.VehicleExtensions.current().controller(id).isEmpty()) {
                LOGGER.warn("AXION : E-7011 assembly {} — contrôleur « {} » gardé inactif : aucun mod ne l'enregistre",
                        getUUID(), id);
            }
        }
        custom.problem().ifPresent(problem ->
                LOGGER.warn("AXION : assembly {}, données personnalisées — {}", getUUID(), problem));
        // §22.2 : le corps sera recréé avec l'orientation sauvegardée (identité si absente).
        bodyRotation.set(AssemblyTags.rotation(stored));
        // ADR-241 D4 : le champ et l'état de dommage gardés, rendus au natif quand le corps est né.
        fieldRestorePending = !inert && FieldSaves.pending(stored);
        fieldRestoredAt = Long.MIN_VALUE;
        disabledSeats.clear();
    }

    /**
     * Le rappel par lequel passe tout retrait d'une entité ({@code setRemoved}, final) : enveloppé au serveur, pour
     * dire la sortie de l'assembly (ADR-187 D1, R-1777). {@code EntityLeaveLevelEvent} ne le dit pas : Forge l'émet à la
     * fin du suivi, qu'un tronçon qui se décharge perd avant que la raison du retrait soit posée.
     */
    @Override
    public void setLevelCallback(EntityInLevelCallback callback) {
        if (level().isClientSide()) {
            super.setLevelCallback(callback);
            return;
        }
        super.setLevelCallback(new EntityInLevelCallback() {
            @Override
            public void onMove() {
                callback.onMove();
            }

            @Override
            public void onRemove(RemovalReason reason) {
                // Avant le monde et avant le corps : l'assembly se lit encore.
                AssemblyEvents.removed(AxionEntity.this);
                callback.onRemove(reason);
            }
        });
    }

    /** L'assembly d'un autre monde dont celle-ci est la copie, jusqu'à ce que son entrée soit dite. */
    private AxionEntity originalElsewhere;

    @Override
    public void restoreFrom(Entity original) {
        super.restoreFrom(original);
        if (!level().isClientSide() && original instanceof AxionEntity assembly && assembly.level() != level()) {
            originalElsewhere = assembly;
        }
    }

    /** {@return l'assembly d'un autre monde que celle-ci recopie, ou {@code null} ; rendue une fois} */
    AxionEntity takeOriginalElsewhere() {
        AxionEntity original = originalElsewhere;
        originalElsewhere = null;
        return original;
    }

    /**
     * Entrée dans le monde : une assembly qui y entre encore inerte le dit, côté serveur.
     *
     * <p>Pas à la lecture de son NBT : {@code /axion spawn} lit l'entité depuis le NBT donné,
     * {@code axion:rot} compris, puis la lie avant de l'ajouter — elle n'a rien d'anormal à
     * signaler. Forge appelle ce crochet une fois par entité ajoutée, fraîche ou chargée
     * depuis le disque.
     */
    @Override
    public void onAddedToWorld() {
        super.onAddedToWorld();
        if (inert && !level().isClientSide()) {
            LOGGER.warn("AXION : assembly {} inerte — {}", getUUID(), inertReason);
        }
        if (!level().isClientSide()) {
            // R-1745 : présente dans le monde, son NBT fait foi ; le journal ne la recrée pas.
            JournalBridge.seen(getUUID());
            // ADR-171 D7 : ses attaches gardées se rétablissent, ou attendent l'autre extrémité.
            AttachmentRuntime attachments = AttachmentRuntime.current();
            if (attachments != null && !attachmentRecords.isEmpty()) {
                attachments.restoreLater(this);
            }
        }
    }

    /**
     * Suppression : une suppression explicite — tuée, retirée pour de bon — efface l'assembly du journal
     * latéral ; un déchargement de chunk ou un changement de dimension ne l'efface pas (ADR-153 D6).
     *
     * <p>Ici et non dans {@code onRemovedFromWorld} : Forge n'appelle ce dernier qu'à la fin du suivi de
     * l'entité, que n'a pas une entité supprimée pendant que son tronçon est caché. {@code kill()} et
     * {@code discard()} passent tous deux par cette méthode.
     */
    @Override
    public void remove(RemovalReason reason) {
        // ADR-158 D5, avant que l'entité ne soit marquée retirée : Minecraft ne demande plus alors de sortie.
        if (!level().isClientSide() && reason.shouldDestroy()) {
            for (Entity passenger : List.copyOf(getPassengers())) {
                eject(passenger, SeatEjection.Cause.ASSEMBLY_REMOVED);
            }
        }
        super.remove(reason);
        // ADR-189 D2 : les variantes d'échelle qu'elle tenait ne sont plus tenues par elle ; la dernière instance qui rend
        // une variante la retire.
        releaseScales();
        if (level().isClientSide()) {
            // ADR-171 D7 : ses attaches reçues ne valent plus pour les autres.
            RECEIVED_LINKS.remove(getId());
        }
        if (!level().isClientSide() && reason.shouldDestroy()) {
            JournalBridge.removed(getUUID());
        }
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        // Une assembly inerte est réécrite telle qu'elle a été lue (R-1710) : son orientation
        // n'est pas celle d'un corps simulé, elle n'a pas à en recevoir une. Liée mais pas encore
        // simulée depuis sa lecture, elle garde l'état que son NBT portait (ADR-153 D2).
        if (!inert && simulated) {
            persistedState().write(stored);
            PersistedState.putEngineRunning(stored, engineRunning);
        } else if (!inert) {
            AssemblyTags.putRotation(stored, bodyRotation);
        }
        AssemblyTags.putCustom(stored, custom);
        // ADR-183 D3 : le gel, tant qu'il dure.
        if (frozen) {
            stored.putBoolean(AssemblyTags.FROZEN, true);
        } else {
            stored.remove(AssemblyTags.FROZEN);
        }
        AssemblyTags.putFreezeCauses(stored, freezeCauses.list());
        // ADR-218 D10 : les sections et les aiguillages que l'API a réglés.
        if (railSections.isEmpty() && railSwitches.isEmpty()) {
            stored.remove(RAIL_CONTROLS);
        } else {
            CompoundTag controls = new CompoundTag();
            railSections.forEach((name, on) -> controls.putBoolean("section:" + name, on));
            railSwitches.forEach((name, branch) -> controls.putInt("switch:" + name, branch));
            stored.put(RAIL_CONTROLS, controls);
        }
        // ADR-175 D3 : la révision et l'empreinte de la definition à laquelle cet état est écrit.
        if (!inert) {
            java.util.Optional.ofNullable(document()).ifPresent(bound -> AssemblyTags.putRevision(stored,
                    dev.axion.definition.Revisions.of(bound.root()).revision(), bound.sha256()));
        }
        // ADR-189 D4 : le facteur d'échelle voulu ; à 1, la clé est retirée.
        if (!inert) {
            AssemblyTags.putScale(stored, wantedScale);
            AssemblyTags.putScaleCause(stored, scaleCause);
        }
        // ADR-194 D4 : le réglage de dessin, valeur par valeur.
        AssemblyTags.putView(stored, view);
        // ADR-211 D4 : les vitesses forcées par l'API.
        AssemblyTags.putForcedSpeeds(stored, forcedSpeeds.asMap());
        // A181 : l'échelle des distances propre posée par l'API.
        AssemblyTags.putOwnDistanceScales(stored, ownDistanceScales.asMap());
        // ADR-163 D2 : les variables gardées, si l'assembly en a déjà ; sinon, celles que son NBT portait restent.
        if (!inert && variables != null) {
            AssemblyTags.putVariables(stored, variables.persisted());
            AssemblyTags.putSeatVariables(stored, variables.persistedSeats());
        }
        // ADR-167 D7 : les modificateurs posés, si l'assembly en a déjà une table ; sinon, ceux que son NBT portait.
        if (!inert && parameters != null) {
            AssemblyTags.putParameters(stored, parameters.modifiers());
        }
        // ADR-167 D7, D9 : les contrôleurs attachés par l'API, relus à la lecture.
        if (!inert) {
            AssemblyTags.putControllers(stored, attachedControllers);
        }
        // ADR-176 D3 : le carburant et la batterie, tels que le natif les a rapportés ; sans énergie déclarée, la clé
        // gardée du NBT reste.
        if (!inert && energySpec().declared()) {
            AssemblyTags.putEnergy(stored, savedAmounts());
        }
        // ADR-204 D8 : le niveau suivi de chaque propulseur direct, par nom ; sans propulseur, la clé gardée reste.
        if (!inert && !thrusterNames().isEmpty()) {
            float[] tracked = trackedThrusterLevels();
            boolean[] direct = dev.axion.definition.Thrusters.direct(document().root());
            Map<String, Double> levels = new java.util.LinkedHashMap<>();
            List<String> names = thrusterNames();
            for (int rank = 0; rank < names.size() && rank < tracked.length; rank++) {
                if (direct[rank]) {
                    levels.put(names.get(rank), (double) tracked[rank]);
                }
            }
            AssemblyTags.putThrusters(stored, levels);
        }
        // ADR-218 D6 : l'inverseur de la traction, par nom de bogie moteur ; la clé gardée reste pour une assembly inerte.
        if (!inert) {
            AssemblyTags.putBogies(stored, railReverseToSave());
        }
        // ADR-214 D6, D7 : la température du moteur, des propulseurs et de l'air chaud, par clé ; sans, la clé gardée reste.
        if (!inert) {
            AssemblyTags.putTemperatures(stored, temperaturesToSave());
        }
        // ADR-217 D7 : la masse que l'API tient sur chaque charge, par nom ; celle d'une charge que la definition ne
        // déclare plus reste.
        if (!inert) {
            AssemblyTags.putLoads(stored, heldLoads);
            // ADR-213 D7 : le niveau de chaque ballast, par nom ; celui d'un ballast que la definition ne déclare plus
            // reste.
            Map<String, Double> ballasts = new java.util.TreeMap<>(savedBallasts);
            List<dev.axion.definition.Ballasts.Ballast> declared = declaredBallasts();
            for (int rank = 0; rank < declared.size() && rank < ballastLevels.length; rank++) {
                ballasts.put(declared.get(rank).name(), ballastLevels[rank]);
            }
            AssemblyTags.putBallasts(stored, ballasts);
            // ADR-216 D4 : la commande de l'API sur chaque joint, par nom.
            AssemblyTags.putJointCommands(stored, heldJointCommands);
        }
        // ADR-176 D4 : l'usure des pneus, par nom de roue ; celle d'une roue que la definition ne déclare plus reste.
        initWear();
        if (!inert && wearInit) {
            Map<String, Double> wear = new java.util.LinkedHashMap<>();
            List<String> names = wheelNodes();
            for (int rank = 0; rank < names.size(); rank++) {
                if (wheelWear[rank] > 0f) {
                    wear.put(names.get(rank), (double) wheelWear[rank]);
                }
            }
            savedWheels.forEach((name, value) -> {
                if (!names.contains(name) && value > 0.0) {
                    wear.put(name, value);
                }
            });
            AssemblyTags.putWheels(stored, wear);
        }
        // CAP-100 : la position de chaque roue escamotable, de même.
        initRetraction();
        if (!inert && retractionInit) {
            Map<String, Double> retractions = new java.util.LinkedHashMap<>();
            List<String> names = wheelNodes();
            for (int rank = 0; rank < names.size() && rank < wheelRetraction.length; rank++) {
                if (wheelRetraction[rank] > 0f) {
                    retractions.put(names.get(rank), (double) wheelRetraction[rank]);
                }
            }
            savedRetractions.forEach((name, value) -> {
                if (!names.contains(name) && value > 0.0) {
                    retractions.put(name, value);
                }
            });
            AssemblyTags.putRetractions(stored, retractions);
        }
        // ADR-174 D3 : l'état des nodes, par nom, une fois relu ; sinon, celui que son NBT portait reste.
        if (!inert && nodesRestored) {
            Seating seating = seating();
            if (seating != null) {
                java.util.Map<String, Integer> named = namedNodes();
                java.util.Map<String, String> names = new java.util.HashMap<>();
                named.forEach((name, node) -> names.putIfAbsent(String.valueOf(node), name));
                java.util.Set<String> targets = seating.swapTargets().keySet();
                java.util.Map<String, AssemblyTags.SavedNode> current = new java.util.LinkedHashMap<>();
                named.forEach((name, node) -> {
                    dev.axion.net.NodeStates.State state = nodeStates.of(node);
                    if (state != null) {
                        current.put(name, new AssemblyTags.SavedNode(state.hidden(), state.emissive(), state.color(),
                                state.swapped() < 0 ? null : names.get(String.valueOf(state.swapped())),
                                state.causes()));
                    } else if (targets.contains(name)) {
                        // Un remplaçant montré : gardé tel, pour que la relecture ne le recache pas.
                        current.put(name, new AssemblyTags.SavedNode(false, Float.NaN, null, null, List.of()));
                    }
                });
                AssemblyTags.putNodes(stored, current, named.keySet());
            }
        }
        // ADR-171 D7 : les attaches posées, vivantes ou suspendues, avec la longueur de leur dernier tick.
        if (!inert) {
            AttachmentRuntime attachments = AttachmentRuntime.current();
            if (attachments != null) {
                attachments.refreshLengths(this);
            }
            AssemblyTags.putAttachments(stored, attachmentRecords);
        }
        if (!inert) {
            saveField();
        }
        AssemblyTags.restore(stored, tag);
        // 22.5.2 : chaque sauvegarde part aussi au journal latéral, filet de sécurité si vanilla perd l'entité.
        JournalBridge.saved(this, stored);
    }

    /** Chez le client, les données de mods que le serveur a envoyées (ADR-190 D3). */
    private final dev.axion.entity.ReceivedCustomData receivedData = new dev.axion.entity.ReceivedCustomData();

    /** Les espaces de noms trop gros pour partir, déjà journalisés. */
    private final java.util.Set<String> unsentData = new java.util.HashSet<>();

    /**
     * {@return les données personnalisées des mods (ADR-153 D7)} Au serveur, sur le thread autoritatif, en lecture
     * seule pour une assembly inerte ; une écriture d'un espace de noms envoyé aux clients part à la fin du tick. Au
     * client, ce qu'il a reçu, en lecture seule (ADR-190 D3).
     */
    CustomData customData() {
        if (level().isClientSide()) {
            return receivedData;
        }
        return new dev.axion.entity.SyncedCustomData(custom, ContentListeners.syncedNamespaces()::contains,
                AxionEntities::maxSyncedCustomBytes,
                namespace -> dev.axion.forge.net.AxionNetwork.customDataChanged(this, namespace));
    }

    /**
     * {@return ce qui d'un espace de noms envoyé part maintenant aux clients (ADR-190 D3) : ses octets, ou le fait qu'il
     * n'y en a pas} Une valeur au-delà de {@code net.max_synced_custom_bytes}, relue d'une sauvegarde, ne part pas ; le
     * journal le dit une fois.
     *
     * @param namespace l'espace de noms
     */
    public dev.axion.net.CustomDataMessage.Entry syncedData(String namespace) {
        int max = AxionEntities.maxSyncedCustomBytes();
        byte[] value = dev.axion.entity.SyncedCustomData.sendable(custom, namespace, max).orElse(null);
        if (value == null && custom.get(namespace).isPresent() && unsentData.add(namespace)) {
            LOGGER.warn("AXION : assembly {}, données de « {} » au-delà de net.max_synced_custom_bytes ({} octets) :"
                    + " gardées, elles ne partent pas aux clients", getUUID(), namespace, max);
        }
        return new dev.axion.net.CustomDataMessage.Entry(getId(), namespace, value);
    }

    /** {@return les données qu'un client reçoit quand il commence à suivre cette assembly (ADR-190 D3)} */
    public List<dev.axion.net.CustomDataMessage.Entry> syncedData() {
        return ContentListeners.syncedNamespaces().stream().sorted()
                .filter(namespace -> custom.get(namespace).isPresent())
                .map(this::syncedData)
                .toList();
    }

    /**
     * Pose chez le client ce que le serveur annonce d'un espace de noms (ADR-190 D3).
     *
     * @return vrai si cela change ce qui se lit
     */
    boolean receiveCustomData(String namespace, byte[] data) {
        return receivedData.receive(namespace, data);
    }

    /** {@return l'état que le NBT garde au schéma 3, au dernier tick simulé (serveur, ADR-153 D2)} */
    PersistedState persistedState() {
        // ADR-175 D1 : chaque corps et chaque joint s'écrit avec son nom, d'après la definition de l'assembly.
        List<String> nodeNames = heldNodeNames();
        List<String> jointNames = StateMatching.jointNames(
                java.util.Optional.ofNullable(document()).map(Definition::root).orElse(null), jointFlags.length);
        List<PersistedState.Body> bodies = new ArrayList<>(secondaryBodies.size());
        for (BodyPose body : secondaryBodies) {
            Quaternionf r = body.rotation();
            bodies.add(new PersistedState.Body(body.node(),
                    body.node() >= 0 && body.node() < nodeNames.size() ? nodeNames.get(body.node()) : null,
                    body.x(), body.y(), body.z(), new float[] {r.x, r.y, r.z, r.w}, body.linear().clone(),
                    body.angular().clone()));
        }
        List<PersistedState.Joint> joints = new ArrayList<>(jointFlags.length);
        for (int i = 0; i < jointFlags.length; i++) {
            joints.add(new PersistedState.Joint(
                    (jointFlags[i] & JointState.BROKEN) != 0, i < jointMisalignment.length ? jointMisalignment[i] : 0f,
                    jointNames == null ? null : jointNames.get(i), jointMotorPosition(i)));
        }
        return new PersistedState(
                new double[] {getX(), getY(), getZ()},
                new float[] {bodyRotation.x, bodyRotation.y, bodyRotation.z, bodyRotation.w},
                linearVelocity.clone(),
                angularVelocity.clone(),
                sleeping,
                List.copyOf(bodies),
                List.copyOf(joints),
                WalkState.of(walkState, legSpec().legs(), legSpec().gaits()));
    }

    @Override
    public Packet<ClientGamePacketListener> getAddEntityPacket() {
        // Le paquet de Forge transporte les données d'apparition ; celui de
        // Minecraft les ignorerait.
        return NetworkHooks.getEntitySpawningPacket(this);
    }

    /**
     * {@code S2C_AssemblySpawn} (ADR-150 D2) : la definition, l'état inerte et la transformation
     * complète — l'orientation et l'emprise ; la position est celle de l'apparition de Minecraft.
     */
    @Override
    public void writeSpawnData(FriendlyByteBuf buffer) {
        boolean bounded = hasPhysicalBounds();
        AssemblyTags.writeSpawn(buffer, new AssemblyTags.SpawnState(definitionId, inert, new Quaternionf(bodyRotation),
                bounded ? new Vector3f(boundsMin) : null, bounded ? new Vector3f(boundsMax) : null));
    }

    @Override
    public void readSpawnData(FriendlyByteBuf buffer) {
        AssemblyTags.SpawnState state = AssemblyTags.readSpawn(buffer);
        definitionId = state.definitionId();
        inert = state.inert();
        // L'assembly apparaît telle qu'elle est, jusqu'à son premier snapshot.
        rotation.set(state.rotation());
        rotationO.set(state.rotation());
        if (state.boundsMin() != null && state.boundsMax() != null) {
            boundsMin.set(state.boundsMin());
            boundsMax.set(state.boundsMax());
            setBoundingBox(makeBoundingBox());
        }
    }

    /** Les coups reçus, convertis en impacts : envoyés au natif au prochain tick, une fois chacun (R-705). */
    private final List<DamageIntake.Hit> pendingHits = new ArrayList<>();

    /** Le centre de la dernière explosion dont cette assembly est dans la portée, et le tick où elle a éclaté. */
    private Vec3 explosionCenter;
    private long explosionTick = Long.MIN_VALUE;

    /** Retient le centre d'une explosion qui va frapper l'assembly ce tick (serveur) : {@code hurt} le reprend. */
    void noteExplosion(Vec3 center, long tick) {
        explosionCenter = center;
        explosionTick = tick;
    }

    /**
     * {@return le centre de l'explosion qui éclate ce tick, ou {@code null}} Un centre vaut pour un seul coup : le suivant en
     * attend un nouveau.
     */
    Vec3 takeExplosionCenter(long tick) {
        Vec3 center = explosionTick == tick ? explosionCenter : null;
        explosionCenter = null;
        explosionTick = Long.MIN_VALUE;
        return center;
    }

    /** Le bloc dont {@code hurt} reçoit le coup, le temps de ce coup (serveur) ; {@code null} hors de là. */
    private BlockHarm.Contact blockContact;

    /** Laisse un bloc agir sur l'assembly (serveur) : ce que {@code hurt} reçoit pendant ce temps vient de lui. */
    void harmedBy(BlockHarm.Contact contact, Runnable harm) {
        blockContact = contact;
        try {
            harm.run();
        } finally {
            blockContact = null;
        }
    }

    /** {@return le bloc dont vient le coup en cours, ou {@code null}} */
    BlockHarm.Contact blockContact() {
        return blockContact;
    }

    private static final int MAX_PENDING_HITS = 256;

    /**
     * Un coup de Minecraft sur l'assembly (serveur, R-705) : flèche, épée, explosion, feu, lave — tout ce qui appelle
     * {@code hurt} — devient un impact que le natif répartit sur les parts (C-35), jamais une santé de plus d'entité. Le type
     * de dégâts décide du profil (R-1120) ; ce qui contourne l'invulnérabilité ({@code /kill}, le vide) reste à Minecraft.
     * Vrai si le coup a été pris : une flèche s'y plante, une épée y porte.
     */
    @Override
    public boolean hurt(net.minecraft.world.damagesource.DamageSource source, float amount) {
        if (level().isClientSide() || isRemoved()) {
            return false;
        }
        if (source.is(net.minecraft.tags.DamageTypeTags.BYPASSES_INVULNERABILITY)) {
            return super.hurt(source, amount);
        }
        if (isInvulnerableTo(source) || isInert() || !(amount > 0f)) {
            return false;
        }
        DamageIntake.Hit hit = DamageIntake.convert(this, source, amount);
        if (hit == null) {
            return false;
        }
        queueHit(hit);
        return true;
    }

    /**
     * Met un coup en file pour le prochain tick (serveur) : un coup de Minecraft, ou un impact de l'API (ADR-243 D5). Un corps
     * qui tarde à naître ne laisse pas la file grossir sans borne : le plus ancien cède, et son ticket, s'il en a un, est
     * résolu {@code LOST}.
     *
     * @param hit le coup
     */
    void queueHit(DamageIntake.Hit hit) {
        if (pendingHits.size() >= MAX_PENDING_HITS) {
            DamageIntake.Hit dropped = pendingHits.remove(0);
            dev.axion.forge.DamageHub.lost(dropped);
        }
        pendingHits.add(hit);
    }

    /** La santé que l'API a demandé de poser, {@code {rang, fraction}} : envoyée au natif au prochain tick (ADR-243 D6). */
    private final List<float[]> pendingPartHealth = new ArrayList<>();

    /**
     * Demande de poser la santé d'une part (serveur, ADR-243 D6) : la plus récente demande pour une part l'emporte.
     *
     * @param rank le rang de la part dans le {@code DEFN}
     * @param fraction la santé voulue, de 0 à 1
     */
    void queuePartHealth(int rank, float fraction) {
        pendingPartHealth.removeIf(request -> (int) request[0] == rank);
        pendingPartHealth.add(new float[] {rank, fraction});
    }

    /** {@return les demandes de santé en attente, une seule fois (serveur, ADR-243 D6)} */
    List<float[]> takePartHealth() {
        if (pendingPartHealth.isEmpty()) {
            return List.of();
        }
        List<float[]> taken = List.copyOf(pendingPartHealth);
        pendingPartHealth.clear();
        return taken;
    }

    /** {@return les coups reçus depuis le dernier tick, une seule fois (serveur, R-705)} */
    List<DamageIntake.Hit> takeHits() {
        if (pendingHits.isEmpty()) {
            return List.of();
        }
        List<DamageIntake.Hit> taken = List.copyOf(pendingHits);
        pendingHits.clear();
        return taken;
    }

    @Override
    public boolean isPickable() {
        // Visée du client (`GameRenderer.pick`) : sans cela, le réticule la traverse et elle ne
        // peut être ni frappée ni utilisée. Les sélecteurs de commande (`@e[...]`, donc
        // `/axion remove`) n'en dépendent pas : `EntitySelector` ne l'appelle jamais (bytecode
        // de Minecraft 1.20.1 lu le 2026-10-15).
        return !isRemoved();
    }

    /**
     * {@return la révision de la definition que cette instance tient (ADR-175 D3), 1 si elle n'en tient pas ou n'en
     * déclare pas}
     */
    public int definitionRevision() {
        dev.axion.definition.HeldDefinition tenue = held();
        return tenue == null ? 1 : dev.axion.definition.Revisions.of(tenue.definition().root()).revision();
    }

    /** {@return l'identifiant de la definition, ou ce qu'on sait d'une definition inconnue} */
    public String definitionId() {
        if (level() != null && level().isClientSide()) {
            held();
        }
        return definitionId;
    }

    /** {@return vrai si l'entité n'est liée à aucune definition} */
    public boolean isInert() {
        return inert;
    }

    /**
     * {@return le libellé affiché avec les hitbox vanilla}
     *
     * <p>« hitbox provisoire » tant que la hitbox n'est pas l'emprise physique du corps
     * (R-702) : avant le premier tick simulé, ou pour une assembly sans corps.
     */
    public Component debugLabel() {
        return Component.literal(definitionId
                + (inert ? " — inerte" : "")
                + (hasPhysicalBounds() ? "" : " — hitbox provisoire"));
    }
}
