package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.axion.definition.Seating.NodeAction;
import dev.axion.definition.Seating.NodeActionKind;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Les actions que la santé d'une part déclenche (13.4, R-1170, ADR-236 D12) : {@code on_part_stage}, compilé.
 *
 * <p>Chaque part porte, par étape, la liste de ses actions, dans l'ordre fixe de {@link #ORDER}. La part se retrouve par son
 * rang dans le {@code DEFN} (celui que {@code PartDamageReport} porte), qui ignore les parts sans {@code root_node}.
 *
 * <p><strong>Entrer dans une étape</strong> joue ses actions : une part qui s'aggrave de plusieurs étapes d'un coup joue
 * celles qu'elle a franchies, dans l'ordre, la dernière comprise ; une part qui s'allège (une réparation) ne joue que celle
 * où elle se retrouve, pour que {@code show_node} sous {@code INTACT} rende ce que {@code hide_node} sous {@code DAMAGED}
 * avait caché.
 */
public final class PartStageActions {

    /** Aucune action. */
    public static final PartStageActions NONE = new PartStageActions(List.of(), List.of());

    /** L'ordre dans lequel les actions d'une étape se jouent, le même sur tous les serveurs (C-16). */
    public static final List<String> ORDER = List.of("set_variable", "emit_event", "hide_node", "show_node", "swap_mesh",
            "set_material_param", "jam_joint", "disable_seat", "play_animation");

    /**
     * Le désalignement d'ancrage, en blocs, d'un {@code jam_joint} (13.4) : valeur de conception, à régler à l'œil. Le
     * natif le lit comme celui de {@code JAM_JOINT} (ADR-153 D2).
     */
    public static final float JAM_MISALIGNMENT = 0.05f;

    private final List<String> parts;
    private final List<Map<Integer, List<NodeAction>>> byRank;

    private PartStageActions(List<String> parts, List<Map<Integer, List<NodeAction>>> byRank) {
        this.parts = List.copyOf(parts);
        this.byRank = List.copyOf(byRank);
    }

    /** {@return vrai si aucune part n'a d'action} */
    public boolean isEmpty() {
        return byRank.stream().allMatch(Map::isEmpty);
    }

    /** {@return le nom de la part de ce rang du {@code DEFN}, {@code null} hors de la table} */
    public String partName(int rank) {
        return rank >= 0 && rank < parts.size() ? parts.get(rank) : null;
    }

    /** {@return toutes les actions, de toutes les parts et de toutes les étapes} */
    public List<NodeAction> all() {
        List<NodeAction> all = new ArrayList<>();
        byRank.forEach(stages -> stages.values().forEach(all::addAll));
        return all;
    }

    /**
     * Les actions d'un changement d'étape.
     *
     * @param rank le rang de la part dans le {@code DEFN}
     * @param from l'étape d'avant
     * @param to l'étape d'après
     * @return les actions à jouer, dans l'ordre ; vide sans action ou sans changement
     */
    public List<NodeAction> entering(int rank, int from, int to) {
        if (rank < 0 || rank >= byRank.size() || from == to) {
            return List.of();
        }
        Map<Integer, List<NodeAction>> stages = byRank.get(rank);
        if (stages.isEmpty()) {
            return List.of();
        }
        List<NodeAction> played = new ArrayList<>();
        if (to > from) {
            for (int stage = from + 1; stage <= to; stage++) {
                played.addAll(stages.getOrDefault(stage, List.of()));
            }
        } else {
            played.addAll(stages.getOrDefault(to, List.of()));
        }
        return played;
    }

    /**
     * Compile {@code on_part_stage} d'une definition acceptée.
     *
     * @param root le document, accepté aux étapes 1 à 3
     * @param byPath le node que le natif a résolu pour chaque référence, par son chemin JSON
     * @param variables les variables de la definition
     * @param seatRanks le rang de chaque siège, par son nom
     * @return la table, {@link #NONE} sans action
     */
    static PartStageActions of(JsonObject root, Map<String, Integer> byPath, Variables variables,
            Map<String, Integer> seatRanks) {
        if (!(root.get("on_part_stage") instanceof JsonObject declared) || declared.size() == 0
                || !(root.get("parts") instanceof JsonArray list)) {
            return NONE;
        }
        List<String> names = new ArrayList<>();
        List<Map<Integer, List<NodeAction>>> byRank = new ArrayList<>();
        for (JsonElement element : list) {
            if (!(element instanceof JsonObject part) || part.get("root_node") == null) {
                continue;
            }
            String name = part.get("name").getAsString();
            names.add(name);
            Map<Integer, List<NodeAction>> stages = new LinkedHashMap<>();
            if (declared.get(name) instanceof JsonObject perStage) {
                for (int stage = 0; stage < Damage.STAGES.size(); stage++) {
                    if (perStage.get(Damage.STAGES.get(stage)) instanceof JsonObject step) {
                        String at = StrictJson.member(StrictJson.member(StrictJson.member("$", "on_part_stage"), name),
                                Damage.STAGES.get(stage));
                        List<NodeAction> actions = actions(root, step, at, byPath, variables, seatRanks);
                        if (!actions.isEmpty()) {
                            stages.put(stage, actions);
                        }
                    }
                }
            }
            byRank.add(stages);
        }
        PartStageActions compiled = new PartStageActions(names, byRank);
        return compiled.isEmpty() ? NONE : compiled;
    }

    private static List<NodeAction> actions(JsonObject root, JsonObject step, String at, Map<String, Integer> byPath,
            Variables variables, Map<String, Integer> seatRanks) {
        List<NodeAction> actions = new ArrayList<>();
        for (String key : ORDER) {
            JsonElement value = step.get(key);
            if (value == null) {
                continue;
            }
            String path = at + "." + key;
            switch (key) {
                case "set_variable" -> {
                    // Les noms se jugent à la definition ; l'ordre de la table est celui des clés du document.
                    for (Map.Entry<String, JsonElement> entry : value.getAsJsonObject().entrySet()) {
                        int variable = variables.indexOf(entry.getKey());
                        if (variable >= 0) {
                            actions.add(new NodeAction(NodeActionKind.SET_VARIABLE, variable, entry.getKey(), Float.NaN,
                                    null, -1, null, Variables.value(entry.getValue())));
                        }
                    }
                }
                case "emit_event" -> actions.add(NodeAction.emit(value.getAsString(), 1.0));
                case "hide_node" -> actions.add(new NodeAction(NodeActionKind.HIDE, node(byPath, path),
                        value.getAsString(), Float.NaN, null));
                case "show_node" -> actions.add(new NodeAction(NodeActionKind.SHOW, node(byPath, path),
                        value.getAsString(), Float.NaN, null));
                case "swap_mesh" -> {
                    JsonObject swap = value.getAsJsonObject();
                    String with = swap.get("with") == null || swap.get("with").isJsonNull()
                            ? null
                            : swap.get("with").getAsString();
                    actions.add(new NodeAction(NodeActionKind.SWAP, node(byPath, path + ".node"),
                            swap.get("node").getAsString(), Float.NaN, null,
                            with == null ? -1 : node(byPath, path + ".with"), with));
                }
                case "set_material_param" -> {
                    JsonObject param = value.getAsJsonObject();
                    boolean emissive = "emissive".equals(param.get("param").getAsString());
                    float[] color = null;
                    if (!emissive) {
                        JsonArray rgb = param.get("value").getAsJsonArray();
                        color = new float[] {rgb.get(0).getAsFloat(), rgb.get(1).getAsFloat(), rgb.get(2).getAsFloat()};
                    }
                    actions.add(new NodeAction(NodeActionKind.MATERIAL, node(byPath, path + ".node"),
                            param.get("node").getAsString(), emissive ? param.get("value").getAsFloat() : Float.NaN,
                            color));
                }
                case "jam_joint" -> actions.add(new NodeAction(NodeActionKind.JAM_JOINT,
                        jointRank(root, value.getAsString()), value.getAsString(), Float.NaN, null));
                case "disable_seat" -> actions.add(new NodeAction(NodeActionKind.DISABLE_SEAT,
                        seatRanks.getOrDefault(value.getAsString(), -1), value.getAsString(), Float.NaN, null));
                case "play_animation" -> {
                    String animation = value.getAsString();
                    JsonObject played = root.get("animations") instanceof JsonObject animations
                            && animations.get(animation) instanceof JsonObject declared ? declared : null;
                    String clip = played != null && played.get("clip") != null ? played.get("clip").getAsString()
                            : animation;
                    int layer = played != null && played.has("layer") ? played.get("layer").getAsInt() : 0;
                    actions.add(new NodeAction(NodeActionKind.PLAY_ANIMATION, layer, clip, Float.NaN, null));
                }
                default -> { }
            }
        }
        return actions;
    }

    private static int node(Map<String, Integer> byPath, String path) {
        Integer node = byPath.get(path);
        if (node == null) {
            throw new IllegalArgumentException("le node de " + path + " n'a pas été résolu");
        }
        return node;
    }

    /** Le rang du joint dans la definition : celui que {@code JAM_JOINT} désigne. */
    private static int jointRank(JsonObject root, String name) {
        if (root.get("joints") instanceof JsonArray joints) {
            Map<String, Integer> ranks = new HashMap<>();
            for (int i = 0; i < joints.size(); i++) {
                if (joints.get(i) instanceof JsonObject joint && joint.get("name") != null) {
                    ranks.putIfAbsent(joint.get("name").getAsString(), i);
                }
            }
            return ranks.getOrDefault(name, -1);
        }
        return -1;
    }
}
