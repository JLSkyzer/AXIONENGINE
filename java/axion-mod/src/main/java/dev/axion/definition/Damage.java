package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

/**
 * Ce qu'une definition dit du dommage (C-35, ADR-236) : la santé et les étapes de ses parts, ses zones, et, au schéma 19, ce
 * que ses étapes font aux paramètres (CAP-39) et ce que l'assembly fait aux entités et aux occupants (CAP-21). Logique pure,
 * sans Forge.
 *
 * <p>La répartition de l'énergie se fait au natif ; ici se lit et se juge ce que le créateur a déclaré.
 */
public final class Damage {

    /** La cause des paramètres que le dommage change (CAP-39), dans l'espace de noms d'AXION. */
    public static final String CAUSE = "axion:damage";

    /** Le plus grand multiplicateur d'une zone ou d'une entité ({@code DamageZoneDesc::MAX_MULTIPLIER} du natif). */
    public static final double MAX_MULTIPLIER = 100.0;

    /** La plus grande vitesse-seuil des occupants, en m/s. */
    public static final double MAX_SPEED = 1000.0;

    /** Le plus grand facteur qu'une étape applique à un paramètre. */
    public static final double MAX_FACTOR = 1000.0;

    /** Zones d'une definition, au plus ({@code MAX_ZONES} du natif). */
    public static final int MAX_ZONES = 1024;

    /** Niveaux de parents qu'un multiplicateur de zone suit au plus ({@code MAX_ZONE_DEPTH} du natif). */
    public static final int MAX_ZONE_DEPTH = 8;

    /** Seuil d'éraflure quand la part n'en dit rien ({@code PartDamageDesc::DEFAULT_SCRATCHED}). */
    public static final float DEFAULT_SCRATCHED = 0.95f;

    /** Seuil de dommage quand la part n'en dit rien. */
    public static final float DEFAULT_DAMAGED = 0.65f;

    /** Seuil de dommage grave quand la part n'en dit rien. */
    public static final float DEFAULT_HEAVY = 0.30f;

    /**
     * Les étapes d'une part, dans l'ordre de leur valeur au natif ({@code part_stage}).
     */
    public static final List<String> STAGES = List.of("INTACT", "SCRATCHED", "DAMAGED", "HEAVY", "DESTROYED", "DETACHED");

    /** L'étape d'une part détruite, au rang de {@link #STAGES} : ce qu'elle porte ne tient plus (R-940). */
    public static final int DESTROYED = 4;

    /**
     * Les étapes où une part entre en passant de l'une à l'autre (R-1170) : elle qui s'aggrave entre dans chacune de celles
     * qu'elle franchit, dans l'ordre, la dernière comprise ; elle qui s'allège n'entre que dans celle où elle se retrouve.
     *
     * @param from l'étape d'avant, au rang de {@link #STAGES}
     * @param to l'étape d'après
     * @return les rangs des étapes, vide sans changement
     */
    public static List<Integer> entered(int from, int to) {
        if (to < from) {
            return List.of(to);
        }
        List<Integer> stages = new ArrayList<>();
        for (int stage = from + 1; stage <= to; stage++) {
            stages.add(stage);
        }
        return stages;
    }

    /**
     * Les actions d'étape qui arrivent avec C-43, C-44 et C-46 (M7) : refusées au schéma 19, nommées, plutôt qu'acceptées
     * sans rien faire (ADR-231, choix 13).
     */
    public static final Set<String> DEFERRED_ACTIONS = Set.of("break_joint", "detach_part", "spawn_debris");

    private Damage() {}

    /**
     * {@return le nom de chaque part que le {@code DEFN} compte, dans l'ordre de son rang} L'encodeur n'écrit pas une part
     * sans {@code root_node} : son rang n'est pas sa place dans le document.
     *
     * @param root la definition
     */
    public static List<String> partNames(JsonObject root) {
        return ranked(root).stream().map(part -> part.get("name").getAsString()).toList();
    }

    /** Les parts dans l'ordre de leur rang au {@code DEFN} : celles qui nomment un node racine. */
    private static List<JsonObject> ranked(JsonObject root) {
        List<JsonObject> found = new ArrayList<>();
        if (root.get("parts") instanceof JsonArray parts) {
            for (JsonElement element : parts) {
                if (element instanceof JsonObject part && part.get("root_node") != null && part.get("name") != null) {
                    found.add(part);
                }
            }
        }
        return found;
    }

    /**
     * Les seuils d'une part, en fractions de sa santé : elle est éraflée sous {@code scratched}, endommagée sous
     * {@code damaged}, gravement sous {@code heavy}, détruite à santé nulle.
     *
     * @param scratched le seuil d'éraflure
     * @param damaged le seuil de dommage
     * @param heavy le seuil de dommage grave
     */
    public record Stages(float scratched, float damaged, float heavy) {

        /** Ceux que la definition prend quand elle n'en dit rien. */
        public static final Stages DEFAULT = new Stages(DEFAULT_SCRATCHED, DEFAULT_DAMAGED, DEFAULT_HEAVY);

        /** {@return vrai si les seuils décroissent : {@code scratched ≥ damaged ≥ heavy}} */
        public boolean ordered() {
            return scratched >= damaged && damaged >= heavy;
        }
    }

    /**
     * Ce qu'une assembly fait aux entités vivantes qu'elle heurte (CAP-21) : chaque champ absent laisse le réglage du
     * serveur.
     *
     * @param hurt blesser les entités vivantes ; {@code null} : {@code physics.entity_damage}
     * @param push pousser les entités non joueuses ; {@code null} : {@code physics.entity_push}
     * @param multiplier le facteur des dégâts, 1 sans
     */
    public record EntityRule(Boolean hurt, Boolean push, double multiplier) {}

    /**
     * Ce que l'assembly fait à ceux qu'elle porte (CAP-21) : déclaré, jamais par défaut.
     *
     * @param multiplier le facteur de la courbe de dégâts, 1 sans
     * @param thresholdSpeed la vitesse relative en dessous de laquelle un impact ne blesse pas les occupants, en m/s
     */
    public record OccupantRule(double multiplier, double thresholdSpeed) {}

    /**
     * {@return la santé d'une part, en points de vie} 0 : elle n'a ni santé ni étape.
     *
     * @param part la part déclarée
     */
    public static float health(JsonObject part) {
        return part.get("health") instanceof JsonPrimitive value && value.isNumber() ? Math.max(0f, value.getAsFloat()) : 0f;
    }

    /**
     * {@return la part de l'énergie qu'une part transmet à sa parente, dans {@code [0, 1]}} 0 sans.
     *
     * @param part la part déclarée
     */
    public static float propagation(JsonObject part) {
        return part.get("propagation") instanceof JsonPrimitive value && value.isNumber()
                ? Math.min(1f, Math.max(0f, value.getAsFloat())) : 0f;
    }

    /**
     * {@return les seuils d'étape d'une part} Ceux qu'elle ne dit pas prennent leur défaut.
     *
     * @param part la part déclarée
     */
    public static Stages stages(JsonObject part) {
        if (!(part.get("stages") instanceof JsonObject declared)) {
            return Stages.DEFAULT;
        }
        return new Stages(threshold(declared, "scratched", DEFAULT_SCRATCHED), threshold(declared, "damaged", DEFAULT_DAMAGED),
                threshold(declared, "heavy", DEFAULT_HEAVY));
    }

    private static float threshold(JsonObject declared, String name, float fallback) {
        return declared.get(name) instanceof JsonPrimitive value && value.isNumber() ? value.getAsFloat() : fallback;
    }

    /**
     * {@return ce que la definition règle pour les entités qu'elle heurte, ou {@code null} sans {@code damage.entities}}
     *
     * @param root la definition
     */
    public static EntityRule entities(JsonObject root) {
        if (!(root.get("damage") instanceof JsonObject damage) || !(damage.get("entities") instanceof JsonObject declared)) {
            return null;
        }
        return new EntityRule(flag(declared, "hurt"), flag(declared, "push"), number(declared, "multiplier", 1.0));
    }

    /**
     * {@return ce que la definition règle pour les entités qu'elle heurte, jamais {@code null} : sans {@code damage.entities},
     * chaque champ est absent et le réglage du serveur s'applique (CAP-21)}
     *
     * @param root la definition
     */
    public static EntityRule entitiesOrDefault(JsonObject root) {
        EntityRule declared = entities(root);
        return declared != null ? declared : new EntityRule(null, null, 1.0);
    }

    /**
     * {@return ce que la definition règle pour ses occupants, ou {@code null} sans {@code damage.occupants} : ils ne
     * souffrent alors de rien}
     *
     * @param root la definition
     */
    public static OccupantRule occupants(JsonObject root) {
        if (!(root.get("damage") instanceof JsonObject damage) || !(damage.get("occupants") instanceof JsonObject declared)) {
            return null;
        }
        return new OccupantRule(number(declared, "multiplier", 1.0), number(declared, "threshold_speed", 0.0));
    }

    /**
     * {@return ce que chaque part fait aux entités qu'elle heurte, dans l'ordre des rangs du {@code DEFN} (CAP-21, A432)} Un
     * champ que {@code parts[].damage.entities} ne dit pas suit {@link #entitiesOrDefault}.
     *
     * @param root la definition
     */
    public static List<EntityRule> partEntities(JsonObject root) {
        EntityRule whole = entitiesOrDefault(root);
        List<EntityRule> rules = new ArrayList<>();
        for (JsonObject part : ranked(root)) {
            JsonObject declared = partRule(part, "entities");
            if (declared == null) {
                rules.add(whole);
                continue;
            }
            Boolean hurt = flag(declared, "hurt");
            Boolean push = flag(declared, "push");
            rules.add(new EntityRule(hurt != null ? hurt : whole.hurt(), push != null ? push : whole.push(),
                    number(declared, "multiplier", whole.multiplier())));
        }
        return rules;
    }

    /**
     * {@return ce que subissent les occupants quand chaque part est frappée, dans l'ordre des rangs du {@code DEFN} (CAP-21,
     * A432) ; {@code null} pour une part qui ne leur fait rien} Un champ que {@code parts[].damage.occupants} ne dit pas suit
     * {@link #occupants}.
     *
     * @param root la definition
     */
    public static List<OccupantRule> partOccupants(JsonObject root) {
        OccupantRule whole = occupants(root);
        List<OccupantRule> rules = new ArrayList<>();
        for (JsonObject part : ranked(root)) {
            JsonObject declared = partRule(part, "occupants");
            rules.add(declared == null ? whole
                    : new OccupantRule(number(declared, "multiplier", whole != null ? whole.multiplier() : 1.0),
                            number(declared, "threshold_speed", whole != null ? whole.thresholdSpeed() : 0.0)));
        }
        return rules;
    }

    private static JsonObject partRule(JsonObject part, String kind) {
        return part.get("damage") instanceof JsonObject damage && damage.get(kind) instanceof JsonObject declared
                ? declared : null;
    }

    private static Boolean flag(JsonObject declared, String name) {
        return declared.get(name) instanceof JsonPrimitive value && value.isBoolean() ? value.getAsBoolean() : null;
    }

    private static double number(JsonObject declared, String name, double fallback) {
        return declared.get(name) instanceof JsonPrimitive value && value.isNumber() ? value.getAsDouble() : fallback;
    }

    /**
     * {@return les facteurs que les étapes appliquent aux paramètres (CAP-39) : par part, par paramètre, le facteur de chaque
     * étape qu'elle déclare, dans l'ordre des étapes} Vide sans {@code damage.parameters}.
     *
     * @param root la definition
     */
    public static Map<String, Map<String, Map<Integer, Double>>> parameterFactors(JsonObject root) {
        if (!(root.get("damage") instanceof JsonObject damage) || !(damage.get("parameters") instanceof JsonObject parts)) {
            return Map.of();
        }
        Map<String, Map<String, Map<Integer, Double>>> found = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> part : parts.entrySet()) {
            if (!(part.getValue() instanceof JsonObject parameters)) {
                continue;
            }
            Map<String, Map<Integer, Double>> byParameter = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> parameter : parameters.entrySet()) {
                if (!(parameter.getValue() instanceof JsonObject byStage)) {
                    continue;
                }
                Map<Integer, Double> factors = new java.util.TreeMap<>();
                for (Map.Entry<String, JsonElement> stage : byStage.entrySet()) {
                    int rank = STAGES.indexOf(stage.getKey());
                    if (rank >= 0 && stage.getValue() instanceof JsonPrimitive factor && factor.isNumber()) {
                        factors.put(rank, factor.getAsDouble());
                    }
                }
                byParameter.put(parameter.getKey(), Collections.unmodifiableMap(factors));
            }
            found.put(part.getKey(), Collections.unmodifiableMap(byParameter));
        }
        return Collections.unmodifiableMap(found);
    }

    /**
     * {@return le facteur qu'une part à une étape donnée applique à un paramètre} Celui de la plus haute étape déclarée qui
     * ne dépasse pas l'étape de la part ; 1 si aucune n'est atteinte.
     *
     * @param factors les facteurs déclarés, par étape
     * @param stage l'étape de la part, dans l'ordre de {@link #STAGES}
     */
    public static double factor(Map<Integer, Double> factors, int stage) {
        // La plus haute, quel que soit l'ordre de la table.
        int reached = Integer.MIN_VALUE;
        for (int declared : factors.keySet()) {
            if (declared <= stage) {
                reached = Math.max(reached, declared);
            }
        }
        return factors.getOrDefault(reached, 1.0);
    }

    /**
     * Juge ce que la forme ne dit pas (ADR-236) : l'ordre des seuils d'une part, les zones, les actions d'étape que M7
     * apporte.
     *
     * @param root la definition
     * @param fault reçoit le chemin et le message de chaque faute
     */
    static void check(JsonObject root, BiConsumer<String, String> fault) {
        if (root.get("parts") instanceof JsonArray parts) {
            for (int i = 0; i < parts.size(); i++) {
                if (parts.get(i) instanceof JsonObject part && part.has("damage") && !part.has("root_node")) {
                    fault.accept("$.parts[" + i + "].damage",
                            "une part sans root_node ne porte aucun collider : sa règle ne s'appliquerait jamais");
                }
                if (parts.get(i) instanceof JsonObject part && part.get("stages") instanceof JsonObject) {
                    Stages stages = stages(part);
                    if (!stages.ordered()) {
                        fault.accept("$.parts[" + i + "].stages",
                                "les seuils décroissent : scratched ≥ damaged ≥ heavy (ici " + stages.scratched() + ", "
                                        + stages.damaged() + ", " + stages.heavy() + ")");
                    }
                }
            }
        }
        if (root.get("on_part_stage") instanceof JsonObject byPart) {
            for (Map.Entry<String, JsonElement> part : byPart.entrySet()) {
                if (!(part.getValue() instanceof JsonObject byStage)) {
                    continue;
                }
                for (Map.Entry<String, JsonElement> stage : byStage.entrySet()) {
                    if (!(stage.getValue() instanceof JsonObject actions)) {
                        continue;
                    }
                    for (String action : actions.keySet()) {
                        if (DEFERRED_ACTIONS.contains(action)) {
                            fault.accept("$.on_part_stage." + part.getKey() + "." + stage.getKey() + "." + action,
                                    "l'action « " + action + " » arrive avec la rupture, le détachement et les débris (M7) ; "
                                            + "au schéma 19 elle est refusée plutôt que ignorée");
                        }
                    }
                }
            }
        }
    }

    /**
     * Les zones : au plus {@value #MAX_ZONES}, des multiplicateurs dans {@code [0, 100]}, une chaîne de parents d'au plus
     * {@value #MAX_ZONE_DEPTH} niveaux. Une zone qui ne nomme que sa région n'est pas jugée ici : la région est celle de l'asset,
     * que seule la compilation native connaît, et elle y est refusée si l'asset ne l'a pas.
     * Une zone sans node, part ni région est une zone mère : elle ne couvre rien, et ses sous-zones la nomment.
     */
    static void checkZones(JsonObject root, BiConsumer<String, String> fault) {
        if (!(root.get("damage_zones") instanceof JsonArray zones)) {
            return;
        }
        if (zones.size() > MAX_ZONES) {
            fault.accept("$.damage_zones", zones.size() + " zones, au plus " + MAX_ZONES);
            return;
        }
        Map<String, String> parents = new LinkedHashMap<>();
        for (int i = 0; i < zones.size(); i++) {
            if (!(zones.get(i) instanceof JsonObject zone)) {
                continue;
            }
            String path = "$.damage_zones[" + i + "]";
            for (String field : List.of("multiplier", "deform_multiplier")) {
                if (zone.get(field) instanceof JsonPrimitive value && value.isNumber()
                        && !(value.getAsDouble() >= 0.0 && value.getAsDouble() <= MAX_MULTIPLIER)) {
                    fault.accept(path + "." + field, "dans [0, " + MAX_MULTIPLIER + "] (ici " + value.getAsDouble() + ")");
                }
            }
            if (zone.get("name") instanceof JsonPrimitive name && zone.get("parent") instanceof JsonPrimitive parent) {
                parents.putIfAbsent(name.getAsString(), parent.getAsString());
            }
        }
        for (Map.Entry<String, String> zone : parents.entrySet()) {
            int depth = 0;
            String current = zone.getValue();
            while (current != null && depth <= MAX_ZONE_DEPTH + zones.size()) {
                depth++;
                current = parents.get(current);
            }
            if (depth > MAX_ZONE_DEPTH) {
                fault.accept("$.damage_zones", "la zone « " + zone.getKey() + " » a " + depth + " niveaux de parents, au plus "
                        + MAX_ZONE_DEPTH);
                return;
            }
        }
    }

    /**
     * Une zone telle que le natif la lit.
     *
     * @param name son nom
     * @param node le node qu'elle couvre, {@code null} sans
     * @param part le nom de la part qu'elle couvre, {@code null} sans
     * @param parent le nom de sa zone parente, {@code null} sans
     * @param multiplier le multiplicateur de l'énergie reçue
     * @param deformMultiplier le multiplicateur de la part qui déforme
     * @param region le nom de sa région, {@code null} sans
     * @param index son rang dans {@code damage_zones}
     */
    public record Zone(String name, String node, String part, String parent, float multiplier, float deformMultiplier,
            String region, int index) {}

    /**
     * {@return les zones d'une definition, dans l'ordre de leur déclaration : le rang d'une zone est celui que
     * {@code ImpactDesc.zone} porte}
     *
     * @param root la definition
     */
    public static List<Zone> zones(JsonObject root) {
        if (!(root.get("damage_zones") instanceof JsonArray zones)) {
            return List.of();
        }
        List<Zone> found = new ArrayList<>();
        for (int i = 0; i < zones.size(); i++) {
            if (!(zones.get(i) instanceof JsonObject zone)) {
                continue;
            }
            found.add(new Zone(text(zone, "name"), text(zone, "node"), text(zone, "part"), text(zone, "parent"),
                    (float) number(zone, "multiplier", 1.0), (float) number(zone, "deform_multiplier", 1.0),
                    text(zone, "region"), i));
        }
        return List.copyOf(found);
    }

    private static String text(JsonObject object, String name) {
        return object.get(name) instanceof JsonPrimitive value && value.isString() ? value.getAsString() : null;
    }
}
