package dev.axion.physics;

import dev.axion.definition.Retracts;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Ce qu'un monde natif a reçu des roues escamotables de chacune de ses assemblies (CAP-100, ADR-228) : leur géométrie part à
 * la création d'un corps, puis seulement si elle change ; leurs commandes, quand l'une change. Un corps neuf naît toutes
 * roues sorties : des commandes toutes à zéro ne partent pas vers lui, sauf avec les positions qu'une sauvegarde gardait.
 *
 * <p>Le serveur s'en sert pour son monde ; le monde prédit du conducteur, pour le véhicule et chaque membre de son ensemble.
 *
 * <p>Thread : celui du monde qu'il sert.
 */
public final class RetractSync {

    private final Map<Integer, float[]> geometry = new HashMap<>();
    private final Map<Integer, float[]> commands = new HashMap<>();
    /** Après une restauration, chaque assembly renvoie une fois ses commandes, même toutes à zéro. */
    private boolean restored;
    private final Set<Integer> resent = new HashSet<>();

    /**
     * Écrit un {@code SET_WHEEL_RETRACTS} si l'escamotage des roues n'est pas celui que le monde a reçu.
     *
     * @param out les commandes du pas
     * @param handle le rang du handle de l'assembly
     * @param generation la génération des handles de ce monde
     * @param retracts l'escamotage de ses roues, vide sans
     * @return vrai si la commande est partie
     */
    public boolean geometry(SimCommandStream out, int handle, int generation, List<Retracts.Retract> retracts) {
        float[] flat = Retracts.flatten(retracts);
        if (Arrays.equals(flat, geometry.getOrDefault(handle, new float[0]))) {
            return false;
        }
        out.setWheelRetracts(handle, generation, retracts);
        geometry.put(handle, flat);
        return true;
    }

    /**
     * Écrit un {@code SET_RETRACTIONS} si les commandes ne sont pas celles que le monde a reçues, ou s'il faut lui rendre
     * des positions.
     *
     * @param out les commandes du pas
     * @param handle le rang du handle de l'assembly
     * @param generation la génération des handles de ce monde
     * @param wanted une commande par roue, dans l'ordre de la definition ; vide si aucune ne s'escamote
     * @param positions la position de chaque roue à rendre au natif, {@code null} pour garder les siennes
     * @return vrai si la commande est partie
     */
    public boolean commands(SimCommandStream out, int handle, int generation, float[] wanted, float[] positions) {
        if (wanted.length == 0) {
            return false;
        }
        float[] before = commands.get(handle);
        boolean unchanged = before == null ? allZero(wanted) : Arrays.equals(before, wanted);
        if (restored && resent.add(handle)) {
            unchanged = false;
        }
        if (unchanged && positions == null) {
            return false;
        }
        out.setRetractions(handle, generation, wanted, positions);
        commands.put(handle, wanted.clone());
        return true;
    }

    /**
     * {@return les commandes que le monde a reçues de cette assembly en dernier, copie ; {@code null} rien, ou un corps
     * neuf}
     *
     * @param handle le rang de son handle
     */
    public float[] last(int handle) {
        float[] sent = commands.get(handle);
        return sent == null ? null : sent.clone();
    }

    /**
     * Oublie ce qu'une assembly avait reçu : son corps est refait, ou elle a quitté le monde.
     *
     * @param handle le rang de son handle
     */
    public void forget(int handle) {
        geometry.remove(handle);
        commands.remove(handle);
    }

    /**
     * Les commandes repartiront au prochain envoi, même toutes à zéro : un état restauré a posé au natif celles du serveur,
     * que ce suivi ne connaît pas. La géométrie, qu'un état ne porte pas, reste.
     */
    public void invalidate() {
        restored = true;
        resent.clear();
    }

    /** Oublie tout : le monde est neuf. */
    public void clear() {
        geometry.clear();
        commands.clear();
        restored = false;
        resent.clear();
    }

    private static boolean allZero(float[] values) {
        for (float value : values) {
            if (value != 0f) {
                return false;
            }
        }
        return true;
    }
}
