package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.Set;

/**
 * L'échelle d'une definition (ADR-188 D6, CAP-34) : un facteur de {@code 0,1} à {@code 10} sur la géométrie.
 *
 * <p>Le facteur agit en deux endroits. L'asset est compilé à cette échelle (sommets, nodes, clips, os : le natif, par
 * {@code definition_scale}) ; ce qu'une definition écrit en mètres l'est ici, une fois la definition acceptée. Les deux
 * moitiés tiennent ensemble : un ancrage de joint à 1 m d'un node qui, lui, se trouve à 0,5 m, ne désigne plus le même
 * point.
 *
 * <p>Ce qui est déclaré en unités physiques ne change pas : masse, couple, raideurs, rapports, forces de rupture, vitesses.
 * Une masse <strong>dérivée</strong> de la densité et du volume des colliders suit l'échelle au cube, puisqu'elle est
 * calculée sur l'asset à l'échelle.
 *
 * <p>Chaque champ numérique du schéma est classé, dans l'un des quatre ensembles ci-dessous. Un champ qu'un schéma
 * futur ajouterait sans le classer fait échouer {@code DefinitionScaleTest} : l'oubli se voit, il ne se découvre pas
 * dans une definition à l'échelle 0,5 qui flotte à 20 cm du sol.
 */
public final class DefinitionScale {

    /** Échelle la plus petite que le schéma admet. */
    public static final double MIN = 0.1;

    /** Échelle la plus grande que le schéma admet. */
    public static final double MAX = 10.0;

    /**
     * Les longueurs, en mètres : multipliées par l'échelle. Un chemin dit les champs du schéma : {@code .} pour une clé,
     * {@code []} pour un élément de tableau.
     */
    static final Set<String> LENGTHS = Set.of(
            "physics.center_of_mass[]",
            "joints[].anchor[]",
            "joints[].max_length",
            "joints[].rest_length",
            "wheels[].radius",
            "wheels[].width",
            "wheels[].suspension.rest_length",
            "wheels[].suspension.max_travel",
            "wheels[].retract.offset[]",
            "particles[].max_distance_from_anchor",
            "particles[].collision_proxies[].radius",
            "particles[].collision_proxies[].height",
            "particles[].max_length",
            "particles[].radius",
            "seats[].exit_offsets[][]",
            "sensors[].size[]",
            "sensors[].radius",
            "cameras[].eye[]",
            "cameras[].distance",
            "cameras[].height",
            "sockets[].rope.length",
            "sockets[].winch.min_length",
            "sockets[].winch.max_length",
            "sockets[].misalignment",
            "interaction[].distance",
            "vehicle.legs.list[].stance[]",
            "vehicle.legs.list[].step_height",
            "vehicle.legs.gaits[].lift");

    /** Les surfaces, en mètres carrés : multipliées par le carré de l'échelle. */
    static final Set<String> AREAS = Set.of("aero.frontal_area", "aero.surfaces[].area");

    /**
     * Les champs dont l'unité dépend de ce qui les porte : une limite de joint est une longueur pour un joint
     * prismatique et un angle pour un autre, une piste procédurale de translation sort des mètres, le rapport d'une
     * crémaillère est le rayon de son pignon — celui d'un engrenage n'a pas d'unité — et la plage que {@code tuning} lui
     * donne le suit.
     */
    static final Set<String> BY_KIND = Set.of(
            "joints[].limits[]",
            "joints[].motor.target",
            "joints[].motor.command.target.scale",
            "joints[].motor.command.target.offset",
            "joints[].axes[].limits[]",
            "procedural[].scale",
            "procedural[].clamp[]",
            "couplings[].ratio",
            "tuning.ranges.{}.min",
            "tuning.ranges.{}.max");

    /**
     * Ce qui ne change pas : masses, forces, couples, raideurs, amortissements, rapports, angles, durées, vitesses,
     * fractions, quantités, courbes, valeurs d'écran et décomptes. Une courbe est une table d'unités qu'elle seule connaît
     * ({@code torque_curve}, {@code map}, {@code jam.curve}, {@code consumption}) ; une vitesse linéaire ({@code
     * motor.speed}, {@code winch.speed}) garde sa valeur : l'échelle dit où sont les choses, pas à quelle allure elles
     * vont.
     */
    static final Set<String> UNSCALED = Set.of(
            "scale",
            "physics.mass", "physics.linear_damping", "physics.angular_damping",
            "bodies[].mass",
            "joints[].axis[]", "joints[].motor.speed", "joints[].motor.stiffness", "joints[].motor.damping",
            "joints[].motor.max_force", "joints[].motor.max_speed", "joints[].motor.command.speed.scale",
            "joints[].motor.command.speed.offset", "joints[].motor.command.max_force.scale",
            "joints[].motor.command.max_force.offset", "joints[].friction", "joints[].break.force", "joints[].break.torque",
            "joints[].break.energy", "joints[].jam.curve[][]", "joints[].jam.friction", "joints[].stiffness",
            "joints[].damping",
            "wheels[].mass", "wheels[].suspension.stiffness", "wheels[].suspension.damping_compression",
            "wheels[].suspension.damping_rebound", "wheels[].suspension.max_force", "wheels[].suspension.anti_roll",
            "wheels[].retract.axis[]", "wheels[].retract.angle", "wheels[].retract.time",
            "wheels[].retract.command.scale", "wheels[].retract.command.offset",
            "powertrain.engine.torque_curve[][]", "powertrain.engine.idle_rpm", "powertrain.engine.max_rpm",
            "powertrain.engine.inertia", "powertrain.engine.braking_torque", "powertrain.engine.starter.time",
            "powertrain.engine.starter.draw", "powertrain.engine.starter.charge_rate",
            "powertrain.engine.fuel.consumption[][]", "powertrain.engine.generator.power_kw",
            "powertrain.engine.generator.efficiency", "powertrain.engine.generator.start_below",
            "powertrain.engine.generator.stop_above",
            "powertrain.electric_motors[].torque_curve[][]", "powertrain.electric_motors[].max_rpm",
            "powertrain.electric_motors[].efficiency", "powertrain.electric_motors[].regen.lift_off",
            "powertrain.electric_motors[].regen.brake", "powertrain.electric_motors[].regen.efficiency",
            "powertrain.electric_motors[].coupling.ratio",
            "powertrain.transmission.gears[]", "powertrain.transmission.final_drive",
            "powertrain.transmission.shift_time", "powertrain.transmission.auto_shift_up_rpm",
            "powertrain.transmission.auto_shift_down_rpm", "powertrain.transmission.efficiency",
            "powertrain.differential.front_rear_split", "powertrain.differential.lock",
            "powertrain.traction_control.slip_threshold",
            "steering.max_angle", "steering.speed", "steering.return_speed", "steering.speed_sensitivity",
            "steering.ackermann",
            "brakes.max_torque_front", "brakes.max_torque_rear", "brakes.handbrake_torque", "brakes.abs.slip_threshold",
            "brakes.stability_control.yaw_tolerance",
            "aero.drag_coefficient", "aero.downforce_front", "aero.downforce_rear", "aero.surfaces[].cl",
            "aero.surfaces[].cd",
            "parts[].health", "parts[].structural_capacity", "parts[].detach_threshold", "parts[].propagation",
            "parts[].mass",
            "structural_links[].capacity", "structural_links[].tensile", "structural_links[].shear",
            "structural_links[].torque", "structural_links[].propagation",
            "damage_zones[].multiplier", "damage_zones[].deform_multiplier",
            "deformation.extras.bones[].scale", "deformation.extras.bones[].max_angle",
            "deformation.extras.morphs[].map[][]",
            "particles[].stiffness", "particles[].bending", "particles[].damping", "particles[].mass_per_particle",
            "particles[].wind_influence", "particles[].segments", "particles[].server_segments",
            "particles[].break_force", "particles[].tear_threshold",
            "seats[].bindings[].command", "seats[].occupant.scale", "seats[].occupant.eye[]",
            "variables.{}.min", "variables.{}.max",
            "procedural[].period", "procedural[].smoothing", "procedural[].map[][]",
            "animations.{}.layer",
            "render.max_distance", "render.lod_bias",
            "revision", "migrations[].from",
            "energy.fuel.capacity", "energy.fuel.unit_mass", "energy.fuel.consumption[][]",
            "energy.battery.capacity", "energy.battery.starter_draw", "energy.battery.charge_rate",
            "energy.stores[].capacity", "energy.stores[].unit_mass", "energy.stores[].max_fill_rate",
            "energy.stores[].feed.rate",
            "tuning.modifiers.{}.values[]",
            "tuning.modifiers.{}.scale",
            "cameras[].fov", "cameras[].smoothing_ms", "cameras[].recenter_ms", "cameras[].look.yaw",
            "cameras[].look.pitch",
            "dashboard.gauges[].min", "dashboard.gauges[].max", "dashboard.gauges[].offset[]",
            "dashboard.gauges[].size",
            "sockets[].max_force", "sockets[].max_torque", "sockets[].hitch.cone", "sockets[].winch.speed",
            "sockets[].transfer.damage",
            "on_part_stage.{}.{}.set_variable.{}", "on_detach.{}.set_variable.{}",
            "interaction[].actions[].emit_event.value", "interaction[].actions[].set_wear.value",
            "interaction[].actions[].refuel.litres", "interaction[].actions[].refuel.amount",
            // ADR-219 : bend est une direction ; une allure garde sa vitesse, sa période et ses phases.
            "vehicle.legs.list[].bend[]", "vehicle.legs.gaits[].max_speed", "vehicle.legs.gaits[].period",
            "vehicle.legs.gaits[].duty", "vehicle.legs.gaits[].phase.{}", "vehicle.legs.support.stiffness",
            "vehicle.legs.support.damping", "vehicle.legs.turn_rate", "vehicle.legs.balance.response",
            "vehicle.legs.balance.damping", "vehicle.legs.balance.max_torque", "vehicle.legs.balance.fall_angle");

    private DefinitionScale() {}

    /**
     * {@return l'échelle qu'une definition déclare, 1 sans le champ}
     *
     * @param root la definition lue
     */
    public static double of(JsonObject root) {
        JsonElement scale = root.get("scale");
        return scale != null && scale.isJsonPrimitive() && scale.getAsJsonPrimitive().isNumber()
                ? scale.getAsDouble()
                : 1.0;
    }

    /**
     * La definition à son échelle : ses longueurs multipliées, le reste tel quel.
     *
     * <p>Le document donné n'est pas modifié. À l'échelle 1, c'est lui-même qu'on rend : le chemin d'une definition qui
     * n'échelonne pas ne change pas d'un octet.
     *
     * @param root la definition lue, validée
     * @return la definition à l'échelle de son champ {@code scale}
     */
    public static JsonObject apply(JsonObject root) {
        return apply(root, of(root));
    }

    /**
     * Multiplie les longueurs d'un document par un facteur donné, sans lire le champ {@code scale} du document : celui
     * d'une instance (ADR-189 D1), qui se compose par produit avec celui de la definition.
     *
     * @param root le document, qui n'est pas modifié ; à 1, c'est lui-même qu'on rend
     * @param scale le facteur, de {@link #MIN} à {@link #MAX}
     * @return le document dont les longueurs sont multipliées
     */
    public static JsonObject apply(JsonObject root, double scale) {
        if (scale == 1.0) {
            return root;
        }
        JsonObject out = root.deepCopy();
        if (out.get("physics") instanceof JsonObject physics) {
            vector(physics.get("center_of_mass"), scale);
        }
        each(out, "joints", joint -> joint(joint, scale));
        each(out, "wheels", wheel -> {
            for (String key : new String[] {"radius", "width"}) {
                length(wheel, key, scale);
            }
            if (wheel.get("suspension") instanceof JsonObject suspension) {
                length(suspension, "rest_length", scale);
                length(suspension, "max_travel", scale);
            }
            if (wheel.get("retract") instanceof JsonObject retract) {
                vector(retract.get("offset"), scale);
            }
        });
        if (out.get("aero") instanceof JsonObject aero) {
            multiply(aero, "frontal_area", scale * scale);
            each(aero, "surfaces", surface -> multiply(surface, "area", scale * scale));
        }
        // ADR-214 D7 : le volume d'une enveloppe suit l'échelle au cube, comme la masse qu'elle doit porter.
        each(out, "envelopes", envelope -> multiply(envelope, "volume", scale * scale * scale));
        if (out.get("vehicle") instanceof JsonObject vehicle && vehicle.get("legs") instanceof JsonObject legs) {
            each(legs, "list", leg -> {
                vector(leg.get("stance"), scale);
                length(leg, "step_height", scale);
            });
            each(legs, "gaits", gait -> length(gait, "lift", scale));
        }
        each(out, "particles", particle -> {
            for (String key : new String[] {"max_distance_from_anchor", "max_length", "radius"}) {
                length(particle, key, scale);
            }
            each(particle, "collision_proxies", proxy -> {
                length(proxy, "radius", scale);
                length(proxy, "height", scale);
            });
        });
        each(out, "seats", seat -> {
            if (seat.get("exit_offsets") instanceof JsonArray offsets) {
                for (JsonElement offset : offsets) {
                    vector(offset, scale);
                }
            }
        });
        each(out, "sensors", sensor -> {
            vector(sensor.get("size"), scale);
            length(sensor, "radius", scale);
        });
        each(out, "cameras", camera -> {
            vector(camera.get("eye"), scale);
            length(camera, "distance", scale);
            length(camera, "height", scale);
        });
        each(out, "sockets", socket -> {
            length(socket, "misalignment", scale);
            if (socket.get("rope") instanceof JsonObject rope) {
                length(rope, "length", scale);
            }
            if (socket.get("winch") instanceof JsonObject winch) {
                length(winch, "min_length", scale);
                length(winch, "max_length", scale);
            }
        });
        each(out, "interaction", interaction -> length(interaction, "distance", scale));
        each(out, "procedural", track -> procedural(track, scale));
        racks(out, scale);
        return out;
    }

    /** Un joint : ses ancrages, ses longueurs de corde ou de ressort, et ce que son type en fait des mètres. */
    private static void joint(JsonObject joint, double scale) {
        vector(joint.get("anchor"), scale);
        length(joint, "max_length", scale);
        length(joint, "rest_length", scale);
        String type = joint.get("type") instanceof JsonPrimitive text && text.isString() ? text.getAsString() : "";
        if (type.equals("prismatic")) {
            vector(joint.get("limits"), scale);
            if (joint.get("motor") instanceof JsonObject motor) {
                length(motor, "target", scale);
                // ADR-216 : ce qui mène la cible d'une coulisse rend des blocs : son facteur, 1 s'il se tait, et son
                // décalage suivent.
                if (motor.get("command") instanceof JsonObject command
                        && command.get("target") instanceof JsonObject link) {
                    if (!link.has("scale")) {
                        link.addProperty("scale", 1.0);
                    }
                    multiply(link, "scale", scale);
                    length(link, "offset", scale);
                }
            }
        }
        if (type.equals("generic") && joint.get("axes") instanceof JsonArray axes) {
            // Six axes : x, y, z linéaires, puis x, y, z angulaires.
            for (int axis = 0; axis < Math.min(3, axes.size()); axis++) {
                if (axes.get(axis) instanceof JsonObject linear) {
                    vector(linear.get("limits"), scale);
                }
            }
        }
    }

    /**
     * Le rapport d'une crémaillère est le rayon de son pignon, en blocs : il suit l'échelle, et la plage que
     * {@code tuning.ranges} donne à son paramètre avec lui, sans quoi la base de l'instance sortirait de sa plage.
     */
    private static void racks(JsonObject out, double scale) {
        JsonObject ranges = out.get("tuning") instanceof JsonObject tuning && tuning.get("ranges") instanceof JsonObject r
                ? r
                : null;
        each(out, "couplings", coupling -> {
            if (!(coupling.get("type") instanceof JsonPrimitive type) || !type.getAsString().equals("rack")) {
                return;
            }
            multiply(coupling, "ratio", scale);
            if (ranges != null && coupling.get("name") instanceof JsonPrimitive name
                    && ranges.get("coupling." + name.getAsString() + ".ratio") instanceof JsonObject range) {
                multiply(range, "min", scale);
                multiply(range, "max", scale);
            }
        });
    }

    /** Une piste de translation sort des mètres : son facteur et ses bornes suivent, la courbe garde ses unités. */
    private static void procedural(JsonObject track, double scale) {
        if (!(track.get("channel") instanceof JsonPrimitive channel) || !channel.getAsString().equals("translation")) {
            return;
        }
        double factor = track.has("scale") ? track.get("scale").getAsDouble() : 1.0;
        track.addProperty("scale", factor * scale);
        vector(track.get("clamp"), scale);
    }

    private static void each(JsonObject parent, String key, java.util.function.Consumer<JsonObject> action) {
        if (parent.get(key) instanceof JsonArray list) {
            for (JsonElement element : list) {
                if (element instanceof JsonObject object) {
                    action.accept(object);
                }
            }
        }
    }

    private static void length(JsonObject parent, String key, double scale) {
        multiply(parent, key, scale);
    }

    private static void multiply(JsonObject parent, String key, double factor) {
        if (parent.get(key) instanceof JsonPrimitive number && number.isNumber()) {
            parent.addProperty(key, number.getAsDouble() * factor);
        }
    }

    /** Multiplie chaque composante d'un tableau de nombres. */
    private static void vector(JsonElement element, double scale) {
        if (element instanceof JsonArray array) {
            for (int i = 0; i < array.size(); i++) {
                if (array.get(i) instanceof JsonPrimitive number && number.isNumber()) {
                    array.set(i, new JsonPrimitive(number.getAsDouble() * scale));
                }
            }
        }
    }
}
