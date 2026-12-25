package dev.axion.physics;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/**
 * La file des créations d'assemblies, avancée sous budget à chaque tick (R-1730, ADR-153 D4) : au-delà de son
 * plancher de {@value #FLOOR} créations par tick, une création au chargement n'occupe pas le thread
 * autoritatif au-delà de {@code persistence.max_load_ns_per_tick}, et l'excédent attend le tick suivant. Le
 * plancher passe avant les budgets : une rafale apparaît à {@value #FLOOR} corps par tick au moins, même à
 * froid (ADR-192 D9, décision de Killian).
 *
 * <p>Le coût d'une création est sa préparation Java, mesurée, plus son coût natif : la durée de la
 * soumission du tick précédent rapportée aux créations qu'elle portait. Les autres commandes du tick y
 * entrent aussi : c'est une majoration, qui ralentit la file sans jamais dépasser le budget.
 *
 * <p>Ce qui attend — son sol, sa definition compilée — garde son tour ({@link #requeue}) : arrivé avant, un appui
 * se crée avant ce qui est posé dessus. Renvoyé en fin de file, il naissait sous un corps déjà tombé à sa place.
 *
 * <p>La part native a aussi son budget, {@code budgets.submit_ns} (R-280, ADR-192 D9) : les créations sont la
 * seule charge de la soumission qui se diffère sans fausser la physique ; les autres commandes partent toujours.
 *
 * <p>Logique pure, sans Forge ; sur le thread autoritatif seulement.
 *
 * @param <T> ce qui se crée
 */
public final class LoadQueue<T> {

    /** Créations qu'un tick fait avant que les budgets arrêtent la file. */
    static final int FLOOR = 4;

    private final ArrayDeque<T> waiting = new ArrayDeque<>();
    private final Set<T> queued = new HashSet<>();
    private final LongSupplier clock;

    /** Coût natif estimé d'une création, en nanosecondes : nul avant la première mesure. */
    private long nativeEstimateNs;

    /** Dernière préparation mesurée, en nanosecondes : le coût Java prévu de la suivante. */
    private long lastPrepNs;

    /** Créations faites au dernier tick, que porte la soumission que mesure {@link #submitted}. */
    private int createdLastTick;

    /**
     * @param clock horloge monotone, en nanosecondes ({@code System::nanoTime} en jeu)
     */
    public LoadQueue(LongSupplier clock) {
        this.clock = clock;
    }

    /**
     * Retire de la file ce que ce critère désigne : un monde qui se ferme n'attend plus de création.
     *
     * @param owned vrai pour ce qu'il faut oublier
     */
    public void forget(Predicate<T> owned) {
        waiting.removeIf(owned);
        queued.removeIf(owned);
    }

    /** Met en file ; sans effet pour ce qui y est déjà. */
    public void offer(T item) {
        if (queued.add(item)) {
            waiting.addLast(item);
        }
    }

    /**
     * Remet en file, après {@link #drain}, ce qui attend encore : devant ce que ce tick n'a pas vu, dans son ordre
     * d'arrivée. Un tick qui n'a rien créé la remet derrière : des attentes plus longues à revoir que le budget
     * cèdent leur tour, pour que la suite passe.
     *
     * @param items ce que ce tick a écarté et qui attend encore, dans l'ordre où la file l'a présenté
     */
    public void requeue(List<? extends T> items) {
        if (createdLastTick == 0) {
            items.forEach(this::offer);
            return;
        }
        for (int i = items.size() - 1; i >= 0; i--) {
            if (queued.add(items.get(i))) {
                waiting.addFirst(items.get(i));
            }
        }
    }

    /** {@return le nombre de créations en attente} */
    public int size() {
        return waiting.size();
    }

    /**
     * Mesure la soumission du tick qui a porté les créations de {@link #drain} : son coût, rapporté à
     * ses créations, devient le coût natif estimé d'une création. Sans création, l'estimation reste.
     *
     * @param submitNs durée de la soumission, en nanosecondes
     */
    public void submitted(long submitNs) {
        if (createdLastTick > 0 && submitNs >= 0) {
            nativeEstimateNs = submitNs / createdLastTick;
        }
    }

    /**
     * Avance la file pour ce tick, dans l'ordre d'arrivée. Aucun budget n'arrête la file avant {@value #FLOOR}
     * créations. Au-delà, elle s'arrête quand l'élément suivant, à son coût prévu (dernière préparation, plus le
     * coût natif), dépasserait le budget du chargement, ou quand la création suivante ne tiendrait plus dans la
     * soumission. {@code create} rend faux pour ce qui ne se crée pas (retiré, inerte, asset attendu) : sans coût
     * natif, il ne compte pas parmi les créations du tick ; passé {@value #FLOOR} de ceux-là, le temps déjà pris
     * s'il dépasse le budget du chargement arrête aussi la file, pour qu'une file d'attentes ne le déborde pas.
     *
     * @param budgetNs budget du tick, en nanosecondes
     * @param submitBudgetNs {@code budgets.submit_ns}, que la part native des créations ne dépasse pas au-delà
     *     du plancher ; nul ou négatif : sans limite
     * @param create crée, et rend vrai si une création part au natif
     * @return le nombre de créations du tick
     */
    public int drain(long budgetNs, long submitBudgetNs, Predicate<T> create) {
        long spent = 0;
        int created = 0;
        int skipped = 0;
        while (!waiting.isEmpty()) {
            boolean loadOver = spent + lastPrepNs + nativeEstimateNs > budgetNs;
            boolean submitOver = submitBudgetNs > 0 && (created + 1) * nativeEstimateNs > submitBudgetNs;
            // Une attente ne coûte rien au natif : seul le temps qu'elle a pris la borne, pas un coût prévu.
            if (created >= FLOOR && (loadOver || submitOver) || skipped >= FLOOR && spent > budgetNs) {
                break;
            }
            T item = waiting.pollFirst();
            queued.remove(item);
            long start = clock.getAsLong();
            boolean sent = create.test(item);
            lastPrepNs = clock.getAsLong() - start;
            spent += lastPrepNs;
            if (sent) {
                spent += nativeEstimateNs;
                created++;
            } else {
                skipped++;
            }
        }
        createdLastTick = created;
        return created;
    }
}
