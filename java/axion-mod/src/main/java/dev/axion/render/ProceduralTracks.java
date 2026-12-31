package dev.axion.render;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.axion.definition.EnergySpec;
import dev.axion.api.vehicle.DriverInput;
import dev.axion.api.vehicle.VehicleView;
import dev.axion.api.vehicle.WheelView;
import dev.axion.definition.Variables;
import dev.axion.definition.VehicleExtensions;
import dev.axion.entity.VehicleSnapshot;
import dev.axion.net.AssemblyState;
import dev.axion.net.Interpolation;
import dev.axion.net.ServerClock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Le bloc {@code procedural} d'une definition (§18.3, ADR-159 D9, ADR-163 D1), évalué au client depuis l'état
 * répliqué. Logique pure, sans natif ni Minecraft : l'appelant lit le monde et le passe dans un {@link Frame}.
 *
 * <p>Ce jeu évalue les sources A.4 suivantes ; {@code <roue>} est le node d'une roue de {@code wheels},
 * {@code <siège>} le nom d'un siège de {@code seats} :
 *
 * <ul>
 *   <li>{@code wheel.<roue>.spin_angle} (rad, intégré au rendu), {@code .steer_angle} (rad), {@code .compression}
 *       (fraction du débattement), {@code .on_ground} (0 ou 1) ;</li>
 *   <li>{@code vehicle.speed} et {@code vehicle.forward_speed} (m/s, la seconde le long de l'avant, négative en
 *       reculant), {@code vehicle.throttle}, {@code .brake}, {@code .handbrake} (0 à 1), {@code vehicle.steer}
 *       (-1 à 1, positive à droite : la direction après sa vitesse de braquage, celle que les roues suivent) ;</li>
 *   <li>{@code engine.rpm} (tr/min), {@code engine.load} (0 à 1), {@code engine.running} (0 ou 1) ;</li>
 *   <li>{@code transmission.gear} (rang, négatif en marche arrière), {@code transmission.shifting} (0 ou 1) ;</li>
 *   <li>{@code seat.<siège>.occupied} (0 ou 1) ; au schéma 14, pour un siège qui demande le regard,
 *       {@code seat.<siège>.look_yaw} (radians, positif à droite) et {@code .look_pitch} (positif vers le haut) dans
 *       le repère du siège (ADR-208 D4) ;</li>
 *   <li>{@code time.seconds} (secondes de l'horloge du serveur) ;</li>
 *   <li>{@code var.<variable>} : une variable de contenu (ADR-163 D2), celle que le joueur a reçue, ou son défaut
 *       tant qu'il ne l'a pas reçue — elle ne part pas à lui ({@code replicate}) ou rien n'est encore arrivé ;</li>
 *   <li>{@code input.<axe>} : la position d'un axe de siège (ADR-208 D1), lue à la variable qui la tient, au siège qui
 *       déclare l'axe ;</li>
 *   <li>{@code world.time} (heure du jour : 0 à minuit, 0,5 à midi), {@code world.sky_light} (lumière du ciel au
 *       bloc de l'assembly, 0 à 15, sans l'heure), {@code world.rain} (0 à 1).</li>
 * </ul>
 *
 * <p>Une piste de toute autre source, ou mal formée, est ignorée, et dite une seule fois au journal : les autres
 * familles viennent avec leur producteur.
 *
 * <p>La valeur d'une piste est sa source, ramenée dans {@code [0, period)} si la piste a une période, passée par
 * {@code map} (courbe par morceaux, tenue à ses bouts), multipliée par {@code scale}, puis bornée par {@code clamp},
 * le tout en double (ADR-163 D3). Une piste à {@code gate} ne vaut que tant que cette source dépasse 0,5 ; fermée,
 * elle vaut 0 — pose au repos, nœud caché ou éteint. Une piste à {@code smoothing} suit sa valeur par un lissage
 * exponentiel de cette constante de temps, en secondes de l'horloge du serveur, porte comprise : une lampe qui s'éteint
 * s'estompe.
 *
 * <p>Les canaux : {@code rotation} et {@code translation} (axe {@code x}, {@code y} ou {@code z}) font le delta d'un
 * nœud ; {@code visibility}, {@code emissive} et {@code color} (axe {@code r}, {@code g} ou {@code b}) son apparence
 * ({@link Pose#looks}). Un nœud n'est dessiné que si chacune de ses pistes de visibilité dépasse 0,5 ; ses pistes
 * d'émission et de couleur se multiplient, à partir de 1, et ne descendent pas sous 0. Plusieurs pistes sur un node
 * s'ajoutent en translation et se composent en rotation dans l'ordre de leur déclaration : la suivante tourne dans
 * le repère de la précédente, le braquage se déclare donc avant la rotation de la roue. Un angle est ramené dans
 * {@code [-π, π]} avant d'être composé : une rotation menée par {@code time.seconds} reste exacte après des jours.
 */
public final class ProceduralTracks {

    /** Aucune piste. */
    public static final ProceduralTracks NONE =
            new ProceduralTracks(new Track[0], new int[0], new double[0], EnergySpec.NONE, new JsonObject(),
                    new Track[0], List.of());

    /** Flottants d'un delta : translation x, y, z, puis rotation x, y, z, w. */
    public static final int DELTA_FLOATS = 7;

    /** Flottants de l'apparence d'un nœud (ADR-163 D3) : visibilité (0 ou 1), émission, teinte r, g, b. */
    public static final int LOOK_FLOATS = 7;

    /** Le canal d'une piste. */
    private enum Channel {
        ROTATION, TRANSLATION, VISIBILITY, EMISSIVE, COLOR, TEXTURE_U, TEXTURE_V, ADDON
    }

    /**
     * Ce qu'une piste lit, ou ce qui l'ouvre.
     *
     * @param source la grandeur lue
     * @param index rang de la roue, du siège ou de la variable, 0 pour une autre source
     * @param seat pour une variable par siège, le siège nommé ({@code var.<nom>.<siège>}) ;
     *     {@link Variables.Reading#READER} : celui du lecteur (ADR-174 D2)
     */
    private record Reading(Source source, int index, int seat, String addon, String name) {

        Reading(Source source, int index) {
            this(source, index, Variables.Reading.READER, null, null);
        }

        Reading(Source source, int index, int seat) {
            this(source, index, seat, null, null);
        }

        Reading(Source source, int index, int seat, String addon) {
            this(source, index, seat, addon, null);
        }
    }

    /** Ce qu'une source lit. Celles d'une roue ou d'un siège portent un rang. */
    private enum Source {
        WHEEL_SPIN, WHEEL_STEER, WHEEL_COMPRESSION, WHEEL_ON_GROUND, WHEEL_WEAR, WHEEL_RETRACTION,
        SPEED, FORWARD_SPEED, THROTTLE, BRAKE, STEER, HANDBRAKE, WET, HELD, INPUT_PITCH, INPUT_ROLL, INPUT_YAW,
        RPM, LOAD, RUNNING, ENGINE_TEMPERATURE,
        FUEL, FUEL_RATIO, BATTERY, STORE_AMOUNT, STORE_RATIO,
        MOTOR_RPM, MOTOR_POWER,
        THRUSTER_THRUST, THRUSTER_RATIO, THRUSTER_IMMERSION, THRUSTER_TEMPERATURE, THRUSTER_INGESTED,
        THRUSTER_COLLECTIVE, THRUSTER_TILT_PITCH, THRUSTER_TILT_ROLL, THRUSTER_RPM,
        WAKE,
        LOAD_MASS, LOAD_LEVEL, BALLAST_LEVEL,
        MOVING_SURFACE_SPEED, MOVING_SURFACE_TRAVEL,
        LEG_ON_GROUND, LEG_PHASE, LEGS_GAIT, LEGS_SPEED,
        BALANCE_FALLEN, BALANCE_LEAN_TARGET,
        RAIL_ON_TRACK, BOGIE_SPEED, BOGIE_TRAVEL, BOGIE_GRADE, BOGIE_CURVATURE, BOGIE_DERAILED, BOGIE_SECTION,
        SURFACE_DEFLECTION, SURFACE_ALPHA, SURFACE_LIFT, SURFACE_STALLED,
        ENVELOPE_TEMPERATURE, ENVELOPE_LIFT,
        TRACK_SPEED, TRACK_TRAVEL, TRACK_ON_GROUND, TRACK_SLIP, TRACK_SLIP_LATERAL, TRACK_LOAD, TRACK_COMPRESSION,
        BODY_LINEAR_SPEED, BODY_ANGULAR_SPEED, BODY_YAW, BODY_PITCH, BODY_ROLL, BODY_ON_GROUND, BODY_IN_FLUID,
        BODY_VERTICAL_SPEED, BODY_ALTITUDE, BODY_IMMERSION, BODY_AIRSPEED, BODY_ANGLE_OF_ATTACK, BODY_SIDESLIP,
        BODY_DEPTH, BODY_FLUID_DENSITY,
        ENV_WIND_X, ENV_WIND_Y, ENV_WIND_Z, ENV_WIND_SPEED, ENV_AIR_DENSITY, ENV_AIR_TEMPERATURE,
        JOINT_POSITION, JOINT_VELOCITY, JOINT_FORCE, JOINT_TORQUE, JOINT_JAMMED, JOINT_BROKEN, JOINT_COMMAND,
        GEAR, SHIFTING,
        SEAT_OCCUPIED, SEAT_LOOK_YAW, SEAT_LOOK_PITCH,
        SENSOR_COUNT,
        ATTACH_LENGTH, ATTACH_TENSION, ATTACHED, SOCKET_MISALIGNMENT,
        SECONDS,
        VARIABLE,
        WORLD_TIME, SKY_LIGHT, RAIN,
        // ADR-239 D6 : les statistiques du champ de déformation d'une région ou d'une part (14.8, R-1260).
        REGION_MEAN_DISP, REGION_MAX_DISP, REGION_MAX_STRAIN, REGION_VERSION,
        DEFORM_MEAN_DISP, DEFORM_MAX_DISP, DEFORM_MAX_STRAIN,
        ADDON
    }

    /**
     * Une piste valide.
     *
     * @param slot rang de son node dans {@link #nodes} ; pour le canal d'un mod, le rang du node dans l'asset
     * @param channel son canal
     * @param axis axe, de 0 à 2 : x, y, z, ou r, g, b pour {@code color} ; 0 pour {@code visibility} et
     *     {@code emissive}
     * @param reading ce qu'elle lit
     * @param scale multiplicateur
     * @param mapX abscisses de la courbe, strictement croissantes, ou {@code null}
     * @param mapY ordonnées de la courbe, ou {@code null}
     * @param low borne basse
     * @param high borne haute
     * @param period période de la source, 0 sans
     * @param smoothing constante de temps du lissage, en secondes, 0 sans
     * @param gate ce qui l'ouvre, {@code null} sans
     * @param sink pour {@link Channel#ADDON}, le canal du mod ; {@code null} sinon
     */
    private record Track(int slot, Channel channel, int axis, Reading reading, double scale, double[] mapX,
            double[] mapY, double low, double high, double period, double smoothing, Reading gate, String sink) {}

    /**
     * Ce qu'une piste remet au canal d'un mod (ADR-190 D2).
     *
     * @param channel le canal, {@code <modId>:<nom>}
     * @param node le node qu'elle nomme, rang dans l'asset
     * @param value sa valeur à cette image
     */
    public record Sent(String channel, int node, double value) {}

    /**
     * Les deltas et l'apparence d'une image, à pousser au natif.
     *
     * @param nodes les nodes, rangs dans l'asset
     * @param deltas {@link #DELTA_FLOATS} flottants par node
     * @param looks {@link #LOOK_FLOATS} flottants par node, ou {@code null} si aucune piste ne pilote l'apparence : un
     *     nœud que rien ne pilote ne coûte rien de plus
     */
    public record Pose(int[] nodes, float[] deltas, float[] looks) {

        /**
         * Des deltas sans apparence.
         *
         * @param nodes les nodes
         * @param deltas leurs deltas
         */
        public Pose(int[] nodes, float[] deltas) {
            this(nodes, deltas, null);
        }
    }

    /**
     * Ce qu'une assembly garde d'une image à l'autre pour ses pistes lissées (ADR-163 D3) : la valeur de chacune et
     * l'instant de la dernière image. Une par assembly, sur le thread de rendu.
     */
    public static final class State {

        private double[] values = new double[0];
        private double lastSeconds = Double.NaN;
        /** De même pour les pistes des canaux de mods, évaluées à part, quand l'assembly est dessinée. */
        private double[] sent = new double[0];
        private double sentSeconds = Double.NaN;
    }

    /**
     * Ce qu'une image donne à lire aux pistes (ADR-163 D1).
     *
     * @param wheels état de chaque roue, dans l'ordre de la definition
     * @param spinAngles angle de chaque roue, voir {@link Spin#advance}
     * @param vehicle état du véhicule et vitesse du corps racine
     * @param variables variables de contenu reçues
     * @param seats occupation de chaque siège, dans l'ordre de la definition
     * @param seconds temps de l'horloge du serveur, en secondes
     * @param worldTime heure du jour, 0 à minuit, 0,5 à midi
     * @param skyLight lumière du ciel au bloc de l'assembly, de 0 à 15
     * @param rain pluie, de 0 à 1
     * @param sockets pour chaque socket, dans l'ordre de la definition, {@link #SOCKET_READINGS} valeurs : attaché
     *     (0 ou 1), longueur de la corde en blocs, tension en newtons, désalignement en blocs (ADR-171 D7)
     * @param seat le siège du lecteur — celui qu'occupe le joueur local —, -1 sans : ce que lit {@code var.<nom>}
     *     d'une variable par siège (ADR-174 D2)
     * @param sensors ce que compte chaque capteur déclaré : la source {@code sensor.<nom>.count} (ADR-174 D5)
     * @param parameters les paramètres de l'instance, que seule la vue d'une source d'addon lit (ADR-190 D1) ;
     *     construits à la première lecture
     * @param motion les corps et les joints, que lisent {@code body.*} et {@code joint.*} (ADR-204 D5) ; construits à
     *     la première lecture
     * @param received les lectures que le serveur a envoyées (ADR-204 D6), par nom de source : chez un passager, elles
     *     priment sur ce que {@code motion} ne sait pas ; vide ailleurs
     * @param gazes le regard de chaque siège qui le demande, deux flottants par siège — lacet puis tangage, en
     *     radians — et {@code NaN} quand il n'est pas connu ici : chez un passager, la lecture reçue sert alors ;
     *     vide sans (ADR-208 D4)
     */
    public record Frame(List<Interpolation.WheelPose> wheels, double[] spinAngles, Interpolation.VehiclePose vehicle,
            AssemblyState.VariableValues variables, boolean[] seats, double seconds, float worldTime, float skyLight,
            float rain, double[] sockets, int seat, AssemblyState.SensorCounts sensors,
            Supplier<ParameterValues> parameters, Supplier<Motion> motion, Map<String, Float> received,
            float[] gazes) {

        /**
         * Un cadre sans corps ni joint connus.
         *
         * @param wheels état de chaque roue
         * @param spinAngles angle de chaque roue
         * @param vehicle état du véhicule
         * @param variables variables reçues
         * @param seats occupation de chaque siège
         * @param seconds temps du serveur, en secondes
         * @param worldTime heure du jour
         * @param skyLight lumière du ciel
         * @param rain pluie
         * @param sockets lectures des sockets
         * @param seat le siège du lecteur, -1 sans
         * @param sensors comptes des capteurs
         * @param parameters les paramètres de l'instance
         */
        public Frame(List<Interpolation.WheelPose> wheels, double[] spinAngles, Interpolation.VehiclePose vehicle,
                AssemblyState.VariableValues variables, boolean[] seats, double seconds, float worldTime,
                float skyLight, float rain, double[] sockets, int seat, AssemblyState.SensorCounts sensors,
                Supplier<ParameterValues> parameters) {
            this(wheels, spinAngles, vehicle, variables, seats, seconds, worldTime, skyLight, rain, sockets, seat,
                    sensors, parameters, () -> Motion.NONE, Map.of(), new float[0]);
        }

        /**
         * {@return ce cadre, avec les corps et les joints de l'assembly (ADR-204 D5) et les lectures reçues (D6)}
         *
         * @param bodies les construit à la première lecture
         * @param readings les lectures reçues du serveur, par nom de source ; vide ailleurs que chez un passager
         */
        public Frame withMotion(Supplier<Motion> bodies, Map<String, Float> readings) {
            return new Frame(wheels, spinAngles, vehicle, variables, seats, seconds, worldTime, skyLight, rain, sockets,
                    seat, sensors, parameters, once(bodies), Map.copyOf(readings), gazes);
        }

        /**
         * {@return ce cadre, avec le regard connu ici de chaque siège (ADR-208 D4)}
         *
         * @param next deux flottants par siège, lacet puis tangage, {@code NaN} inconnu
         */
        public Frame withGazes(float[] next) {
            return new Frame(wheels, spinAngles, vehicle, variables, seats, seconds, worldTime, skyLight, rain, sockets,
                    seat, sensors, parameters, motion, received, next.clone());
        }

        /**
         * {@return un fournisseur qui ne construit qu'une fois, à la première lecture, puis rend la même valeur} Un cadre
         * appartient à un instant et à un fil : chaque source {@code body.*} ou {@code joint.*} lue relisait sinon tous
         * les corps et les joints (relevé du 2026-12-13, tranche 4 d'ADR-204 : un contrôleur qui lisait deux sources
         * dépassait son budget).
         */
        static <T> Supplier<T> once(Supplier<T> build) {
            java.util.Objects.requireNonNull(build, "build");
            return new Supplier<>() {
                private T built;
                private boolean done;

                @Override
                public T get() {
                    if (!done) {
                        built = build.get();
                        done = true;
                    }
                    return built;
                }
            };
        }

        /**
         * Un cadre sans paramètres.
         *
         * @param wheels état de chaque roue
         * @param spinAngles angle de chaque roue
         * @param vehicle état du véhicule
         * @param variables variables reçues
         * @param seats occupation de chaque siège
         * @param seconds temps du serveur, en secondes
         * @param worldTime heure du jour
         * @param skyLight lumière du ciel
         * @param rain pluie
         * @param sockets lectures des sockets
         * @param seat le siège du lecteur, -1 sans
         * @param sensors comptes des capteurs
         */
        public Frame(List<Interpolation.WheelPose> wheels, double[] spinAngles, Interpolation.VehiclePose vehicle,
                AssemblyState.VariableValues variables, boolean[] seats, double seconds, float worldTime,
                float skyLight, float rain, double[] sockets, int seat, AssemblyState.SensorCounts sensors) {
            this(wheels, spinAngles, vehicle, variables, seats, seconds, worldTime, skyLight, rain, sockets, seat,
                    sensors, () -> ParameterValues.NONE);
        }

        /**
         * {@return ce cadre, avec les paramètres de l'instance (ADR-190 D1)}
         *
         * @param values les construit à la première lecture
         */
        public Frame withParameters(Supplier<ParameterValues> values) {
            return new Frame(wheels, spinAngles, vehicle, variables, seats, seconds, worldTime, skyLight, rain, sockets,
                    seat, sensors, once(values), motion, received, gazes);
        }

        /**
         * Un cadre sans capteur compté.
         *
         * @param wheels état de chaque roue
         * @param spinAngles angle de chaque roue
         * @param vehicle état du véhicule
         * @param variables variables reçues
         * @param seats occupation de chaque siège
         * @param seconds temps du serveur, en secondes
         * @param worldTime heure du jour
         * @param skyLight lumière du ciel
         * @param rain pluie
         * @param sockets lectures des sockets
         * @param seat le siège du lecteur, -1 sans
         */
        public Frame(List<Interpolation.WheelPose> wheels, double[] spinAngles, Interpolation.VehiclePose vehicle,
                AssemblyState.VariableValues variables, boolean[] seats, double seconds, float worldTime,
                float skyLight, float rain, double[] sockets, int seat) {
            this(wheels, spinAngles, vehicle, variables, seats, seconds, worldTime, skyLight, rain, sockets, seat,
                    AssemblyState.SensorCounts.NONE);
        }

        /**
         * Un cadre sans lecteur assis.
         *
         * @param wheels état de chaque roue
         * @param spinAngles angle de chaque roue
         * @param vehicle état du véhicule
         * @param variables variables reçues
         * @param seats occupation de chaque siège
         * @param seconds temps du serveur, en secondes
         * @param worldTime heure du jour
         * @param skyLight lumière du ciel
         * @param rain pluie
         * @param sockets lectures des sockets
         */
        public Frame(List<Interpolation.WheelPose> wheels, double[] spinAngles, Interpolation.VehiclePose vehicle,
                AssemblyState.VariableValues variables, boolean[] seats, double seconds, float worldTime,
                float skyLight, float rain, double[] sockets) {
            this(wheels, spinAngles, vehicle, variables, seats, seconds, worldTime, skyLight, rain, sockets, -1);
        }

        /**
         * {@return ce cadre, lu depuis ce siège (ADR-174 D2)}
         *
         * @param reader le siège du lecteur, -1 sans
         */
        public Frame from(int reader) {
            return new Frame(wheels, spinAngles, vehicle, variables, seats, seconds, worldTime, skyLight, rain, sockets,
                    reader, sensors, parameters, motion, received, gazes);
        }

        /**
         * {@return ce cadre, avec ce que comptent les capteurs (ADR-174 D5)}
         *
         * @param counts le compte de chaque capteur déclaré
         */
        public Frame withSensors(AssemblyState.SensorCounts counts) {
            return new Frame(wheels, spinAngles, vehicle, variables, seats, seconds, worldTime, skyLight, rain, sockets,
                    seat, counts, parameters, motion, received, gazes);
        }

        /** Les lectures d'un socket dans {@link #sockets} : attaché, longueur, tension, désalignement. */
        public static final int SOCKET_READINGS = 4;

        /**
         * Un cadre sans attache.
         *
         * @param wheels état de chaque roue
         * @param spinAngles angle de chaque roue
         * @param vehicle état du véhicule
         * @param variables variables reçues
         * @param seats occupation de chaque siège
         * @param seconds temps du serveur, en secondes
         * @param worldTime heure du jour
         * @param skyLight lumière du ciel
         * @param rain pluie
         */
        public Frame(List<Interpolation.WheelPose> wheels, double[] spinAngles, Interpolation.VehiclePose vehicle,
                AssemblyState.VariableValues variables, boolean[] seats, double seconds, float worldTime,
                float skyLight, float rain) {
            this(wheels, spinAngles, vehicle, variables, seats, seconds, worldTime, skyLight, rain, new double[0]);
        }

        /**
         * {@return un cadre où seules les roues ont un état} Le reste vaut zéro.
         *
         * @param wheels état de chaque roue
         * @param spinAngles angle de chaque roue
         */
        public static Frame ofWheels(List<Interpolation.WheelPose> wheels, double[] spinAngles) {
            return new Frame(wheels, spinAngles, Interpolation.VehiclePose.NONE, AssemblyState.VariableValues.NONE,
                    new boolean[0], 0.0, 0f, 0f, 0f);
        }
    }

    /**
     * Les paramètres d'une instance, composés sans les sorties des contrôleurs, comme {@code VehicleView.parameter}.
     *
     * @param names leurs noms
     * @param values leurs valeurs, dans le même ordre
     */
    public record ParameterValues(List<String> names, double[] values) {

        /** Aucun paramètre. */
        public static final ParameterValues NONE = new ParameterValues(List.of(), new double[0]);

        /**
         * {@return les paramètres d'une table d'instance, {@link #NONE} sans}
         *
         * @param table la table, {@code null} sans
         */
        public static ParameterValues of(dev.axion.entity.AssemblyParameters table) {
            if (table == null) {
                return NONE;
            }
            List<String> names = table.tuning().names();
            double[] values = new double[names.size()];
            for (int i = 0; i < values.length; i++) {
                values[i] = table.uncontrolled(i);
            }
            return new ParameterValues(names, values);
        }
    }

    /**
     * L'heure du jour qu'A.4 publie, depuis celle de Minecraft (ADR-163 D1) : 0 à minuit, 0,5 à midi.
     *
     * @param dayTime temps du jour de Minecraft, en ticks ; 0 au lever, 6 h
     * @return l'heure du jour, dans [0, 1)
     */
    public static float worldTime(long dayTime) {
        return Math.floorMod(dayTime + 6000L, 24000L) / 24000f;
    }

    /**
     * L'angle de chaque roue d'une assembly, intégré au rendu (ADR-159 D9) : une fois par image, depuis la
     * vitesse répliquée. Une par assembly, sur le thread de rendu.
     */
    public static final class Spin {

        private double[] angles = new double[0];
        private double lastTick = Double.NaN;

        /**
         * Avance les angles jusqu'au tick de rendu.
         *
         * @param renderTick tick de rendu de l'image, fraction comprise
         * @param wheels état de chaque roue à cette image
         * @return l'angle de chaque roue, en radians ; le tableau n'est pas à garder
         */
        public double[] advance(double renderTick, List<Interpolation.WheelPose> wheels) {
            if (angles.length != wheels.size()) {
                angles = new double[wheels.size()];
            }
            double seconds = Double.isNaN(lastTick)
                    ? 0.0
                    : Math.max(0.0, renderTick - lastTick) * ServerClock.TICK_MILLIS / 1000.0;
            lastTick = renderTick;
            for (int wheel = 0; wheel < angles.length; wheel++) {
                // Le reste d'une division garde l'angle petit : le flottant ne perd rien à la longue.
                angles[wheel] = Math.IEEEremainder(angles[wheel] + wheels.get(wheel).spin() * seconds, 2.0 * Math.PI);
            }
            return angles;
        }

        /** {@return l'angle de chaque roue à la dernière image, en radians, copie ; vide avant la première} */
        public double[] angles() {
            return angles.clone();
        }
    }

    private final Track[] tracks;
    private final int[] nodes;
    /** Le défaut de chaque variable de la definition, que {@code var.<n>} lit tant qu'elle n'est pas reçue. */
    private final double[] defaults;
    /** Les réserves de la definition : de quoi lire les sources {@code energy.*} (ADR-176 D3, ADR-182). */
    private final EnergySpec energy;
    /** Vrai si une piste pilote l'apparence d'un nœud. */
    private final boolean looked;

    /** Le document : de quoi lire la vue qu'une source d'addon reçoit (ADR-190 D1). */
    private final JsonObject root;
    /** Les sondes que les vues des sources d'addon ont demandées, une par nom. */
    private final Map<String, Probe> viewProbes = new java.util.concurrent.ConcurrentHashMap<>();
    /** Le lecteur des corps et des joints de ces vues, bâti au premier lu : il relève les noms du document une fois. */
    private volatile SourceReader viewReader;

    /** Les pistes des canaux de mods (ADR-190 D2), qui ne posent rien au natif. */
    private final Track[] sinks;
    /** Les noms des nodes de l'asset. */
    private final List<String> nodeNames;

    private ProceduralTracks(Track[] tracks, int[] nodes, double[] defaults, EnergySpec energy, JsonObject root,
            Track[] sinks, List<String> nodeNames) {
        this.sinks = sinks;
        this.nodeNames = nodeNames;
        this.root = root;
        this.tracks = tracks;
        this.nodes = nodes;
        this.defaults = defaults;
        this.energy = energy;
        boolean any = false;
        for (Track track : tracks) {
            any |= track.channel() == Channel.VISIBILITY || track.channel() == Channel.EMISSIVE
                    || track.channel() == Channel.COLOR || track.channel() == Channel.TEXTURE_U
                    || track.channel() == Channel.TEXTURE_V;
        }
        this.looked = any;
    }

    private SourceReader viewReader() {
        SourceReader reader = viewReader;
        if (reader == null) {
            reader = new SourceReader(root);
            viewReader = reader;
        }
        return reader;
    }

    /**
     * Lit le bloc {@code procedural} d'une definition.
     *
     * @param root document de la definition
     * @param nodeNames noms des nodes de l'asset, dans leur ordre
     * @param journal reçoit le motif de chaque piste ignorée, une fois par motif
     * @return les pistes, {@link #NONE} s'il n'y en a aucune de valide
     */
    public static ProceduralTracks of(JsonObject root, List<String> nodeNames, Consumer<String> journal) {
        List<JsonObject> declared = new ArrayList<>();
        if (root.get("procedural") instanceof JsonArray entries) {
            for (JsonElement entry : entries) {
                if (entry instanceof JsonObject track) {
                    declared.add(track);
                }
            }
        }
        // ADR-217 D6 : les chenilles déclarées font tourner leurs galets, leur barbotin et leur tendeur, et monter leurs
        // galets, sans qu'une piste soit écrite ; après celles de la definition, qui priment sur le même node.
        List<JsonObject> entries = new ArrayList<>(declared);
        entries.addAll(dev.axion.definition.Tracks.implicitPistes(root, declared));
        // R-1260 : les os que pilote le champ de déformation sont des pistes de rotation, écrites en moins de mots.
        entries.addAll(dev.axion.definition.DeformBones.implicitPistes(root, declared));
        if (entries.isEmpty()) {
            return NONE;
        }
        Map<String, Integer> wheels = ranks(root, "wheels", "node");
        Map<String, Integer> seats = ranks(root, "seats", "name");
        Map<String, Integer> sockets = ranks(root, "sockets", "name");
        Map<String, Integer> sensors = ranks(root, "sensors", "name");
        Variables variables = Variables.of(root);
        EnergySpec energy = EnergySpec.of(root);
        List<String> motors = dev.axion.definition.ElectricMotors.names(root);
        List<String> thrusters = dev.axion.definition.Thrusters.names(root);
        Names named = Names.of(root);
        Map<Integer, Integer> slots = new LinkedHashMap<>();
        List<Track> tracks = new ArrayList<>();
        Set<String> notes = new LinkedHashSet<>();
        for (JsonObject track : entries) {
            read(track, wheels, seats, sockets, sensors, variables, energy, motors, thrusters, named, nodeNames, slots,
                    tracks, notes);
        }
        notes.forEach(journal);
        if (tracks.isEmpty()) {
            return NONE;
        }
        double[] defaults = new double[variables.size()];
        for (int i = 0; i < defaults.length; i++) {
            defaults[i] = variables.get(i).initial();
        }
        return new ProceduralTracks(
                tracks.stream().filter(track -> track.channel() != Channel.ADDON).toArray(Track[]::new),
                slots.keySet().stream().mapToInt(Integer::intValue).toArray(), defaults, energy, root,
                tracks.stream().filter(track -> track.channel() == Channel.ADDON).toArray(Track[]::new),
                List.copyOf(nodeNames));
    }

    /**
     * Une source de l'ANNEXE A.4 lue hors d'une piste : la jauge d'un tableau de bord (ADR-170 D4). Elle lit la trame
     * d'une image comme une piste la lit, sans courbe, bornes ni lissage.
     */
    public static final class Probe {

        private final ProceduralTracks reader;
        private final Reading reading;

        private Probe(ProceduralTracks reader, Reading reading) {
            this.reader = reader;
            this.reading = reading;
        }

        /**
         * {@return la valeur de la source à cette image ; NaN si sa roue ou son siège manque}
         *
         * @param frame la trame de l'image
         */
        public double read(Frame frame) {
            Double value = reader.raw(reading, frame);
            return value == null ? Double.NaN : value;
        }
    }

    /**
     * {@return la sonde d'une source pour cette definition ; {@code null} si ce jeu ne la prend pas en charge}
     *
     * @param root document de la definition
     * @param source la source, de l'ANNEXE A.4
     */
    public static Probe probe(JsonObject root, String source) {
        Variables variables = Variables.of(root);
        Reading reading = reading(source, ranks(root, "wheels", "node"), ranks(root, "seats", "name"),
                ranks(root, "sockets", "name"), ranks(root, "sensors", "name"), variables, EnergySpec.of(root),
                dev.axion.definition.ElectricMotors.names(root), dev.axion.definition.Thrusters.names(root),
                Names.of(root));
        if (reading == null) {
            return null;
        }
        double[] defaults = new double[variables.size()];
        for (int i = 0; i < defaults.length; i++) {
            defaults[i] = variables.get(i).initial();
        }
        return new Probe(new ProceduralTracks(new Track[0], new int[0], defaults, EnergySpec.of(root), root,
                        new Track[0], List.of()),
                reading);
    }

    /** Le rang de chaque élément d'une liste de la definition, par la clé qui le nomme. */
    private static Map<String, Integer> ranks(JsonObject root, String list, String key) {
        Map<String, Integer> ranks = new HashMap<>();
        if (root.get(list) instanceof JsonArray elements) {
            for (int rank = 0; rank < elements.size(); rank++) {
                if (elements.get(rank) instanceof JsonObject element && text(element, key) != null) {
                    ranks.putIfAbsent(text(element, key), rank);
                }
            }
        }
        return ranks;
    }

    private static void read(JsonObject entry, Map<String, Integer> wheels, Map<String, Integer> seats,
            Map<String, Integer> sockets, Map<String, Integer> sensors,
            Variables variables, EnergySpec energy, List<String> motors,
            List<String> thrusters, Names named, List<String> names, Map<Integer, Integer> slots,
            List<Track> tracks, Set<String> notes) {
        String source = text(entry, "source");
        String name = text(entry, "node") != null ? text(entry, "node") : text(entry, "bone");
        Reading reading = reading(source, wheels, seats, sockets, sensors, variables, energy, motors, thrusters, named);
        if (reading == null) {
            notes.add("piste procédurale ignorée : source « " + source + " » non prise en charge");
            return;
        }
        Reading gate = null;
        if (entry.has("gate")) {
            gate = reading(text(entry, "gate"), wheels, seats, sockets, sensors, variables, energy, motors, thrusters,
                    named);
            if (gate == null) {
                notes.add("piste procédurale ignorée : gate « " + text(entry, "gate") + " » non prise en charge");
                return;
            }
        }
        int node = name == null ? -1 : names.indexOf(name);
        if (node < 0) {
            notes.add("piste procédurale ignorée : node « " + name + " » absent de l'asset");
            return;
        }
        Channel channel = channel(text(entry, "channel"));
        int axis = axis(channel, text(entry, "axis"));
        if (channel == null || axis < 0) {
            notes.add("piste procédurale de « " + name + " » ignorée : canal ou axe inconnu");
            return;
        }
        double period = entry.has("period") ? entry.get("period").getAsDouble() : 0.0;
        double smoothing = entry.has("smoothing") ? entry.get("smoothing").getAsDouble() : 0.0;
        if (!(period >= 0.0) || !(smoothing >= 0.0) || Double.isInfinite(period) || Double.isInfinite(smoothing)) {
            notes.add("piste procédurale de « " + name + " » ignorée : période ou lissage hors de [0, +∞)");
            return;
        }
        double[][] map = map(entry.get("map"));
        if (entry.has("map") && map == null) {
            notes.add("piste procédurale de « " + name + " » ignorée : map sans abscisses croissantes");
            return;
        }
        double[] clamp = clamp(entry.get("clamp"));
        boolean addon = channel == Channel.ADDON;
        // Le canal d'un mod ne pose aucun delta : son node ne rejoint pas ceux que le natif anime.
        tracks.add(new Track(addon ? node : slots.computeIfAbsent(node, key -> slots.size()), channel, axis, reading,
                entry.has("scale") ? entry.get("scale").getAsDouble() : 1.0,
                map == null ? null : map[0], map == null ? null : map[1],
                clamp[0], clamp[1], period, smoothing, gate, addon ? text(entry, "channel") : null));
    }

    /** {@return ce que lit une source, ou {@code null} si ce jeu ne la prend pas en charge ou que son élément manque} */
    private static Reading reading(String source, Map<String, Integer> wheels, Map<String, Integer> seats,
            Map<String, Integer> sockets, Map<String, Integer> sensors,
            Variables variables, EnergySpec energy, List<String> motors,
            List<String> thrusters, Names named) {
        if (source != null && VehicleExtensions.ADDON_SOURCE.matcher(source).matches()) {
            // ADR-190 D1 : la source d'un mod, lue sur la vue de la trame ; que la definition ait le droit de la nommer
            // se juge à son chargement.
            return VehicleExtensions.current().addonSource(source).isPresent()
                    ? new Reading(Source.ADDON, 0, Variables.Reading.READER, source) : null;
        }
        if (source != null && source.startsWith("input.")) {
            return axisReading(source.substring("input.".length()), variables, named);
        }
        Source kind = kind(source);
        Integer index = kind == null ? null
                : index(kind, source, wheels, seats, sockets, sensors, variables, energy, motors, thrusters, named);
        if (kind == null || index == null) {
            return null;
        }
        if (kind.ordinal() >= Source.BODY_LINEAR_SPEED.ordinal() && kind.ordinal() <= Source.JOINT_COMMAND.ordinal()
                || kind == Source.SEAT_LOOK_YAW || kind == Source.SEAT_LOOK_PITCH || replicable(kind, index)) {
            // ADR-204 D6 : son nom est la clé de ce que le serveur envoie chez un passager — pour toute source que
            // replicable() fait partir : l'équilibre, les bogies et les surfaces à incidence n'étaient jamais relus.
            return new Reading(kind, index, Variables.Reading.READER, null, source);
        }
        if (kind.ordinal() >= Source.REGION_MEAN_DISP.ordinal() && kind.ordinal() <= Source.DEFORM_MAX_STRAIN.ordinal()) {
            // ADR-239 D6 : sa clé est le nom de la source ; le rendu calcule la lecture du champ qu'il tient.
            return new Reading(kind, 0, Variables.Reading.READER, null, source);
        }
        if (kind == Source.VARIABLE) {
            // ADR-174 D2 : var.<nom>.<siège> nomme le siège ; var.<nom> lit celui du lecteur.
            return new Reading(kind, index,
                    variables.resolve(source.substring(source.indexOf('.') + 1), names(seats)).seat());
        }
        return new Reading(kind, index);
    }

    /**
     * {@return ce que lit {@code input.<name>} (ADR-208 D1) : la variable qui tient la position de cet axe, lue au siège
     * qui le déclare quand elle est par siège ; {@code null} sans axe de ce nom}
     */
    private static Reading axisReading(String name, Variables variables, Names named) {
        for (Axis axis : named.axes()) {
            if (axis.name().equals(name)) {
                int index = variables.indexOf(axis.variable());
                return index < 0 ? null : new Reading(Source.VARIABLE, index,
                        variables.get(index).perSeat() ? axis.seat() : Variables.Reading.READER);
            }
        }
        return null;
    }

    /** Les noms d'une table nom → rang, rangés par rang. */
    private static List<String> names(Map<String, Integer> ranks) {
        String[] names = new String[ranks.size()];
        ranks.forEach((name, rank) -> {
            if (rank >= 0 && rank < names.length) {
                names[rank] = name;
            }
        });
        return java.util.Arrays.asList(names);
    }

    private static Channel channel(String channel) {
        if (channel == null) {
            return null;
        }
        if (channel.indexOf(':') >= 0) {
            // ADR-190 D2 : le canal d'un mod.
            return VehicleExtensions.current().addonChannel(channel).isPresent() ? Channel.ADDON : null;
        }
        return switch (channel) {
            case "rotation" -> Channel.ROTATION;
            case "translation" -> Channel.TRANSLATION;
            case "visibility" -> Channel.VISIBILITY;
            case "emissive" -> Channel.EMISSIVE;
            case "color" -> Channel.COLOR;
            case "texture_u" -> Channel.TEXTURE_U;
            case "texture_v" -> Channel.TEXTURE_V;
            default -> null;
        };
    }

    /** {@return le rang de l'axe d'un canal, {@code -1} s'il ne lui convient pas} */
    private static int axis(Channel channel, String axis) {
        if (channel == null) {
            return -1;
        }
        return switch (channel) {
            case ROTATION, TRANSLATION -> axis == null ? -1 : "xyz".indexOf(axis.length() == 1 ? axis : "?");
            case COLOR -> axis == null ? -1 : "rgb".indexOf(axis.length() == 1 ? axis : "?");
            case VISIBILITY, EMISSIVE, TEXTURE_U, TEXTURE_V, ADDON -> axis == null ? 0 : -1;
        };
    }

    private static String text(JsonObject object, String key) {
        return object.get(key) != null && object.get(key).isJsonPrimitive() ? object.get(key).getAsString() : null;
    }

    /** {@return ce que lit une source A.4, ou {@code null} si ce jeu ne la prend pas en charge} */
    private static Source kind(String source) {
        if (source == null || source.indexOf('.') < 0) {
            return null;
        }
        String family = source.substring(0, source.indexOf('.'));
        String field = source.substring(source.lastIndexOf('.') + 1);
        boolean named = source.indexOf('.') != source.lastIndexOf('.');
        return switch (family) {
            case "wheel" -> !named ? null : switch (field) {
                case "spin_angle" -> Source.WHEEL_SPIN;
                case "steer_angle" -> Source.WHEEL_STEER;
                case "compression" -> Source.WHEEL_COMPRESSION;
                case "on_ground" -> Source.WHEEL_ON_GROUND;
                case "wear" -> Source.WHEEL_WEAR;
                case "retraction" -> Source.WHEEL_RETRACTION;
                default -> null;
            };
            case "seat" -> !named ? null : switch (field) {
                case "occupied" -> Source.SEAT_OCCUPIED;
                case "look_yaw" -> Source.SEAT_LOOK_YAW;
                case "look_pitch" -> Source.SEAT_LOOK_PITCH;
                default -> null;
            };
            // ADR-174 D5 : ce que compte un capteur déclaré.
            case "sensor" -> named && "count".equals(field) ? Source.SENSOR_COUNT : null;
            // ADR-171 D7 : le nom est celui d'un socket de la definition.
            case "attach" -> !named ? null : switch (field) {
                case "length" -> Source.ATTACH_LENGTH;
                case "tension" -> Source.ATTACH_TENSION;
                case "attached" -> Source.ATTACHED;
                default -> null;
            };
            case "socket" -> named && "misalignment".equals(field) ? Source.SOCKET_MISALIGNMENT : null;
            case "vehicle" -> named ? null : switch (field) {
                case "speed" -> Source.SPEED;
                case "forward_speed" -> Source.FORWARD_SPEED;
                case "throttle" -> Source.THROTTLE;
                case "brake" -> Source.BRAKE;
                case "steer" -> Source.STEER;
                case "handbrake" -> Source.HANDBRAKE;
                case "wet" -> Source.WET;
                // ADR-240 D10 : le serveur la retient devant un terrain pas encore prêt.
                case "held" -> Source.HELD;
                // ADR-208 D3 : ce que le conducteur commande en tangage, roulis et lacet, non l'attitude du corps.
                case "pitch" -> Source.INPUT_PITCH;
                case "roll" -> Source.INPUT_ROLL;
                case "yaw" -> Source.INPUT_YAW;
                default -> null;
            };
            case "engine" -> named ? null : switch (field) {
                case "rpm" -> Source.RPM;
                case "load" -> Source.LOAD;
                case "running" -> Source.RUNNING;
                // ADR-214 D6 : la température du moteur.
                case "temperature" -> Source.ENGINE_TEMPERATURE;
                default -> null;
            };
            // ADR-182 D5 : energy.<réserve>.amount et .ratio nomment une réserve ; les autres sont celles du schéma 7.
            case "energy" -> named ? switch (field) {
                case "amount" -> Source.STORE_AMOUNT;
                case "ratio" -> Source.STORE_RATIO;
                default -> null;
            } : switch (field) {
                case "fuel" -> Source.FUEL;
                case "fuel_ratio" -> Source.FUEL_RATIO;
                case "battery" -> Source.BATTERY;
                default -> null;
            };
            // ADR-182 D5 : le régime et la puissance d'un moteur électrique nommé.
            case "motor" -> !named ? null : switch (field) {
                case "rpm" -> Source.MOTOR_RPM;
                case "power" -> Source.MOTOR_POWER;
                default -> null;
            };
            // ADR-204 D5 : la poussée et le niveau d'un propulseur nommé.
            // ADR-217 D7 : la masse et le niveau d'une charge portée nommée.
            case "load" -> !named ? null : switch (field) {
                case "mass" -> Source.LOAD_MASS;
                case "level" -> Source.LOAD_LEVEL;
                default -> null;
            };
            case "thruster" -> !named ? null : switch (field) {
                case "thrust" -> Source.THRUSTER_THRUST;
                case "ratio" -> Source.THRUSTER_RATIO;
                // ADR-213 D7 : la part immergée de son disque.
                case "immersion" -> Source.THRUSTER_IMMERSION;
                // ADR-214 D6, D9 : sa température, et le nombre d'entités qu'il a avalées au dernier tick.
                case "temperature" -> Source.THRUSTER_TEMPERATURE;
                case "ingested" -> Source.THRUSTER_INGESTED;
                // ADR-223 D5 : son pas collectif, avec son signe, et l'inclinaison de son disque.
                case "collective" -> Source.THRUSTER_COLLECTIVE;
                case "tilt_pitch" -> Source.THRUSTER_TILT_PITCH;
                case "tilt_roll" -> Source.THRUSTER_TILT_ROLL;
                // A412 : le régime de l'arbre qui le mène.
                case "rpm" -> Source.THRUSTER_RPM;
                default -> null;
            };
            // ADR-213 D7 : le niveau d'un ballast nommé.
            case "ballast" -> named && "level".equals(field) ? Source.BALLAST_LEVEL : null;
            // ADR-214 D4 : le braquage, l'incidence, la portance et le décrochage d'une surface portante nommée.
            // ADR-216 D5 : la vitesse commandée et le parcours d'une surface mobile nommée (`moving_surfaces`) ; le champ
            // dit de quelle liste est le nom, les deux familles n'en partagent aucun.
            case "surface" -> !named ? null : switch (field) {
                case "speed" -> Source.MOVING_SURFACE_SPEED;
                case "travel" -> Source.MOVING_SURFACE_TRAVEL;
                case "deflection" -> Source.SURFACE_DEFLECTION;
                case "alpha" -> Source.SURFACE_ALPHA;
                case "lift" -> Source.SURFACE_LIFT;
                case "stalled" -> Source.SURFACE_STALLED;
                default -> null;
            };
            // ADR-214 D7 : la température du gaz et la poussée d'une enveloppe nommée.
            case "envelope" -> !named ? null : switch (field) {
                case "temperature" -> Source.ENVELOPE_TEMPERATURE;
                case "lift" -> Source.ENVELOPE_LIFT;
                default -> null;
            };
            // ADR-204 D5 : body.<champ> lit le corps racine (au sol et dans un fluide : tout corps), body.<corps>.<champ>
            // un corps nommé de bodies.
            case "body" -> switch (field) {
                case "linear_speed" -> Source.BODY_LINEAR_SPEED;
                case "angular_speed" -> Source.BODY_ANGULAR_SPEED;
                case "yaw" -> Source.BODY_YAW;
                case "pitch" -> Source.BODY_PITCH;
                case "roll" -> Source.BODY_ROLL;
                case "on_ground" -> Source.BODY_ON_GROUND;
                case "in_fluid" -> Source.BODY_IN_FLUID;
                case "vertical_speed" -> Source.BODY_VERTICAL_SPEED;
                case "altitude" -> Source.BODY_ALTITUDE;
                case "immersion" -> Source.BODY_IMMERSION;
                // ADR-214 D1 : la vitesse relative à l'air, l'incidence et le dérapage.
                case "airspeed" -> Source.BODY_AIRSPEED;
                case "angle_of_attack" -> Source.BODY_ANGLE_OF_ATTACK;
                case "sideslip" -> Source.BODY_SIDESLIP;
                // ADR-213 D7 : la hauteur de fluide au-dessus de l'origine du corps, et la masse volumique du fluide.
                case "depth" -> Source.BODY_DEPTH;
                case "fluid_density" -> Source.BODY_FLUID_DENSITY;
                // ADR-214 D8 : la part de sa traînée que le véhicule perd dans le sillage d'autres ; celle du véhicule, non d'un corps.
                case "wake" -> named ? null : Source.WAKE;
                default -> null;
            };
            // ADR-215 D7 : l'équilibre d'un deux-roues.
            // ADR-218 D10 : la voie d'un véhicule sur rails, et chaque bogie nommé.
            case "rail" -> named ? null : switch (field) {
                case "on_track" -> Source.RAIL_ON_TRACK;
                default -> null;
            };
            // ADR-217 D6 : une chenille nommée, et la compression d'un galet désigné par son node.
            case "track" -> !named ? null : switch (field) {
                case "speed" -> Source.TRACK_SPEED;
                case "travel" -> Source.TRACK_TRAVEL;
                case "on_ground" -> Source.TRACK_ON_GROUND;
                case "slip" -> Source.TRACK_SLIP;
                case "slip_lateral" -> Source.TRACK_SLIP_LATERAL;
                case "load" -> Source.TRACK_LOAD;
                default -> null;
            };
            case "road_wheel" -> named && "compression".equals(field) ? Source.TRACK_COMPRESSION : null;
            case "bogie" -> !named ? null : switch (field) {
                case "speed" -> Source.BOGIE_SPEED;
                case "travel" -> Source.BOGIE_TRAVEL;
                case "grade" -> Source.BOGIE_GRADE;
                case "curvature" -> Source.BOGIE_CURVATURE;
                case "derailed" -> Source.BOGIE_DERAILED;
                case "section" -> Source.BOGIE_SECTION;
                default -> null;
            };
            // ADR-219 D9 : l'appui et la phase d'une patte nommée, l'allure et la vitesse au sol du marcheur.
            case "leg" -> !named ? null : switch (field) {
                case "on_ground" -> Source.LEG_ON_GROUND;
                case "phase" -> Source.LEG_PHASE;
                default -> null;
            };
            case "legs" -> named ? null : switch (field) {
                case "gait" -> Source.LEGS_GAIT;
                case "speed" -> Source.LEGS_SPEED;
                default -> null;
            };
            case "balance" -> named ? null : switch (field) {
                case "fallen" -> Source.BALANCE_FALLEN;
                case "lean_target" -> Source.BALANCE_LEAN_TARGET;
                default -> null;
            };
            // ADR-214 D1 : le vent, la densité et la température de l'air au corps racine.
            case "env" -> named ? null : switch (field) {
                case "wind_x" -> Source.ENV_WIND_X;
                case "wind_y" -> Source.ENV_WIND_Y;
                case "wind_z" -> Source.ENV_WIND_Z;
                case "wind_speed" -> Source.ENV_WIND_SPEED;
                case "air_density" -> Source.ENV_AIR_DENSITY;
                case "air_temperature" -> Source.ENV_AIR_TEMPERATURE;
                default -> null;
            };
            case "joint" -> !named ? null : switch (field) {
                case "position" -> Source.JOINT_POSITION;
                case "velocity" -> Source.JOINT_VELOCITY;
                case "force" -> Source.JOINT_FORCE;
                case "torque" -> Source.JOINT_TORQUE;
                case "jammed" -> Source.JOINT_JAMMED;
                case "broken" -> Source.JOINT_BROKEN;
                case "command" -> Source.JOINT_COMMAND;
                default -> null;
            };
            case "transmission" -> named ? null : switch (field) {
                case "gear" -> Source.GEAR;
                case "shifting" -> Source.SHIFTING;
                default -> null;
            };
            case "time" -> !named && "seconds".equals(field) ? Source.SECONDS : null;
            // ADR-239 D6 : les statistiques du champ de déformation (14.8) ; le nom est celui d'une région ou d'une part.
            case "region" -> !named ? null : switch (field) {
                case "mean_disp" -> Source.REGION_MEAN_DISP;
                case "max_disp" -> Source.REGION_MAX_DISP;
                case "max_strain" -> Source.REGION_MAX_STRAIN;
                case "version" -> Source.REGION_VERSION;
                default -> null;
            };
            case "deform" -> !named ? null : switch (field) {
                case "mean_disp" -> Source.DEFORM_MEAN_DISP;
                case "max_disp" -> Source.DEFORM_MAX_DISP;
                case "max_strain" -> Source.DEFORM_MAX_STRAIN;
                default -> null;
            };
            // Le nom d'une variable est tout ce qui suit « var. », points compris.
            case "var" -> Source.VARIABLE;
            case "world" -> named ? null : switch (field) {
                case "time" -> Source.WORLD_TIME;
                case "sky_light" -> Source.SKY_LIGHT;
                case "rain" -> Source.RAIN;
                default -> null;
            };
            default -> null;
        };
    }

    /** {@return le rang de la roue ou du siège qu'une source nomme, 0 pour une autre, {@code null} s'il manque} */
    private static Integer index(Source kind, String source, Map<String, Integer> wheels, Map<String, Integer> seats,
            Map<String, Integer> sockets, Map<String, Integer> sensors,
            Variables variables, EnergySpec energy, List<String> motors,
            List<String> thrusters, Names named) {
        return switch (kind) {
            case BODY_LINEAR_SPEED, BODY_ANGULAR_SPEED, BODY_YAW, BODY_PITCH, BODY_ROLL, BODY_ON_GROUND, BODY_IN_FLUID,
                    BODY_VERTICAL_SPEED, BODY_ALTITUDE, BODY_IMMERSION, BODY_AIRSPEED, BODY_ANGLE_OF_ATTACK,
                    BODY_SIDESLIP, BODY_DEPTH, BODY_FLUID_DENSITY -> {
                if (source.indexOf('.') == source.lastIndexOf('.')) {
                    yield -1;
                }
                // Sans bodies, le seul corps, racine, se nomme d'aucun nom.
                int body = named.bodies().indexOf(element(source));
                yield body < 0 ? null : body;
            }
            case JOINT_POSITION, JOINT_VELOCITY, JOINT_FORCE, JOINT_TORQUE, JOINT_JAMMED, JOINT_BROKEN, JOINT_COMMAND -> {
                int joint = named.joints().indexOf(element(source));
                yield joint < 0 ? null : joint;
            }
            case MOTOR_RPM, MOTOR_POWER -> {
                int motor = motors.indexOf(element(source));
                yield motor < 0 ? null : motor;
            }
            case LOAD_MASS, LOAD_LEVEL -> {
                int load = named.loads().indexOf(element(source));
                yield load < 0 ? null : load;
            }
            case MOVING_SURFACE_SPEED, MOVING_SURFACE_TRAVEL -> {
                int surface = named.movingSurfaces().indexOf(element(source));
                yield surface < 0 ? null : surface;
            }
            case LEG_ON_GROUND, LEG_PHASE -> {
                int leg = named.legs().indexOf(element(source));
                yield leg < 0 ? null : leg;
            }
            // Un disque sans cyclique ne s'incline pas : la source n'existe pas.
            case THRUSTER_TILT_PITCH, THRUSTER_TILT_ROLL -> {
                int thruster = thrusters.indexOf(element(source));
                yield thruster < 0 || !named.tilting().contains(thruster) ? null : thruster;
            }
            // Un propulseur direct n'a pas d'arbre : son régime n'existe pas.
            case THRUSTER_RPM -> {
                int thruster = thrusters.indexOf(element(source));
                yield thruster < 0 || !named.shafted().contains(thruster) ? null : thruster;
            }
            case THRUSTER_THRUST, THRUSTER_RATIO, THRUSTER_IMMERSION, THRUSTER_TEMPERATURE, THRUSTER_INGESTED,
                    THRUSTER_COLLECTIVE -> {
                int thruster = thrusters.indexOf(element(source));
                yield thruster < 0 ? null : thruster;
            }
            case BALLAST_LEVEL -> {
                int ballast = named.ballasts().indexOf(element(source));
                yield ballast < 0 ? null : ballast;
            }
            case BOGIE_SPEED, BOGIE_TRAVEL, BOGIE_GRADE, BOGIE_CURVATURE, BOGIE_DERAILED, BOGIE_SECTION -> {
                int bogie = named.bogies().indexOf(element(source));
                yield bogie < 0 ? null : bogie;
            }
            case SURFACE_DEFLECTION, SURFACE_ALPHA, SURFACE_LIFT, SURFACE_STALLED -> {
                int surface = named.surfaces().indexOf(element(source));
                yield surface < 0 ? null : surface;
            }
            case TRACK_SPEED, TRACK_TRAVEL, TRACK_ON_GROUND, TRACK_SLIP, TRACK_SLIP_LATERAL, TRACK_LOAD -> {
                int chenille = named.tracks().indexOf(element(source));
                yield chenille < 0 ? null : chenille;
            }
            case TRACK_COMPRESSION -> {
                int galet = named.roadWheel(element(source));
                yield galet < 0 ? null : galet;
            }
            case ENVELOPE_TEMPERATURE, ENVELOPE_LIFT -> {
                int envelope = named.envelopes().indexOf(element(source));
                yield envelope < 0 ? null : envelope;
            }
            case STORE_AMOUNT, STORE_RATIO -> {
                int slot = energy.indexOf(element(source));
                yield slot < 0 ? null : slot;
            }
            case WHEEL_SPIN, WHEEL_STEER, WHEEL_COMPRESSION, WHEEL_ON_GROUND, WHEEL_WEAR, WHEEL_RETRACTION ->
                    wheels.get(element(source));
            case SEAT_OCCUPIED, SEAT_LOOK_YAW, SEAT_LOOK_PITCH -> seats.get(element(source));
            case SENSOR_COUNT -> sensors.get(element(source));
            case ATTACH_LENGTH, ATTACH_TENSION, ATTACHED, SOCKET_MISALIGNMENT -> sockets.get(element(source));
            case VARIABLE -> {
                Variables.Reading read = variables.resolve(source.substring(source.indexOf('.') + 1), names(seats));
                yield read == null ? null : read.variable();
            }
            default -> 0;
        };
    }

    /** {@return le nom de l'élément d'une source nommée : ce qui sépare la famille du champ} */
    private static String element(String source) {
        return source.substring(source.indexOf('.') + 1, source.lastIndexOf('.'));
    }

    /** La courbe {@code [[x, y]...]} en deux colonnes, ou {@code null} si elle n'est pas croissante en x. */
    private static double[][] map(JsonElement element) {
        if (!(element instanceof JsonArray points) || points.isEmpty()) {
            return null;
        }
        double[] xs = new double[points.size()];
        double[] ys = new double[points.size()];
        for (int rank = 0; rank < xs.length; rank++) {
            JsonArray point = points.get(rank).getAsJsonArray();
            xs[rank] = point.get(0).getAsDouble();
            ys[rank] = point.get(1).getAsDouble();
            if (rank > 0 && xs[rank] <= xs[rank - 1]) {
                return null;
            }
        }
        return new double[][] {xs, ys};
    }

    private static double[] clamp(JsonElement element) {
        if (element instanceof JsonArray pair && pair.size() == 2) {
            double a = pair.get(0).getAsDouble();
            double b = pair.get(1).getAsDouble();
            return new double[] {Math.min(a, b), Math.max(a, b)};
        }
        return new double[] {Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY};
    }

    /** {@return vrai s'il n'y a aucune piste à évaluer pour le dessin : les canaux des mods n'en sont pas} */
    public boolean isEmpty() {
        return tracks.length == 0;
    }

    /** {@return vrai si une piste alimente le canal d'un mod} */
    public boolean hasSinks() {
        return sinks.length > 0;
    }

    /**
     * {@return le nom d'un node de l'asset}
     *
     * @param node son rang
     */
    public String nodeName(int node) {
        return nodeNames.get(node);
    }

    /**
     * Évalue les pistes des canaux des mods à une image où l'assembly est dessinée (ADR-190 D2). Une piste dont la roue
     * ou le siège n'a pas d'état ne remet rien.
     *
     * @param frame ce que l'image donne à lire
     * @param state ce que l'assembly garde pour ses pistes lissées, {@code null} pour ne pas lisser
     * @return les valeurs, dans l'ordre des pistes
     */
    public List<Sent> sinks(Frame frame, State state) {
        if (sinks.length == 0) {
            return List.of();
        }
        double elapsed = 0.0;
        double[] smoothed = null;
        if (state != null) {
            if (state.sent.length != sinks.length) {
                state.sent = new double[sinks.length];
                java.util.Arrays.fill(state.sent, Double.NaN);
            }
            elapsed = Double.isNaN(state.sentSeconds) ? 0.0 : Math.max(0.0, frame.seconds() - state.sentSeconds);
            state.sentSeconds = frame.seconds();
            smoothed = state.sent;
        }
        List<Sent> out = new ArrayList<>(sinks.length);
        for (int rank = 0; rank < sinks.length; rank++) {
            Double value = follow(sinks[rank], frame, smoothed, rank, elapsed);
            if (value != null) {
                out.add(new Sent(sinks[rank].sink(), sinks[rank].slot(), value));
            }
        }
        return out;
    }

    /**
     * {@return la valeur d'une piste à cette image, porte et lissage compris ; {@code null} si sa source n'a pas d'état}
     * Le lissage avance dans {@code smoothed}, {@code null} sans.
     */
    private Double follow(Track track, Frame frame, double[] smoothed, int rank, double elapsed) {
        Double raw = raw(track.reading(), frame);
        if (raw == null) {
            return null;
        }
        double value = value(track, raw);
        if (track.gate() != null) {
            Double gate = raw(track.gate(), frame);
            if (gate == null || !(gate > 0.5)) {
                value = 0.0;
            }
        }
        if (smoothed != null && track.smoothing() > 0.0) {
            double previous = smoothed[rank];
            value = Double.isNaN(previous)
                    ? value
                    : previous + (value - previous) * (1.0 - Math.exp(-elapsed / track.smoothing()));
            smoothed[rank] = value;
        }
        return value;
    }

    /**
     * Évalue les pistes à une image, sans lissage. Une piste dont la roue ou le siège n'a pas d'état laisse son node au
     * repos.
     *
     * @param frame ce que l'image donne à lire
     * @return les deltas, ou {@code null} sans piste
     */
    public Pose evaluate(Frame frame) {
        return evaluate(frame, null);
    }

    /**
     * Évalue les pistes à une image. Une piste dont la roue ou le siège n'a pas d'état laisse son node au repos.
     *
     * @param frame ce que l'image donne à lire
     * @param state ce que l'assembly garde pour ses pistes lissées, {@code null} pour ne pas lisser
     * @return les deltas et l'apparence, ou {@code null} sans piste
     */
    public Pose evaluate(Frame frame, State state) {
        if (tracks.length == 0) {
            return null;
        }
        float[] deltas = new float[nodes.length * DELTA_FLOATS];
        for (int slot = 0; slot < nodes.length; slot++) {
            deltas[slot * DELTA_FLOATS + 6] = 1f;
        }
        float[] looks = looked ? new float[nodes.length * LOOK_FLOATS] : null;
        if (looks != null) {
            java.util.Arrays.fill(looks, 1f);
            // Le décalage de texture vaut 0 au repos, non 1 : il s'ajoute, il ne se multiplie pas.
            for (int slot = 0; slot < nodes.length; slot++) {
                looks[slot * LOOK_FLOATS + NodeLooks.SCROLL_U] = 0f;
                looks[slot * LOOK_FLOATS + NodeLooks.SCROLL_V] = 0f;
            }
        }
        double elapsed = 0.0;
        if (state != null) {
            if (state.values.length != tracks.length) {
                state.values = new double[tracks.length];
                java.util.Arrays.fill(state.values, Double.NaN);
            }
            elapsed = Double.isNaN(state.lastSeconds) ? 0.0 : Math.max(0.0, frame.seconds() - state.lastSeconds);
            state.lastSeconds = frame.seconds();
        }
        for (int rank = 0; rank < tracks.length; rank++) {
            Double value = follow(tracks[rank], frame, state == null ? null : state.values, rank, elapsed);
            if (value != null) {
                apply(tracks[rank], value, deltas, looks);
            }
        }
        return new Pose(nodes.clone(), deltas, looks);
    }

    private static void apply(Track track, double value, float[] deltas, float[] looks) {
        int at = track.slot() * DELTA_FLOATS;
        int look = track.slot() * LOOK_FLOATS;
        switch (track.channel()) {
            case ROTATION -> compose(deltas, at + 3, track.axis(), Math.IEEEremainder(value, 2.0 * Math.PI));
            case TRANSLATION -> deltas[at + track.axis()] += (float) value;
            case VISIBILITY -> {
                if (!(value > 0.5)) {
                    looks[look] = 0f;
                }
            }
            case EMISSIVE -> looks[look + 1] *= (float) Math.max(0.0, value);
            case COLOR -> looks[look + 2 + track.axis()] *= (float) Math.max(0.0, value);
            case TEXTURE_U -> looks[look + NodeLooks.SCROLL_U] += (float) value;
            case TEXTURE_V -> looks[look + NodeLooks.SCROLL_V] += (float) value;
            default -> throw new IllegalStateException();
        }
    }

    /**
     * {@return la poussée maximale du propulseur de rang {@code rank}, en newtons : celle que l'instance règle, sinon celle
     * de la fiche (ADR-204 D2)}
     */
    private double maxThrust(int rank, Frame frame) {
        List<String> names = dev.axion.definition.Thrusters.names(root);
        if (rank < 0 || rank >= names.size()) {
            return 0.0;
        }
        ParameterValues parameters = frame.parameters().get();
        int tuned = parameters.names().indexOf(dev.axion.api.assembly.Parameters.thrusterMaxThrust(names.get(rank)));
        return tuned >= 0 ? parameters.values()[tuned] : dev.axion.definition.Thrusters.maxThrusts(root)[rank];
    }

    /**
     * {@return l'inclinaison du disque d'un rotor, en radians, telle que le natif la calcule (ADR-214 D5) : la tangente de
     * {@code max_tilt} fois la commande du cyclique, bornée à [−1, 1] ; {@code null} sans cyclique} La commande est
     * l'entrée du conducteur par son gain, ou la source que le cyclique déclare, lue sur la même trame.
     *
     * @param thruster le rang du propulseur
     * @param pitch vrai pour le tangage, faux pour le roulis
     * @param frame la trame
     */
    private Double tilt(int thruster, boolean pitch, Frame frame) {
        if (cyclics == null) {
            Map<Integer, Cyclic> found = new HashMap<>();
            for (dev.axion.definition.Rotors.Rotor rotor : dev.axion.definition.Rotors.of(root)) {
                found.put(rotor.thruster(), new Cyclic(rotor,
                        rotor.pitchSource() == null ? null : probe(root, rotor.pitchSource()),
                        rotor.rollSource() == null ? null : probe(root, rotor.rollSource())));
            }
            cyclics = found;
        }
        Cyclic cyclic = cyclics.get(thruster);
        if (cyclic == null) {
            return null;
        }
        dev.axion.definition.Rotors.Rotor rotor = cyclic.rotor();
        double command;
        if ((pitch ? rotor.pitchSource() : rotor.rollSource()) == null) {
            command = pitch ? frame.vehicle().pitch() * rotor.pitchGain() : frame.vehicle().roll() * rotor.rollGain();
        } else {
            Probe source = pitch ? cyclic.pitch() : cyclic.roll();
            command = source == null ? 0.0 : source.read(frame);
        }
        // Comme au natif : une commande illisible ou non finie compte pour zéro.
        double bounded = Double.isFinite(command) ? Math.max(-1.0, Math.min(1.0, command)) : 0.0;
        return Math.atan(rotor.tiltSlope() * bounded);
    }

    /** Un rotor et les sondes des sources de son cyclique, {@code null} pour une commande du conducteur. */
    private record Cyclic(dev.axion.definition.Rotors.Rotor rotor, Probe pitch, Probe roll) {}

    /** Les cycliques de la definition, par propulseur ; bâtis à la première lecture d'une inclinaison. */
    private Map<Integer, Cyclic> cyclics;

    /**
     * {@return la masse d'une charge portée, en kg, ou son niveau, de 0 à 1 (ADR-217 D7) ; {@code null} sans masse connue}
     * Le niveau rapporte la masse à la masse pleine que l'instance règle ({@code load.<nom>.max_mass}), sinon à celle de la
     * fiche.
     */
    private Double load(Reading track, Frame frame) {
        double mass = frame.motion().get().load(track.index());
        if (Double.isNaN(mass)) {
            return null;
        }
        if (track.source() == Source.LOAD_MASS) {
            return mass;
        }
        List<dev.axion.definition.Loads.Load> loads = dev.axion.definition.Loads.of(root);
        if (track.index() >= loads.size()) {
            return null;
        }
        dev.axion.definition.Loads.Load declared = loads.get(track.index());
        ParameterValues parameters = frame.parameters().get();
        int tuned = parameters.names().indexOf(dev.axion.api.assembly.Parameters.loadMaxMass(declared.name()));
        double max = tuned >= 0 ? parameters.values()[tuned] : declared.maxMass();
        return max > 0.0 ? mass / max : 0.0;
    }

    /** {@return la valeur d'une source à cette image, {@code null} si sa roue ou son siège manque} */
    private Double raw(Reading track, Frame frame) {
        Interpolation.VehiclePose vehicle = frame.vehicle();
        return switch (track.source()) {
            case WHEEL_SPIN, WHEEL_STEER, WHEEL_COMPRESSION, WHEEL_ON_GROUND, WHEEL_WEAR, WHEEL_RETRACTION ->
                    wheel(track, frame);
            case SEAT_OCCUPIED -> track.index() < frame.seats().length ? flag(frame.seats()[track.index()]) : null;
            case SEAT_LOOK_YAW -> gaze(track, frame, 0);
            case SEAT_LOOK_PITCH -> gaze(track, frame, 1);
            case SENSOR_COUNT -> (double) frame.sensors().count(track.index());
            case ATTACHED -> socket(frame, track.index(), 0);
            case ATTACH_LENGTH -> socket(frame, track.index(), 1);
            case ATTACH_TENSION -> socket(frame, track.index(), 2);
            case SOCKET_MISALIGNMENT -> socket(frame, track.index(), 3);
            case SPEED -> (double) vehicle.speed();
            case FORWARD_SPEED -> (double) vehicle.forwardSpeed();
            case THROTTLE -> (double) vehicle.throttle();
            case BRAKE -> (double) vehicle.brake();
            case STEER -> (double) vehicle.steer();
            case HANDBRAKE -> (double) vehicle.handbrake();
            case WET -> (double) vehicle.wet();
            case HELD -> flag((vehicle.flags() & AssemblyState.Vehicle.HELD) != 0);
            case INPUT_PITCH -> (double) vehicle.pitch();
            case INPUT_ROLL -> (double) vehicle.roll();
            case INPUT_YAW -> (double) vehicle.yaw();
            case RPM -> (double) vehicle.rpm();
            case LOAD -> (double) vehicle.load();
            case RUNNING -> flag((vehicle.flags() & AssemblyState.Vehicle.RUNNING) != 0);
            case MOTOR_RPM -> (double) vehicle.motors().rpm(track.index());
            case MOTOR_POWER -> (double) vehicle.motors().power(track.index());
            case BODY_LINEAR_SPEED, BODY_ANGULAR_SPEED, BODY_YAW, BODY_PITCH, BODY_ROLL, BODY_ON_GROUND, BODY_IN_FLUID,
                    BODY_VERTICAL_SPEED, BODY_ALTITUDE, BODY_IMMERSION, BODY_AIRSPEED, BODY_ANGLE_OF_ATTACK, BODY_SIDESLIP,
                    BODY_DEPTH, BODY_FLUID_DENSITY,
                    ENV_WIND_X, ENV_WIND_Y, ENV_WIND_Z, ENV_WIND_SPEED, ENV_AIR_DENSITY, ENV_AIR_TEMPERATURE,
                    JOINT_POSITION, JOINT_VELOCITY, JOINT_FORCE, JOINT_TORQUE, JOINT_JAMMED, JOINT_BROKEN, JOINT_COMMAND ->
                    motion(track, frame);
            case BALANCE_FALLEN, BALANCE_LEAN_TARGET -> balance(track, frame);
            case LEG_ON_GROUND, LEG_PHASE, LEGS_GAIT, LEGS_SPEED -> legs(track, frame);
            case LOAD_MASS, LOAD_LEVEL -> load(track, frame);
            // ADR-216 D5 : ce que la trame sait de la surface ; inconnue, pas d'état.
            case MOVING_SURFACE_SPEED, MOVING_SURFACE_TRAVEL -> {
                double value = frame.motion().get().movingSurface(track.index(),
                        track.source() == Source.MOVING_SURFACE_SPEED ? 0 : 1);
                yield Double.isNaN(value) ? null : value;
            }
            case RAIL_ON_TRACK, BOGIE_SPEED, BOGIE_TRAVEL, BOGIE_GRADE, BOGIE_CURVATURE, BOGIE_DERAILED, BOGIE_SECTION ->
                    rail(track, frame);
            case SURFACE_DEFLECTION, SURFACE_ALPHA, SURFACE_LIFT, SURFACE_STALLED -> surface(track, frame);
            case TRACK_SPEED, TRACK_TRAVEL, TRACK_ON_GROUND, TRACK_SLIP, TRACK_SLIP_LATERAL, TRACK_LOAD,
                    TRACK_COMPRESSION -> tracked(track, frame);
            case ENVELOPE_TEMPERATURE, ENVELOPE_LIFT -> envelope(track, frame);
            case ENGINE_TEMPERATURE, THRUSTER_TEMPERATURE, THRUSTER_INGESTED, WAKE -> thermal(track, frame);
            case THRUSTER_RATIO -> (double) Math.abs(vehicle.thruster(track.index()));
            case THRUSTER_COLLECTIVE -> (double) vehicle.thruster(track.index());
            case THRUSTER_RPM -> (double) vehicle.shaftRpm();
            case THRUSTER_TILT_PITCH -> tilt(track.index(), true, frame);
            case THRUSTER_TILT_ROLL -> tilt(track.index(), false, frame);
            case THRUSTER_IMMERSION -> known(frame.motion().get().thrusterImmersion(track.index()));
            case BALLAST_LEVEL -> known(frame.motion().get().ballast(track.index()));
            case THRUSTER_THRUST -> (double) vehicle.thruster(track.index()) * maxThrust(track.index(), frame);
            case STORE_AMOUNT -> (double) vehicle.storeRatio(track.index()) * energy.capacity(track.index());
            case STORE_RATIO -> (double) vehicle.storeRatio(track.index());
            case FUEL -> (double) vehicle.storeRatio(energy.fuelStore()) * energy.fuelCapacity();
            case FUEL_RATIO -> (double) vehicle.storeRatio(energy.fuelStore());
            case BATTERY -> (double) vehicle.storeRatio(energy.batteryStore());
            case GEAR -> (double) vehicle.gear();
            case SHIFTING -> flag((vehicle.flags() & AssemblyState.Vehicle.SHIFTING) != 0);
            case SECONDS -> frame.seconds();
            case VARIABLE -> variable(track, frame);
            case WORLD_TIME -> (double) frame.worldTime();
            case SKY_LIGHT -> (double) frame.skyLight();
            case RAIN -> (double) frame.rain();
            // ADR-239 D6 : le rendu tient le champ ; sans champ montré, la lecture manque et la piste garde sa valeur.
            case REGION_MEAN_DISP, REGION_MAX_DISP, REGION_MAX_STRAIN, REGION_VERSION, DEFORM_MEAN_DISP, DEFORM_MAX_DISP,
                    DEFORM_MAX_STRAIN -> {
                Float read = frame.received().get(track.name());
                yield read == null ? null : (double) read;
            }
            case ADDON -> VehicleExtensions.current().addonSource(track.addon())
                    .map(entry -> AddonReads.read(entry, new FrameView(frame)))
                    .orElse(null);
        };
    }

    /**
     * {@return les sources de statistiques du champ de déformation que ces pistes lisent (ADR-239 D6)} Le rendu ne
     * calcule que celles-là, chaque frame, d'après le champ qu'il tient.
     */
    public List<String> deformSources() {
        List<String> sources = new java.util.ArrayList<>();
        for (Track track : tracks) {
            for (Reading reading : new Reading[] {track.reading(), track.gate()}) {
                if (reading != null && reading.name() != null && reading.source().ordinal() >= Source.REGION_MEAN_DISP.ordinal()
                        && reading.source().ordinal() <= Source.DEFORM_MAX_STRAIN.ordinal()
                        && !sources.contains(reading.name())) {
                    sources.add(reading.name());
                }
            }
        }
        return sources;
    }

    /**
     * La vue qu'une source d'addon reçoit (ADR-190 D1) : l'état de la trame, répliqué, le même au serveur, au client et
     * dans la prédiction. Ni glissement, ni matériau de roue, ni embrayage : rien de cela n'est répliqué.
     */
    private final class FrameView implements VehicleView {

        private final Frame frame;

        private FrameView(Frame frame) {
            this.frame = frame;
        }

        @Override
        public dev.axion.api.assembly.JointView joint(String name) {
            return viewReader().joint(name, frame);
        }

        @Override
        public double speed() {
            return frame.vehicle().forwardSpeed();
        }

        @Override
        public double rpm() {
            return frame.vehicle().rpm();
        }

        @Override
        public int gear() {
            return frame.vehicle().gear();
        }

        @Override
        public DriverInput input() {
            Interpolation.VehiclePose vehicle = frame.vehicle();
            return new DriverInput(vehicle.throttle(), vehicle.brake(), vehicle.steer(), 0, vehicle.handbrake(),
                    vehicle.gear(), vehicle.pitch(), vehicle.roll(), vehicle.yaw());
        }

        @Override
        public List<WheelView> wheels() {
            List<WheelView> wheels = new ArrayList<>();
            if (root.get("wheels") instanceof JsonArray declared) {
                for (int i = 0; i < declared.size() && i < frame.wheels().size(); i++) {
                    Interpolation.WheelPose wheel = frame.wheels().get(i);
                    wheels.add(new VehicleSnapshot.Wheel(text(declared.get(i).getAsJsonObject(), "node"),
                            wheel.onGround(), wheel.compression(), wheel.spin(), wheel.steer(), 0.0, 0.0,
                            wheel.wear(), null, wheel.retraction()));
                }
            }
            return List.copyOf(wheels);
        }

        @Override
        public double wet() {
            return frame.vehicle().wet();
        }

        @Override
        public double variable(String name) {
            Variables variables = Variables.of(root);
            for (int i = 0; i < variables.size() && i < defaults.length; i++) {
                if (variables.get(i).name().equals(name)) {
                    return ProceduralTracks.this.variable(new Reading(Source.VARIABLE, i), frame);
                }
            }
            throw new IllegalArgumentException("variable « " + name + " » inconnue de cette definition");
        }

        @Override
        public double parameter(String name) {
            ParameterValues table = frame.parameters().get();
            int index = table.names().indexOf(name);
            if (index < 0) {
                throw new IllegalArgumentException("paramètre « " + name + " » inconnu de cette assembly ; elle a : "
                        + String.join(", ", table.names()));
            }
            return table.values()[index];
        }

        @Override
        public boolean hasParameter(String name) {
            return frame.parameters().get().names().contains(name);
        }

        @Override
        public double source(String name) {
            Probe probe = viewProbes.get(name);
            if (probe == null) {
                probe = probe(root, name);
                if (probe == null) {
                    throw new IllegalArgumentException("source « " + name + " » inconnue de cette definition");
                }
                viewProbes.put(name, probe);
            }
            return probe.read(frame);
        }

        @Override
        public dev.axion.api.vehicle.BodyView body() {
            return viewReader().body(null, frame);
        }

        @Override
        public dev.axion.api.vehicle.BodyView body(String name) {
            return viewReader().body(java.util.Objects.requireNonNull(name, "name"), frame);
        }

        @Override
        public dev.axion.api.physics.EnvironmentSample environment() {
            return SourceReader.environmentOf(frame);
        }
    }

    /**
     * Une variable : sa valeur reçue, son défaut sans. Une variable par siège se lit au siège nommé, sinon à celui du
     * lecteur ; sans lecteur assis, ou sans valeur à ce siège, à son défaut (ADR-174 D2).
     */
    private double variable(Reading track, Frame frame) {
        AssemblyState.VariableValues values = frame.variables();
        int index = track.index();
        if (values.perSeat(index)) {
            float value = values.seatValue(index, track.seat() >= 0 ? track.seat() : frame.seat());
            return Float.isNaN(value) ? defaults[index] : value;
        }
        return values.has(index) ? values.value(index) : defaults[index];
    }

    /**
     * ADR-208 D4 : le regard d'un siège, celui que ce côté connaît — le serveur pour tous, un client pour son propre
     * siège —, sinon la lecture reçue ; {@code null} sans les deux.
     */
    private static Double gaze(Reading track, Frame frame, int angle) {
        int at = track.index() * 2 + angle;
        if (at < frame.gazes().length && !Float.isNaN(frame.gazes()[at])) {
            return (double) frame.gazes()[at];
        }
        Float sent = frame.received().get(track.name());
        return sent == null ? null : (double) sent;
    }

    /**
     * ADR-218 D10 : les rails, tels que le natif les a rapportés au serveur et au client qui prédit ; chez un passager, la
     * lecture que le serveur a envoyée. {@code null} si ce côté ne les connaît pas.
     */
    private static Double rail(Reading track, Frame frame) {
        Float sent = track.name() == null ? null : frame.received().get(track.name());
        if (sent != null) {
            return (double) sent;
        }
        Motion motion = frame.motion().get();
        return known(switch (track.source()) {
            case RAIL_ON_TRACK -> motion.onTrack();
            case BOGIE_SPEED -> motion.bogie(track.index(), 0);
            case BOGIE_TRAVEL -> motion.bogie(track.index(), 1);
            case BOGIE_GRADE -> motion.bogie(track.index(), 2);
            case BOGIE_CURVATURE -> motion.bogie(track.index(), 3);
            case BOGIE_SECTION -> motion.bogie(track.index(), 5);
            default -> motion.bogie(track.index(), 4);
        });
    }

    /**
     * ADR-214 D4 : une surface à incidence, telle que le natif l'a rapportée au serveur et au client qui prédit ; chez un
     * passager, la lecture que le serveur a envoyée. {@code null} si ce côté ne la connaît pas.
     */
    private static Double surface(Reading track, Frame frame) {
        Float sent = track.name() == null ? null : frame.received().get(track.name());
        if (sent != null) {
            return (double) sent;
        }
        Motion motion = frame.motion().get();
        return known(motion.surface(track.index(), switch (track.source()) {
            case SURFACE_DEFLECTION -> 0;
            case SURFACE_ALPHA -> 1;
            case SURFACE_LIFT -> 2;
            default -> 3;
        }));
    }

    /**
     * ADR-217 D6 : une chenille ou la compression d'un de ses galets, telles que le natif les a rapportées au serveur et au
     * client qui prédit ; chez un passager, la lecture que le serveur a envoyée. {@code null} si ce côté ne les connaît pas.
     */
    private static Double tracked(Reading track, Frame frame) {
        Float sent = track.name() == null ? null : frame.received().get(track.name());
        if (sent != null) {
            return (double) sent;
        }
        Motion motion = frame.motion().get();
        if (track.source() == Source.TRACK_COMPRESSION) {
            return known(motion.trackCompression(track.index() / Names.WHEELS_PER_TRACK,
                    track.index() % Names.WHEELS_PER_TRACK));
        }
        return known(motion.track(track.index(), switch (track.source()) {
            case TRACK_SPEED -> 0;
            case TRACK_SLIP -> 1;
            case TRACK_SLIP_LATERAL -> 2;
            case TRACK_ON_GROUND -> 3;
            case TRACK_LOAD -> 4;
            default -> 6;
        }));
    }

    /**
     * ADR-214 D6, D9 : la température du moteur ou d'un propulseur, telle que le natif l'a rapportée au serveur et au client
     * qui prédit, et le nombre d'entités qu'un propulseur a avalées, que seul le serveur connaît ; chez un passager, la
     * lecture que le serveur a envoyée. {@code null} si ce côté ne la connaît pas.
     */
    private static Double thermal(Reading track, Frame frame) {
        Float sent = track.name() == null ? null : frame.received().get(track.name());
        if (sent != null) {
            return (double) sent;
        }
        Motion motion = frame.motion().get();
        return switch (track.source()) {
            case ENGINE_TEMPERATURE -> known(motion.temperature(0));
            case THRUSTER_TEMPERATURE -> known(motion.temperature(1 + track.index()));
            case WAKE -> known(motion.wake());
            default -> known(motion.ingested(track.index()));
        };
    }

    /**
     * ADR-214 D7 : une enveloppe, telle que le natif l'a rapportée au serveur et au client qui prédit ; chez un passager,
     * la lecture que le serveur a envoyée. {@code null} si ce côté ne la connaît pas.
     */
    private static Double envelope(Reading track, Frame frame) {
        Float sent = track.name() == null ? null : frame.received().get(track.name());
        if (sent != null) {
            return (double) sent;
        }
        Motion motion = frame.motion().get();
        return known(motion.envelope(track.index(), track.source() == Source.ENVELOPE_TEMPERATURE ? 0 : 1));
    }

    /**
     * ADR-219 D9 : une grandeur des pattes d'un marcheur, telle que le natif l'a rapportée au serveur et au client qui
     * prédit ; chez un passager, la lecture que le serveur a envoyée. {@code null} si ce côté ne la connaît pas.
     */
    private static Double legs(Reading track, Frame frame) {
        Float sent = track.name() == null ? null : frame.received().get(track.name());
        if (sent != null) {
            return (double) sent;
        }
        Motion motion = frame.motion().get();
        return known(switch (track.source()) {
            case LEGS_GAIT -> motion.legGait();
            case LEGS_SPEED -> motion.legSpeed();
            case LEG_ON_GROUND -> motion.leg(track.index(), 0);
            default -> motion.leg(track.index(), 1);
        });
    }

    /**
     * ADR-215 D7 : l'équilibre, tel que le natif l'a rapporté au serveur et au client qui prédit ; chez un passager, la
     * lecture que le serveur a envoyée. {@code null} si ce côté ne le connaît pas, ou sans équilibre déclaré.
     */
    private static Double balance(Reading track, Frame frame) {
        Float sent = track.name() == null ? null : frame.received().get(track.name());
        if (sent != null) {
            return (double) sent;
        }
        Motion motion = frame.motion().get();
        return known(track.source() == Source.BALANCE_FALLEN ? motion.fallen() : motion.leanTarget());
    }

    /**
     * ADR-204 D5 : une source {@code body.*} ou {@code joint.*}, lue sur les corps et les joints de la trame ; chez un
     * passager, une lecture que le serveur a envoyée prime (D6). {@code null} si ce côté ne la connaît pas.
     */
    private static Double motion(Reading track, Frame frame) {
        Float sent = track.name() == null ? null : frame.received().get(track.name());
        if (sent != null) {
            return (double) sent;
        }
        Motion motion = frame.motion().get();
        if (track.source().ordinal() >= Source.JOINT_POSITION.ordinal()) {
            Motion.Joint joint = motion.joint(track.index());
            if (joint == null) {
                return null;
            }
            return known(switch (track.source()) {
                case JOINT_POSITION -> joint.position();
                case JOINT_VELOCITY -> joint.velocity();
                case JOINT_FORCE -> joint.force();
                case JOINT_TORQUE -> joint.torque();
                case JOINT_JAMMED -> flag((joint.bits() & Motion.Joint.JAMMED) != 0);
                // ADR-216 D4 : la consigne appliquée ; sans moteur commandé, ou rompu, pas d'état.
                case JOINT_COMMAND -> joint.setpoint() == null ? Float.NaN : joint.setpoint().command();
                default -> flag((joint.bits() & Motion.Joint.BROKEN) != 0);
            });
        }
        boolean whole = track.index() < 0;
        if (whole && track.source() == Source.BODY_ON_GROUND) {
            // Un corps qui touche le monde, ou une roue qui porte.
            for (Interpolation.WheelPose wheel : frame.wheels()) {
                if (wheel.onGround()) {
                    return 1.0;
                }
            }
            return known(motion.anyGround());
        }
        if (whole && track.source() == Source.BODY_IN_FLUID) {
            return known(motion.anyFluid());
        }
        if (track.source().ordinal() >= Source.ENV_WIND_X.ordinal()) {
            // ADR-214 D1 : l'environnement au corps racine ; inconnu tant que le cadre ne le porte pas.
            Motion.Body root = motion.body(0);
            return motion.environment() == null || root == null || root.position() == null ? null
                    : known(Motion.environment(track.source().ordinal() - Source.ENV_WIND_X.ordinal(),
                            motion.environmentAt(root.position())));
        }
        Motion.Body body = motion.body(whole ? 0 : track.index());
        if (body == null) {
            return null;
        }
        if (track.source() == Source.BODY_DEPTH || track.source() == Source.BODY_FLUID_DENSITY) {
            return known(motion.fluid(body, track.source() == Source.BODY_DEPTH ? 0 : 1));
        }
        if (track.source() == Source.BODY_AIRSPEED || track.source() == Source.BODY_ANGLE_OF_ATTACK
                || track.source() == Source.BODY_SIDESLIP) {
            return motion.environment() == null || body.position() == null ? null : known(Motion.air(
                    track.source().ordinal() - Source.BODY_AIRSPEED.ordinal(), body, motion.windAt(body.position())));
        }
        return known(switch (track.source()) {
            case BODY_LINEAR_SPEED -> Motion.norm(body.linear());
            case BODY_ANGULAR_SPEED -> Motion.norm(body.angular());
            case BODY_VERTICAL_SPEED -> body.linear() == null ? Double.NaN : body.linear()[1];
            case BODY_YAW -> body.rotation() == null ? Double.NaN : Motion.yaw(body.rotation());
            case BODY_PITCH -> body.rotation() == null ? Double.NaN : Motion.pitch(body.rotation());
            case BODY_ROLL -> body.rotation() == null ? Double.NaN : Motion.roll(body.rotation());
            case BODY_ALTITUDE -> body.position() == null ? Double.NaN : body.position()[1];
            case BODY_ON_GROUND -> body.onGround();
            case BODY_IN_FLUID -> body.inFluid();
            default -> body.immersion();
        });
    }

    /** {@return la valeur, {@code null} si elle est inconnue} */
    private static Double known(double value) {
        return Double.isNaN(value) ? null : value;
    }

    /**
     * Un axe de siège, pour la source {@code input.<nom>} (ADR-208 D1).
     *
     * @param name son nom
     * @param variable le nom de la variable qui tient sa position
     * @param seat le rang du siège qui le déclare
     */
    record Axis(String name, String variable, int seat) {}

    /**
     * Les noms des corps, des joints (ADR-204 D5) et des axes de siège (ADR-208) d'une definition, dans leur ordre.
     *
     * @param bodies les noms de {@code bodies}
     * @param joints les noms de {@code joints}
     * @param axes les axes des sièges
     * @param loads les noms de {@code loads} (ADR-217 D7)
     * @param surfaces les noms des surfaces à incidence, {@code aero.surfaces} (ADR-214 D4)
     * @param bogies les noms des bogies (ADR-218 D10)
     * @param ballasts les noms de {@code water.ballasts} (ADR-213 D6)
     * @param envelopes les noms des enveloppes plus légères que l'air, {@code envelopes} (ADR-214 D7)
     * @param movingSurfaces les noms des surfaces mobiles, {@code moving_surfaces} (ADR-216 D5)
     * @param legs les noms des pattes d'un marcheur, {@code vehicle.legs.list} (ADR-219 D1)
     * @param tracks les noms des chenilles, {@code vehicle.tracks.list} (ADR-217 D1)
     * @param roadWheels les nodes des galets de chaque chenille, dans l'ordre de la definition (ADR-217 D6)
     * @param tilting les rangs des propulseurs dont un cyclique incline le disque (ADR-214 D5)
     * @param shafted les rangs des propulseurs que l'arbre mène (A412)
     */
    record Names(List<String> bodies, List<String> joints, List<Axis> axes, List<String> loads,
            List<String> surfaces, List<String> bogies, List<String> ballasts, List<String> envelopes,
            List<String> movingSurfaces, List<String> legs, List<String> tracks,
            List<List<String>> roadWheels, Set<Integer> tilting, Set<Integer> shafted) {

        /** Le rang d'un galet se code {@code chenille × WHEELS_PER_TRACK + galet}. */
        static final int WHEELS_PER_TRACK = dev.axion.definition.Tracks.MAX_ROAD_WHEELS;

        /** {@return le rang codé du galet porté par ce node, -1 si aucune chenille n'en a un de ce nom} */
        int roadWheel(String node) {
            for (int track = 0; track < roadWheels.size(); track++) {
                int wheel = roadWheels.get(track).indexOf(node);
                if (wheel >= 0) {
                    return track * WHEELS_PER_TRACK + wheel;
                }
            }
            return -1;
        }

        static Names of(JsonObject root) {
            JsonObject rail = root.get("vehicle") instanceof JsonObject vehicle
                    && vehicle.get("rail") instanceof JsonObject declared ? declared : new JsonObject();
            JsonObject water = root.get("water") instanceof JsonObject declared ? declared : new JsonObject();
            return new Names(names(root, "bodies"), names(root, "joints"), axes(root), names(root, "loads"),
                    dev.axion.definition.Foils.names(root),
                    names(rail, "bogies"), names(water, "ballasts"), dev.axion.definition.Envelopes.names(root),
                    names(root, "moving_surfaces"), dev.axion.definition.LegCommands.names(root), dev.axion.definition.Tracks.names(root),
                    roadWheelNodes(root), dev.axion.definition.Rotors.tilting(root),
                    dev.axion.definition.Thrusters.shafted(root));
        }

        private static List<List<String>> roadWheelNodes(JsonObject root) {
            List<List<String>> tracks = new ArrayList<>();
            if (root.get("vehicle") instanceof JsonObject vehicle && vehicle.get("tracks") instanceof JsonObject block
                    && block.get("list") instanceof JsonArray list) {
                for (JsonElement entry : list) {
                    List<String> nodes = new ArrayList<>();
                    if (entry instanceof JsonObject track && track.get("road_wheels") instanceof JsonArray wheels) {
                        for (JsonElement wheel : wheels) {
                            nodes.add(wheel instanceof JsonObject declared ? text(declared, "node") : null);
                        }
                    }
                    tracks.add(nodes);
                }
            }
            return tracks;
        }

        private static List<Axis> axes(JsonObject root) {
            List<Axis> axes = new ArrayList<>();
            if (root.get("seats") instanceof JsonArray seats) {
                for (int seat = 0; seat < seats.size(); seat++) {
                    if (seats.get(seat) instanceof JsonObject declared
                            && declared.get("axes") instanceof JsonArray list) {
                        for (JsonElement element : list) {
                            if (element instanceof JsonObject axis && text(axis, "name") != null) {
                                String name = text(axis, "name");
                                String variable = text(axis, "variable");
                                axes.add(new Axis(name, variable == null ? name : variable, seat));
                            }
                        }
                    }
                }
            }
            return axes;
        }

        private static List<String> names(JsonObject root, String list) {
            List<String> names = new ArrayList<>();
            if (root.get(list) instanceof JsonArray elements) {
                for (JsonElement element : elements) {
                    names.add(element instanceof JsonObject object ? text(object, "name") : null);
                }
            }
            return names;
        }
    }

    /**
     * Les sources que le serveur envoie chez les autres clients (ADR-204 D6) : celles que lisent les pistes, leurs
     * portes, les poids pilotés et les jauges de la definition, et les regards que lisent les commandes de ses
     * propulseurs (ADR-208) ; parmi elles, celles qu'un client ne peut pas calculer sur ce que les
     * snapshots portent déjà — le contact avec le monde, l'immersion, la vitesse d'un corps autre que le corps racine,
     * la position, la vitesse, la force et le couple d'un joint. Dans l'ordre de leur première lecture, sans doublon,
     * {@link #MAX_READINGS} au plus.
     *
     * @param root le document de la definition
     * @return leurs noms
     */
    public static List<String> replicated(JsonObject root) {
        Set<String> names = new LinkedHashSet<>();
        List<JsonObject> declared = new ArrayList<>();
        if (root.get("procedural") instanceof JsonArray entries) {
            for (JsonElement entry : entries) {
                if (entry instanceof JsonObject track) {
                    declared.add(track);
                }
            }
        }
        // ADR-217 D6 : les pistes que la déclaration des chenilles fait naître lisent aussi ces sources.
        List<JsonObject> all = new ArrayList<>(declared);
        all.addAll(dev.axion.definition.Tracks.implicitPistes(root, declared));
        for (JsonObject track : all) {
            names.add(text(track, "source"));
            names.add(text(track, "gate"));
        }
        if (root.get("animations") instanceof JsonObject animations) {
            for (Map.Entry<String, JsonElement> animation : animations.entrySet()) {
                if (animation.getValue() instanceof JsonObject layer) {
                    names.add(text(layer, "weight_source"));
                }
            }
        }
        if (root.get("dashboard") instanceof JsonObject dashboard && dashboard.get("gauges") instanceof JsonArray gauges) {
            for (JsonElement gauge : gauges) {
                if (gauge instanceof JsonObject dial) {
                    names.add(text(dial, "source"));
                }
            }
        }
        // Un propulseur peut suivre le regard d'un siège : le conducteur prédit sa poussée sans le calculer lui-même.
        if (root.get("propulsion") instanceof JsonObject propulsion
                && propulsion.get("thrusters") instanceof JsonArray thrusters) {
            for (JsonElement entry : thrusters) {
                if (entry instanceof JsonObject thruster) {
                    Source kind = kind(text(thruster, "command"));
                    if (kind == Source.SEAT_LOOK_YAW || kind == Source.SEAT_LOOK_PITCH) {
                        names.add(text(thruster, "command"));
                    }
                }
            }
        }
        // L'inclinaison d'un disque se calcule chez chacun, de la source de son cyclique : c'est elle qui part.
        List<String> thrusters = dev.axion.definition.Thrusters.names(root);
        List<String> cyclics = new ArrayList<>();
        for (dev.axion.definition.Rotors.Rotor rotor : dev.axion.definition.Rotors.of(root)) {
            String thruster = "thruster." + thrusters.get(rotor.thruster());
            if (rotor.pitchSource() != null && names.contains(thruster + ".tilt_pitch")) {
                cyclics.add(rotor.pitchSource());
            }
            if (rotor.rollSource() != null && names.contains(thruster + ".tilt_roll")) {
                cyclics.add(rotor.rollSource());
            }
        }
        names.addAll(cyclics);
        Names named = Names.of(root);
        // ADR-208 D4 : le regard d'un siège se réplique, son rang dit s'il existe.
        Map<String, Integer> seats = ranks(root, "seats", "name");
        List<String> sent = new ArrayList<>();
        for (String name : names) {
            Source kind = kind(name);
            if (name == null || kind == null || sent.size() == MAX_READINGS) {
                continue;
            }
            Integer index = index(kind, name, Map.of(), seats, Map.of(), Map.of(), Variables.of(new JsonObject()),
                    EnergySpec.NONE, List.of(), List.of(), named);
            if (index != null && replicable(kind, index)) {
                sent.add(name);
            }
        }
        return List.copyOf(sent);
    }

    /**
     * {@return toutes les sources de l'ANNEXE A.4 que cette definition sait lire, dans l'ordre de l'annexe} : celles de
     * {@code /axion sources} (ADR-204 D10). Les sources des mods n'y sont pas.
     *
     * @param root le document de la definition
     */
    public static List<String> available(JsonObject root) {
        List<String> candidates = new ArrayList<>();
        for (String field : List.of("speed", "forward_speed", "throttle", "brake", "steer", "handbrake", "wet", "pitch",
                "roll", "yaw", "held")) {
            candidates.add("vehicle." + field);
        }
        for (String field : List.of("rpm", "load", "running")) {
            candidates.add("engine." + field);
        }
        // ADR-214 D6 : la température du moteur, quand la definition en déclare une.
        if (dev.axion.definition.Thermals.keys(root).contains(dev.axion.definition.Thermals.ENGINE)) {
            candidates.add("engine.temperature");
        }
        candidates.add("transmission.gear");
        candidates.add("transmission.shifting");
        for (String field : List.of("fuel", "fuel_ratio", "battery")) {
            candidates.add("energy." + field);
        }
        for (String store : storeNames(root)) {
            candidates.add("energy." + store + ".amount");
            candidates.add("energy." + store + ".ratio");
        }
        for (String motor : dev.axion.definition.ElectricMotors.names(root)) {
            candidates.add("motor." + motor + ".rpm");
            candidates.add("motor." + motor + ".power");
        }
        for (String thruster : dev.axion.definition.Thrusters.names(root)) {
            candidates.add("thruster." + thruster + ".thrust");
            candidates.add("thruster." + thruster + ".ratio");
            candidates.add("thruster." + thruster + ".immersion");
            // ADR-214 D6, D9 : sa température et ce qu'il avale.
            if (dev.axion.definition.Thermals.keys(root).contains("thruster." + thruster)) {
                candidates.add("thruster." + thruster + ".temperature");
            }
            candidates.add("thruster." + thruster + ".ingested");
            candidates.add("thruster." + thruster + ".collective");
            if (dev.axion.definition.Thrusters.shafted(root)
                    .contains(dev.axion.definition.Thrusters.names(root).indexOf(thruster))) {
                candidates.add("thruster." + thruster + ".rpm");
            }
            if (dev.axion.definition.Rotors.tilting(root)
                    .contains(dev.axion.definition.Thrusters.names(root).indexOf(thruster))) {
                candidates.add("thruster." + thruster + ".tilt_pitch");
                candidates.add("thruster." + thruster + ".tilt_roll");
            }
        }
        for (String load : dev.axion.definition.Loads.names(root)) {
            candidates.add("load." + load + ".mass");
            candidates.add("load." + load + ".level");
        }
        for (String ballast : dev.axion.definition.Ballasts.names(root)) {
            candidates.add("ballast." + ballast + ".level");
        }
        for (String surface : dev.axion.definition.Foils.names(root)) {
            for (String field : List.of("deflection", "alpha", "lift", "stalled")) {
                candidates.add("surface." + surface + "." + field);
            }
        }
        for (String envelope : dev.axion.definition.Envelopes.names(root)) {
            candidates.add("envelope." + envelope + ".temperature");
            candidates.add("envelope." + envelope + ".lift");
        }
        boolean retracting = !dev.axion.definition.Retracts.commands(root).isEmpty();
        for (String wheel : ranked(ranks(root, "wheels", "node"))) {
            for (String field : List.of("spin_angle", "steer_angle", "compression", "on_ground", "wear")) {
                candidates.add("wheel." + wheel + "." + field);
            }
            // CAP-100 : la position d'une roue escamotable, quand la definition en déclare une.
            if (retracting) {
                candidates.add("wheel." + wheel + ".retraction");
            }
        }
        List<String> bodyFields = List.of("linear_speed", "angular_speed", "yaw", "pitch", "roll", "on_ground",
                "in_fluid", "vertical_speed", "altitude", "immersion", "airspeed", "angle_of_attack", "sideslip", "depth",
                "fluid_density");
        for (String field : List.of("wind_x", "wind_y", "wind_z", "wind_speed", "air_density", "air_temperature")) {
            candidates.add("env." + field);
        }
        for (String field : bodyFields) {
            candidates.add("body." + field);
        }
        // ADR-214 D8 : le sillage subi, quand le véhicule traîne.
        candidates.add("body.wake");
        Names named = Names.of(root);
        for (String body : named.bodies()) {
            if (body != null) {
                for (String field : bodyFields) {
                    candidates.add("body." + body + "." + field);
                }
            }
        }
        java.util.Set<String> commanded = dev.axion.definition.JointMotors.of(root).stream()
                .map(dev.axion.definition.JointMotors.Motor::name).collect(java.util.stream.Collectors.toSet());
        for (String joint : named.joints()) {
            if (joint != null) {
                for (String field : List.of("position", "velocity", "force", "torque", "jammed", "broken")) {
                    candidates.add("joint." + joint + "." + field);
                }
                // ADR-216 D4 : la consigne, pour un joint dont le moteur se commande.
                if (commanded.contains(joint)) {
                    candidates.add("joint." + joint + ".command");
                }
            }
        }
        // ADR-216 D5 : la vitesse et le parcours de chaque surface mobile.
        for (String surface : named.movingSurfaces()) {
            if (surface != null) {
                candidates.add("surface." + surface + ".speed");
                candidates.add("surface." + surface + ".travel");
            }
        }
        // ADR-219 D9 : l'allure et la vitesse d'un marcheur, l'appui et la phase de chacune de ses pattes.
        if (!named.legs().isEmpty()) {
            candidates.add("legs.gait");
            candidates.add("legs.speed");
        }
        for (String leg : named.legs()) {
            if (leg != null) {
                candidates.add("leg." + leg + ".on_ground");
                candidates.add("leg." + leg + ".phase");
            }
        }
        // ADR-217 D6 : chaque chenille, et la compression de chacun de ses galets.
        for (int track = 0; track < named.tracks().size(); track++) {
            String declared = named.tracks().get(track);
            if (declared == null) {
                continue;
            }
            for (String field : List.of("speed", "travel", "on_ground", "slip", "slip_lateral", "load")) {
                candidates.add("track." + declared + "." + field);
            }
            for (String node : named.roadWheels().get(track)) {
                if (node != null) {
                    candidates.add("road_wheel." + node + ".compression");
                }
            }
        }
        // ADR-218 D10 : la voie et chaque bogie d'un véhicule sur rails.
        if (!named.bogies().isEmpty()) {
            candidates.add("rail.on_track");
        }
        for (String bogie : named.bogies()) {
            if (bogie != null) {
                for (String field : List.of("speed", "travel", "grade", "curvature", "derailed", "section")) {
                    candidates.add("bogie." + bogie + "." + field);
                }
            }
        }
        for (String socket : ranked(ranks(root, "sockets", "name"))) {
            candidates.add("socket." + socket + ".misalignment");
            for (String field : List.of("length", "tension", "attached")) {
                candidates.add("attach." + socket + "." + field);
            }
        }
        for (String seat : ranked(ranks(root, "seats", "name"))) {
            candidates.add("seat." + seat + ".occupied");
        }
        for (String seat : lookingSeats(root)) {
            candidates.add("seat." + seat + ".look_yaw");
            candidates.add("seat." + seat + ".look_pitch");
        }
        for (String sensor : ranked(ranks(root, "sensors", "name"))) {
            candidates.add("sensor." + sensor + ".count");
        }
        candidates.add("time.seconds");
        for (String field : List.of("time", "sky_light", "rain")) {
            candidates.add("world." + field);
        }
        Variables variables = Variables.of(root);
        for (int i = 0; i < variables.size(); i++) {
            candidates.add("var." + variables.get(i).name());
        }
        for (Axis axis : named.axes()) {
            candidates.add("input." + axis.name());
        }
        List<String> known = new ArrayList<>();
        for (String candidate : candidates) {
            if (!known.contains(candidate) && probe(root, candidate) != null) {
                known.add(candidate);
            }
        }
        return List.copyOf(known);
    }

    /** Les noms des sièges qui demandent le regard (ADR-208 D4). */
    private static List<String> lookingSeats(JsonObject root) {
        List<String> looking = new ArrayList<>();
        if (root.get("seats") instanceof JsonArray seats) {
            for (JsonElement element : seats) {
                if (element instanceof JsonObject seat && text(seat, "name") != null
                        && seat.get("look") instanceof JsonPrimitive look && look.isBoolean() && look.getAsBoolean()) {
                    looking.add(text(seat, "name"));
                }
            }
        }
        return looking;
    }

    /** Les noms d'une table nom → rang, rangés par rang, sans trou. */
    private static List<String> ranked(Map<String, Integer> ranks) {
        return names(ranks).stream().filter(java.util.Objects::nonNull).toList();
    }

    /** Les noms des réserves d'énergie de la definition. */
    private static List<String> storeNames(JsonObject root) {
        EnergySpec energy = EnergySpec.of(root);
        List<String> stores = new ArrayList<>();
        if (root.get("energy") instanceof JsonObject declared && declared.get("stores") instanceof JsonArray list) {
            for (JsonElement store : list) {
                if (store instanceof JsonObject object && text(object, "name") != null
                        && energy.indexOf(text(object, "name")) >= 0) {
                    stores.add(text(object, "name"));
                }
            }
        }
        return stores;
    }

    /** Lectures envoyées par assembly, au plus : leur nombre tient sur un octet. */
    public static final int MAX_READINGS = 255;

    /** {@return vrai si un client ne peut pas calculer cette lecture sur les poses et la vitesse que les snapshots portent} */
    private static boolean replicable(Source kind, int index) {
        return switch (kind) {
            case BODY_ON_GROUND, BODY_IN_FLUID, BODY_IMMERSION, JOINT_POSITION, JOINT_VELOCITY, JOINT_FORCE,
                    JOINT_TORQUE, JOINT_COMMAND -> true;
            // ADR-208 D4 : un autre client ne connaît pas le regard d'un siège.
            case SEAT_LOOK_YAW, SEAT_LOOK_PITCH -> true;
            // ADR-215 D7 : seul le natif sait l'équilibre ; le passager le reçoit.
            case BALANCE_FALLEN, BALANCE_LEAN_TARGET -> true;
            // ADR-219 D9 : seul le natif sait les pieds posés et la phase du cycle.
            case LEG_ON_GROUND, LEG_PHASE, LEGS_GAIT, LEGS_SPEED -> true;
            // ADR-218 D10 : seul le natif sait les bogies.
            case RAIL_ON_TRACK, BOGIE_SPEED, BOGIE_TRAVEL, BOGIE_GRADE, BOGIE_CURVATURE, BOGIE_DERAILED, BOGIE_SECTION -> true;
            // ADR-214 D4 : seul le natif sait le braquage et l'incidence d'une surface.
            case SURFACE_DEFLECTION, SURFACE_ALPHA, SURFACE_LIFT, SURFACE_STALLED -> true;
            // ADR-217 D6 : seul le natif sait la bande, ses glissements et la compression de ses galets.
            case TRACK_SPEED, TRACK_TRAVEL, TRACK_ON_GROUND, TRACK_SLIP, TRACK_SLIP_LATERAL, TRACK_LOAD,
                    TRACK_COMPRESSION -> true;
            // ADR-214 D7 : seul le natif sait la température et la poussée d'une enveloppe.
            case ENVELOPE_TEMPERATURE, ENVELOPE_LIFT -> true;
            // ADR-214 D6, D9 : seul le natif sait la température ; seul le serveur sait ce qu'un propulseur avale.
            case ENGINE_TEMPERATURE, THRUSTER_TEMPERATURE, THRUSTER_INGESTED, WAKE -> true;
            // La vitesse du corps racine part avec sa pose ; celle d'un autre corps, non.
            case BODY_LINEAR_SPEED, BODY_ANGULAR_SPEED, BODY_VERTICAL_SPEED, BODY_AIRSPEED, BODY_ANGLE_OF_ATTACK,
                    BODY_SIDESLIP -> index > 0;
            default -> false;
        };
    }

    /** Une lecture d'un socket ; 0 pour un socket sans attache, que le cadre ne connaît pas. */
    private static Double socket(Frame frame, int socket, int reading) {
        int at = socket * Frame.SOCKET_READINGS + reading;
        return at < frame.sockets().length ? frame.sockets()[at] : 0.0;
    }

    private static Double wheel(Reading track, Frame frame) {
        if (track.index() >= frame.wheels().size()) {
            return null;
        }
        Interpolation.WheelPose wheel = frame.wheels().get(track.index());
        return switch (track.source()) {
            case WHEEL_SPIN -> track.index() < frame.spinAngles().length ? frame.spinAngles()[track.index()] : 0.0;
            case WHEEL_STEER -> (double) wheel.steer();
            case WHEEL_COMPRESSION -> (double) wheel.compression();
            case WHEEL_WEAR -> (double) wheel.wear();
            case WHEEL_RETRACTION -> (double) wheel.retraction();
            default -> flag(wheel.onGround());
        };
    }

    private static double flag(boolean value) {
        return value ? 1.0 : 0.0;
    }

    private static double value(Track track, double raw) {
        double source = track.period() > 0.0 ? raw - track.period() * Math.floor(raw / track.period()) : raw;
        double mapped = track.mapX() == null ? source : interpolate(track.mapX(), track.mapY(), source);
        return Math.max(track.low(), Math.min(track.high(), mapped * track.scale()));
    }

    private static double interpolate(double[] xs, double[] ys, double x) {
        if (x <= xs[0]) {
            return ys[0];
        }
        for (int rank = 1; rank < xs.length; rank++) {
            if (x <= xs[rank]) {
                double s = (x - xs[rank - 1]) / (xs[rank] - xs[rank - 1]);
                return ys[rank - 1] + (ys[rank] - ys[rank - 1]) * s;
            }
        }
        return ys[ys.length - 1];
    }

    /** {@code q ← q × r}, {@code r} étant une rotation de {@code angle} autour de l'axe {@code axis}. */
    private static void compose(float[] deltas, int at, int axis, double angle) {
        double half = angle * 0.5;
        float sin = (float) Math.sin(half);
        float cos = (float) Math.cos(half);
        float rx = axis == 0 ? sin : 0f;
        float ry = axis == 1 ? sin : 0f;
        float rz = axis == 2 ? sin : 0f;
        float x = deltas[at];
        float y = deltas[at + 1];
        float z = deltas[at + 2];
        float w = deltas[at + 3];
        deltas[at] = w * rx + x * cos + y * rz - z * ry;
        deltas[at + 1] = w * ry - x * rz + y * cos + z * rx;
        deltas[at + 2] = w * rz + x * ry - y * rx + z * cos;
        deltas[at + 3] = w * cos - x * rx - y * ry - z * rz;
    }
}
