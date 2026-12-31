package dev.axion.definition;

import dev.axion.definition.SchemaNode.Any;
import dev.axion.definition.SchemaNode.Arr;
import dev.axion.definition.SchemaNode.Bool;
import dev.axion.definition.SchemaNode.Dict;
import dev.axion.definition.SchemaNode.Field;
import dev.axion.definition.SchemaNode.Nullable;
import dev.axion.definition.SchemaNode.Num;
import dev.axion.definition.SchemaNode.Obj;
import dev.axion.definition.SchemaNode.Text;
import dev.axion.definition.SchemaNode.TextRule;
import dev.axion.physics.CollisionFilter;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Les schémas de definition 1 (PARTIE 23.4, lu selon l'ADR-109) et 2 (ADR-151 D3).
 *
 * <p>Chaque liste fermée, plage et plafond vient d'un passage du cahier des
 * charges, cité à côté. Un champ sans contrainte écrite n'est vérifié que par
 * son type. Le schéma 2 est le schéma 1 et les réglages des joints de C-34, la masse
 * d'un corps et les collisions internes d'une assembly ; une definition {@code schema: 1}
 * reste lue comme avant.
 */
final class SchemaOne {

    /** Étapes de dommage, DM-11 : clés de {@code collider_variants} et {@code on_part_stage}. */
    static final Set<String> STAGES =
            ordered("INTACT", "SCRATCHED", "DAMAGED", "HEAVY", "DESTROYED", "DETACHED");

    /**
     * Source procédurale de l'ANNEXE A.4.
     *
     * @param prefix famille, par exemple {@code wheel}
     * @param named la famille désigne un élément nommé : {@code wheel.<n>.spin_angle}
     * @param category catégorie du nom désigné, ou {@code null} s'il n'est pas
     *     vérifiable à la lecture (attache runtime, variable)
     * @param fields champs admis ; vide pour {@code var.<n>}, dont le nom est tout
     * @param since le premier schéma qui la connaît (R-2410)
         * @param lateFields ceux de {@code fields} ajoutés à une famille ancienne, et le premier schéma qui connaît chacun :
     *     les schémas publiés avant lui ne changent pas (R-2410)
     */
    record SourceFamily(String prefix, boolean named, NameCategory category, Set<String> fields, int since,
            Map<String, Integer> lateFields) {

        SourceFamily(String prefix, boolean named, NameCategory category, Set<String> fields) {
            this(prefix, named, category, fields, 1, Map.of());
        }

        SourceFamily(String prefix, boolean named, NameCategory category, Set<String> fields, int since) {
            this(prefix, named, category, fields, since, Map.of());
        }

        /** {@return cette famille, connue à partir de ce schéma} */
        SourceFamily since(int version) {
            return new SourceFamily(prefix, named, category, fields, version, lateFields);
        }

        /** {@return cette famille, dont ces champs ne sont connus qu'au schéma 7} */
        SourceFamily late(String... names) {
            return added(7, names);
        }

        /** {@return cette famille, dont ces champs ne sont connus qu'à partir du schéma {@code version}} */
        SourceFamily added(int version, String... names) {
            Map<String, Integer> late = new LinkedHashMap<>(lateFields);
            for (String name : names) {
                late.put(name, version);
            }
            return new SourceFamily(prefix, named, category, fields, since, Map.copyOf(late));
        }

        /** {@return les champs que le schéma {@code version} connaît} */
        Set<String> fieldsAt(int version) {
            if (lateFields.isEmpty()) {
                return fields;
            }
            Set<String> known = new java.util.LinkedHashSet<>(fields);
            known.removeIf(field -> lateFields.getOrDefault(field, 0) > version);
            return known;
        }
    }

    /**
     * ANNEXE A.4, liste fermée (R-1450), en V1.1 : la V1.0 et les sources du monde (ADR-163 D1, amendement A9 du
     * registre 38.9, R-2410).
     */
    static final List<SourceFamily> SOURCES = List.of(
            // ADR-208 D3 : au schéma 14, le tangage, le roulis et le lacet que le conducteur commande.
            fixed("vehicle", "speed", "forward_speed", "throttle", "brake", "steer", "handbrake", "wet", "pitch", "roll",
                    "yaw", "held").late("wet").added(DefinitionRegistry.SCHEMA_FOURTEEN, "pitch", "roll", "yaw")
                    // ADR-240 D10 : au schéma 19, 1 tant que le serveur retient l'assembly devant un terrain pas prêt.
                    .added(DefinitionRegistry.SCHEMA_NINETEEN, "held"),
            // ADR-214 D6 : au schéma 18, la température du moteur (K).
            fixed("engine", "rpm", "load", "running", "temperature").added(DefinitionRegistry.SCHEMA_EIGHTEEN,
                    "temperature"),
            // ADR-176 D3 : au schéma 7, le réservoir et la batterie d'un véhicule.
            fixed("energy", "fuel", "fuel_ratio", "battery").since(7),
            // ADR-182 D5 : au schéma 8, le contenu d'une réserve nommée, et le régime et la puissance d'un moteur.
            named("energy", NameCategory.STORE, "amount", "ratio").since(8),
            named("motor", NameCategory.MOTOR, "rpm", "power").since(8),
            // ADR-204 D5 : au schéma 12, la poussée et le niveau d'un propulseur nommé.
            // ADR-213 D7 : au schéma 18, la part immergée de son disque.
            // ADR-214 D6, D9 : au schéma 18, la température (K) et le nombre d'entités avalées au dernier tick.
            // ADR-223 D5 : au schéma 18, le pas collectif avec son signe et l'inclinaison (rad) du disque d'un rotor.
            // A412 : au schéma 22, le régime de l'arbre qui le mène (tr/min).
            named("thruster", NameCategory.THRUSTER, "thrust", "ratio", "immersion", "temperature", "ingested",
                    "collective", "tilt_pitch", "tilt_roll", "rpm")
                    .since(12).added(DefinitionRegistry.SCHEMA_EIGHTEEN, "immersion", "temperature", "ingested",
                            "collective", "tilt_pitch", "tilt_roll")
                    .added(DefinitionRegistry.SCHEMA_TWENTY_TWO, "rpm"),
            // ADR-217 D7 : au schéma 17, la masse et le niveau d'une charge portée nommée.
            named("load", NameCategory.LOAD, "mass", "level").since(DefinitionRegistry.SCHEMA_SEVENTEEN),
            // ADR-213 D7 : au schéma 18, le niveau d'un ballast nommé, de 0 à 1.
            named("ballast", NameCategory.BALLAST, "level").since(DefinitionRegistry.SCHEMA_EIGHTEEN),
            // ADR-214 D4 : au schéma 18, le braquage (rad), l'incidence (rad), la portance (N) et le décrochage (0 ou 1)
            // d'une surface portante nommée.
            named("surface", NameCategory.SURFACE, "deflection", "alpha", "lift", "stalled")
                    .since(DefinitionRegistry.SCHEMA_EIGHTEEN),
            // ADR-214 D7 : au schéma 18, la température du gaz (K) et la poussée (N) d'une enveloppe nommée.
            named("envelope", NameCategory.ENVELOPE, "temperature", "lift").since(DefinitionRegistry.SCHEMA_EIGHTEEN),
            fixed("transmission", "gear", "shifting"),
            named("wheel", NameCategory.WHEEL, "spin_angle", "steer_angle", "compression",
                    "slip_long", "slip_lat", "on_ground", "damage", "wear", "retraction").late("wear")
                    // CAP-100 : au schéma 18, la position d'une roue escamotable, 0 sortie, 1 rangée.
                    .added(DefinitionRegistry.SCHEMA_EIGHTEEN, "retraction"),
            // ADR-204 D5 : au schéma 12, la vitesse verticale, l'altitude et la part immergée du corps racine ; et les
            // mêmes champs pour un corps nommé de bodies.
            // ADR-214 D1 : au schéma 15, la vitesse relative à l'air, l'incidence et le dérapage d'un corps.
            // ADR-213 D7 : au schéma 18, la hauteur de fluide au-dessus de l'origine du corps et la masse volumique du fluide.
            fixed("body", "linear_speed", "angular_speed", "pitch", "roll", "yaw",
                    "on_ground", "in_fluid", "vertical_speed", "altitude", "immersion", "airspeed", "angle_of_attack",
                    "sideslip", "depth", "fluid_density")
                    .added(12, "vertical_speed", "altitude", "immersion")
                    .added(DefinitionRegistry.SCHEMA_FIFTEEN, "airspeed", "angle_of_attack", "sideslip")
                    .added(DefinitionRegistry.SCHEMA_EIGHTEEN, "depth", "fluid_density"),
            named("body", NameCategory.BODY, "linear_speed", "angular_speed", "pitch", "roll", "yaw",
                    "on_ground", "in_fluid", "vertical_speed", "altitude", "immersion", "airspeed", "angle_of_attack",
                    "sideslip", "depth", "fluid_density").since(12)
                    .added(DefinitionRegistry.SCHEMA_FIFTEEN, "airspeed", "angle_of_attack", "sideslip")
                    .added(DefinitionRegistry.SCHEMA_EIGHTEEN, "depth", "fluid_density"),
            // ADR-219 D9 : au schéma 18, l'appui (0 ou 1) et la phase (0 à 1) de chaque patte nommée, l'allure tenue (son rang,
            // -1 aucune) et la vitesse au sol d'un marcheur (m/s).
            named("leg", NameCategory.LEG, "on_ground", "phase").since(DefinitionRegistry.SCHEMA_EIGHTEEN),
            fixed("legs", "gait", "speed").since(DefinitionRegistry.SCHEMA_EIGHTEEN),
            // ADR-215 D7 : au schéma 16, l'équilibre d'un deux-roues : tombé (0 ou 1) et l'inclinaison de consigne (rad).
            fixed("balance", "fallen", "lean_target").since(DefinitionRegistry.SCHEMA_SIXTEEN),
            // ADR-218 D10 : au schéma 17, un véhicule sur rails : sa voie tient-elle (0 ou 1), et chaque bogie nommé — sa
            // vitesse le long de la voie (m/s), son parcours (blocs), la pente et la courbure sous lui, déraillé (0 ou 1), le
            // genre de la section en marche sous lui (0 aucune, 1 chaîne, 2 frein, 3 gare, 4 lanceur ; tranche 3).
            fixed("rail", "on_track").since(DefinitionRegistry.SCHEMA_SEVENTEEN),
            named("bogie", NameCategory.BOGIE, "speed", "travel", "grade", "curvature", "derailed", "section")
                    .since(DefinitionRegistry.SCHEMA_SEVENTEEN),
            // ADR-217 D6 : au schéma 18, une chenille nommée — la vitesse de sa bande (m/s), le chemin parcouru (m), le
            // contact avec le sol (0 ou 1), les glissements longitudinal et latéral, la charge portée (N) — et la
            // compression d'un galet, désigné par son node, en fraction de son débattement.
            named("track", NameCategory.TRACK, "speed", "travel", "on_ground", "slip", "slip_lateral", "load")
                    .since(DefinitionRegistry.SCHEMA_EIGHTEEN),
            named("road_wheel", NameCategory.NODE, "compression").since(DefinitionRegistry.SCHEMA_EIGHTEEN),
            // ADR-214 D1 : au schéma 15, le vent, la densité et la température de l'air au corps racine.
            fixed("env", "wind_x", "wind_y", "wind_z", "wind_speed", "air_density", "air_temperature")
                    .since(DefinitionRegistry.SCHEMA_FIFTEEN),
            named("part", NameCategory.PART, "health", "integrity", "stage", "absorbed",
                    "jammed", "revealed"),
            named("region", NameCategory.REGION, "mean_disp", "max_disp", "max_strain",
                    "energy", "version"),
            named("deform", NameCategory.PART, "mean_disp", "max_disp", "max_strain"),
            named("link", NameCategory.LINK, "integrity", "broken"),
            fixed("structure", "connected_parts_ratio"),
            named("wear", NameCategory.PART, "scratch", "soil", "burn", "rust"),
            // ADR-204 D5 : au schéma 12, le couple qu'un joint transmet et sa rupture.
            // ADR-216 D4 : au schéma 18, la consigne qu'applique un moteur commandé.
            named("joint", NameCategory.JOINT, "position", "velocity", "force", "jammed", "torque", "broken", "command")
                    .added(12, "torque", "broken").added(DefinitionRegistry.SCHEMA_EIGHTEEN, "command"),
            // ADR-216 D5 : au schéma 18, la vitesse commandée d'une surface mobile (blocs/s, signée) et la distance qu'elle
            // a parcourue (blocs, signée), pour une piste qui fait défiler des marches.
            named("surface", NameCategory.MOVING_SURFACE, "speed", "travel").since(DefinitionRegistry.SCHEMA_EIGHTEEN),
            named("socket", NameCategory.SOCKET, "misalignment"),
            named("attach", null, "length", "tension", "attached"),
            // ADR-208 D4 : au schéma 14, le regard d'un siège qui le demande, en radians dans son repère.
            named("seat", NameCategory.SEAT, "occupied", "look_yaw", "look_pitch")
                    .added(DefinitionRegistry.SCHEMA_FOURTEEN, "look_yaw", "look_pitch"),
            // ADR-174 D5 : au schéma 7, ce que compte un capteur déclaré.
            named("sensor", NameCategory.SENSOR, "count").since(7),
            // ADR-208 D1 : au schéma 14, la position d'un axe de siège, input.<nom>.
            named("input", NameCategory.AXIS).since(14),
            named("particles", NameCategory.PARTICLES, "max_stretch", "torn_ratio"),
            fixed("time", "seconds"),
            fixed("world", "time", "sky_light", "rain"),
            new SourceFamily("var", true, null, Set.of()));

    /** ADR-170 D3 : les vues au plus, et les jauges et widgets d'un tableau de bord. */
    static final int MAX_CAMERAS = 16;
    static final int MAX_GAUGES = 32;
    static final int MAX_WIDGETS = 16;

    /** ADR-208 D1 : les axes d'un siège au plus, et les crans d'un axe. */
    static final int MAX_AXES = 16;
    static final int MAX_DETENTS = 16;

    /** Les poses qu'un occupant peut prendre, au plus (ADR-209 D4). */
    static final int MAX_POSES = 8;

    /** ADR-170 D4 : les ancres d'une jauge sur l'écran. */
    static final Set<String> ANCHORS = ordered("top_left", "top", "top_right", "left", "center", "right",
            "bottom_left", "bottom", "bottom_right");

    /** Racine du schéma 1. */
    static final SchemaNode ROOT = root(1);

    /** Racine du schéma 2 (ADR-151 D3). */
    static final SchemaNode ROOT_TWO = root(2);

    /** Racine du schéma 3 (ADR-163 D2) : le schéma 2, les variables et ce qui les écrit. */
    static final SchemaNode ROOT_THREE = root(3);

    /** Racine du schéma 4 (ADR-167) : le schéma 3, et le réglage des paramètres d'une instance. */
    static final SchemaNode ROOT_FOUR = root(4);

    /** Racine du schéma 5 (ADR-170) : le schéma 4, les vues du véhicule et son tableau de bord. */
    static final SchemaNode ROOT_FIVE = root(5);

    /** Racine du schéma 6 (ADR-171) : le schéma 5, et les sockets d'attache en objets. */
    static final SchemaNode ROOT_SIX = root(6);

    /** Racine du schéma 7 (ADR-174) : le schéma 6, et la liste ordonnée des actions d'une interaction. */
    static final SchemaNode ROOT_SEVEN = root(7);

    /** Racine du schéma 8 (ADR-182) : le schéma 7 et les réserves d'énergie typées. */
    static final SchemaNode ROOT_EIGHT = root(8);

    /** Racine du schéma 9 (ADR-188) : le schéma 8 et les couplages entre joints. */
    static final SchemaNode ROOT_NINE = root(9);

    /** Le schéma 10 (ADR-190 D4) : les sections d'extension des pièces. */
    static final SchemaNode ROOT_TEN = root(10);

    /** Le schéma 11 (ADR-192 D3) : les nodes de détail et d'intérieur que le rendu peut masquer. */
    static final SchemaNode ROOT_ELEVEN = root(11);

    /**
     * Le schéma 12 (ADR-204) : le 11, {@code kind} qui fait le véhicule ({@code VehicleSpec}, D1) et les propulseurs
     * ({@code propulsion}, D2) ; les tranches suivantes d'ADR-204 lui ajoutent leurs clés.
     */
    static final SchemaNode ROOT_TWELVE = root(12);

    /** Le schéma 13 (ADR-206) : le 12 et la section {@code item}, l'objet d'un véhicule. */
    static final SchemaNode ROOT_THIRTEEN = root(13);

    /** Le schéma 14 (ADR-208) : le 13 et les axes de pilotage d'un siège. */
    static final SchemaNode ROOT_FOURTEEN = root(14);

    /** Le schéma 15 : le 14, l'assiette d'une vue (ADR-209), l'air (ADR-214) et les moteurs commandés (ADR-216). */
    static final SchemaNode ROOT_FIFTEEN = root(15);

    /** Le schéma 16 (ADR-209 D4, ADR-211, ADR-215) : le 15, les poses, la catégorie, la vitesse, les deux-roues. */
    static final SchemaNode ROOT_SIXTEEN = root(16);

    /**
     * Le schéma 17 (ADR-217, ADR-218, ADR-219 D1) : le 16, les charges portées, les chenilles, les véhicules sur rails et
     * les pattes d'un marcheur, {@code vehicle.legs}.
     */
    static final SchemaNode ROOT_SEVENTEEN = root(17);

    /**
     * Le schéma 18 (ADR-213, ADR-214 D4, ADR-216) : le 17, l'eau ({@code water}), l'échelle de gravité, et les surfaces
     * portantes à incidence, nommées, avec leur profil et leur gouverne ; les sources {@code surface.*} ; les surfaces
     * mobiles, {@code moving_surfaces}, leurs sources {@code surface.<nom>.speed} et {@code .travel}, et
     * {@code joint.<nom>.command} (ADR-216, tranche 3).
     */
    static final SchemaNode ROOT_EIGHTEEN = root(18);

    /** Le schéma 19 : le dommage (ADR-236) — la santé, les seuils et les étapes d'une part, ce que le dommage fait aux entités. */
    static final SchemaNode ROOT_NINETEEN = root(19);

    /**
     * Le schéma 20 (ADR-241) : le 19, l'état de départ ({@code initial_state}) et le renommage des parts et des régions
     * ({@code rename.parts}, {@code rename.regions}).
     */
    static final SchemaNode ROOT_TWENTY = root(20);

    /**
     * Le schéma 21 (ADR-242) : le 19, le 20, et ce que la tôle emporte — {@code deformation.follow} : les nodes qui suivent la
     * déformation de leur pièce, ce que leur déplacement change à la conduite, la traînée ; {@code drives_joint} y est
     * exécuté (R-932).
     */
    static final SchemaNode ROOT_TWENTY_ONE = root(21);

    /**
     * Le schéma 22 (ADR-246) : le 19, le 20, le 21, et le format des morph targets jugé : une cible nommée, une statistique du
     * champ qui la pilote, une courbe de poids.
     */
    static final SchemaNode ROOT_TWENTY_TWO = root(22);


    private SchemaOne() {}

    /**
     * {@return la racine du schéma {@code version}}
     *
     * @param version de 1 à 21, ou 22
     */
    static SchemaNode rootOf(int version) {
        return switch (version) {
            case 22 -> ROOT_TWENTY_TWO;
            case 21 -> ROOT_TWENTY_ONE;
            case 20 -> ROOT_TWENTY;
            case 19 -> ROOT_NINETEEN;
            case 18 -> ROOT_EIGHTEEN;
            case 17 -> ROOT_SEVENTEEN;
            case 16 -> ROOT_SIXTEEN;
            case 15 -> ROOT_FIFTEEN;
            case 14 -> ROOT_FOURTEEN;
            case 13 -> ROOT_THIRTEEN;
            case 12 -> ROOT_TWELVE;
            case 11 -> ROOT_ELEVEN;
            case 10 -> ROOT_TEN;
            case 9 -> ROOT_NINE;
            case 8 -> ROOT_EIGHT;
            case 7 -> ROOT_SEVEN;
            case 6 -> ROOT_SIX;
            case 5 -> ROOT_FIVE;
            case 4 -> ROOT_FOUR;
            case 3 -> ROOT_THREE;
            case 2 -> ROOT_TWO;
            default -> ROOT;
        };
    }

    private static SchemaNode root(int version) {
        ObjBuilder root = obj()
                // Vérifiés avant le parcours, avec leurs codes propres (R-1780).
                .req("schema", any())
                .req("asset", any())
                .req("kind", any())
                .opt("physics", physics(version))
                // R-190 : 64 bodies, 128 joints, 64 parts, 16 sièges, 8 ensembles
                // de particules par assembly. C-22 : 256 liaisons, 128 animations.
                .opt("bodies", cap(body(version), 64))
                .opt("joints", cap(version >= 2 ? jointTwo(version) : joint(), 128))
                // R-1052 : de 1 à 32 roues.
                .opt("wheels", new Arr(wheel(version), 1, 32, false))
                .opt("powertrain", powertrain(version))
                .opt("steering", steering())
                .opt("brakes", brakes())
                .opt("aero", aero(version))
                .opt("parts", cap(part(version), 64))
                .opt("structural_links", cap(link(), 256))
                .opt("damage_zones", list(zone()))
                .opt("deformation", deformation(version))
                .opt("wear", obj().opt("profile", id()).build())
                .opt("particles", cap(particles(), 8))
                .opt("seats", cap(seat(version), 16))
                .opt("sockets", list(declares(NameCategory.SOCKET)))
                .opt("procedural", list(procedural(version)))
                .opt("animations",
                        new Dict(new TextRule.Declares(NameCategory.ANIMATION), animation(version), 128))
                .opt("on_part_stage", new Dict(new TextRule.Refers(NameCategory.PART),
                        new Dict(new TextRule.OneOf(STAGES),
                                version >= DefinitionRegistry.SCHEMA_NINETEEN ? stageActions(version) : actions(version),
                                Integer.MAX_VALUE),
                        Integer.MAX_VALUE))
                .opt("on_detach",
                        new Dict(new TextRule.Refers(NameCategory.PART), actions(version), Integer.MAX_VALUE))
                .opt("render", render(version))
                .opt("interaction", list(interaction(version)))
                .opt("repair_rule", id())
                .opt("custom", new Dict(new TextRule.Free(), any(), Integer.MAX_VALUE));
        if (version >= 9) {
            // ADR-188 D6 : l'échelle de la géométrie de la definition ; ce qu'elle change se lit dans DefinitionScale.
            root.opt("scale", new Num(DefinitionScale.MIN, DefinitionScale.MAX, false, false));
            // ADR-188 D4 : jusqu'à 16 couplages, chacun entre deux joints déclarés ; leurs types et leur rapport se jugent
            // ensemble (Couplings.check).
            root.opt("couplings", cap(obj()
                    .req("name", declares(NameCategory.COUPLING))
                    .req("type", oneOf("gear", "rack"))
                    .req("joints", new Arr(refers(NameCategory.JOINT), 2, 2, true))
                    .req("ratio", number())
                    .build(), Couplings.MAX));
        }
        if (version >= DefinitionRegistry.SCHEMA_SIXTEEN) {
            // ADR-211 D2 : le type et le sous-type de l'assembly, des mots sans sens pour le moteur ; le fichier de
            // l'administrateur y cherche la vitesse maximale (D3).
            root.opt("category", obj()
                    .req("type", new Text(new TextRule.Word()))
                    .opt("subtype", new Text(new TextRule.Word()))
                    .build());
        }
        if (version >= DefinitionRegistry.SCHEMA_SEVENTEEN) {
            // ADR-217 D7 : seize charges portées au plus, chacune sur un node ; ses côtés et la réplication de la variable
            // qui donne son niveau se jugent avec la definition (Loads.check).
            root.opt("loads", cap(obj()
                    .req("name", declares(NameCategory.LOAD))
                    .req("node", refers(NameCategory.NODE))
                    .req("max_mass", new Num(0, Loads.MAX_MASS, true, false))
                    .req("size", vec3())
                    .opt("shift", vec3())
                    .opt("command", obj()
                            .req("source", new Text(new TextRule.Source(version)))
                            .opt("scale", number())
                            .opt("offset", number())
                            .build())
                    .build(), Loads.MAX));
        }
        if (version >= DefinitionRegistry.SCHEMA_TWENTY) {
            // ADR-241 D9, CAP-129 : la santé de certaines parts et des impacts déjà reçus, donnés une fois à la naissance.
            root.opt("initial_state", obj()
                    .opt("parts", new Dict(new TextRule.Refers(NameCategory.PART), fraction(), Integer.MAX_VALUE))
                    .opt("impacts", new Arr(obj()
                            .req("point", vec3())
                            .req("normal", vec3())
                            .req("energy", new Num(0, InitialState.MAX_ENERGY, true, false))
                            .build(), 1, InitialState.MAX_IMPACTS, false))
                    .build());
        }
        if (version >= DefinitionRegistry.SCHEMA_NINETEEN) {
            // ADR-236 D12, CAP-21, CAP-39 : ce que le dommage fait aux entités, aux occupants et aux paramètres.
            root.opt("damage", obj()
                    .opt("entities", entityDamage())
                    .opt("occupants", occupantDamage())
                    .opt("parameters", new Dict(new TextRule.Refers(NameCategory.PART),
                            new Dict(new TextRule.Free(),
                                    new Dict(new TextRule.OneOf(STAGES),
                                            new Num(0, Damage.MAX_FACTOR, false, false), Integer.MAX_VALUE),
                                    Integer.MAX_VALUE),
                            Integer.MAX_VALUE))
                    .build());
        }
        if (version >= DefinitionRegistry.SCHEMA_EIGHTEEN) {
            // ADR-213 D2 : 64 flotteurs au plus, chacun une boîte à un node, de volume celui de sa boîte ou déclaré ; la
            // traînée dans l'eau par axe du corps, son amortissement. Les côtés d'un flotteur se jugent avec la
            // definition (Water.check).
            SchemaNode drag = new Num(0, Water.MAX_DRAG, false, false);
            root.opt("water", obj()
                    .opt("floats", new Arr(obj()
                            .req("node", refers(NameCategory.NODE))
                            .req("size", vec3())
                            .opt("volume", new Num(0, Water.MAX_FLOAT_VOLUME, true, false))
                            .build(), 1, Water.MAX_FLOATS, false))
                    .opt("drag", obj()
                            .req("side", drag)
                            .req("vertical", drag)
                            .req("forward", drag)
                            .build())
                    .opt("damping", new Num(0, Water.MAX_DAMPING, false, false))
                    // ADR-213 D6 : seize ballasts au plus, chacun à un node ; la réplication de la variable qui commande
                    // son niveau se juge avec la definition (Ballasts.check).
                    .opt("ballasts", cap(obj()
                            .req("name", declares(NameCategory.BALLAST))
                            .req("node", refers(NameCategory.NODE))
                            .req("capacity", new Num(0, Ballasts.MAX_CAPACITY, true, false))
                            .req("rate", new Num(0, Ballasts.MAX_RATE, true, false))
                            .opt("size", vec3())
                            // Exigée (Ballasts.check) : le builder ne prend pas d'objet obligatoire en argument.
                            .opt("command", obj()
                                    .req("source", new Text(new TextRule.Source(version)))
                                    .opt("scale", number())
                                    .opt("offset", number())
                                    .build())
                            .build(), Ballasts.MAX))
                    .build());
            // ADR-214 D7 : seize enveloppes plus légères que l'air au plus, chacune à un node ; le choix entre gaz porteur
            // et air chaud, et ce que l'air chaud exige, se jugent avec la definition (Envelopes.check).
            SchemaNode positive = new Num(0, Envelopes.MAX_VALUE, true, false);
            root.opt("envelopes", cap(obj()
                    .req("name", declares(NameCategory.ENVELOPE))
                    .req("node", refers(NameCategory.NODE))
                    .req("volume", new Num(0, Envelopes.MAX_VOLUME, true, false))
                    .opt("gas_density", new Num(0, Envelopes.MAX_VALUE, false, false))
                    .opt("hot_air", obj()
                            .opt("command", new Text(new TextRule.Source(version)))
                            .opt("heat", positive)
                            .opt("cooling", positive)
                            .opt("max_temperature", positive)
                            .build())
                    .build(), Envelopes.MAX));
            // ADR-216 D5 : seize surfaces mobiles au plus, chacune sur un node ; sa vitesse en blocs par seconde au repère
            // du node pour une commande de 1, et l'angle des faces qui entraînent. La borne de la vitesse et la réplication
            // de la variable qui la commande se jugent avec la definition (MovingSurfaces.check).
            root.opt("moving_surfaces", cap(obj()
                    .req("name", declares(NameCategory.MOVING_SURFACE))
                    .req("node", refers(NameCategory.NODE))
                    .req("velocity", vec3())
                    .req("max_angle", new Num(0, Math.PI / 2, true, false))
                    // ADR-217 D5 : faux, les colliders de la surface ne tiennent pas le corps au sol (la bande d'une chenille).
                    .opt("ground_contact", bool())
                    .opt("command", obj()
                            .req("source", new Text(new TextRule.Source(version)))
                            .opt("scale", number())
                            .opt("offset", number())
                            .build())
                    .build(), MovingSurfaces.MAX));
        }
        if (version >= DefinitionRegistry.SCHEMA_TWELVE) {
            // ADR-204 D2 : seize propulseurs au plus ; ce que chaque entraînement admet, et ce qu'ils exigent du véhicule, se
            // jugent avec la definition entière (VehicleSpec.checkPropulsion).
            root.opt("propulsion", obj()
                    .req("thrusters", new Arr(thruster(version), 1, VehicleSpec.MAX_THRUSTERS, false))
                    .build());
        }
        if (version >= 3) {
            // ADR-163 D2 : 64 variables au plus, chacune par instance.
            root.opt("variables",
                    new Dict(new TextRule.Declares(NameCategory.VARIABLE), variable(version), Variables.MAX));
        }
        if (version >= DefinitionRegistry.SCHEMA_SEVENTEEN) {
            // ADR-218 D2, D6 : les voies d'un modèle, chaque point un node, et leurs sections commandées ; les aiguillages
            // au bout d'une voie. Qu'une section aille d'un point de sa voie à un autre, qu'un aiguillage soit au bout
            // d'une voie ouverte, un seul par bout, se juge avec la definition entière (ModelRails.check).
            root.opt("rail_tracks", new Arr(obj()
                    .req("name", declares(NameCategory.RAIL_TRACK))
                    .req("points", new Arr(refers(NameCategory.NODE), 2, ModelRails.MAX_POINTS, false))
                    .opt("closed", bool())
                    .opt("sections", new Arr(obj()
                            .req("name", declares(NameCategory.RAIL_SECTION))
                            .req("from", refers(NameCategory.NODE))
                            .req("to", refers(NameCategory.NODE))
                            .req("kind", oneOf(ModelRails.KINDS.toArray(String[]::new)))
                            .req("speed", new Num(0, ModelRails.MAX_SPEED, false, false))
                            .req("force", new Num(0, ModelRails.MAX_FORCE, true, false))
                            .opt("command", new Text(new TextRule.Source(version)))
                            .build(), 1, ModelRails.MAX_SECTIONS, true))
                    .build(), 1, ModelRails.MAX_TRACKS, true));
            root.opt("rail_switches", new Arr(obj()
                    .req("name", declares(NameCategory.RAIL_SWITCH))
                    .req("track", refers(NameCategory.RAIL_TRACK))
                    .req("end", oneOf("start", "end"))
                    .req("branches", new Arr(refers(NameCategory.RAIL_TRACK), 2, ModelRails.MAX_BRANCHES, false))
                    .opt("command", new Text(new TextRule.Source(version)))
                    .build(), 1, ModelRails.MAX_SWITCHES, true));
        }
        if (version >= 7) {
            // ADR-178 Q5 : une assembly qui ne porte pas ce qui se pose sur elle (une porte de hangar) ; la collision reste.
            root.opt("carry", bool());
            // ADR-176 D3 : l'énergie d'un véhicule, un réservoir et une batterie ; la cohérence (un réservoir déclare sa
            // consommation, une batterie exige un démarreur, la masse par litre exige physics.mass) se juge ensemble
            // (VehicleSpec.checkEnergy).
            ObjBuilder energy = obj()
                    .opt("fuel", obj()
                            .req("capacity", number())
                            .opt("unit_mass", number())
                            .opt("consumption", curve())
                            .build())
                    .opt("battery", obj()
                            .req("capacity", number())
                            .opt("starter_draw", number())
                            .opt("charge_rate", number())
                            .build());
            if (version >= 8) {
                // ADR-182 D1 : jusqu'à 4 réserves nommées et typées ; le moteur et le démarreur nomment la leur
                // (VehicleSpec.checkEnergy).
                ObjBuilder store = obj()
                        .req("name", declares(NameCategory.STORE))
                        .opt("carrier", id())
                        .req("capacity", number())
                        .opt("unit_mass", number())
                        .opt("max_fill_rate", positive());
                if (version >= DefinitionRegistry.SCHEMA_EIGHTEEN) {
                    // ADR-229, CAP-102 : la réserve se vide, par ce socket, dans l'assembly qui y est attachée.
                    store.opt("feed", obj()
                            .req("socket", refers(NameCategory.SOCKET))
                            .req("rate", new Num(0, EnergyFeeds.MAX_RATE, true, false))
                            .build());
                }
                energy.opt("stores", new Arr(store.build(), 1, EnergySpec.MAX_STORES, false));
            }
            root.opt("energy", energy.build());
            // ADR-175 D3 : la révision, ce qui mène une sauvegarde d'une révision à la suivante, et les identifiants que
            // la definition remplace ; la cohérence des révisions se juge ensemble (DefinitionChecker.checkRevisions).
            root.opt("revision", new Num(1, 1_000_000, false, true));
            root.opt("migrations", cap(obj()
                    .req("from", new Num(1, 1_000_000, false, true))
                    .opt("rename", renames(version))
                    .build(), Revisions.MAX_MIGRATIONS));
            root.opt("replaces", new Arr(id(), 1, Revisions.MAX_REPLACES, true));
            // ADR-174 D2 : les événements de contenu, et à qui chacun part.
            root.opt("events", new Dict(new TextRule.Declares(NameCategory.EVENT),
                    obj().opt("replicate", oneOf("all", "occupants", "none")).build(), ContentEvents.MAX));
            // ADR-174 D5 : les capteurs, un volume posé à un node ; la forme et sa taille se jugent ensemble
            // (DefinitionChecker.checkSensors).
            root.opt("sensors", cap(obj()
                    .req("name", declares(NameCategory.SENSOR))
                    .req("node", refers(NameCategory.NODE))
                    .opt("shape", oneOf("box", "sphere"))
                    .opt("size", new Arr(positive(), 3, 3, false))
                    .opt("radius", positive())
                    .opt("replicate", oneOf("all", "occupants", "none"))
                    .build(), Sensors.MAX));
        }
        if (version >= 4) {
            // ADR-167 D2 : la plage qu'un réglage peut donner à chaque paramètre, dans son unité. Le nom du paramètre et
            // la base que la plage doit contenir se vérifient avec la definition entière (Tuning.check).
            // ADR-167 D4 : une variable règle un paramètre ; le paramètre, la variable replicate: all, values ou scale
            // et les bornes se vérifient avec la definition entière (Tuning.check).
            root.opt("tuning", obj()
                    .opt("ranges", new Dict(new TextRule.Free(),
                            obj().opt("min", number()).opt("max", number()).build(), Integer.MAX_VALUE))
                    .opt("modifiers", new Dict(new TextRule.Free(), obj()
                            .req("parameter", text())
                            .req("operation", oneOf("add", "multiply_base", "multiply_total"))
                            .req("variable", refers(NameCategory.VARIABLE))
                            .opt("values", list(number()))
                            .opt("scale", number())
                            .build(), Tuning.MAX_DECLARED))
                    .build());
            // ADR-167 D9 : les contrôleurs du véhicule, enregistrés par des mods ; qu'ils existent se vérifie avec le
            // registre (DefinitionRegistry), qu'il y ait des roues avec la definition entière (Tuning.check).
            ObjBuilder vehicle = obj().opt("controllers", cap(id(), Tuning.MAX_CONTROLLERS));
            if (version >= DefinitionRegistry.SCHEMA_SIXTEEN) {
                // ADR-215 D1 : l'équilibre d'un deux-roues ; qu'il y ait des roues, et fall_angle au-delà de max_lean, se
                // jugent avec la definition entière (VehicleSpec.checkBalance). Aucune valeur par défaut avant la
                // calibration en jeu (tranche 3), sauf la béquille et le poids du pilote.
                vehicle.opt("balance", obj()
                        .req("max_lean", new Num(0, VehicleSpec.BALANCE_MAX_LEAN, true, false))
                        .req("fall_angle", new Num(0, Math.PI / 2, true, false))
                        .req("response", new Num(0, VehicleSpec.BALANCE_MAX_RESPONSE, true, false))
                        .req("damping", new Num(0, VehicleSpec.BALANCE_MAX_DAMPING, false, false))
                        .req("max_torque", new Num(0, VehicleSpec.BALANCE_MAX_TORQUE, false, false))
                        .req("rest_speed", new Num(0, VehicleSpec.BALANCE_MAX_REST_SPEED, false, false))
                        .opt("parked", oneOf("upright", "free"))
                        .opt("rider_pitch_torque", new Num(0, VehicleSpec.BALANCE_MAX_TORQUE, false, false))
                        .build());
            }
            if (version >= DefinitionRegistry.SCHEMA_SEVENTEEN) {
                // ADR-217 D1, D4 : huit chenilles au plus, chacune sur ses nodes, et leur direction ; qu'elles soient sur
                // un véhicule se juge avec la definition (Tracks.check). Le tracé et la bande dessinés viennent avec le
                // rendu (tranche 4).
                SchemaNode positive = new Num(0, Tracks.MAX_TORQUE, true, false);
                SchemaNode roller = obj()
                        .req("node", refers(NameCategory.NODE))
                        .req("radius", new Num(0, 16, true, false))
                        .build();
                // ADR-217 D6, tranche 4 (schéma 18) : ce que la bande dessinée lit — les rouleaux de retour, qui tournent
                // avec elle, et le node de la bande, dont la texture défile.
                boolean drawn = version >= DefinitionRegistry.SCHEMA_EIGHTEEN;
                SchemaNode idler = !drawn ? roller : obj()
                        .req("node", refers(NameCategory.NODE))
                        .req("radius", new Num(0, 16, true, false))
                        .opt("travel", new Num(0, Tracks.MAX_IDLER_TRAVEL, true, false))
                        .build();
                ObjBuilder trackEntry = obj()
                        .req("name", declares(NameCategory.TRACK))
                        // Obligatoires tous trois, jugés par Tracks.check : le générateur du builder n'écrit un
                        // objet ou une liste d'objets que facultatif.
                        .opt("sprocket", roller)
                        .opt("idler", idler)
                        .opt("road_wheels", new Arr(obj()
                                .req("node", refers(NameCategory.NODE))
                                .req("radius", new Num(0, 16, true, false))
                                .opt("suspension", obj()
                                        .opt("rest_length", number())
                                        .opt("max_travel", number())
                                        .opt("stiffness", number())
                                        .opt("damping_compression", number())
                                        .opt("damping_rebound", number())
                                        .opt("max_force", number())
                                        .opt("anti_roll", number())
                                        .build())
                                .build(), 2, Tracks.MAX_ROAD_WHEELS, false))
                        .req("inertia", positive)
                        .opt("tire", id())
                        .opt("samples_per_gap", new Num(0, Tracks.MAX_SAMPLES_PER_GAP, false, false))
                        .opt("driven", bool());
                if (drawn) {
                    // ADR-217 D6.2 (A305) : `band.link` et `band.pitch` posent des maillons en instances le long du tracé,
                    // `idler.travel` la course du tendeur qui garde la bande tendue, `link_distance` et `scroll_distance`
                    // les distances où les maillons laissent la place à la bande qui défile, puis à la bande fixe.
                    trackEntry.opt("return_rollers", new Arr(roller, 1, Tracks.MAX_RETURN_ROLLERS, false))
                            .opt("band", obj()
                                    .req("node", refers(NameCategory.NODE))
                                    .req("repeat", new Num(0, 64, true, false))
                                    .opt("axis", oneOf("u", "v"))
                                    .opt("reverse", bool())
                                    .opt("link", refers(NameCategory.NODE))
                                    .opt("pitch", new Num(0, Tracks.MAX_LINK_PITCH, true, false))
                                    .opt("link_distance", new Num(0, Tracks.MAX_LOD_DISTANCE, true, false))
                                    .opt("scroll_distance", new Num(0, Tracks.MAX_LOD_DISTANCE, true, false))
                                    .build());
                }
                vehicle.opt("tracks", obj()
                        .opt("steering", obj()
                                .req("mode", oneOf("differential", "clutch_brake"))
                                .req("max_torque", new Num(0, Tracks.MAX_TORQUE, false, false))
                                .opt("pivot", bool())
                                .opt("pivot_speed", new Num(0, 100, false, false))
                                .build())
                        .req("list", new Arr(trackEntry.build(), 1, Tracks.MAX, false))
                        .build());
                // ADR-218 D3, D5, D6 : les bogies d'un véhicule sur rails, et ce que les rails motorisés de Minecraft lui
                // font. La retenue n'a pas de défaut (Q1) ; le bout de voie suit la retenue ; la rupture, le rapport et le
                // boudin aussi. Qu'une retenue gravity n'ait pas de break_force se juge avec la definition entière
                // (VehicleSpec.checkRail).
                SchemaNode reach = new Num(-VehicleSpec.RAIL_MAX_REACH, VehicleSpec.RAIL_MAX_REACH, false, false);
                ObjBuilder bogie = obj()
                        .req("name", declares(NameCategory.BOGIE))
                        .req("node", refers(NameCategory.NODE))
                        .req("axles", new Arr(reach, 1, VehicleSpec.RAIL_MAX_AXLES, false))
                        .req("height", new Num(0, VehicleSpec.RAIL_MAX_REACH, false, false))
                        .req("retention", oneOf("captive", "gravity"))
                        .opt("end", oneOf("buffer", "open"));
                if (version >= DefinitionRegistry.SCHEMA_EIGHTEEN) {
                    // ADR-218 D6, tranche 4 : un bogie moteur, que la traction du véhicule pousse.
                    bogie.opt("driven", bool());
                }
                bogie.opt("break_force", new Num(0, VehicleSpec.RAIL_MAX_FORCE, false, false))
                        .opt("derail_ratio", new Num(0, VehicleSpec.RAIL_MAX_DERAIL_RATIO, true, false))
                        .opt("flange", new Num(0, VehicleSpec.RAIL_MAX_REACH, true, false));
                ObjBuilder rail = obj()
                        .req("bogies", new Arr(bogie.build(), 1, VehicleSpec.RAIL_MAX_BOGIES, true))
                        .opt("powered_rail", obj()
                                .req("on", obj()
                                        .req("speed", new Num(0, VehicleSpec.RAIL_MAX_SPEED, false, false))
                                        .req("force", new Num(0, VehicleSpec.RAIL_MAX_FORCE, false, false))
                                        .build())
                                .req("off", obj()
                                        .req("force", new Num(0, VehicleSpec.RAIL_MAX_FORCE, false, false))
                                        .build())
                                .build());
                if (version >= DefinitionRegistry.SCHEMA_EIGHTEEN) {
                    // ADR-218 D6, tranche 4 : la traction des bogies `driven`. Qu'elle aille avec au moins un bogie moteur
                    // se juge avec la definition entière (VehicleSpec.checkRail).
                    rail.opt("traction", obj()
                            .req("force", new Num(0, VehicleSpec.RAIL_MAX_FORCE, true, false))
                            .req("max_speed", new Num(0, VehicleSpec.RAIL_MAX_SPEED, true, false))
                            .opt("reverse_speed", new Num(0, VehicleSpec.RAIL_MAX_SPEED, false, false))
                            .opt("brake_force", new Num(0, VehicleSpec.RAIL_MAX_FORCE, false, false))
                            .opt("hold_force", new Num(0, VehicleSpec.RAIL_MAX_FORCE, false, false))
                            .build());
                }
                vehicle.opt("rail", rail.build());
                // ADR-219 D1 : les pattes d'un marcheur.
                vehicle.opt("legs", legs(version));
            }
            root.opt("vehicle", vehicle.build());
        }
        if (version >= 5) {
            // ADR-170 D3 : les vues ; ce que chaque sorte admet, et l'œil dans ±4 m, se vérifient avec la vue entière
            // (Cameras.check).
            ObjBuilder camera = obj()
                    .req("name", declares(NameCategory.CAMERA))
                    .req("kind", oneOf("cockpit", "follow", "fixed"))
                    .opt("node", refers(NameCategory.NODE))
                    .opt("seats", list(refers(NameCategory.SEAT)))
                    .opt("eye", vec3())
                    .opt("distance", new Num(0.5, 64, false, false))
                    .opt("height", new Num(-8, 32, false, false))
                    .opt("fov", new Num(30, 110, false, false))
                    .opt("smoothing_ms", new Num(0, 5000, false, false))
                    .opt("recenter_ms", new Num(0, 5000, false, false))
                    .opt("look", obj()
                            .opt("yaw", new Num(0, 180, false, false))
                            .opt("pitch", new Num(0, 180, false, false))
                            .build());
            if (version >= DefinitionRegistry.SCHEMA_FIFTEEN) {
                // ADR-209 D1 : l'horizon tenu, ou la vue solidaire du roulis et du tangage.
                camera.opt("attitude", oneOf("level", "attached"));
            }
            root.opt("cameras", cap(camera.build(), MAX_CAMERAS));
            // ADR-170 D4 : le tableau de bord ; une jauge lit une source de l'ANNEXE A.4, ses bornes se jugent ensemble
            // (Cameras.check).
            root.opt("dashboard", obj()
                    .opt("default", bool())
                    .opt("seats", list(refers(NameCategory.SEAT)))
                    .opt("gauges", cap(obj()
                            .req("name", declares(NameCategory.GAUGE))
                            .req("kind", oneOf("dial", "bar", "text", "light"))
                            .req("source", new Text(new TextRule.Source(version)))
                            .opt("min", number())
                            .opt("max", number())
                            .opt("label", text())
                            .opt("unit", text())
                            .opt("anchor", new Text(new TextRule.OneOf(ANCHORS)))
                            .opt("offset", new Arr(new Num(-4096, 4096, false, false), 2, 2, false))
                            .opt("size", new Num(8, 512, false, false))
                            .build(), MAX_GAUGES))
                    .opt("widgets", cap(id(), MAX_WIDGETS))
                    .build());
        }
        if (version >= 6) {
            // ADR-171 D2 : un socket devient un objet ; son node, ou son nom sans node, se résout contre le modèle et
            // porte le rôle socket (natif). Ce que JSON Schema n'exprime pas — un bloc de paramètres pour un type que
            // le socket n'accepte pas, le treuil borné, les noms simples — se juge avec le socket (Sockets.check).
            root.opt("sockets", cap(socket(), Sockets.MAX));
        }
        if (version >= DefinitionRegistry.SCHEMA_THIRTEEN) {
            // ADR-206 D2 : l'objet d'un véhicule, son nom traduisible et son icône ; qu'il s'agisse d'un véhicule et que
            // le nom soit une clé se jugent ensuite (VehicleItemSpec.check).
            root.opt("item", obj()
                    .opt("name", text())
                    .opt("icon", id())
                    .build());
        }
        return root.build();
    }

    /**
     * Un propulseur (ADR-204 D2) ; au schéma 18, son hélice (ADR-213 D4) : le milieu où il pousse, le diamètre de son
     * disque, sa vitesse d'avance, son couple de réaction, l'inertie de son arbre ; et sa poussée vectorielle (ADR-213
     * D5) : l'entrée qui braque sa poussée, l'axe, le gain et l'angle maximal.
     */
    private static SchemaNode thruster(int version) {
        ObjBuilder thruster = obj()
                .req("name", declares(NameCategory.THRUSTER))
                .req("node", refers(NameCategory.NODE))
                .req("drive", oneOf("direct", "shaft"))
                .opt("axis", vec3())
                .req("max_thrust", new Num(0, 1.0e7, true, false))
                .opt("reverse", new Num(0, 1, false, false))
                .opt("response", new Num(0, 10, false, false))
                .opt("max_torque", new Num(0, 1.0e6, true, false))
                .opt("shaft_rpm", new Num(0, 1.0e5, true, false))
                .opt("store", refers(NameCategory.STORE))
                .opt("consumption", curve())
                .opt("command", new Text(new TextRule.Source(version)));
        if (version >= DefinitionRegistry.SCHEMA_EIGHTEEN) {
            SchemaNode bounded = new Num(0, Propellers.MAX_VALUE, false, false);
            thruster.opt("medium", oneOf(Propellers.MEDIA.toArray(String[]::new)))
                    .opt("diameter", bounded)
                    .opt("advance_speed", bounded)
                    .opt("reaction_torque",
                            new Num(-Propellers.MAX_REACTION_TORQUE, Propellers.MAX_REACTION_TORQUE, false, false))
                    .opt("inertia", bounded)
                    // ADR-213 D5, A247 : la poussée vectorielle, braquée par une entrée du véhicule.
                    .opt("gimbal", obj()
                            .req("input", oneOf(Gimbals.INPUTS.subList(1, Gimbals.INPUTS.size()).toArray(String[]::new)))
                            .opt("axis", vec3())
                            .opt("gain", new Num(-1, 1, false, false))
                            .req("max_angle", new Num(0, Gimbals.MAX_ANGLE, true, false))
                            .build())
                    // ADR-214 D5 : la courbe d'entrée d'un propulseur d'air (vitesse de l'air le long de l'axe, facteur
                    // de poussée) et le rotor (cyclique, effet de sol, autorotation).
                    .opt("inlet_curve", cap(pair(), Rotors.CURVE_POINTS))
                    .opt("rotor", obj()
                            .opt("max_tilt", new Num(0, Rotors.MAX_TILT_DEGREES, false, false))
                            .opt("cyclic", obj()
                                    .opt("pitch", cyclicAxis(version))
                                    .opt("roll", cyclicAxis(version))
                                    .build())
                            .opt("ground_effect", cap(pair(), Rotors.CURVE_POINTS))
                            .opt("autorotation", new Num(0, Rotors.MAX_AUTOROTATION, false, false))
                            .build())
                    // ADR-214 D6 : la température du propulseur, qui module sa poussée ; D9 : son aspiration.
                    .opt("thermal", thermal(false))
                    .opt("intake", obj()
                            .opt("node", refers(NameCategory.NODE))
                            .req("length", new Num(0, Intakes.MAX_LENGTH, true, false))
                            .req("half_angle", new Num(0, Intakes.MAX_HALF_ANGLE, true, false))
                            .req("pull", new Num(0, Intakes.MAX_PULL, true, false))
                            .req("radius", new Num(0, Intakes.MAX_RADIUS, true, false))
                            .opt("exhaust_speed", new Num(0, Intakes.MAX_EXHAUST_SPEED, false, false))
                            .build());
        }
        return thruster.build();
    }

    /**
     * La température d'un moteur ou d'un propulseur (ADR-214 D6) : {@code cooling} (s), {@code airflow_cooling}, la chauffe
     * selon la charge ({@code heat}), le facteur de puissance selon la température ({@code power}) et, pour le moteur
     * seul, le temps du démarreur selon la température ({@code crank}).
     */
    private static SchemaNode thermal(boolean engine) {
        ObjBuilder thermal = obj()
                .req("cooling", new Num(0, Thermals.MAX_VALUE, true, false))
                .opt("airflow_cooling", new Num(0, Thermals.MAX_AIRFLOW, false, false))
                .opt("heat", cap(pair(), Thermals.POINTS))
                .opt("power", cap(pair(), Thermals.POINTS));
        if (engine) {
            thermal.opt("crank", cap(pair(), Thermals.POINTS));
        }
        return thermal.build();
    }

    /** Le cyclique d'un axe d'un rotor (ADR-214 D5) : un gain sur l'entrée du conducteur, ou une source. */
    private static SchemaNode cyclicAxis(int version) {
        return obj()
                .opt("gain", new Num(-Rotors.MAX_GAIN, Rotors.MAX_GAIN, false, false))
                .opt("source", new Text(new TextRule.Source(version)))
                .build();
    }

    /** DM-08. */
    private static SchemaNode physics(int version) {
        ObjBuilder physics = obj();
        if (version >= 2) {
            // §10.4, ADR-151 D2 : les corps d'une assembly se touchent entre eux.
            physics.opt("self_collision", bool());
        }
        physics
                // DM-08 (ADR-130) : masse déclarée dans [0.001, 1e6] kg comme celle d'une part,
                // amortissements positifs ou nuls ; une valeur hors domaine se refuse ici, avec son
                // chemin, plutôt qu'à la frontière.
                .opt("mass", new Num(0.001, 1e6, false, false))
                .opt("center_of_mass", vec3())
                .opt("linear_damping", new Num(0, Double.POSITIVE_INFINITY, false, false))
                .opt("angular_damping", new Num(0, Double.POSITIVE_INFINITY, false, false))
                .opt("ccd", bool());
        if (version >= DefinitionRegistry.SCHEMA_SIXTEEN) {
            // ADR-211 D2, CAP-107 : la vitesse maximale que le mod donne à son engin, en m/s ; 300 sans (R-180).
            physics.opt("max_speed", new Num(0, dev.axion.api.physics.SpeedLimit.MAX, true, false));
        }
        if (version >= DefinitionRegistry.SCHEMA_EIGHTEEN) {
            // ADR-213 D1 : l'échelle du poids, la poussée d'un fluide restant celle de 10.6.
            physics.opt("gravity_scale", gravityScale());
        }
        return physics
                // R-980 : groupes désignés par nom — un réservé, ou l'identifiant d'un groupe tiers
                // (axion:collision_group, ADR-132 A1). Le schéma juge la forme, le registre
                // l'existence ; un nom inconnu se refuse avec son chemin, jamais ignoré.
                .opt("collision_group", collisionGroup())
                .opt("collides_with", list(collisionGroup()))
                .build();
    }

    /** La plus grande échelle de gravité d'un corps, en valeur absolue (ADR-213 D1). */
    static final double MAX_GRAVITY_SCALE = 10;

    /** L'échelle de gravité d'un corps (ADR-213 D1) : de −10 à 10, 1 sans déclaration. */
    private static SchemaNode gravityScale() {
        return new Num(-MAX_GRAVITY_SCALE, MAX_GRAVITY_SCALE, false, false);
    }

    private static SchemaNode body(int version) {
        ObjBuilder body = obj()
                .req("name", declares(NameCategory.BODY))
                .opt("root_node", refers(NameCategory.NODE))
                .opt("colliders", text());
        if (version >= 2) {
            // ADR-151 D2 : la masse d'un corps, dans le domaine de celle d'une part.
            body.opt("mass", new Num(0.001, 1e6, false, false));
        }
        if (version >= DefinitionRegistry.SCHEMA_EIGHTEEN) {
            // ADR-213 D1 : l'échelle du poids d'un corps ; sans, celle de physics.gravity_scale.
            body.opt("gravity_scale", gravityScale());
        }
        return body.build();
    }

    /** C-34. */
    private static SchemaNode joint() {
        return obj()
                .req("name", declares(NameCategory.JOINT))
                .opt("type", oneOf("fixed", "revolute", "prismatic", "spherical", "generic",
                        "rope", "spring"))
                .opt("a", refers(NameCategory.BODY))
                .opt("b_node", refers(NameCategory.NODE))
                .opt("axis", vec3())
                .opt("limits", pair())
                .opt("motor", obj().opt("speed", number()).opt("max_force", number()).build())
                .opt("break_force", number())
                .opt("jam_curve", curve())
                .build();
    }

    /**
     * C-34, schéma 2 (ADR-151 D3) : tous les réglages de la fiche 5.26. Unités de R-102 ;
     * {@code anchor} et {@code axis} dans le repère du node {@code b_node} ; un réglage absent
     * n'agit pas. Ce que la forme seule ne dit pas — un réglage propre à un autre type, des
     * limites croisées — se juge à la compilation du joint.
     */
    private static SchemaNode jointTwo(int version) {
        SchemaNode positive = new Num(0, Double.POSITIVE_INFINITY, false, false);
        SchemaNode strictlyPositive = new Num(0, Double.POSITIVE_INFINITY, true, false);
        return obj()
                .req("name", declares(NameCategory.JOINT))
                .opt("type", oneOf("fixed", "revolute", "prismatic", "spherical", "generic",
                        "rope", "spring"))
                .opt("a", refers(NameCategory.BODY))
                .opt("b_node", refers(NameCategory.NODE))
                .opt("anchor", vec3())
                .opt("axis", vec3())
                .opt("limits", pair())
                .opt("motor", motor(version))
                .opt("friction", positive)
                .opt("break", obj()
                        .opt("force", strictlyPositive)
                        .opt("torque", strictlyPositive)
                        .opt("energy", strictlyPositive)
                        .build())
                .opt("jam", obj().opt("curve", curve()).opt("friction", positive).build())
                .opt("collide", bool())
                // generic : six axes, x, y, z linéaires puis x, y, z angulaires.
                .opt("axes", new Arr(obj()
                        .req("mode", oneOf("locked", "free", "limited"))
                        .opt("limits", pair())
                        .build(), 6, 6, false))
                .opt("max_length", strictlyPositive)
                .opt("rest_length", positive)
                .opt("stiffness", positive)
                .opt("damping", positive)
                .build();
    }

    /**
     * Le moteur d'un joint (ADR-151 D3) ; au schéma 15, {@code max_speed} borne sa consigne et {@code command} la lie à
     * des sources (ADR-216 D1, D2). La cohérence entre eux se juge avec le joint ({@code AssemblyJoints.check}).
     */
    private static SchemaNode motor(int version) {
        SchemaNode positive = new Num(0, Double.POSITIVE_INFINITY, false, false);
        ObjBuilder motor = obj()
                .opt("speed", number())
                .opt("target", number())
                .opt("stiffness", positive)
                .opt("damping", positive)
                .opt("max_force", positive);
        if (version >= DefinitionRegistry.SCHEMA_FIFTEEN) {
            SchemaNode link = obj()
                    .req("source", new Text(new TextRule.Source(version)))
                    .opt("scale", number())
                    .opt("offset", number())
                    .build();
            motor.opt("max_speed", new Num(0, Double.POSITIVE_INFINITY, true, false))
                    .opt("command", obj()
                            .opt("target", link)
                            .opt("speed", link)
                            .opt("max_force", link)
                            .build());
        }
        return motor.build();
    }

    /** PARTIE 12, suspension selon §12.3. */
    private static SchemaNode wheel(int version) {
        ObjBuilder wheel = obj()
                .req("node", declares(NameCategory.WHEEL))
                .opt("steering", bool())
                .opt("powered", bool())
                .opt("radius", number())
                .opt("width", number())
                .opt("mass", number())
                .opt("tire", id())
                // ADR-159 D5, R-1061 : le nom de l'essieu, le même sur ses deux roues.
                .opt("axle", text())
                .opt("suspension", obj()
                        .opt("rest_length", number())
                        .opt("max_travel", number())
                        .opt("stiffness", number())
                        .opt("damping_compression", number())
                        .opt("damping_rebound", number())
                        .opt("max_force", number())
                        .opt("anti_roll", number())
                        .build());
        if (version >= DefinitionRegistry.SCHEMA_EIGHTEEN) {
            // CAP-100, ADR-228 : la roue escamotable. Une course qui déplace la roue, une commande et une charnière pour une
            // jambe qui tourne se jugent avec la definition (Retracts.check).
            wheel.opt("retract", obj()
                    .opt("node", refers(NameCategory.NODE))
                    .opt("axis", vec3())
                    .opt("angle", new Num(-Math.PI, Math.PI, false, false))
                    .opt("offset", vec3())
                    .req("time", new Num(Retracts.MIN_TIME, Retracts.MAX_TIME, false, false))
                    // Exigée (Retracts.check) : le builder ne prend pas d'objet obligatoire en argument.
                    .opt("command", obj()
                            .req("source", new Text(new TextRule.Source(version)))
                            .opt("scale", number())
                            .opt("offset", number())
                            .build())
                    .opt("under_load", oneOf(Retracts.UNDER_LOAD.toArray(String[]::new)))
                    .build());
        }
        return wheel.build();
    }

    /** §12.5. */
    private static SchemaNode powertrain(int version) {
        ObjBuilder engine = obj()
                .opt("torque_curve", curve())
                .opt("idle_rpm", number())
                .opt("max_rpm", number())
                .opt("inertia", number())
                .opt("braking_torque", number());
        if (version >= 7) {
            // ADR-176 D1 : le démarreur, et la variable booléenne qui est le contact.
            ObjBuilder starter = obj()
                    .req("time", number())
                    .req("variable", refers(NameCategory.VARIABLE));
            if (version >= 8) {
                // ADR-182 D1 : la réserve que le démarreur tire et que le moteur qui tourne recharge.
                starter.opt("store", refers(NameCategory.STORE))
                        .opt("draw", number())
                        .opt("charge_rate", number());
            }
            engine.opt("starter", starter.build());
        }
        if (version >= DefinitionRegistry.SCHEMA_EIGHTEEN) {
            // ADR-214 D6 : la température du moteur, qui module son couple et son démarrage.
            engine.opt("thermal", thermal(true));
        }
        if (version >= 8) {
            // ADR-182 D1 : la réserve que le moteur brûle, et sa consommation en unités par heure.
            engine.opt("fuel", obj()
                    .req("store", refers(NameCategory.STORE))
                    .req("consumption", curve())
                    .build());
            // ADR-182 D4 : le prolongateur d'autonomie.
            engine.opt("generator", obj()
                    .req("store", refers(NameCategory.STORE))
                    .req("power_kw", positive())
                    .opt("efficiency", number())
                    .opt("start_below", number())
                    .opt("stop_above", number())
                    .build());
        }
        ObjBuilder powertrain = obj();
        if (version >= 8) {
            // ADR-182 D3 : les moteurs électriques ; sans « coupling », le couple s'ajoute à l'entrée de la boîte.
            powertrain.opt("electric_motors", new Arr(obj()
                    .req("name", declares(NameCategory.MOTOR))
                    .req("store", refers(NameCategory.STORE))
                    .opt("variable", refers(NameCategory.VARIABLE))
                    // Exigée (VehicleSpec.checkMotors) : le builder ne prend pas de courbe obligatoire en argument.
                    .opt("torque_curve", curve())
                    .req("max_rpm", positive())
                    .opt("efficiency", number())
                    .opt("regen", obj()
                            .opt("lift_off", number())
                            .opt("brake", number())
                            .opt("efficiency", number())
                            .build())
                    .opt("coupling", obj()
                            .req("wheels", list(refers(NameCategory.WHEEL)))
                            .req("ratio", positive())
                            .build())
                    .build(), 1, VehicleSpec.MAX_MOTORS, false));
        }
        return powertrain
                .opt("engine", engine.build())
                .opt("transmission", obj()
                        .opt("type", text())
                        .opt("gears", list(number()))
                        .opt("final_drive", number())
                        .opt("shift_time", number())
                        .opt("auto_shift_up_rpm", number())
                        .opt("auto_shift_down_rpm", number())
                        .opt("efficiency", number())
                        .build())
                // R-1081.
                .opt("differential", obj()
                        .opt("type", oneOf("open", "locked", "limited_slip"))
                        .opt("front_rear_split", number())
                        .opt("lock", number())
                        .build())
                .opt("drive_wheels", list(refers(NameCategory.WHEEL)))
                // R-1090, ADR-159 tranche 3 : l'antipatinage, désactivé par défaut.
                .opt("traction_control", obj().opt("enabled", bool()).opt("slip_threshold", number()).build())
                .build();
    }

    /** §12.6. */
    private static SchemaNode steering() {
        return obj()
                .opt("max_angle", number())
                .opt("speed", number())
                .opt("return_speed", number())
                .opt("speed_sensitivity", number())
                .opt("ackermann", number())
                .opt("steered_wheels", list(refers(NameCategory.WHEEL)))
                .build();
    }

    /** §12.6. */
    private static SchemaNode brakes() {
        return obj()
                .opt("max_torque_front", number())
                .opt("max_torque_rear", number())
                .opt("handbrake_torque", number())
                .opt("handbrake_wheels", list(refers(NameCategory.WHEEL)))
                .opt("abs", obj().opt("enabled", bool()).opt("slip_threshold", number()).build())
                // R-1090, ADR-159 tranche 3 : le contrôle de stabilité, désactivé par défaut.
                .opt("stability_control", obj().opt("enabled", bool()).opt("yaw_tolerance", number()).build())
                .build();
    }

    /**
     * §12.7. Au schéma 18 (ADR-214 D4), chaque surface est nommée et suit la loi à incidence : son profil ({@code foil},
     * paramètres ou table) et sa gouverne ({@code control}) ; ce qui se juge ensemble est dans {@link Foils#check}.
     */
    private static SchemaNode aero(int version) {
        SchemaNode surface = version >= DefinitionRegistry.SCHEMA_EIGHTEEN
                ? obj()
                        .req("name", declares(NameCategory.SURFACE))
                        .req("node", refers(NameCategory.NODE))
                        .req("area", new Num(0, 1.0e4, true, false))
                        .opt("foil", obj()
                                .opt("cl_alpha", new Num(0, 20, true, false))
                                .opt("alpha_zero", new Num(-30, 30, false, false))
                                .opt("stall_angle", new Num(1, 60, false, false))
                                .opt("cd0", new Num(0, 2, false, false))
                                .opt("induced_drag", new Num(0, 10, false, false))
                                .opt("table", new Arr(new Arr(number(), 3, 3, false), 2, Foils.MAX_POINTS, false))
                                .build())
                        .opt("control", obj()
                                .opt("input", oneOf("pitch", "roll", "yaw"))
                                .opt("source", new Text(new TextRule.Source(version)))
                                .opt("gain", new Num(-1, 1, false, false))
                                .opt("rate", new Num(0, 3600, true, false))
                                .opt("max_deflection", new Num(0, 90, false, false))
                                .opt("effectiveness", new Num(0, 1, false, false))
                                .build())
                        .build()
                : obj()
                        .opt("node", refers(NameCategory.NODE))
                        .opt("area", number())
                        .opt("cl", number())
                        .opt("cd", number())
                        .build();
        ObjBuilder aero = obj()
                .opt("drag_coefficient", number())
                .opt("frontal_area", number())
                .opt("downforce_front", number())
                .opt("downforce_rear", number())
                .opt("surfaces", version >= DefinitionRegistry.SCHEMA_EIGHTEEN ? cap(surface, Foils.MAX) : list(surface));
        if (version >= DefinitionRegistry.SCHEMA_EIGHTEEN) {
            // ADR-214 D8 : le sillage que le véhicule laisse derrière lui.
            aero.opt("wake", obj()
                    .opt("length", new Num(0, Wakes.MAX_LENGTH, false, false))
                    .opt("radius", new Num(0, Wakes.MAX_RADIUS, false, false))
                    .opt("reduction", new Num(0, 1, false, false))
                    .opt("downforce", new Num(0, 1, false, false))
                    .build());
        }
        return aero.build();
    }

    /** DM-11. */
    private static SchemaNode part(int version) {
        // R-1232, R-1275 : au schéma 22, ce qu'une part montre et heurte à chaque étape est un node de l'asset, que le natif
        // résout ; avant, ces clés se lisent sans s'exécuter (PartVariants.warn).
        boolean stages = version >= PartVariants.FIRST_SCHEMA;
        SchemaNode shown = new Nullable(refers(stages ? NameCategory.NODE : NameCategory.MESH));
        ObjBuilder part = obj()
                .req("name", declares(NameCategory.PART))
                .opt("root_node", refers(NameCategory.NODE))
                .opt("material", id())
                .opt("health", number())
                .opt("structural_capacity", number())
                .opt("detach_threshold", fraction())
                .opt("propagation", fraction())
                // C-22 : masse de part dans [0.001, 1e6] kg, comme ax-model.
                .opt("mass", new Num(0.001, 1e6, false, false))
                .opt("meshes", obj()
                        .opt("intact", shown)
                        .opt("damaged", shown)
                        .opt("destroyed", shown)
                        .build())
                .opt("flags", list(oneOf("detachable", "critical", "hide_when_destroyed",
                        "structural", "internal", "no_deform", "repairable", "spawns_debris")))
                .opt("deform_regions", list(refers(NameCategory.REGION)))
                .opt("collider_variants", new Dict(new TextRule.OneOf(stages ? PartVariants.COLLIDER_STAGES : STAGES),
                        refers(stages ? NameCategory.NODE : NameCategory.COLLIDER), Integer.MAX_VALUE))
                .opt("repair_item", id());
        if (version >= 10) {
            // ADR-190 D4 : les sections d'extension d'une pièce, libres comme celles de la racine.
            part.opt("custom", new Dict(new TextRule.Free(), any(), Integer.MAX_VALUE));
        }
        if (version >= DefinitionRegistry.SCHEMA_NINETEEN) {
            // ADR-236 D3 : les seuils des étapes, en fractions de la santé ; leur ordre se juge avec la definition.
            part.opt("stages", obj()
                    .opt("scratched", fraction())
                    .opt("damaged", fraction())
                    .opt("heavy", fraction())
                    .build());
        }
        if (stages) {
            // CAP-21, A432 : ce que cette part fait aux entités qu'elle heurte, et aux occupants quand elle est frappée.
            part.opt("damage", obj()
                    .opt("entities", entityDamage())
                    .opt("occupants", occupantDamage())
                    .build());
        }
        return part.build();
    }

    /** Ce qu'une assembly, ou une de ses parts, fait aux entités qu'elle heurte (CAP-21). */
    private static SchemaNode entityDamage() {
        return obj()
                .opt("hurt", bool())
                .opt("push", bool())
                .opt("multiplier", new Num(0, Damage.MAX_MULTIPLIER, false, false))
                .build();
    }

    /** Ce qu'un impact fait à ceux que l'assembly porte (CAP-21). */
    private static SchemaNode occupantDamage() {
        return obj()
                .opt("multiplier", new Num(0, Damage.MAX_MULTIPLIER, false, false))
                .opt("threshold_speed", new Num(0, Damage.MAX_SPEED, false, false))
                .build();
    }

    /** DM-14 ; capacités strictement positives, comme le validateur d'asset. */
    private static SchemaNode link() {
        return obj()
                .req("name", declares(NameCategory.LINK))
                .opt("a", refers(NameCategory.PART))
                .opt("b", refers(NameCategory.PART))
                .opt("kind", oneOf("weld", "bolt", "hinge", "glue", "organic", "snap"))
                .opt("capacity", positive())
                .opt("tensile", positive())
                .opt("shear", positive())
                .opt("torque", positive())
                .opt("joint", refers(NameCategory.JOINT))
                .opt("propagation", fraction())
                .opt("flags", list(oneOf("load_bearing", "severable", "reformable")))
                .build();
    }

    /** DM-11 ; sous-zones par {@code parent}. */
    private static SchemaNode zone() {
        return obj()
                .req("name", declares(NameCategory.ZONE))
                .opt("part", refers(NameCategory.PART))
                .opt("region", refers(NameCategory.REGION))
                .opt("multiplier", number())
                .opt("deform_multiplier", number())
                .opt("node", refers(NameCategory.NODE))
                .opt("parent", refers(NameCategory.ZONE))
                .build();
    }

    /** §14.8 et niveaux de qualité (PARTIE 24.2). */
    private static SchemaNode deformation(int version) {
        ObjBuilder deformation = obj()
                .opt("enabled", bool())
                .opt("min_quality", oneOf("off", "low", "medium", "high", "ultra"));
        if (version >= DefinitionRegistry.SCHEMA_TWENTY_ONE) {
            // ADR-242 : ce que la tôle emporte. Les nodes des sockets, sièges, vues, capteurs, roues, propulseurs, surfaces
            // portantes et enveloppes suivent d'eux-mêmes ; « nodes » en ajoute, « enabled: false » les laisse en place.
            deformation.opt("follow", obj()
                    .opt("enabled", bool())
                    .opt("nodes", cap(refers(NameCategory.NODE), Follow.MAX_NODES))
                    .opt("wheels", bool())
                    .opt("thrusters", bool())
                    .opt("surfaces", bool())
                    .opt("drag", obj()
                            .opt("gain", new Num(0, Follow.MAX_DRAG_GAIN, false, false))
                            .opt("max", new Num(0, Follow.MAX_DRAG_RISE, false, false))
                            .build())
                    .build());
        }
        return deformation
                .opt("extras", obj()
                        .opt("bones", version >= DeformBones.FIRST_SCHEMA
                                // R-1260 : au schéma 22, l'os, la statistique du champ et l'axe sont dits ; leur sens se juge
                                // avec la definition (DeformBones.check).
                                ? cap(obj()
                                        .req("bone", refers(NameCategory.BONE))
                                        .req("driven_by", new Text(new TextRule.Source(version)))
                                        .req("axis", oneOf("x", "y", "z"))
                                        .opt("scale", number())
                                        .opt("max_angle", new Num(0, Math.PI, true, false))
                                        .build(), DeformBones.MAX)
                                : list(obj()
                                        .opt("bone", refers(NameCategory.BONE))
                                        .opt("driven_by", text())
                                        .opt("axis", text())
                                        .opt("scale", number())
                                        .opt("max_angle", number())
                                        .build()))
                        .opt("morphs", version >= DefinitionRegistry.SCHEMA_TWENTY_TWO
                                // ADR-246 : la cible, la statistique qui la pilote et la courbe de son poids sont dites ;
                                // leur sens (famille de la source, abscisses croissantes, noms uniques) et la présence de
                                // la courbe se jugent avec la definition (DeformMorphTargets.check) : le générateur du
                                // builder n'accepte, en champ obligatoire, qu'un scalaire ou une liste de scalaires.
                                ? cap(obj()
                                        .req("target", new Text(new TextRule.Free()))
                                        .req("driven_by", new Text(new TextRule.Source(version)))
                                        .opt("map", new Arr(pair(), 2, DeformMorphTargets.MAX_POINTS, false))
                                        .build(), DeformMorphTargets.MAX)
                                : list(obj()
                                        .opt("target", text())
                                        .opt("driven_by", text())
                                        .opt("map", curve())
                                        .build()))
                        .build())
                .build();
    }

    /** §17.5, DM-16. */
    private static SchemaNode particles() {
        return obj()
                .req("name", declares(NameCategory.PARTICLES))
                .opt("kind", oneOf("cloth", "rope", "cable", "net", "soft"))
                .opt("authority", oneOf("visual", "server_simple", "server_full"))
                .opt("mesh", refers(NameCategory.MESH))
                .opt("anchors", list(refers(NameCategory.NODE)))
                .opt("stiffness", number())
                .opt("bending", number())
                .opt("damping", number())
                .opt("mass_per_particle", number())
                .opt("wind_influence", number())
                .opt("collision_proxies", list(obj()
                        .opt("type", text())
                        .opt("node", refers(NameCategory.NODE))
                        .opt("radius", number())
                        .opt("height", number())
                        .build()))
                .opt("max_distance_from_anchor", number())
                .opt("from", obj()
                        .opt("assembly", text())
                        .opt("socket", refers(NameCategory.SOCKET))
                        .build())
                .opt("to", obj().opt("attachment", text()).build())
                .opt("segments", integer())
                .opt("server_segments", integer())
                .opt("max_length", number())
                .opt("break_force", number())
                .opt("radius", number())
                .opt("material", id())
                .opt("tear_threshold", number())
                .opt("self_collide", bool())
                .build();
    }

    /** C-53 ; au schéma 3, les commandes génériques qu'il lie à des variables (ADR-163 D2). */
    private static SchemaNode seat(int version) {
        ObjBuilder seat = obj()
                .req("name", declares(NameCategory.SEAT))
                .opt("node", refers(NameCategory.NODE))
                .opt("role", oneOf("driver", "passenger"))
                .opt("exit_offsets", list(vec3()))
                .opt("controls", list(text()));
        if (version >= 3) {
            // ADR-208 D3 : seize commandes génériques au schéma 14, huit avant.
            seat.opt("bindings", cap(binding(commandCount(version)), commandCount(version)));
        }
        if (version >= 7) {
            seat.opt("occupant", occupant(version));
        }
        if (version >= DefinitionRegistry.SCHEMA_FOURTEEN) {
            seat.opt("axes", cap(axis(version), MAX_AXES));
            // ADR-208 D4 : le siège demande le regard de son occupant, envoyé avec ses entrées.
            seat.opt("look", bool());
        }
        if (version >= DefinitionRegistry.SCHEMA_EIGHTEEN) {
            // ADR-213 D8 : un siège étanche ; son occupant respire sous l'eau.
            seat.opt("sealed", bool());
            // ADR-222 D2 : la descente voulue de ce siège ne s'ouvre que si une variable de l'assembly est dans ses bornes.
            seat.opt("exit_when", obj()
                    .req("variable", refers(NameCategory.VARIABLE))
                    .opt("min", number())
                    .opt("max", number())
                    .opt("message", text())
                    .build());
            // ADR-218 : ce que son occupant actionne au clic sans se lever.
            seat.opt("buttons", cap(refers(NameCategory.NODE), SeatButtons.MAX));
            // ADR-230 : ce que fait la souris. Ce qu'elle mène et ses modes se jugent avec le siège (SeatMouse.check).
            seat.opt("mouse", mouse());
        }
        return seat.build();
    }

    /** ADR-230 D1 : la souris d'un siège, libre, dans un cercle, ou les deux au choix du joueur. */
    private static SchemaNode mouse() {
        return obj()
                .opt("aim", aim())
                .opt("stick", obj()
                        .opt("x", oneOf("pitch", "yaw", "roll", "steer"))
                        .opt("y", oneOf("pitch", "yaw", "roll", "steer"))
                        .opt("sensitivity", new Num(0, 1, true, false))
                        .opt("return_rate", new Num(0, 100, true, false))
                        .build())
                .opt("reticle", bool())
                .opt("modes", new Arr(oneOf("aim", "stick", "keys"), 1, 3, true))
                .build();
    }

    /**
     * ADR-230 D2 : la souris libre d'un siège. Une boucle par commande, en degrés ; le roulis dit l'inclinaison qu'il
     * vise, la direction ce qu'elle fait en marche arrière.
     */
    private static SchemaNode aim() {
        return obj()
                .opt("pitch", loop().build())
                .opt("yaw", loop().build())
                .opt("roll", loop()
                        .req("max_bank", new Num(0, 90, true, false))
                        .opt("bank_gain", new Num(0, 10, true, false))
                        .build())
                .opt("steer", loop().opt("reverse", oneOf("invert", "keep")).build())
                .opt("min_speed", new Num(0, 1000, false, false))
                .opt("pointer", refers(NameCategory.NODE))
                .build();
    }

    private static ObjBuilder loop() {
        return obj()
                .req("gain", new Num(0, 10, true, false))
                .opt("damping", new Num(0, 10, false, false))
                .opt("max_rate", new Num(0, 720, true, false))
                .opt("limit", new Num(0, 1, true, false));
    }

    /**
     * ADR-208 D1 : un axe de pilotage. La cible — une entrée ({@code target}) ou une variable, l'une des deux —, les
     * bornes, les vitesses et les crans selon le mode, les commandes employées une fois se jugent ensemble dans
     * {@link DefinitionChecker}.
     */
    private static SchemaNode axis(int version) {
        SchemaNode position = new Num(-1.0, 1.0, false, false);
        SchemaNode speed = new Num(0, Double.POSITIVE_INFINITY, true, false);
        SchemaNode command = new Num(1, commandCount(DefinitionRegistry.SCHEMA_FOURTEEN), false, true);
        boolean trims = version >= DefinitionRegistry.SCHEMA_EIGHTEEN;
        ObjBuilder axis = obj()
                .req("name", declares(NameCategory.AXIS))
                .opt("target", oneOf("throttle", "brake", "steer", "clutch", "handbrake", "pitch", "roll", "yaw"))
                .opt("variable", refers(NameCategory.VARIABLE))
                .req("mode", trims ? oneOf("direct", "progressive", "return", "trim")
                        : oneOf("direct", "progressive", "return"))
                .opt("min", position)
                .opt("max", position)
                .opt("neutral", position)
                .opt("rate", speed)
                .opt("return_rate", speed)
                .opt("detents", cap(position, MAX_DETENTS))
                .opt("up", command)
                .opt("down", command)
                // ADR-208 D4 : ou la souris, à la place des commandes, et ses unités par degré de vue.
                .opt("source", oneOf("mouse_x", "mouse_y"))
                .opt("sensitivity", position)
                // Sa clé de langue : la ligne du siège la montre à la place du nom.
                .opt("label", text());
        if (trims) {
            // La commande qui ramène une compensation au neutre.
            axis.opt("reset", command);
        }
        return axis.build();
    }

    /**
     * ADR-177 D1, schéma 7 : ce que le siège règle de son occupant. {@code scale} de 0,25 à 4 ; {@code eye} dans le
     * repère du siège, à huit mètres au plus de son point.
     */
    private static SchemaNode occupant(int version) {
        SchemaNode pose = version >= DefinitionRegistry.SCHEMA_SIXTEEN ? oneOf("sit", "stand", "ride")
                : oneOf("sit", "stand");
        ObjBuilder occupant = obj()
                .opt("pose", pose)
                .opt("scale", new Num(0.25, 4.0, false, false))
                .opt("eye", new Arr(new Num(-8.0, 8.0, false, false), 3, 3, false));
        if (version >= DefinitionRegistry.SCHEMA_SIXTEEN) {
            // ADR-209 D4 : les poses que le joueur peut prendre, l'inclinaison de leur buste, et la variable par siège
            // qui dit la pose prise ; « poses » exclut « pose », jugé dans DefinitionChecker.
            occupant.opt("poses", new Arr(obj()
                            .req("pose", pose)
                            .opt("lean", new Num(-60.0, 60.0, false, false))
                            .build(), 1, MAX_POSES, true))
                    .opt("pose_variable", refers(NameCategory.VARIABLE));
        }
        return occupant.build();
    }

    /**
     * ADR-219 D1 : les pattes d'un marcheur, leurs allures, leur soutien et leur équilibre. Qu'un véhicule les porte,
     * qu'un {@code bend} ne soit pas nul et qu'une phase reste sous 1 se jugent avec la definition entière
     * (VehicleSpec.checkLegs).
     */
    private static SchemaNode legs(int version) {
        ObjBuilder legs = obj()
                .req("list", new Arr(obj()
                        .req("name", declares(NameCategory.LEG))
                        .req("chain", new Arr(refers(NameCategory.NODE), VehicleSpec.LEG_MIN_NODES,
                                VehicleSpec.LEG_MAX_NODES, false))
                        .req("bend", vec3())
                        .req("stance", pair())
                        .req("step_height", new Num(0, VehicleSpec.LEG_MAX_STEP_HEIGHT, true, false))
                        .build(), 1, VehicleSpec.MAX_LEGS, true))
                .opt("gaits", cap(obj()
                        .req("name", declares(NameCategory.GAIT))
                        .req("max_speed", new Num(0, VehicleSpec.GAIT_MAX_SPEED, false, false))
                        .req("period", new Num(0, VehicleSpec.GAIT_MAX_PERIOD, true, false))
                        .req("duty", fraction())
                        .req("lift", new Num(0, VehicleSpec.GAIT_MAX_LIFT, false, false))
                        .opt("phase", new Dict(new TextRule.Refers(NameCategory.LEG), fraction(), VehicleSpec.MAX_LEGS))
                        .build(), VehicleSpec.MAX_GAITS))
                .req("support", obj()
                        .req("stiffness", new Num(0, VehicleSpec.SUPPORT_MAX_STIFFNESS, true, false))
                        .req("damping", new Num(0, VehicleSpec.SUPPORT_MAX_DAMPING, false, false))
                        .build())
                .opt("turn_rate", new Num(0, VehicleSpec.LEGS_MAX_TURN_RATE, false, false))
                .opt("edge", oneOf("stop", "walk"))
                .opt("balance", obj()
                        .req("response", new Num(0, VehicleSpec.BALANCE_MAX_RESPONSE, true, false))
                        .req("damping", new Num(0, VehicleSpec.BALANCE_MAX_DAMPING, false, false))
                        .req("max_torque", new Num(0, VehicleSpec.BALANCE_MAX_TORQUE, false, false))
                        .req("fall_angle", new Num(0, Math.PI / 2, true, false))
                        .build());
        if (version >= DefinitionRegistry.SCHEMA_EIGHTEEN) {
            // ADR-219 D3, D4, D9, tranche 6 : l'assiette selon la pente, le relèvement, la hauteur du corps, la force et la
            // vitesse réglables, l'énergie de la marche — « store » et « consumption » vont ensemble (VehicleSpec.checkLegs)
            // — et ce qui commande les pattes : des sources, grandeur par grandeur.
            SchemaNode link = obj()
                    .req("source", new Text(new TextRule.Source(version)))
                    .opt("scale", number())
                    .opt("offset", number())
                    .build();
            legs.opt("attitude", oneOf("level", "slope"))
                    .opt("get_up", bool())
                    .opt("height_range", new Num(0, VehicleSpec.LEGS_MAX_HEIGHT_RANGE, false, false))
                    .opt("max_force", new Num(0, VehicleSpec.LEGS_MAX_FORCE, false, false))
                    .opt("speed_scale", new Num(0, VehicleSpec.LEGS_MAX_SPEED_SCALE, true, false))
                    .opt("store", refers(NameCategory.STORE))
                    .opt("consumption", curve())
                    .opt("command", obj()
                            .opt("forward", link)
                            .opt("turn", link)
                            .opt("strafe", link)
                            .opt("height", link)
                            .opt("gait", link)
                            .build());
        }
        return legs.build();
    }

    /**
     * ADR-163 D2 : une variable de contenu. Le type, le défaut et les bornes se jugent ensemble dans
     * {@link DefinitionChecker} ; {@code scope} vaut l'assembly, et au schéma 7 aussi le siège (ADR-174 D2).
     */
    private static SchemaNode variable(int version) {
        return obj()
                .req("type", oneOf("bool", "int", "float"))
                .opt("default", any())
                .opt("min", number())
                .opt("max", number())
                .opt("persist", bool())
                .opt("replicate", oneOf("all", "driver", "none"))
                .opt("write", oneOf("driver", "seat", "none"))
                .opt("scope", version >= 7 ? oneOf("assembly", "seat") : oneOf("assembly"))
                .build();
    }

    /**
     * {@return le nombre de commandes génériques d'un siège à ce schéma : seize au schéma 14 (ADR-208 D3), huit avant
     * (ADR-163 D2)}
     */
    static int commandCount(int version) {
        return version >= DefinitionRegistry.SCHEMA_FOURTEEN ? 16 : 8;
    }

    /** ADR-163 D2 : une commande générique, de 1 à {@code commands}, liée à une variable. */
    private static SchemaNode binding(int commands) {
        return obj()
                .req("command", new Num(1, commands, false, true))
                .opt("label", text())
                .req("variable", refers(NameCategory.VARIABLE))
                .req("mode", oneOf("toggle", "hold", "press", "cycle"))
                .opt("values", list(any()))
                .build();
    }

    /**
     * §18.3 ; {@code source} dans l'ANNEXE A.4. Au schéma 3 (ADR-163 D3), les canaux forment une liste fermée — dont
     * {@code visibility}, {@code emissive} et {@code color} —, et une piste a une période, un lissage et une porte.
     */
    private static SchemaNode procedural(int version) {
        ObjBuilder track = obj()
                .opt("node", refers(NameCategory.NODE))
                .opt("bone", refers(NameCategory.BONE));
        if (version >= 3) {
            // ADR-217 D6 : au schéma 18, la texture d'un node qui défile (une bande de chenille).
            String[] channels = version >= DefinitionRegistry.SCHEMA_EIGHTEEN
                    ? new String[] {"rotation", "translation", "visibility", "emissive", "color", "texture_u", "texture_v"}
                    : new String[] {"rotation", "translation", "visibility", "emissive", "color"};
            // ADR-190 D2 : au schéma 10, le canal qu'un mod enregistre, <modId>:<nom>.
            track.req("channel", version >= 10
                            ? new Text(new TextRule.OneOfOrChannel(new java.util.LinkedHashSet<>(List.of(channels))))
                            : oneOf(channels))
                    .opt("axis", oneOf("x", "y", "z", "r", "g", "b"))
                    .opt("period", new Num(0, Double.POSITIVE_INFINITY, true, false))
                    .opt("smoothing", new Num(0, Double.POSITIVE_INFINITY, false, false))
                    .opt("gate", new Text(new TextRule.Source(version)));
        } else {
            track.opt("channel", text()).opt("axis", text());
        }
        return track
                .req("source", new Text(new TextRule.Source(version)))
                .opt("scale", number())
                .opt("map", curve())
                .opt("clamp", pair())
                .build();
    }

    /**
     * §18.2 : quatre couches (R-1440), indexées de 0 à 3. Au schéma 7, le poids qu'une source pilote au client et le
     * masque des nodes que la couche anime (ADR-174 D4).
     */
    private static SchemaNode animation(int version) {
        ObjBuilder animation = obj()
                .opt("clip", refers(NameCategory.CLIP))
                .opt("layer", new Num(0, 3, false, true))
                .opt("drives_joint", refers(NameCategory.JOINT))
                .opt("trigger", text());
        if (version >= 7) {
            animation.opt("weight_source", new Text(new TextRule.Source(version)))
                    .opt("mask", cap(refers(NameCategory.NODE), 256));
        }
        return animation.build();
    }

    /**
     * Actions de §13.4, liste fermée de R-1170. Les arguments dont le cahier des
     * charges donne un exemple ont sa forme ; les autres ne sont pas typés.
     */
    private static SchemaNode actions(int version) {
        return obj()
                // Au schéma 3, une variable posée est une variable déclarée (ADR-163 D2).
                .opt("set_variable", new Dict(version >= 3 ? new TextRule.Refers(NameCategory.VARIABLE)
                        : new TextRule.Free(), number(), Integer.MAX_VALUE))
                .opt("emit_event", text())
                .opt("hide_node", refers(NameCategory.NODE))
                .opt("show_node", any())
                .opt("swap_mesh", refers(NameCategory.MESH))
                .opt("jam_joint", refers(NameCategory.JOINT))
                .opt("break_joint", any())
                .opt("detach_part", any())
                .opt("disable_seat", any())
                .opt("spawn_debris", id())
                .opt("play_animation", any())
                .opt("set_material_param", any())
                .build();
    }

    /**
     * Les actions d'une étape de part, au schéma 19 (ADR-236 D12) : celles de {@link #actions}, chacune de la forme que
     * l'exécuteur joue. {@code break_joint}, {@code detach_part} et {@code spawn_debris} (C-43, C-44, C-46) restent
     * déclarables en forme : {@link Damage#check} les refuse, nommées, plutôt que d'y répondre « champ inconnu ».
     */
    private static SchemaNode stageActions(int version) {
        return obj()
                .opt("set_variable", new Dict(new TextRule.Refers(NameCategory.VARIABLE), number(), Integer.MAX_VALUE))
                .opt("emit_event", text())
                .opt("hide_node", refers(NameCategory.NODE))
                .opt("show_node", refers(NameCategory.NODE))
                .opt("swap_mesh", obj()
                        .req("node", refers(NameCategory.NODE))
                        .opt("with", new Nullable(refers(NameCategory.NODE)))
                        .build())
                .opt("jam_joint", refers(NameCategory.JOINT))
                .opt("break_joint", any())
                .opt("detach_part", any())
                .opt("disable_seat", refers(NameCategory.SEAT))
                .opt("spawn_debris", any())
                .opt("play_animation", refers(NameCategory.ANIMATION))
                .opt("set_material_param", obj()
                        .req("node", refers(NameCategory.NODE))
                        .req("param", oneOf("emissive", "color"))
                        .req("value", any())
                        .build())
                .build();
    }

    /** Clés de configuration homonymes (ANNEXE A.3) : liste et plage reprises. */
    private static SchemaNode render(int version) {
        ObjBuilder render = obj()
                .opt("shadow", oneOf("map", "contact", "none"))
                .opt("max_distance", number())
                .opt("lod_bias", new Num(-2, 3, false, true))
                .opt("decals", bool());
        if (version >= 11) {
            // ADR-192 D3 : les nodes de détail et d'intérieur, masqués avec leurs descendants à l'étape 10 de 19.12.
            render.opt("detail_nodes", list(refers(NameCategory.NODE)));
        }
        if (version >= DefinitionRegistry.SCHEMA_EIGHTEEN) {
            // ADR-213 D8 : les nodes de masque d'eau, dessinés en profondeur seule avec leurs descendants.
            render.opt("water_mask_nodes", list(refers(NameCategory.NODE)));
        }
        return render.build();
    }

    /** C-53 : actions d'interaction, liste fermée (R-1782) ; au schéma 3, la variable et la valeur qu'elle pose. */
    private static SchemaNode interaction(int version) {
        java.util.List<String> kinds = new java.util.ArrayList<>(java.util.List.of("sit", "toggle_animation",
                "play_animation", "open_container", "emit_event", "set_variable", "repair", "attach", "detach"));
        if (version >= 7) {
            // ADR-174 D3 : une interaction qui ne fait que jouer sa liste d'actions.
            kinds.add("actions");
        }
        ObjBuilder interaction = obj()
                .opt("node", refers(NameCategory.NODE))
                .req("action", version >= 7
                        // ADR-174 D6 : au schéma 7, une interaction qu'un mod enregistre, <modId>:<nom>.
                        ? new Text(new TextRule.OneOfOrAddon(new java.util.LinkedHashSet<>(kinds)))
                        : oneOf(kinds.toArray(String[]::new)))
                .opt("animation", refers(NameCategory.ANIMATION))
                .opt("seat", refers(NameCategory.SEAT));
        if (version >= 3) {
            interaction.opt("variable", refers(NameCategory.VARIABLE)).opt("value", any());
        }
        if (version >= 6) {
            // ADR-171 D4, CAP-16 : le socket qu'attach et detach visent, les types qu'attach permet, la distance où il
            // cherche l'autre socket (attachment.snap_distance sans) ; jugés ensemble par Sockets.check.
            interaction.opt("socket", refers(NameCategory.SOCKET))
                    .opt("kinds", new Arr(oneOf(Sockets.KINDS.toArray(String[]::new)), 1, Sockets.KINDS.size(), true))
                    .opt("distance", new Num(0.1, 16, false, false));
        }
        if (version >= 7) {
            // ADR-174 D3 : ce que l'interaction fait ensuite, dans l'ordre, au même tick ; D2 : l'événement
            // qu'emit_event émet, sa valeur dans « value ».
            interaction.opt("actions", new Arr(nodeAction(version), 1, MAX_ACTIONS, true))
                    .opt("event", refers(NameCategory.EVENT))
                    // ADR-174 D6 : ce qu'une interaction d'addon reçoit, tel quel.
                    .opt("parameters", new Dict(new TextRule.Free(), any(), Integer.MAX_VALUE));
        }
        return interaction.build();
    }

    /** ADR-175 D3 : les noms qu'une migration change, par catégorie, ancien → nouveau. */
    private static SchemaNode renames(int version) {
        ObjBuilder renames = obj();
        for (String kind : Revisions.kinds(version)) {
            renames.opt(kind, new Dict(new TextRule.Free(), text(), Revisions.MAX_RENAMES));
        }
        return renames.build();
    }

    /** L'action {@code refuel} : des litres au schéma 7 ; au schéma 8, aussi une quantité d'un type, dans une réserve. */
    private static SchemaNode refuel(int version) {
        if (version < 8) {
            return obj().req("litres", positive()).build();
        }
        return obj()
                .opt("litres", positive())
                .opt("amount", positive())
                .opt("carrier", id())
                .opt("store", refers(NameCategory.STORE))
                .build();
    }

    /** Actions d'une interaction, au plus (ADR-174 D3). */
    static final int MAX_ACTIONS = 16;

    /**
     * ADR-174 D3 : une action sur l'état d'un node, au schéma 7 — un objet à une seule clé, pour que la liste garde son
     * ordre. {@code swap_mesh} désigne le maillage de remplacement par un node du même asset (décision de Killian,
     * tranche 9a2) ; sans {@code with}, l'original revient.
     */
    private static SchemaNode nodeAction(int version) {
        return obj()
                .opt("hide_node", refers(NameCategory.NODE))
                .opt("show_node", refers(NameCategory.NODE))
                .opt("swap_mesh", obj()
                        .req("node", refers(NameCategory.NODE))
                        .opt("with", refers(NameCategory.NODE))
                        .build())
                .opt("emit_event", obj()
                        .req("event", refers(NameCategory.EVENT))
                        .opt("value", number())
                        .build())
                // ADR-176 D3 : verser dans le réservoir du véhicule ; ADR-182 D2, au schéma 8, une quantité d'un type
                // dans une réserve (DefinitionChecker.checkNodeAction).
                .opt("refuel", refuel(version))
                // ADR-176 D4 : poser l'usure du pneu d'une roue, ou de toutes (un pneu neuf : 0).
                .opt("set_wear", obj()
                        .opt("wheel", refers(NameCategory.WHEEL))
                        .req("value", new Num(0, 1, false, false))
                        .build())
                .opt("set_material_param", obj()
                        .req("node", refers(NameCategory.NODE))
                        .req("param", oneOf("emissive", "color"))
                        .req("value", any())
                        .build())
                // ADR-174 D6 : une action qu'un mod enregistre, <modId>:<nom>, et ses paramètres, tels quels.
                .addons(new Dict(new TextRule.Free(), any(), Integer.MAX_VALUE))
                .build();
    }

    /** ADR-171 D2 : un socket d'attache, au schéma 6. */
    private static SchemaNode socket() {
        SchemaNode length = new Num(0.1, 256, false, false);
        return obj()
                .req("name", declares(NameCategory.SOCKET))
                .opt("node", refers(NameCategory.SOCKET_NODE))
                .req("accepts", new Arr(oneOf(Sockets.KINDS.toArray(String[]::new)), 1, Sockets.KINDS.size(), true))
                .opt("tag", text())
                .opt("mates", cap(text(), 16))
                .opt("max_force", positive())
                .opt("max_torque", positive())
                .opt("misalignment", new Num(0.001, 16, false, false))
                .opt("anchor", bool())
                .opt("hitch", obj().opt("cone", new Num(0, 180, false, false)).build())
                .opt("rope", obj().opt("length", length).build())
                .opt("winch", obj()
                        .opt("speed", new Num(0, 20, false, false))
                        .opt("min_length", length)
                        .opt("max_length", length)
                        .opt("variable", refers(NameCategory.VARIABLE))
                        .build())
                .opt("magnet", obj().opt("variable", refers(NameCategory.VARIABLE)).build())
                .opt("transfer", obj()
                        .opt("power", new Dict(new TextRule.Refers(NameCategory.VARIABLE), text(), 16))
                        .opt("damage", new Num(0, 1, false, false))
                        .build())
                .build();
    }

    // Construction de l'arbre.

    private static final class ObjBuilder {
        private final Map<String, Field> fields = new LinkedHashMap<>();

        ObjBuilder req(String key, SchemaNode node) {
            fields.put(key, new Field(node, true));
            return this;
        }

        ObjBuilder opt(String key, SchemaNode node) {
            fields.put(key, new Field(node, false));
            return this;
        }

        private SchemaNode addons;

        /** Admet aussi les clés {@code <modId>:<nom>}, chacune de cette forme (ADR-174 D6). */
        ObjBuilder addons(SchemaNode node) {
            addons = node;
            return this;
        }

        SchemaNode build() {
            return new Obj(Collections.unmodifiableMap(fields), addons);
        }
    }

    private static ObjBuilder obj() {
        return new ObjBuilder();
    }

    private static SchemaNode list(SchemaNode item) {
        return new Arr(item, 0, Integer.MAX_VALUE, false);
    }

    private static SchemaNode cap(SchemaNode item, int max) {
        return new Arr(item, 0, max, true);
    }

    private static SchemaNode number() {
        return new Num(Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, false, false);
    }

    private static SchemaNode integer() {
        return new Num(Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, false, true);
    }

    private static SchemaNode positive() {
        return new Num(0, Double.POSITIVE_INFINITY, true, false);
    }

    private static SchemaNode fraction() {
        return new Num(0, 1, false, false);
    }

    private static SchemaNode vec3() {
        return new Arr(number(), 3, 3, false);
    }

    private static SchemaNode pair() {
        return new Arr(number(), 2, 2, false);
    }

    private static SchemaNode curve() {
        return list(pair());
    }

    private static SchemaNode bool() {
        return new Bool();
    }

    private static SchemaNode any() {
        return new Any();
    }

    private static SchemaNode text() {
        return new Text(new TextRule.Free());
    }

    private static SchemaNode id() {
        return new Text(new TextRule.Id());
    }

    private static SchemaNode collisionGroup() {
        return new Text(new TextRule.CollisionGroup(ordered(CollisionFilter.RESERVED.toArray(String[]::new))));
    }

    private static SchemaNode oneOf(String... values) {
        return new Text(new TextRule.OneOf(ordered(values)));
    }

    private static SchemaNode declares(NameCategory category) {
        return new Text(new TextRule.Declares(category));
    }

    private static SchemaNode refers(NameCategory category) {
        return new Text(new TextRule.Refers(category));
    }

    private static Set<String> ordered(String... values) {
        return Collections.unmodifiableSet(new LinkedHashSet<>(List.of(values)));
    }

    private static SourceFamily fixed(String prefix, String... fields) {
        return new SourceFamily(prefix, false, null, ordered(fields));
    }

    private static SourceFamily named(String prefix, NameCategory category, String... fields) {
        return new SourceFamily(prefix, true, category, ordered(fields));
    }
}
