package dev.axion.physics;

import dev.axion.definition.Gimbals;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Ce qu'un monde natif a reçu de la poussée vectorielle de chacune de ses assemblies (ADR-213 D5, A247) : elle part à la
 * création d'un corps, puis seulement si elle change ; une liste vide ne part pas vers un corps neuf, qui naît sans.
 *
 * <p>Thread : celui du monde qu'elle sert.
 */
public final class GimbalSync {

    private final Map<Integer, float[]> sent = new HashMap<>();

    /**
     * Écrit un {@code SET_GIMBALS} pour chaque assembly dont la poussée vectorielle n'est pas celle que le monde a reçue,
     * dans l'ordre des handles.
     *
     * @param gimbals la poussée vectorielle de chaque assembly, par rang de handle
     * @param generation la génération des handles de ce monde
     * @param out les commandes du pas
     */
    public void encode(Map<Integer, List<Gimbals.Gimbal>> gimbals, int generation, SimCommandStream out) {
        new TreeMap<>(gimbals).forEach((handle, list) -> {
            float[] flat = Gimbals.flatten(list);
            if (!Arrays.equals(flat, sent.getOrDefault(handle, new float[0]))) {
                out.setGimbals(handle, generation, list);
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
