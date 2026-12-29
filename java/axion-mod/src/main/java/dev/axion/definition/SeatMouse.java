package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

/**
 * Ce que la souris fait à un siège (CAP-122, ADR-230, R-1132) : {@code seats[].mouse}. Libre, elle montre où aller et le
 * véhicule s'y tourne ; dans un cercle, son curseur est le manche ; ou elle tourne la caméra, et les touches mènent. Les
 * deux premières rendent la même chose, une position de manche. Logique pure, sans Forge.
 *
 * @param aim la souris libre, {@code null} si le siège ne la propose pas
 * @param stick la souris dans un cercle, {@code null} si le siège ne la propose pas
 * @param reticle vrai si AXION dessine les repères et le cercle
 * @param modes ce que le joueur fait défiler, le premier à la montée
 */
public record SeatMouse(SeatAiming aim, Stick stick, boolean reticle, List<Mode> modes) {

    /** Copie les modes. */
    public SeatMouse {
        modes = List.copyOf(modes);
    }

    /** Ce que fait la souris. */
    public enum Mode {
        /** Libre : elle montre une direction, le véhicule s'y tourne. */
        AIM,
        /** Dans un cercle au milieu de l'écran : l'écart du curseur au centre est la position du manche. */
        STICK,
        /** Elle tourne la caméra ; les touches mènent. */
        KEYS;

        /** {@return le nom du mode dans une definition} */
        public String key() {
            return name().toLowerCase(Locale.ROOT);
        }

        static Mode of(String key) {
            return valueOf(key.toUpperCase(Locale.ROOT));
        }
    }

    /**
     * La souris dans un cercle.
     *
     * @param x le contrôle que mène l'écart horizontal, {@code null} sans ; à droite, positif
     * @param y celui que mène l'écart vertical, {@code null} sans ; en haut, positif
     * @param sensitivity la part du rayon parcourue par degré dont la souris aurait tourné la vue
     * @param returnRate la part du rayon que le curseur reprend vers le centre par seconde ; 0, il reste
     */
    public record Stick(Seating.Control x, Seating.Control y, double sensitivity, double returnRate) {}

    /** La part du rayon par degré, sans déclaration : quarante degrés de vue du centre au bord. */
    static final double SENSITIVITY = 0.025;

    /**
     * {@return vrai si ce mode mène ce contrôle}
     *
     * @param mode le mode
     * @param control le contrôle
     */
    public boolean drives(Mode mode, Seating.Control control) {
        return switch (mode) {
            case AIM -> aim != null && aim.drives(control);
            case STICK -> stick != null && (stick.x() == control || stick.y() == control);
            case KEYS -> false;
        };
    }

    /**
     * {@return ce que la souris fait à un siège accepté, {@code null} s'il ne le dit pas}
     *
     * @param seat le siège
     * @param path son chemin dans la definition
     * @param nodes le node résolu de chaque référence, par chemin
     */
    static SeatMouse of(JsonObject seat, String path, Map<String, Integer> nodes) {
        if (!(seat.get("mouse") instanceof JsonObject mouse)) {
            return null;
        }
        SeatAiming aim = mouse.get("aim") instanceof JsonObject loops
                ? SeatAiming.of(loops, path + ".mouse.aim", nodes) : null;
        Stick stick = mouse.get("stick") instanceof JsonObject circle
                ? new Stick(control(circle, "x"), control(circle, "y"),
                        SeatAiming.number(circle, "sensitivity", SENSITIVITY),
                        SeatAiming.number(circle, "return_rate", 0))
                : null;
        List<Mode> modes = new ArrayList<>();
        if (mouse.get("modes") instanceof JsonArray named) {
            named.forEach(mode -> modes.add(Mode.of(mode.getAsString())));
        } else {
            if (aim != null) {
                modes.add(Mode.AIM);
            }
            if (stick != null) {
                modes.add(Mode.STICK);
            }
        }
        return new SeatMouse(aim, stick,
                !(mouse.get("reticle") instanceof JsonPrimitive reticle) || reticle.getAsBoolean(), modes);
    }

    private static Seating.Control control(JsonObject circle, String key) {
        String name = SeatAiming.text(circle, key);
        return name == null ? null : Seating.Control.valueOf(name.toUpperCase(Locale.ROOT));
    }

    /**
     * Juge la souris de chaque siège avec le reste du siège : ce qu'elle mène, par quel axe, et ses modes.
     *
     * @param root la definition, dont la forme est déjà jugée
     * @param fault reçoit le chemin et le message de chaque faute
     */
    static void check(JsonObject root, BiConsumer<String, String> fault) {
        if (!(root.get("seats") instanceof JsonArray seats)) {
            return;
        }
        for (int i = 0; i < seats.size(); i++) {
            if (seats.get(i) instanceof JsonObject seat && seat.get("mouse") instanceof JsonObject mouse) {
                checkSeat(seat, mouse, "$.seats[" + i + "].mouse", fault);
            }
        }
    }

    private static void checkSeat(JsonObject seat, JsonObject mouse, String at, BiConsumer<String, String> fault) {
        if (mouse.get("aim") instanceof JsonObject aim) {
            boolean loops = false;
            for (Seating.Control control : SeatAiming.CONTROLS) {
                if (aim.get(control.key()) instanceof JsonObject loop) {
                    loops = true;
                    checkControl(seat, control.key(), at + ".aim." + control.key(), fault);
                    if (loop.has("max_rate") && SeatAiming.number(loop, "damping", 0) == 0) {
                        fault.accept(at + ".aim." + control.key() + ".max_rate", "« max_rate » se tient par « damping » :"
                                + " sans amortissement, rien ne mesure la rotation");
                    }
                }
            }
            if (!loops && !(seat.get("look") instanceof JsonPrimitive look && look.isBoolean()
                    && look.getAsBoolean())) {
                fault.accept(at + ".aim", "une visée sans boucle ne sert que par le regard : déclarer pitch, yaw, roll ou"
                        + " steer, ou « look » au siège");
            }
        }
        if (mouse.get("stick") instanceof JsonObject stick) {
            String x = SeatAiming.text(stick, "x");
            String y = SeatAiming.text(stick, "y");
            if (x == null && y == null) {
                fault.accept(at + ".stick", "le curseur ne mène rien : déclarer « x », « y » ou les deux");
            }
            if (x != null) {
                checkControl(seat, x, at + ".stick.x", fault);
            }
            if (y != null && y.equals(x)) {
                fault.accept(at + ".stick.y", "« " + y + " » est déjà mené par « x »");
            } else if (y != null) {
                checkControl(seat, y, at + ".stick.y", fault);
            }
        }
        if (!mouse.has("aim") && !mouse.has("stick")) {
            fault.accept(at, "« mouse » déclare « aim », « stick » ou les deux ; sans elle, la souris tourne la caméra");
        }
        checkModes(mouse, at, fault);
        if (seat.get("axes") instanceof JsonArray axes) {
            for (JsonElement axis : axes) {
                if (axis.getAsJsonObject().has("source")) {
                    fault.accept(at, "l'axe « " + SeatAiming.text(axis.getAsJsonObject(), "name") + " » prend déjà la"
                            + " souris : ce siège a « mouse » ou des axes à « source », pas les deux");
                }
            }
        }
    }

    private static void checkModes(JsonObject mouse, String at, BiConsumer<String, String> fault) {
        if (!(mouse.get("modes") instanceof JsonArray named)) {
            return;
        }
        Set<String> modes = new HashSet<>();
        for (JsonElement mode : named) {
            if (!modes.add(mode.getAsString())) {
                fault.accept(at + ".modes", "« " + mode.getAsString() + " » y est deux fois");
            }
        }
        for (String mode : List.of("aim", "stick")) {
            if (modes.contains(mode) && !mouse.has(mode)) {
                fault.accept(at + ".modes", "« " + mode + " » demande l'objet « " + mode + " », qui le règle");
            } else if (!modes.contains(mode) && mouse.has(mode)) {
                fault.accept(at + ".modes", "« " + mode + " » est réglé mais pas proposé : l'ajouter, ou retirer son"
                        + " objet");
            }
        }
    }

    /** Le siège mène ce contrôle, par une entrée ou par un axe qui suit une position. */
    private static void checkControl(JsonObject seat, String control, String at, BiConsumer<String, String> fault) {
        if (!"driver".equals(SeatAiming.text(seat, "role"))) {
            fault.accept(at, "seul le siège conducteur mène le véhicule : à un autre siège, la souris se lit par « look »"
                    + " et un « aim » sans boucle");
        }
        JsonObject led = null;
        if (seat.get("axes") instanceof JsonArray axes) {
            for (JsonElement axis : axes) {
                if (control.equals(SeatAiming.text(axis.getAsJsonObject(), "target"))
                        && !"trim".equals(SeatAiming.text(axis.getAsJsonObject(), "mode"))) {
                    led = axis.getAsJsonObject();
                }
            }
        }
        if (led != null && "progressive".equals(SeatAiming.text(led, "mode"))) {
            fault.accept(at, "l'axe « " + SeatAiming.text(led, "name") + " » est « progressive » : il avance au lieu de"
                    + " suivre une position ; attendu « direct » ou « return »");
        }
        boolean declared = false;
        if (seat.get("controls") instanceof JsonArray controls) {
            for (JsonElement named : controls) {
                declared |= control.equals(named.getAsString());
            }
        }
        if (led == null && !declared) {
            fault.accept(at, "rien ne mène « " + control + " » à ce siège : la souris pousse un contrôle de « controls »"
                    + " ou un axe du siège");
        }
    }
}
