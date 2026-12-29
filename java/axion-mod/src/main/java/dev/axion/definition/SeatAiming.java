package dev.axion.definition;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.List;
import java.util.Map;

/**
 * La souris libre d'un siège (CAP-122, ADR-230, R-1132) : {@code seats[].mouse.aim}. Elle montre une direction du monde,
 * et le client pousse les commandes du siège pour y amener le véhicule ; chaque commande a sa boucle, que la
 * definition règle. Rien n'est deviné : une boucle absente ne commande rien. Logique pure, sans Forge.
 *
 * @param pitch la boucle du tangage, {@code null} sans
 * @param yaw la boucle du lacet, {@code null} sans
 * @param roll la boucle du roulis et l'inclinaison qu'elle vise, {@code null} sans
 * @param steer la boucle de la direction, {@code null} sans
 * @param minSpeed la vitesse sous laquelle rien n'est commandé, en m/s
 * @param pointer le node dont l'avant se montre à l'écran, −1 pour le corps du véhicule
 */
public record SeatAiming(Loop pitch, Loop yaw, Bank roll, Turn steer, double minSpeed, int pointer) {

    /**
     * Le réglage d'une boucle, en degrés.
     *
     * @param gain la commande par degré d'écart
     * @param damping la commande retranchée par degré par seconde de rotation
     * @param maxRate la vitesse de rotation qu'elle ne cherche pas à dépasser, en degrés par seconde ; infinie sans
     * @param limit la plus grande commande, dans ]0, 1]
     */
    public record Loop(double gain, double damping, double maxRate, double limit) {}

    /**
     * La boucle du roulis.
     *
     * @param loop son réglage
     * @param maxBank l'inclinaison qu'elle demande au plus, en degrés
     * @param bankGain l'inclinaison visée par degré d'écart de côté
     */
    public record Bank(Loop loop, double maxBank, double bankGain) {}

    /**
     * La boucle de la direction.
     *
     * @param loop son réglage
     * @param invert vrai si elle braque à l'envers en marche arrière, comme des roues le demandent
     */
    public record Turn(Loop loop, boolean invert) {}

    /**
     * {@return vrai si une boucle mène ce contrôle}
     *
     * @param control le contrôle
     */
    public boolean drives(Seating.Control control) {
        return switch (control) {
            case PITCH -> pitch != null;
            case YAW -> yaw != null;
            case ROLL -> roll != null;
            case STEER -> steer != null;
            default -> false;
        };
    }

    /** Les contrôles qu'une boucle peut mener, dans l'ordre du schéma. */
    static final List<Seating.Control> CONTROLS = List.of(Seating.Control.PITCH, Seating.Control.YAW,
            Seating.Control.ROLL, Seating.Control.STEER);

    /**
     * {@return la souris libre d'un siège accepté}
     *
     * @param aim son objet {@code aim}
     * @param path le chemin de cet objet
     * @param nodes le node résolu de chaque référence, par chemin
     */
    static SeatAiming of(JsonObject aim, String path, Map<String, Integer> nodes) {
        int pointer = -1;
        if (aim.has("pointer")) {
            Integer node = nodes.get(path + ".pointer");
            if (node == null || node < 0) {
                throw new IllegalArgumentException(path + ".pointer : node non résolu par le natif");
            }
            pointer = node;
        }
        Loop roll = loop(aim, "roll");
        Loop steer = loop(aim, "steer");
        return new SeatAiming(loop(aim, "pitch"), loop(aim, "yaw"),
                roll == null ? null : new Bank(roll, number(aim.getAsJsonObject("roll"), "max_bank", 0),
                        number(aim.getAsJsonObject("roll"), "bank_gain", 1)),
                steer == null ? null : new Turn(steer, !"keep".equals(text(aim.getAsJsonObject("steer"), "reverse"))),
                number(aim, "min_speed", 0), pointer);
    }

    private static Loop loop(JsonObject aim, String key) {
        return aim.get(key) instanceof JsonObject loop
                ? new Loop(number(loop, "gain", 0), number(loop, "damping", 0),
                        number(loop, "max_rate", Double.POSITIVE_INFINITY), number(loop, "limit", 1))
                : null;
    }

    static double number(JsonObject object, String key, double absent) {
        return object.get(key) instanceof JsonPrimitive number && number.isNumber() ? number.getAsDouble() : absent;
    }

    static String text(JsonObject object, String key) {
        return object.get(key) instanceof JsonPrimitive text && text.isString() ? text.getAsString() : null;
    }
}
