package dev.axion.physics;

import java.util.HashMap;
import java.util.Map;

/**
 * Ce qu'un monde natif a reçu de la vitesse maximale de chacune de ses assemblies (ADR-211 D6, D7) : une borne ne
 * repart que si elle a changé, et repart toujours pour un corps refait, qui naît à la borne de sa definition.
 *
 * <p>Le monde prédit du conducteur s'en sert pour le véhicule et pour chaque membre de son ensemble : chacun reçoit la
 * borne que le serveur lui a annoncée.
 *
 * <p>Thread : celui du monde qu'elle sert.
 */
public final class SpeedLimitSync {

    private final Map<Integer, Float> sent = new HashMap<>();

    /**
     * Écrit un {@code SET_SPEED_LIMIT} pour chaque assembly dont la borne annoncée n'est pas celle que le monde a reçue.
     *
     * @param announced la borne annoncée de chaque assembly du monde, par rang de handle, en m/s
     * @param generation la génération des handles de ce monde
     * @param out les commandes du pas
     */
    public void encode(Map<Integer, Float> announced, int generation, SimCommandStream out) {
        announced.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            Float before = sent.get(entry.getKey());
            if (before == null || Float.compare(before, entry.getValue()) != 0) {
                out.setSpeedLimit(entry.getKey(), generation, entry.getValue());
                sent.put(entry.getKey(), entry.getValue());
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
