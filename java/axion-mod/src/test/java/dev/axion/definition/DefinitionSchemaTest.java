package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-282, T-283 — C-27 : structure du schéma 1 et références internes (ADR-109). */
class DefinitionSchemaTest {

    private static final String PICKUP = "mymod:axion/models/pickup.glb";

    private static final DefinitionRules RULES =
            new DefinitionRules(true, Set.of(PICKUP)::contains);

    /**
     * L'exemple du §23.4, rendu cohérent : chaque nom référencé y est déclaré,
     * et les objets vides renvoyés à d'autres sections sont remplis selon elles.
     */
    private static final String COMPLETE = """
            {
              "schema": 1,
              "asset": "mymod:models/pickup.glb",
              "kind": "vehicle",
              "physics": { "mass": 1650.0, "center_of_mass": [0, 0.45, -0.1],
                           "linear_damping": 0.05, "angular_damping": 0.3, "ccd": true,
                           "collision_group": "assembly",
                           "collides_with": ["world", "assembly", "entity_proxy", "debris"] },
              "bodies": [ { "name": "chassis", "root_node": "body", "colliders": "auto_compound" } ],
              "joints": [ { "name": "hood_hinge", "type": "revolute", "a": "chassis",
                            "b_node": "hood", "axis": [1, 0, 0], "limits": [0.0, 1.4],
                            "motor": { "speed": 2.0, "max_force": 200.0 },
                            "break_force": 8000.0,
                            "jam_curve": [[0, 1.0], [0.05, 0.5], [0.12, 0.0]] } ],
              "wheels": [ { "node": "wheel_fl", "steering": true, "powered": false,
                            "radius": 0.36, "width": 0.24, "mass": 20.0, "tire": "mymod:tire/road",
                            "suspension": { "rest_length": 0.35, "max_travel": 0.25,
                                            "stiffness": 30.0, "damping_compression": 2.3,
                                            "damping_rebound": 2.8, "max_force": 60000.0,
                                            "anti_roll": 0.0 } },
                          { "node": "wheel_rl", "radius": 0.36, "powered": true } ],
              "powertrain": {
                "engine": { "torque_curve": [[0, 0], [1000, 180]], "idle_rpm": 800,
                            "max_rpm": 7000, "inertia": 0.3, "braking_torque": 25.0 },
                "transmission": { "type": "manual", "gears": [-3.2, 0.0, 3.5],
                                  "final_drive": 3.7, "shift_time": 0.25,
                                  "auto_shift_up_rpm": 6200, "auto_shift_down_rpm": 2200,
                                  "efficiency": 0.92 },
                "differential": { "type": "open", "front_rear_split": 0.0, "lock": 0.0 },
                "drive_wheels": ["wheel_rl"] },
              "steering": { "max_angle": 0.61, "speed": 3.0, "return_speed": 4.0,
                            "speed_sensitivity": 0.6, "ackermann": 1.0,
                            "steered_wheels": ["wheel_fl"] },
              "brakes": { "max_torque_front": 3000.0, "max_torque_rear": 1800.0,
                          "handbrake_torque": 4000.0, "handbrake_wheels": ["wheel_rl"],
                          "abs": { "enabled": false, "slip_threshold": 0.15 } },
              "aero": { "drag_coefficient": 0.32, "frontal_area": 2.2,
                        "downforce_front": 0.0, "downforce_rear": 0.0,
                        "surfaces": [ { "node": "wing_l", "area": 1.2, "cl": 0.8, "cd": 0.05 } ] },
              "parts": [
                { "name": "body", "root_node": "body", "material": "axion:steel", "mass": 1200.0 },
                { "name": "hood", "root_node": "hood", "material": "axion:steel",
                  "health": 100.0, "structural_capacity": 9000.0,
                  "detach_threshold": 0.0, "propagation": 0.25, "mass": 18.0,
                  "meshes": { "intact": "hood", "damaged": null, "destroyed": "hood_wrecked" },
                  "flags": ["detachable"],
                  "deform_regions": ["hood_front", "hood_rear"],
                  "collider_variants": { "HEAVY": "hood_collider_crushed" },
                  "repair_item": "minecraft:iron_ingot" } ],
              "structural_links": [
                { "name": "hood_to_body", "a": "body", "b": "hood", "kind": "hinge",
                  "capacity": 5000.0, "tensile": 14000.0, "shear": 9000.0, "torque": 600.0,
                  "joint": "hood_hinge", "propagation": 0.35, "flags": ["load_bearing"] } ],
              "damage_zones": [
                { "name": "front", "part": "hood", "region": "hood_front",
                  "multiplier": 1.5, "deform_multiplier": 1.6, "node": "zone_front" },
                { "name": "front_center", "parent": "front", "multiplier": 1.2 } ],
              "deformation": { "enabled": true, "min_quality": "low",
                               "extras": { "bones": [ { "bone": "door_l_bend",
                                                        "driven_by": "region:door_l",
                                                        "axis": "z", "scale": 0.8,
                                                        "max_angle": 0.35 } ],
                                           "morphs": [ { "target": "hood_crumple",
                                                         "driven_by": "region:hood.max_strain",
                                                         "map": [[0, 0], [0.3, 1.0]] } ] } },
              "wear": { "profile": "axion:painted_steel" },
              "particles": [
                { "name": "tow_rope", "kind": "rope", "authority": "server_simple",
                  "from": { "assembly": "self", "socket": "socket_towbar" },
                  "to": { "attachment": "current" },
                  "segments": 24, "server_segments": 12, "max_length": 6.0,
                  "stiffness": 0.9, "break_force": 20000.0, "radius": 0.03,
                  "material": "axion:rope" } ],
              "seats": [ { "name": "driver", "node": "seat_driver", "role": "driver",
                           "exit_offsets": [[-1.2, 0, 0], [1.2, 0, 0]],
                           "controls": ["throttle", "brake", "steer", "gear"] } ],
              "sockets": ["socket_towbar", "socket_exhaust"],
              "procedural": [
                { "node": "wheel_fl", "channel": "rotation", "axis": "x",
                  "source": "wheel.wheel_fl.spin_angle" },
                { "node": "needle_rpm", "channel": "rotation", "axis": "z",
                  "source": "engine.rpm", "map": [[0, 0.0], [7000, -4.2]] },
                { "bone": "door_l_bend", "channel": "rotation", "axis": "z",
                  "source": "region.door_l.mean_disp", "scale": 2.0, "clamp": [-0.35, 0.35] } ],
              "animations": { "hood_open": { "clip": "hood_open", "layer": 1,
                                             "drives_joint": "hood_hinge",
                                             "trigger": "interact:hood" } },
              "on_part_stage": { "hood": { "HEAVY": { "jam_joint": "hood_hinge" },
                                           "DESTROYED": { "set_variable": { "engine_power": 0.0 },
                                                          "emit_event": "hood_lost" } } },
              "on_detach": { "hood": { "emit_event": "hood_detached" } },
              "render": { "shadow": "map", "max_distance": 128, "lod_bias": 0, "decals": true },
              "interaction": [ { "node": "hood", "action": "toggle_animation",
                                 "animation": "hood_open" },
                               { "node": "seat_driver", "action": "sit", "seat": "driver" } ],
              "repair_rule": "axion:default_vehicle",
              "custom": { "anything": [1, { "x": "y" }] }
            }
            """;

    private static JsonObject complete() {
        return JsonParser.parseString(COMPLETE).getAsJsonObject();
    }

    private static Definition read(JsonObject root) throws DefinitionException {
        return DefinitionRegistry.read(
                "mymod:axion/definitions/pickup.json",
                root.toString().getBytes(StandardCharsets.UTF_8),
                RULES);
    }

    private static DefinitionException refus(Consumer<JsonObject> mutation) {
        JsonObject root = complete();
        mutation.accept(root);
        return assertThrows(DefinitionException.class, () -> read(root));
    }

    private static void accepte(Consumer<JsonObject> mutation) {
        JsonObject root = complete();
        mutation.accept(root);
        assertDoesNotThrow(() -> read(root));
    }

    /** Descend dans le document : clés d'objet, ou index de tableau. */
    private static JsonObject at(JsonObject root, String... steps) {
        JsonElement element = root;
        for (String step : steps) {
            element = step.chars().allMatch(Character::isDigit)
                    ? element.getAsJsonArray().get(Integer.parseInt(step))
                    : element.getAsJsonObject().get(step);
        }
        return element.getAsJsonObject();
    }

    @Test
    @DisplayName("T-282 : l'exemple complet du §23.4, rendu cohérent, est accepté")
    void exempleComplet() throws DefinitionException {
        Definition definition = read(complete());
        assertEquals(AssemblyKind.VEHICLE, definition.kind());
    }

    @Test
    @DisplayName("ADR-155, tranche 4 : drives_joint nomme un joint de la definition, ou elle est refusée")
    void drivesJointNommeUnJoint() {
        // R-932 attend le scénario de la porte (M6) ; M4 vérifie seulement que le joint existe.
        DefinitionException refus = refus(root -> at(root, "animations", "hood_open")
                .addProperty("drives_joint", "charniere_absente"));
        assertEquals("$.animations.hood_open.drives_joint", refus.path());
        assertTrue(refus.getMessage().contains("charniere_absente"), refus::getMessage);
    }

    @Test
    @DisplayName("T-282 : une clé inconnue est refusée, sauf sous custom")
    void clesInconnues() {
        DefinitionException refus = refus(root -> at(root, "physics").addProperty("mas", 1650));
        assertEquals("$.physics.mas", refus.path());
        assertTrue(refus.getMessage().contains("clé inconnue"));

        assertEquals("$.physique", refus(root -> root.add("physique", new JsonObject())).path());
        // R-1083 donne cette forme sans dire où elle vit : hors du schéma 1.
        assertEquals("$.powertrain.on_part_disabled",
                refus(root -> at(root, "powertrain").add("on_part_disabled", new JsonObject()))
                        .path());
        accepte(root -> at(root, "custom").addProperty("n_importe_quoi", "vraiment"));
    }

    @Test
    @DisplayName("T-282 : les types impliqués par l'exemple sont vérifiés")
    void types() {
        assertEquals("$.physics.mass",
                refus(root -> at(root, "physics").addProperty("mass", "lourd")).path());
        assertEquals("$.wheels[0].steering",
                refus(root -> at(root, "wheels", "0").addProperty("steering", "oui")).path());
        assertEquals("$.physics.center_of_mass", refus(root -> {
            JsonArray deux = new JsonArray();
            deux.add(0);
            deux.add(1);
            at(root, "physics").add("center_of_mass", deux);
        }).path());
        assertEquals("$.particles[0].segments",
                refus(root -> at(root, "particles", "0").addProperty("segments", 2.5)).path());
    }

    @Test
    @DisplayName("T-282 : listes fermées du cahier des charges, en snake_case")
    void listesFermees() {
        assertEquals("$.joints[0].type",
                refus(root -> at(root, "joints", "0").addProperty("type", "REVOLUTE")).path());
        assertEquals("$.parts[1].flags[1]", refus(root ->
                at(root, "parts", "1").getAsJsonArray("flags").add("fragile")).path());
        assertEquals("$.structural_links[0].kind", refus(root ->
                at(root, "structural_links", "0").addProperty("kind", "rivet")).path());
        assertEquals("$.seats[0].role",
                refus(root -> at(root, "seats", "0").addProperty("role", "pilot")).path());
        assertEquals("$.render.shadow",
                refus(root -> at(root, "render").addProperty("shadow", "soft")).path());
        assertEquals("$.deformation.min_quality", refus(root ->
                at(root, "deformation").addProperty("min_quality", "extreme")).path());
        assertEquals("$.interaction[0].action", refus(root ->
                at(root, "interaction", "0").addProperty("action", "explode")).path());
        assertEquals("$.on_part_stage.hood.HEAVY.explode", refus(root ->
                at(root, "on_part_stage", "hood", "HEAVY").addProperty("explode", 1)).path());
        assertEquals("$.on_part_stage.hood.BROKEN", refus(root ->
                at(root, "on_part_stage", "hood").add("BROKEN", new JsonObject())).path());
    }

    @Test
    @DisplayName("R-980 : un groupe de collision est réservé ou un identifiant connu du registre, sinon refusé")
    void groupesDeCollision() {
        accepte(root -> at(root, "physics").addProperty("collision_group", "debris"));
        accepte(root -> at(root, "physics").add("collides_with", new com.google.gson.JsonArray()));
        // Ni réservé ni identifiant : la forme se refuse, jamais ignorée.
        assertEquals("$.physics.collision_group", refus(root ->
                at(root, "physics").addProperty("collision_group", "lourd")).path());
        // Un identifiant que le registre — vide ici — ne déclare pas : refusé aussi (ADR-132 A1).
        DefinitionException inconnu = refus(root ->
                at(root, "physics").addProperty("collision_group", "mymod:lourd"));
        assertEquals("$.physics.collision_group", inconnu.path());
        assertTrue(inconnu.getMessage().contains("inconnu"), inconnu.getMessage());
        assertEquals("$.physics.collides_with[1]", refus(root -> {
            com.google.gson.JsonArray groupes = new com.google.gson.JsonArray();
            groupes.add("world");
            groupes.add("Assembly");
            at(root, "physics").add("collides_with", groupes);
        }).path());
    }

    @Test
    @DisplayName("T-282 : plages écrites — fractions, masse de part, capacités, couches")
    void plages() {
        assertEquals("$.parts[1].detach_threshold", refus(root ->
                at(root, "parts", "1").addProperty("detach_threshold", 1.5)).path());
        assertEquals("$.parts[1].mass",
                refus(root -> at(root, "parts", "1").addProperty("mass", 0)).path());
        assertEquals("$.structural_links[0].shear", refus(root ->
                at(root, "structural_links", "0").addProperty("shear", 0)).path());
        assertEquals("$.animations.hood_open.layer", refus(root ->
                at(root, "animations", "hood_open").addProperty("layer", 4)).path());
        assertEquals("$.render.lod_bias",
                refus(root -> at(root, "render").addProperty("lod_bias", 4)).path());
    }

    @Test
    @DisplayName("T-282 : un plafond d'assembly dépassé porte E-3050 (R-190)")
    void plafonds() {
        DefinitionException bodies = refus(root -> {
            JsonArray trop = new JsonArray();
            for (int index = 0; index < 65; index++) {
                JsonObject body = new JsonObject();
                body.addProperty("name", "body_" + index);
                trop.add(body);
            }
            root.add("bodies", trop);
            // Le joint désignait « chassis », qui n'existe plus.
            root.remove("joints");
            root.remove("structural_links");
            root.remove("animations");
            at(root, "on_part_stage", "hood").remove("HEAVY");
        });
        assertEquals(DefinitionException.LIMIT, bodies.code());
        assertEquals("$.bodies", bodies.path());

        // R-1052 borne les roues, mais ce n'est pas un plafond de R-190.
        DefinitionException aucune = refus(root -> {
            root.add("wheels", new JsonArray());
            root.remove("powertrain");
            root.remove("steering");
            root.remove("brakes");
            root.remove("procedural");
        });
        assertEquals(DefinitionException.INVALID, aucune.code());
        assertEquals("$.wheels", aucune.path());
    }

    @Test
    @DisplayName("T-282 : toutes les fautes sont rendues en un seul refus")
    void toutesLesFautes() {
        DefinitionException refus = refus(root -> {
            at(root, "physics").addProperty("mass", "lourd");
            at(root, "render").addProperty("shadow", "soft");
        });
        assertEquals("$.physics.mass", refus.path());
        assertTrue(refus.getMessage().contains("1 autre(s) faute(s)"), refus.getMessage());
        assertTrue(refus.getMessage().contains("$.render.shadow"), refus.getMessage());
    }

    @Test
    @DisplayName("T-283 : une référence interne désigne un nom déclaré")
    void referencesInternes() {
        DefinitionException joint = refus(root ->
                at(root, "joints", "0").addProperty("a", "chassis2"));
        assertEquals("$.joints[0].a", joint.path());
        assertTrue(joint.getMessage().contains("chassis2"));

        assertEquals("$.powertrain.drive_wheels[0]", refus(root -> {
            JsonArray roues = new JsonArray();
            roues.add("wheel_rr");
            at(root, "powertrain").add("drive_wheels", roues);
        }).path());
        assertEquals("$.interaction[0].animation", refus(root ->
                at(root, "interaction", "0").addProperty("animation", "door_open")).path());
        assertEquals("$.on_part_stage.capot", refus(root ->
                at(root, "on_part_stage").add("capot", new JsonObject())).path());
        assertEquals("$.on_part_stage.hood.HEAVY.jam_joint", refus(root ->
                at(root, "on_part_stage", "hood", "HEAVY").addProperty("jam_joint", "door")).path());
        assertEquals("$.particles[0].from.socket", refus(root ->
                at(root, "particles", "0", "from").addProperty("socket", "socket_winch")).path());
    }

    @Test
    @DisplayName("T-283 : noms uniques par catégorie, ASCII imprimable, 64 octets")
    void noms() {
        DefinitionException doublon = refus(root ->
                at(root, "parts", "1").addProperty("name", "body"));
        assertEquals("$.parts[1].name", doublon.path());
        assertTrue(doublon.getMessage().contains("$.parts[0].name"));

        // Une part et une zone peuvent partager un nom. La sous-zone suit le
        // renommage de sa parente, sans quoi elle désignerait une zone disparue.
        accepte(root -> {
            at(root, "damage_zones", "0").addProperty("name", "hood");
            at(root, "damage_zones", "1").addProperty("parent", "hood");
        });
        assertEquals("$.bodies[0].name",
                refus(root -> at(root, "bodies", "0").addProperty("name", "")).path());
        assertEquals("$.seats[0].name", refus(root ->
                at(root, "seats", "0").addProperty("name", "x".repeat(65))).path());
        assertEquals("$.sockets[0]", refus(root ->
                root.getAsJsonArray("sockets").set(0, new JsonPrimitive("socket_ârrière"))).path());
    }

    @Test
    @DisplayName("T-283 : liaison vers elle-même et cycle de zones parentes refusés")
    void graphes() {
        assertEquals("$.structural_links[0].b", refus(root ->
                at(root, "structural_links", "0").addProperty("b", "body")).path());
        DefinitionException cycle = refus(root ->
                at(root, "damage_zones", "0").addProperty("parent", "front_center"));
        assertTrue(cycle.getMessage().contains("zones parentes"), cycle.getMessage());
    }

    @Test
    @DisplayName("T-283, T-366 : une source procédurale hors de l'ANNEXE A.4 fait refuser la definition ; noms résolus")
    void sources() {
        String[] refusees = {"moteur.rpm", "engine.torque", "part.capot.health", "wheel.health"};
        for (String source : refusees) {
            DefinitionException refus = refus(root ->
                    at(root, "procedural", "1").addProperty("source", source));
            assertEquals("$.procedural[1].source", refus.path(), source);
        }
        String[] acceptees = {"var.engine_power", "time.seconds", "attach.tow.length",
                "part.hood.integrity", "link.hood_to_body.broken", "seat.driver.occupied",
                "particles.tow_rope.torn_ratio", "socket.socket_towbar.misalignment"};
        for (String source : acceptees) {
            accepte(root -> at(root, "procedural", "1").addProperty("source", source));
        }
    }

    @Test
    @DisplayName("T-283 : un nom d'asset n'est pas encore résolu, seule sa forme compte")
    void nomsDAsset() {
        // Node, mesh et région se résolvent contre l'asset compilé (tranche 3).
        accepte(root -> at(root, "bodies", "0").addProperty("root_node", "n_existe_pas"));
        assertEquals("$.bodies[0].root_node",
                refus(root -> at(root, "bodies", "0").addProperty("root_node", "")).path());
    }

    /** Le joint de l'exemple au schéma 2 (ADR-151 D3) : tous les réglages de la fiche 5.26. */
    private static void enSchemaDeux(JsonObject root) {
        root.addProperty("schema", 2);
        at(root, "physics").addProperty("self_collision", true);
        at(root, "bodies", "0").addProperty("mass", 1500.0);
        root.add("joints", JsonParser.parseString("""
                [ { "name": "hood_hinge", "type": "revolute", "a": "chassis", "b_node": "hood",
                    "anchor": [0.0, 0.0, 0.5], "axis": [1, 0, 0], "limits": [0.0, 1.4],
                    "motor": { "target": 1.2, "stiffness": 50.0, "damping": 5.0,
                               "max_force": 200.0 },
                    "friction": 4.0,
                    "break": { "force": 8000.0, "torque": 2000.0, "energy": 400.0 },
                    "jam": { "curve": [[0, 1.0], [0.05, 0.5], [0.12, 0.0]], "friction": 60.0 },
                    "collide": false },
                  { "name": "souple", "type": "generic", "a": "chassis", "b_node": "hood",
                    "axes": [ { "mode": "locked" }, { "mode": "locked" }, { "mode": "free" },
                              { "mode": "limited", "limits": [-0.1, 0.1] }, { "mode": "locked" },
                              { "mode": "locked" } ] },
                  { "name": "corde", "type": "rope", "a": "chassis", "b_node": "hood", "max_length": 3.0 },
                  { "name": "ressort", "type": "spring", "a": "chassis", "b_node": "hood",
                    "rest_length": 0.5, "stiffness": 800.0, "damping": 20.0 } ]
                """));
    }

    @Test
    @DisplayName("ADR-151 D3 : le schéma 2 lit les réglages des joints, la masse d'un corps, les collisions internes")
    void schemaDeux() throws DefinitionException {
        JsonObject root = complete();
        enSchemaDeux(root);
        assertEquals(2, read(root).schema());

        // Les noms du schéma 1 n'y sont plus : break.force et jam.curve les remplacent.
        assertEquals("$.joints[0].break_force", refus(r -> {
            enSchemaDeux(r);
            at(r, "joints", "0").addProperty("break_force", 8000.0);
        }).path());
        // Des bornes : seuils de rupture strictement positifs, raideur positive, six axes.
        assertEquals("$.joints[0].break.force", refus(r -> {
            enSchemaDeux(r);
            at(r, "joints", "0", "break").addProperty("force", 0.0);
        }).path());
        assertEquals("$.joints[0].motor.stiffness", refus(r -> {
            enSchemaDeux(r);
            at(r, "joints", "0", "motor").addProperty("stiffness", -1.0);
        }).path());
        assertEquals("$.joints[1].axes", refus(r -> {
            enSchemaDeux(r);
            at(r, "joints", "1").getAsJsonArray("axes").remove(5);
        }).path());
        // La cohérence avec le type (C-34) : une longueur de corde sur une charnière, un servo sans
        // raideur.
        assertEquals("$.joints[0].max_length", refus(r -> {
            enSchemaDeux(r);
            at(r, "joints", "0").addProperty("max_length", 2.0);
        }).path());
        assertEquals("$.joints[0].motor.stiffness", refus(r -> {
            enSchemaDeux(r);
            at(r, "joints", "0", "motor").remove("stiffness");
        }).path());
    }

    @Test
    @DisplayName("ADR-216 : un moteur vise une vitesse ou une position, pas les deux — le natif le refusait déjà")
    void unMoteurNAPasDeuxModes() {
        DefinitionException deux = refus(r -> {
            enSchemaDeux(r);
            at(r, "joints", "0", "motor").addProperty("speed", 2.0);
        });
        assertEquals("$.joints[0].motor.target", deux.path(), deux.getMessage());
    }

    @Test
    @DisplayName("ADR-151 D3 : le schéma 1 reste lu comme avant, sans les champs du schéma 2 ; le 18 est inconnu")
    void schemaUnInchange() {
        DefinitionException friction = refus(root -> at(root, "joints", "0").addProperty("friction", 4.0));
        assertEquals("$.joints[0].friction", friction.path());
        assertTrue(friction.getMessage().contains("clé inconnue du schéma 1"), friction.getMessage());
        assertEquals("$.bodies[0].mass",
                refus(root -> at(root, "bodies", "0").addProperty("mass", 10.0)).path());
        DefinitionException quatre = refus(root -> root.addProperty("schema", 18));
        assertEquals(DefinitionException.UNKNOWN_SCHEMA, quatre.code());
        assertEquals("$.variables", refus(root -> root.add("variables", new JsonObject())).path(),
                "les variables n'existent qu'au schéma 3");
    }

    /** Un mécanisme au schéma 9 (ADR-188) : deux rotations en engrenage, puis un pignon et une coulisse en crémaillère. */
    private static JsonObject mecanisme() {
        return JsonParser.parseString("""
                {
                  "schema": 9,
                  "asset": "mymod:models/pickup.glb",
                  "kind": "articulated",
                  "physics": { "mass": 30.0, "collides_with": ["world"] },
                  "bodies": [ { "name": "chassis", "root_node": "chassis", "mass": 10.0 } ],
                  "joints": [
                    { "name": "arbre_a", "type": "revolute", "a": "chassis", "b_node": "roue_a", "axis": [0, 0, 1] },
                    { "name": "arbre_b", "type": "revolute", "a": "chassis", "b_node": "roue_b", "axis": [0, 0, 1] },
                    { "name": "coulisse", "type": "prismatic", "a": "chassis", "b_node": "chariot",
                      "axis": [1, 0, 0] } ],
                  "couplings": [
                    { "name": "reducteur", "type": "gear", "joints": ["arbre_a", "arbre_b"], "ratio": -2.0 },
                    { "name": "cremaillere", "type": "rack", "joints": ["arbre_b", "coulisse"], "ratio": 0.25 } ]
                }
                """).getAsJsonObject();
    }

    private static DefinitionException refusMecanisme(Consumer<JsonObject> mutation) {
        JsonObject root = mecanisme();
        mutation.accept(root);
        return assertThrows(DefinitionException.class, () -> read(root));
    }

    @Test
    @DisplayName("ADR-188 D4 : le schéma 9 lit les couplages entre joints ; le schéma 8 ne les connaît pas")
    void schemaNeuf() throws DefinitionException {
        assertEquals(9, read(mecanisme()).schema());
        // Au schéma 8, le champ est inconnu.
        assertEquals("$.couplings", refusMecanisme(r -> r.addProperty("schema", 8)).path());
    }

    @Test
    @DisplayName("ADR-188 D4 : un couplage dont les types, le rapport ou les noms ne vont pas est refusé, à son chemin")
    void couplagesRefuses() {
        // Un engrenage lie deux rotations : la coulisse est une translation.
        assertEquals("$.couplings[0].joints[1]", refusMecanisme(r ->
                at(r, "couplings", "0").add("joints", JsonParser.parseString("[\"arbre_a\", \"coulisse\"]"))).path());
        // Une crémaillère lie une rotation puis une translation : deux rotations ne vont pas.
        assertEquals("$.couplings[1].joints[1]", refusMecanisme(r ->
                at(r, "couplings", "1").add("joints", JsonParser.parseString("[\"arbre_a\", \"arbre_b\"]"))).path());
        // Dans l'autre sens : la translation d'abord.
        assertEquals("$.couplings[1].joints[0]", refusMecanisme(r ->
                at(r, "couplings", "1").add("joints", JsonParser.parseString("[\"coulisse\", \"arbre_b\"]"))).path());
        // Le rapport : hors de 0,001 à 1000 en valeur absolue.
        for (double rapport : new double[] {0.0, 0.0005, 5000.0}) {
            assertEquals("$.couplings[0].ratio", refusMecanisme(r ->
                    at(r, "couplings", "0").addProperty("ratio", rapport)).path(), "rapport " + rapport);
        }
        // Un joint qui n'existe pas, et le même joint deux fois.
        assertTrue(refusMecanisme(r ->
                at(r, "couplings", "0").add("joints", JsonParser.parseString("[\"arbre_a\", \"absent\"]")))
                .path().startsWith("$.couplings[0].joints"));
        assertTrue(refusMecanisme(r ->
                at(r, "couplings", "0").add("joints", JsonParser.parseString("[\"arbre_a\", \"arbre_a\"]")))
                .path().startsWith("$.couplings[0].joints"));
        // Deux couplages du même nom.
        assertEquals("$.couplings[1].name", refusMecanisme(r ->
                at(r, "couplings", "1").addProperty("name", "reducteur")).path());
        // Un type inconnu.
        assertEquals("$.couplings[0].type", refusMecanisme(r ->
                at(r, "couplings", "0").addProperty("type", "vis")).path());
    }

    /**
     * L'exemple au schéma 3 (ADR-163 D2) : le schéma 2, la variable qu'il posait déjà, et celles qu'un siège
     * lie à ses commandes.
     */
    private static void enSchemaTrois(JsonObject root) {
        enSchemaDeux(root);
        root.addProperty("schema", 3);
        root.add("variables", JsonParser.parseString("""
                { "engine_power": { "type": "float", "default": 1.0, "min": 0, "max": 1, "write": "none" },
                  "gyrophare": { "type": "bool", "default": false, "persist": true, "replicate": "all" },
                  "klaxon": { "type": "bool" },
                  "phares": { "type": "int", "default": 0, "min": 0, "max": 2, "persist": true,
                              "replicate": "driver", "write": "seat", "scope": "assembly" } }
                """));
        at(root, "seats", "0").add("bindings", JsonParser.parseString("""
                [ { "command": 1, "label": "mymod.pickup.gyrophare", "variable": "gyrophare", "mode": "toggle" },
                  { "command": 2, "label": "mymod.pickup.klaxon", "variable": "klaxon", "mode": "hold" },
                  { "command": 3, "variable": "phares", "mode": "cycle", "values": [0, 1, 2] },
                  { "command": 8, "variable": "klaxon", "mode": "press", "values": [false, true] } ]
                """));
        root.getAsJsonArray("interaction").add(JsonParser.parseString(
                "{ \"node\": \"hood\", \"action\": \"set_variable\", \"variable\": \"phares\", \"value\": 2 }"));
    }

    @Test
    @DisplayName("ADR-163 D2 : au schéma 3, les variables, les commandes liées et set_variable sont acceptés et lus")
    void schemaTrois() throws DefinitionException {
        JsonObject root = complete();
        enSchemaTrois(root);
        at(root, "procedural", "1").addProperty("source", "var.phares");
        Definition definition = read(root);
        assertEquals(3, definition.schema());
        Variables variables = Variables.of(definition.root());
        assertEquals(4, variables.size());
        Variables.Variable phares = variables.get(variables.indexOf("phares"));
        assertEquals(Variables.Type.INT, phares.type());
        assertEquals(Variables.Replicate.DRIVER, phares.replicate());
        assertEquals(Variables.Write.SEAT, phares.write());
        assertTrue(phares.persist());
        Variables.Variable klaxon = variables.get(variables.indexOf("klaxon"));
        assertEquals(0.0, klaxon.initial(), "sans défaut, 0");
        assertEquals(Variables.Replicate.ALL, klaxon.replicate(), "par défaut, à tous");
        assertEquals(Variables.Write.DRIVER, klaxon.write(), "par défaut, au conducteur");
        assertTrue(!klaxon.persist(), "par défaut, pas sauvegardée");
        assertEquals(1.0, klaxon.max());
        assertEquals("variable « phares » : 3.0 hors de [0.0, 2.0]", phares.refusal(3.0));
        assertEquals("variable « phares » : entier attendu, 1.5 reçu", phares.refusal(1.5));
        assertEquals(null, phares.refusal(2.0));
    }

    @Test
    @DisplayName("ADR-163 D2 : un défaut, une borne ou une valeur hors de la variable fait refuser la definition")
    void variablesMalFormees() {
        assertEquals("$.variables.gyrophare", refus(r -> {
            enSchemaTrois(r);
            at(r, "variables", "gyrophare").addProperty("max", 2);
        }).path(), "un booléen n'a pas de bornes");
        assertEquals("$.variables.phares.default", refus(r -> {
            enSchemaTrois(r);
            at(r, "variables", "phares").addProperty("default", 5);
        }).path(), "défaut hors bornes");
        assertEquals("$.variables.engine_power.default", refus(r -> {
            enSchemaTrois(r);
            at(r, "variables", "engine_power").addProperty("default", true);
        }).path(), "un booléen pour un réel");
        assertEquals("$.variables.phares.min", refus(r -> {
            enSchemaTrois(r);
            at(r, "variables", "phares").addProperty("min", 3);
        }).path(), "bornes inversées");
        assertEquals("$.variables.phares.max", refus(r -> {
            enSchemaTrois(r);
            at(r, "variables", "phares").addProperty("max", 2.5);
        }).path(), "borne non entière d'un entier");
        assertEquals("$.variables.klaxon.type", refus(r -> {
            enSchemaTrois(r);
            at(r, "variables", "klaxon").addProperty("type", "text");
        }).path());
        assertEquals("$.variables.klaxon.scope", refus(r -> {
            enSchemaTrois(r);
            at(r, "variables", "klaxon").addProperty("scope", "seat");
        }).path(), "la portée par siège n'existe pas encore (Q4)");
    }

    @Test
    @DisplayName("ADR-163 D2 : une commande liée se refuse sans droit d'écriture, en double, ou avec des valeurs que la variable refuse")
    void commandesMalLiees() {
        assertEquals("$.seats[0].bindings[0].variable", refus(r -> {
            enSchemaTrois(r);
            at(r, "seats", "0", "bindings", "0").addProperty("variable", "engine_power");
        }).path(), "write : none");
        assertEquals("$.seats[0].bindings[0].variable", refus(r -> {
            enSchemaTrois(r);
            at(r, "seats", "0").addProperty("role", "passenger");
        }).path(), "write : driver, depuis un siège passager");
        accepte(r -> {
            enSchemaTrois(r);
            at(r, "seats", "0").addProperty("role", "passenger");
            r.getAsJsonObject("variables").getAsJsonObject("gyrophare").addProperty("write", "seat");
            r.getAsJsonObject("variables").getAsJsonObject("klaxon").addProperty("write", "seat");
        });
        assertEquals("$.seats[0].bindings[1].command", refus(r -> {
            enSchemaTrois(r);
            at(r, "seats", "0", "bindings", "1").addProperty("command", 1);
        }).path(), "commande 1 liée deux fois");
        assertEquals("$.seats[0].bindings[0].command", refus(r -> {
            enSchemaTrois(r);
            at(r, "seats", "0", "bindings", "0").addProperty("command", 9);
        }).path(), "huit commandes");
        assertEquals("$.seats[0].bindings[2].values", refus(r -> {
            enSchemaTrois(r);
            at(r, "seats", "0", "bindings", "2").add("values", JsonParser.parseString("[1]"));
        }).path(), "un cycle d'une seule valeur");
        assertEquals("$.seats[0].bindings[2].values[2]", refus(r -> {
            enSchemaTrois(r);
            at(r, "seats", "0", "bindings", "2").add("values", JsonParser.parseString("[0, 1, 3]"));
        }).path(), "une valeur hors bornes");
        assertEquals("$.seats[0].bindings[0].values", refus(r -> {
            enSchemaTrois(r);
            at(r, "seats", "0", "bindings", "0").add("values", JsonParser.parseString("[0, 1, 0]"));
        }).path(), "toggle prend deux valeurs");
        assertEquals("$.seats[0].bindings[0].variable", refus(r -> {
            enSchemaTrois(r);
            at(r, "seats", "0", "bindings", "0").addProperty("variable", "inconnue");
        }).path(), "variable non déclarée");
        assertEquals("$.seats[0].bindings[0].mode", refus(r -> {
            enSchemaTrois(r);
            at(r, "seats", "0", "bindings", "0").addProperty("mode", "double_clic");
        }).path());
    }

    @Test
    @DisplayName("ADR-163 D2 : au schéma 3, var.<n> et set_variable nomment une variable déclarée ; set_variable sa valeur")
    void variablesNommees() {
        assertEquals("$.procedural[1].source", refus(r -> {
            enSchemaTrois(r);
            at(r, "procedural", "1").addProperty("source", "var.inconnue");
        }).path());
        accepte(r -> at(r, "procedural", "1").addProperty("source", "var.inconnue"));
        assertTrue(refus(r -> {
            enSchemaTrois(r);
            r.getAsJsonObject("variables").remove("engine_power");
        }).path().contains("set_variable"), "on_part_stage pose une variable déclarée");
        DefinitionException sansValeur = refus(r -> {
            enSchemaTrois(r);
            JsonObject interaction = r.getAsJsonArray("interaction").get(2).getAsJsonObject();
            interaction.remove("value");
        });
        assertEquals("$.interaction[2]", sansValeur.path());
        assertEquals("$.interaction[2].value", refus(r -> {
            enSchemaTrois(r);
            r.getAsJsonArray("interaction").get(2).getAsJsonObject().addProperty("value", 7);
        }).path());
    }

    @Test
    @DisplayName("ADR-163 D3 : au schéma 3, une piste a un canal connu, un axe qui lui convient, une période positive et une porte connue")
    void pistesAuSchemaTrois() {
        accepte(r -> {
            enSchemaTrois(r);
            JsonObject piste = at(r, "procedural", "1");
            piste.addProperty("channel", "emissive");
            piste.remove("axis");
            piste.addProperty("source", "time.seconds");
            piste.addProperty("period", 0.5);
            piste.addProperty("smoothing", 0.1);
            piste.addProperty("gate", "var.gyrophare");
        });
        accepte(r -> {
            enSchemaTrois(r);
            at(r, "procedural", "1").addProperty("channel", "color");
            at(r, "procedural", "1").addProperty("axis", "g");
        });
        assertEquals("$.procedural[1].channel", refus(r -> {
            enSchemaTrois(r);
            at(r, "procedural", "1").addProperty("channel", "opacity");
        }).path());
        assertEquals("$.procedural[1].axis", refus(r -> {
            enSchemaTrois(r);
            at(r, "procedural", "1").addProperty("channel", "color");
        }).path(), "color veut r, g ou b");
        assertEquals("$.procedural[1].axis", refus(r -> {
            enSchemaTrois(r);
            at(r, "procedural", "1").addProperty("channel", "visibility");
        }).path(), "visibility ne prend pas d'axe");
        assertEquals("$.procedural[1].period", refus(r -> {
            enSchemaTrois(r);
            at(r, "procedural", "1").addProperty("period", 0);
        }).path());
        assertEquals("$.procedural[1].gate", refus(r -> {
            enSchemaTrois(r);
            at(r, "procedural", "1").addProperty("gate", "var.inconnue");
        }).path());
        assertEquals("$.procedural[1].channel", refus(r -> {
            enSchemaTrois(r);
            at(r, "procedural", "1").remove("channel");
        }).path(), "au schéma 3, le canal est obligatoire");
        assertEquals("$.procedural[1].period", refus(r -> at(r, "procedural", "1").addProperty("period", 1.0)).path(),
                "la période n'existe qu'au schéma 3");
    }

    /** Une definition minimale au schéma 7 (ADR-174 D3), dont l'interaction joue {@code actions}. */
    private static JsonObject septAvec(String actions, String action) {
        return JsonParser.parseString("{\"schema\": 7, \"asset\": \"mymod:models/pickup.glb\", \"kind\":"
                + " \"rigid_object\", \"interaction\": [{\"node\": \"door\", \"action\": \"" + action + "\""
                + (actions == null ? "" : ", \"actions\": " + actions) + "}]}").getAsJsonObject();
    }

    @Test
    @DisplayName("ADR-174 D3 : au schéma 7, une interaction joue une liste ordonnée d'actions sur l'état des nodes")
    void lesActionsDuSchemaSept() {
        assertDoesNotThrow(() -> read(septAvec("[{\"hide_node\": \"lamp\"}, {\"show_node\": \"lamp\"},"
                + " {\"set_material_param\": {\"node\": \"lamp\", \"param\": \"emissive\", \"value\": 3}},"
                + " {\"set_material_param\": {\"node\": \"lamp\", \"param\": \"color\", \"value\": [1, 0.5, 0]}},"
                + " {\"swap_mesh\": {\"node\": \"glass\", \"with\": \"glass_broken\"}}, {\"swap_mesh\": {\"node\":"
                + " \"glass\"}}]", "actions")));
    }

    @Test
    @DisplayName("ADR-174 D2 : au schéma 7, une definition déclare ses événements ; emit_event les nomme")
    void lesEvenementsDuSchemaSept() {
        JsonObject avecEvenements = septAvec("[{\"emit_event\": {\"event\": \"klaxon\", \"value\": 2}}]", "actions");
        avecEvenements.add("events", JsonParser.parseString("{\"klaxon\": {\"replicate\": \"occupants\"},"
                + " \"porte\": {}}"));
        assertDoesNotThrow(() -> read(avecEvenements));
        assertEquals(java.util.List.of("klaxon", "porte"), ContentEvents.of(avecEvenements).names(),
                "dans l'ordre de la definition");
        assertEquals(ContentEvents.Replicate.ALL, ContentEvents.of(avecEvenements).declared().get(1).replicate(),
                "à tous par défaut");

        JsonObject inconnu = septAvec("[{\"emit_event\": {\"event\": \"sirene\"}}]", "actions");
        inconnu.add("events", JsonParser.parseString("{\"klaxon\": {}}"));
        assertThrows(DefinitionException.class, () -> read(inconnu), "un événement non déclaré");

        JsonObject interaction = septAvec(null, "emit_event");
        interaction.add("events", JsonParser.parseString("{\"klaxon\": {}}"));
        assertEquals("$.interaction[0]", assertThrows(DefinitionException.class, () -> read(interaction)).path(),
                "au schéma 7, l'interaction emit_event nomme son événement");
        interaction.getAsJsonArray("interaction").get(0).getAsJsonObject().addProperty("event", "klaxon");
        assertDoesNotThrow(() -> read(interaction));
    }

    @Test
    @DisplayName("ADR-174 D4 : au schéma 7, trigger suit sa grammaire et nomme ce qui existe ; avant, un texte libre")
    void lesDeclencheursDuSchemaSept() {
        JsonObject ok = septAvec("[{\"hide_node\": \"lamp\"}]", "actions");
        ok.add("events", JsonParser.parseString("{\"klaxon\": {}}"));
        ok.add("animations", JsonParser.parseString("{\"a\": {\"trigger\": \"interact:door\"},"
                + " \"b\": {\"trigger\": \"event:klaxon\"}}"));
        assertDoesNotThrow(() -> read(ok));
        for (String faux : java.util.List.of("clic:door", "interact:capot", "event:sirene", "var:phares",
                "seat:conducteur:enter", "stage:capot:DESTROYED")) {
            JsonObject refuse = septAvec("[{\"hide_node\": \"lamp\"}]", "actions");
            refuse.add("animations", JsonParser.parseString("{\"a\": {\"trigger\": \"" + faux + "\"}}"));
            assertEquals("$.animations.a.trigger", assertThrows(DefinitionException.class, () -> read(refuse)).path(),
                    faux);
        }
    }

    @Test
    @DisplayName("ADR-174 D4 : au schéma 7, une animation déclare son poids piloté et son masque ; deux poids sur une couche, refusés")
    void lePoidsEtLeMasqueDuSchemaSept() {
        JsonObject ok = septAvec("[{\"hide_node\": \"lamp\"}]", "actions");
        ok.add("animations", JsonParser.parseString("{\"a\": {\"layer\": 1, \"weight_source\": \"body.linear_speed\","
                + " \"mask\": [\"door\", \"lamp\"]}, \"b\": {\"layer\": 2, \"weight_source\": \"world.rain\"}}"));
        assertDoesNotThrow(() -> read(ok));

        JsonObject deux = septAvec("[{\"hide_node\": \"lamp\"}]", "actions");
        deux.add("animations", JsonParser.parseString("{\"a\": {\"layer\": 1, \"weight_source\": \"world.rain\"},"
                + " \"b\": {\"layer\": 1, \"weight_source\": \"world.time\"}}"));
        DefinitionException double_ = assertThrows(DefinitionException.class, () -> read(deux));
        assertEquals("$.animations.b.weight_source", double_.path());
        assertTrue(double_.getMessage().contains("« a »"), double_.getMessage());

        JsonObject source = septAvec("[{\"hide_node\": \"lamp\"}]", "actions");
        source.add("animations", JsonParser.parseString("{\"a\": {\"weight_source\": \"meteo.pluie\"}}"));
        assertEquals("$.animations.a.weight_source", assertThrows(DefinitionException.class, () -> read(source)).path());

        JsonObject six = JsonParser.parseString("{\"schema\": 6, \"asset\": \"mymod:models/pickup.glb\", \"kind\":"
                + " \"rigid_object\", \"animations\": {\"a\": {\"mask\": [\"door\"]}}}").getAsJsonObject();
        assertEquals("$.animations.a.mask", assertThrows(DefinitionException.class, () -> read(six)).path(),
                "avant le schéma 7, mask n'existe pas");
    }

    @Test
    @DisplayName("ADR-174 D6 : au schéma 7, une action et une interaction se nomment <modId>:<nom> ; avant, non")
    void lesActionsEtInteractionsDesModsAuSchemaSept() {
        assertDoesNotThrow(() -> read(septAvec("[{\"cadrans:bip\": {\"fort\": true, \"n\": [1, 2]}}]",
                "cadrans:levier")));
        assertThrows(DefinitionException.class, () -> read(septAvec("[{\"Cadrans:Bip\": {}}]", "actions")),
                "un identifiant mal formé");
        assertThrows(DefinitionException.class, () -> read(septAvec(null, "levier")), "une action sans mod");
        JsonObject six = septAvec(null, "cadrans:levier");
        six.addProperty("schema", 6);
        assertThrows(DefinitionException.class, () -> read(six), "avant le schéma 7");
    }

    @Test
    @DisplayName("ADR-174 D5 : au schéma 7, une definition déclare ses capteurs ; leurs événements et leur compte se nomment")
    void lesCapteursDuSchemaSept() {
        JsonObject ok = septAvec("[{\"hide_node\": \"lamp\"}]", "actions");
        ok.add("sensors", JsonParser.parseString("[{\"name\": \"porte\", \"node\": \"seuil\", \"shape\": \"box\","
                + " \"size\": [1, 2, 0.2]}, {\"name\": \"sas\", \"node\": \"seuil\", \"shape\": \"sphere\","
                + " \"radius\": 1, \"replicate\": \"occupants\"}]"));
        ok.add("animations", JsonParser.parseString("{\"a\": {\"clip\": \"x\", \"trigger\": \"event:sensor.porte.enter\"}}"));
        ok.add("procedural", JsonParser.parseString("[{\"node\": \"n\", \"channel\": \"visibility\","
                + " \"source\": \"sensor.sas.count\"}]"));
        assertDoesNotThrow(() -> read(ok));
        assertEquals(java.util.List.of("sensor.porte.enter", "sensor.porte.exit", "sensor.sas.enter", "sensor.sas.exit"),
                ContentEvents.of(ok).names(), "chaque capteur déclare ses deux événements");
        assertEquals(ContentEvents.Replicate.OCCUPANTS, ContentEvents.of(ok).declared().get(2).replicate());

        for (String faux : java.util.List.of(
                "[{\"name\": \"p\", \"node\": \"s\", \"shape\": \"sphere\", \"size\": [1, 1, 1]}]",
                "[{\"name\": \"p\", \"node\": \"s\", \"shape\": \"box\"}]",
                "[{\"name\": \"p\", \"node\": \"s\", \"size\": [1, 0, 1]}]")) {
            JsonObject refuse = septAvec("[{\"hide_node\": \"lamp\"}]", "actions");
            refuse.add("sensors", JsonParser.parseString(faux));
            assertThrows(DefinitionException.class, () -> read(refuse), faux);
        }
        JsonObject inconnu = septAvec("[{\"hide_node\": \"lamp\"}]", "actions");
        inconnu.add("procedural", JsonParser.parseString("[{\"node\": \"n\", \"channel\": \"visibility\","
                + " \"source\": \"sensor.porte.count\"}]"));
        assertEquals("$.procedural[0].source", assertThrows(DefinitionException.class, () -> read(inconnu)).path(),
                "un capteur inconnu");
    }

    /** Une definition au schéma 7, deux sièges et une variable par siège ; {@code extra} s'ajoute à la racine. */
    private static JsonObject parSiege(String extra) {
        return JsonParser.parseString("{\"schema\": 7, \"asset\": \"mymod:models/pickup.glb\", \"kind\":"
                + " \"rigid_object\", \"variables\": {\"radio\": {\"type\": \"int\", \"min\": 0, \"max\": 9,"
                + " \"scope\": \"seat\", \"write\": \"seat\"}}, \"seats\": [{\"name\": \"conducteur\", \"node\":"
                + " \"s0\", \"role\": \"driver\", \"bindings\": [{\"command\": 1, \"variable\": \"radio\","
                + " \"mode\": \"cycle\", \"values\": [0, 3]}]}, {\"name\": \"passager\", \"node\": \"s1\"}]"
                + (extra == null ? "" : ", " + extra) + "}").getAsJsonObject();
    }

    @Test
    @DisplayName("ADR-174 D2 : au schéma 7, une variable par siège se lie, se lit au siège du lecteur ou nommé, se déclenche nommée")
    void lesVariablesParSiege() {
        assertDoesNotThrow(() -> read(parSiege("\"interaction\": [{\"node\": \"door\", \"action\": \"set_variable\","
                + " \"variable\": \"radio\", \"value\": 3}], \"procedural\": [{\"node\": \"n\", \"channel\":"
                + " \"visibility\", \"source\": \"var.radio\"}, {\"node\": \"m\", \"channel\": \"visibility\","
                + " \"source\": \"var.radio.passager\"}], \"animations\": {\"a\": {\"clip\": \"x\","
                + " \"trigger\": \"var:radio.passager\"}}")));

        assertEquals("$.animations.a.trigger", assertThrows(DefinitionException.class, () -> read(parSiege(
                "\"animations\": {\"a\": {\"clip\": \"x\", \"trigger\": \"var:radio\"}}"))).path(),
                "un déclencheur nomme le siège");
        assertEquals("$.procedural[0].source", assertThrows(DefinitionException.class, () -> read(parSiege(
                "\"procedural\": [{\"node\": \"n\", \"channel\": \"visibility\", \"source\":"
                + " \"var.radio.arriere\"}]"))).path(), "un siège inconnu");

        JsonObject sansSiege = parSiege(null);
        sansSiege.remove("seats");
        assertEquals("$.variables.radio.scope", assertThrows(DefinitionException.class, () -> read(sansSiege)).path());

        JsonObject six = parSiege(null);
        six.addProperty("schema", 6);
        assertEquals("$.variables.radio.scope", assertThrows(DefinitionException.class, () -> read(six)).path(),
                "avant le schéma 7, scope ne vaut que assembly");
    }

    @Test
    @DisplayName("ADR-174 D3 : une action à deux clés, une émission ou une teinte hors bornes, une liste absente : refusées")
    void lesActionsMalFormeesSontRefusees() {
        DefinitionException deuxCles = assertThrows(DefinitionException.class, () -> read(septAvec(
                "[{\"hide_node\": \"lamp\", \"show_node\": \"lamp\"}]", "actions")));
        assertEquals("$.interaction[0].actions[0]", deuxCles.path());
        assertTrue(deuxCles.getMessage().contains("une seule clé"), deuxCles.getMessage());
        assertEquals("$.interaction[0].actions[0].set_material_param.value", assertThrows(DefinitionException.class,
                () -> read(septAvec("[{\"set_material_param\": {\"node\": \"lamp\", \"param\": \"emissive\","
                        + " \"value\": 17}}]", "actions"))).path());
        assertEquals("$.interaction[0].actions[0].set_material_param.value", assertThrows(DefinitionException.class,
                () -> read(septAvec("[{\"set_material_param\": {\"node\": \"lamp\", \"param\": \"color\","
                        + " \"value\": [1, 1]}}]", "actions"))).path());
        assertEquals("$.interaction[0]", assertThrows(DefinitionException.class,
                () -> read(septAvec(null, "actions"))).path(), "actions sans liste");
        assertEquals("$.interaction[0].actions[0].swap_mesh.with", assertThrows(DefinitionException.class,
                () -> read(septAvec("[{\"swap_mesh\": {\"node\": \"glass\", \"with\": \"glass\"}}]", "actions")))
                .path(), "un node ne se remplace pas par lui-même");
        JsonObject six = septAvec("[{\"hide_node\": \"lamp\"}]", "actions");
        six.addProperty("schema", 6);
        assertThrows(DefinitionException.class, () -> read(six), "la liste n'existe qu'au schéma 7");
    }

    /** La definition de test à démarreur : un véhicule au schéma 7, dont le démarreur lit la variable {@code contact}. */
    private static JsonObject avecDemarreur() {
        try {
            Path racine = Path.of(System.getProperty("axion.crates.dir")).getParent();
            JsonObject root = JsonParser.parseString(Files.readString(
                    racine.resolve("content/test/axion/definitions/test/vehicule_demarreur.json"),
                    StandardCharsets.UTF_8)).getAsJsonObject();
            root.addProperty("asset", "mymod:models/pickup.glb");
            return root;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    @DisplayName("ADR-176 D1 : au schéma 7, le démarreur lit une variable booléenne, de l'assembly, non sauvegardée")
    void leDemarreurEtSonContact() throws DefinitionException {
        JsonObject bon = avecDemarreur();
        assertDoesNotThrow(() -> read(bon));
        assertEquals(0, Ignition.variable(bon, Variables.of(bon)), "la variable contact, au rang 0");
        JsonObject sans = avecDemarreur();
        at(sans, "powertrain", "engine").remove("starter");
        assertEquals(-1, Ignition.variable(sans, Variables.of(sans)), "sans démarreur, pas de contact");

        JsonObject inconnue = avecDemarreur();
        at(inconnue, "powertrain", "engine", "starter").addProperty("variable", "clef");
        assertEquals("$.powertrain.engine.starter.variable",
                assertThrows(DefinitionException.class, () -> read(inconnue)).path(), "une variable inconnue");

        JsonObject entiere = avecDemarreur();
        at(entiere, "variables", "contact").addProperty("type", "int");
        at(entiere, "variables", "contact").remove("default");
        assertEquals("$.powertrain.engine.starter.variable",
                assertThrows(DefinitionException.class, () -> read(entiere)).path(), "le contact est un booléen");

        JsonObject sauvee = avecDemarreur();
        at(sauvee, "variables", "contact").addProperty("persist", true);
        DefinitionException persistee = assertThrows(DefinitionException.class, () -> read(sauvee));
        assertEquals("$.powertrain.engine.starter.variable", persistee.path());
        assertTrue(persistee.getMessage().contains("persist"), persistee.getMessage());

        for (double duree : new double[] {0.0, 0.01, 11.0}) {
            JsonObject hors = avecDemarreur();
            at(hors, "powertrain", "engine", "starter").addProperty("time", duree);
            assertEquals("$.powertrain.engine.starter.time",
                    assertThrows(DefinitionException.class, () -> read(hors)).path(), "durée " + duree);
        }

        JsonObject six = avecDemarreur();
        six.addProperty("schema", 6);
        assertEquals("$.powertrain.engine.starter", assertThrows(DefinitionException.class, () -> read(six)).path(),
                "le démarreur n'existe qu'au schéma 7");
    }

    /** La definition de test à réservoir : le véhicule à démarreur, avec une batterie et 40 litres. */
    private static JsonObject avecReservoir() {
        try {
            Path racine = Path.of(System.getProperty("axion.crates.dir")).getParent();
            JsonObject root = JsonParser.parseString(Files.readString(
                    racine.resolve("content/test/axion/definitions/test/vehicule_reservoir.json"),
                    StandardCharsets.UTF_8)).getAsJsonObject();
            root.addProperty("asset", "mymod:models/pickup.glb");
            return root;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    @DisplayName("ADR-176 D3 : au schéma 7, l'énergie déclare un réservoir et une batterie, et se juge ensemble")
    void l_energieDUnVehicule() {
        assertDoesNotThrow(() -> read(avecReservoir()));

        JsonObject sansMoteur = avecReservoir();
        sansMoteur.remove("powertrain");
        assertThrows(DefinitionException.class, () -> read(sansMoteur), "l'énergie nourrit un motopropulseur");

        JsonObject sansDemarreur = avecReservoir();
        at(sansDemarreur, "powertrain", "engine").remove("starter");
        assertEquals("$.energy.battery", assertThrows(DefinitionException.class, () -> read(sansDemarreur)).path(),
                "une batterie nourrit le démarreur");

        JsonObject sansMasse = avecReservoir();
        at(sansMasse, "physics").remove("mass");
        assertEquals("$.energy.fuel.unit_mass", assertThrows(DefinitionException.class, () -> read(sansMasse)).path(),
                "la masse par litre exige la masse à sec");

        JsonObject sansCourbe = avecReservoir();
        at(sansCourbe, "energy", "fuel").remove("consumption");
        assertEquals("$.energy.fuel.consumption", assertThrows(DefinitionException.class, () -> read(sansCourbe)).path());

        JsonObject desordre = avecReservoir();
        at(desordre, "energy", "fuel").add("consumption", JsonParser.parseString("[[0.5, 1], [0.5, 2]]"));
        assertEquals("$.energy.fuel.consumption[1]",
                assertThrows(DefinitionException.class, () -> read(desordre)).path(), "charges strictement croissantes");

        JsonObject vide = avecReservoir();
        at(vide, "energy", "fuel").addProperty("capacity", 0);
        assertEquals("$.energy.fuel.capacity", assertThrows(DefinitionException.class, () -> read(vide)).path());

        JsonObject six = avecReservoir();
        six.addProperty("schema", 6);
        assertThrows(DefinitionException.class, () -> read(six), "l'énergie n'existe qu'au schéma 7");
    }

    /** Le véhicule à réservoir au schéma 8 : un gazole que le moteur brûle, une citerne, la batterie du démarreur. */
    private static JsonObject auSchemaHuit() {
        JsonObject root = avecReservoir();
        root.addProperty("schema", 8);
        JsonObject energy = at(root, "energy");
        energy.remove("fuel");
        energy.add("stores", JsonParser.parseString("[{\"name\": \"gazole\", \"carrier\": \"axion:diesel\","
                + " \"capacity\": 60, \"unit_mass\": 0.84}, {\"name\": \"citerne\", \"capacity\": 200,"
                + " \"unit_mass\": 1.0, \"max_fill_rate\": 5}]"));
        at(root, "powertrain", "engine").add("fuel", JsonParser.parseString(
                "{\"store\": \"gazole\", \"consumption\": [[0, 0.4], [1, 9]]}"));
        return root;
    }

    private static String refuse(JsonObject root) {
        return assertThrows(DefinitionException.class, () -> read(root)).path();
    }

    @Test
    @DisplayName("ADR-182 D1 : au schéma 8, des réserves nommées et typées ; le moteur et le démarreur nomment la leur")
    void lesReservesDuSchemaHuit() {
        Definition definition = assertDoesNotThrow(() -> read(auSchemaHuit()));
        EnergySpec spec = EnergySpec.of(definition.root());
        assertEquals(List.of("gazole", "citerne", "battery"),
                spec.stores().stream().map(EnergySpec.Store::name).toList());
        assertEquals(0, spec.fuelStore());
        assertEquals(2, spec.batteryStore(), "la batterie d'energy.battery vient après les réserves");
        assertEquals("axion:diesel", spec.stores().get(0).carrier());
        assertEquals(5f, spec.stores().get(1).maxFillRate());

        JsonObject propreAuDemarreur = auSchemaHuit();
        at(propreAuDemarreur, "energy").remove("battery");
        at(propreAuDemarreur, "energy", "stores", "1").remove("max_fill_rate");
        at(propreAuDemarreur, "powertrain", "engine", "starter").addProperty("store", "citerne");
        at(propreAuDemarreur, "powertrain", "engine", "starter").addProperty("draw", 0.1);
        EnergySpec autre = EnergySpec.of(assertDoesNotThrow(() -> read(propreAuDemarreur)).root());
        assertEquals(1, autre.batteryStore(), "le démarreur tire la réserve qu'il nomme");

        JsonObject citerne = auSchemaHuit();
        citerne.remove("powertrain");
        at(citerne, "energy").remove("battery");
        citerne.remove("procedural");
        citerne.remove("seats");
        citerne.remove("variables");
        assertDoesNotThrow(() -> read(citerne), "une réserve sans moteur : une remorque citerne");
    }

    @Test
    @DisplayName("ADR-182 D1 : les refus des réserves, chacun à son chemin")
    void lesRefusDesReserves() {
        JsonObject deux = auSchemaHuit();
        at(deux, "energy").add("fuel", JsonParser.parseString("{\"capacity\": 4, \"consumption\": [[0, 1]]}"));
        assertEquals("$.energy.fuel", refuse(deux));

        JsonObject sansReserves = avecReservoir();
        sansReserves.addProperty("schema", 8);
        at(sansReserves, "powertrain", "engine").add("fuel",
                JsonParser.parseString("{\"store\": \"gazole\", \"consumption\": [[0, 1]]}"));
        assertEquals("$.powertrain.engine.fuel", assertThrows(DefinitionException.class, () -> read(sansReserves))
                .path().replace(".store", ""));

        JsonObject inconnue = auSchemaHuit();
        at(inconnue, "powertrain", "engine", "fuel").addProperty("store", "essence");
        assertEquals("$.powertrain.engine.fuel.store", refuse(inconnue));

        JsonObject deuxSources = auSchemaHuit();
        at(deuxSources, "powertrain", "engine", "starter").addProperty("store", "citerne");
        assertEquals("$.powertrain.engine.starter.store", refuse(deuxSources), "la batterie ou une réserve");

        JsonObject partagee = auSchemaHuit();
        at(partagee, "energy").remove("battery");
        at(partagee, "powertrain", "engine", "starter").addProperty("store", "gazole");
        assertEquals("$.powertrain.engine.starter.store", refuse(partagee));

        JsonObject tirageSansReserve = auSchemaHuit();
        at(tirageSansReserve, "powertrain", "engine", "starter").addProperty("draw", 1);
        assertEquals("$.powertrain.engine.starter", refuse(tirageSansReserve));

        JsonObject trop = auSchemaHuit();
        for (String nom : new String[] {"c", "d"}) {
            at(trop, "energy").getAsJsonArray("stores")
                    .add(JsonParser.parseString("{\"name\": \"" + nom + "\", \"capacity\": 1}"));
        }
        assertEquals("$.energy.stores", refuse(trop), "quatre réserves et la batterie");

        JsonObject batterie = auSchemaHuit();
        at(batterie, "energy", "stores", "1").addProperty("name", "battery");
        assertEquals("$.energy.stores[1].name", refuse(batterie));

        JsonObject sansMasse = auSchemaHuit();
        at(sansMasse, "physics").remove("mass");
        assertEquals("$.energy.stores[0].unit_mass", refuse(sansMasse));

        JsonObject sansRoues = auSchemaHuit();
        sansRoues.remove("wheels");
        assertThrows(DefinitionException.class, () -> read(sansRoues));

        JsonObject sept = auSchemaHuit();
        sept.addProperty("schema", 7);
        assertThrows(DefinitionException.class, () -> read(sept), "les réserves n'existent qu'au schéma 8");
    }

    @Test
    @DisplayName("ADR-182 D2, D5, D6 : refuel typé, sources et migrations des réserves au schéma 8")
    void leRemplissageEtLesSourcesDuSchemaHuit() {
        String action = "[{\"node\": \"siege_conducteur\", \"action\": \"actions\", \"actions\": [{\"refuel\": %s}]}]";
        java.util.function.Function<String, JsonObject> avec = refuel -> {
            JsonObject root = auSchemaHuit();
            root.add("interaction", JsonParser.parseString(String.format(action, refuel)));
            return root;
        };
        assertDoesNotThrow(() -> read(avec.apply("{\"amount\": 5, \"carrier\": \"axion:diesel\"}")));
        assertDoesNotThrow(() -> read(avec.apply("{\"amount\": 5, \"store\": \"citerne\"}")));
        assertEquals("$.interaction[0].actions[0].refuel", refuse(avec.apply("{\"litres\": 5}")),
                "des litres sans type, quand le réservoir est typé");
        assertEquals("$.interaction[0].actions[0].refuel.carrier",
                refuse(avec.apply("{\"amount\": 5, \"carrier\": \"axion:petrol\", \"store\": \"gazole\"}")));
        assertEquals("$.interaction[0].actions[0].refuel", refuse(avec.apply("{\"amount\": 5, \"litres\": 5}")));
        JsonObject toutesTypees = avec.apply("{\"amount\": 5, \"carrier\": \"axion:petrol\"}");
        at(toutesTypees, "energy", "stores", "1").addProperty("carrier", "axion:water");
        at(toutesTypees, "energy").remove("battery");
        assertEquals("$.interaction[0].actions[0].refuel", refuse(toutesTypees), "aucune réserve ne l'accepte");

        String piste = "{\"node\": \"roue_avant_gauche\", \"channel\": \"rotation\", \"axis\": \"x\", \"source\": \"%s\"}";
        for (String source : new String[] {"energy.gazole.ratio", "energy.citerne.amount", "energy.battery"}) {
            JsonObject bon = auSchemaHuit();
            bon.getAsJsonArray("procedural").add(JsonParser.parseString(String.format(piste, source)));
            assertDoesNotThrow(() -> read(bon), source);
        }
        for (String source : new String[] {"energy.essence.ratio", "energy.gazole.capacity"}) {
            JsonObject mauvais = auSchemaHuit();
            mauvais.getAsJsonArray("procedural").add(JsonParser.parseString(String.format(piste, source)));
            assertTrue(assertThrows(DefinitionException.class, () -> read(mauvais)).path().startsWith("$.procedural"),
                    source);
        }
        JsonObject sept = avecReservoir();
        sept.getAsJsonArray("procedural").add(JsonParser.parseString(String.format(piste, "energy.fuel.ratio")));
        assertThrows(DefinitionException.class, () -> read(sept), "les sources par réserve n'existent qu'au schéma 8");

        JsonObject migre = auSchemaHuit();
        migre.addProperty("revision", 2);
        migre.add("migrations", JsonParser.parseString(
                "[{\"from\": 1, \"rename\": {\"stores\": {\"reservoir\": \"gazole\"}}}]"));
        assertEquals(java.util.Map.of("reservoir", "gazole"), Revisions.of(assertDoesNotThrow(() -> read(migre)).root())
                .migrations().get(0).of("stores"));
        JsonObject ancienne = avecReservoir();
        ancienne.addProperty("revision", 2);
        ancienne.add("migrations", migre.get("migrations"));
        assertThrows(DefinitionException.class, () -> read(ancienne), "le renommage des réserves est du schéma 8");
    }

    @Test
    @DisplayName("ADR-176 D3 : l'action refuel verse dans le réservoir de la definition, et n'existe pas sans lui")
    void l_actionRefuel() {
        JsonObject bon = avecReservoir();
        bon.add("interaction", JsonParser.parseString("[{\"node\": \"siege_conducteur\", \"action\": \"actions\","
                + " \"actions\": [{\"refuel\": {\"litres\": 5}}]}]"));
        assertDoesNotThrow(() -> read(bon));

        JsonObject sansReservoir = avecDemarreur();
        sansReservoir.add("interaction", bon.get("interaction"));
        assertEquals("$.interaction[0].actions[0].refuel",
                assertThrows(DefinitionException.class, () -> read(sansReservoir)).path(), "sans réservoir, rien à verser");

        JsonObject nul = avecReservoir();
        nul.add("interaction", JsonParser.parseString("[{\"node\": \"siege_conducteur\", \"action\": \"actions\","
                + " \"actions\": [{\"refuel\": {\"litres\": 0}}]}]"));
        assertThrows(DefinitionException.class, () -> read(nul), "des litres strictement positifs");
    }

    @Test
    @DisplayName("ADR-176 D4 : la source wheel.<n>.wear n'existe qu'au schéma 7 ; une roue inconnue est refusée")
    void laSourceDUsureDUneRoue() {
        String piste = "{\"node\": \"roue_avant_gauche\", \"channel\": \"rotation\", \"axis\": \"x\", \"source\": \"%s\"}";
        JsonObject bon = avecDemarreur();
        bon.getAsJsonArray("procedural").add(JsonParser.parseString(String.format(piste, "wheel.roue_avant_gauche.wear")));
        assertDoesNotThrow(() -> read(bon));

        JsonObject inconnue = avecDemarreur();
        inconnue.getAsJsonArray("procedural").add(JsonParser.parseString(String.format(piste, "wheel.roue_fantome.wear")));
        assertThrows(DefinitionException.class, () -> read(inconnue), "une roue que la definition n'a pas");

        JsonObject six = avecDemarreur();
        at(six, "powertrain", "engine").remove("starter");
        six.addProperty("schema", 6);
        six.getAsJsonArray("procedural").add(JsonParser.parseString(String.format(piste, "wheel.roue_avant_gauche.wear")));
        DefinitionException refus = assertThrows(DefinitionException.class, () -> read(six));
        assertTrue(refus.path().startsWith("$.procedural["), refus.path());
    }

    @Test
    @DisplayName("ADR-176 D5 : la source vehicle.wet n'existe qu'au schéma 7")
    void laSourceDuMouille() {
        String piste = "{\"node\": \"roue_avant_gauche\", \"channel\": \"rotation\", \"axis\": \"x\", \"source\": \"vehicle.wet\"}";
        JsonObject bon = avecDemarreur();
        bon.getAsJsonArray("procedural").add(JsonParser.parseString(piste));
        assertDoesNotThrow(() -> read(bon));

        JsonObject six = avecDemarreur();
        at(six, "powertrain", "engine").remove("starter");
        six.addProperty("schema", 6);
        six.getAsJsonArray("procedural").add(JsonParser.parseString(piste));
        DefinitionException refus = assertThrows(DefinitionException.class, () -> read(six));
        assertTrue(refus.path().startsWith("$.procedural["), refus.path());
    }

    @Test
    @DisplayName("ADR-176 D4 : l'action set_wear pose l'usure d'une roue de la definition, ou de toutes, de 0 à 1")
    void l_actionSetWear() {
        String action = "[{\"node\": \"siege_conducteur\", \"action\": \"actions\", \"actions\": [%s]}]";
        JsonObject bon = avecReservoir();
        bon.add("interaction", JsonParser.parseString(String.format(action,
                "{\"set_wear\": {\"wheel\": \"roue_avant_gauche\", \"value\": 0}}, {\"set_wear\": {\"value\": 0.5}}")));
        assertDoesNotThrow(() -> read(bon));

        JsonObject inconnue = avecReservoir();
        inconnue.add("interaction", JsonParser.parseString(String.format(action,
                "{\"set_wear\": {\"wheel\": \"roue_fantome\", \"value\": 0}}")));
        assertThrows(DefinitionException.class, () -> read(inconnue), "une roue que la definition n'a pas");

        JsonObject hors = avecReservoir();
        hors.add("interaction", JsonParser.parseString(String.format(action, "{\"set_wear\": {\"value\": 1.5}}")));
        assertThrows(DefinitionException.class, () -> read(hors), "une usure de 0 à 1");
    }

    @Test
    @DisplayName("ADR-204 D5 : au schéma 12, body.<champ> s'étend, body.<corps>.<champ> et joint.<n>.torque|broken"
            + " existent ; avant, refusés ; un corps inconnu est refusé")
    void lesSourcesDuCorpsEtDesJointsAuSchema12() {
        String piste = "{\"node\": \"body\", \"channel\": \"rotation\", \"axis\": \"x\", \"source\": \"%s\"}";
        List<String> nouvelles = List.of("body.vertical_speed", "body.altitude", "body.immersion", "body.chassis.pitch",
                "body.chassis.on_ground", "joint.hood_hinge.torque", "joint.hood_hinge.broken");
        for (int schema : new int[] {11, 12}) {
            JsonObject anciennes = grue();
            anciennes.addProperty("schema", schema);
            JsonArray pistes = new JsonArray();
            for (String source : List.of("body.pitch", "body.on_ground", "joint.hood_hinge.position")) {
                pistes.add(JsonParser.parseString(String.format(piste, source)));
            }
            anciennes.add("procedural", pistes);
            assertDoesNotThrow(() -> read(anciennes), "les sources de la V1.0, au schéma " + schema);
            for (String source : nouvelles) {
                JsonObject root = grue();
                root.addProperty("schema", schema);
                JsonArray une = new JsonArray();
                une.add(JsonParser.parseString(String.format(piste, source)));
                root.add("procedural", une);
                if (schema == 12) {
                    assertDoesNotThrow(() -> read(root), source + " au schéma 12");
                } else {
                    DefinitionException refus = assertThrows(DefinitionException.class, () -> read(root),
                            source + " au schéma 11");
                    assertTrue(refus.path().startsWith("$.procedural["), refus.path());
                }
            }
        }
        JsonObject inconnu = grue();
        inconnu.addProperty("schema", 12);
        JsonArray une = new JsonArray();
        une.add(JsonParser.parseString(String.format(piste, "body.grue.pitch")));
        inconnu.add("procedural", une);
        assertThrows(DefinitionException.class, () -> read(inconnu), "un corps que la definition n'a pas");
    }

    @Test
    @DisplayName("ADR-214 D1 : au schéma 15, env.* et body.airspeed|angle_of_attack|sideslip existent ; au 14, refusés")
    void lesSourcesDeLAirAuSchema15() {
        String piste = "{\"node\": \"body\", \"channel\": \"rotation\", \"axis\": \"x\", \"source\": \"%s\"}";
        for (String source : List.of("env.wind_x", "env.wind_y", "env.wind_z", "env.wind_speed", "env.air_density",
                "env.air_temperature", "body.airspeed", "body.angle_of_attack", "body.sideslip",
                "body.chassis.airspeed")) {
            for (int schema : new int[] {14, 15}) {
                JsonObject root = grue();
                root.addProperty("schema", schema);
                JsonArray une = new JsonArray();
                une.add(JsonParser.parseString(String.format(piste, source)));
                root.add("procedural", une);
                if (schema == 15) {
                    assertDoesNotThrow(() -> read(root), source + " au schéma 15");
                } else {
                    DefinitionException refus = assertThrows(DefinitionException.class, () -> read(root),
                            source + " au schéma 14");
                    assertTrue(refus.path().startsWith("$.procedural["), refus.path());
                }
            }
        }
        JsonObject inconnu = grue();
        inconnu.addProperty("schema", 15);
        JsonArray une = new JsonArray();
        une.add(JsonParser.parseString(String.format(piste, "env.humidity")));
        inconnu.add("procedural", une);
        assertThrows(DefinitionException.class, () -> read(inconnu), "un champ que env n'a pas");
    }

    /** Une definition minimale à deux corps et une charnière, sans schéma posé. */
    private static JsonObject grue() {
        return JsonParser.parseString("{\"schema\": 1, \"asset\": \"mymod:models/pickup.glb\", \"kind\": \"articulated\","
                + " \"bodies\": [{\"name\": \"chassis\", \"root_node\": \"body\"}],"
                + " \"joints\": [{\"name\": \"hood_hinge\", \"type\": \"revolute\", \"a\": \"chassis\","
                + " \"b_node\": \"hood\", \"axis\": [1, 0, 0]}]}").getAsJsonObject();
    }
}
