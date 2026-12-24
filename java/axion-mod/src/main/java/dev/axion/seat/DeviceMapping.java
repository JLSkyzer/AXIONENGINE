package dev.axion.seat;

import dev.axion.definition.Seating;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;

/**
 * Ce qu'un périphérique analogique du joueur — manette, manche, palonnier — commande au siège : la source de chaque
 * contrôle, la réponse des manches et la commande générique de chaque bouton. Les réglages sont ceux du joueur
 * ({@code input.*} d'{@code axion-client.toml}) : aucune definition ne nomme un périphérique.
 *
 * <p>Logique pure : le client lit le périphérique, ceci traduit.
 *
 * @param sources la source de chaque contrôle ; absent, le périphérique ne le mène pas
 * @param deadzone la part de course ignorée autour du repos, dans [0, 1[ ; le reste s'étend à toute la course
 * @param curve l'exposant de la réponse : 1 linéaire, au-delà plus fin près du neutre
 * @param buttons la commande, de 1 à 16, de chaque bouton ; absent ou 0, aucune
 */
public record DeviceMapping(Map<Seating.Control, Source> sources, double deadzone, double curve,
        Map<Button, Integer> buttons) {

    /** Copie les tables. */
    public DeviceMapping {
        sources = Map.copyOf(sources);
        buttons = Map.copyOf(buttons);
    }

    /** Un état de périphérique, au moment de la lecture. */
    public interface Device {

        /**
         * {@return la position d'un axe nommé d'une manette : un manche dans [−1, 1], positif à droite et vers le joueur ;
         * une gâchette dans [0, 1] ; 0 si le périphérique n'est pas une manette connue}
         *
         * @param axis l'axe
         */
        double named(Stick axis);

        /**
         * {@return la position, dans [−1, 1], de l'axe de ce rang du périphérique ; NaN s'il n'en a pas tant}
         *
         * @param rank le rang, à partir de 0
         */
        double raw(int rank);

        /**
         * {@return vrai si ce bouton est tenu}
         *
         * @param button le bouton
         */
        boolean held(Button button);
    }

    /** Les axes nommés d'une manette. */
    public enum Stick {
        /** Manche gauche, positif à droite. */
        LEFT_X,
        /** Manche gauche, positif vers le joueur. */
        LEFT_Y,
        /** Manche droit, positif à droite. */
        RIGHT_X,
        /** Manche droit, positif vers le joueur. */
        RIGHT_Y,
        /** Gâchette gauche. */
        LEFT_TRIGGER,
        /** Gâchette droite. */
        RIGHT_TRIGGER
    }

    /** Les boutons d'une manette, sans celui de la console. */
    public enum Button {
        /** Bouton du bas. */
        A,
        /** Bouton de droite. */
        B,
        /** Bouton de gauche. */
        X,
        /** Bouton du haut. */
        Y,
        /** Bouton d'épaule gauche. */
        LEFT_BUMPER,
        /** Bouton d'épaule droit. */
        RIGHT_BUMPER,
        /** Retour. */
        BACK,
        /** Départ. */
        START,
        /** Manche gauche enfoncé. */
        LEFT_THUMB,
        /** Manche droit enfoncé. */
        RIGHT_THUMB,
        /** Croix, haut. */
        DPAD_UP,
        /** Croix, droite. */
        DPAD_RIGHT,
        /** Croix, bas. */
        DPAD_DOWN,
        /** Croix, gauche. */
        DPAD_LEFT;

        /** {@return son nom dans la configuration} */
        public String key() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * D'où vient un contrôle.
     *
     * @param stick l'axe nommé, {@code null} pour un axe par son rang
     * @param rank le rang de l'axe, sans axe nommé
     * @param inverted vrai pour le prendre à l'envers
     */
    public record Source(Stick stick, int rank, boolean inverted) {

        /**
         * {@return la source de ce nom, {@code null} pour {@code none}} Un {@code -} devant l'inverse : {@code left_x},
         * {@code -right_y}, {@code axis_3}.
         *
         * @param key le nom dans la configuration, dont le registre a déjà vérifié le domaine
         */
        public static Source of(String key) {
            boolean inverted = key.startsWith("-");
            String name = inverted ? key.substring(1) : key;
            if (name.equals("none")) {
                return null;
            }
            return name.startsWith("axis_")
                    ? new Source(null, Integer.parseInt(name.substring("axis_".length())), inverted)
                    : new Source(Stick.valueOf(name.toUpperCase(Locale.ROOT)), -1, inverted);
        }
    }

    /**
     * {@return ce que le périphérique demande d'un contrôle, dans [−1, 1], ou dans [0, 1] pour un contrôle à un seul
     * sens ; 0 au repos}
     *
     * <p>Un axe pris par son rang donne à un contrôle à un seul sens toute sa course, d'un bout à l'autre : une manette
     * des gaz ou une pédale n'a pas de repos au milieu.
     *
     * @param control le contrôle
     * @param device l'état du périphérique
     */
    public double value(Seating.Control control, Device device) {
        Source source = sources.get(control);
        if (source == null) {
            return 0.0;
        }
        double value = source.stick() != null ? device.named(source.stick()) : device.raw(source.rank());
        if (!Double.isFinite(value)) {
            return 0.0;
        }
        if (source.inverted()) {
            value = 0.0 - value;
        }
        if (source.stick() == null && !control.signed()) {
            value = (value + 1.0) / 2.0;
        }
        double travel = Math.min(1.0, Math.abs(value));
        if (travel <= deadzone || value < 0.0 && !control.signed()) {
            return 0.0;
        }
        return Math.copySign(Math.pow((travel - deadzone) / (1.0 - deadzone), curve), value);
    }

    /**
     * {@return les commandes génériques que ses boutons tiennent, un bit par commande : le bit 0 pour la 1}
     *
     * @param device l'état du périphérique
     */
    public int commands(Device device) {
        int held = 0;
        for (Map.Entry<Button, Integer> button : buttons.entrySet()) {
            if (button.getValue() > 0 && device.held(button.getKey())) {
                held |= 1 << (button.getValue() - 1);
            }
        }
        return held;
    }

    /**
     * {@return les réglages que la configuration du client dit}
     *
     * @param texts la lecture d'une option texte, par son chemin
     * @param numbers la lecture d'une option nombre, par son chemin
     */
    public static DeviceMapping of(Function<String, String> texts, ToDoubleFunction<String> numbers) {
        Map<Seating.Control, Source> sources = new EnumMap<>(Seating.Control.class);
        for (Seating.Control control : Seating.Control.values()) {
            Source source = control == Seating.Control.GEAR ? null
                    : Source.of(texts.apply("input.device_" + control.key()));
            if (source != null) {
                sources.put(control, source);
            }
        }
        Map<Button, Integer> buttons = new EnumMap<>(Button.class);
        for (Button button : Button.values()) {
            buttons.put(button, (int) numbers.applyAsDouble("input.device_button_" + button.key()));
        }
        return new DeviceMapping(sources, numbers.applyAsDouble("input.device_deadzone"),
                numbers.applyAsDouble("input.device_curve"), buttons);
    }
}
