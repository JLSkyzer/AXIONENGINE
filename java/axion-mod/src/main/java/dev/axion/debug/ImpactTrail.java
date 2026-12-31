package dev.axion.debug;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Les impacts des dernières secondes que l'overlay {@code impacts} dessine (C-67, §31.4, ADR-249) : au plus {@value #MAX},
 * les plus anciens partent les premiers, chacun {@value #TTL_SECONDS} secondes.
 *
 * <p>Éteint, rien ne s'y garde (R-2280) : l'appelant teste {@link #isOn()} avant de préparer quoi que ce soit. Partagé
 * entre le thread du serveur intégré, qui y écrit ses impacts résolus, et celui du rendu, qui les lit.
 */
public final class ImpactTrail {

    /** Impacts gardés, au plus. */
    public static final int MAX = 256;

    /** Durée de vie d'un impact, en secondes. */
    public static final int TTL_SECONDS = 3;

    static final long TTL_NANOS = TTL_SECONDS * 1_000_000_000L;

    /** Longueur du trait sans énergie, en blocs. */
    public static final double LENGTH_MIN = 0.1;

    /** Longueur du trait à {@value #ENERGY_FULL} J et au-delà, en blocs. */
    public static final double LENGTH_FULL = 2.0;

    /** L'énergie qui sature le trait, en joules : 100 kJ, environ 1 000 kg à 14 m/s. */
    public static final double ENERGY_FULL = 100_000.0;

    /** Une région absente : le point et la normale sont dans le monde. */
    public static final int WORLD = -1;

    /**
     * Un impact à dessiner.
     *
     * @param dimension la dimension où il a eu lieu
     * @param entity identifiant réseau de l'assembly, ou 0 pour un point du monde
     * @param region rang de sa région quand le point est dans l'espace de la part de celle-ci, ou {@link #WORLD}
     * @param x le point, dans le monde ou dans l'espace de la part
     * @param y le point
     * @param z le point
     * @param nx la normale sortante, dans le même repère
     * @param ny la normale
     * @param nz la normale
     * @param energy l'énergie en joules : absorbée par ce côté pour un impact du serveur intégré, de déformation
     *     ({@code E_def}) pour un impact reçu d'un serveur distant
     * @param born quand il est arrivé, en nanosecondes monotones
     */
    public record Impact(String dimension, int entity, int region, double x, double y, double z, float nx, float ny,
            float nz, float energy, long born) {}

    /** Celui du client. */
    public static final ImpactTrail SHARED = new ImpactTrail();

    private final ArrayDeque<Impact> impacts = new ArrayDeque<>();
    private volatile boolean on;

    /** {@return vrai si l'overlay est allumé} */
    public boolean isOn() {
        return on;
    }

    /** Allume ou éteint ; éteint, ce qui était gardé est jeté. */
    public synchronized void enable(boolean enabled) {
        on = enabled;
        if (!enabled) {
            impacts.clear();
        }
    }

    /** Garde un impact ; rien si l'overlay est éteint ; le plus ancien part au-delà de {@value #MAX}. */
    public synchronized void add(Impact impact) {
        if (!on) {
            return;
        }
        impacts.addLast(impact);
        while (impacts.size() > MAX) {
            impacts.removeFirst();
        }
    }

    /** {@return les impacts encore vivants à {@code now}, du plus ancien au plus récent} Les autres sont jetés. */
    public synchronized List<Impact> alive(long now) {
        impacts.removeIf(impact -> now - impact.born() >= TTL_NANOS);
        return new ArrayList<>(impacts);
    }

    /** {@return la longueur du trait d'un impact : de {@value #LENGTH_MIN} à {@value #LENGTH_FULL} blocs, en racine de l'énergie} */
    public static double length(double energy) {
        double share = Math.min(1.0, Math.max(0.0, energy) / ENERGY_FULL);
        return LENGTH_MIN + (LENGTH_FULL - LENGTH_MIN) * Math.sqrt(share);
    }
}
