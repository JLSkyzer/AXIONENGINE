package dev.axion.physics;

import dev.axion.api.physics.DistanceScale;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Ce qu'un monde natif a reçu de l'échelle des distances propre à chacune de ses assemblies (A181, CAP-117) : un
 * réglage ne repart que s'il a changé, et repart toujours pour un corps refait, qui naît sans réglage ; un réglage retiré
 * part une fois. Une assembly qui n'en a jamais eu ne coûte rien.
 *
 * <p>Le serveur s'en sert pour chaque assembly dotée d'un corps ; le monde prédit du conducteur, pour le véhicule et
 * chaque membre de son ensemble, avec le réglage que le serveur leur a annoncé.
 *
 * <p>Thread : celui du monde qu'elle sert.
 */
public final class AssemblyDistanceScaleSync {

    private final Map<Integer, DistanceScale> sent = new HashMap<>();

    /**
     * Écrit un {@code SET_ASSEMBLY_DISTANCE_SCALE} pour chaque assembly dont le réglage voulu n'est pas celui que le monde
     * a reçu.
     *
     * @param wanted le réglage voulu de chaque assembly du monde, par rang de handle ; vide, aucun
     * @param generation la génération des handles de ce monde
     * @param out les commandes du pas
     */
    public void encode(Map<Integer, Optional<DistanceScale>> wanted, int generation, SimCommandStream out) {
        wanted.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            DistanceScale now = entry.getValue().orElse(null);
            DistanceScale before = sent.get(entry.getKey());
            if (now == null ? before == null : now.equals(before)) {
                return;
            }
            out.setAssemblyDistanceScale(entry.getKey(), generation, now);
            if (now == null) {
                sent.remove(entry.getKey());
            } else {
                sent.put(entry.getKey(), now);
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
