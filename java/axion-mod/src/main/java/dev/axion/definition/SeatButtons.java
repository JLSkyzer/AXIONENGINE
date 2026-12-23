package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiConsumer;

/**
 * Les boutons qu'un occupant peut actionner sans se lever (CAP-19, ADR-218) : {@code seats[].buttons}, des nodes de sa
 * propre assembly qui portent une interaction ou un siège. Minecraft ne vise pas l'entité que le joueur chevauche, sauf quand
 * son œil est dans la boîte de cette entité : un siège au dehors, ou en haut d'un véhicule bas, n'atteint aucun bouton sans
 * cette liste. Logique pure, sans Forge.
 *
 * <p>Un siège qui déclare sa liste, même vide, n'actionne qu'elle, au serveur aussi. Un siège qui n'en déclare pas garde ce
 * que Minecraft lui laisse atteindre.
 */
public final class SeatButtons {

    /** Le nombre de boutons d'un siège, au plus. */
    public static final int MAX = 32;

    private SeatButtons() {}

    /**
     * {@return vrai si un siège déclare ses boutons, fût-ce une liste vide}
     *
     * @param root la definition, déjà jugée
     * @param seat rang du siège
     */
    public static boolean declared(JsonObject root, int seat) {
        return root.get("seats") instanceof JsonArray seats && seat >= 0 && seat < seats.size()
                && seats.get(seat) instanceof JsonObject declared && declared.has("buttons");
    }

    /**
     * {@return les nodes que l'occupant d'un siège peut actionner, dans l'ordre déclaré ; vide sans liste ou siège inconnu}
     *
     * @param root la definition, déjà jugée
     * @param seat rang du siège
     */
    public static Set<String> of(JsonObject root, int seat) {
        Set<String> buttons = new LinkedHashSet<>();
        if (root.get("seats") instanceof JsonArray seats && seat >= 0 && seat < seats.size()
                && seats.get(seat) instanceof JsonObject declared && declared.get("buttons") instanceof JsonArray list) {
            for (JsonElement each : list) {
                buttons.add(each.getAsString());
            }
        }
        return buttons;
    }

    /**
     * {@return le node d'un siège tel que la definition le nomme, vide sans}
     *
     * @param root la definition, déjà jugée
     * @param seat rang du siège
     */
    public static String seatNode(JsonObject root, int seat) {
        return root.get("seats") instanceof JsonArray seats && seat >= 0 && seat < seats.size()
                && seats.get(seat) instanceof JsonObject declared && declared.get("node") instanceof JsonPrimitive node
                        ? node.getAsString() : "";
    }

    /**
     * Juge les boutons de chaque siège : un bouton porte une interaction ou un siège, et ne se nomme qu'une fois.
     *
     * @param root la definition
     * @param fault reçoit le chemin et le message de chaque faute
     */
    static void check(JsonObject root, BiConsumer<String, String> fault) {
        if (!(root.get("seats") instanceof JsonArray seats)) {
            return;
        }
        Set<String> known = new TreeSet<>();
        nodes(seats, known);
        nodes(root.get("interaction"), known);
        for (int i = 0; i < seats.size(); i++) {
            if (!(seats.get(i) instanceof JsonObject seat) || !(seat.get("buttons") instanceof JsonArray buttons)) {
                continue;
            }
            Set<String> seen = new LinkedHashSet<>();
            for (int at = 0; at < buttons.size(); at++) {
                String path = "$.seats[" + i + "].buttons[" + at + "]";
                String button = buttons.get(at).getAsString();
                if (!known.contains(button)) {
                    fault.accept(path, "bouton inconnu « " + button + " » : aucune interaction ni aucun siège n'est sur ce node ("
                            + String.join(", ", known) + ")");
                } else if (!seen.add(button)) {
                    fault.accept(path, "le bouton « " + button + " » est déjà dans la liste de ce siège");
                }
            }
        }
    }

    private static void nodes(JsonElement declared, Set<String> into) {
        if (declared instanceof JsonArray list) {
            for (JsonElement each : list) {
                if (each instanceof JsonObject object && object.get("node") instanceof JsonPrimitive node) {
                    into.add(node.getAsString());
                }
            }
        }
    }
}
