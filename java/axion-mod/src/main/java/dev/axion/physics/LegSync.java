package dev.axion.physics;

import dev.axion.definition.LegCommands;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Ce qu'un monde natif a reçu de la commande des pattes de chacune de ses assemblies (ADR-219 D3, D9) : une commande ne
 * repart que si elle a changé ; une commande de repos ne part pas vers un marcheur neuf, qui naît sans commande.
 *
 * <p>Le serveur s'en sert pour son monde ; le monde prédit du conducteur pour le véhicule, sur les mêmes sources et les
 * mêmes demandes de contrôleurs.
 *
 * <p>Thread : celui du monde qu'elle sert.
 */
public final class LegSync {

    private final Map<Integer, LegCommands.Command> sent = new HashMap<>();
    /** Après une restauration, chaque assembly renvoie une fois sa commande, même de repos. */
    private boolean restored;
    private final java.util.Set<Integer> resent = new java.util.HashSet<>();

    /**
     * Écrit un {@code SET_LEG_COMMAND} si la commande n'est pas celle que le monde a reçue.
     *
     * @param out les commandes du pas
     * @param handle le rang du handle de l'assembly
     * @param generation la génération des handles de ce monde
     * @param command la commande du pas
     * @return vrai si la commande est partie
     */
    public boolean send(SimCommandStream out, int handle, int generation, LegCommands.Command command) {
        LegCommands.Command before = sent.get(handle);
        boolean unchanged = before == null ? isRest(command) : before.equals(command);
        if (restored && resent.add(handle)) {
            unchanged = false;
        }
        if (unchanged) {
            return false;
        }
        List<SimCommandStream.LegFoot> feet = new ArrayList<>();
        double[][] points = command.feet();
        for (int leg = 0; leg < points.length && feet.size() < SimCommandStream.MAX_LEG_FOOT_ORDERS; leg++) {
            if (points[leg] != null) {
                feet.add(new SimCommandStream.LegFoot(leg, points[leg][0], points[leg][1], points[leg][2]));
            }
        }
        out.setLegCommand(handle, generation, command.forwardCommanded() ? command.forward() : null,
                command.turnCommanded() ? command.turn() : null, command.strafe(), command.height(), command.gait(), feet);
        sent.put(handle, command);
        return true;
    }

    /**
     * {@return ce que le monde a reçu de cette assembly en dernier ; {@code null} rien, ou un corps neuf}
     *
     * @param handle le rang de son handle
     */
    public LegCommands.Command last(int handle) {
        return sent.get(handle);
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
     * Tout repartira au prochain envoi, même une commande de repos : un état restauré a posé au natif la commande du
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

    private static boolean isRest(LegCommands.Command command) {
        if (command.forwardCommanded() || command.turnCommanded() || command.strafe() != 0f || command.height() != 0f
                || command.gait() != -1) {
            return false;
        }
        for (double[] foot : command.feet()) {
            if (foot != null) {
                return false;
            }
        }
        return true;
    }
}
