package dev.axion.physics;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * Ce qu'un monde natif a reçu des commandes des surfaces mobiles de chacune de ses assemblies (ADR-216 D6) : une liste
 * ne repart que si elle a changé ; une liste toute à zéro ne part pas vers un corps neuf, qui naît à la commande 0.
 *
 * <p>Le serveur s'en sert pour son monde ; le monde prédit du conducteur pour le véhicule, chaque membre de son ensemble
 * et chaque proxy d'assembly, sur les commandes que le serveur a annoncées.
 *
 * <p>Thread : celui du monde qu'elle sert.
 */
public final class SurfaceSync {

    private final Map<Integer, float[]> sent = new HashMap<>();
    /** Après une restauration, chaque assembly renvoie une fois ses commandes, même toutes à zéro. */
    private boolean restored;
    private final java.util.Set<Integer> resent = new java.util.HashSet<>();

    /**
     * Écrit un {@code SET_MOVING_SURFACES} si les commandes ne sont pas celles que le monde a reçues.
     *
     * @param out les commandes du pas
     * @param handle le rang du handle de l'assembly
     * @param generation la génération des handles de ce monde
     * @param commands une commande par surface, dans l'ordre de la definition ; vide sans surface
     * @return vrai si la commande est partie
     */
    public boolean send(SimCommandStream out, int handle, int generation, float[] commands) {
        if (commands.length == 0) {
            return false;
        }
        float[] before = sent.get(handle);
        boolean unchanged = before == null ? allZero(commands) : Arrays.equals(before, commands);
        if (restored && resent.add(handle)) {
            unchanged = false;
        }
        if (unchanged) {
            return false;
        }
        out.setMovingSurfaces(handle, generation, commands);
        sent.put(handle, commands.clone());
        return true;
    }

    /**
     * {@return ce que le monde a reçu de cette assembly en dernier, copie ; {@code null} rien, ou un corps neuf}
     *
     * @param handle le rang de son handle
     */
    public float[] last(int handle) {
        float[] commands = sent.get(handle);
        return commands == null ? null : commands.clone();
    }

    /**
     * Oublie ce qu'une assembly avait reçu : son corps est refait, ou elle a quitté le monde.
     *
     * @param handle le rang de son handle
     */
    public void forget(int handle) {
        sent.remove(handle);
    }

    /**
     * Tout repartira au prochain envoi, même une liste toute à zéro : un état restauré a posé au natif les commandes du
     * serveur, que ce suivi ne connaît pas.
     */
    public void invalidate() {
        restored = true;
        resent.clear();
    }

    /** Oublie tout : le monde est neuf. */
    public void clear() {
        sent.clear();
        restored = false;
        resent.clear();
    }

    private static boolean allZero(float[] commands) {
        for (float command : commands) {
            if (command != 0f) {
                return false;
            }
        }
        return true;
    }
}
