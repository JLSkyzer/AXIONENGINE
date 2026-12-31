package dev.axion.quality;

import dev.axion.diag.Texts;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.StringJoiner;

/**
 * Ce que {@code /axion render quality} lit et change (R-842, ADR-192 D8), sans Minecraft : les lignes que la
 * commande affiche, et les niveaux qu'elle force pour la session.
 */
public final class QualityCommands {

    /** Les mots qu'un niveau peut prendre, tels que les options les nomment. */
    private static final String LEVELS = "off, low, medium, high, ultra, auto";

    private QualityCommands() {}

    /**
     * La réponse à une demande.
     *
     * @param applied vrai si la demande a été prise ; faux : refusée, rien n'a changé
     * @param lines ce qui se dit au joueur
     */
    public record Answer(boolean applied, List<String> lines) {}

    /**
     * {@return l'état de la qualité, en français : celui des journaux et de l'archive de diagnostic}
     *
     * @param controller le gouverneur
     */
    public static List<String> report(QualityController controller) {
        return report(controller, Texts.FRENCH);
    }

    /**
     * {@return l'état de la qualité : chaque sous-système livré et son dernier changement, les crans du rendu, puis
     * le jalon des sous-systèmes pas encore livrés}
     *
     * @param controller le gouverneur
     * @param texts la langue
     */
    public static List<String> report(QualityController controller, Texts texts) {
        List<String> lines = new ArrayList<>();
        StringJoiner later = new StringJoiner(" ; ");
        for (QualitySubsystem subsystem : QualitySubsystem.values()) {
            if (subsystem.serverOption().isPresent()) {
                lines.add(subsystem.refusal(QualityLevel.OFF, texts).orElseThrow());
                continue;
            }
            if (!subsystem.delivered()) {
                later.add(subsystem.refusal(QualityLevel.OFF, texts).orElseThrow());
                continue;
            }
            lines.add(describe(controller, subsystem, texts));
            controller.lastChange(subsystem).ifPresent(
                    change -> lines.add(texts.get("axion.diag.quality.last_change", change.describe(texts))));
        }
        lines.add(describeRender(controller, texts));
        controller.lastRenderChange()
                .ifPresent(change -> lines.add(texts.get("axion.diag.quality.last_step", change.describe(texts))));
        lines.add(texts.get("axion.diag.quality.later", later.toString()));
        return lines;
    }

    /**
     * {@return l'état présent seul : chaque sous-système livré et les crans du rendu, sans les derniers changements
     * ni les sous-systèmes à venir ; ce que l'overlay montre}
     *
     * @param controller le gouverneur
     * @param texts la langue
     */
    public static List<String> state(QualityController controller, Texts texts) {
        List<String> lines = new ArrayList<>();
        for (QualitySubsystem subsystem : QualitySubsystem.values()) {
            if (subsystem.delivered()) {
                lines.add(describe(controller, subsystem, texts));
            }
        }
        lines.add(describeRender(controller, texts));
        return lines;
    }

    /** {@return les crans de dégradation du rendu en une ligne (ADR-192 D3)} */
    private static String describeRender(QualityController controller, Texts texts) {
        int depth = controller.renderDepth();
        String taken = depth == 0
                ? texts.get("axion.diag.quality.steps_none")
                : texts.get(depth == 1 ? "axion.diag.quality.steps_one" : "axion.diag.quality.steps_many", depth);
        return texts.get("axion.diag.quality.render", taken, controller.renderSteps(), controller.lodBias(),
                Math.round(controller.renderDistance()),
                texts.get(controller.detailsHidden() ? "axion.diag.quality.hidden" : "axion.diag.quality.shown"),
                controller.instanceCap());
    }

    /**
     * {@return un sous-système en une ligne : son niveau, qui l'a choisi, ce qu'il vaut, et pourquoi un niveau forcé
     * n'est pas tenu tel quel (R-840)}
     *
     * @param controller le gouverneur
     * @param subsystem le sous-système
     * @param texts la langue
     */
    public static String describe(QualityController controller, QualitySubsystem subsystem, Texts texts) {
        if (!subsystem.delivered()) {
            return subsystem.refusal(QualityLevel.OFF, texts).orElseThrow();
        }
        QualityLevel level = controller.level(subsystem);
        String forced = controller.forced(subsystem).isEmpty() ? null : controller.forcingMod(subsystem)
                .map(owner -> texts.get("axion.diag.quality.forced_by_mod", owner))
                .orElseGet(() -> texts.get("axion.diag.quality.forced"));
        StringBuilder line = new StringBuilder(
                texts.get("axion.diag.quality.line", subsystem.token(), level.describe()));
        if (subsystem == QualitySubsystem.LIGHTING) {
            line.append(forced != null ? forced : texts.get("axion.diag.quality.backend"));
        } else {
            line.append(forced != null ? forced : texts.get("axion.diag.quality.automatic"));
            if (subsystem == QualitySubsystem.DEFORMATION) {
                line.append(texts.get("axion.diag.quality.deformation_" + level.value()));
            } else {
                line.append(controller.cpuSkinning()
                        ? texts.get("axion.diag.quality.cpu")
                        : texts.get("axion.diag.quality.palettes", controller.skinnedCap()));
            }
        }
        controller.constraint(subsystem, texts)
                .ifPresent(constraint -> line.append(texts.get("axion.diag.quality.constraint", constraint)));
        controller.waitingMod(subsystem).ifPresent(owner -> line.append(texts.get("axion.diag.quality.waiting", owner,
                controller.pinned(subsystem)
                        .map(pin -> texts.get("axion.diag.quality.pinned", pin))
                        .orElseGet(() -> texts.get("axion.diag.quality.player_level")))));
        return line.toString();
    }

    /**
     * Force un niveau pour la session, ou rend un sous-système au gouverneur.
     *
     * @param controller le gouverneur
     * @param subsystem le sous-système
     * @param word un niveau, ou {@code auto}
     * @param texts la langue de la réponse
     * @return la réponse
     */
    public static Answer set(QualityController controller, QualitySubsystem subsystem, String word, Texts texts) {
        Optional<QualityLevel> level = QualityLevel.parse(word);
        if (level.isEmpty() && !"auto".equals(word)) {
            return refused(texts.get("axion.diag.quality.unknown_level", word, LEVELS));
        }
        Optional<String> refusal = subsystem.refusal(level.orElse(QualityLevel.OFF), texts);
        if (refusal.isPresent()) {
            return refused(refusal.get());
        }
        level.ifPresentOrElse(value -> controller.force(subsystem, value), () -> controller.auto(subsystem));
        List<String> lines = new ArrayList<>();
        // Rendu à l'automatique alors qu'un mod le tient : c'est sa prise qui s'applique de nouveau.
        Optional<String> taker = level.isEmpty() ? controller.forcingMod(subsystem) : Optional.empty();
        if (subsystem == QualitySubsystem.LIGHTING) {
            lines.add(texts.get("axion.diag.quality.lighting_set", level
                    .map(value -> texts.get("axion.diag.quality.requested", value.describe()))
                    .or(() -> taker.map(owner -> texts.get("axion.diag.quality.back_to_mod", owner)))
                    .orElseGet(() -> texts.get("axion.diag.quality.back_to_backend"))));
        } else {
            if (level.isEmpty()) {
                lines.add(taker
                        .map(owner -> texts.get("axion.diag.quality.subsystem_back_to_mod", subsystem.token(), owner))
                        .orElseGet(() -> texts.get("axion.diag.quality.subsystem_back_to_governor",
                                subsystem.token())));
            }
            lines.add(describe(controller, subsystem, texts));
        }
        if (level.isPresent()) {
            lines.add(texts.get("axion.diag.quality.session_only", subsystem.token()));
        }
        return new Answer(true, lines);
    }

    private static Answer refused(String why) {
        return new Answer(false, List.of(why));
    }
}
