package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.axion.api.assembly.Parameters;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.stream.Stream;

/**
 * Le véhicule d'une definition (PARTIE 12, ADR-159) : ses règles de forme, ses valeurs par défaut et
 * sa section de {@code DEFN}, la disposition d'{@code ax_model::dm::vehicle}.
 *
 * <p>Les valeurs par défaut sont celles des exemples de 12.3 et 12.6. Un rayon de roue n'en a pas : il
 * ne se devine pas.
 */
final class VehicleSpec {

    /**
     * Taille de l'en-tête de la section, en octets : 172, puis le nombre de propulseurs (ADR-204 D3), l'équilibre déclaré
     * ({@code u8}, ADR-215) et les pattes déclarées ({@code u8}, ADR-219).
     */
    static final int HEADER_BYTES = 176;

    /** Taille de l'enregistrement de l'équilibre, en fin de section (ADR-215) : {@code BalanceDesc::BYTES}. */
    static final int BALANCE_BYTES = 32;

    /** La plus forte inclinaison de consigne, en radians : {@code BalanceDesc::MAX_LEAN}. */
    static final double BALANCE_MAX_LEAN = 1.4;

    /** La plus haute pulsation de l'équilibre, en rad/s : {@code BalanceDesc::MAX_RESPONSE}. */
    static final double BALANCE_MAX_RESPONSE = 100;

    /** Le plus fort taux d'amortissement de l'équilibre : {@code BalanceDesc::MAX_DAMPING}. */
    static final double BALANCE_MAX_DAMPING = 10;

    /** Le plus fort couple de l'équilibre et du pilote, en N·m : {@code BalanceDesc::MAX_TORQUE}. */
    static final double BALANCE_MAX_TORQUE = 1e6;

    /** La plus haute vitesse « à l'arrêt », en m/s : {@code BalanceDesc::MAX_REST_SPEED}. */
    static final double BALANCE_MAX_REST_SPEED = 50;

    /** Taille de l'en-tête de l'enregistrement des pattes, en fin de section (ADR-219). */
    static final int LEGS_HEADER_BYTES = 48;

    /** Taille d'une patte, ses références de nodes non comprises. */
    static final int LEG_BYTES = 28;

    /** Taille d'une allure, ses phases non comprises. */
    static final int GAIT_BYTES = 16;

    /** Au plus ce nombre de pattes (ADR-219 D1) : {@code MAX_LEGS} du natif. */
    static final int MAX_LEGS = 32;

    /** Au plus ce nombre d'allures (ADR-219 D1) : {@code MAX_GAITS} du natif. */
    static final int MAX_GAITS = 8;

    /** Les nodes d'une chaîne, de la hanche au pied : un segment au moins. */
    static final int LEG_MIN_NODES = 2;

    /** Les nodes d'une chaîne au plus : huit segments, {@code MAX_SEGMENTS} du natif. */
    static final int LEG_MAX_NODES = 9;

    /** La plus haute marche qu'une patte monte ou descende, en mètres. */
    static final double LEG_MAX_STEP_HEIGHT = 4;

    /** La plus haute vitesse d'une allure, en m/s. */
    static final double GAIT_MAX_SPEED = 100;

    /** La plus longue période d'une allure, en secondes. */
    static final double GAIT_MAX_PERIOD = 60;

    /** La plus haute levée d'un pied, en mètres. */
    static final double GAIT_MAX_LIFT = 4;

    /** La plus forte raideur du soutien, relative à la masse. */
    static final double SUPPORT_MAX_STIFFNESS = 1000;

    /** Le plus fort amortissement du soutien, relatif à la masse. */
    static final double SUPPORT_MAX_DAMPING = 1000;

    /** La plus haute vitesse de rotation d'un marcheur, en rad/s. */
    static final double LEGS_MAX_TURN_RATE = 20;

    /** La vitesse de rotation d'un marcheur sans {@code turn_rate}, en rad/s. */
    private static final float LEGS_TURN_RATE = 1f;

    private static final int LEGS_EDGE_WALK = 1;
    private static final int LEGS_BALANCE = 2;
    private static final int LEGS_SLOPE = 4;
    private static final int LEGS_GET_UP = 8;
    private static final int LEGS_ENERGY = 16;

    /** La course de la hauteur du corps, en mètres, au plus (ADR-219 D9) : {@code legs.height_range}. */
    static final double LEGS_MAX_HEIGHT_RANGE = 10;

    /** La plus forte force d'un pied, en newtons : {@code legs.max_force}. */
    static final double LEGS_MAX_FORCE = 1e9;

    /** Le plus fort facteur de vitesse : {@code legs.speed_scale}. */
    static final double LEGS_MAX_SPEED_SCALE = 100;

    /** Au plus ce nombre de propulseurs (ADR-204 D2) : {@code MAX_THRUSTERS} du natif. */
    static final int MAX_THRUSTERS = 16;

    /** L'en-tête des rails, toujours en fin de section (ADR-218, {@code DEFN} 10) : {@code RailDesc::HEADER_BYTES}. */
    static final int RAIL_HEADER_BYTES = 4;

    /** Les rails motorisés : {@code RailDesc::POWERED_BYTES}. */
    static final int RAIL_POWERED_BYTES = 16;

    /** La traction : {@code RailDesc::TRACTION_BYTES}. */
    static final int RAIL_TRACTION_BYTES = 24;

    /** La marche arrière d'une traction qui ne dit pas sa vitesse : le tiers de la marche avant (ADR-218 D6). */
    static final float RAIL_REVERSE_SHARE = 1f / 3f;

    /** Un bogie : {@code RailDesc::BOGIE_BYTES}. */
    static final int RAIL_BOGIE_BYTES = 40;

    /** Au plus ce nombre de bogies : {@code RailDesc::MAX_BOGIES}. */
    static final int RAIL_MAX_BOGIES = 32;

    /** Au plus ce nombre d'essieux par bogie : {@code RailDesc::MAX_AXLES}. */
    static final int RAIL_MAX_AXLES = 4;

    /** La plus grande distance d'un essieu à son node, et la plus grande hauteur, en blocs : {@code RailDesc::MAX_REACH}. */
    static final double RAIL_MAX_REACH = 64;

    /** La plus forte force d'un essieu, en newtons : {@code RailDesc::MAX_FORCE}. */
    static final double RAIL_MAX_FORCE = 1e7;

    /** La plus haute vitesse des rails motorisés, en m/s : {@code RailDesc::MAX_SPEED}. */
    static final double RAIL_MAX_SPEED = 100;

    /** Le plus grand rapport de déraillement : {@code RailDesc::MAX_DERAIL_RATIO}. */
    static final double RAIL_MAX_DERAIL_RATIO = 10;

    /** Le rapport de déraillement d'un bogie {@code gravity} qui ne le dit pas (ADR-218 D5) : l'effort latéral égal à la charge. */
    static final float RAIL_DERAIL_RATIO = 1f;

    /** La hauteur dont un essieu {@code gravity} se soulève avant de dérailler, s'il ne le dit pas : un pixel, en blocs. */
    static final float RAIL_FLANGE = 0.0625f;

    /** Taille de l'enregistrement d'un propulseur, sa consommation non comprise : {@code ThrusterDesc::BYTES}. */
    static final int THRUSTER_BYTES = 48;

    /** La plus petite norme d'un axe de propulseur (ADR-204 D2) : {@code ThrusterDesc::MIN_AXIS}. */
    static final double MIN_THRUSTER_AXIS = 1e-3;

    /** La part de poussée inverse d'un propulseur sans {@code reverse} : aucune. */
    static final float THRUSTER_REVERSE = 0f;

    /** La réponse d'un propulseur sans {@code response}, en secondes : immédiate. */
    static final float THRUSTER_RESPONSE = 0f;

    /** Le drapeau natif d'un propulseur lié à une source ({@code thruster_flags::COMMANDED}). */
    private static final int THRUSTER_COMMANDED = 1;

    /** Capacité maximale d'un réservoir, en litres (ADR-176 D3). */
    static final float MAX_FUEL_CAPACITY = 100_000f;

    /** Masse maximale d'un litre de carburant, en kg (ADR-176 D3). */
    static final float MAX_UNIT_MASS = 100f;

    /** Consommation maximale, en litres par heure (ADR-176 D3). */
    static final float MAX_CONSUMPTION = 1_000_000f;

    /** Capacité maximale d'une batterie, en unités de charge (ADR-176 D3). */
    static final float MAX_BATTERY = 1_000_000f;

    /** Au plus ce nombre de points de consommation (ADR-176 D3) : {@code EnergyDesc::MAX_POINTS} du natif. */
    static final int MAX_CONSUMPTION_POINTS = 64;

    /** Au plus ce nombre de moteurs électriques (ADR-182 D3) : {@code MAX_MOTORS} du natif. */
    static final int MAX_MOTORS = 4;

    /** Au plus ce nombre de points de couple d'un moteur électrique : {@code MotorDesc::MAX_POINTS} du natif. */
    static final int MAX_MOTOR_POINTS = 64;

    /** Taille de l'enregistrement d'un moteur électrique, sa courbe non comprise. */
    static final int MOTOR_BYTES = 32;

    /** Rendement en traction d'un moteur électrique, sans {@code efficiency}. */
    static final float MOTOR_EFFICIENCY = 0.9f;

    /** Rendement de la récupération d'un moteur qui déclare {@code regen} sans {@code efficiency}. */
    static final float REGEN_EFFICIENCY = 0.7f;

    /** Rendement d'un prolongateur sans {@code efficiency}. */
    static final float GENERATOR_EFFICIENCY = 0.9f;

    /** La part de la réserve sous laquelle un prolongateur démarre, sans {@code start_below}. */
    static final float GENERATOR_START = 0.2f;

    /** La part à laquelle il s'arrête, sans {@code stop_above}. */
    static final float GENERATOR_STOP = 0.8f;

    /** Durée minimale du démarreur, en secondes (ADR-176 D1). */
    static final float MIN_STARTER_TIME = 0.05f;

    /** Durée maximale du démarreur, en secondes (ADR-176 D1). */
    static final float MAX_STARTER_TIME = 10f;

    /** Taille d'une roue, en octets. */
    static final int WHEEL_BYTES = 100;

    /** Taille d'une surface portante, en octets. */
    static final int SURFACE_BYTES = 16;

    private static final int NONE_U16 = 0xFFFF;
    private static final int WHEEL_STEERED = 1;
    private static final int WHEEL_DRIVEN = 2;
    private static final int WHEEL_HANDBRAKE = 4;
    private static final int VEHICLE_POWERTRAIN = 1;
    private static final int VEHICLE_ABS = 2;
    private static final int VEHICLE_TRACTION_CONTROL = 4;
    private static final int VEHICLE_STABILITY_CONTROL = 8;
    private static final int VEHICLE_NO_ENGINE = 16;

    /**
     * Seuil de l'antipatinage par défaut : le glissement d'une roue motrice, rapporté à la vitesse du sol,
     * au-delà duquel le couple du moteur diminue. Choix d'ADR-159 (tranche 3), faute de valeur au CDC.
     */
    static final float TRACTION_SLIP_THRESHOLD = 0.2f;

    /**
     * Tolérance du contrôle de stabilité par défaut, en rad/s : l'écart au lacet visé au-delà duquel une roue
     * est freinée. Choix d'ADR-159 (tranche 3), faute de valeur au CDC.
     */
    static final float STABILITY_YAW_TOLERANCE = 0.15f;

    /*
     * Les défauts des grandeurs réglables (ADR-167 D1) : l'encodage de la section et la table des paramètres les lisent
     * tous deux, pour que la base que Java compose soit exactement celle que le natif reçoit.
     */
    private static final float IDLE_RPM = 800f;
    private static final float MAX_RPM = 7000f;
    private static final float FINAL_DRIVE = 3.7f;
    private static final float FINAL_DRIVE_DIRECT = 1f;
    private static final float SHIFT_TIME = 0.25f;
    private static final float SHIFT_TIME_DIRECT = 0f;
    private static final float MAX_ANGLE = 0.61f;
    private static final float BRAKE_FRONT = 3000f;
    private static final float BRAKE_REAR = 1800f;
    private static final float HANDBRAKE = 4000f;
    private static final float DRAG = 0f;
    private static final float DOWNFORCE = 0f;

    /** Le braquage maximal admis, exclu : la règle de forme de {@code steering.max_angle}. */
    private static final float MAX_ANGLE_LIMIT = (float) (Math.PI / 2);

    private static final List<String> TRANSMISSIONS = List.of("manual", "automatic", "direct");
    private static final List<String> DIFFERENTIALS = List.of("open", "locked", "limited_slip");

    /** ADR-204 D1 : la raison d'un bloc de véhicule sur une definition qui n'en est pas un. */
    private static final String VEHICLE_ONLY =
            "seul un véhicule l'exécute : la definition déclare \"kind\": \"vehicle\" (ADR-204)";

    /** ADR-204 D1 : la raison d'un bloc qui agit sur des roues quand il n'y en a pas. */
    private static final String WHEELS_ONLY = "agit sur des roues ; la definition n'en déclare pas";

    private VehicleSpec() {}

    /**
     * {@return vrai si la definition est un véhicule} À partir du schéma 12, {@code kind} le dit, roues ou non ; avant,
     * au moins une roue (ADR-204 D1, R-1096).
     */
    static boolean declared(JsonObject root) {
        return kindDecides(root)
                ? root.get("kind") instanceof JsonPrimitive kind && "vehicle".equals(kind.getAsString())
                : wheeled(root);
    }

    /** {@return vrai si la definition déclare au moins une roue} */
    private static boolean wheeled(JsonObject root) {
        return root.get("wheels") instanceof JsonArray wheels && !wheels.isEmpty();
    }

    /** {@return vrai si le schéma de la definition juge ses blocs par {@code kind} (ADR-204 D1)} */
    private static boolean kindDecides(JsonObject root) {
        return root.get("schema") instanceof JsonPrimitive schema && schema.isNumber()
                && schema.getAsInt() >= DefinitionRegistry.SCHEMA_TWELVE;
    }

    /**
     * {@return les blocs qu'une definition sans roue d'avant le schéma 12 déclare sans que rien les exécute, par leur
     * chemin} Elle charge comme avant (R-1970), et chacun est nommé à son auteur (ADR-204 D1, CAP-42).
     *
     * @param root la definition, déjà acceptée
     */
    static List<String> ignoredBlocks(JsonObject root) {
        if (kindDecides(root) || wheeled(root)) {
            return List.of();
        }
        return Stream.of("powertrain", "steering", "brakes", "aero", "energy")
                .filter(root::has)
                .map(block -> "$." + block)
                .toList();
    }

    /** ADR-204 D1, R-1096 : au schéma 12, aucun bloc n'est accepté puis ignoré. */
    private static void checkUnexecuted(JsonObject root, BiConsumer<String, String> fault) {
        boolean vehicle = declared(root);
        if (!vehicle) {
            for (String block : List.of("powertrain", "energy", "aero", "propulsion")) {
                if (root.has(block)) {
                    fault.accept("$." + block, VEHICLE_ONLY);
                }
            }
            if (object(root, "vehicle") != null
                    && object(root, "vehicle").get("controllers") instanceof JsonArray controllers
                    && !controllers.isEmpty()) {
                fault.accept("$.vehicle.controllers", VEHICLE_ONLY);
            }
        }
        if (wheeled(root)) {
            return;
        }
        // ADR-217 D3 : la pédale et le frein à main tiennent aussi les barbotins.
        for (String block : Tracks.declared(root) ? List.of("steering") : List.of("steering", "brakes")) {
            if (root.has(block)) {
                fault.accept("$." + block, WHEELS_ONLY);
            }
        }
        JsonObject powertrain = object(root, "powertrain");
        if (vehicle && powertrain != null) {
            for (String key : List.of("differential", "drive_wheels", "traction_control")) {
                if (powertrain.has(key)) {
                    fault.accept("$.powertrain." + key, WHEELS_ONLY);
                }
            }
        }
    }

    /**
     * ADR-204 D1, D2 : ce qu'un véhicule sans roue déclare, à partir du schéma 12. Un groupe motopropulseur y mène au moins
     * un propulseur par l'arbre. Un moteur électrique couplé à la boîte y mène l'arbre des propulseurs (ADR-213 D4, au
     * schéma 18) ; couplé à des roues, ou avant le schéma 18, il n'y mène rien et est refusé plutôt qu'ignoré.
     */
    private static void checkWheelless(JsonObject root, BiConsumer<String, String> fault) {
        JsonObject powertrain = object(root, "powertrain");
        if (powertrain != null) {
            if (!shaftDriven(root) && !Tracks.driven(root)) {
                fault.accept("$.powertrain", "un groupe motopropulseur entraîne au moins une roue ou un propulseur mené"
                        + " par l'arbre (propulsion.thrusters, drive « shaft »), ou une chenille (vehicle.tracks)");
            }
            List<JsonObject> motors = motors(powertrain);
            boolean shaft = root.get("schema") instanceof JsonPrimitive schema && schema.isNumber()
                    && schema.getAsInt() >= DefinitionRegistry.SCHEMA_EIGHTEEN && shaftDriven(root);
            for (int i = 0; i < motors.size(); i++) {
                if (!shaft) {
                    fault.accept("$.powertrain.electric_motors", "un moteur électrique entraîne des roues, ou, au schéma"
                            + " 18, l'arbre des propulseurs (drive « shaft ») : la definition ne déclare ni l'un ni"
                            + " l'autre");
                    break;
                }
                if (motors.get(i).get("coupling") != null) {
                    fault.accept("$.powertrain.electric_motors[" + i + "].coupling", "sans roue, un moteur électrique se"
                            + " couple à la boîte, qui mène l'arbre des propulseurs : retirer « coupling »");
                }
            }
            checkPowertrain(powertrain, new JsonArray(), root, fault);
        }
        checkEnergy(root, fault);
        checkGenerator(root, fault);
        checkAero(object(root, "aero"), fault);
        checkPropulsion(root, fault);
    }

    /** {@return les propulseurs de la definition, dans leur ordre ; vide sans} */
    static List<JsonObject> thrusters(JsonObject root) {
        List<JsonObject> found = new ArrayList<>();
        if (object(root, "propulsion") != null
                && object(root, "propulsion").get("thrusters") instanceof JsonArray list) {
            for (JsonElement thruster : list) {
                if (thruster instanceof JsonObject declared) {
                    found.add(declared);
                }
            }
        }
        return found;
    }

    /** {@return vrai si la definition déclare un propulseur mené par l'arbre (ADR-204 D2)} */
    private static boolean shaftDriven(JsonObject root) {
        return thrusters(root).stream().anyMatch(thruster -> "shaft".equals(string(thruster, "drive")));
    }

    /**
     * ADR-204 D2 : ce que chaque entraînement admet. Un propulseur mené par l'arbre déclare son couple et son régime
     * d'arbre, ne brûle rien lui-même et demande un groupe motopropulseur ; un direct n'a ni couple ni régime, et une
     * réserve va avec sa consommation. Un axe a une norme d'au moins 10⁻³.
     */
    private static void checkPropulsion(JsonObject root, BiConsumer<String, String> fault) {
        List<JsonObject> thrusters = thrusters(root);
        for (int i = 0; i < thrusters.size(); i++) {
            JsonObject thruster = thrusters.get(i);
            String at = "$.propulsion.thrusters[" + i + "]";
            if (thruster.get("axis") instanceof JsonArray axis) {
                double x = axis.get(0).getAsDouble();
                double y = axis.get(1).getAsDouble();
                double z = axis.get(2).getAsDouble();
                if (!(Math.sqrt(x * x + y * y + z * z) >= MIN_THRUSTER_AXIS)) {
                    fault.accept(at + ".axis", "un axe de norme au moins " + MIN_THRUSTER_AXIS);
                }
            }
            // ADR-213 D5, A247 : l'axe de rotation d'une poussée vectorielle a, comme celui de la poussée, une norme d'au
            // moins 10⁻³.
            if (thruster.get("gimbal") instanceof JsonObject gimbal && gimbal.get("axis") instanceof JsonArray turn) {
                double x = turn.get(0).getAsDouble();
                double y = turn.get(1).getAsDouble();
                double z = turn.get(2).getAsDouble();
                if (!(Math.sqrt(x * x + y * y + z * z) >= MIN_THRUSTER_AXIS)) {
                    fault.accept(at + ".gimbal.axis", "un axe de norme au moins " + MIN_THRUSTER_AXIS);
                }
            }
            if ("shaft".equals(string(thruster, "drive"))) {
                for (String key : List.of("max_torque", "shaft_rpm")) {
                    if (thruster.get(key) == null) {
                        fault.accept(at, "un propulseur mené par l'arbre déclare « " + key + " »");
                    }
                }
                for (String key : List.of("store", "consumption")) {
                    if (thruster.has(key)) {
                        fault.accept(at + "." + key, "un propulseur mené par l'arbre ne brûle rien : son moteur brûle");
                    }
                }
                if (object(root, "powertrain") == null) {
                    fault.accept(at + ".drive", "un propulseur mené par l'arbre demande un groupe motopropulseur"
                            + " (powertrain)");
                }
            } else {
                for (String key : List.of("max_torque", "shaft_rpm")) {
                    if (thruster.has(key)) {
                        fault.accept(at + "." + key, "seul un propulseur mené par l'arbre (drive « shaft ») le déclare");
                    }
                }
                if (thruster.has("store") != thruster.has("consumption")) {
                    fault.accept(at, "« store » et « consumption » vont ensemble : la réserve qu'il brûle, et comment");
                }
                if (thruster.has("consumption")) {
                    checkConsumption(thruster, at, fault);
                }
            }
        }
    }

    /**
     * Juge un véhicule dont la structure est déjà conforme au schéma.
     *
     * @param root la definition
     * @param fault reçoit le chemin JSON et le message de chaque faute
     */
    static void check(JsonObject root, BiConsumer<String, String> fault) {
        if (kindDecides(root)) {
            checkUnexecuted(root, fault);
        }
        checkBalance(root, fault);
        checkRail(root, fault);
        checkLegs(root, fault);
        if (!wheeled(root)) {
            if (kindDecides(root)) {
                if (declared(root)) {
                    checkWheelless(root, fault);
                }
            } else if (object(root, "energy") != null && object(root, "energy").get("stores") != null) {
                // ADR-182 : une réserve vit au natif, dans la section d'un véhicule.
                fault.accept("$.energy.stores", "les réserves vivent sur un véhicule : la definition déclare des roues"
                        + " (wheels)");
            }
            return;
        }
        if (!(root.get("kind") instanceof JsonPrimitive kind) || !"vehicle".equals(kind.getAsString())) {
            fault.accept("$.wheels", "des roues n'existent que sur une definition de kind « vehicle »");
        }
        JsonArray wheels = root.getAsJsonArray("wheels");
        Map<String, List<Integer>> axles = new LinkedHashMap<>();
        for (int i = 0; i < wheels.size(); i++) {
            checkWheel(wheels.get(i).getAsJsonObject(), i, axles, fault);
        }
        axles.forEach((axle, members) -> {
            if (members.size() != 2) {
                fault.accept("$.wheels[" + members.get(0) + "].axle", "l'essieu « " + axle + " » compte "
                        + members.size() + " roue(s), il en faut 2 (R-1061)");
            } else if (antiRoll(wheels, members.get(0)) != antiRoll(wheels, members.get(1))) {
                fault.accept("$.wheels[" + members.get(1) + "].suspension.anti_roll",
                        "les deux roues de l'essieu « " + axle + " » déclarent le même anti-roulis");
            }
        });
        checkAgreement(wheels, "steering", "steered_wheels", object(root, "steering"), "$.steering", fault);
        checkAgreement(wheels, "powered", "drive_wheels", object(root, "powertrain"), "$.powertrain", fault);
        if (object(root, "powertrain") != null) {
            checkPowertrain(object(root, "powertrain"), wheels, root, fault);
        }
        checkEnergy(root, fault);
        checkMotors(root, fault);
        checkGenerator(root, fault);
        checkSteering(object(root, "steering"), fault);
        checkBrakes(object(root, "brakes"), fault);
        checkAero(object(root, "aero"), fault);
        checkPropulsion(root, fault);
    }

    /** {@return l'équilibre que la definition déclare (ADR-215 D1), {@code null} sans} */
    static JsonObject balance(JsonObject root) {
        return object(object(root, "vehicle"), "balance");
    }

    /**
     * ADR-215 D1, R-1096 : l'équilibre demande au moins une roue, sans regarder leur nombre ni leur disposition, et un
     * angle de chute au-delà de l'inclinaison de consigne la plus forte.
     */
    private static void checkBalance(JsonObject root, BiConsumer<String, String> fault) {
        JsonObject balance = balance(root);
        if (balance == null) {
            return;
        }
        if (!wheeled(root)) {
            fault.accept("$.vehicle.balance", "tient un véhicule sur ses roues ; la definition n'en déclare pas (R-1096)");
        }
        if (balance.get("max_lean") != null && balance.get("fall_angle") != null
                && !(balance.get("fall_angle").getAsDouble() > balance.get("max_lean").getAsDouble())) {
            fault.accept("$.vehicle.balance.fall_angle", "plus grand que max_lean : au-delà, l'équilibre lâche");
        }
    }

    /** {@return les pattes que la definition déclare (ADR-219 D1), {@code null} sans} */
    static JsonObject legs(JsonObject root) {
        return object(object(root, "vehicle"), "legs");
    }

    /**
     * ADR-219 D1 : des pattes n'existent que sur un véhicule, roues ou non ; ce que le schéma n'exprime pas — un
     * {@code bend} qui n'est pas nul, une phase sous 1 — se juge ici.
     */
    private static void checkLegs(JsonObject root, BiConsumer<String, String> fault) {
        JsonObject legs = legs(root);
        if (legs == null) {
            return;
        }
        if (!declared(root)) {
            fault.accept("$.vehicle.legs", VEHICLE_ONLY);
        }
        JsonArray list = legs.getAsJsonArray("list");
        for (int i = 0; i < list.size(); i++) {
            JsonObject leg = list.get(i).getAsJsonObject();
            String at = "$.vehicle.legs.list[" + i + "]";
            JsonArray bend = leg.getAsJsonArray("bend");
            if (!finite(bend)) {
                fault.accept(at + ".bend", "trois nombres finis");
            } else if (bend.get(0).getAsFloat() == 0f && bend.get(1).getAsFloat() == 0f
                    && bend.get(2).getAsFloat() == 0f) {
                fault.accept(at + ".bend", "un côté de pliure qui n'est pas nul");
            }
            if (!finite(leg.getAsJsonArray("stance"))) {
                fault.accept(at + ".stance", "deux nombres finis");
            }
        }
        // ADR-219 D9 : la réserve que la marche vide et sa consommation vont ensemble, comme celles d'un propulseur.
        if (legs.has("store") != legs.has("consumption")) {
            fault.accept("$.vehicle.legs", "« store » et « consumption » vont ensemble : la réserve que la marche vide, et"
                    + " comment");
        } else if (legs.has("consumption")) {
            checkConsumption(legs, "$.vehicle.legs", fault);
        }
        if (legs.get("gaits") instanceof JsonArray gaits) {
            for (int i = 0; i < gaits.size(); i++) {
                JsonObject phases = object(gaits.get(i).getAsJsonObject(), "phase");
                if (phases == null) {
                    continue;
                }
                for (Map.Entry<String, JsonElement> phase : phases.entrySet()) {
                    // Jugée telle qu'elle part au natif : un nombre tout proche de 1 s'y arrondit à 1.
                    if (!(phase.getValue().getAsFloat() < 1f)) {
                        fault.accept(StrictJson.member("$.vehicle.legs.gaits[" + i + "].phase", phase.getKey()),
                                "une phase de 0 à 1, 1 exclu");
                    }
                }
            }
        }
    }

    /** {@return vrai si chaque nombre du tableau reste fini sur 32 bits, comme il part au natif} */
    private static boolean finite(JsonArray numbers) {
        for (JsonElement number : numbers) {
            if (!Float.isFinite(number.getAsFloat())) {
                return false;
            }
        }
        return true;
    }

    private static float antiRoll(JsonArray wheels, int index) {
        JsonObject suspension = object(wheels.get(index).getAsJsonObject(), "suspension");
        return number(suspension, "anti_roll", 0f);
    }

    private static void checkWheel(
            JsonObject wheel, int index, Map<String, List<Integer>> axles, BiConsumer<String, String> fault) {
        String at = "$.wheels[" + index + "]";
        if (wheel.get("radius") == null) {
            fault.accept(at, "une roue déclare son rayon");
        } else {
            atLeast(wheel, "radius", at, false, fault);
        }
        atLeast(wheel, "width", at, true, fault);
        atLeast(wheel, "mass", at, false, fault);
        JsonObject suspension = object(wheel, "suspension");
        String sat = at + ".suspension";
        atLeast(suspension, "rest_length", sat, true, fault);
        atLeast(suspension, "max_travel", sat, false, fault);
        atLeast(suspension, "stiffness", sat, true, fault);
        atLeast(suspension, "damping_compression", sat, true, fault);
        atLeast(suspension, "damping_rebound", sat, true, fault);
        atLeast(suspension, "max_force", sat, false, fault);
        atLeast(suspension, "anti_roll", sat, true, fault);
        String axle = string(wheel, "axle");
        if (axle != null) {
            axles.computeIfAbsent(axle, key -> new ArrayList<>()).add(index);
        } else if (number(suspension, "anti_roll", 0f) != 0f) {
            fault.accept(sat + ".anti_roll", "l'anti-roulis agit entre les deux roues d'un essieu déclaré (R-1061)");
        }
    }

    /** La consommation d'un moteur : charge de 0 à 1, strictement croissante, unités par heure. */
    private static void checkConsumption(JsonObject owner, String at, BiConsumer<String, String> fault) {
        if (!(owner.get("consumption") instanceof JsonArray curve) || curve.isEmpty()) {
            fault.accept(at + ".consumption", "un réservoir déclare sa consommation : un point au moins");
        } else if (curve.size() > MAX_CONSUMPTION_POINTS) {
            fault.accept(at + ".consumption", "au plus " + MAX_CONSUMPTION_POINTS + " points");
        } else {
            double previous = -1;
            for (int i = 0; i < curve.size(); i++) {
                JsonArray point = curve.get(i).getAsJsonArray();
                double load = point.get(0).getAsDouble();
                if (load < 0 || load > 1 || load <= previous) {
                    fault.accept(at + ".consumption[" + i + "]", "les charges sont dans [0, 1], strictement croissantes");
                }
                if (point.get(1).getAsDouble() < 0 || point.get(1).getAsDouble() > MAX_CONSUMPTION) {
                    fault.accept(at + ".consumption[" + i + "]", "la consommation est de 0 à " + MAX_CONSUMPTION
                            + " litres (ou unités) par heure");
                }
                previous = load;
            }
        }
    }

    /** ADR-182 D1 : la capacité, la masse et le nom de chaque réserve, et leur nombre, batterie comprise. */
    private static void checkStores(JsonObject root, JsonObject energy, BiConsumer<String, String> fault) {
        JsonArray stores = energy.getAsJsonArray("stores");
        boolean dryMass = object(root, "physics") != null && object(root, "physics").get("mass") != null;
        boolean battery = energy.get("battery") != null;
        if (battery && stores.size() >= EnergySpec.MAX_STORES) {
            fault.accept("$.energy.stores", "au plus " + EnergySpec.MAX_STORES + " réserves, la batterie comprise");
        }
        for (int i = 0; i < stores.size(); i++) {
            JsonObject store = stores.get(i).getAsJsonObject();
            String at = "$.energy.stores[" + i + "]";
            if (!(number(store, "capacity", 0f) > 0f) || number(store, "capacity", 0f) > MAX_FUEL_CAPACITY) {
                fault.accept(at + ".capacity", "la capacité d'une réserve est de 0 (exclu) à " + MAX_FUEL_CAPACITY);
            }
            if (number(store, "unit_mass", 0f) < 0f || number(store, "unit_mass", 0f) > MAX_UNIT_MASS) {
                fault.accept(at + ".unit_mass", "la masse d'une unité est de 0 à " + MAX_UNIT_MASS + " kg");
            }
            if (number(store, "unit_mass", 0f) > 0f && !dryMass) {
                fault.accept(at + ".unit_mass", "la masse suit la réserve : la definition déclare physics.mass, la masse"
                        + " à vide");
            }
            if (battery && EnergySpec.BATTERY.equals(string(store, "name"))) {
                fault.accept(at + ".name", "« battery » est la batterie qu'energy.battery déclare");
            }
        }
    }

    /**
     * ADR-182 D1 : la réserve que brûle le moteur ({@code engine.fuel}) et celle du démarreur ({@code starter.store}), qui
     * n'existent qu'avec {@code stores}, distinctes.
     */
    private static void checkEngineStores(JsonObject engine, boolean stores, JsonObject energy,
            BiConsumer<String, String> fault) {
        JsonObject fuel = object(engine, "fuel");
        JsonObject starter = object(engine, "starter");
        String starterStore = string(starter, "store");
        if (fuel != null) {
            if (!stores) {
                fault.accept("$.powertrain.engine.fuel", "le moteur brûle une réserve d'energy.stores");
            }
            checkConsumption(fuel, "$.powertrain.engine.fuel", fault);
        }
        if (starter == null) {
            return;
        }
        String at = "$.powertrain.engine.starter";
        if (starterStore == null) {
            if (starter.get("draw") != null || starter.get("charge_rate") != null) {
                fault.accept(at, "« draw » et « charge_rate » vont avec « store » ; une batterie energy.battery déclare"
                        + " les siens");
            }
            return;
        }
        if (!stores) {
            fault.accept(at + ".store", "le démarreur tire une réserve d'energy.stores");
        }
        if (energy != null && energy.get("battery") != null) {
            fault.accept(at + ".store", "le démarreur tire energy.battery ou une réserve, pas les deux");
        }
        if (starterStore.equals(string(fuel, "store"))) {
            fault.accept(at + ".store", "le moteur et le démarreur ont chacun leur réserve");
        }
        atLeast(starter, "draw", at, true, fault);
        atLeast(starter, "charge_rate", at, true, fault);
    }

    /**
     * ADR-176 D3 : l'énergie d'un véhicule. Un réservoir déclare sa capacité et sa consommation (charge de 0 à 1,
     * strictement croissante, litres par heure) ; une batterie, sa capacité, ce que le démarreur en tire et ce que le
     * moteur lui rend, et exige un démarreur ; la masse par litre exige une masse déclarée, qui est la masse à sec.
     */
    private static void checkEnergy(JsonObject root, BiConsumer<String, String> fault) {
        JsonObject energy = object(root, "energy");
        JsonObject powertrain = object(root, "powertrain");
        JsonObject engine = object(powertrain, "engine");
        boolean stores = energy != null && energy.get("stores") instanceof JsonArray;
        checkEngineStores(engine, stores, energy, fault);
        if (energy == null) {
            return;
        }
        if (stores) {
            checkStores(root, energy, fault);
            if (energy.get("fuel") != null) {
                fault.accept("$.energy.fuel", "avec « stores », le réservoir est une réserve que le moteur nomme"
                        + " (powertrain.engine.fuel)");
            }
        }
        // Une réserve se déclare sans moteur (ADR-182 D1) ; le réservoir et la batterie d'avant nourrissent un moteur.
        if (powertrain == null) {
            if (!stores || energy.get("fuel") != null || energy.get("battery") != null) {
                fault.accept("$.energy", "l'énergie nourrit un groupe motopropulseur : la definition en déclare un");
            }
            return;
        }
        JsonObject fuel = stores ? null : object(energy, "fuel");
        if (fuel != null) {
            String at = "$.energy.fuel";
            if (!(number(fuel, "capacity", 0f) > 0f) || number(fuel, "capacity", 0f) > MAX_FUEL_CAPACITY) {
                fault.accept(at + ".capacity", "la capacité du réservoir est de 0 (exclu) à " + MAX_FUEL_CAPACITY
                        + " litres");
            }
            if (number(fuel, "unit_mass", 0f) < 0f || number(fuel, "unit_mass", 0f) > MAX_UNIT_MASS) {
                fault.accept(at + ".unit_mass", "la masse d'un litre est de 0 à " + MAX_UNIT_MASS + " kg");
            }
            boolean dryMass = object(root, "physics") != null && object(root, "physics").get("mass") != null;
            if (number(fuel, "unit_mass", 0f) > 0f && !dryMass) {
                fault.accept(at + ".unit_mass", "la masse suit le carburant : la definition déclare physics.mass, la masse"
                        + " à sec");
            }
            checkConsumption(fuel, at, fault);
        }
        JsonObject battery = object(energy, "battery");
        if (battery != null) {
            String at = "$.energy.battery";
            if (!(number(battery, "capacity", 0f) > 0f) || number(battery, "capacity", 0f) > MAX_BATTERY) {
                fault.accept(at + ".capacity", "la capacité de la batterie est de 0 (exclu) à " + MAX_BATTERY);
            }
            atLeast(battery, "starter_draw", at, true, fault);
            atLeast(battery, "charge_rate", at, true, fault);
            if (object(powertrain, "engine") == null || object(object(powertrain, "engine"), "starter") == null) {
                fault.accept(at, "une batterie nourrit le démarreur : le moteur déclare powertrain.engine.starter");
            }
        }
    }

    private static void checkPowertrain(
            JsonObject powertrain, JsonArray wheels, JsonObject root, BiConsumer<String, String> fault) {
        JsonObject engine = object(powertrain, "engine");
        boolean electric = !motors(powertrain).isEmpty();
        if (engine != null || !electric) {
            if (engine == null || !(engine.get("torque_curve") instanceof JsonArray curve) || curve.size() < 2) {
                fault.accept("$.powertrain.engine", "un groupe motopropulseur déclare une torque_curve de 2 points au"
                        + " moins, ou des moteurs électriques (electric_motors)");
            } else {
                checkTorqueCurve(curve, "$.powertrain.engine.torque_curve", fault);
            }
        }
        String eat = "$.powertrain.engine";
        atLeast(engine, "idle_rpm", eat, true, fault);
        atLeast(engine, "max_rpm", eat, false, fault);
        atLeast(engine, "inertia", eat, false, fault);
        atLeast(engine, "braking_torque", eat, true, fault);
        if (number(engine, "max_rpm", MAX_RPM) <= number(engine, "idle_rpm", IDLE_RPM)) {
            fault.accept(eat + ".max_rpm", "doit dépasser idle_rpm");
        }
        JsonObject starter = object(engine, "starter");
        if (starter != null) {
            double time = number(starter, "time", 0f);
            if (!(time >= MIN_STARTER_TIME && time <= MAX_STARTER_TIME)) {
                fault.accept(eat + ".starter.time", "le démarreur tourne de " + MIN_STARTER_TIME + " à " + MAX_STARTER_TIME
                        + " secondes (ADR-176 D1)");
            }
        }

        JsonObject transmission = object(powertrain, "transmission");
        String tat = "$.powertrain.transmission";
        if (transmission != null) {
            String type = string(transmission, "type");
            if (type != null && !TRANSMISSIONS.contains(type)) {
                fault.accept(tat + ".type", "« " + type + " » inconnu ; admis : " + String.join(", ", TRANSMISSIONS));
            }
            if (!"direct".equals(type)) {
                checkGears(transmission, tat, fault);
            }
            atLeast(transmission, "final_drive", tat, false, fault);
            atLeast(transmission, "shift_time", tat, true, fault);
            atLeast(transmission, "auto_shift_up_rpm", tat, false, fault);
            atLeast(transmission, "auto_shift_down_rpm", tat, false, fault);
            fraction(transmission, "efficiency", tat, false, fault);
        }
        JsonObject differential = object(powertrain, "differential");
        fraction(differential, "front_rear_split", "$.powertrain.differential", true, fault);
        fraction(differential, "lock", "$.powertrain.differential", true, fault);
        atLeast(object(powertrain, "traction_control"), "slip_threshold", "$.powertrain.traction_control", false, fault);

        boolean driven = powertrain.get("drive_wheels") instanceof JsonArray list && !list.isEmpty();
        for (JsonElement wheel : wheels) {
            driven |= bool(wheel.getAsJsonObject(), "powered");
        }
        // Des moteurs électriques couplés à leurs roues les entraînent eux-mêmes (ADR-182 D3) ; le moteur à combustion et
        // un moteur couplé à la boîte passent par les roues motrices.
        boolean throughGearbox = engine != null && object(engine, "generator") == null || !electric
                || motors(powertrain).stream().anyMatch(motor -> motor.get("coupling") == null);
        // ADR-204 D2 : un propulseur mené par l'arbre est une charge de la sortie de la boîte, comme une roue motrice ; le
        // véhicule sans roue l'a déjà jugé (checkWheelless).
        if (!driven && throughGearbox && !shaftDriven(root) && !wheels.isEmpty()) {
            fault.accept("$.powertrain", "un groupe motopropulseur entraîne au moins une roue ou un propulseur mené par"
                    + " l'arbre");
        }
    }

    /**
     * ADR-182 D4 : un prolongateur charge une réserve qui n'est pas le carburant, avec un moteur à combustion qui donne de
     * la puissance, entre deux seuils croissants.
     */
    private static void checkGenerator(JsonObject root, BiConsumer<String, String> fault) {
        JsonObject engine = object(object(root, "powertrain"), "engine");
        JsonObject generator = object(engine, "generator");
        if (generator == null) {
            return;
        }
        String at = "$.powertrain.engine.generator";
        EnergySpec energy = EnergySpec.of(root);
        int store = energy.indexOf(string(generator, "store"));
        if (store >= 0 && store == energy.fuelStore()) {
            fault.accept(at + ".store", "un prolongateur charge une autre réserve que le carburant qu'il brûle");
        }
        fraction(generator, "efficiency", at, false, fault);
        fraction(generator, "start_below", at, true, fault);
        fraction(generator, "stop_above", at, true, fault);
        if (!(number(generator, "start_below", GENERATOR_START) < number(generator, "stop_above", GENERATOR_STOP))) {
            fault.accept(at + ".stop_above", "doit dépasser start_below");
        }
    }

    private static void checkTorqueCurve(JsonArray curve, String at, BiConsumer<String, String> fault) {
        double previous = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < curve.size(); i++) {
            JsonArray point = curve.get(i).getAsJsonArray();
            if (point.get(0).getAsDouble() <= previous) {
                fault.accept(at + "[" + i + "]", "les régimes sont strictement croissants");
            }
            if (point.get(1).getAsDouble() < 0) {
                fault.accept(at + "[" + i + "]", "couple négatif");
            }
            previous = point.get(0).getAsDouble();
        }
    }

    /** {@return le couple le plus haut d'une courbe, en N·m} */
    private static float peak(JsonArray curve) {
        float peak = 0f;
        for (JsonElement point : curve) {
            peak = Math.max(peak, point.getAsJsonArray().get(1).getAsFloat());
        }
        return peak;
    }

    /** {@return les moteurs électriques d'un groupe motopropulseur, dans leur ordre ; vide sans} */
    static List<JsonObject> motors(JsonObject powertrain) {
        List<JsonObject> found = new ArrayList<>();
        if (powertrain != null && powertrain.get("electric_motors") instanceof JsonArray list) {
            for (JsonElement motor : list) {
                if (motor instanceof JsonObject declared) {
                    found.add(declared);
                }
            }
        }
        return found;
    }

    /**
     * ADR-182 D3 : chaque moteur électrique tire une réserve en kWh qui n'est pas le carburant, sa courbe de couple est
     * croissante en régime, ses rendements dans ]0, 1] ou [0, 1], et, couplé à des roues, chacune une seule fois.
     */
    private static void checkMotors(JsonObject root, BiConsumer<String, String> fault) {
        List<JsonObject> motors = motors(object(root, "powertrain"));
        if (motors.isEmpty()) {
            return;
        }
        EnergySpec energy = EnergySpec.of(root);
        for (int i = 0; i < motors.size(); i++) {
            JsonObject motor = motors.get(i);
            String at = "$.powertrain.electric_motors[" + i + "]";
            int store = energy.indexOf(string(motor, "store"));
            if (store >= 0 && store == energy.fuelStore()) {
                fault.accept(at + ".store", "le carburant que le moteur brûle ne nourrit pas un moteur électrique");
            }
            if (!(motor.get("torque_curve") instanceof JsonArray curve) || curve.isEmpty()) {
                fault.accept(at + ".torque_curve", "un moteur électrique déclare sa courbe de couple : un point au moins");
            } else {
                if (curve.size() > MAX_MOTOR_POINTS) {
                    fault.accept(at + ".torque_curve", "au plus " + MAX_MOTOR_POINTS + " points");
                }
                checkTorqueCurve(curve, at + ".torque_curve", fault);
                if (peak(curve) <= 0f) {
                    fault.accept(at + ".torque_curve", "un moteur donne un couple à un régime au moins");
                }
            }
            fraction(motor, "efficiency", at, false, fault);
            JsonObject regen = object(motor, "regen");
            atLeast(regen, "lift_off", at + ".regen", true, fault);
            atLeast(regen, "brake", at + ".regen", true, fault);
            fraction(regen, "efficiency", at + ".regen", true, fault);
            JsonObject coupling = object(motor, "coupling");
            if (coupling != null && coupling.get("wheels") instanceof JsonArray named
                    && (named.isEmpty() || names(named).size() != named.size())) {
                fault.accept(at + ".coupling.wheels", "une roue au moins, chacune une seule fois");
            }
        }
    }

    private static void checkGears(JsonObject transmission, String at, BiConsumer<String, String> fault) {
        if (!(transmission.get("gears") instanceof JsonArray gears)) {
            fault.accept(at, "une boîte manuelle ou automatique déclare ses rapports (gears)");
            return;
        }
        int neutral = 0;
        int forward = 0;
        for (JsonElement gear : gears) {
            if (gear.getAsDouble() == 0) {
                neutral++;
            } else if (gear.getAsDouble() > 0) {
                forward++;
            }
        }
        if (neutral != 1) {
            fault.accept(at + ".gears", "un seul rapport nul, le point mort ; " + neutral + " ici");
        }
        if (forward == 0) {
            fault.accept(at + ".gears", "au moins un rapport de marche avant");
        }
    }

    private static void checkSteering(JsonObject steering, BiConsumer<String, String> fault) {
        if (steering == null) {
            return;
        }
        String at = "$.steering";
        atLeast(steering, "max_angle", at, false, fault);
        if (number(steering, "max_angle", MAX_ANGLE) >= MAX_ANGLE_LIMIT) {
            fault.accept(at + ".max_angle", "en radians, sous π/2");
        }
        atLeast(steering, "speed", at, false, fault);
        atLeast(steering, "return_speed", at, false, fault);
        fraction(steering, "speed_sensitivity", at, true, fault);
        fraction(steering, "ackermann", at, true, fault);
    }

    private static void checkBrakes(JsonObject brakes, BiConsumer<String, String> fault) {
        if (brakes == null) {
            return;
        }
        String at = "$.brakes";
        atLeast(brakes, "max_torque_front", at, true, fault);
        atLeast(brakes, "max_torque_rear", at, true, fault);
        atLeast(brakes, "handbrake_torque", at, true, fault);
        atLeast(object(brakes, "abs"), "slip_threshold", at + ".abs", false, fault);
        atLeast(object(brakes, "stability_control"), "yaw_tolerance", at + ".stability_control", false, fault);
    }

    private static void checkAero(JsonObject aero, BiConsumer<String, String> fault) {
        if (aero == null) {
            return;
        }
        atLeast(aero, "drag_coefficient", "$.aero", true, fault);
        atLeast(aero, "frontal_area", "$.aero", true, fault);
        if (aero.get("surfaces") instanceof JsonArray surfaces) {
            for (int i = 0; i < surfaces.size(); i++) {
                JsonObject surface = surfaces.get(i).getAsJsonObject();
                String at = "$.aero.surfaces[" + i + "]";
                if (surface.get("node") == null) {
                    fault.accept(at, "une surface portante est portée par un node");
                }
                if (surface.get("area") == null) {
                    fault.accept(at, "une surface portante déclare son aire");
                } else {
                    atLeast(surface, "area", at, false, fault);
                }
            }
        }
    }

    /** ADR-159 D7 : le drapeau d'une roue et la liste de son bloc ne se contredisent pas. */
    private static void checkAgreement(
            JsonArray wheels, String flag, String listName, JsonObject block, String at,
            BiConsumer<String, String> fault) {
        if (block == null || !(block.get(listName) instanceof JsonArray list)) {
            return;
        }
        Set<String> listed = names(list);
        for (int i = 0; i < wheels.size(); i++) {
            JsonObject wheel = wheels.get(i).getAsJsonObject();
            if (wheel.get(flag) != null
                    && wheel.get(flag).getAsBoolean() != listed.contains(string(wheel, "node"))) {
                fault.accept("$.wheels[" + i + "]." + flag, "contredit " + at + "." + listName);
            }
        }
    }

    /** {@return la taille de la section d'une definition qui déclare un véhicule} */
    static int size(JsonObject root) {
        JsonObject powertrain = object(root, "powertrain");
        JsonObject engine = object(powertrain, "engine");
        JsonObject transmission = object(powertrain, "transmission");
        JsonObject aero = object(root, "aero");
        return HEADER_BYTES
                + count(root, "wheels") * WHEEL_BYTES
                + thrusters(root).stream()
                        .mapToInt(thruster -> THRUSTER_BYTES + count(thruster, "consumption") * 8).sum()
                + count(engine, "torque_curve") * 8
                + count(transmission, "gears") * 4
                + count(aero, "surfaces") * SURFACE_BYTES
                + consumption(root).size() * 8
                + motors(powertrain).stream()
                        .mapToInt(motor -> MOTOR_BYTES + count(motor, "torque_curve") * 8).sum()
                + (balance(root) != null ? BALANCE_BYTES : 0)
                + RAIL_HEADER_BYTES
                + (object(rail(root), "powered_rail") != null ? RAIL_POWERED_BYTES : 0)
                + (object(rail(root), "traction") != null ? RAIL_TRACTION_BYTES : 0)
                + count(rail(root), "bogies") * RAIL_BOGIE_BYTES
                + legsSize(legs(root))
                + Foils.size(root)
                + Envelopes.size(root)
                + Thermals.size(root)
                + Wakes.size(root);
    }

    /** {@return les rails que la definition déclare (ADR-218 D3), {@code null} sans} */
    static JsonObject rail(JsonObject root) {
        return object(object(root, "vehicle"), "rail");
    }

    /**
     * ADR-218 D3, D5 : un véhicule sur rails est un véhicule ; un bogie retenu ({@code captive}) n'a ni rapport de
     * déraillement ni boudin, un bogie porté ({@code gravity}) ne casse pas ({@code break_force}) ; et les rails motorisés
     * demandent des bogies.
     */
    private static void checkRail(JsonObject root, BiConsumer<String, String> fault) {
        JsonObject rail = rail(root);
        if (rail == null) {
            return;
        }
        if (!declared(root)) {
            fault.accept("$.vehicle.rail", "des bogies n'existent que sur une definition de kind « vehicle » (R-1096)");
        }
        boolean driven = false;
        if (rail.get("bogies") instanceof JsonArray bogies) {
            for (int i = 0; i < bogies.size(); i++) {
                if (!(bogies.get(i) instanceof JsonObject bogie)) {
                    continue;
                }
                driven |= bogie.has("driven") && bogie.get("driven").getAsBoolean();
                String at = "$.vehicle.rail.bogies[" + i + "]";
                boolean captive = "captive".equals(string(bogie, "retention"));
                if (captive) {
                    for (String key : List.of("derail_ratio", "flange")) {
                        if (bogie.has(key)) {
                            fault.accept(at + "." + key, "un bogie retenu (captive) ne déraille que par break_force");
                        }
                    }
                } else if (bogie.has("break_force")) {
                    fault.accept(at + ".break_force", "un bogie porté (gravity) déraille par derail_ratio et flange");
                }
            }
        }
        // ADR-218 D6 : la traction pousse les bogies moteurs, et ne va pas sans eux.
        boolean traction = object(rail, "traction") != null;
        if (driven && !traction) {
            fault.accept("$.vehicle.rail.traction", "un bogie moteur (driven) demande la traction du véhicule");
        } else if (traction && !driven) {
            fault.accept("$.vehicle.rail.traction", "la traction demande au moins un bogie moteur (driven)");
        }
    }

    /** {@return la taille de l'enregistrement des pattes, 0 sans} */
    private static int legsSize(JsonObject legs) {
        if (legs == null) {
            return 0;
        }
        JsonArray list = legs.getAsJsonArray("list");
        int size = LEGS_HEADER_BYTES + count(legs, "consumption") * 8
                + count(legs, "gaits") * (GAIT_BYTES + list.size() * 4);
        for (JsonElement leg : list) {
            size += LEG_BYTES + count(leg.getAsJsonObject(), "chain") * 4;
        }
        return size;
    }

    /**
     * Écrit la section d'un véhicule jugé.
     *
     * @param root la definition
     * @param tires les pneus qu'elle nomme
     * @param references le rang de chaque référence à l'asset, par chemin JSON
     * @param out tampon little-endian, à la position de la section
     */
    static void write(JsonObject root, TireProfiles tires, Map<String, Integer> references, ByteBuffer out) {
        // ADR-204 D3 : un véhicule sans roue, au schéma 12.
        JsonArray wheels = root.get("wheels") instanceof JsonArray declared ? declared : new JsonArray();
        JsonObject powertrain = object(root, "powertrain");
        JsonObject engine = object(powertrain, "engine");
        JsonObject transmission = object(powertrain, "transmission");
        JsonObject differential = object(powertrain, "differential");
        JsonObject steering = object(root, "steering");
        JsonObject brakes = object(root, "brakes");
        JsonObject abs = object(brakes, "abs");
        JsonObject traction = object(powertrain, "traction_control");
        JsonObject stability = object(brakes, "stability_control");
        JsonObject aero = object(root, "aero");

        out.putShort((short) wheels.size());
        out.putShort((short) count(engine, "torque_curve"));
        out.putShort((short) count(transmission, "gears"));
        out.putShort((short) count(aero, "surfaces"));
        out.putShort((short) ((powertrain != null ? VEHICLE_POWERTRAIN : 0) | (bool(abs, "enabled") ? VEHICLE_ABS : 0)
                | (powertrain != null && engine == null ? VEHICLE_NO_ENGINE : 0)
                | (bool(traction, "enabled") ? VEHICLE_TRACTION_CONTROL : 0)
                | (bool(stability, "enabled") ? VEHICLE_STABILITY_CONTROL : 0)));
        String type = transmission == null ? "direct" : stringOr(transmission, "type", "manual");
        out.put((byte) TRANSMISSIONS.indexOf(type));
        out.put((byte) DIFFERENTIALS.indexOf(stringOr(differential, "type", "open")));

        put(out, number(engine, "idle_rpm", IDLE_RPM), number(engine, "max_rpm", MAX_RPM),
                number(engine, "inertia", 0.3f), number(engine, "braking_torque", 25f),
                number(object(engine, "starter"), "time", 0f));
        boolean direct = transmission == null;
        put(out, number(transmission, "final_drive", direct ? FINAL_DRIVE_DIRECT : FINAL_DRIVE),
                number(transmission, "shift_time", direct ? SHIFT_TIME_DIRECT : SHIFT_TIME),
                number(transmission, "auto_shift_up_rpm", 6200f), number(transmission, "auto_shift_down_rpm", 2200f),
                number(transmission, "efficiency", direct ? 1f : 0.92f));
        put(out, number(differential, "front_rear_split", 0f), number(differential, "lock", 0f));
        put(out, number(steering, "max_angle", MAX_ANGLE), number(steering, "speed", 3f), number(steering, "return_speed", 4f),
                number(steering, "speed_sensitivity", 0.6f), number(steering, "ackermann", 1f));
        put(out, number(brakes, "max_torque_front", BRAKE_FRONT), number(brakes, "max_torque_rear", BRAKE_REAR),
                number(brakes, "handbrake_torque", HANDBRAKE), number(abs, "slip_threshold", 0.15f));
        put(out, number(aero, "drag_coefficient", DRAG), number(aero, "frontal_area", 0f),
                number(aero, "downforce_front", DOWNFORCE), number(aero, "downforce_rear", DOWNFORCE));
        put(out, number(traction, "slip_threshold", TRACTION_SLIP_THRESHOLD),
                number(stability, "yaw_tolerance", STABILITY_YAW_TOLERANCE));
        // ADR-176 D3, ADR-182 : les réserves, celle que le moteur brûle et celle du démarreur (255 : aucune).
        EnergySpec reserves = EnergySpec.of(root);
        JsonObject starter = object(engine, "starter");
        boolean ownStore = string(starter, "store") != null;
        JsonObject battery = ownStore ? starter : object(object(root, "energy"), "battery");
        out.putShort((short) consumption(root).size());
        out.put((byte) reserves.fuelStore());
        out.put((byte) reserves.batteryStore());
        for (int slot = 0; slot < EnergySpec.MAX_STORES; slot++) {
            out.putFloat(reserves.capacity(slot));
        }
        put(out, number(battery, ownStore ? "draw" : "starter_draw", 0f), number(battery, "charge_rate", 0f));
        List<JsonObject> motors = motors(powertrain);
        out.putShort((short) motors.size());
        out.putShort((short) 0);
        JsonObject generator = object(engine, "generator");
        out.put((byte) (generator == null ? 255 : reserves.indexOf(string(generator, "store"))));
        out.put((byte) 0).put((byte) 0).put((byte) 0);
        put(out, number(generator, "power_kw", 0f),
                generator == null ? 0f : number(generator, "efficiency", GENERATOR_EFFICIENCY),
                generator == null ? 0f : number(generator, "start_below", GENERATOR_START),
                generator == null ? 0f : number(generator, "stop_above", GENERATOR_STOP));
        List<JsonObject> thrusters = thrusters(root);
        out.putShort((short) thrusters.size());
        // ADR-215 : l'équilibre déclaré ; ADR-219 : les pattes déclarées. Leurs enregistrements terminent la section,
        // l'équilibre puis les pattes.
        JsonObject balance = balance(root);
        out.put((byte) (balance != null ? 1 : 0));
        JsonObject legs = legs(root);
        out.put((byte) (legs != null ? 1 : 0));

        Set<String> steered = listOr(steering, "steered_wheels");
        Set<String> driven = listOr(powertrain, "drive_wheels");
        Set<String> handbrake = listOr(brakes, "handbrake_wheels");
        Map<String, Integer> axles = new HashMap<>();
        for (int i = 0; i < wheels.size(); i++) {
            JsonObject wheel = wheels.get(i).getAsJsonObject();
            String node = string(wheel, "node");
            int flags = (steered != null ? steered.contains(node) : bool(wheel, "steering")) ? WHEEL_STEERED : 0;
            flags |= (driven != null ? driven.contains(node) : bool(wheel, "powered")) ? WHEEL_DRIVEN : 0;
            // ADR-159 : sans liste, le frein à main serre toutes les roues.
            flags |= handbrake == null || handbrake.contains(node) ? WHEEL_HANDBRAKE : 0;
            String axle = string(wheel, "axle");
            int axleRank = axle == null ? NONE_U16 : axles.computeIfAbsent(axle, key -> axles.size());
            out.putInt(references.get("$.wheels[" + i + "].node"));
            out.putShort((short) flags);
            out.putShort((short) axleRank);
            JsonObject suspension = object(wheel, "suspension");
            put(out, number(wheel, "radius", 0f), number(wheel, "width", 0.24f), number(wheel, "mass", 20f),
                    number(suspension, "rest_length", 0.35f), number(suspension, "max_travel", 0.25f),
                    number(suspension, "stiffness", 30f), number(suspension, "damping_compression", 2.3f),
                    number(suspension, "damping_rebound", 2.8f), number(suspension, "max_force", 60_000f),
                    number(suspension, "anti_roll", 0f));
            TireProfiles.Tire tire = tires.resolve(string(wheel, "tire"));
            put(out, tire.muLong(), tire.muLat());
            put(out, tire.longitudinal());
            put(out, tire.lateral());
            // ADR-176 D4 : l'usure du pneu, puis D5 son adhérence sous la pluie.
            put(out, tire.wearRate(), tire.wearGripLoss(), tire.wetGrip());
        }
        if (engine != null && engine.get("torque_curve") instanceof JsonArray curve) {
            for (JsonElement point : curve) {
                put(out, point.getAsJsonArray().get(0).getAsFloat(), point.getAsJsonArray().get(1).getAsFloat());
            }
        }
        if (transmission != null && transmission.get("gears") instanceof JsonArray gears) {
            for (JsonElement gear : gears) {
                out.putFloat(gear.getAsFloat());
            }
        }
        if (aero != null && aero.get("surfaces") instanceof JsonArray surfaces) {
            for (int i = 0; i < surfaces.size(); i++) {
                JsonObject surface = surfaces.get(i).getAsJsonObject();
                out.putInt(references.get("$.aero.surfaces[" + i + "].node"));
                put(out, number(surface, "area", 0f), number(surface, "cl", 0f), number(surface, "cd", 0f));
            }
        }
        for (JsonElement point : consumption(root)) {
            put(out, point.getAsJsonArray().get(0).getAsFloat(), point.getAsJsonArray().get(1).getAsFloat());
        }
        for (JsonObject motor : motors) {
            writeMotor(motor, reserves, wheels, out);
        }
        for (int i = 0; i < thrusters.size(); i++) {
            writeThruster(thrusters.get(i), reserves, references.get("$.propulsion.thrusters[" + i + "].node"), out);
        }
        if (balance != null) {
            writeBalance(balance, out);
        }
        writeRail(rail(root), references, out);
        if (legs != null) {
            writeLegs(legs, reserves, references, out);
        }
        // ADR-214 D4 : le profil de chaque surface à incidence, en fin de section (DEFN 11).
        Foils.write(root, out);
        // ADR-214 D7 : les enveloppes plus légères que l'air, après les profils (DEFN 11).
        Envelopes.write(root, references, out);
        // ADR-214 D6 : la température du moteur et des propulseurs, après les enveloppes (DEFN 13).
        Thermals.write(root, out);
        // ADR-214 D8 : le sillage, après les températures (DEFN 14).
        Wakes.write(root, out);
    }

    /**
     * Les rails (ADR-218, {@code DEFN} 10), toujours présents : le nombre de bogies ({@code u8}), les drapeaux ({@code u8},
     * bit 0 les rails motorisés, bit 1 la traction), deux octets à zéro ; puis les rails motorisés (vitesse, force
     * alimenté, force éteint, en {@code f32}, quatre octets à zéro) ; puis la traction (force, vitesse maximale, vitesse
     * en marche arrière, force de freinage, force de tenue, en {@code f32}, quatre octets à zéro) ; puis chaque bogie,
     * {@code RailBogieDesc} du natif, dont le quatrième octet est le drapeau moteur. Un bogie {@code captive}
     * sort par défaut sur un heurtoir, un bogie {@code gravity} par le bout ouvert (D5).
     */
    private static void writeRail(JsonObject rail, Map<String, Integer> references, ByteBuffer out) {
        JsonArray bogies = rail != null && rail.get("bogies") instanceof JsonArray list ? list : new JsonArray();
        JsonObject powered = object(rail, "powered_rail");
        JsonObject traction = object(rail, "traction");
        out.put((byte) bogies.size());
        out.put((byte) ((powered != null ? 1 : 0) | (traction != null ? 2 : 0)));
        out.putShort((short) 0);
        if (powered != null) {
            put(out, number(object(powered, "on"), "speed", 0f), number(object(powered, "on"), "force", 0f),
                    number(object(powered, "off"), "force", 0f));
            out.putInt(0);
        }
        if (traction != null) {
            float top = number(traction, "max_speed", 0f);
            put(out, number(traction, "force", 0f), top, number(traction, "reverse_speed", top * RAIL_REVERSE_SHARE),
                    number(traction, "brake_force", 0f), number(traction, "hold_force", 0f));
            out.putInt(0);
        }
        for (int i = 0; i < bogies.size(); i++) {
            JsonObject bogie = bogies.get(i).getAsJsonObject();
            boolean captive = "captive".equals(string(bogie, "retention"));
            String end = string(bogie, "end");
            boolean open = end == null ? !captive : "open".equals(end);
            JsonArray axles = bogie.getAsJsonArray("axles");
            out.putInt(references.get("$.vehicle.rail.bogies[" + i + "].node"));
            out.put((byte) axles.size());
            out.put((byte) (captive ? 0 : 1));
            out.put((byte) (open ? 1 : 0));
            out.put((byte) (bogie.has("driven") && bogie.get("driven").getAsBoolean() ? 1 : 0));
            for (int k = 0; k < RAIL_MAX_AXLES; k++) {
                out.putFloat(k < axles.size() ? axles.get(k).getAsFloat() : 0f);
            }
            put(out, number(bogie, "height", 0f), captive ? number(bogie, "break_force", 0f) : 0f,
                    captive ? 0f : number(bogie, "derail_ratio", RAIL_DERAIL_RATIO),
                    captive ? 0f : number(bogie, "flange", RAIL_FLANGE));
        }
    }

    /**
     * Les pattes d'un marcheur (ADR-219), little-endian. L'en-tête de 40 octets : le nombre de pattes et d'allures
     * ({@code u16}), les drapeaux ({@code u16} : bit 0 {@code edge: walk}, bit 1 équilibre déclaré), un {@code u16} à
     * zéro, la raideur et l'amortissement du soutien, {@code turn_rate}, la pulsation, l'amortissement, le couple et
     * l'angle de chute de l'équilibre (des zéros sans lui), quatre octets à zéro. Puis chaque patte, dans son ordre : le
     * nombre de nodes de sa chaîne ({@code u16}), un {@code u16} à zéro, {@code bend}, {@code stance},
     * {@code step_height}, et le rang de la référence de chaque node ({@code u32}). Puis chaque allure :
     * {@code max_speed}, {@code period}, {@code duty}, {@code lift}, et la phase de chaque patte, dans l'ordre des pattes
     * (0 pour une patte que {@code phase} tait). Les noms des pattes et des allures n'y sont pas.
     */
    private static void writeLegs(JsonObject legs, EnergySpec reserves, Map<String, Integer> references,
            ByteBuffer out) {
        JsonArray list = legs.getAsJsonArray("list");
        JsonArray gaits = legs.get("gaits") instanceof JsonArray declared ? declared : new JsonArray();
        JsonObject support = object(legs, "support");
        JsonObject balance = object(legs, "balance");
        out.putShort((short) list.size());
        out.putShort((short) gaits.size());
        String store = string(legs, "store");
        JsonArray curve = legs.get("consumption") instanceof JsonArray points ? points : new JsonArray();
        out.putShort((short) (("walk".equals(string(legs, "edge")) ? LEGS_EDGE_WALK : 0)
                | (balance != null ? LEGS_BALANCE : 0)
                | ("slope".equals(string(legs, "attitude")) ? LEGS_SLOPE : 0)
                | (bool(legs, "get_up") ? LEGS_GET_UP : 0)
                | (store != null ? LEGS_ENERGY : 0)));
        out.put((byte) (store == null ? 255 : reserves.indexOf(store)));
        out.put((byte) curve.size());
        put(out, number(support, "stiffness", 0f), number(support, "damping", 0f),
                number(legs, "turn_rate", LEGS_TURN_RATE));
        put(out, number(balance, "response", 0f), number(balance, "damping", 0f), number(balance, "max_torque", 0f),
                number(balance, "fall_angle", 0f));
        put(out, number(legs, "height_range", 0f), number(legs, "max_force", 0f), number(legs, "speed_scale", 1f));
        for (JsonElement point : curve) {
            put(out, point.getAsJsonArray().get(0).getAsFloat(), point.getAsJsonArray().get(1).getAsFloat());
        }
        for (int i = 0; i < list.size(); i++) {
            JsonObject leg = list.get(i).getAsJsonObject();
            JsonArray chain = leg.getAsJsonArray("chain");
            JsonArray bend = leg.getAsJsonArray("bend");
            JsonArray stance = leg.getAsJsonArray("stance");
            out.putShort((short) chain.size());
            out.putShort((short) 0);
            put(out, bend.get(0).getAsFloat(), bend.get(1).getAsFloat(), bend.get(2).getAsFloat(),
                    stance.get(0).getAsFloat(), stance.get(1).getAsFloat(), number(leg, "step_height", 0f));
            for (int node = 0; node < chain.size(); node++) {
                out.putInt(references.get("$.vehicle.legs.list[" + i + "].chain[" + node + "]"));
            }
        }
        for (JsonElement element : gaits) {
            JsonObject gait = element.getAsJsonObject();
            put(out, number(gait, "max_speed", 0f), number(gait, "period", 0f), number(gait, "duty", 0f),
                    number(gait, "lift", 0f));
            JsonObject phases = object(gait, "phase");
            for (JsonElement leg : list) {
                out.putFloat(number(phases, string(leg.getAsJsonObject(), "name"), 0f));
            }
        }
    }

    /**
     * L'équilibre d'un deux-roues (ADR-215 D1) : {@code BalanceDesc} du natif, sept {@code f32}, la béquille ({@code u8}, 0
     * {@code upright}, le défaut, 1 {@code free}), trois octets à zéro. Le facteur {@code assist} n'y est pas : il vaut 1 à
     * la fiche, et seul son paramètre le règle (D7).
     */
    private static void writeBalance(JsonObject balance, ByteBuffer out) {
        put(out, number(balance, "max_lean", 0f), number(balance, "fall_angle", 0f), number(balance, "response", 0f),
                number(balance, "damping", 0f), number(balance, "max_torque", 0f), number(balance, "rest_speed", 0f),
                number(balance, "rider_pitch_torque", 0f));
        out.put((byte) ("free".equals(string(balance, "parked")) ? 1 : 0));
        out.put(new byte[3]);
    }

    /**
     * Un propulseur et sa consommation (ADR-204 D3) : {@code ThrusterDesc} du natif. Son axe part tel que déclaré, −Z par
     * défaut (l'avant du 6.5) ; le natif le norme au montage.
     */
    private static void writeThruster(JsonObject thruster, EnergySpec reserves, int node, ByteBuffer out) {
        boolean shaft = "shaft".equals(string(thruster, "drive"));
        String store = string(thruster, "store");
        JsonArray consumption = thruster.get("consumption") instanceof JsonArray curve ? curve : new JsonArray();
        out.putInt(node);
        out.put((byte) (shaft ? 1 : 0));
        out.put((byte) (store == null ? 255 : reserves.indexOf(store)));
        out.putShort((short) (thruster.get("command") != null ? THRUSTER_COMMANDED : 0));
        if (thruster.get("axis") instanceof JsonArray axis) {
            put(out, axis.get(0).getAsFloat(), axis.get(1).getAsFloat(), axis.get(2).getAsFloat());
        } else {
            put(out, 0f, 0f, -1f);
        }
        put(out, number(thruster, "max_thrust", 0f), number(thruster, "reverse", THRUSTER_REVERSE),
                number(thruster, "response", THRUSTER_RESPONSE), shaft ? number(thruster, "max_torque", 0f) : 0f,
                shaft ? number(thruster, "shaft_rpm", 0f) : 0f);
        out.putShort((short) consumption.size());
        out.putShort((short) 0);
        out.putInt(0);
        for (JsonElement point : consumption) {
            put(out, point.getAsJsonArray().get(0).getAsFloat(), point.getAsJsonArray().get(1).getAsFloat());
        }
    }

    /** Un moteur électrique et sa courbe (ADR-182 D3) : {@code MotorDesc} du natif. */
    private static void writeMotor(JsonObject motor, EnergySpec reserves, JsonArray wheels, ByteBuffer out) {
        JsonObject coupling = object(motor, "coupling");
        Set<String> coupled = coupling == null ? Set.of() : listOr(coupling, "wheels");
        int mask = 0;
        for (int i = 0; i < wheels.size(); i++) {
            if (coupled.contains(string(wheels.get(i).getAsJsonObject(), "node"))) {
                mask |= 1 << i;
            }
        }
        JsonArray curve = motor.getAsJsonArray("torque_curve");
        JsonObject regen = object(motor, "regen");
        out.put((byte) reserves.indexOf(string(motor, "store")));
        out.put((byte) (coupling == null ? 0 : 1));
        out.putShort((short) curve.size());
        out.putInt(mask);
        put(out, number(motor, "max_rpm", 0f), number(motor, "efficiency", MOTOR_EFFICIENCY),
                number(coupling, "ratio", 0f), number(regen, "lift_off", 0f), number(regen, "brake", 0f),
                regen == null ? 0f : number(regen, "efficiency", REGEN_EFFICIENCY));
        for (JsonElement point : curve) {
            put(out, point.getAsJsonArray().get(0).getAsFloat(), point.getAsJsonArray().get(1).getAsFloat());
        }
    }

    /**
     * {@return les points de consommation de la réserve que le moteur brûle, charge puis unités par heure ; vide sans} Au
     * schéma 8, ceux de {@code powertrain.engine.fuel} ; avant, ceux du réservoir {@code energy.fuel}.
     */
    private static JsonArray consumption(JsonObject root) {
        JsonObject engine = object(object(root, "powertrain"), "engine");
        JsonObject fuel = object(engine, "fuel") != null ? object(engine, "fuel") : object(object(root, "energy"), "fuel");
        return fuel != null && fuel.get("consumption") instanceof JsonArray curve ? curve : new JsonArray();
    }

    /**
     * Ajoute les paramètres réglables d'un véhicule (ADR-167 D1), leur base lue avec les défauts mêmes de
     * {@link #write} : le moteur et la boîte s'il a un groupe motopropulseur — un rapport par rang de {@code gears},
     * hors boîte {@code direct} —, puis les freins, les pneus, les suspensions, le braquage et l'aérodynamique. Les
     * limites sont les règles de forme de {@link #check}.
     *
     * @param root une definition qui déclare un véhicule, ses règles de forme passées
     * @param out reçoit les paramètres, dans l'ordre fixe de {@link dev.axion.api.assembly.Parameters}
     */
    static void parameters(JsonObject root, List<Tuning.Parameter> out) {
        JsonObject powertrain = object(root, "powertrain");
        if (powertrain != null) {
            JsonObject engine = object(powertrain, "engine");
            float peak = 0f;
            if (engine != null && engine.get("torque_curve") instanceof JsonArray curve) {
                for (JsonElement point : curve) {
                    peak = Math.max(peak, point.getAsJsonArray().get(1).getAsFloat());
                }
            }
            // Un moteur sans couple n'a pas de courbe à mettre à l'échelle.
            if (peak > 0f) {
                out.add(Tuning.above(Parameters.ENGINE_TORQUE, "N·m", peak, 0, true));
            }
            // ADR-182 D4 : le couple de chaque moteur électrique, dans l'ordre de leurs rangs.
            for (JsonObject motor : motors(powertrain)) {
                out.add(Tuning.above(Parameters.motorTorque(string(motor, "name")), "N·m",
                        peak(motor.getAsJsonArray("torque_curve")), 0, true));
            }
            // ADR-182, question F : le facteur de la récupération d'un moteur qui récupère, de 0 à 2.
            for (JsonObject motor : motors(powertrain)) {
                if (motor.has("regen")) {
                    out.add(new Tuning.Parameter(Parameters.motorRegen(string(motor, "name")), "×", 1,
                            new Parameters.Range(0, true, 2, true), Tuning.unbounded()));
                }
            }
            // Un véhicule à moteurs électriques seuls n'a pas de régime maximal à régler.
            if (engine != null) {
                out.add(Tuning.above(Parameters.ENGINE_MAX_RPM, "tr/min", number(engine, "max_rpm", MAX_RPM),
                        number(engine, "idle_rpm", IDLE_RPM), false));
            }
            JsonObject transmission = object(powertrain, "transmission");
            boolean direct = transmission == null;
            out.add(Tuning.above(Parameters.FINAL_DRIVE, "",
                    number(transmission, "final_drive", direct ? FINAL_DRIVE_DIRECT : FINAL_DRIVE), 0, false));
            String type = direct ? "direct" : stringOr(transmission, "type", "manual");
            if (!"direct".equals(type)) {
                out.add(Tuning.above(Parameters.SHIFT_TIME, "s", number(transmission, "shift_time", SHIFT_TIME), 0,
                        true));
                JsonArray gears = transmission.getAsJsonArray("gears");
                int neutral = 0;
                while (gears.get(neutral).getAsFloat() != 0f) {
                    neutral++;
                }
                for (int i = 0; i < gears.size(); i++) {
                    float ratio = gears.get(i).getAsFloat();
                    if (i == neutral) {
                        continue;
                    }
                    // Un rapport garde son signe : sinon le point mort ou la marche avant changeraient de rang.
                    out.add(new Tuning.Parameter(Parameters.gear(i - neutral), "", ratio, ratio > 0
                            ? new Parameters.Range(0, false, Double.POSITIVE_INFINITY, false)
                            : new Parameters.Range(Double.NEGATIVE_INFINITY, false, 0, false), Tuning.unbounded()));
                }
            }
        }
        // ADR-204 D2 : la poussée de chaque propulseur, dans ]0 ; 10⁷] N, dans l'ordre de la definition.
        for (JsonObject thruster : thrusters(root)) {
            out.add(new Tuning.Parameter(Parameters.thrusterMaxThrust(string(thruster, "name")), "N",
                    number(thruster, "max_thrust", 0f), new Parameters.Range(0, false, 1e7, true), Tuning.unbounded()));
        }
        // ADR-214 D4, CAP-96 : la portance et la traînée de chaque surface à incidence, des facteurs dans [0 ; 4], 1 à la
        // fiche, dans l'ordre de la definition.
        // ADR-214 D7, CAP-03 : le volume de chaque enveloppe, en m³, celui de la fiche, dans [0 ; 10⁶].
        for (Envelopes.Envelope envelope : Envelopes.of(root)) {
            out.add(new Tuning.Parameter(Parameters.envelopeVolume(envelope.name()), "m³", (float) envelope.volume(),
                    new Parameters.Range(0, false, Envelopes.MAX_VOLUME, true), Tuning.unbounded()));
        }
        // ADR-229, CAP-102 : le débit de chaque réserve qui se vide par un socket, dans [0 ; 10⁵] ; 0 ferme le robinet.
        for (EnergySpec.Store store : EnergySpec.of(root).stores()) {
            if (store.feed() != null) {
                out.add(new Tuning.Parameter(Parameters.storeFeed(store.name()), "/s", store.feed().rate(),
                        new Parameters.Range(0, true, EnergyFeeds.MAX_RATE, true), Tuning.unbounded()));
            }
        }
        for (String surface : Foils.names(root)) {
            out.add(new Tuning.Parameter(Parameters.surfaceLift(surface), "×", 1,
                    new Parameters.Range(0, true, Foils.MAX_SCALE, true), Tuning.unbounded()));
            out.add(new Tuning.Parameter(Parameters.surfaceDrag(surface), "×", 1,
                    new Parameters.Range(0, true, Foils.MAX_SCALE, true), Tuning.unbounded()));
        }
        JsonObject aero = object(root, "aero");
        // ADR-219 D9 : un marcheur règle la force de ses pieds et sa vitesse ; son équilibre, le facteur et le couple qu'a
        // celui d'un deux-roues (D4), et non le bloc des roues, qu'il n'a pas.
        JsonObject legs = legs(root);
        if (legs != null) {
            out.add(new Tuning.Parameter(Parameters.LEGS_MAX_FORCE, "N", number(legs, "max_force", 0f),
                    new Parameters.Range(0, true, LEGS_MAX_FORCE, true), Tuning.unbounded()));
            out.add(new Tuning.Parameter(Parameters.LEGS_SPEED_SCALE, "×", number(legs, "speed_scale", 1f),
                    new Parameters.Range(0, false, LEGS_MAX_SPEED_SCALE, true), Tuning.unbounded()));
            JsonObject stride = object(legs, "balance");
            if (stride != null && balance(root) == null) {
                out.add(new Tuning.Parameter(Parameters.BALANCE_ASSIST, "×", 1, new Parameters.Range(0, true, 1, true),
                        Tuning.unbounded()));
                out.add(new Tuning.Parameter(Parameters.BALANCE_MAX_TORQUE, "N·m", number(stride, "max_torque", 0f),
                        new Parameters.Range(0, true, BALANCE_MAX_TORQUE, true), Tuning.unbounded()));
            }
        }
        // ADR-204 D1 : sans roue, ni frein, ni pneu, ni suspension, ni braquage, ni appui sur un essieu ; la traînée reste.
        if (!wheeled(root)) {
            out.add(Tuning.above(Parameters.AERO_DRAG, "", number(aero, "drag_coefficient", DRAG), 0, true));
            return;
        }
        JsonObject brakes = object(root, "brakes");
        out.add(Tuning.above(Parameters.BRAKES_FRONT, "N·m", number(brakes, "max_torque_front", BRAKE_FRONT), 0, true));
        out.add(Tuning.above(Parameters.BRAKES_REAR, "N·m", number(brakes, "max_torque_rear", BRAKE_REAR), 0, true));
        out.add(Tuning.above(Parameters.BRAKES_HANDBRAKE, "N·m", number(brakes, "handbrake_torque", HANDBRAKE), 0,
                true));
        out.add(Tuning.above(Parameters.TIRES_GRIP, "×", 1, 0, false));
        out.add(Tuning.above(Parameters.SUSPENSION_STIFFNESS, "×", 1, 0, true));
        out.add(Tuning.above(Parameters.SUSPENSION_DAMPING, "×", 1, 0, true));
        out.add(new Tuning.Parameter(Parameters.STEERING_MAX_ANGLE, "rad",
                number(object(root, "steering"), "max_angle", MAX_ANGLE),
                new Parameters.Range(0, false, MAX_ANGLE_LIMIT, false), Tuning.unbounded()));
        out.add(Tuning.above(Parameters.AERO_DRAG, "", number(aero, "drag_coefficient", DRAG), 0, true));
        out.add(new Tuning.Parameter(Parameters.AERO_DOWNFORCE_FRONT, "N", number(aero, "downforce_front", DOWNFORCE),
                Tuning.unbounded(), Tuning.unbounded()));
        out.add(new Tuning.Parameter(Parameters.AERO_DOWNFORCE_REAR, "N", number(aero, "downforce_rear", DOWNFORCE),
                Tuning.unbounded(), Tuning.unbounded()));
        // ADR-215 D7 : l'équilibre, s'il est déclaré : son facteur dans [0, 1], 1 à la fiche, et son couple.
        JsonObject balance = balance(root);
        if (balance != null) {
            out.add(new Tuning.Parameter(Parameters.BALANCE_ASSIST, "×", 1, new Parameters.Range(0, true, 1, true),
                    Tuning.unbounded()));
            out.add(new Tuning.Parameter(Parameters.BALANCE_MAX_TORQUE, "N·m", number(balance, "max_torque", 0f),
                    new Parameters.Range(0, true, BALANCE_MAX_TORQUE, true), Tuning.unbounded()));
        }
    }

    private static void put(ByteBuffer out, float... values) {
        for (float value : values) {
            out.putFloat(value);
        }
    }

    private static void put(ByteBuffer out, TireProfiles.Curve curve) {
        put(out, curve.peakSlip(), curve.peakValue(), curve.tailSlip(), curve.tailValue());
    }

    private static void atLeast(
            JsonObject object, String key, String at, boolean zeroAllowed, BiConsumer<String, String> fault) {
        if (object == null || object.get(key) == null) {
            return;
        }
        float value = object.get(key).getAsFloat();
        if (!Float.isFinite(value) || (zeroAllowed ? value < 0f : value <= 0f)) {
            fault.accept(at + "." + key, zeroAllowed ? "doit être positif ou nul" : "doit être strictement positif");
        }
    }

    private static void fraction(
            JsonObject object, String key, String at, boolean zeroAllowed, BiConsumer<String, String> fault) {
        if (object == null || object.get(key) == null) {
            return;
        }
        float value = object.get(key).getAsFloat();
        if (!(value <= 1f) || (zeroAllowed ? value < 0f : value <= 0f)) {
            fault.accept(at + "." + key, zeroAllowed ? "attendu dans [0, 1]" : "attendu dans ]0, 1]");
        }
    }

    private static JsonObject object(JsonObject parent, String key) {
        return parent != null && parent.get(key) instanceof JsonObject child ? child : null;
    }

    private static int count(JsonObject parent, String key) {
        return parent != null && parent.get(key) instanceof JsonArray list ? list.size() : 0;
    }

    private static float number(JsonObject parent, String key, float fallback) {
        return parent != null && parent.get(key) != null ? parent.get(key).getAsFloat() : fallback;
    }

    private static boolean bool(JsonObject parent, String key) {
        return parent != null && parent.get(key) != null && parent.get(key).getAsBoolean();
    }

    private static String string(JsonObject parent, String key) {
        return parent != null && parent.get(key) instanceof JsonPrimitive primitive && primitive.isString()
                ? primitive.getAsString()
                : null;
    }

    private static String stringOr(JsonObject parent, String key, String fallback) {
        String value = string(parent, key);
        return value == null ? fallback : value;
    }

    private static Set<String> listOr(JsonObject parent, String key) {
        return parent != null && parent.get(key) instanceof JsonArray list ? names(list) : null;
    }

    private static Set<String> names(JsonArray list) {
        Set<String> names = new HashSet<>();
        for (JsonElement name : list) {
            names.add(name.getAsString());
        }
        return names;
    }
}
