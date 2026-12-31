package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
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
import dev.axion.definition.SchemaOne.SourceFamily;
import dev.axion.physics.AssemblyJoints;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Vérifie une definition contre le schéma 1 (C-27, étapes 2 et 3).
 *
 * <p>Toutes les fautes sont relevées, pas seulement la première : un auteur qui
 * corrige sa definition veut la liste, et en découvrir une par rechargement
 * transforme dix minutes de travail en une heure.
 *
 * <p>Aucune valeur n'est interprétée comme code (R-581) : les chaînes à
 * grammaire sont confrontées à leur liste fermée, jamais évaluées.
 */
final class DefinitionChecker {

    /**
     * Faute relevée.
     *
     * @param code code de l'ANNEXE A.1
     * @param path chemin JSON
     * @param message ce qui ne va pas
     */
    record Issue(int code, String path, String message) {}

    private record Reference(NameCategory category, String name, String path) {}

    /**
     * Une source d'addon qu'une definition nomme (ADR-190 D1).
     *
     * @param id son nom
     * @param path son chemin JSON
     */
    record SourceReference(String id, String path) {}

    private final List<SourceReference> addonSources = new ArrayList<>();
    /** Ce que les mods ont enregistré : de quoi juger une source d'addon. */
    private VehicleExtensions extensions = VehicleExtensions.NONE;

    /** Longueur maximale d'un nom, en octets (C-22). */
    static final int MAX_NAME_BYTES = 64;

    private final List<Issue> issues = new ArrayList<>();
    private final Map<NameCategory, Map<String, String>> declared =
            new EnumMap<>(NameCategory.class);
    private final List<Reference> references = new ArrayList<>();
    /**
     * Au schéma 7, les sources {@code var.<reste>} : le reste nomme une variable, ou {@code <nom>.<siège>} pour une
     * variable par siège (ADR-174 D2), ce qui ne se juge qu'avec toutes les variables et tous les sièges.
     */
    private final List<Reference> variableSources = new ArrayList<>();
    /** ADR-208 D4 : les sources {@code seat.<n>.look_*}, dont le siège doit demander le regard. */
    private final List<Reference> lookSources = new ArrayList<>();

    /** Version du schéma lu. */
    private int version = 1;

    private DefinitionChecker() {}

    /**
     * {@return les fautes d'une definition, dans l'ordre du document}
     *
     * @param root document, dont {@code schema}, {@code asset} et {@code kind}
     *     ont déjà été vérifiés
     */
    static List<Issue> check(JsonObject root) {
        return check(root, VehicleExtensions.NONE);
    }

    /**
     * {@return les fautes d'une definition, dans l'ordre du document}
     *
     * @param root document, dont {@code schema}, {@code asset} et {@code kind} ont déjà été vérifiés
     * @param extensions les contrôleurs et paramètres d'addon enregistrés : une plage peut nommer un paramètre d'addon
     */
    static List<Issue> check(JsonObject root, VehicleExtensions extensions) {
        DefinitionChecker checker = new DefinitionChecker();
        checker.extensions = extensions;
        checker.version = versionOf(root);
        checker.walk(SchemaOne.rootOf(checker.version), root, "$");
        checker.resolve();
        checker.checkLinks(root);
        checker.checkZoneParents(root);
        Damage.checkZones(root, checker::invalid);
        checker.checkSeats(root);
        checker.checkLookSources(root);
        checker.checkInteractions(root);
        checker.checkTriggers(root);
        checker.checkLayerWeights(root);
        checker.checkSensors(root);
        checker.checkRevisions(root);
        if (checker.version >= 2 && checker.issues.isEmpty()) {
            checker.checkJoints(root);
        }
        if (checker.version >= 3 && checker.issues.isEmpty()) {
            checker.checkVariables(root);
            if (checker.version >= 7) {
                checker.checkSeatScope(root);
            }
            if (checker.version >= DefinitionRegistry.SCHEMA_SIXTEEN) {
                checker.checkOccupantPoses(root);
            }
        }
        if (checker.issues.isEmpty()) {
            VehicleSpec.check(root, checker::invalid);
            VehicleItemSpec.check(root, checker::invalid);
        }
        if (checker.version >= 4 && checker.issues.isEmpty()) {
            Tuning.check(root, extensions, checker::invalid);
        }
        if (checker.version >= 5 && checker.issues.isEmpty()) {
            Cameras.check(root, checker::invalid);
        }
        if (checker.version >= 6 && checker.issues.isEmpty()) {
            Sockets.check(root, checker::invalid);
        }
        if (checker.version >= 9 && checker.issues.isEmpty()) {
            Couplings.check(root, checker::invalid);
        }
        if (checker.version >= DefinitionRegistry.SCHEMA_FIFTEEN && checker.issues.isEmpty()) {
            JointMotors.check(root, checker::invalid);
        }
        if (checker.version >= DefinitionRegistry.SCHEMA_SEVENTEEN && checker.issues.isEmpty()) {
            Loads.check(root, checker::invalid);
            Tracks.check(root, checker::invalid);
            ModelRails.check(root, checker::invalid);
        }
        if (checker.version >= DefinitionRegistry.SCHEMA_EIGHTEEN && checker.issues.isEmpty()) {
            Water.check(root, checker::invalid);
            Ballasts.check(root, checker::invalid);
            Foils.check(root, checker::invalid);
            Envelopes.check(root, checker::invalid);
            Rotors.check(root, checker::invalid);
            Thermals.check(root, checker::invalid);
            Wakes.check(root, checker::invalid);
            Intakes.check(root, checker::invalid);
            SeatGates.check(root, checker::invalid);
            SeatButtons.check(root, checker::invalid);
            SeatMouse.check(root, checker::invalid);
            MovingSurfaces.check(root, checker::invalid);
            LegCommands.check(root, checker::invalid);
            Retracts.check(root, checker::invalid);
        }
        if (checker.version >= DefinitionRegistry.SCHEMA_NINETEEN && checker.issues.isEmpty()) {
            Damage.check(root, checker::invalid);
        }
        if (checker.version >= DefinitionRegistry.SCHEMA_TWENTY && checker.issues.isEmpty()) {
            InitialState.check(root, checker::invalid);
        }
        if (checker.version >= DefinitionRegistry.SCHEMA_TWENTY_ONE && checker.issues.isEmpty()) {
            Follow.check(root, checker::invalid);
        }
        if (checker.version >= DefinitionRegistry.SCHEMA_TWENTY_TWO && checker.issues.isEmpty()) {
            DeformMorphTargets.check(root, checker::invalid);
            DeformBones.check(root, checker::invalid);
            PartVariants.check(root, checker::invalid);
        }
        return List.copyOf(checker.issues);
    }

    /**
     * Un nom qu'une definition donne à un élément de son asset, que le natif résout à la
     * compilation (étape 4 de C-27, ADR-156 D2).
     *
     * @param category {@link NameCategory#NODE}, {@link NameCategory#CLIP} ou {@link NameCategory#BONE}
     * @param name le nom
     * @param path son chemin JSON, pour le message d'un refus
     */
    record AssetReference(NameCategory category, String name, String path) {}

    /**
     * {@return les noms de nodes, de clips et d'os qu'une definition acceptée désigne, dans l'ordre
     * du document} Les meshes, les colliders et les régions n'en sont pas : l'asset ne garde pas leurs
     * noms, ou C-28 peut les générer (ADR-156, tranche 1).
     *
     * @param root document d'une definition acceptée aux étapes 1 à 3
     */
    static List<AssetReference> assetReferences(JsonObject root) {
        DefinitionChecker checker = new DefinitionChecker();
        checker.version = versionOf(root);
        checker.walk(SchemaOne.rootOf(checker.version), root, "$");
        List<AssetReference> found = new ArrayList<>();
        for (Reference reference : checker.references) {
            NameCategory category = reference.category();
            if (category == NameCategory.NODE || category == NameCategory.SOCKET_NODE
                    || category == NameCategory.CLIP || category == NameCategory.BONE) {
                found.add(new AssetReference(category, reference.name(), reference.path()));
            }
        }
        // ADR-171 D2 : au schéma 6, un socket sans node porte le nom de son node, qui a le rôle socket.
        if (checker.version >= 6 && root.get("sockets") instanceof JsonArray sockets) {
            for (int i = 0; i < sockets.size(); i++) {
                if (sockets.get(i) instanceof JsonObject socket && string(socket, "node") == null) {
                    found.add(new AssetReference(NameCategory.SOCKET_NODE, string(socket, "name"),
                            "$.sockets[" + i + "].name"));
                }
            }
        }
        // ADR-159 : une roue déclare son nom, qui est celui d'un node de l'asset.
        if (root.get("wheels") instanceof JsonArray wheels) {
            for (int i = 0; i < wheels.size(); i++) {
                if (wheels.get(i) instanceof JsonObject wheel && string(wheel, "node") != null) {
                    found.add(new AssetReference(NameCategory.NODE, string(wheel, "node"), "$.wheels[" + i + "].node"));
                }
            }
        }
        return List.copyOf(found);
    }

    /**
     * ADR-151 D3 : au schéma 2, chaque joint est cohérent avec son type (C-34). Sa forme est déjà
     * juste : la règle ne lit que des champs du bon type.
     */
    private void checkJoints(JsonObject root) {
        if (!(root.get("joints") instanceof JsonArray joints)) {
            return;
        }
        for (int i = 0; i < joints.size(); i++) {
            AssemblyJoints.Fault fault = AssemblyJoints.check(joints.get(i).getAsJsonObject());
            if (fault != null) {
                invalid("$.joints[" + i + "]." + fault.field(), fault.message());
            }
        }
    }

    private void walk(SchemaNode node, JsonElement value, String path) {
        if (node instanceof Any) {
            return;
        }
        if (node instanceof Nullable nullable) {
            if (!value.isJsonNull()) {
                walk(nullable.node(), value, path);
            }
            return;
        }
        if (node instanceof Obj object) {
            walkObject(object, value, path);
        } else if (node instanceof Arr array) {
            walkArray(array, value, path);
        } else if (node instanceof Dict dict) {
            walkDict(dict, value, path);
        } else if (node instanceof Text text) {
            if (value instanceof JsonPrimitive primitive && primitive.isString()) {
                text(text.rule(), primitive.getAsString(), path);
            } else {
                invalid(path, "attendu une chaîne");
            }
        } else if (node instanceof Num number) {
            walkNumber(number, value, path);
        } else if (node instanceof Bool) {
            if (!(value instanceof JsonPrimitive primitive) || !primitive.isBoolean()) {
                invalid(path, "attendu un booléen");
            }
        }
    }

    private void walkObject(Obj object, JsonElement value, String path) {
        if (!value.isJsonObject()) {
            invalid(path, "attendu un objet");
            return;
        }
        JsonObject members = value.getAsJsonObject();
        for (Map.Entry<String, JsonElement> member : members.entrySet()) {
            String child = StrictJson.member(path, member.getKey());
            Field field = object.fields().get(member.getKey());
            if (field == null && object.addons() != null && DefinitionRegistry.isId(member.getKey())) {
                // ADR-174 D6 : une clé qu'un mod enregistre, <modId>:<nom>.
                walk(object.addons(), member.getValue(), child);
            } else if (field == null) {
                invalid(child, "clé inconnue du schéma " + version);
            } else {
                walk(field.node(), member.getValue(), child);
            }
        }
        for (Map.Entry<String, Field> field : object.fields().entrySet()) {
            if (field.getValue().required() && !members.has(field.getKey())) {
                invalid(StrictJson.member(path, field.getKey()), "champ obligatoire");
            }
        }
    }

    private void walkArray(Arr array, JsonElement value, String path) {
        if (!value.isJsonArray()) {
            invalid(path, "attendu un tableau");
            return;
        }
        JsonArray items = value.getAsJsonArray();
        if (items.size() < array.min()) {
            invalid(path, "au moins " + array.min() + " élément(s), " + items.size() + " reçu(s)");
        }
        if (items.size() > array.max()) {
            String message = "au plus " + array.max() + " élément(s), " + items.size() + " reçu(s)";
            if (array.limit()) {
                // R-190 : un plafond d'assembly dépassé porte E-3050.
                issues.add(new Issue(DefinitionException.LIMIT, path, message));
            } else {
                invalid(path, message);
            }
        }
        for (int index = 0; index < items.size(); index++) {
            walk(array.item(), items.get(index), path + "[" + index + "]");
        }
    }

    private void walkDict(Dict dict, JsonElement value, String path) {
        if (!value.isJsonObject()) {
            invalid(path, "attendu un objet");
            return;
        }
        JsonObject members = value.getAsJsonObject();
        if (members.size() > dict.max()) {
            issues.add(new Issue(DefinitionException.LIMIT, path,
                    "au plus " + dict.max() + " entrée(s), " + members.size() + " reçue(s)"));
        }
        for (Map.Entry<String, JsonElement> member : members.entrySet()) {
            String child = StrictJson.member(path, member.getKey());
            text(dict.key(), member.getKey(), child);
            walk(dict.value(), member.getValue(), child);
        }
    }

    private void walkNumber(Num number, JsonElement value, String path) {
        if (!(value instanceof JsonPrimitive primitive) || !primitive.isNumber()) {
            invalid(path, "attendu un nombre");
            return;
        }
        BigDecimal exact = primitive.getAsBigDecimal();
        if (number.integer() && exact.stripTrailingZeros().scale() > 0) {
            invalid(path, "attendu un entier");
            return;
        }
        double real = exact.doubleValue();
        boolean belowMin = number.exclusiveMin() ? real <= number.min() : real < number.min();
        if (belowMin || real > number.max()) {
            invalid(path, exact.toPlainString() + " hors de " + bounds(number));
        }
    }

    private void text(TextRule rule, String value, String path) {
        if (rule instanceof TextRule.OneOf oneOf) {
            if (!oneOf.values().contains(value)) {
                invalid(path, "« " + value + " » inconnu ; admis : "
                        + String.join(", ", oneOf.values()));
            }
        } else if (rule instanceof TextRule.OneOfOrAddon oneOf) {
            if (!oneOf.values().contains(value) && !DefinitionRegistry.isId(value)) {
                invalid(path, "« " + value + " » inconnu ; admis : " + String.join(", ", oneOf.values())
                        + ", ou <modId>:<nom> d'un mod (ADR-174 D6)");
            }
        } else if (rule instanceof TextRule.OneOfOrChannel channels) {
            if (!channels.values().contains(value) && !DefinitionRegistry.isId(value)) {
                invalid(path, "« " + value + " » inconnu ; admis : " + String.join(", ", channels.values())
                        + ", ou <modId>:<nom> d'un canal de mod (ADR-190 D2)");
            }
        } else if (rule instanceof TextRule.Declares declares) {
            if (validName(value, path)) {
                Map<String, String> names =
                        declared.computeIfAbsent(declares.category(), key -> new LinkedHashMap<>());
                String first = names.putIfAbsent(value, path);
                if (first != null) {
                    invalid(path, "nom « " + value + " » déjà déclaré en " + first);
                }
            }
        } else if (rule instanceof TextRule.Refers refers) {
            if (validName(value, path)) {
                references.add(new Reference(refers.category(), value, path));
            }
        } else if (rule instanceof TextRule.Id) {
            id(value, path);
        } else if (rule instanceof TextRule.Word) {
            if (!dev.axion.physics.SpeedLimits.isWord(value)) {
                invalid(path, "« " + value + " » n'est pas un mot : [a-z0-9_]{1,32}, avec au besoin <ns>: devant");
            }
        } else if (rule instanceof TextRule.Source) {
            source(value, path);
        } else if (rule instanceof TextRule.CollisionGroup group) {
            if (!group.reserved().contains(value) && !DefinitionRegistry.isId(value)) {
                invalid(path, CollisionGroupRegistry.notAGroup(value));
            }
        }
    }

    /** ADR-109, point 7 : non vide, ASCII imprimable, 64 octets au plus. */
    private boolean validName(String value, String path) {
        if (value.isEmpty()) {
            invalid(path, "nom vide");
            return false;
        }
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (character < 0x20 || character > 0x7E) {
                invalid(path, "nom « " + value + " » hors de l'ASCII imprimable");
                return false;
            }
        }
        if (value.length() > MAX_NAME_BYTES) {
            invalid(path, "nom de " + value.length() + " octets, maximum " + MAX_NAME_BYTES);
            return false;
        }
        return true;
    }

    private void id(String value, String path) {
        if (!DefinitionRegistry.isId(value)) {
            invalid(path, "« " + value + " » n'est pas un identifiant <ns>:<chemin>");
        }
    }

    /**
     * {@return le schéma qu'une definition déclare} Le numéro a déjà été jugé (R-1780) : un schéma connu au-delà
     * du 1 se lit tel quel, tout le reste comme le 1.
     */
    private static int versionOf(JsonObject root) {
        if (root.get("schema") instanceof JsonPrimitive schema && schema.isNumber()) {
            double number = schema.getAsDouble();
            if (number == Math.rint(number) && number >= DefinitionRegistry.SCHEMA_TWO
                    && (number <= DefinitionRegistry.SCHEMA_NINETEEN
                            || number == DefinitionRegistry.SCHEMA_TWENTY
                            || number == DefinitionRegistry.SCHEMA_TWENTY_ONE
                            || number == DefinitionRegistry.SCHEMA_TWENTY_TWO)) {
                return (int) number;
            }
        }
        return DefinitionRegistry.SCHEMA;
    }

    /**
     * {@return les sources d'addon qu'une definition acceptée nomme, dans l'ordre du document}
     *
     * @param root document d'une definition acceptée aux étapes 1 à 3
     */
    static List<SourceReference> addonSources(JsonObject root) {
        DefinitionChecker checker = new DefinitionChecker();
        checker.extensions = VehicleExtensions.withoutCode();
        checker.version = versionOf(root);
        checker.walk(SchemaOne.rootOf(checker.version), root, "$");
        return List.copyOf(checker.addonSources);
    }

    /**
     * {@return les canaux d'addon qu'une definition acceptée nomme, dans l'ordre du document}
     *
     * @param root document d'une definition acceptée aux étapes 1 à 3
     */
    static List<SourceReference> addonChannels(JsonObject root) {
        List<SourceReference> found = new ArrayList<>();
        if (versionOf(root) >= 10 && root.get("procedural") instanceof JsonArray tracks) {
            for (int i = 0; i < tracks.size(); i++) {
                if (tracks.get(i) instanceof JsonObject track && track.get("channel") instanceof JsonPrimitive channel
                        && DefinitionRegistry.isId(channel.getAsString())) {
                    found.add(new SourceReference(channel.getAsString(), "$.procedural[" + i + "].channel"));
                }
            }
        }
        return found;
    }

    /** ANNEXE A.4 : famille, nom éventuel, champ ; au schéma 10, ou la source qu'un mod enregistre (ADR-190 D1). */
    private void source(String value, String path) {
        if (version >= 10 && VehicleExtensions.ADDON_SOURCE.matcher(value).matches()) {
            addonSources.add(new SourceReference(value, path));
            if (!extensions.codeAbsent() && extensions.addonSource(value).isEmpty()) {
                invalid(path, "source « " + value + " » inconnue : aucun mod ne l'enregistre (ADR-190 D1)");
            }
            return;
        }
        for (SourceFamily family : SchemaOne.SOURCES) {
            String head = family.prefix() + ".";
            if (!value.startsWith(head) || family.since() > version) {
                continue;
            }
            String rest = value.substring(head.length());
            // Une famille à champs fixes et une famille nommée peuvent partager leur préfixe — energy.battery et
            // energy.<réserve>.ratio (ADR-182) — : le point du reste les départage.
            if (sharesPrefix(family) && family.named() != rest.contains(".")) {
                continue;
            }
            if (!family.named()) {
                if (!family.fieldsAt(version).contains(rest)) {
                    invalid(path, "« " + rest + " » inconnu pour " + family.prefix()
                            + " ; admis : " + String.join(", ", family.fieldsAt(version)));
                }
                return;
            }
            if (family.category() == NameCategory.AXIS) {
                // input.<nom> (ADR-208) : un axe qu'un siège déclare, le nom entier.
                if (validName(rest, path)) {
                    references.add(new Reference(NameCategory.AXIS, rest, path));
                }
                return;
            }
            if (family.fields().isEmpty()) {
                // var.<n> : au schéma 3, une variable déclarée (ADR-163 D2) ; avant, un nom libre.
                if (rest.isEmpty()) {
                    invalid(path, "variable sans nom");
                } else if (version >= 7) {
                    variableSources.add(new Reference(NameCategory.VARIABLE, rest, path));
                } else if (version >= 3 && validName(rest, path)) {
                    references.add(new Reference(NameCategory.VARIABLE, rest, path));
                }
                return;
            }
            int dot = rest.lastIndexOf('.');
            if (dot <= 0) {
                invalid(path, "attendu " + family.prefix() + ".<nom>.<champ>");
                return;
            }
            String name = rest.substring(0, dot);
            String field = rest.substring(dot + 1);
            // Deux familles nommées peuvent partager leur préfixe — surface.<surface portante>.lift (ADR-214 D4) et
            // surface.<surface mobile>.speed (ADR-216 D5) — : le champ les départage.
            if (!family.fieldsAt(version).contains(field) && namedSiblingHas(family, field)) {
                continue;
            }
            if (!family.fieldsAt(version).contains(field)) {
                invalid(path, "« " + field + " » inconnu pour " + family.prefix()
                        + " ; admis : " + String.join(", ", family.fieldsAt(version)));
                return;
            }
            if (family.category() == NameCategory.SEAT && field.startsWith("look_")) {
                lookSources.add(new Reference(NameCategory.SEAT, name, path));
            }
            if (validName(name, path) && family.category() != null) {
                references.add(new Reference(family.category(), name, path));
            }
            return;
        }
        invalid(path, "source « " + value + " » absente de l'ANNEXE A.4");
    }

    /** {@return vrai si une autre famille nommée, connue de ce schéma, au même préfixe, admet ce champ} */
    private boolean namedSiblingHas(SourceFamily family, String field) {
        return SchemaOne.SOURCES.stream().anyMatch(other -> other != family && other.since() <= version
                && other.named() && other.prefix().equals(family.prefix()) && other.fieldsAt(version).contains(field));
    }

    /** {@return vrai si une autre famille, connue de ce schéma, porte le même préfixe} */
    private boolean sharesPrefix(SourceFamily family) {
        return SchemaOne.SOURCES.stream().anyMatch(other -> other != family && other.since() <= version
                && other.prefix().equals(family.prefix()));
    }

    /** Toute référence interne désigne un nom déclaré dans la definition. */
    private void resolve() {
        for (Reference reference : references) {
            if (!reference.category().internal()) {
                // Node, mesh, région : résolus contre l'asset compilé.
                continue;
            }
            Map<String, String> names = declared.getOrDefault(reference.category(), Map.of());
            if (!names.containsKey(reference.name())) {
                String label = reference.category().label();
                String article = "aeiouéè".indexOf(label.charAt(0)) >= 0 ? "d'" : "de ";
                invalid(reference.path(), "« " + reference.name() + " » : pas " + article + label
                        + " de ce nom dans la definition");
            }
        }
    }

    /** DM-14 : une liaison relie deux parts distinctes. */
    private void checkLinks(JsonObject root) {
        JsonElement links = root.get("structural_links");
        if (links == null || !links.isJsonArray()) {
            return;
        }
        for (int index = 0; index < links.getAsJsonArray().size(); index++) {
            JsonElement link = links.getAsJsonArray().get(index);
            if (!link.isJsonObject()) {
                continue;
            }
            JsonElement a = link.getAsJsonObject().get("a");
            JsonElement b = link.getAsJsonObject().get("b");
            if (a != null && a.equals(b)) {
                invalid("$.structural_links[" + index + "].b",
                        "une liaison relie deux parts distinctes");
            }
        }
    }

    /** ADR-208 D4 : le regard ne se lit que d'un siège qui le demande ; un siège inconnu est déjà refusé. */
    private void checkLookSources(JsonObject root) {
        if (lookSources.isEmpty() || !(root.get("seats") instanceof JsonArray seats)) {
            return;
        }
        for (Reference reference : lookSources) {
            for (JsonElement element : seats) {
                if (element instanceof JsonObject seat && reference.name().equals(string(seat, "name"))
                        && !(seat.get("look") instanceof JsonPrimitive look && look.isBoolean()
                                && look.getAsBoolean())) {
                    invalid(reference.path(), "le siège « " + reference.name() + " » ne demande pas le regard : poser"
                            + " « look » à true sur ce siège (ADR-208 D4)");
                }
            }
        }
    }

    /**
     * ADR-158 D1 : un siège a un node, qui lui donne sa position ; une definition a un conducteur au
     * plus ; chaque contrôle est l'un de ceux de {@code VehicleInput} (12.8).
     */
    private void checkSeats(JsonObject root) {
        if (!(root.get("seats") instanceof JsonArray seats)) {
            return;
        }
        String driver = null;
        Set<String> declaredVariables = root.get("variables") instanceof JsonObject variables
                ? variables.keySet()
                : Set.of();
        int variableCount = declaredVariables.size();
        for (int i = 0; i < seats.size(); i++) {
            if (!(seats.get(i) instanceof JsonObject seat)) {
                continue;
            }
            String path = "$.seats[" + i + "]";
            if (version >= DefinitionRegistry.SCHEMA_FOURTEEN && seat.get("axes") instanceof JsonArray axes) {
                variableCount = checkAxes(seat, axes, path, declaredVariables, variableCount);
            }
            if (seat.get("node") == null) {
                invalid(path, "un siège est porté par un node, qui lui donne sa position (ADR-158 D1)");
            }
            if ("driver".equals(string(seat, "role"))) {
                if (driver != null) {
                    invalid(path + ".role", "un seul siège conducteur par definition, déjà " + driver
                            + " (ADR-158 D1)");
                } else {
                    driver = path;
                }
            }
            if (seat.get("controls") instanceof JsonArray controls) {
                for (int k = 0; k < controls.size(); k++) {
                    if (!(controls.get(k) instanceof JsonPrimitive control && control.isString())) {
                        continue;
                    }
                    Seating.Control known = Seating.Control.of(control.getAsString());
                    if (known == null || (known.sinceFourteen() && version < DefinitionRegistry.SCHEMA_FOURTEEN)) {
                        invalid(path + ".controls[" + k + "]", "contrôle inconnu « " + control.getAsString()
                                + " » ; attendu throttle, brake, steer, clutch, handbrake ou gear"
                                + (version < DefinitionRegistry.SCHEMA_FOURTEEN
                                        ? " (pitch, roll et yaw depuis le schéma 14, ADR-208 D3)"
                                        : ", pitch, roll ou yaw"));
                    }
                }
            }
        }
    }

    /**
     * ADR-208 D1 : ce qu'un axe dit sans ses variables — une cible, des commandes que le siège n'emploie qu'une fois,
     * des vitesses et des crans qui vont avec son mode ; pour un axe d'entrée, ses bornes, et sa position, une variable
     * de plus sous son nom. Un axe qui mène une variable se juge avec elle ({@link #checkAxisVariables}).
     *
     * @return le nombre de variables, positions de ces axes comprises
     */
    private int checkAxes(JsonObject seat, JsonArray axes, String path, Set<String> declaredVariables,
            int variableCount) {
        Map<Integer, String> commands = new HashMap<>();
        if (seat.get("bindings") instanceof JsonArray bindings) {
            for (int k = 0; k < bindings.size(); k++) {
                if (bindings.get(k) instanceof JsonObject binding && binding.get("command") instanceof JsonPrimitive n
                        && n.isNumber()) {
                    commands.putIfAbsent(n.getAsInt(), path + ".bindings[" + k + "]");
                }
            }
        }
        Set<String> controls = new HashSet<>();
        if (seat.get("controls") instanceof JsonArray declared) {
            declared.forEach(control -> {
                if (control instanceof JsonPrimitive name && name.isString()) {
                    controls.add(name.getAsString());
                }
            });
        }
        Map<Seating.Control, String> targets = new HashMap<>();
        Map<Seating.Control, String> trims = new HashMap<>();
        Map<String, String> mice = new HashMap<>();
        int count = variableCount;
        for (int k = 0; k < axes.size(); k++) {
            if (!(axes.get(k) instanceof JsonObject axis)) {
                continue;
            }
            String at = path + ".axes[" + k + "]";
            if (axis.has("target") == axis.has("variable")) {
                invalid(at, "un axe mène une entrée du véhicule (target) ou une variable (variable), l'un des deux"
                        + " (ADR-208 D1)");
            }
            Seating.Control target = axis.has("variable") || string(axis, "target") == null
                    ? null : Seating.Control.of(string(axis, "target"));
            boolean trim = "trim".equals(string(axis, "mode"));
            if (trim) {
                checkTrim(axis, at, target);
            } else if (axis.has("reset")) {
                invalid(at + ".reset", "« reset » ne vaut que pour un axe « trim », qu'il ramène au neutre");
            }
            if (target != null && target != Seating.Control.GEAR) {
                if (!trim && controls.contains(target.key())) {
                    invalid(at + ".target", "« " + target.key() + " » est déjà dans « controls » de ce siège : la"
                            + " touche ou l'axe, pas les deux");
                }
                String first = (trim ? trims : targets).putIfAbsent(target, at);
                if (first != null) {
                    invalid(at + ".target", "« " + target.key() + " » est déjà " + (trim ? "compensé" : "mené") + " par "
                            + first);
                }
                String name = string(axis, "name");
                if (name != null && declaredVariables.contains(name)) {
                    invalid(at + ".name", "« " + name + " » est déjà le nom d'une variable : la position d'un axe"
                            + " d'entrée en est une, sous son nom");
                } else if (++count > Variables.MAX) {
                    issues.add(new Issue(DefinitionException.LIMIT, at, "au plus " + Variables.MAX + " variables : la"
                            + " position de cet axe en ferait une de plus que les déclarées et les axes d'avant"));
                }
                checkAxisBounds(axis, at, AxisBounds.lowest(target), 1.0, "les valeurs de « " + target.key() + " »");
            }
            if (axis.has("source")) {
                checkAxisMouse(axis, at, mice);
            } else {
                checkAxisCommands(axis, at, commands);
                if (axis.has("sensitivity")) {
                    invalid(at + ".sensitivity", "« sensitivity » ne vaut que pour un axe à « source » souris"
                            + " (ADR-208 D4)");
                }
            }
            checkAxisMode(axis, at);
        }
        trims.forEach((target, at) -> {
            if (!controls.contains(target.key()) && !targets.containsKey(target)) {
                invalid(at + ".target", "rien ne mène « " + target.key() + " » à ce siège : une compensation s'ajoute à"
                        + " un contrôle de « controls » ou à un autre axe");
            }
        });
        return count;
    }

    /**
     * Une compensation déplace le neutre d'une commande à deux sens ; elle avance par ses commandes, et sa position, une
     * variable du moteur, n'est celle d'aucune variable de la definition.
     */
    private void checkTrim(JsonObject axis, String at, Seating.Control target) {
        if (axis.has("variable")) {
            invalid(at + ".variable", "une compensation s'ajoute à une entrée du véhicule (target) ; une variable se mène"
                    + " par un axe « progressive »");
        }
        if (axis.has("source")) {
            invalid(at + ".source", "une compensation avance par ses commandes, pas par la souris");
        }
        if (target != null && target != Seating.Control.GEAR && !target.signed()) {
            invalid(at + ".target", "« " + target.key() + " » n'a pas deux sens autour d'un neutre à compenser ; attendu"
                    + " steer, pitch, roll ou yaw");
        }
    }

    /** ADR-208 D4 : un axe à la souris n'a pas de commandes, et chaque mouvement ne sert qu'une fois par siège. */
    private void checkAxisMouse(JsonObject axis, String at, Map<String, String> mice) {
        for (String key : new String[] {"up", "down"}) {
            if (axis.has(key)) {
                invalid(at + "." + key, "un axe à la souris n'a pas de commandes : la souris le mène (ADR-208 D4)");
            }
        }
        if (!(axis.get("sensitivity") instanceof JsonPrimitive number)) {
            invalid(at + ".sensitivity", "un axe à la souris demande « sensitivity », ses unités de position par degré"
                    + " de vue");
        } else if (number.isNumber() && number.getAsDouble() == 0.0) {
            invalid(at + ".sensitivity", "une sensibilité nulle ne ferait rien bouger ; négative, elle inverse");
        }
        String source = string(axis, "source");
        if (source != null) {
            String first = mice.putIfAbsent(source, at + ".source");
            if (first != null) {
                invalid(at + ".source", "« " + source + " » est déjà suivi par ce siège en " + first);
            }
        }
    }

    private void checkAxisCommands(JsonObject axis, String at, Map<Integer, String> commands) {
        if (!axis.has("up") && !axis.has("down")) {
            invalid(at, "un axe demande « up » ou « down », la commande qui le fait monter ou descendre");
        }
        for (String key : new String[] {"up", "down", "reset"}) {
            if (axis.get(key) instanceof JsonPrimitive number && number.isNumber()) {
                String first = commands.putIfAbsent(number.getAsInt(), at + "." + key);
                if (first != null) {
                    invalid(at + "." + key, "commande " + number.getAsInt() + " déjà employée par ce siège en "
                            + first);
                }
            }
        }
    }

    private void checkAxisMode(JsonObject axis, String at) {
        String mode = string(axis, "mode");
        boolean direct = "direct".equals(mode);
        // Une compensation avance et reste, comme un levier.
        boolean progressive = "progressive".equals(mode) || "trim".equals(mode);
        boolean returns = "return".equals(mode);
        boolean mouse = axis.has("source");
        if (mouse && direct) {
            invalid(at + ".mode", "un axe à la souris est « progressive » ou « return » : la souris n'a pas de borne"
                    + " à tenir");
        }
        if (mouse && axis.has("rate")) {
            invalid(at + ".rate", "un axe à la souris avance avec elle, par « sensitivity » : il n'a pas de « rate »");
        }
        if (!mouse && (progressive || returns) && !axis.has("rate")) {
            invalid(at + ".rate", "un axe « " + mode + " » demande « rate », sa vitesse en unités par seconde");
        }
        if (!mouse && direct && axis.has("rate")) {
            invalid(at + ".rate", "un axe « direct » va aussitôt à sa borne : il n'a pas de vitesse");
        }
        if (returns && !axis.has("return_rate")) {
            invalid(at + ".return_rate", "un axe « return » demande « return_rate », la vitesse à laquelle il revient"
                    + " au neutre");
        }
        if ((direct || progressive) && axis.has("return_rate")) {
            invalid(at + ".return_rate", "« return_rate » ne vaut que pour un axe « return »");
        }
        if ((direct || returns) && axis.has("detents")) {
            invalid(at + ".detents", "des crans ne se posent que sur un axe « progressive » : un axe « " + mode
                    + " » quitte le cran de lui-même");
        }
        if (axis.get("detents") instanceof JsonArray detents) {
            Set<Double> seen = new HashSet<>();
            for (int i = 0; i < detents.size(); i++) {
                if (detents.get(i) instanceof JsonPrimitive number && number.isNumber()
                        && !seen.add(number.getAsDouble() + 0.0)) {
                    invalid(at + ".detents[" + i + "]", "cran déjà posé");
                }
            }
        }
    }

    /**
     * Les bornes, le neutre et les crans d'un axe, dans ce que sa cible admet. Une valeur hors de [−1, 1] est déjà
     * refusée par le schéma.
     *
     * @param low la plus petite position de la cible
     * @param high la plus grande
     * @param of ce qui les fixe, pour le message
     */
    private void checkAxisBounds(JsonObject axis, String at, double low, double high, String of) {
        String range = "[" + format(low) + ", " + format(high) + "], " + of;
        double min = low;
        double max = high;
        boolean sound = true;
        if (axis.get("min") instanceof JsonPrimitive number && number.isNumber()) {
            min = number.getAsDouble();
            if (min < low && min >= -1.0) {
                invalid(at + ".min", format(min) + " hors de " + range);
                sound = false;
            }
        }
        if (axis.get("max") instanceof JsonPrimitive number && number.isNumber()) {
            max = number.getAsDouble();
            if (max > high && max <= 1.0) {
                invalid(at + ".max", format(max) + " hors de " + range);
                sound = false;
            }
        }
        if (!sound) {
            return;
        }
        if (min >= max) {
            invalid(at + ".min", "la borne basse doit être sous la borne haute");
            return;
        }
        if (axis.get("neutral") instanceof JsonPrimitive number && number.isNumber()
                && (number.getAsDouble() < min || number.getAsDouble() > max)) {
            invalid(at + ".neutral", "neutre hors des bornes de l'axe, [" + format(min) + ", " + format(max) + "]");
        }
        if (axis.get("detents") instanceof JsonArray detents) {
            for (int i = 0; i < detents.size(); i++) {
                if (detents.get(i) instanceof JsonPrimitive number && number.isNumber()
                        && (number.getAsDouble() < min || number.getAsDouble() > max)) {
                    invalid(at + ".detents[" + i + "]", "cran hors des bornes de l'axe, [" + format(min) + ", "
                            + format(max) + "]");
                }
            }
        }
    }

    /** Un axe qui tient déjà une variable, et s'il la laisse à un autre. */
    private record HeldVariable(String path, boolean progressive) {}

    /**
     * ADR-208 D1 : la variable qu'un axe mène est un {@code float} que son siège peut écrire et qui a des positions
     * dans [−1, 1] ; deux axes ne la partagent que s'ils sont tous deux {@code progressive} — un {@code direct} ou un
     * {@code return} la ramènerait sous la main de l'autre.
     */
    private void checkAxisVariables(JsonObject root, Variables variables) {
        if (version < DefinitionRegistry.SCHEMA_FOURTEEN || !(root.get("seats") instanceof JsonArray seats)) {
            return;
        }
        Map<String, HeldVariable> held = new HashMap<>();
        for (int i = 0; i < seats.size(); i++) {
            if (!(seats.get(i) instanceof JsonObject seat && seat.get("axes") instanceof JsonArray axes)) {
                continue;
            }
            for (int k = 0; k < axes.size(); k++) {
                if (!(axes.get(k) instanceof JsonObject axis) || string(axis, "variable") == null) {
                    continue;
                }
                String at = "$.seats[" + i + "].axes[" + k + "]";
                Variables.Variable variable = variables.get(variables.indexOf(string(axis, "variable")));
                String named = "variable « " + variable.name() + " »";
                if (variable.type() != Variables.Type.FLOAT) {
                    invalid(at + ".variable", named + " de type " + variable.type().key()
                            + " : un axe mène une variable « float »");
                    continue;
                }
                if (variable.write() == Variables.Write.NONE
                        || (variable.write() == Variables.Write.DRIVER && !"driver".equals(string(seat, "role")))) {
                    invalid(at + ".variable", named + " que ce siège ne peut pas écrire (write : "
                            + variable.write().name().toLowerCase(java.util.Locale.ROOT) + ")");
                    continue;
                }
                double low = Math.max(-1.0, variable.min());
                double high = Math.min(1.0, variable.max());
                if (low >= high) {
                    invalid(at + ".variable", named + " n'a pas deux positions dans [-1, 1]");
                    continue;
                }
                checkAxisBounds(axis, at, low, high, "les bornes de la " + named);
                boolean progressive = "progressive".equals(string(axis, "mode"));
                HeldVariable first = held.putIfAbsent(variable.perSeat() ? variable.name() + "\n" + i
                        : variable.name(), new HeldVariable(at, progressive));
                if (first != null && !(first.progressive() && progressive)) {
                    invalid(at + ".variable", named + " déjà menée par " + first.path()
                            + " : deux axes ne la partagent que s'ils sont tous deux « progressive »");
                }
            }
        }
    }

    /**
     * ADR-158 D6 : une interaction est portée par un node, où le joueur clique ; {@code sit} nomme son
     * siège, {@code toggle_animation} et {@code play_animation} leur clip.
     */
    /**
     * ADR-174 D4 : au schéma 7, le {@code trigger} d'une animation suit une grammaire fermée, et ce qu'il nomme existe :
     * un node qui porte une interaction, un événement, une variable, un siège, une part et son étape.
     */
    private void checkTriggers(JsonObject root) {
        if (version < 7 || !(root.get("animations") instanceof JsonObject animations)) {
            return;
        }
        for (Map.Entry<String, JsonElement> entry : animations.entrySet()) {
            if (!(entry.getValue() instanceof JsonObject animation)
                    || !(animation.get("trigger") instanceof JsonPrimitive text)) {
                continue;
            }
            String path = "$.animations." + entry.getKey() + ".trigger";
            AnimationTriggers.Parsed parsed = AnimationTriggers.parse(text.getAsString());
            if (parsed == null) {
                invalid(path, "« " + text.getAsString() + " » hors de la grammaire : interact:<node>, event:<événement>,"
                        + " var:<variable>, seat:<siège>:enter, seat:<siège>:exit ou stage:<part>:<étape>");
                continue;
            }
            String key = parsed.key();
            switch (parsed.kind()) {
                case INTERACT -> known(path, key, "node qui porte une interaction", names(root, "interaction", "node"));
                case EVENT -> known(path, key, "événement", new HashSet<>(ContentEvents.of(root).names()));
                case VAR -> {
                    Variables.Reading reading = Variables.of(root).resolve(key, Variables.seatNames(root));
                    if (reading == null) {
                        invalid(path, "variable « " + key + " » inconnue de la definition");
                    } else if (reading.seat() == Variables.Reading.READER
                            && Variables.of(root).get(reading.variable()).perSeat()) {
                        invalid(path, "variable par siège « " + key + " » : nommer le siège, var:" + key + ".<siège>");
                    }
                }
                case SEAT_ENTER, SEAT_EXIT -> known(path, key, "siège", names(root, "seats", "name"));
                case STAGE -> {
                    int colon = key.lastIndexOf(':');
                    known(path, key.substring(0, colon), "part", names(root, "parts", "name"));
                    if (!SchemaOne.STAGES.contains(key.substring(colon + 1))) {
                        invalid(path, "étape « " + key.substring(colon + 1) + " » inconnue ; admises : "
                                + String.join(", ", new java.util.TreeSet<>(SchemaOne.STAGES)));
                    }
                }
            }
        }
    }

    /**
     * ADR-174 D4 : au schéma 7, une couche a au plus un poids piloté — deux {@code weight_source} sur la même couche se
     * disputeraient son poids.
     */
    private void checkLayerWeights(JsonObject root) {
        if (version < 7 || !(root.get("animations") instanceof JsonObject animations)) {
            return;
        }
        Map<Integer, String> piloted = new HashMap<>();
        for (Map.Entry<String, JsonElement> entry : animations.entrySet()) {
            if (!(entry.getValue() instanceof JsonObject animation) || animation.get("weight_source") == null) {
                continue;
            }
            int layer = animation.get("layer") instanceof JsonPrimitive rank && rank.isNumber() ? rank.getAsInt() : 0;
            String first = piloted.putIfAbsent(layer, entry.getKey());
            if (first != null) {
                invalid("$.animations." + entry.getKey() + ".weight_source", "la couche " + layer
                        + " a déjà son poids piloté par l'animation « " + first + " »");
            }
        }
    }

    /**
     * ADR-174 D2 : au schéma 7, une variable par siège vit dans une definition qui a des sièges, et seul ce qui situe un
     * siège la nomme — une commande liée d'un siège, une interaction {@code set_variable} (le siège de qui clique), une
     * source ({@code var.<nom>} depuis le siège du lecteur, {@code var.<nom>.<siège>}). Ailleurs — un paramètre réglé,
     * un treuil, une action d'étape — aucun siège ne la situe.
     */
    private void checkSeatScope(JsonObject root) {
        Variables variables = Variables.of(root);
        List<String> seats = Variables.seatNames(root);
        for (Reference source : variableSources) {
            if (variables.resolve(source.name(), seats) == null) {
                invalid(source.path(), "« " + source.name() + " » : pas de variable de ce nom dans la definition, ni"
                        + " <nom>.<siège> d'une variable par siège");
            }
        }
        for (int i = 0; i < variables.size(); i++) {
            if (variables.get(i).perSeat() && seats.isEmpty()) {
                invalid(StrictJson.member("$.variables", variables.get(i).name()) + ".scope",
                        "une variable par siège demande des sièges");
            }
        }
        for (Reference reference : references) {
            if (reference.category() != NameCategory.VARIABLE) {
                continue;
            }
            int index = variables.indexOf(reference.name());
            if (index < 0 || !variables.get(index).perSeat() || reference.path().contains(".bindings[")
                    || reference.path().contains(".axes[") || reference.path().endsWith(".occupant.pose_variable")
                    || reference.path().matches("\\$\\.interaction\\[\\d+]\\.variable")) {
                continue;
            }
            invalid(reference.path(), "variable par siège « " + reference.name() + " » : aucun siège ne la situe ici");
        }
    }

    /**
     * ADR-209 D4 : un occupant déclare sa pose, ou ses poses, pas les deux ; plusieurs poses se choisissent par une
     * variable entière par siège, que tous les joueurs reçoivent : chacun voit l'occupant dans la pose qu'il a prise.
     */
    private void checkOccupantPoses(JsonObject root) {
        Variables variables = Variables.of(root);
        List<JsonElement> seats = root.get("seats") instanceof JsonArray array ? array.asList() : List.of();
        for (int i = 0; i < seats.size(); i++) {
            if (!(seats.get(i) instanceof JsonObject seat && seat.get("occupant") instanceof JsonObject occupant)) {
                continue;
            }
            int count = occupant.get("poses") instanceof JsonArray list ? list.size() : 0;
            if (count == 0) {
                if (occupant.has("pose_variable")) {
                    invalid("$.seats[" + i + "].occupant.pose_variable", "une variable de pose sans « poses »");
                }
                continue;
            }
            String path = "$.seats[" + i + "].occupant";
            if (occupant.has("pose")) {
                invalid(path + ".pose", "« pose » ou « poses », pas les deux : la première des poses est celle de"
                        + " l'occupant qui n'a rien choisi");
            }
            if (!(occupant.get("pose_variable") instanceof JsonPrimitive name && name.isString())) {
                if (count > 1) {
                    invalid(path + ".poses", count + " poses demandent la variable qui dit laquelle est prise"
                            + " (« pose_variable »)");
                }
                continue;
            }
            int index = variables.indexOf(name.getAsString());
            if (index < 0) {
                continue;
            }
            Variables.Variable variable = variables.get(index);
            if (!variable.perSeat() || variable.type() != Variables.Type.INT
                    || variable.replicate() != Variables.Replicate.ALL) {
                invalid(path + ".pose_variable", "« " + variable.name() + " » : la pose prise est une variable"
                        + " entière par siège (« type »: « int », « scope »: « seat »), que tous reçoivent"
                        + " (« replicate »: « all »)");
            }
        }
    }

    /**
     * ADR-175 D3 : une migration mène d'une révision à la suivante, donc sa révision de départ précède celle de la
     * definition, et deux migrations ne partent pas de la même ; chaque nouveau nom est un nom valide, que deux anciens
     * ne se partagent pas.
     */
    private void checkRevisions(JsonObject root) {
        if (version < 7) {
            return;
        }
        int revision = root.get("revision") instanceof JsonPrimitive number && number.isNumber()
                ? number.getAsInt() : 1;
        if (root.get("migrations") instanceof JsonArray migrations) {
            Set<Integer> from = new HashSet<>();
            for (int i = 0; i < migrations.size(); i++) {
                if (!(migrations.get(i) instanceof JsonObject migration)
                        || !(migration.get("from") instanceof JsonPrimitive start) || !start.isNumber()) {
                    continue;
                }
                String path = "$.migrations[" + i + "]";
                if (start.getAsInt() >= revision) {
                    invalid(path + ".from", "une migration part d'une révision antérieure à celle de la definition ("
                            + revision + ") : elle mène de « from » à la suivante");
                } else if (!from.add(start.getAsInt())) {
                    invalid(path + ".from", "deux migrations partent de la révision " + start.getAsInt());
                }
                if (!(migration.get("rename") instanceof JsonObject rename)) {
                    continue;
                }
                for (String kind : Revisions.kinds(version)) {
                    if (!(rename.get(kind) instanceof JsonObject names)) {
                        continue;
                    }
                    Set<String> targets = new HashSet<>();
                    for (Map.Entry<String, JsonElement> entry : names.entrySet()) {
                        String at = StrictJson.member(path + ".rename." + kind, entry.getKey());
                        if (!(entry.getValue() instanceof JsonPrimitive to) || !to.isString()) {
                            invalid(at, "attendu le nouveau nom, une chaîne");
                        } else if (validName(to.getAsString(), at) && !targets.add(to.getAsString())) {
                            invalid(at, "« " + to.getAsString() + " » est déjà le nouveau nom d'un autre ancien nom");
                        }
                    }
                }
            }
        }
    }

    /** ADR-174 D5 : une boîte a sa taille, une sphère son rayon — et rien de l'autre forme. */
    private void checkSensors(JsonObject root) {
        if (version < 7 || !(root.get("sensors") instanceof JsonArray sensors)) {
            return;
        }
        for (int i = 0; i < sensors.size(); i++) {
            if (!(sensors.get(i) instanceof JsonObject sensor)) {
                continue;
            }
            String path = "$.sensors[" + i + "]";
            boolean sphere = "sphere".equals(string(sensor, "shape"));
            if (sphere && (sensor.get("radius") == null || sensor.has("size"))) {
                invalid(path, "une sphère a un rayon, « radius », et pas de « size »");
            } else if (!sphere && (sensor.get("size") == null || sensor.has("radius"))) {
                invalid(path, "une boîte a sa taille, « size » [x, y, z], et pas de « radius »");
            }
        }
    }

    private void known(String path, String name, String what, Set<String> declared) {
        if (!declared.contains(name)) {
            invalid(path, what + " « " + name + " » inconnu de la definition");
        }
    }

    private static Set<String> keys(JsonObject root, String member) {
        return root.get(member) instanceof JsonObject table ? table.keySet() : Set.of();
    }

    private static Set<String> names(JsonObject root, String list, String member) {
        Set<String> found = new HashSet<>();
        if (root.get(list) instanceof JsonArray entries) {
            for (JsonElement entry : entries) {
                if (entry instanceof JsonObject object && object.get(member) instanceof JsonPrimitive name) {
                    found.add(name.getAsString());
                }
            }
        }
        return found;
    }

    /** Les réserves de la definition : ce qu'une action {@code refuel} peut remplir (ADR-176 D3, ADR-182 D2). */
    private EnergySpec energy = EnergySpec.NONE;

    /** Vrai si la definition déclare des roues : une action {@code set_wear} a un pneu à user (ADR-176 D4). */
    private boolean wheeled;

    private void checkInteractions(JsonObject root) {
        if (!(root.get("interaction") instanceof JsonArray interactions)) {
            return;
        }
        energy = EnergySpec.of(root);
        wheeled = root.get("wheels") instanceof JsonArray roues && !roues.isEmpty();
        for (int i = 0; i < interactions.size(); i++) {
            if (!(interactions.get(i) instanceof JsonObject interaction)) {
                continue;
            }
            String path = "$.interaction[" + i + "]";
            if (interaction.get("node") == null) {
                invalid(path, "une interaction est portée par le node où le joueur clique (ADR-158 D6)");
            }
            String action = string(interaction, "action");
            if ("sit".equals(action) && interaction.get("seat") == null) {
                invalid(path, "l'action « sit » nomme le siège où elle assoit");
            }
            if (("toggle_animation".equals(action) || "play_animation".equals(action))
                    && interaction.get("animation") == null) {
                invalid(path, "l'action « " + action + " » nomme le clip qu'elle joue");
            }
            if ("emit_event".equals(action) && version >= 7 && interaction.get("event") == null) {
                invalid(path, "l'action « emit_event » nomme l'événement qu'elle émet, déclaré dans « events »"
                        + " (ADR-174 D2)");
            }
            if (interaction.get("event") != null && !"emit_event".equals(action)) {
                invalid(path + ".event", "« event » ne sert qu'à l'action « emit_event »");
            }
            if ("actions".equals(action) && interaction.get("actions") == null) {
                invalid(path, "l'action « actions » joue la liste « actions », qu'elle déclare (ADR-174 D3)");
            }
            if (interaction.get("actions") instanceof JsonArray actions) {
                for (int k = 0; k < actions.size(); k++) {
                    if (actions.get(k) instanceof JsonObject step) {
                        checkNodeAction(step, path + ".actions[" + k + "]");
                    }
                }
            }
        }
    }

    /**
     * ADR-176 D3, ADR-182 D2 : {@code refuel} verse des {@code litres} dans le réservoir sans type que le moteur brûle, ou
     * une {@code amount} d'un {@code carrier} dans la réserve {@code store}, ou dans la première qui l'accepte.
     */
    private void checkRefuel(JsonObject refuel, String path) {
        boolean litres = refuel.get("litres") != null;
        if (litres == (refuel.get("amount") != null)) {
            invalid(path, "« litres » ou « amount », l'un des deux");
            return;
        }
        if (litres) {
            int fuel = energy.fuelStore();
            if (fuel < 0 || energy.stores().get(fuel).carrier() != null) {
                invalid(path, "« litres » verse dans le réservoir sans type que le moteur brûle (energy.fuel, ADR-176 D3) ;"
                        + " pour une réserve typée, « amount » et « carrier »");
            }
            if (refuel.get("carrier") != null || refuel.get("store") != null) {
                invalid(path, "« carrier » et « store » vont avec « amount »");
            }
            return;
        }
        String carrier = string(refuel, "carrier");
        String store = string(refuel, "store");
        if (store != null) {
            int slot = energy.indexOf(store);
            if (slot >= 0 && !energy.stores().get(slot).accepts(carrier)) {
                invalid(path + ".carrier", "la réserve « " + store + " » n'accepte que "
                        + energy.stores().get(slot).carrier());
            }
        } else if (energy.stores().stream().noneMatch(candidate -> candidate.accepts(carrier))) {
            invalid(path, carrier == null ? "aucune réserve sans type : nommer « carrier »"
                    : "aucune réserve n'accepte " + carrier);
        }
    }

    /** Bornes de l'émission qu'une action pose (ADR-174 D3) : de 0 à 16 fois celle du matériau. */
    static final double MAX_EMISSIVE = dev.axion.net.NodeStates.MAX_EMISSIVE;

    /** Bornes d'une composante de la teinte qu'une action pose (ADR-174 D3) : de 0 à 4. */
    static final double MAX_TINT = dev.axion.net.NodeStates.MAX_TINT;

    /**
     * ADR-174 D3 : une action est un objet à une seule clé, pour que la liste garde son ordre ; {@code
     * set_material_param} pose une émission (un nombre) ou une teinte (trois nombres), dans leurs bornes.
     */
    private void checkNodeAction(JsonObject step, String path) {
        if (step.size() != 1) {
            invalid(path, "une action est un objet à une seule clé — hide_node, show_node, swap_mesh,"
                    + " set_material_param, emit_event, refuel ou set_wear —, pour que la liste garde son ordre ; " + step.size()
                    + " clés ici");
            return;
        }
        if (step.get("set_wear") != null && !wheeled) {
            invalid(path + ".set_wear", "l'action « set_wear » pose l'usure d'un pneu : la definition déclare des roues"
                    + " (wheels, ADR-176 D4)");
        }
        if (step.get("refuel") instanceof JsonObject refuel) {
            checkRefuel(refuel, path + ".refuel");
        }
        if (step.get("swap_mesh") instanceof JsonObject swap && swap.get("with") != null
                && swap.get("with").equals(swap.get("node"))) {
            invalid(path + ".swap_mesh.with", "un node ne se remplace pas par lui-même ; sans « with », l'original"
                    + " revient");
        }
        if (!(step.get("set_material_param") instanceof JsonObject param)) {
            return;
        }
        String at = path + ".set_material_param.value";
        JsonElement value = param.get("value");
        if ("emissive".equals(string(param, "param"))) {
            if (!(value instanceof JsonPrimitive number) || !number.isNumber()
                    || !(number.getAsDouble() >= 0.0 && number.getAsDouble() <= MAX_EMISSIVE)) {
                invalid(at, "l'émission est un nombre de 0 à " + MAX_EMISSIVE);
            }
        } else if ("color".equals(string(param, "param"))) {
            boolean sound = value instanceof JsonArray rgb && rgb.size() == 3;
            if (sound) {
                for (JsonElement channel : (JsonArray) value) {
                    sound &= channel instanceof JsonPrimitive number && number.isNumber()
                            && number.getAsDouble() >= 0.0 && number.getAsDouble() <= MAX_TINT;
                }
            }
            if (!sound) {
                invalid(at, "la teinte est trois nombres [r, g, b], chacun de 0 à " + MAX_TINT);
            }
        }
    }

    /**
     * ADR-182 D3 : la variable d'un moteur électrique l'autorise : un booléen de l'assembly. Elle se sauvegarde si l'auteur
     * le veut — un mode « tout électrique » —, un moteur autorisé ne donnant rien sans pédale.
     */
    private void checkMotorVariables(JsonObject root, Variables variables) {
        if (!(root.get("powertrain") instanceof JsonObject powertrain)
                || !(powertrain.get("electric_motors") instanceof JsonArray motors)) {
            return;
        }
        for (int i = 0; i < motors.size(); i++) {
            if (!(motors.get(i) instanceof JsonObject motor)
                    || !(motor.get("variable") instanceof JsonPrimitive named)) {
                continue;
            }
            int index = variables.indexOf(named.getAsString());
            if (index < 0) {
                continue; // la référence inconnue est déjà dite par le schéma
            }
            Variables.Variable contact = variables.get(index);
            String path = "$.powertrain.electric_motors[" + i + "].variable";
            if (contact.type() != Variables.Type.BOOL) {
                invalid(path, "le contact est un booléen : « " + contact.name() + " » est de type "
                        + contact.type().key());
            } else if (contact.perSeat()) {
                invalid(path, "le contact est une valeur de l'assembly, pas une valeur par siège (scope « seat »)");
            }
        }
    }

    /**
     * ADR-176 D1 : la variable que le démarreur lit est le contact du moteur : un booléen de l'assembly, jamais
     * sauvegardé — un contact sauvegardé « mis » ferait redémarrer le moteur à chaque chargement.
     */
    private void checkStarterVariable(JsonObject root, Variables variables) {
        if (!(root.get("powertrain") instanceof JsonObject powertrain)
                || !(powertrain.get("engine") instanceof JsonObject engine)
                || !(engine.get("starter") instanceof JsonObject starter)
                || !(starter.get("variable") instanceof JsonPrimitive named)) {
            return;
        }
        int index = variables.indexOf(named.getAsString());
        String path = "$.powertrain.engine.starter.variable";
        if (index < 0) {
            return; // la référence inconnue est déjà dite par le schéma
        }
        Variables.Variable contact = variables.get(index);
        if (contact.type() != Variables.Type.BOOL) {
            invalid(path, "le contact est un booléen : « " + contact.name() + " » est de type " + contact.type().key());
        } else if (contact.perSeat()) {
            invalid(path, "le contact est une valeur de l'assembly, pas une valeur par siège (scope « seat »)");
        } else if (contact.persist()) {
            invalid(path, "le contact n'est pas sauvegardé : ôte persist de « " + contact.name()
                    + " » (un contact sauvegardé mis ferait redémarrer le moteur à chaque chargement)");
        }
    }

    /**
     * ADR-163 D2 : le défaut et les bornes d'une variable sont de son type, le défaut dans les bornes ; une commande
     * liée l'est une fois par siège, à une variable que ce siège peut écrire, avec des valeurs que la variable
     * accepte ; une interaction {@code set_variable} nomme une variable et une valeur qu'elle accepte.
     */
    private void checkVariables(JsonObject root) {
        Variables variables = Variables.of(root);
        if (root.get("variables") instanceof JsonObject declared) {
            for (Map.Entry<String, JsonElement> entry : declared.entrySet()) {
                String path = StrictJson.member("$.variables", entry.getKey());
                JsonObject spec = entry.getValue().getAsJsonObject();
                boolean bool = "bool".equals(string(spec, "type"));
                if (bool && (spec.has("min") || spec.has("max"))) {
                    invalid(path, "un booléen n'a pas de bornes : il vaut 0 ou 1");
                    continue;
                }
                if (spec.has("min") && spec.has("max") && spec.get("min").getAsDouble() > spec.get("max").getAsDouble()) {
                    invalid(path + ".min", "borne basse au-dessus de la borne haute");
                    continue;
                }
                if ("int".equals(string(spec, "type"))) {
                    for (String bound : new String[] {"min", "max"}) {
                        if (spec.has(bound) && spec.get(bound).getAsDouble() != Math.rint(spec.get(bound).getAsDouble())) {
                            invalid(path + "." + bound, "une variable entière a des bornes entières");
                        }
                    }
                }
                if (spec.has("default")) {
                    literal(variables.get(variables.indexOf(entry.getKey())), spec.get("default"), path + ".default");
                }
            }
        }
        checkStarterVariable(root, variables);
        checkMotorVariables(root, variables);
        checkAxisVariables(root, variables);
        if (root.get("seats") instanceof JsonArray seats) {
            for (int i = 0; i < seats.size(); i++) {
                if (seats.get(i) instanceof JsonObject seat && seat.get("bindings") instanceof JsonArray bindings) {
                    checkBindings(variables, "driver".equals(string(seat, "role")), bindings, "$.seats[" + i + "]");
                }
            }
        }
        if (root.get("procedural") instanceof JsonArray tracks) {
            for (int i = 0; i < tracks.size(); i++) {
                if (tracks.get(i) instanceof JsonObject track) {
                    checkTrackAxis(track, "$.procedural[" + i + "]");
                }
            }
        }
        if (root.get("interaction") instanceof JsonArray interactions) {
            for (int i = 0; i < interactions.size(); i++) {
                if (!(interactions.get(i) instanceof JsonObject interaction)
                        || !"set_variable".equals(string(interaction, "action"))) {
                    continue;
                }
                String path = "$.interaction[" + i + "]";
                int variable = variables.indexOf(string(interaction, "variable"));
                if (variable < 0 || interaction.get("value") == null) {
                    invalid(path, "l'action « set_variable » nomme sa variable et la valeur qu'elle pose");
                } else {
                    literal(variables.get(variable), interaction.get("value"), path + ".value");
                }
            }
        }
    }

    /**
     * ADR-163 D3 : l'axe d'une piste convient à son canal — {@code x}, {@code y} ou {@code z} pour {@code rotation} et
     * {@code translation}, {@code r}, {@code g} ou {@code b} pour {@code color}, aucun pour {@code visibility} et
     * {@code emissive}.
     */
    private void checkTrackAxis(JsonObject track, String path) {
        String channel = string(track, "channel");
        String axis = string(track, "axis");
        if (channel == null) {
            return;
        }
        if (version >= 10 && DefinitionRegistry.isId(channel) && !extensions.codeAbsent()
                && extensions.addonChannel(channel).isEmpty()) {
            invalid(path + ".channel", "canal « " + channel + " » inconnu : aucun mod ne l'enregistre (ADR-190 D2)");
            return;
        }
        boolean spatial = "rotation".equals(channel) || "translation".equals(channel);
        boolean ok = switch (channel) {
            case "rotation", "translation" -> axis != null && "xyz".contains(axis);
            case "color" -> axis != null && "rgb".contains(axis);
            default -> axis == null;
        };
        if (!ok) {
            invalid(path + ".axis", "le canal « " + channel + " » prend "
                    + (spatial ? "l'axe x, y ou z" : "color".equals(channel) ? "la composante r, g ou b" : "aucun axe"));
        }
    }

    private void checkBindings(Variables variables, boolean driver, JsonArray bindings, String seat) {
        Map<Integer, String> commands = new HashMap<>();
        for (int k = 0; k < bindings.size(); k++) {
            JsonObject binding = bindings.get(k).getAsJsonObject();
            String path = seat + ".bindings[" + k + "]";
            int command = binding.get("command").getAsInt();
            String first = commands.putIfAbsent(command, path);
            if (first != null) {
                invalid(path + ".command", "commande " + command + " déjà liée par ce siège en " + first);
            }
            Variables.Variable variable = variables.get(variables.indexOf(string(binding, "variable")));
            if (variable.write() == Variables.Write.NONE
                    || (variable.write() == Variables.Write.DRIVER && !driver)) {
                invalid(path + ".variable", "variable « " + variable.name() + " » que ce siège ne peut pas écrire"
                        + " (write : " + variable.write().name().toLowerCase(java.util.Locale.ROOT) + ")");
                continue;
            }
            String mode = string(binding, "mode");
            JsonArray values = binding.get("values") instanceof JsonArray list ? list : null;
            if ("cycle".equals(mode) && (values == null || values.size() < 2)) {
                invalid(path + ".values", "le mode « cycle » parcourt au moins deux valeurs");
                continue;
            }
            if (!"cycle".equals(mode) && values != null && values.size() != 2) {
                invalid(path + ".values", "le mode « " + mode + " » prend deux valeurs : relâchée, puis pressée");
                continue;
            }
            if (values == null && variable.type() != Variables.Type.BOOL
                    && (variable.refusal(0.0) != null || variable.refusal(1.0) != null)) {
                invalid(path + ".values", "sans valeurs, la commande pose 0 puis 1, que « " + variable.name()
                        + " » refuse");
            }
            if (values != null) {
                for (int v = 0; v < values.size(); v++) {
                    literal(variable, values.get(v), path + ".values[" + v + "]");
                }
            }
        }
    }

    /** Un littéral — booléen ou nombre — que la variable accepte. */
    private void literal(Variables.Variable variable, JsonElement value, String path) {
        if (!(value instanceof JsonPrimitive primitive) || !(primitive.isBoolean() || primitive.isNumber())) {
            invalid(path, "attendu un booléen ou un nombre");
            return;
        }
        if (primitive.isBoolean() && variable.type() != Variables.Type.BOOL) {
            invalid(path, "variable « " + variable.name() + " » de type " + variable.type().key()
                    + " : un nombre est attendu");
            return;
        }
        String refusal = variable.refusal(Variables.value(primitive));
        if (refusal != null) {
            invalid(path, refusal);
        }
    }

    /** Les zones parentes ne forment pas de cycle. */
    private void checkZoneParents(JsonObject root) {
        JsonElement zones = root.get("damage_zones");
        if (zones == null || !zones.isJsonArray()) {
            return;
        }
        // Ordre du document : un refus qui énumère ses fautes dans un ordre
        // différent à chaque rechargement se relit mal et se compare mal.
        Map<String, String> parents = new HashMap<>();
        Map<String, Integer> ranks = new LinkedHashMap<>();
        JsonArray list = zones.getAsJsonArray();
        for (int index = 0; index < list.size(); index++) {
            if (!list.get(index).isJsonObject()) {
                continue;
            }
            JsonObject zone = list.get(index).getAsJsonObject();
            String name = string(zone, "name");
            String parent = string(zone, "parent");
            if (name != null) {
                ranks.putIfAbsent(name, index);
                if (parent != null) {
                    parents.putIfAbsent(name, parent);
                }
            }
        }
        for (Map.Entry<String, Integer> zone : ranks.entrySet()) {
            Set<String> seen = new HashSet<>();
            String current = parents.get(zone.getKey());
            while (current != null && seen.add(current)) {
                if (current.equals(zone.getKey())) {
                    invalid("$.damage_zones[" + zone.getValue() + "].parent",
                            "la chaîne des zones parentes revient sur « " + zone.getKey() + " »");
                    break;
                }
                current = parents.get(current);
            }
        }
    }

    private static String string(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value instanceof JsonPrimitive primitive && primitive.isString()
                ? primitive.getAsString()
                : null;
    }

    private static String bounds(Num number) {
        String low = number.exclusiveMin() ? "]" : "[";
        return low + format(number.min()) + ", " + format(number.max()) + "]";
    }

    private static String format(double value) {
        if (Double.isInfinite(value)) {
            return value > 0 ? "+∞" : "−∞";
        }
        return value == Math.rint(value) ? String.valueOf((long) value) : String.valueOf(value);
    }

    private void invalid(String path, String message) {
        issues.add(new Issue(DefinitionException.INVALID, path, message));
    }
}
