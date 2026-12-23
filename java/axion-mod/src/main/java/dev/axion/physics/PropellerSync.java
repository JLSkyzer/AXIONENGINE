package dev.axion.physics;

import dev.axion.definition.Propellers;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Ce qu'un monde natif a reçu des hélices de chacune de ses assemblies (ADR-213 D4) : elles partent à la création d'un
 * corps, puis seulement si elles changent ; une liste vide ne part pas vers un corps neuf, qui naît sans hélice. Il garde
 * de même les rotors (ADR-214 D5), qui partent aussi chaque fois qu'une commande de cyclique lue à une source change.
 *
 * <p>Thread : celui du monde qu'elle sert.
 */
public final class PropellerSync {

    private final Map<Integer, float[]> sent = new HashMap<>();
    private final Map<Integer, float[]> rotorsSent = new HashMap<>();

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
     * Écrit un {@code SET_ROTORS} pour chaque assembly dont le rotor n'est pas celui que le monde a reçu, dans l'ordre des
     * handles (ADR-214 D5).
     *
     * @param rotors les rotors de chaque assembly, par rang de handle, leurs commandes de source lues
     * @param generation la génération des handles de ce monde
     * @param out les commandes du pas
     */
    public void encodeRotors(Map<Integer, List<dev.axion.definition.Rotors.Rotor>> rotors, int generation,
            SimCommandStream out) {
        new TreeMap<>(rotors).forEach((handle, list) -> {
            float[] flat = dev.axion.definition.Rotors.flatten(list);
            if (!Arrays.equals(flat, rotorsSent.getOrDefault(handle, new float[0]))) {
                out.setRotors(handle, generation, list);
                rotorsSent.put(handle, flat);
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
        rotorsSent.remove(handle);
    }

    /** Oublie tout : le monde est neuf. */
    public void clear() {
        sent.clear();
        rotorsSent.clear();
    }
}
