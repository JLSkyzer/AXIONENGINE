package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.axion.api.content.SectionValidator;
import dev.axion.asset.AssetSource;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.ToLongFunction;
import java.util.regex.Pattern;

/**
 * Registry des definitions (C-27).
 *
 * <p>Construite d'un bloc à chaque rechargement de données, puis figée : une
 * registry qui changerait sous les pieds d'une entité en cours d'apparition
 * donnerait une entité à moitié décrite.
 *
 * <p>Une definition invalide est refusée <strong>individuellement</strong>
 * (R-580) : les autres se chargent, et chaque refus est nommé, localisé et
 * rendu dans {@link #refusals()}.
 */
public final class DefinitionRegistry {

    /** Préfixe des definitions, relatif à la racine du gestionnaire de données. */
    public static final String PREFIX = "axion/definitions/";

    /** Extension des definitions. */
    public static final String EXTENSION = ".json";

    /**
     * Emplacement des definitions de démonstration que le mod embarque (R-1790) :
     * chargées seulement si {@code content.examples} est vrai (ADR-134,
     * amendement A2). Seul l'espace de noms d'AXION en a : un pack tiers qui range
     * ses definitions dans un dossier {@code example/} n'est pas concerné.
     */
    public static final String EXAMPLES = "axion:" + PREFIX + "example/";

    /** Schéma de definition 1 (R-1780, ADR-109). */
    public static final int SCHEMA = 1;

    /** Schéma de definition 2 (ADR-151 D3) : les réglages des joints de C-34. */
    public static final int SCHEMA_TWO = 2;

    /** Schéma de definition 3 (ADR-163 D2) : les variables, et les commandes et interactions qui les posent. */
    public static final int SCHEMA_THREE = 3;

    /** Schéma de definition 4 (ADR-167) : le réglage des paramètres d'une instance ({@code tuning}). */
    public static final int SCHEMA_FOUR = 4;

    /** Schéma de definition 5 (ADR-170) : les vues du véhicule ({@code cameras}) et son tableau de bord. */
    public static final int SCHEMA_FIVE = 5;

    /** Schéma de definition 6 (ADR-171) : les sockets d'attache en objets, et les paramètres d'attach et detach. */
    public static final int SCHEMA_SIX = 6;

    /** Schéma de definition 7 (ADR-174) : la liste ordonnée des actions d'une interaction, sur l'état des nodes. */
    public static final int SCHEMA_SEVEN = 7;

    /** Schéma 8 (ADR-182) : les réserves d'énergie nommées et typées. */
    public static final int SCHEMA_EIGHT = 8;

    /** Schéma 9 (ADR-188) : les couplages entre joints. */
    public static final int SCHEMA_NINE = 9;

    /** Schéma 10 (ADR-190 D4) : les sections d'extension des pièces. */
    public static final int SCHEMA_TEN = 10;

    /** Schéma 11 (ADR-192 D3) : les nodes de détail et d'intérieur que le rendu peut masquer. */
    public static final int SCHEMA_ELEVEN = 11;

    /** Schéma 12 (ADR-204 D1) : {@code kind} fait le véhicule, et un bloc que le moteur n'exécute pas est refusé. */
    public static final int SCHEMA_TWELVE = 12;

    /** Schéma 13 (ADR-206) : la section {@code item} d'un véhicule, le nom et l'icône de son objet. */
    public static final int SCHEMA_THIRTEEN = 13;

    /** Schéma 14 (ADR-208) : les axes de pilotage d'un siège, {@code seats[].axes}, et la source {@code input}. */
    public static final int SCHEMA_FOURTEEN = 14;

    /**
     * Schéma 15 : l'assiette d'une vue, {@code cameras[].attitude} (ADR-209) ; les sources de l'air (ADR-214) ;
     * les moteurs de joints commandés, {@code motor.max_speed} et {@code motor.command} (ADR-216).
     */
    public static final int SCHEMA_FIFTEEN = 15;

    /**
     * Schéma 16 (ADR-209 D4, ADR-211, ADR-215) : les poses d'un occupant,
     * {@code seats[].occupant.poses}, la catégorie d'une assembly, {@code category}, sa vitesse maximale,
     * {@code physics.max_speed}, l'équilibre d'un deux-roues, {@code vehicle.balance}, et les sources
     * {@code balance.*}.
     */
    public static final int SCHEMA_SIXTEEN = 16;

    /**
     * Schéma 17 (ADR-217, ADR-218, ADR-219) : les charges portées, {@code loads}, les chenilles, {@code vehicle.tracks},
     * les véhicules sur rails, {@code vehicle.rail} (bogies, rails motorisés), les sources {@code rail.*} et
     * {@code bogie.*}, et les pattes d'un marcheur, {@code vehicle.legs}.
     */
    public static final int SCHEMA_SEVENTEEN = 17;

    /**
     * Schéma 18 (ADR-213 et ADR-214 D4, chantiers 6 et 7 de M5b) : l'eau, {@code water} (flotteurs, traînée et
     * amortissement), l'échelle de gravité, {@code physics.gravity_scale} et {@code bodies[].gravity_scale}, et les
     * surfaces portantes à incidence, {@code aero.surfaces[]} nommées avec leur profil ({@code foil}) et leur gouverne
     * ({@code control}), et les sources {@code surface.*}.
     * Schéma 18 (ADR-216, tranche 3) : les surfaces mobiles, {@code moving_surfaces}, leurs sources
     * {@code surface.<nom>.speed} et {@code .travel}, et la source {@code joint.<nom>.command}.
     * Schéma 18 (ADR-219, tranche 7) : la commande, l'énergie, l'assiette et le relèvement d'un marcheur,
     * {@code vehicle.legs.command}, {@code store}, {@code consumption}, {@code attitude}, {@code get_up},
     * {@code height_range}, {@code max_force} et {@code speed_scale}, et les sources {@code leg.<nom>.on_ground} et
     * {@code .phase}, {@code legs.gait} et {@code legs.speed}.
     * Schéma 18 (ADR-228) : les roues escamotables, {@code wheels[].retract}, et la source {@code wheel.<nom>.retraction}.
     */
    public static final int SCHEMA_EIGHTEEN = 18;

    /**
     * Schéma 19 (ADR-236, chantier 3 de M6) : le dommage d'une definition. Les seuils des étapes d'une part,
     * {@code parts[].stages} ; ce qu'elle fait aux entités et aux occupants, {@code damage.entities} et
     * {@code damage.occupants} (CAP-21) ; ce que ses étapes font aux paramètres, {@code damage.parameters} (CAP-39) ;
     * et les actions de {@code on_part_stage} qui touchent les nodes, l'animation, le siège ou le joint, jugées de leur
     * forme. {@code break_joint}, {@code detach_part} et {@code spawn_debris} y sont refusées, nommées : elles arrivent
     * avec C-43, C-44 et C-46 (M7).
     */
    public static final int SCHEMA_NINETEEN = 19;

    /**
     * Schéma 20 (ADR-241, chantier 8 de M6) : l'état de départ d'une definition, {@code initial_state}, la santé de certaines
     * parts et des impacts déjà reçus (CAP-129), et deux catégories de renommage, {@code rename.parts} et
     * {@code rename.regions}, qui gardent l'état d'une part et le champ d'une région à travers une migration (CAP-38).
     */
    public static final int SCHEMA_TWENTY = 20;

    /**
     * Schéma 21 (ADR-242, chantier 9 de M6) : ce que la tôle emporte. {@code deformation.follow} — les nodes qui suivent la
     * déformation de leur pièce, ce que le déplacement change à la conduite (roues, propulseurs, surfaces portantes) et la
     * traînée (CAP-124, R-941, R-1053, R-1100) — et {@code animations.<nom>.drives_joint}, que le natif exécute (R-932). Le
     * numéro est celui qu'ADR-232 a réservé ; le schéma est cumulatif : tout ce que le 19 juge, le 21 le juge.
     */
    public static final int SCHEMA_TWENTY_ONE = 21;

    /**
     * Schéma 22 (ADR-246, chantier 6b de M6) : le format des morph targets, {@code deformation.extras.morphs[]}, que les
     * schémas précédents lisent sans le juger. Le numéro est celui qu'ADR-232 a réservé ; le schéma 19 est celui du dommage
     * (chantier 3), le 20 celui de la sauvegarde (chantier 8), le 21 est à un autre chantier de M6. Le schéma est cumulatif :
     * tout ce que le 19 et le 20 jugent, le 22 le juge.
     */
    public static final int SCHEMA_TWENTY_TWO = 22;

    /** Espace de noms d'une {@code ResourceLocation}. */
    static final Pattern NAMESPACE = Pattern.compile("[a-z0-9_.-]+");

    /** Chemin d'une {@code ResourceLocation}. */
    static final Pattern RESOURCE_PATH = Pattern.compile("[a-z0-9/._-]+");

    private final SortedMap<String, Definition> definitions;
    private final Map<Long, Definition> byHash;
    private final List<String> refusals;
    private final SortedMap<String, String> refusalById;
    private final String fingerprint;
    private final CollisionGroupRegistry collisionGroups;
    private final PhysicsMaterials physicsMaterials;
    private final TireProfiles tires;
    private final VehicleExtensions extensions;
    private final List<String> warnings;
    private final SortedMap<String, List<String>> ignored;

    private DefinitionRegistry(
            SortedMap<String, Definition> definitions,
            Map<Long, Definition> byHash,
            List<String> refusals,
            SortedMap<String, String> refusalById,
            CollisionGroupRegistry collisionGroups,
            PhysicsMaterials physicsMaterials,
            TireProfiles tires,
            VehicleExtensions extensions,
            List<String> warnings,
            SortedMap<String, List<String>> ignored) {
        this.definitions = definitions;
        this.byHash = byHash;
        this.refusals = List.copyOf(refusals);
        this.refusalById = Collections.unmodifiableSortedMap(new TreeMap<>(refusalById));
        this.fingerprint = fingerprintOf(definitions);
        this.collisionGroups = collisionGroups;
        this.physicsMaterials = physicsMaterials;
        this.tires = tires;
        this.extensions = extensions;
        this.warnings = List.copyOf(warnings);
        this.ignored = Collections.unmodifiableSortedMap(new TreeMap<>(ignored));
    }

    /** {@return une registry vide, avant tout rechargement} */
    public static DefinitionRegistry empty() {
        return new DefinitionRegistry(
                new TreeMap<>(), new HashMap<>(), List.of(), new TreeMap<>(), CollisionGroupRegistry.empty(),
                PhysicsMaterials.empty(), TireProfiles.empty(), VehicleExtensions.NONE, List.of(), new TreeMap<>());
    }

    /**
     * Charge les definitions d'une source.
     *
     * @param source ressources sous {@link #PREFIX}
     * @param rules ce que la validation consulte hors du document
     * @return la registry, definitions refusées exclues
     */
    public static DefinitionRegistry load(AssetSource source, DefinitionRules rules) {
        return load(source, rules, DefinitionIds::hash);
    }

    /**
     * Charge les definitions avec une empreinte donnée.
     *
     * <p>Deux identifiants distincts de même empreinte FNV-1a 64 bits sont
     * rarissimes, et introuvables pour un test ; celui-ci fournit la sienne.
     *
     * @param source ressources sous {@link #PREFIX}
     * @param rules ce que la validation consulte hors du document
     * @param hasher empreinte d'un identifiant
     * @return la registry, definitions refusées exclues
     */
    static DefinitionRegistry load(
            AssetSource source, DefinitionRules rules, ToLongFunction<String> hasher) {
        SortedMap<String, Definition> accepted = new TreeMap<>();
        List<String> refusals = new ArrayList<>();
        SortedMap<String, String> refusalById = new TreeMap<>();

        for (String location : source.list()) {
            if (!rules.examplesEnabled() && location.startsWith(EXAMPLES)) {
                // Désactivée, une definition de démonstration est absente, pas
                // fautive : aucun refus, comme si aucun pack ne la portait.
                continue;
            }
            try {
                Definition definition = read(location, source.read(location), rules);
                accepted.put(definition.id(), definition);
            } catch (DefinitionException refusal) {
                refuse(refusals, refusalById, location, refusal.codeName() + " " + location + " — "
                        + refusal.path() + " : " + refusal.getMessage());
            } catch (IOException failure) {
                refuse(refusals, refusalById, location, "E-7001 " + location + " — illisible : "
                        + failure.getMessage());
            }
        }

        // E-3010 : deux identifiants de même empreinte. Le NBT d'une assembly ne
        // porte que l'empreinte (axion:def) ; garder l'une des deux ferait
        // recharger une entité avec la definition de l'autre. Les deux sont
        // refusées, et l'auteur renomme.
        Map<Long, String> first = new HashMap<>();
        Set<String> colliding = new TreeSet<>();
        for (Definition definition : accepted.values()) {
            String other = first.putIfAbsent(hasher.applyAsLong(definition.id()), definition.id());
            if (other != null) {
                colliding.add(other);
                colliding.add(definition.id());
            }
        }
        for (String id : colliding) {
            Definition definition = accepted.remove(id);
            refuse(refusals, refusalById, definition.location(), "E-3010 " + definition.location()
                    + " — $ : empreinte d'identifiant partagée avec une autre definition ; renommer l'une des deux");
        }

        Map<Long, Definition> byHash = new HashMap<>();
        for (Definition definition : accepted.values()) {
            byHash.put(hasher.applyAsLong(definition.id()), definition);
        }
        List<String> warnings = new ArrayList<>();
        // ADR-175 D3 : une definition peut en remplacer une autre — une assembly sauvegardée sous l'ancien identifiant s'y
        // relie. Une definition qui porte encore cet identifiant le garde ; de deux qui remplacent la même, la
        // première par identifiant l'emporte.
        for (Definition definition : accepted.values()) {
            for (String replaced : Revisions.of(definition.root()).replaces()) {
                Definition holder = byHash.putIfAbsent(hasher.applyAsLong(replaced), definition);
                if (holder != null && holder != definition) {
                    warnings.add(definition.location() + " — $.replaces : « " + replaced + " » est déjà "
                            + (holder.id().equals(replaced) ? "l'identifiant d'une definition chargée"
                                    : "remplacée par " + holder.id()) + " ; ce remplacement est ignoré");
                }
            }
        }
        for (Definition definition : accepted.values()) {
            materialWarnings(definition, rules.physicsMaterials(), warnings);
            tireWarnings(definition, rules.tires(), warnings);
            unjudgedWarnings(definition, rules.extensions(), warnings);
            handlerWarnings(definition, rules.extensions(), warnings);
            renderWarnings(definition, warnings);
            animationWarnings(definition, warnings);
            deformationWarnings(definition, warnings);
        }
        SortedMap<String, List<String>> ignored = new TreeMap<>();
        for (Definition definition : accepted.values()) {
            List<String> lines = ignoredWarnings(definition);
            if (!lines.isEmpty()) {
                ignored.put(definition.id(), lines);
                warnings.addAll(lines);
            }
        }
        return new DefinitionRegistry(accepted, byHash, refusals, refusalById, rules.collisionGroups(),
                rules.physicsMaterials(), rules.tires(), rules.extensions(), warnings, ignored);
    }

    /**
     * ADR-204 D1, R-1096 : avant le schéma 12, une definition sans roue charge avec les blocs que rien n'exécute ;
     * chacun est nommé, pour que son auteur le sache (CAP-42).
     */
    private static List<String> ignoredWarnings(Definition definition) {
        return VehicleSpec.ignoredBlocks(definition.root()).stream()
                .map(path -> definition.location() + " — " + path + " : bloc ignoré, la definition ne déclare pas de"
                        + " roue et n'est donc pas un véhicule au schéma " + definition.schema()
                        + " ; il est sans effet (ADR-204)")
                .toList();
    }

    /**
     * {@return les lignes des blocs ignorés des definitions chargées, dans l'ordre des identifiants} Elles sont aussi
     * parmi les avertissements.
     */
    public List<String> ignoredBlocks() {
        return ignored.values().stream().flatMap(List::stream).toList();
    }

    /**
     * {@return les lignes des blocs ignorés d'une definition, vide si elle n'en a pas}
     *
     * @param id identifiant
     */
    public List<String> ignoredBlocks(String id) {
        return ignored.getOrDefault(id, List.of());
    }

    /**
     * R-1032 : un matériau que le registre ne déclare pas prend l'acier générique, avec un
     * avertissement — la definition n'est pas refusée. Les deux champs du schéma 1 qui nomment un
     * matériau : {@code parts[].material} et {@code particles[].material}.
     */
    private static void materialWarnings(
            Definition definition, PhysicsMaterials materials, List<String> warnings) {
        for (String list : List.of("parts", "particles")) {
            if (!(definition.root().get(list) instanceof JsonArray entries)) {
                continue;
            }
            for (int index = 0; index < entries.size(); index++) {
                if (entries.get(index) instanceof JsonObject entry
                        && entry.get("material") instanceof JsonPrimitive named
                        && !materials.knows(named.getAsString())) {
                    warnings.add(definition.location() + " — $." + list + "[" + index
                            + "].material : matériau « " + named.getAsString() + " » non déclaré ;"
                            + " l'acier générique en tient lieu (R-1032)");
                }
            }
        }
    }

    /**
     * ADR-216, Q2 : {@code animations.<nom>.drives_joint} est accepté ; avant le schéma 21 il n'est pas exécuté (R-932) et la
     * definition le dit plutôt que de laisser attendre une porte menée par son animation. Le schéma 21 l'exécute (ADR-242).
     */
    private static void animationWarnings(Definition definition, List<String> warnings) {
        if (!(definition.root().get("animations") instanceof JsonObject animations)
                || definition.root().get("schema") instanceof JsonPrimitive schema
                        && schema.isNumber() && schema.getAsInt() >= SCHEMA_TWENTY_ONE) {
            return;
        }
        for (Map.Entry<String, JsonElement> entry : animations.entrySet()) {
            if (entry.getValue() instanceof JsonObject animation
                    && animation.get("drives_joint") instanceof JsonPrimitive joint) {
                warnings.add(definition.location() + " — $.animations." + entry.getKey() + ".drives_joint : « "
                        + joint.getAsString() + " » : le schéma " + SCHEMA_TWENTY_ONE + " l'exécute (R-932) ; à ce schéma,"
                        + " l'animation ne mène pas le joint");
            }
        }
    }

    /**
     * Ce qu'une definition écrit de sa casse et qui n'agira pas : un collider ou un mesh d'étape à un schéma qui ne les exécute pas,
     * ou sans santé (R-1232, R-1275), les os pilotés par le champ avant le schéma 22 (R-1260), et toute clé qu'un jalon à venir
     * livrera ({@link DeferredKeys}).
     */
    private static void deformationWarnings(Definition definition, List<String> warnings) {
        String at = definition.location() + " — ";
        PartVariants.warn(definition.root(), (path, reason) -> warnings.add(at + path + " : " + reason));
        if (!PartVariants.executed(definition.root()) && DeformBones.any(definition.root())) {
            warnings.add(at + "$.deformation.extras.bones : le schéma " + DeformBones.FIRST_SCHEMA
                    + " l'exécute (R-1260) ; à ce schéma, sans effet");
        }
        DeferredKeys.warnings(definition.root()).forEach(line -> warnings.add(at + line));
    }

    /**
     * R-1785 : {@code render.shadow} ({@code map}, {@code contact}) et {@code render.decals} sont acceptés et pas encore
     * livrés (M9) ; la definition le dit plutôt que de laisser attendre un effet.
     */
    private static void renderWarnings(Definition definition, List<String> warnings) {
        if (!(definition.root().get("render") instanceof JsonObject render)) {
            return;
        }
        String absent = " : pas encore livré (M9), sans effet";
        if (render.get("shadow") instanceof JsonPrimitive shadow && !"none".equals(shadow.getAsString())) {
            warnings.add(definition.location() + " — $.render.shadow : « " + shadow.getAsString() + " »" + absent);
        }
        if (render.get("decals") instanceof JsonPrimitive decals && decals.getAsBoolean()) {
            warnings.add(definition.location() + " — $.render.decals" + absent);
        }
    }

    /**
     * CAP-42 : hors jeu, le code des mods n'est pas chargé. Ce qui en dépend — contrôleur, widget, paramètre d'addon
     * borné par {@code tuning} — n'a pas été jugé, et la vérification le dit plutôt que de le taire ou de le refuser.
     */
    private static void unjudgedWarnings(Definition definition, VehicleExtensions extensions, List<String> warnings) {
        if (!extensions.codeAbsent()) {
            return;
        }
        String cause = " non vérifié : le code de son mod ne se charge pas hors jeu ; il se juge au chargement en jeu";
        List<String> controllers = Tuning.controllers(definition.root());
        for (int index = 0; index < controllers.size(); index++) {
            if (extensions.controller(controllers.get(index)).isEmpty()) {
                warnings.add(definition.location() + " — $.vehicle.controllers[" + index + "] : contrôleur « "
                        + controllers.get(index) + " »" + cause);
            }
        }
        List<String> widgets = widgets(definition.root());
        for (int index = 0; index < widgets.size(); index++) {
            if (extensions.widget(widgets.get(index)).isEmpty()) {
                warnings.add(definition.location() + " — $.dashboard.widgets[" + index + "] : widget « "
                        + widgets.get(index) + " »" + cause);
            }
        }
        for (DefinitionChecker.SourceReference source : DefinitionChecker.addonSources(definition.root())) {
            if (extensions.addonSource(source.id()).isEmpty()) {
                warnings.add(definition.location() + " — " + source.path() + " : source « " + source.id()
                        + " » non vérifiée : le code de son mod ne se charge pas hors jeu ; elle se juge au chargement en"
                        + " jeu");
            }
        }
        for (DefinitionChecker.SourceReference channel : DefinitionChecker.addonChannels(definition.root())) {
            if (extensions.addonChannel(channel.id()).isEmpty()) {
                warnings.add(definition.location() + " — " + channel.path() + " : canal « " + channel.id()
                        + " » non vérifié : le code de son mod ne se charge pas hors jeu ; il se juge au chargement en"
                        + " jeu");
            }
        }
        for (DefinitionSections.Located found : DefinitionSections.located(definition.id(), definition.root())) {
            warnings.add(definition.location() + " — " + found.path() + " : section « " + found.section().key() + " » "
                    + "non vérifiée : le code de son mod ne se charge pas hors jeu ; s'il la valide, elle se juge au"
                    + " chargement en jeu");
        }
        Tuning table = Tuning.of(definition.id(), definition.root(), extensions);
        for (String name : Tuning.namedParameters(definition.root())) {
            if (table.indexOf(name) < 0) {
                warnings.add(definition.location() + " — $.tuning : paramètre « " + name + " »" + cause);
            }
        }
    }

    /**
     * ADR-174 D6, CAP-38 : une action ou une interaction d'addon que rien n'enregistre avertit, sans refuser la
     * definition — elle ne fera rien ; hors jeu, elle n'a pas pu être jugée (CAP-42). {@code open_container} sans mod
     * qui l'enregistre avertit de même.
     */
    private static void handlerWarnings(Definition definition, VehicleExtensions extensions, List<String> warnings) {
        String absent = extensions.codeAbsent()
                ? " non vérifiée : le code de son mod ne se charge pas hors jeu ; elle se juge au chargement en jeu"
                : " : aucun mod ne l'enregistre, elle ne fera rien (ADR-174 D6)";
        for (Named named : namedHandlers(definition.root())) {
            boolean known = named.interaction() ? extensions.interaction(named.id()).isPresent()
                    : extensions.action(named.id()).isPresent();
            if (!known) {
                warnings.add(definition.location() + " — " + named.path() + " : "
                        + (named.interaction() ? "interaction" : "action") + " « " + named.id() + " »" + absent);
            }
        }
        if (!extensions.codeAbsent() && extensions.container().isEmpty()
                && definition.root().get("interaction") instanceof JsonArray interactions) {
            for (int index = 0; index < interactions.size(); index++) {
                if (interactions.get(index) instanceof JsonObject interaction
                        && interaction.get("action") instanceof JsonPrimitive action
                        && "open_container".equals(action.getAsString())) {
                    warnings.add(definition.location() + " — $.interaction[" + index + "] : « open_container » : aucun"
                            + " mod n'enregistre l'interaction open_container, elle ne fera rien (ADR-174 D6)");
                }
            }
        }
    }

    /**
     * Une action ou une interaction d'addon qu'une definition nomme.
     *
     * @param id son identifiant
     * @param path son chemin
     * @param interaction vrai pour une interaction, faux pour une action
     */
    private record Named(String id, String path, boolean interaction) {}

    /** {@return les actions et les interactions d'addon qu'une definition nomme, dans l'ordre du document} */
    private static List<Named> namedHandlers(JsonObject root) {
        List<Named> found = new ArrayList<>();
        if (!(root.get("interaction") instanceof JsonArray interactions)) {
            return found;
        }
        for (int index = 0; index < interactions.size(); index++) {
            if (!(interactions.get(index) instanceof JsonObject interaction)) {
                continue;
            }
            String path = "$.interaction[" + index + "]";
            if (interaction.get("action") instanceof JsonPrimitive action && isId(action.getAsString())) {
                found.add(new Named(action.getAsString(), path + ".action", true));
            }
            if (interaction.get("actions") instanceof JsonArray steps) {
                for (int step = 0; step < steps.size(); step++) {
                    if (steps.get(step) instanceof JsonObject object) {
                        for (String key : object.keySet()) {
                            if (isId(key)) {
                                found.add(new Named(key, path + ".actions[" + step + "]", false));
                            }
                        }
                    }
                }
            }
        }
        return found;
    }

    /** ADR-159 Q1 : comme un matériau, un pneu non déclaré avertit, et le pneu générique en tient lieu. */
    private static void tireWarnings(Definition definition, TireProfiles tires, List<String> warnings) {
        if (!(definition.root().get("wheels") instanceof JsonArray wheels)) {
            return;
        }
        for (int index = 0; index < wheels.size(); index++) {
            if (wheels.get(index) instanceof JsonObject wheel
                    && wheel.get("tire") instanceof JsonPrimitive named
                    && !tires.knows(named.getAsString())) {
                warnings.add(definition.location() + " — $.wheels[" + index + "].tire : pneu « "
                        + named.getAsString() + " » non déclaré ; le pneu générique en tient lieu");
            }
        }
    }

    /**
     * Lit et valide une definition.
     *
     * @param location ressource, {@code <ns>:axion/definitions/<chemin>.json}
     * @param content contenu du fichier
     * @param rules ce que la validation consulte hors du document
     * @return la definition acceptée
     * @throws DefinitionException au premier refus
     */
    static Definition read(String location, byte[] content, DefinitionRules rules)
            throws DefinitionException {
        String id = idOf(location);
        JsonElement parsed = StrictJson.parse(content);
        if (!parsed.isJsonObject()) {
            throw DefinitionException.invalid("$", "une definition est un objet JSON");
        }
        JsonObject root = parsed.getAsJsonObject();

        int schema = schemaOf(root);
        String asset = assetOf(root, rules);
        AssemblyKind kind = kindOf(root, rules);

        // Étapes 2 et 3 : structure du schéma et références internes.
        List<DefinitionChecker.Issue> issues = DefinitionChecker.check(root, rules.extensions());
        if (!issues.isEmpty()) {
            throw DefinitionException.fromIssues(issues);
        }
        collisionGroupsOf(root, rules.collisionGroups());
        controllersOf(root, rules.extensions());
        widgetsOf(root, rules.extensions());
        sectionsOf(id, root, rules.extensions());

        // ADR-162 D4 : l'empreinte porte sur la forme canonique, pas sur les octets du fichier. Elle est celle de ce que
        // l'auteur a écrit : l'échelle (ADR-188 D6) est appliquée ensuite, et une definition à l'échelle 0,5 se reconnaît
        // à sa révision et à son empreinte, non à ses mètres.
        return new Definition(id, location, schema, asset, kind, DefinitionScale.apply(root), CanonicalJson.sha256(root));
    }

    /**
     * R-980, ADR-132 A1 : chaque groupe de collision nommé est réservé ou déclaré par le registre.
     * Le schéma a déjà vérifié la forme des noms ; il reste à savoir s'ils existent.
     */
    private static void collisionGroupsOf(JsonObject root, CollisionGroupRegistry groups)
            throws DefinitionException {
        if (!(root.get("physics") instanceof JsonObject physics)) {
            return;
        }
        String at = StrictJson.member("$", "physics");
        if (physics.get("collision_group") instanceof JsonPrimitive group) {
            knownGroup(group.getAsString(), StrictJson.member(at, "collision_group"), groups);
        }
        if (physics.get("collides_with") instanceof JsonArray list) {
            String path = StrictJson.member(at, "collides_with");
            for (int index = 0; index < list.size(); index++) {
                knownGroup(list.get(index).getAsString(), path + "[" + index + "]", groups);
            }
        }
    }

    /** ADR-167 D9 : chaque contrôleur nommé est enregistré par un mod. */
    private static void controllersOf(JsonObject root, VehicleExtensions extensions) throws DefinitionException {
        if (extensions.codeAbsent()) {
            return;
        }
        List<String> controllers = Tuning.controllers(root);
        for (int index = 0; index < controllers.size(); index++) {
            if (extensions.controller(controllers.get(index)).isEmpty()) {
                throw DefinitionException.invalid("$.vehicle.controllers[" + index + "]", "contrôleur « "
                        + controllers.get(index) + " » inconnu ; aucun mod ne l'enregistre (ADR-167 D9)");
            }
        }
    }

    /** ADR-170 D6 : chaque widget nommé par le tableau de bord est enregistré par un mod. */
    private static void widgetsOf(JsonObject root, VehicleExtensions extensions) throws DefinitionException {
        if (extensions.codeAbsent()) {
            return;
        }
        List<String> widgets = widgets(root);
        for (int index = 0; index < widgets.size(); index++) {
            if (extensions.widget(widgets.get(index)).isEmpty()) {
                throw DefinitionException.invalid("$.dashboard.widgets[" + index + "]", "widget « "
                        + widgets.get(index) + " » inconnu ; aucun mod ne l'enregistre (ADR-170 D6)");
            }
        }
    }

    /** ADR-190 D4 : chaque section d'extension passe au validateur de son mod, s'il en a enregistré un. */
    private static void sectionsOf(String id, JsonObject root, VehicleExtensions extensions)
            throws DefinitionException {
        for (DefinitionSections.Located found : DefinitionSections.located(id, root)) {
            Optional<SectionValidator> validator = extensions.sectionValidator(found.owner());
            if (validator.isEmpty()) {
                continue;
            }
            Optional<String> refusal;
            try {
                refusal = Objects.requireNonNull(validator.get().refusal(found.section()), "réponse nulle");
            } catch (RuntimeException | LinkageError | StackOverflowError failure) {
                throw DefinitionException.invalid(found.path(), "section refusée : le validateur du mod « "
                        + found.owner() + " » a échoué (" + failure + ")");
            }
            if (refusal.isPresent()) {
                throw DefinitionException.invalid(found.path(), "section refusée par le mod « " + found.owner()
                        + " » : " + refusal.get() + " (ADR-190 D4)");
            }
        }
    }

    /** {@return les widgets que le tableau de bord d'une definition nomme, dans son ordre} */
    private static List<String> widgets(JsonObject root) {
        List<String> found = new ArrayList<>();
        if (root.get("dashboard") instanceof JsonObject dashboard && dashboard.get("widgets") instanceof JsonArray list) {
            list.forEach(widget -> found.add(widget.getAsString()));
        }
        return found;
    }

    private static void knownGroup(String name, String path, CollisionGroupRegistry groups)
            throws DefinitionException {
        if (!groups.knows(name)) {
            throw DefinitionException.invalid(path, "groupe de collision « " + name
                    + " » inconnu ; aucun mod ne le déclare sous <ns>:" + CollisionGroupRegistry.PREFIX
                    + " (ADR-162)");
        }
    }

    /** {@return vrai si la valeur est un identifiant de ressource {@code <ns>:<chemin>}} */
    static boolean isId(String value) {
        int colon = value.indexOf(':');
        return colon > 0
                && NAMESPACE.matcher(value.substring(0, colon)).matches()
                && RESOURCE_PATH.matcher(value.substring(colon + 1)).matches();
    }

    /**
     * {@return l'identifiant d'une definition}
     *
     * <p>{@code mymod:axion/definitions/vehicles/pickup.json} donne
     * {@code mymod:vehicles/pickup}.
     *
     * @param location ressource d'origine
     * @throws DefinitionException si la ressource n'est pas une definition
     */
    static String idOf(String location) throws DefinitionException {
        int colon = location.indexOf(':');
        String namespace = colon < 0 ? "" : location.substring(0, colon);
        String path = colon < 0 ? "" : location.substring(colon + 1);
        if (!path.startsWith(PREFIX)
                || !path.endsWith(EXTENSION)
                || path.length() <= PREFIX.length() + EXTENSION.length()) {
            throw DefinitionException.invalid(
                    "$", "ressource hors de <ns>:" + PREFIX + "<nom>" + EXTENSION);
        }
        return namespace + ":" + path.substring(PREFIX.length(), path.length() - EXTENSION.length());
    }

    /** R-1780 : {@code schema} obligatoire, entier, et connu. */
    private static int schemaOf(JsonObject root) throws DefinitionException {
        JsonElement value = root.get("schema");
        if (value == null) {
            throw DefinitionException.invalid("$.schema", "champ obligatoire");
        }
        BigDecimal number = integer(value);
        if (number == null) {
            throw DefinitionException.invalid("$.schema", "attendu un entier");
        }
        if (number.compareTo(BigDecimal.valueOf(SCHEMA)) != 0
                && number.compareTo(BigDecimal.valueOf(SCHEMA_TWO)) != 0
                && number.compareTo(BigDecimal.valueOf(SCHEMA_THREE)) != 0
                && number.compareTo(BigDecimal.valueOf(SCHEMA_FOUR)) != 0
                && number.compareTo(BigDecimal.valueOf(SCHEMA_FIVE)) != 0
                && number.compareTo(BigDecimal.valueOf(SCHEMA_SIX)) != 0
                && number.compareTo(BigDecimal.valueOf(SCHEMA_SEVEN)) != 0
                && number.compareTo(BigDecimal.valueOf(SCHEMA_EIGHT)) != 0
                && number.compareTo(BigDecimal.valueOf(SCHEMA_NINE)) != 0
                && number.compareTo(BigDecimal.valueOf(SCHEMA_TEN)) != 0
                && number.compareTo(BigDecimal.valueOf(SCHEMA_ELEVEN)) != 0
                && number.compareTo(BigDecimal.valueOf(SCHEMA_TWELVE)) != 0
                && number.compareTo(BigDecimal.valueOf(SCHEMA_THIRTEEN)) != 0
                && number.compareTo(BigDecimal.valueOf(SCHEMA_FOURTEEN)) != 0
                && number.compareTo(BigDecimal.valueOf(SCHEMA_FIFTEEN)) != 0
                && number.compareTo(BigDecimal.valueOf(SCHEMA_SIXTEEN)) != 0
                && number.compareTo(BigDecimal.valueOf(SCHEMA_SEVENTEEN)) != 0
                && number.compareTo(BigDecimal.valueOf(SCHEMA_EIGHTEEN)) != 0
                && number.compareTo(BigDecimal.valueOf(SCHEMA_NINETEEN)) != 0
                && number.compareTo(BigDecimal.valueOf(SCHEMA_TWENTY)) != 0
                && number.compareTo(BigDecimal.valueOf(SCHEMA_TWENTY_ONE)) != 0
                && number.compareTo(BigDecimal.valueOf(SCHEMA_TWENTY_TWO)) != 0) {
            throw DefinitionException.unknownSchema(
                    "$.schema", "version " + number.toPlainString() + " inconnue, seules "
                            + SCHEMA + ", " + SCHEMA_TWO + ", " + SCHEMA_THREE + ", " + SCHEMA_FOUR + ", " + SCHEMA_FIVE
                            + ", " + SCHEMA_SIX + ", " + SCHEMA_SEVEN + ", " + SCHEMA_EIGHT + ", " + SCHEMA_NINE
                            + ", " + SCHEMA_TEN + ", " + SCHEMA_ELEVEN + ", " + SCHEMA_TWELVE + ", "
                            + SCHEMA_THIRTEEN + ", " + SCHEMA_FOURTEEN + ", " + SCHEMA_FIFTEEN + ", " + SCHEMA_SIXTEEN
                            + ", " + SCHEMA_SEVENTEEN + ", " + SCHEMA_EIGHTEEN + ", " + SCHEMA_NINETEEN + ", " + SCHEMA_TWENTY
                            + ", " + SCHEMA_TWENTY_ONE + " et " + SCHEMA_TWENTY_TWO
                            + " sont lues");
        }
        return number.intValueExact();
    }

    /**
     * {@code asset} : {@code <ns>:<chemin>}, qui désigne
     * {@code <ns>:axion/<chemin>} (ADR-109, point 3).
     */
    private static String assetOf(JsonObject root, DefinitionRules rules)
            throws DefinitionException {
        String value = string(root, "asset");
        int colon = value.indexOf(':');
        if (colon <= 0) {
            // Pas d'espace de noms implicite : `models/x.glb` ne dirait pas si
            // l'auteur pensait au sien ou à celui de Minecraft.
            throw DefinitionException.invalid(
                    "$.asset", "attendu <ns>:<chemin>, espace de noms compris");
        }
        String namespace = value.substring(0, colon);
        String path = value.substring(colon + 1);
        if (!NAMESPACE.matcher(namespace).matches() || !RESOURCE_PATH.matcher(path).matches()) {
            throw DefinitionException.invalid(
                    "$.asset", "caractères admis : [a-z0-9_.-] pour l'espace de noms, "
                            + "[a-z0-9/._-] pour le chemin");
        }
        if (path.startsWith("axion/")) {
            throw DefinitionException.invalid(
                    "$.asset", "le chemin est relatif à axion/ : écrire " + namespace + ":"
                            + path.substring("axion/".length()));
        }
        String resolved = namespace + ":axion/" + path;
        if (!rules.assetExists().test(resolved)) {
            throw DefinitionException.invalid("$.asset", "modèle introuvable : " + resolved);
        }
        return resolved;
    }

    /** {@code kind} : genre connu, et module actif pour un véhicule (§24.1). */
    private static AssemblyKind kindOf(JsonObject root, DefinitionRules rules)
            throws DefinitionException {
        String value = string(root, "kind");
        AssemblyKind kind = AssemblyKind.fromJson(value)
                .orElseThrow(() -> DefinitionException.invalid(
                        "$.kind", "genre « " + value + " » inconnu ; admis : "
                                + AssemblyKind.allowed()));
        if (kind == AssemblyKind.VEHICLE && !rules.vehiclesEnabled()) {
            throw DefinitionException.invalid(
                    "$.kind", "le module vehicles est désactivé (modules.vehicles)");
        }
        return kind;
    }

    /** {@return la chaîne d'un champ obligatoire} */
    private static String string(JsonObject root, String key) throws DefinitionException {
        String path = StrictJson.member("$", key);
        JsonElement value = root.get(key);
        if (value == null) {
            throw DefinitionException.invalid(path, "champ obligatoire");
        }
        if (!(value instanceof JsonPrimitive primitive) || !primitive.isString()) {
            throw DefinitionException.invalid(path, "attendu une chaîne");
        }
        return primitive.getAsString();
    }

    /** {@return la valeur entière d'un élément, ou {@code null}} */
    private static BigDecimal integer(JsonElement value) {
        if (!(value instanceof JsonPrimitive primitive) || !primitive.isNumber()) {
            return null;
        }
        BigDecimal number = primitive.getAsBigDecimal();
        return number.stripTrailingZeros().scale() <= 0 ? number : null;
    }

    /**
     * Empreinte de la registry : identifiants et empreintes de leurs formes
     * canoniques, dans l'ordre des identifiants.
     *
     * <p>C'est elle que le serveur comparera au login (R-1640) : deux registries
     * de même contenu ont la même empreinte, quel que soit l'ordre dans lequel
     * les packs ont été énumérés.
     */
    private static String fingerprintOf(SortedMap<String, Definition> definitions) {
        MessageDigest digest = digest();
        for (Map.Entry<String, Definition> entry : definitions.entrySet()) {
            digest.update(entry.getKey().getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(entry.getValue().sha256().getBytes(StandardCharsets.US_ASCII));
            digest.update((byte) 0);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            // SHA-256 fait partie des algorithmes que toute JVM doit fournir.
            throw new IllegalStateException(impossible);
        }
    }

    /**
     * {@return cette registry sans les definitions que leur compilation a refusées (étape 4 de C-27,
     * ADR-156 D5)} Chacune rejoint les refus, sa ligne à la suite de ceux du chargement : une
     * assembly qui la nomme reste inerte et intacte (R-704), comme si elle n'avait jamais été
     * acceptée. Les textes que le réseau envoie ne changent pas : chaque côté juge contre ses propres
     * assets.
     *
     * @param refused la ligne de refus de chaque definition refusée, par identifiant
     */
    public DefinitionRegistry without(SortedMap<String, String> refused) {
        if (refused.isEmpty()) {
            return this;
        }
        SortedMap<String, Definition> kept = new TreeMap<>(definitions);
        Map<Long, Definition> hashes = new HashMap<>(byHash);
        List<String> lines = new ArrayList<>(refusals);
        SortedMap<String, String> byId = new TreeMap<>(refusalById);
        SortedMap<String, List<String>> stillIgnored = new TreeMap<>(ignored);
        List<String> stillWarned = new ArrayList<>(warnings);
        for (Map.Entry<String, String> refusal : refused.entrySet()) {
            Definition removed = kept.remove(refusal.getKey());
            if (removed != null) {
                hashes.values().removeIf(definition -> definition == removed);
                lines.add(refusal.getValue());
                byId.put(refusal.getKey(), refusal.getValue());
                List<String> gone = stillIgnored.remove(refusal.getKey());
                if (gone != null) {
                    stillWarned.removeAll(gone);
                }
            }
        }
        return new DefinitionRegistry(kept, hashes, lines, byId, collisionGroups, physicsMaterials, tires, extensions,
                stillWarned, stillIgnored);
    }

    /**
     * {@return une definition, ou vide}
     *
     * @param id identifiant
     */
    public Optional<Definition> get(String id) {
        return Optional.ofNullable(definitions.get(id));
    }

    /**
     * {@return la definition d'un identifiant 64 bits, ou vide}
     *
     * @param hash empreinte, telle que {@code axion:def} la porte
     */
    public Optional<Definition> byHash(long hash) {
        return Optional.ofNullable(byHash.get(hash));
    }

    /**
     * {@return l'identifiant sous lequel une assembly de cet identifiant se lit : le sien tant qu'une definition le
     * porte ; sinon celui de la definition qui le remplace (ADR-175 D3) ; le sien encore, sans l'une ni l'autre}
     *
     * @param id identifiant
     */
    public String current(String id) {
        return definitions.containsKey(id) ? id : byHash(DefinitionIds.hash(id)).map(Definition::id).orElse(id);
    }

    /** {@return les identifiants, triés} */
    public List<String> ids() {
        return List.copyOf(definitions.keySet());
    }

    /** {@return le nombre de definitions acceptées} */
    public int size() {
        return definitions.size();
    }

    /** {@return les refus, un par definition refusée} */
    public List<String> refusals() {
        return refusals;
    }

    /**
     * {@return la cause du refus d'une definition, telle que le journal l'écrit, ou vide si elle n'a pas été refusée}
     * (ADR-166 D2)
     *
     * @param id identifiant, {@code <ns>:<chemin>}
     */
    public Optional<String> refusal(String id) {
        return Optional.ofNullable(refusalById.get(id));
    }

    /** {@return les identifiants des definitions refusées, triés (CAP-42 : {@code /axion defs})} */
    public Set<String> refusedIds() {
        return refusalById.keySet();
    }

    /** Consigne un refus, et sous son identifiant quand la ressource en donne un. */
    private static void refuse(List<String> refusals, SortedMap<String, String> refusalById, String location,
            String line) {
        refusals.add(line);
        try {
            refusalById.put(idOf(location), line);
        } catch (DefinitionException horsDefinition) {
            // Une ressource hors de <ns>:axion/definitions/ n'a pas d'identifiant de definition : la ligne suffit.
        }
    }

    /** {@return les avertissements du chargement, un par matériau non déclaré (R-1032)} */
    public List<String> warnings() {
        return warnings;
    }

    /** {@return l'empreinte de la registry, en hexadécimal} */
    public String fingerprint() {
        return fingerprint;
    }

    /**
     * {@return le registre des groupes de collision contre lequel ces definitions ont été
     * validées} Leurs noms de groupes s'y résolvent tous (ADR-132 A1).
     */
    public CollisionGroupRegistry collisionGroups() {
        return collisionGroups;
    }

    /**
     * {@return les matériaux physiques contre lesquels ces definitions ont été validées} Leurs noms
     * de matériaux s'y résolvent, en acier générique pour un nom non déclaré (R-1032).
     */
    public PhysicsMaterials physicsMaterials() {
        return physicsMaterials;
    }

    /** {@return les pneus contre lesquels ces definitions ont été validées (ADR-159 Q1)} */
    public TireProfiles tires() {
        return tires;
    }

    /**
     * {@return les contrôleurs et paramètres d'addon contre lesquels ces definitions ont été validées (ADR-167 D9)}
     * Leurs contrôleurs s'y résolvent tous.
     */
    public VehicleExtensions extensions() {
        return extensions;
    }

    /**
     * {@return les mods dont ces definitions nomment un contrôleur ou un widget, triés} (ADR-167 D8, ADR-170 D6) : le
     * serveur les exige du client, comme les propriétaires de contenu (ADR-165).
     */
    public java.util.SortedSet<String> controllerOwners() {
        java.util.SortedSet<String> owners = new java.util.TreeSet<>();
        for (String controller : namedControllers()) {
            extensions.controller(controller).ifPresent(found -> owners.add(found.owner()));
        }
        // ADR-170 D6 : de même les mods des widgets que les tableaux de bord nomment.
        for (Definition definition : definitions.values()) {
            for (String widget : widgets(definition.root())) {
                extensions.widget(widget).ifPresent(found -> owners.add(found.owner()));
            }
            // ADR-190 D1 et D2 : de même les mods des sources et des canaux que les definitions nomment.
            for (DefinitionChecker.SourceReference source : DefinitionChecker.addonSources(definition.root())) {
                extensions.addonSource(source.id()).ifPresent(found -> owners.add(found.owner()));
            }
            for (DefinitionChecker.SourceReference channel : DefinitionChecker.addonChannels(definition.root())) {
                extensions.addonChannel(channel.id()).ifPresent(found -> owners.add(found.owner()));
            }
            // ADR-174 D6 : et ceux de leurs actions et interactions, open_container délégué compris.
            boolean container = false;
            for (Named named : namedHandlers(definition.root())) {
                (named.interaction() ? extensions.interaction(named.id()) : extensions.action(named.id()))
                        .ifPresent(found -> owners.add(found.owner()));
            }
            if (definition.root().get("interaction") instanceof JsonArray interactions) {
                for (JsonElement interaction : interactions) {
                    container |= interaction instanceof JsonObject object && object.get("action") instanceof JsonPrimitive
                            action && "open_container".equals(action.getAsString());
                }
            }
            if (container) {
                extensions.container().ifPresent(found -> owners.add(found.owner()));
            }
        }
        return owners;
    }

    /**
     * {@return les contrôleurs que ces definitions nomment, triés, chacun une fois} (ADR-167 Q7) : le serveur les
     * annonce au handshake, et refuse le client à qui l'un manque.
     */
    public java.util.SortedSet<String> namedControllers() {
        java.util.SortedSet<String> named = new java.util.TreeSet<>();
        for (Definition definition : definitions.values()) {
            named.addAll(Tuning.controllers(definition.root()));
        }
        return named;
    }
}
