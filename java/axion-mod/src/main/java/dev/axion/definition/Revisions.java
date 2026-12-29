package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.axion.api.assembly.Parameters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * La révision d'une definition et ce qui la fait évoluer sous des assemblies sauvegardées (ADR-175 D3, schéma 7) : un
 * numéro, les renommages qui mènent d'une révision à la suivante, et les identifiants qu'elle remplace. Une migration ne
 * crée ni ne calcule rien : elle renomme ; la logique reste en Java (ADR-160 Q4). Logique pure, sans Forge.
 *
 * @param revision la révision de la definition, 1 sans {@code revision}
 * @param migrations les migrations, par {@code from} croissant
 * @param replaces les identifiants des definitions qu'elle remplace, dans l'ordre du document
 */
public record Revisions(int revision, List<Migration> migrations, List<String> replaces) {

    /**
     * Ce qu'une migration renomme, dans l'ordre de la documentation ; {@code stores} au schéma 8 (ADR-182 D6),
     * {@code thrusters} au schéma 12 (ADR-204 D2, CAP-38), {@code loads} au schéma 17 (ADR-217 D7), {@code ballasts} au
     * schéma 18 (ADR-213 D7), {@code surfaces} et {@code envelopes} au schéma 18 aussi (ADR-214 D4, D7), {@code legs} et
     * {@code gaits} au schéma 18 de même (ADR-219 D8), {@code bogies} de même (ADR-218 D6, tranche 8).
     */
    public static final List<String> KINDS = List.of("nodes", "joints", "variables", "seats", "sockets", "parameters",
            "stores", "thrusters", "loads", "ballasts", "surfaces", "envelopes", "legs", "gaits", "bogies", "parts", "regions");

    /**
     * {@return ce qu'une migration renomme au schéma {@code version}}
     *
     * @param version le schéma
     */
    static List<String> kinds(int version) {
        return version >= DefinitionRegistry.SCHEMA_TWENTY ? KINDS
                : version >= DefinitionRegistry.SCHEMA_EIGHTEEN ? KINDS.subList(0, KINDS.size() - 2)
                : version >= DefinitionRegistry.SCHEMA_SEVENTEEN ? KINDS.subList(0, KINDS.size() - 8)
                : version >= DefinitionRegistry.SCHEMA_TWELVE ? KINDS.subList(0, KINDS.size() - 9)
                : version >= 8 ? KINDS.subList(0, KINDS.size() - 10) : KINDS.subList(0, KINDS.size() - 11);
    }

    /** Migrations d'une definition, au plus. */
    public static final int MAX_MIGRATIONS = 64;

    /** Renommages d'une catégorie dans une migration, au plus. */
    public static final int MAX_RENAMES = 256;

    /** Definitions qu'une definition remplace, au plus. */
    public static final int MAX_REPLACES = 8;

    /** Une definition sans révision déclarée. */
    public static final Revisions NONE = new Revisions(1, List.of(), List.of());

    /**
     * Les renommages qui mènent de la révision {@code from} à la suivante.
     *
     * @param from la révision de départ
     * @param renames pour chaque catégorie de {@link #KINDS}, ancien nom → nouveau nom
     */
    public record Migration(int from, Map<String, Map<String, String>> renames) {

        /** Copie les tables. */
        public Migration {
            Map<String, Map<String, String>> copy = new LinkedHashMap<>();
            renames.forEach((kind, names) -> copy.put(kind, Map.copyOf(names)));
            renames = java.util.Collections.unmodifiableMap(copy);
        }

        /**
         * {@return les renommages d'une catégorie, vides sans}
         *
         * @param kind une catégorie de {@link Revisions#KINDS}
         */
        public Map<String, String> of(String kind) {
            return renames.getOrDefault(kind, Map.of());
        }
    }

    /** Copie les listes. */
    public Revisions {
        migrations = List.copyOf(migrations);
        replaces = List.copyOf(replaces);
    }

    /**
     * {@return la révision et les migrations d'une definition acceptée au schéma 7, {@link #NONE} avant}
     *
     * @param root document de la definition
     */
    public static Revisions of(JsonObject root) {
        if (!(root.get("schema") instanceof JsonPrimitive schema) || schema.getAsInt() < 7) {
            return NONE;
        }
        int revision = root.get("revision") instanceof JsonPrimitive number && number.isNumber()
                ? number.getAsInt() : 1;
        List<Migration> migrations = new ArrayList<>();
        if (root.get("migrations") instanceof JsonArray declared) {
            for (JsonElement element : declared) {
                if (!(element instanceof JsonObject migration) || !(migration.get("from") instanceof JsonPrimitive from)
                        || !from.isNumber()) {
                    continue;
                }
                Map<String, Map<String, String>> renames = new LinkedHashMap<>();
                if (migration.get("rename") instanceof JsonObject rename) {
                    for (String kind : KINDS) {
                        if (rename.get(kind) instanceof JsonObject names) {
                            Map<String, String> table = new LinkedHashMap<>();
                            names.entrySet().forEach(entry -> {
                                if (entry.getValue() instanceof JsonPrimitive to && to.isString()) {
                                    table.put(entry.getKey(), to.getAsString());
                                }
                            });
                            renames.put(kind, table);
                        }
                    }
                }
                carryThrusterParameters(renames);
                carryLoadParameters(renames);
                carrySurfaceParameters(renames);
                carryEnvelopeParameters(renames);
                carryStoreParameters(renames);
                carryJointParameters(renames);
                migrations.add(new Migration(from.getAsInt(), renames));
            }
        }
        migrations.sort(Comparator.comparingInt(Migration::from));
        List<String> replaces = new ArrayList<>();
        if (root.get("replaces") instanceof JsonArray ids) {
            ids.forEach(id -> {
                if (id instanceof JsonPrimitive text && text.isString()) {
                    replaces.add(text.getAsString());
                }
            });
        }
        return new Revisions(revision, migrations, replaces);
    }

    /**
     * Le réglage d'une charge porte son nom ({@code load.<nom>.max_mass}) : il la suit quand {@code loads} la renomme
     * (ADR-217 D7, CAP-38), où un renommage déclaré dans {@code parameters} l'emporte.
     */
    private static void carryLoadParameters(Map<String, Map<String, String>> renames) {
        Map<String, String> loads = renames.getOrDefault("loads", Map.of());
        if (loads.isEmpty()) {
            return;
        }
        Map<String, String> parameters = new LinkedHashMap<>(renames.getOrDefault("parameters", Map.of()));
        loads.forEach((from, to) -> parameters.putIfAbsent(Parameters.loadMaxMass(from), Parameters.loadMaxMass(to)));
        renames.put("parameters", parameters);
    }

    /**
     * Le volume d'une enveloppe porte son nom ({@code envelope.<nom>.volume}) : il la suit quand {@code envelopes} la
     * renomme (ADR-214 D7, CAP-38), où un renommage déclaré dans {@code parameters} l'emporte.
     */
    private static void carryEnvelopeParameters(Map<String, Map<String, String>> renames) {
        Map<String, String> envelopes = renames.getOrDefault("envelopes", Map.of());
        if (envelopes.isEmpty()) {
            return;
        }
        Map<String, String> parameters = new LinkedHashMap<>(renames.getOrDefault("parameters", Map.of()));
        envelopes.forEach((from, to) -> parameters.putIfAbsent(Parameters.envelopeVolume(from),
                Parameters.envelopeVolume(to)));
        renames.put("parameters", parameters);
    }

    /**
     * Le débit d'une réserve porte son nom ({@code energy.<nom>.feed}) : il la suit quand {@code stores} la renomme
     * (ADR-229, CAP-38), où un renommage déclaré dans {@code parameters} l'emporte.
     */
    private static void carryStoreParameters(Map<String, Map<String, String>> renames) {
        Map<String, String> stores = renames.getOrDefault("stores", Map.of());
        if (stores.isEmpty()) {
            return;
        }
        Map<String, String> parameters = new LinkedHashMap<>(renames.getOrDefault("parameters", Map.of()));
        stores.forEach((from, to) -> parameters.putIfAbsent(Parameters.storeFeed(from), Parameters.storeFeed(to)));
        renames.put("parameters", parameters);
    }

    /**
     * Les facteurs d'une surface portante portent son nom ({@code surface.<nom>.lift} et {@code .drag}) : ils la suivent
     * quand {@code surfaces} la renomme (ADR-214 D4, CAP-38), où un renommage déclaré dans {@code parameters} l'emporte.
     */
    private static void carrySurfaceParameters(Map<String, Map<String, String>> renames) {
        Map<String, String> surfaces = renames.getOrDefault("surfaces", Map.of());
        if (surfaces.isEmpty()) {
            return;
        }
        Map<String, String> parameters = new LinkedHashMap<>(renames.getOrDefault("parameters", Map.of()));
        surfaces.forEach((from, to) -> {
            parameters.putIfAbsent(Parameters.surfaceLift(from), Parameters.surfaceLift(to));
            parameters.putIfAbsent(Parameters.surfaceDrag(from), Parameters.surfaceDrag(to));
        });
        renames.put("parameters", parameters);
    }

    /**
     * Les réglages d'un moteur de joint portent le nom de son joint ({@code joint.<nom>.max_force} et
     * {@code .max_speed}) : ils le suivent quand {@code joints} le renomme (ADR-216 D4, CAP-38), où un renommage déclaré
     * dans {@code parameters} l'emporte.
     */
    private static void carryJointParameters(Map<String, Map<String, String>> renames) {
        Map<String, String> joints = renames.getOrDefault("joints", Map.of());
        if (joints.isEmpty()) {
            return;
        }
        Map<String, String> parameters = new LinkedHashMap<>(renames.getOrDefault("parameters", Map.of()));
        joints.forEach((from, to) -> {
            parameters.putIfAbsent(Parameters.jointMaxForce(from), Parameters.jointMaxForce(to));
            parameters.putIfAbsent(Parameters.jointMaxSpeed(from), Parameters.jointMaxSpeed(to));
        });
        renames.put("parameters", parameters);
    }

    /**
     * Le réglage d'un propulseur porte son nom ({@code thruster.<nom>.max_thrust}) : il le suit quand {@code thrusters} le
     * renomme (ADR-204 D2, CAP-38), sans que l'auteur ait à le redire dans {@code parameters}, où un renommage déclaré
     * l'emporte.
     */
    private static void carryThrusterParameters(Map<String, Map<String, String>> renames) {
        Map<String, String> thrusters = renames.getOrDefault("thrusters", Map.of());
        if (thrusters.isEmpty()) {
            return;
        }
        Map<String, String> parameters = new LinkedHashMap<>(renames.getOrDefault("parameters", Map.of()));
        thrusters.forEach((from, to) ->
                parameters.putIfAbsent(Parameters.thrusterMaxThrust(from), Parameters.thrusterMaxThrust(to)));
        renames.put("parameters", parameters);
    }

    /**
     * {@return les migrations qui mènent un état sauvegardé à cette révision, dans l'ordre} Celles dont {@code from} va de
     * la révision sauvegardée à celle-ci, exclue : un état déjà à la révision courante n'en subit aucune.
     *
     * @param saved la révision que l'état gardait
     */
    public List<Migration> chain(int saved) {
        return migrations.stream().filter(migration -> migration.from() >= saved && migration.from() < revision)
                .toList();
    }

    /**
     * {@return le nom que porte à cette révision un nom écrit à la révision {@code saved}, ou vide si une migration l'a
     * donné à un autre} La règle de {@link #successors}, pour un nom seul : un nom resté tel que la migration attribue
     * à un autre disparaît (ADR-179 D2).
     *
     * @param kind une catégorie de {@link #KINDS}
     * @param saved la révision que le nom avait
     * @param name le nom écrit
     */
    public java.util.Optional<String> follow(String kind, int saved, String name) {
        String current = name;
        for (Migration step : chain(saved)) {
            Map<String, String> table = step.of(kind);
            if (table.containsKey(current)) {
                current = table.get(current);
            } else if (table.containsValue(current)) {
                return java.util.Optional.empty();
            }
        }
        return java.util.Optional.of(current);
    }

    /**
     * {@return pour chaque nom d'une catégorie tenu à la révision {@code saved}, le nom qu'il porte à celle-ci} Les
     * migrations s'enchaînent ; dans l'une, les renommages valent tous à la fois, et un nom resté tel qu'un autre vient
     * prendre disparaît : il n'a pas d'entrée. C'est ce qu'une migration fait aux clés d'un état sauvegardé.
     *
     * @param kind une catégorie de {@link #KINDS}
     * @param saved la révision que les noms avaient
     * @param names les noms tenus
     */
    public Map<String, String> successors(String kind, int saved, java.util.Collection<String> names) {
        Map<String, String> current = new LinkedHashMap<>();
        names.forEach(name -> current.put(name, name));
        for (Migration step : chain(saved)) {
            Map<String, String> table = step.of(kind);
            java.util.Set<String> taken = new java.util.HashSet<>();
            current.values().forEach(name -> {
                if (table.containsKey(name)) {
                    taken.add(table.get(name));
                }
            });
            current.values().removeIf(name -> !table.containsKey(name) && taken.contains(name));
            current.replaceAll((first, name) -> table.getOrDefault(name, name));
        }
        return current;
    }
}
