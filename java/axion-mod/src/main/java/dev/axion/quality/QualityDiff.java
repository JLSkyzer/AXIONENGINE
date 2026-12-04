package dev.axion.quality;

import dev.axion.api.quality.QualityProfile;
import dev.axion.api.quality.RenderQuality;
import dev.axion.api.quality.SubsystemQuality;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Ce qui a changé entre deux instantanés de la qualité, dit en une ligne (ADR-191 D7, R-1769, R-1880) : ce que reçoit
 * un {@code QualityListener}. Logique pure.
 */
public final class QualityDiff {

    private QualityDiff() {}

    /**
     * {@return ce qui a changé de la qualité d'un client — niveaux et crans du rendu, pas la simulation —, ou vide}
     *
     * <p>Une ligne neuve du gouverneur dit son cran, niveau de skinning compris : seuls les niveaux forcés ou rendus
     * s'y ajoutent. Sans elle, chaque niveau changé et le nombre de crans pris.
     *
     * @param before l'instantané précédent
     * @param after le nouveau
     */
    public static Optional<String> client(QualityProfile before, QualityProfile after) {
        Optional<String> step = before.render().isPresent() && after.render().isPresent()
                ? governorStep(before.render().get(), after.render().get())
                : Optional.empty();
        List<String> levels = new ArrayList<>();
        for (SubsystemQuality now : after.subsystems()) {
            Optional<SubsystemQuality> was = before.subsystem(now.name());
            if (was.isEmpty()) {
                continue;
            }
            boolean chosen = was.get().forced() != now.forced();
            boolean moved = was.get().level() != now.level() || chosen;
            if (moved && (chosen || now.forced() || step.isEmpty())) {
                String line = now.name() + " Q-" + was.get().level() + " → Q-" + now.level();
                if (chosen) {
                    line += now.forced() ? ", forcé" : ", rendu au gouverneur";
                }
                levels.add(line);
            }
        }
        List<String> changes = new ArrayList<>();
        if (!levels.isEmpty()) {
            changes.add("qualité " + String.join(" ; ", levels));
        }
        step.or(() -> stepCount(before, after)).ifPresent(changes::add);
        return changes.isEmpty() ? Optional.empty() : Optional.of(String.join(" ; ", changes));
    }

    /**
     * {@return le changement de palier de la simulation, ou vide}
     *
     * @param before l'instantané précédent
     * @param after le nouveau
     */
    public static Optional<String> simulation(QualityProfile before, QualityProfile after) {
        if (before.simulation().level() == after.simulation().level()) {
            return Optional.empty();
        }
        String line = "simulation " + before.simulation().tier() + " → " + after.simulation().tier();
        return Optional.of(after.simulation().cause()
                // La cause commence par le nom du palier, déjà dit.
                .map(cause -> "simulation " + before.simulation().tier() + " → " + cause)
                .orElse(line));
    }

    /** {@return la ligne du cran que le gouverneur vient de prendre ou de rendre, ou vide} */
    private static Optional<String> governorStep(RenderQuality before, RenderQuality after) {
        return after.cause().equals(before.cause()) ? Optional.empty() : after.cause();
    }

    /** {@return le nombre de crans pris, quand il change sans ligne du gouverneur, ou vide} */
    private static Optional<String> stepCount(QualityProfile before, QualityProfile after) {
        if (before.render().isEmpty() || after.render().isEmpty()) {
            return Optional.empty();
        }
        int from = before.render().get().stepsTaken();
        int to = after.render().get().stepsTaken();
        return from == to
                ? Optional.empty()
                : Optional.of("rendu : " + from + (from > 1 ? " crans pris → " : " cran pris → ") + to);
    }
}
