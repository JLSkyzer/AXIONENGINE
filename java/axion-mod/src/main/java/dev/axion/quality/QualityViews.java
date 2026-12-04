package dev.axion.quality;

import dev.axion.api.quality.QualityProfile;
import dev.axion.api.quality.RenderQuality;
import dev.axion.api.quality.SimulationQuality;
import dev.axion.api.quality.SubsystemQuality;
import dev.axion.physics.SimulationJournal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Ce que l'API dit de la qualité (ADR-191 D7), lu du gouverneur et du journal de la simulation. Logique pure. */
public final class QualityViews {

    private QualityViews() {}

    /**
     * {@return les sous-systèmes livrés, dans l'ordre de la table 24.2}
     *
     * @param controller le gouverneur ; fil de rendu
     */
    public static List<SubsystemQuality> subsystems(QualityController controller) {
        List<SubsystemQuality> views = new ArrayList<>();
        for (QualitySubsystem subsystem : QualitySubsystem.values()) {
            if (subsystem.delivered()) {
                views.add(new SubsystemQuality(subsystem.token(), controller.level(subsystem).value(),
                        controller.forced(subsystem).isPresent(), controller.constraint(subsystem),
                        controller.lastChange(subsystem).map(QualityChange::describe)));
            }
        }
        return views;
    }

    /**
     * {@return les crans de dégradation du rendu}
     *
     * @param controller le gouverneur ; fil de rendu
     */
    public static RenderQuality render(QualityController controller) {
        return new RenderQuality(controller.renderDepth(), controller.renderSteps(), controller.lodBias(),
                controller.renderDistance(), controller.detailsHidden(), controller.instanceCap(),
                controller.lastRenderChange().map(QualityChange::describe));
    }

    /**
     * {@return la qualité telle que le thread du serveur la voit : la simulation seule, le rendu étant propre à chaque
     * joueur}
     *
     * @param level rang du palier de la simulation
     * @param p95Ns p95 du dernier relevé, -1 sans relevé
     * @param budgetNs budget de la simulation
     */
    public static QualityProfile server(int level, long p95Ns, long budgetNs) {
        return new QualityProfile(List.of(), Optional.empty(), simulation(level, p95Ns, budgetNs));
    }

    /**
     * {@return le palier de la simulation}
     *
     * @param level son rang
     * @param p95Ns p95 du dernier relevé, -1 sans relevé
     * @param budgetNs budget de la simulation
     */
    public static SimulationQuality simulation(int level, long p95Ns, long budgetNs) {
        return new SimulationQuality(level, SimulationJournal.levelName(level),
                level == 0 ? Optional.empty() : Optional.of(SimulationJournal.describe(level, p95Ns, budgetNs)));
    }
}
