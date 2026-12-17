package dev.axion.physics;

import dev.axion.definition.Propellers;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Ce qu'un monde natif a reçu des hélices de chacune de ses assemblies (ADR-213 D4) : elles partent à la création d'un
 * corps, puis seulement si elles changent ; une liste vide ne part pas vers un corps neuf, qui naît sans hélice.
 *
 * <p>Thread : celui du monde qu'elle sert.
 */
public final class PropellerSync {

    private final Map<Integer, float[]> sent = new HashMap<>();

    /**
     * Écrit un {@code SET_PROPELLERS} pour chaque assembly dont les hélices ne sont pas celles que le monde a reçues,
     * dans l'ordre des handles.
     *
     * @param propellers les hélices de chaque assembly, par rang de handle
     * @param generation la génération des handles de ce monde
     * @param out les commandes du pas
     */
    public void encode(Map<Integer, List<Propellers.Propeller>> propellers, int generation, SimCommandStream out) {
        new TreeMap<>(propellers).forEach((handle, list) -> {
            float[] flat = Propellers.flatten(list);
            if (!Arrays.equals(flat, sent.getOrDefault(handle, new float[0]))) {
                out.setPropellers(handle, generation, list);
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
