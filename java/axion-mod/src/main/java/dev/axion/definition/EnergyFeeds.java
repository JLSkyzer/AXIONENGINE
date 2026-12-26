package dev.axion.definition;

import dev.axion.api.assembly.Parameters;
import java.util.ArrayList;
import java.util.List;
import java.util.function.ToDoubleFunction;

/**
 * Ce qui coule à travers une attache (ADR-229, CAP-102) : une réserve qui déclare {@code feed} se vide, par le socket
 * qu'elle nomme, dans les réserves de l'assembly attachée là qui acceptent son contenu, dans l'ordre de leur definition. Un
 * réservoir largable le déclare : il alimente son porteur tant qu'il y est attaché, et emporte le reste.
 *
 * <p>Résolu à l'identique au serveur et par le client qui prédit, depuis les deux definitions et les paramètres de chacun ;
 * le natif fait couler. Logique pure.
 */
public final class EnergyFeeds {

    /** Le débit maximal d'une réserve, en unités par seconde. */
    public static final double MAX_RATE = 100_000.0;

    private EnergyFeeds() {}

    /**
     * Le versement que déclare une réserve.
     *
     * @param socket le socket par où elle se vide
     * @param rate son débit, en unités par seconde
     */
    public record Feed(String socket, float rate) {}

    /**
     * Une extrémité d'une attache.
     *
     * @param energy ses réserves
     * @param socket le nom de son socket
     * @param parameters la valeur effective de ses paramètres, par nom ; {@code NaN} pour un paramètre inconnu
     */
    public record End(EnergySpec energy, String socket, ToDoubleFunction<String> parameters) {}

    /**
     * Un versement, tel que le natif le reçoit.
     *
     * @param from l'extrémité qui donne : 0 pour {@code a}, 1 pour {@code b}
     * @param store le rang de sa réserve
     * @param targets les réserves de l'autre qui acceptent, un bit par rang
     * @param rate le débit, en unités par seconde
     */
    public record Flow(int from, int store, int targets, float rate) {}

    /**
     * Tout ce qui coule à travers une attache.
     *
     * @param limitsA ce que chaque réserve de {@code a} accepte par seconde ; 0 sans limite ; vide sans versement
     * @param limitsB de même pour {@code b}
     * @param flows les versements, ceux de {@code a} d'abord, dans l'ordre des réserves
     */
    public record Wire(List<Float> limitsA, List<Float> limitsB, List<Flow> flows) {

        /** Rien ne coule. */
        public static final Wire NONE = new Wire(List.of(), List.of(), List.of());

        /** Copie les listes. */
        public Wire {
            limitsA = List.copyOf(limitsA);
            limitsB = List.copyOf(limitsB);
            flows = List.copyOf(flows);
        }
    }

    /**
     * {@return ce qui coule entre deux extrémités attachées, {@link Wire#NONE} sans versement}
     *
     * @param a l'extrémité d'où part l'attache
     * @param b l'autre
     */
    public static Wire between(End a, End b) {
        if (!feeds(a.energy(), a.socket()) && !feeds(b.energy(), b.socket())) {
            return Wire.NONE;
        }
        List<Flow> flows = new ArrayList<>();
        pour(0, a, b.energy(), flows);
        pour(1, b, a.energy(), flows);
        return flows.isEmpty() ? Wire.NONE : new Wire(limits(a.energy()), limits(b.energy()), flows);
    }

    /**
     * {@return vrai si une réserve se vide par ce socket}
     *
     * @param energy les réserves d'une definition
     * @param socket le nom d'un socket
     */
    public static boolean feeds(EnergySpec energy, String socket) {
        for (EnergySpec.Store store : energy.stores()) {
            if (store.feed() != null && store.feed().socket().equals(socket)) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@return le débit effectif d'une réserve : son paramètre {@code energy.<nom>.feed}, ou celui de la fiche sans lui ; 0
     * si elle ne se verse pas}
     *
     * @param store la réserve
     * @param parameters la valeur effective des paramètres de son assembly, par nom ; {@code NaN} pour un inconnu
     */
    public static float rate(EnergySpec.Store store, ToDoubleFunction<String> parameters) {
        if (store.feed() == null) {
            return 0f;
        }
        double tuned = parameters.applyAsDouble(Parameters.storeFeed(store.name()));
        return Double.isNaN(tuned) ? store.feed().rate() : (float) tuned;
    }

    private static void pour(int from, End giver, EnergySpec taker, List<Flow> flows) {
        List<EnergySpec.Store> stores = giver.energy().stores();
        for (int slot = 0; slot < stores.size(); slot++) {
            EnergySpec.Store store = stores.get(slot);
            if (store.feed() == null || !store.feed().socket().equals(giver.socket())) {
                continue;
            }
            float rate = rate(store, giver.parameters());
            int targets = 0;
            for (int other = 0; other < taker.stores().size(); other++) {
                if (taker.stores().get(other).accepts(store.carrier())) {
                    targets |= 1 << other;
                }
            }
            if (targets != 0 && rate > 0f) {
                flows.add(new Flow(from, slot, targets, rate));
            }
        }
    }

    private static List<Float> limits(EnergySpec energy) {
        return energy.stores().stream().map(EnergySpec.Store::maxFillRate).toList();
    }
}
