package dev.axion.physics;

import dev.axion.definition.Water;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * Ce qu'un monde natif a reçu du bloc {@code water} de chacune de ses assemblies (ADR-213 D2) : flotteurs, traînée et
 * amortissement ne repartent que s'ils ont changé — un paramètre réglé, un corps refait.
 *
 * <p>Le serveur s'en sert pour son monde, et le monde prédit du conducteur pour le véhicule et chaque membre de son
 * ensemble.
 *
 * <p>Thread : celui du monde qu'elle sert.
 */
public final class WaterSync {

    private final Map<Integer, float[]> sent = new HashMap<>();

    /**
     * Écrit un {@code SET_WATER} pour chaque assembly dont l'eau n'est pas celle que le monde a reçue, dans l'ordre des
     * handles.
     *
     * @param water ce que le bloc {@code water} de chaque assembly envoie, par rang de handle
     * @param generation la génération des handles de ce monde
     * @param out les commandes du pas
     */
    public void encode(Map<Integer, Water.Wire> water, int generation, SimCommandStream out) {
        new TreeMap<>(water).forEach((handle, wire) -> {
            float[] flat = wire.flatten();
            if (!Arrays.equals(flat, sent.get(handle))) {
                out.setWater(handle, generation, wire.flags(), wire.drag(), wire.damping(), wire.floats());
                sent.put(handle, flat);
            }
        });
    }

    /**
     * Oublie ce qu'une assembly avait reçu : son corps est refait, ou elle a quitté le monde.
     *
     * @param handle le rang de son handle
     */
    public void forget(int handle) {
        sent.remove(handle);
    }

    /** Oublie tout : le monde est neuf. */
    public void clear() {
        sent.clear();
    }
}
