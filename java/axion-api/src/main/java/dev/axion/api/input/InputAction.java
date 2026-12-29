package dev.axion.api.input;

import dev.axion.api.Experimental;

/**
 * Les actions que le joueur assis déclenche d'un appui, et que le moteur compte : un {@link InputFrame} dit combien
 * d'appuis chacune a reçus depuis le tick d'avant ({@link InputFrame#press(InputAction, int)}).
 *
 * <p>Ce sont les seules actions d'un siège qui ne se tiennent pas : tout le reste d'une conduite est une commande
 * tenue ({@link InputFrame#hold(int)}), une assiette ({@link InputFrame#pitch(float)}) ou le regard libre
 * ({@link InputFrame#freeLook(boolean)}). AXION ne fournit aucune touche : c'est le mod qui les lie, comme dans tout mod
 * Minecraft, par ses propres {@code KeyMapping}, et qui les rapporte ici.
 */
@Experimental
public enum InputAction {

    /** Monte d'un rapport, pour une boîte {@code manual} : chaque appui monte d'un rang, dans les bornes de la boîte. */
    GEAR_UP,

    /** Descend d'un rapport, pour une boîte {@code manual} : chaque appui descend d'un rang. */
    GEAR_DOWN,

    /**
     * Fait défiler les modes de la souris que le siège propose ({@code mouse.modes}) : chaque appui passe au suivant,
     * en revenant au premier après le dernier. Sans effet à un siège qui n'en propose qu'un.
     */
    MOUSE_MODE,

    /** Ramène au centre de son cercle le curseur de la souris en mode manche ({@code stick}). */
    MOUSE_CENTER
}
