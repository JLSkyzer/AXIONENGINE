package dev.axion.render;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.axion.definition.Damage;
import dev.axion.definition.DeformRules;
import dev.axion.definition.PartVariants;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntUnaryOperator;

/**
 * Ce qu'une part montre à son étape de dommage : les nodes de {@code parts[].meshes} (R-1232, R-1243) et
 * {@code hide_when_destroyed}. {@link DeformFallback#variant} choisit la variante ; ici, elle devient des nodes à masquer.
 *
 * <ul>
 *   <li>{@code damaged} et {@code destroyed} ne se dessinent que quand leur variante est choisie.</li>
 *   <li>{@code intact} se cache quand une autre la remplace ; non déclaré, la variante s'ajoute à la part.</li>
 *   <li>Une variante que la part ne déclare pas cède à la moins abîmée qu'elle déclare, l'intacte à défaut.</li>
 *   <li>Une part que le champ ne peut pas montrer — sans région, {@code no_deform}, {@code deformation.enabled: false} — prend ses
 *       variantes comme à {@code Q-0}, à tout niveau : rien d'autre ne dirait son dommage.</li>
 * </ul>
 *
 * <p>Logique pure.
 */
public final class StageMeshes {

    /**
     * Une part qui montre autre chose selon son étape ; un node à {@code -1} n'est pas déclaré, ou l'asset ne l'a pas.
     *
     * @param rank son rang dans le {@code DEFN}
     * @param root son node racine
     * @param vanishes vrai si elle ne se dessine plus une fois détruite
     * @param fielded vrai si le champ peut montrer son dommage
     * @param intact le node de la variante intacte
     * @param damaged celui de l'abîmée
     * @param destroyed celui de la détruite
     */
    private record Part(int rank, int root, boolean vanishes, boolean fielded, int intact, int damaged, int destroyed) {}

    private final List<Part> parts;
    private final int nodes;

    private StageMeshes(List<Part> parts, int nodes) {
        this.parts = List.copyOf(parts);
        this.nodes = nodes;
    }

    /**
     * {@return vrai si une part montre autre chose selon son étape} Il n'y a sinon rien à lire de l'asset.
     *
     * @param root la definition
     */
    public static boolean declared(JsonObject root) {
        if (root.get("parts") instanceof JsonArray listed) {
            for (JsonElement element : listed) {
                if (element instanceof JsonObject part && (DeformRules.vanishes(part)
                        || PartVariants.executed(root) && part.get("meshes") instanceof JsonObject)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * {@return ce que les parts d'une definition montrent selon leur étape, ou {@code null} : rien n'en dépend}
     *
     * @param root la definition, acceptée
     * @param names les noms des nodes de l'asset, dans leur ordre
     * @param parents le parent de chaque node ({@link NodeLooks#parents}), un parent avant ses enfants
     * @param geometry les régions de déformation de l'asset, ou {@code null} : il n'en a pas
     * @param note reçoit ce qui se charge et ne se verra pas
     */
    public static StageMeshes of(JsonObject root, List<String> names, int[] parents, DeformGeometry geometry,
            Consumer<String> note) {
        if (parents == null || !declared(root) || !(root.get("parts") instanceof JsonArray listed)) {
            return null;
        }
        // Le rang du DEFN : l'encodeur saute les parts sans root_node.
        List<JsonObject> declared = new ArrayList<>();
        List<Integer> roots = new ArrayList<>();
        for (JsonElement element : listed) {
            if (element instanceof JsonObject part && part.get("root_node") instanceof JsonPrimitive node) {
                declared.add(part);
                roots.add(names.indexOf(node.getAsString()));
            }
        }
        Set<Integer> carrying = carrying(geometry, roots, parents);
        boolean deforms = DeformRules.enabled(root);
        boolean executed = PartVariants.executed(root);
        List<Part> parts = new ArrayList<>();
        for (int rank = 0; rank < declared.size(); rank++) {
            JsonObject part = declared.get(rank);
            JsonObject meshes = executed && part.get("meshes") instanceof JsonObject shown ? shown : new JsonObject();
            Part read = new Part(rank, roots.get(rank), DeformRules.vanishes(part),
                    deforms && !DeformRules.rigid(part) && carrying.contains(rank),
                    node(meshes, "intact", names), node(meshes, "damaged", names), node(meshes, "destroyed", names));
            if (read.vanishes() || read.damaged() >= 0 || read.destroyed() >= 0) {
                parts.add(read);
                notes(read, part.get("name"), parents, note);
            }
        }
        return parts.isEmpty() ? null : new StageMeshes(parts, names.size());
    }

    /**
     * {@return les nodes à masquer, leurs enfants avec eux ; {@code null} si aucun}
     *
     * @param stages l'étape de chaque part, par son rang dans le {@code DEFN}
     * @param level le niveau de déformation que l'assembly montre, de 0 à 4 ; 0 si le serveur ne déforme rien
     */
    public boolean[] hidden(IntUnaryOperator stages, int level) {
        boolean[] hidden = null;
        for (Part part : parts) {
            int stage = stages.applyAsInt(part.rank());
            int shown = shown(part, stage, part.fielded() ? level : 0);
            for (int node : new int[] {
                part.vanishes() && stage >= Damage.DESTROYED ? part.root() : -1,
                shown == DeformFallback.INTACT ? -1 : part.intact(),
                shown == DeformFallback.DAMAGED ? -1 : part.damaged(),
                shown == DeformFallback.DESTROYED ? -1 : part.destroyed()
            }) {
                if (node >= 0) {
                    hidden = hidden == null ? new boolean[nodes] : hidden;
                    hidden[node] = true;
                }
            }
        }
        return hidden;
    }

    /** La variante montrée : celle de l'étape, ou la moins abîmée que la part déclare. */
    private static int shown(Part part, int stage, int level) {
        int variant = DeformFallback.variant(stage, level);
        if (variant == DeformFallback.DESTROYED && part.destroyed() < 0) {
            variant = DeformFallback.variant(Math.min(stage, Damage.DESTROYED - 1), level);
        }
        return variant == DeformFallback.DAMAGED && part.damaged() < 0 ? DeformFallback.INTACT : variant;
    }

    private static int node(JsonObject meshes, String key, List<String> names) {
        JsonElement declared = meshes.get(key);
        return declared == null || declared instanceof JsonNull ? -1 : names.indexOf(declared.getAsString());
    }

    /** Les parts qui portent une région : celle du plus proche ancêtre déclaré, la première à défaut, comme le natif. */
    private static Set<Integer> carrying(DeformGeometry geometry, List<Integer> roots, int[] parents) {
        Set<Integer> out = new HashSet<>();
        for (int region = 0; geometry != null && region < geometry.regionCount(); region++) {
            int owner = -1;
            for (int node = geometry.rootNode(region); node >= 0 && node < parents.length && owner < 0; node = parents[node]) {
                owner = roots.indexOf(node);
            }
            out.add(Math.max(owner, 0));
        }
        return out;
    }

    /** Dit ce qui ne se verra jamais : une variante sous un node que son choix masque. */
    private static void notes(Part part, JsonElement name, int[] parents, Consumer<String> note) {
        String label = "part « " + (name == null ? "?" : name.getAsString()) + " »";
        if (under(part.damaged(), part.intact(), parents)) {
            note.accept(label + " : le node de meshes.damaged est sous celui de meshes.intact, qui se cache quand il se montre");
        }
        if (under(part.destroyed(), part.intact(), parents)) {
            note.accept(label + " : le node de meshes.destroyed est sous celui de meshes.intact, qui se cache quand il se montre");
        }
        if (part.vanishes() && under(part.destroyed(), part.root(), parents)) {
            note.accept(label + " : hide_when_destroyed cache le root_node, et le node de meshes.destroyed est dessous");
        }
    }

    private static boolean under(int node, int ancestor, int[] parents) {
        for (int at = node; ancestor >= 0 && at >= 0 && at < parents.length; at = parents[at]) {
            if (at == ancestor) {
                return true;
            }
        }
        return false;
    }
}
