package dev.axion.entity;

import dev.axion.definition.Damage;
import dev.axion.net.DamageStateMessage;
import dev.axion.net.DamageSync;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * L'étape et la santé des parts d'une assembly (C-35, ADR-236 D7, ADR-240 D9) : au serveur, ce que le natif a calculé ; chez
 * un client, ce que le serveur lui en a dit. Les paramètres qu'elles règlent (CAP-39) se calculent ici, pareil des deux côtés.
 *
 * <p>Logique pure.
 */
public final class PartStates {

    /** Une part intacte. */
    private static final int INTACT = DamageStateMessage.FULL_HEALTH;

    private int[] packed = new int[0];

    /** {@return l'étape de la part de ce rang ; 0, intacte, tant que rien ne l'a touchée} */
    public int stage(int rank) {
        return rank >= 0 && rank < packed.length ? packed[rank] >>> 8 : 0;
    }

    /** {@return la santé de la part de ce rang, de 0 à 1, au 1/255} */
    public float health(int rank) {
        return rank >= 0 && rank < packed.length ? (packed[rank] & 0xFF) / (float) INTACT : 1f;
    }

    /**
     * {@return l'état de chaque part, par rang, tel que le réseau l'envoie ; {@code null} si rien n'a jamais été touché} Le
     * tableau ne change plus une fois donné : un changement en fait un autre, et son identité vaut donc numéro de version.
     */
    public int[] shared() {
        return packed.length == 0 ? null : packed;
    }

    /**
     * Pose l'état d'une part (serveur).
     *
     * @param rank son rang ; hors de {@code [0, }{@link Damage#MAX_ZONES}{@code [}, sans effet
     * @param stage son étape
     * @param health sa santé, en fraction de son maximum
     */
    public void set(int rank, int stage, float health) {
        put(rank, DamageSync.pack(stage, health));
    }

    /**
     * Pose ce que le serveur a envoyé (client).
     *
     * @param parts les parts changées
     */
    public void receive(List<DamageStateMessage.Part> parts) {
        for (DamageStateMessage.Part part : parts) {
            put(part.rank(), part.stage() << 8 | part.health());
        }
    }

    private void put(int rank, int state) {
        if (rank < 0 || rank >= Damage.MAX_ZONES || (rank < packed.length ? packed[rank] : INTACT) == state) {
            return;
        }
        int before = packed.length;
        int[] next = Arrays.copyOf(packed, Math.max(before, rank + 1));
        Arrays.fill(next, before, next.length, INTACT);
        next[rank] = state;
        packed = next;
    }

    /**
     * Pose la cause {@code axion:damage} de chaque paramètre que {@code damage.parameters} nomme (CAP-39, ADR-236 D12) : par
     * part, le facteur de la plus haute étape déclarée que la part a atteinte ; le produit sur les parts donne le facteur du
     * paramètre, et la cause ajoute {@code base × (produit − 1)}. Sans effet sur un paramètre que l'assembly n'a pas.
     *
     * @param held les paramètres de l'assembly, ou leur miroir chez un client
     * @param factors les facteurs déclarés, par part puis par paramètre puis par étape
     * @param names le nom de chaque part, à son rang
     */
    public void drive(AssemblyParameters held, Map<String, Map<String, Map<Integer, Double>>> factors, List<String> names) {
        if (factors.isEmpty()) {
            return;
        }
        Map<String, Double> products = new TreeMap<>();
        for (Map.Entry<String, Map<String, Map<Integer, Double>>> part : factors.entrySet()) {
            int stage = stage(names.indexOf(part.getKey()));
            for (Map.Entry<String, Map<Integer, Double>> parameter : part.getValue().entrySet()) {
                products.merge(parameter.getKey(), Damage.factor(parameter.getValue(), stage), (a, b) -> a * b);
            }
        }
        for (Map.Entry<String, Double> product : products.entrySet()) {
            int index = held.tuning().indexOf(product.getKey());
            if (index < 0) {
                continue;
            }
            double base = held.tuning().get(index).base();
            held.engineCause(Damage.CAUSE, product.getKey(), base * (product.getValue() - 1.0));
        }
    }
}
