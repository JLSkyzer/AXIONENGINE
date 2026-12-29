package dev.axion.api.input;

import dev.axion.api.Experimental;
import java.util.Objects;

/**
 * Ce que le joueur commande à un tick du client : les entrées qu'un {@link InputProvider} remplit, et que le moteur lit.
 *
 * <p>Une trame est <strong>neutre</strong> à sa création : aucune commande tenue, aucun appui, assiette nulle, regard
 * libre relâché. Un fournisseur n'y écrit que ce qui n'est pas neutre. Elle ne porte que des nombres : aucune classe
 * cliente de Minecraft, donc un mod peut la remplir de n'importe quelle source — clavier, manette, réseau, script.
 *
 * <p>Ce que la trame dit :
 * <ul>
 *   <li>les <strong>commandes tenues</strong>, de 1 à {@value #COMMANDS}, un bit chacune : ce sont les commandes
 *       génériques que les {@code bindings} et les {@code axes} d'un siège lient à des variables ;</li>
 *   <li>les <strong>appuis</strong> de chaque {@link InputAction}, depuis la trame d'avant ;</li>
 *   <li>l'<strong>assiette</strong> : tangage, roulis, lacet, chacun de -1 à 1, pour les sièges qui les déclarent dans
 *       {@code controls} ;</li>
 *   <li>le <strong>regard libre</strong>, tenu : la souris tourne la caméra au lieu de l'axe du siège.</li>
 * </ul>
 *
 * <p>Plusieurs fournisseurs se <strong>fusionnent</strong> ({@link #merge(InputFrame)}) : les commandes tenues par l'OU
 * de leurs bits, les appuis par leur somme (bornée à {@value #MAX_PRESSES}), chaque axe de l'assiette par sa somme
 * ramenée dans [-1, 1], le regard libre par l'OU.
 *
 * <p><strong>Thread :</strong> le thread du client, comme le fournisseur qui la remplit ; la classe ne se synchronise pas.
 * <strong>Coût :</strong> quelques champs, aucune allocation après la création. <strong>Échec :</strong> une commande
 * hors de 1 à {@value #COMMANDS}, un nombre de la mauvaise forme ou un axe non fini lève
 * {@link IllegalArgumentException} ; la trame garde alors ce qu'elle avait.
 */
@Experimental
public final class InputFrame {

    /** Le nombre de commandes génériques d'un siège. */
    public static final int COMMANDS = 16;

    /** Le plus grand nombre d'appuis qu'une trame compte pour une action : un tick n'en reçoit pas plus. */
    public static final int MAX_PRESSES = 64;

    private static final int ALL_COMMANDS = (1 << COMMANDS) - 1;

    private int held;
    private final int[] presses = new int[InputAction.values().length];
    private float pitch;
    private float roll;
    private float yaw;
    private boolean freeLook;

    /** Une trame neutre. */
    public InputFrame() {}

    /**
     * Tient une commande, en plus de celles que la trame tient déjà.
     *
     * @param command son numéro, de 1 à {@value #COMMANDS}
     * @return cette trame
     * @throws IllegalArgumentException si le numéro sort de 1 à {@value #COMMANDS}
     */
    public InputFrame hold(int command) {
        if (command < 1 || command > COMMANDS) {
            throw new IllegalArgumentException("commande " + command + " : de 1 à " + COMMANDS);
        }
        held |= 1 << (command - 1);
        return this;
    }

    /**
     * Tient les commandes d'un masque, en plus de celles que la trame tient déjà : le bit 0 est la commande 1.
     *
     * @param mask les commandes, un bit chacune ; les bits au-delà de la commande {@value #COMMANDS} sont ignorés
     * @return cette trame
     */
    public InputFrame holdAll(int mask) {
        held |= mask & ALL_COMMANDS;
        return this;
    }

    /**
     * Compte un appui de plus sur une action.
     *
     * @param action l'action
     * @return cette trame
     */
    public InputFrame press(InputAction action) {
        return press(action, 1);
    }

    /**
     * Compte des appuis de plus sur une action, jusqu'à {@value #MAX_PRESSES} en tout.
     *
     * @param action l'action
     * @param count le nombre d'appuis depuis la trame d'avant, au moins 0
     * @return cette trame
     * @throws IllegalArgumentException si {@code count} est négatif
     */
    public InputFrame press(InputAction action, int count) {
        Objects.requireNonNull(action, "action");
        if (count < 0) {
            throw new IllegalArgumentException("appuis négatifs : " + count);
        }
        presses[action.ordinal()] = Math.min(MAX_PRESSES, presses[action.ordinal()] + Math.min(count, MAX_PRESSES));
        return this;
    }

    /**
     * Pose le tangage, positif nez en haut.
     *
     * @param value de -1 (nez en bas à fond) à 1 (nez en haut à fond) ; au-delà, il est ramené à ces bornes
     * @return cette trame
     * @throws IllegalArgumentException si la valeur n'est pas finie
     */
    public InputFrame pitch(float value) {
        pitch = axis(value, "tangage");
        return this;
    }

    /**
     * Pose le roulis, positif à droite.
     *
     * @param value de -1 à 1 ; au-delà, il est ramené à ces bornes
     * @return cette trame
     * @throws IllegalArgumentException si la valeur n'est pas finie
     */
    public InputFrame roll(float value) {
        roll = axis(value, "roulis");
        return this;
    }

    /**
     * Pose le lacet, positif à droite.
     *
     * @param value de -1 à 1 ; au-delà, il est ramené à ces bornes
     * @return cette trame
     * @throws IllegalArgumentException si la valeur n'est pas finie
     */
    public InputFrame yaw(float value) {
        yaw = axis(value, "lacet");
        return this;
    }

    /**
     * Tient ou relâche le regard libre, sauf si la trame le tient déjà.
     *
     * @param down vrai pour le tenir : la souris tourne alors la caméra, pas l'axe du siège
     * @return cette trame
     */
    public InputFrame freeLook(boolean down) {
        freeLook |= down;
        return this;
    }

    /**
     * Fusionne une autre trame dans celle-ci : les commandes par l'OU, les appuis par la somme bornée, chaque axe par la
     * somme ramenée dans [-1, 1], le regard libre par l'OU. C'est ce que le moteur fait des trames de ses fournisseurs.
     *
     * @param other l'autre trame, qui ne change pas
     * @return cette trame
     */
    public InputFrame merge(InputFrame other) {
        Objects.requireNonNull(other, "other");
        held |= other.held;
        for (int rank = 0; rank < presses.length; rank++) {
            presses[rank] = Math.min(MAX_PRESSES, presses[rank] + other.presses[rank]);
        }
        pitch = clamp(pitch + other.pitch);
        roll = clamp(roll + other.roll);
        yaw = clamp(yaw + other.yaw);
        freeLook |= other.freeLook;
        return this;
    }

    /** Remet la trame au neutre : le fournisseur qui la réutilise d'un tick à l'autre la vide d'abord. */
    public void clear() {
        held = 0;
        java.util.Arrays.fill(presses, 0);
        pitch = 0f;
        roll = 0f;
        yaw = 0f;
        freeLook = false;
    }

    /** {@return les commandes tenues, un bit chacune : le bit 0 pour la commande 1} */
    public int held() {
        return held;
    }

    /**
     * {@return vrai si la commande est tenue}
     *
     * @param command son numéro, de 1 à {@value #COMMANDS} ; hors de ces bornes, faux
     */
    public boolean isHeld(int command) {
        return command >= 1 && command <= COMMANDS && (held & (1 << (command - 1))) != 0;
    }

    /**
     * {@return le nombre d'appuis que l'action a reçus depuis la trame d'avant}
     *
     * @param action l'action
     */
    public int presses(InputAction action) {
        return presses[action.ordinal()];
    }

    /** {@return le tangage, de -1 à 1, positif nez en haut} */
    public float pitch() {
        return pitch;
    }

    /** {@return le roulis, de -1 à 1, positif à droite} */
    public float roll() {
        return roll;
    }

    /** {@return le lacet, de -1 à 1, positif à droite} */
    public float yaw() {
        return yaw;
    }

    /** {@return vrai si le regard libre est tenu} */
    public boolean freeLook() {
        return freeLook;
    }

    private static float axis(float value, String name) {
        if (!Float.isFinite(value)) {
            throw new IllegalArgumentException(name + " non fini : " + value);
        }
        return clamp(value);
    }

    private static float clamp(float value) {
        return Math.max(-1f, Math.min(1f, value));
    }
}
