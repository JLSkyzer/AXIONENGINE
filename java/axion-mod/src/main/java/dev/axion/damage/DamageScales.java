package dev.axion.damage;

import dev.axion.config.AxionConfig;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Les trois multiplicateurs de dégâts subis d'une dimension (ADR-243 D4) : les bosses, la santé des parts, l'arrachement. Ce
 * sont des multiplicateurs de ce qui est <em>subi</em> : 1 ne change rien, 0 supprime l'effet, 2 le double. Chacun est fini et
 * dans [0, {@value #MAX}] ; le natif les applique avant que l'impact parte au champ et au réseau, de sorte que les clients
 * rejouent ce que le serveur a appliqué.
 *
 * <p>Ils viennent de {@code damage.deform_multiplier}, {@code damage.health_multiplier} et {@code damage.tear_multiplier}, que
 * la table {@code [dimensions."<ns>:<chemin>".damage]} d'{@code axion-server-overrides.toml} <strong>remplace</strong>, clé par
 * clé, pour sa dimension.
 *
 * @param deform le multiplicateur des bosses
 * @param health le multiplicateur de la santé perdue
 * @param tear le multiplicateur de l'arrachement
 */
public record DamageScales(float deform, float health, float tear) {

    /** Le plus grand multiplicateur admis, celui du natif. */
    public static final float MAX = 16.0f;

    /** Rien ne change. */
    public static final DamageScales NEUTRAL = new DamageScales(1f, 1f, 1f);

    /** Valide les trois valeurs. */
    public DamageScales {
        check("deform", deform);
        check("health", health);
        check("tear", tear);
    }

    private static void check(String name, float value) {
        if (!(value >= 0f && value <= MAX)) {
            throw new IllegalArgumentException(name + " : un nombre de 0 à " + (int) MAX + " attendu, pas " + value);
        }
    }

    /**
     * La surcharge d'une dimension : seules les clés présentes remplacent le réglage global.
     *
     * @param deform les bosses, {@code null} sans surcharge
     * @param health la santé, {@code null} sans surcharge
     * @param tear l'arrachement, {@code null} sans surcharge
     */
    public record Override(Float deform, Float health, Float tear) {

        /** Valide ce qui est présent. */
        public Override {
            if (deform != null) {
                check("deform", deform);
            }
            if (health != null) {
                check("health", health);
            }
            if (tear != null) {
                check("tear", tear);
            }
        }

        /** {@return vrai si la surcharge ne dit rien} */
        public boolean isEmpty() {
            return deform == null && health == null && tear == null;
        }
    }

    /**
     * {@return les multiplicateurs de la configuration}
     *
     * @param config la configuration chargée
     */
    public static DamageScales of(AxionConfig config) {
        Objects.requireNonNull(config, "config");
        return new DamageScales((float) config.getFloat("damage.deform_multiplier"),
                (float) config.getFloat("damage.health_multiplier"), (float) config.getFloat("damage.tear_multiplier"));
    }

    /**
     * {@return ces multiplicateurs, remplacés par ceux que la surcharge dit}
     *
     * @param override la surcharge d'une dimension, {@code null} sans
     */
    public DamageScales with(Override override) {
        if (override == null) {
            return this;
        }
        return new DamageScales(override.deform() != null ? override.deform() : deform,
                override.health() != null ? override.health() : health,
                override.tear() != null ? override.tear() : tear);
    }

    /** {@return vrai si rien ne change} */
    public boolean isNeutral() {
        return equals(NEUTRAL);
    }

    /**
     * Ce qui a été envoyé au natif, dimension par dimension : n'envoie que ce qui change (ADR-243 D4).
     */
    public static final class Sent {

        private final Map<Long, DamageScales> last = new TreeMap<>();

        /**
         * {@return vrai si ces multiplicateurs diffèrent de ceux que le natif a déjà pour cette dimension, et les retient}
         * Une dimension jamais envoyée vaut {@link #NEUTRAL} : le natif part de là.
         *
         * @param dimension la dimension, son identifiant natif
         * @param scales ce qu'elle doit avoir
         */
        public boolean changed(long dimension, DamageScales scales) {
            DamageScales before = last.getOrDefault(dimension, NEUTRAL);
            if (before.equals(scales)) {
                return false;
            }
            if (scales.isNeutral()) {
                last.remove(dimension);
            } else {
                last.put(dimension, scales);
            }
            return true;
        }

        /** Oublie tout : le natif d'une session neuve n'a rien reçu. */
        public void reset() {
            last.clear();
        }
    }
}
