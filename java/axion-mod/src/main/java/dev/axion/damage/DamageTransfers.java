package dev.axion.damage;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Le transfert de dommage à travers les attaches (CAP-15, T-895, ADR-243 D11) : l'énergie qu'une assembly encaisse passe, par
 * chaque attache qui le déclare ({@code transfer.damage}), à l'assembly de l'autre bout, multipliée par la fraction du socket
 * d'où elle part. Le parcours est en largeur, <strong>chaque assembly reçoit au plus une fois</strong> — une boucle d'attaches
 * ne fait pas tourner l'énergie —, s'arrête à {@code maxHops} attaches de la source et laisse tomber ce qui ne vaut plus
 * {@code minEnergy}.
 *
 * @param <N> ce qui désigne une assembly
 */
public final class DamageTransfers<N> {

    /** Une attache vue de l'assembly d'où l'énergie part.
     *
     * @param to l'assembly de l'autre bout
     * @param fraction la part de l'énergie que l'attache laisse passer, de 0 à 1
     * @param <N> ce qui désigne une assembly
     */
    public record Edge<N>(N to, double fraction) {}

    /**
     * Les attaches du graphe.
     *
     * @param <N> ce qui désigne une assembly
     */
    public interface Graph<N> {

        /**
         * {@return les attaches qui partent de cette assembly} Les ancrages au monde n'y sont pas.
         *
         * @param from l'assembly
         */
        List<Edge<N>> edges(N from);
    }

    /**
     * Ce qu'une assembly reçoit.
     *
     * @param to l'assembly
     * @param energy l'énergie, en joules
     * @param hops le nombre d'attaches depuis la source
     * @param <N> ce qui désigne une assembly
     */
    public record Delivery<N>(N to, double energy, int hops) {}

    private final Graph<N> graph;
    private final int maxHops;
    private final double minEnergy;

    /**
     * @param graph les attaches
     * @param maxHops le plus long chemin, en attaches ({@code attachment.max_chain})
     * @param minEnergy l'énergie en deçà de laquelle un transfert est abandonné, en joules
     */
    public DamageTransfers(Graph<N> graph, int maxHops, double minEnergy) {
        this.graph = graph;
        this.maxHops = maxHops;
        this.minEnergy = minEnergy;
    }

    /**
     * {@return ce que chaque assembly atteinte reçoit, dans l'ordre du parcours} La source n'y est pas.
     *
     * @param source l'assembly qui a encaissé
     * @param energy son énergie, en joules
     */
    public List<Delivery<N>> propagate(N source, double energy) {
        List<Delivery<N>> out = new ArrayList<>();
        Set<N> seen = new HashSet<>();
        seen.add(source);
        Deque<Delivery<N>> frontier = new ArrayDeque<>();
        frontier.add(new Delivery<>(source, energy, 0));
        while (!frontier.isEmpty()) {
            Delivery<N> current = frontier.poll();
            if (current.hops() >= maxHops) {
                continue;
            }
            for (Edge<N> edge : graph.edges(current.to())) {
                double fraction = Math.min(1.0, edge.fraction());
                double passed = current.energy() * fraction;
                if (!(fraction > 0.0) || !(passed > 0.0) || !(passed >= minEnergy) || !Double.isFinite(passed)
                        || !seen.add(edge.to())) {
                    continue;
                }
                Delivery<N> next = new Delivery<>(edge.to(), passed, current.hops() + 1);
                out.add(next);
                frontier.add(next);
            }
        }
        return List.copyOf(out);
    }
}
