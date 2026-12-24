package dev.axion.physics;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Ce qu'un monde natif a reçu des charges portées de chacune de ses assemblies (ADR-217 D7) : une liste ne repart que si
 * elle a changé, et une liste vide ne part pas vers un corps neuf, qui naît sans charge.
 *
 * <p>Le serveur s'en sert pour son monde, et le monde prédit du conducteur pour le véhicule et chaque membre de son
 * ensemble, sur les masses que le serveur a annoncées.
 *
 * <p>Thread : celui du monde qu'elle sert.
 */
public final class LoadSync {

    /** Les nombres d'une charge à plat : corps, masse, centre, rotation, côtés. */
    private static final int LOAD_FLOATS = 12;

    private final Map<Integer, float[]> sent = new HashMap<>();

    /**
     * Écrit un {@code SET_LOADS} pour chaque assembly dont les charges ne sont pas celles que le monde a reçues, dans
     * l'ordre des handles.
     *
     * @param loads les charges de chaque assembly, par rang de handle
     * @param generation la génération des handles de ce monde
     * @param out les commandes du pas
     */
    public void encode(Map<Integer, List<SimCommandStream.Load>> loads, int generation, SimCommandStream out) {
        new TreeMap<>(loads).forEach((handle, list) -> {
            float[] flat = flatten(list);
            if (!java.util.Arrays.equals(flat, sent.getOrDefault(handle, new float[0]))) {
                out.setLoads(handle, generation, list);
                sent.put(handle, flat);
            }
        });
    }

    /**
     * {@return la masse totale des charges que ce monde a reçues pour une assembly, en kg ; 0 sans}
     *
     * @param handle le rang de son handle
     */
    public double mass(int handle) {
        float[] flat = sent.getOrDefault(handle, new float[0]);
        double total = 0.0;
        for (int at = 1; at < flat.length; at += LOAD_FLOATS) {
            total += flat[at];
        }
        return total;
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

    /** {@return une liste de charges à plat, douze nombres par charge} */
    static float[] flatten(List<SimCommandStream.Load> loads) {
        float[] flat = new float[loads.size() * LOAD_FLOATS];
        int at = 0;
        for (SimCommandStream.Load load : loads) {
            flat[at++] = load.body();
            flat[at++] = load.mass();
            for (float[] part : List.of(load.center(), load.rotation(), load.size())) {
                for (float value : part) {
                    flat[at++] = value;
                }
            }
        }
        return flat;
    }
}
