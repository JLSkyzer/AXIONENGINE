package dev.axion.physics;

import dev.axion.quality.BudgetWatch;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Si un tick peut se passer de la simulation (ADR-192 D9, {@code budgets.idle_hook_ns}) : la dernière récolte était
 * vide, l'hôte n'a rien à porter au natif et aucun fournisseur de commandes n'a quoi que ce soit à dire ni à suivre.
 * Le natif n'est alors pas appelé : sans corps, tuile ni attache, un pas ne change rien. Ce que coûtent encore ces
 * ticks à vide se juge au p95 de trois fenêtres (R-1870) et, au-delà du budget, se dit une fois : il n'y a plus rien à
 * différer. Logique pure ; fil autoritaire seul.
 */
public final class IdleGate {

    private final BudgetWatch cost;
    private boolean lastEmpty;
    private boolean said;

    /**
     * @param idleBudgetNs {@code budgets.idle_hook_ns} ; nul : sans limite
     */
    public IdleGate(long idleBudgetNs) {
        cost = new BudgetWatch(idleBudgetNs);
    }

    /**
     * Prend la durée d'un tick à vide.
     *
     * @param nanos sa durée
     * @param nowNanos horloge monotone
     * @return la ligne à journaliser, la première fois que le coût à vide dépasse son budget au p95
     */
    public Optional<String> idleTick(long nanos, long nowNanos) {
        Optional<BudgetWatch.Decision> decision = cost.observe(nanos, nowNanos);
        if (said || decision.isEmpty() || decision.get().verdict() != BudgetWatch.Verdict.LOWER) {
            return Optional.empty();
        }
        said = true;
        return Optional.of(String.format(Locale.ROOT, "le tick à vide dépasse son budget : p95 %d ns sur trois fenêtres de"
                + " %d ticks, budgets.idle_hook_ns = %d ; rien d'autre à différer, dit une fois", decision.get().p95Nanos(),
                BudgetWatch.WINDOW_FRAMES, decision.get().budgetNanos()));
    }

    /**
     * Note la récolte d'un tick fait.
     *
     * @param result la récolte ; refusée, elle fait rejouer le tick suivant
     */
    public void collected(CollectResult result) {
        lastEmpty = result.ok() && result.bodies().isEmpty() && result.events().isEmpty()
                && result.attachments().isEmpty();
    }

    /**
     * {@return vrai si le tick peut se passer de la simulation}
     *
     * @param providers les fournisseurs de commandes
     * @param hostWork vrai si l'hôte a quelque chose à porter au natif ou à en suivre
     */
    public boolean skippable(List<SimCommandProvider> providers, boolean hostWork) {
        if (!lastEmpty || hostWork) {
            return false;
        }
        for (int i = 0; i < providers.size(); i++) {
            if (!providers.get(i).quiet()) {
                return false;
            }
        }
        return true;
    }
}
