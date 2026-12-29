package dev.axion.seat;

import dev.axion.definition.Seating;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;

/**
 * Les entrées d'un conducteur (12.8, ADR-158 D4). Ce qui vient du réseau n'est jamais utilisé tel quel :
 * {@link #sanitized} le borne (R-1110). Logique pure, sans Forge.
 *
 * @param throttle accélérateur, dans [0, 1]
 * @param brake frein, dans [0, 1]
 * @param steer direction, dans [-1, 1], positive à droite
 * @param clutch embrayage, dans [0, 1]
 * @param handbrake frein à main, dans [0, 1]
 * @param gear rapport engagé
 * @param flags les commandes génériques tenues (ADR-163 D2, ADR-208 D3), un bit par commande, seize au plus : le
 *     bit 0 pour la commande 1 ({@link #COMMANDS}) ; {@link #IGNITION}, au-dessus des seize, est le contact du moteur
 *     (ADR-176 D1) ; les quatre bits à partir de {@link #MOTORS_SHIFT}, les moteurs électriques autorisés (ADR-182
 *     D3) ; le natif lit ces cinq bits
 * @param pitch tangage, dans [-1, 1] (ADR-208 D3)
 * @param roll roulis, dans [-1, 1]
 * @param yaw lacet, dans [-1, 1]
 * @param gaze le regard de l'occupant et le mouvement de sa souris (ADR-208 D4) ; le natif ne les lit pas
 */
public record VehicleInput(float throttle, float brake, float steer, float clutch, float handbrake, byte gear, int flags,
        float pitch, float roll, float yaw, Gaze gaze) {

    /** Les bits des seize commandes génériques (ADR-208 D3) : ce que le réseau porte de {@code flags}. */
    public static final int COMMANDS = 0xFFFF;

    /**
     * Le contact du moteur (ADR-176 D1), dans {@code flags} au-dessus des seize commandes : le serveur et le client
     * qui prédit l'y posent d'après la variable que le démarreur lit, jamais le joueur ni le réseau. Le natif le reçoit
     * dans son propre octet, à part des commandes qu'il ignore.
     */
    public static final int IGNITION = 1 << 16;

    /** Le premier bit des moteurs électriques autorisés, au-dessus du contact : un par moteur, dans l'ordre déclaré. */
    public static final int MOTORS_SHIFT = 17;

    /** Les bits des quatre moteurs électriques (ADR-182 D3). */
    private static final int MOTORS_MASK = 0xF << MOTORS_SHIFT;

    /** Aucune entrée : ce qu'un siège libre ou muet commande. */
    public static final VehicleInput NONE = new VehicleInput(0f, 0f, 0f, 0f, 0f, (byte) 0, 0);

    /** Une entrée sans regard vaut {@link Gaze#NONE}. */
    public VehicleInput {
        gaze = gaze == null ? Gaze.NONE : gaze;
    }

    /**
     * Une entrée sans regard ni souris.
     *
     * @param throttle accélérateur
     * @param brake frein
     * @param steer direction
     * @param clutch embrayage
     * @param handbrake frein à main
     * @param gear rapport engagé
     * @param flags commandes tenues, contact et moteurs
     * @param pitch tangage
     * @param roll roulis
     * @param yaw lacet
     */
    public VehicleInput(float throttle, float brake, float steer, float clutch, float handbrake, byte gear, int flags,
            float pitch, float roll, float yaw) {
        this(throttle, brake, steer, clutch, handbrake, gear, flags, pitch, roll, yaw, Gaze.NONE);
    }

    /**
     * Une entrée sans tangage, roulis ni lacet : celle d'un véhicule terrestre.
     *
     * @param throttle accélérateur
     * @param brake frein
     * @param steer direction
     * @param clutch embrayage
     * @param handbrake frein à main
     * @param gear rapport engagé
     * @param flags commandes tenues, contact et moteurs
     */
    public VehicleInput(float throttle, float brake, float steer, float clutch, float handbrake, byte gear, int flags) {
        this(throttle, brake, steer, clutch, handbrake, gear, flags, 0f, 0f, 0f);
    }

    /**
     * {@return ce que le clavier du joueur commande : l'avant accélère, l'arrière freine, le saut serre le
     * frein à main} Au point mort, l'embrayage restant automatique (ADR-159 D6).
     *
     * @param forward impulsion vers l'avant, dans [-1, 1]
     * @param left impulsion vers la gauche, dans [-1, 1]
     * @param jumping vrai si le joueur saute
     */
    public static VehicleInput ofKeys(float forward, float left, boolean jumping) {
        return ofKeys(forward, left, jumping, (byte) 0);
    }

    /**
     * {@return ce que le clavier du joueur commande, avec le rapport que ses deux touches de boîte ont choisi}
     * L'embrayage reste automatique au clavier (ADR-159 D6).
     *
     * @param forward impulsion vers l'avant, dans [-1, 1]
     * @param left impulsion vers la gauche, dans [-1, 1]
     * @param jumping vrai si le joueur saute
     * @param gear rang du rapport demandé, voir {@link GearSelector}
     */
    public static VehicleInput ofKeys(float forward, float left, boolean jumping, byte gear) {
        return ofKeys(forward, left, jumping, gear, 0);
    }

    /**
     * {@return ce que le clavier du joueur commande, rapport et commandes génériques tenues compris (ADR-163 D2)}
     *
     * @param forward impulsion vers l'avant, dans [-1, 1]
     * @param left impulsion vers la gauche, dans [-1, 1]
     * @param jumping vrai si le joueur saute
     * @param gear rang du rapport demandé, voir {@link GearSelector}
     * @param commands les commandes tenues, un bit par commande : le bit 0 pour la commande 1
     */
    public static VehicleInput ofKeys(float forward, float left, boolean jumping, byte gear, int commands) {
        // 0 - left et non -left : sans touche latérale, un zéro positif, que l'égalité des records ne distingue pas
        // de celui d'une entrée nulle.
        return new VehicleInput(Math.max(forward, 0f), Math.max(-forward, 0f), 0f - left, 0f, jumping ? 1f : 0f, gear,
                commands);
    }

    /**
     * {@return ce qu'une paire de touches opposées commande : 1, -1, ou 0 si les deux ou aucune sont tenues}
     *
     * @param plus vrai si la touche du côté positif est tenue
     * @param minus vrai si celle du côté négatif est tenue
     */
    public static float ofKeyPair(boolean plus, boolean minus) {
        return plus == minus ? 0f : plus ? 1f : -1f;
    }

    /**
     * {@return cette entrée, le tangage, le roulis et le lacet que leurs touches commandent (ADR-208 D3)} Un siège qui
     * ne les déclare pas les ramène à zéro ({@link #sanitized}).
     *
     * @param pitch tangage, positif nez en haut
     * @param roll roulis, positif côté droit vers le bas
     * @param yaw lacet, positif à droite, comme la direction
     */
    public VehicleInput withAttitude(float pitch, float roll, float yaw) {
        return pitch == this.pitch && roll == this.roll && yaw == this.yaw ? this
                : new VehicleInput(throttle, brake, steer, clutch, handbrake, gear, flags, pitch, roll, yaw, gaze);
    }

    /**
     * {@return cette entrée, son regard et le mouvement de sa souris remplacés (ADR-208 D4)}
     *
     * @param next le regard et le mouvement
     */
    public VehicleInput withGaze(Gaze next) {
        return next.equals(gaze) ? this
                : new VehicleInput(throttle, brake, steer, clutch, handbrake, gear, flags, pitch, roll, yaw, next);
    }

    /**
     * {@return vrai si la retenir après {@code last} ne perd rien (ADR-168 D3, ADR-208 D4)} La souris ne bouge pas et
     * rien d'autre n'a changé que le regard ou le mouvement de la souris d'avant : un tour de tête ne mène rien.
     *
     * @param last l'entrée envoyée avant, {@code null} sans
     */
    public boolean quietAfter(VehicleInput last) {
        return last != null && !gaze.moved() && withGaze(Gaze.NONE).equals(last.withGaze(Gaze.NONE));
    }

    /**
     * {@return cette entrée, chaque contrôle qu'un axe mène pris à la position de l'axe (ADR-208 D1), bornée comme
     * une entrée du réseau} Un axe qui mène une variable ne change rien ; sans axe d'entrée, c'est cette entrée même.
     * Une compensation ({@code trim}) s'ajoute à la fin, à ce que la touche, le périphérique ou l'autre axe commande.
     * À n'appliquer qu'à l'entrée reçue : deux fois, elle compterait deux compensations.
     *
     * @param axes les axes du siège
     * @param position la position de chacun
     */
    public VehicleInput withAxes(List<Seating.Axis> axes, ToDoubleFunction<Seating.Axis> position) {
        float[] value = values();
        boolean driven = false;
        for (Seating.Axis axis : axes) {
            Seating.Control target = axis.target();
            if (target == null || target == Seating.Control.GEAR) {
                continue;
            }
            driven = true;
            if (axis.mode() != Seating.AxisMode.TRIM) {
                value[valueRank(target)] = clamp((float) position.applyAsDouble(axis), target.lowest());
            }
        }
        for (Seating.Axis axis : axes) {
            if (axis.mode() == Seating.AxisMode.TRIM && axis.target() != null) {
                int rank = valueRank(axis.target());
                value[rank] = clamp(value[rank] + (float) position.applyAsDouble(axis), axis.target().lowest());
            }
        }
        return driven ? of(value, gear, flags, gaze) : this;
    }

    /**
     * {@return la valeur que l'entrée donne à un contrôle}
     *
     * @param control le contrôle, sauf le rapport
     */
    public float value(Seating.Control control) {
        return values()[valueRank(control)];
    }

    /**
     * {@return cette entrée du clavier, complétée par un périphérique analogique du client} Pour un contrôle que le
     * siège déclare, la touche tenue passe avant le périphérique. Pour un contrôle qu'un axe du siège mène, l'axe a ses
     * propres commandes : seule la valeur du périphérique part, et l'axe la suit.
     *
     * @param seat le siège d'où elle part
     * @param device ce que le périphérique demande de chaque contrôle, 0 au repos ou sans périphérique
     */
    public VehicleInput withDevice(Seating.Seat seat, ToDoubleFunction<Seating.Control> device) {
        float[] value = values();
        for (Seating.Control control : Seating.Control.values()) {
            if (control == Seating.Control.GEAR) {
                continue;
            }
            int rank = valueRank(control);
            if (seat.analog(control) || value[rank] == 0f) {
                value[rank] = clamp((float) device.applyAsDouble(control), control.lowest());
            }
        }
        return of(value, gear, flags, gaze);
    }

    /**
     * {@return cette entrée, complétée par la souris d'un siège (ADR-230 D2)} Un contrôle que la souris mène la suit tant
     * que ni touche ni périphérique ne le pousse.
     *
     * @param driven vrai pour un contrôle que la souris mène
     * @param mouse la position qu'elle demande à ce contrôle
     */
    public VehicleInput withMouse(Predicate<Seating.Control> driven, ToDoubleFunction<Seating.Control> mouse) {
        float[] value = values();
        for (Seating.Control control : Seating.Control.values()) {
            if (control != Seating.Control.GEAR && driven.test(control) && value[valueRank(control)] == 0f) {
                value[valueRank(control)] = clamp((float) mouse.applyAsDouble(control), control.lowest());
            }
        }
        return of(value, gear, flags, gaze);
    }

    /** {@return les huit valeurs, dans l'ordre de {@link #valueRank}} */
    private float[] values() {
        return new float[] {throttle, brake, steer, clutch, handbrake, pitch, roll, yaw};
    }

    private static VehicleInput of(float[] value, byte gear, int flags, Gaze gaze) {
        return new VehicleInput(value[0], value[1], value[2], value[3], value[4], gear, flags, value[5], value[6],
                value[7], gaze);
    }

    /** {@return le rang de la valeur qu'un contrôle mène : les cinq de 12.8, puis tangage, roulis, lacet} */
    private static int valueRank(Seating.Control control) {
        return switch (control) {
            case THROTTLE -> 0;
            case BRAKE -> 1;
            case STEER -> 2;
            case CLUTCH -> 3;
            case HANDBRAKE -> 4;
            case PITCH -> 5;
            case ROLL -> 6;
            case YAW -> 7;
            case GEAR -> throw new IllegalArgumentException("le rapport n'est pas une valeur continue");
        };
    }

    /**
     * {@return cette entrée, ces commandes tenues en plus des siennes}
     *
     * @param commands un bit par commande, le bit 0 pour la commande 1
     */
    public VehicleInput withCommands(int commands) {
        return withFlags(flags | commands & 0xFFFF);
    }

    /** {@return cette entrée, ses drapeaux remplacés} */
    private VehicleInput withFlags(int next) {
        return next == flags ? this
                : new VehicleInput(throttle, brake, steer, clutch, handbrake, gear, next, pitch, roll, yaw, gaze);
    }

    /**
     * {@return cette entrée telle que l'API la montre (ADR-187 D3, ADR-208 D3)} : sans les commandes, le contact ni les
     * moteurs.
     */
    public dev.axion.api.vehicle.DriverInput toApi() {
        return new dev.axion.api.vehicle.DriverInput(throttle, brake, steer, clutch, handbrake, gear, pitch, roll, yaw);
    }

    /** {@return cette entrée, le contact mis ou coupé selon {@code on}} */
    public VehicleInput withIgnition(boolean on) {
        return withFlags(on ? flags | IGNITION : flags & ~IGNITION);
    }

    /**
     * {@return cette entrée, les moteurs électriques de {@code mask} autorisés, les autres coupés} Comme le contact, le
     * serveur et le client qui prédit les posent d'après les variables de la definition.
     *
     * @param mask un bit par moteur, le bit 0 pour le premier
     */
    public VehicleInput withMotors(int mask) {
        return withFlags(flags & ~MOTORS_MASK | (mask << MOTORS_SHIFT) & MOTORS_MASK);
    }

    /** {@return les moteurs électriques autorisés, un bit par moteur} */
    public int motors() {
        return (flags & MOTORS_MASK) >>> MOTORS_SHIFT;
    }

    /** {@return vrai si le contact est mis} */
    public boolean ignition() {
        return (flags & IGNITION) != 0;
    }

    /** {@return vrai si toutes les valeurs sont finies : une autre se journalise (R-1110)} */
    public boolean finite() {
        for (float value : values()) {
            if (!Float.isFinite(value)) {
                return false;
            }
        }
        return true;
    }

    /**
     * {@return l'entrée que le serveur retient (R-1110, INV-02) : une valeur non finie vaut zéro, chacune est
     * bornée, un contrôle que le siège ne déclare pas et qu'aucun de ses axes ne mène vaut zéro — celui qu'un axe mène
     * porte ce qu'un périphérique analogique demande à cet axe —, une commande qu'il ne lie pas n'est pas tenue ; le
     * regard ne reste que pour un siège qui le demande, chaque mouvement de souris que pour un siège dont un axe le
     * suit (ADR-208 D4)}
     *
     * @param seat le siège d'où elle vient
     */
    public VehicleInput sanitized(Seating.Seat seat) {
        return new VehicleInput(
                takes(seat, Seating.Control.THROTTLE) ? clamp(throttle, 0f) : 0f,
                takes(seat, Seating.Control.BRAKE) ? clamp(brake, 0f) : 0f,
                takes(seat, Seating.Control.STEER) ? clamp(steer, -1f) : 0f,
                takes(seat, Seating.Control.CLUTCH) ? clamp(clutch, 0f) : 0f,
                takes(seat, Seating.Control.HANDBRAKE) ? clamp(handbrake, 0f) : 0f,
                seat.allows(Seating.Control.GEAR) ? gear : 0,
                flags & seat.commandMask(),
                takes(seat, Seating.Control.PITCH) ? clamp(pitch, -1f) : 0f,
                takes(seat, Seating.Control.ROLL) ? clamp(roll, -1f) : 0f,
                takes(seat, Seating.Control.YAW) ? clamp(yaw, -1f) : 0f,
                new Gaze(seat.look() ? gaze.lookYaw() : (short) 0, seat.look() ? gaze.lookPitch() : (short) 0,
                        seat.follows(Seating.Mouse.X) ? gaze.mouseX() : (short) 0,
                        seat.follows(Seating.Mouse.Y) ? gaze.mouseY() : (short) 0));
    }

    private static boolean takes(Seating.Seat seat, Seating.Control control) {
        return seat.allows(control) || seat.analog(control);
    }

    private static float clamp(float value, float min) {
        return Float.isFinite(value) ? Math.max(min, Math.min(1f, value)) : 0f;
    }
}
