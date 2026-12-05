package dev.axion.quality;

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
     * {@return l'état de la qualité : chaque sous-système livré et son dernier changement, les crans du rendu, puis
     * le jalon des sous-systèmes pas encore livrés}
     *
     * @param controller le gouverneur
     */
    public static List<String> report(QualityController controller) {
        List<String> lines = new ArrayList<>();
        StringJoiner later = new StringJoiner(" ; ", "pas encore livrés : ", "");
        for (QualitySubsystem subsystem : QualitySubsystem.values()) {
            if (!subsystem.delivered()) {
                later.add(subsystem.refusal(QualityLevel.OFF).orElseThrow());
                continue;
            }
            lines.add(describe(controller, subsystem));
            controller.lastChange(subsystem)
                    .ifPresent(change -> lines.add("  dernier changement : " + change.describe()));
        }
        lines.add(describeRender(controller));
        controller.lastRenderChange().ifPresent(change -> lines.add("  dernier cran : " + change.describe()));
        lines.add(later.toString());
        return lines;
    }

    /** {@return les crans de dégradation du rendu en une ligne (ADR-192 D3)} */
    private static String describeRender(QualityController controller) {
        int depth = controller.renderDepth();
        String taken = depth == 0 ? "aucun cran pris" : depth + (depth == 1 ? " cran pris" : " crans pris");
        return "rendu (19.12) : " + taken + " sur " + controller.renderSteps()
                + " — biais de LOD +" + controller.lodBias()
                + ", distance " + Math.round(controller.renderDistance()) + " blocs"
                + ", nodes de détail " + (controller.detailsHidden() ? "masqués" : "montrés")
                + ", plafond d'instances " + controller.instanceCap();
    }

    /**
     * {@return un sous-système en une ligne : son niveau, qui l'a choisi, ce qu'il vaut, et pourquoi un niveau forcé
     * n'est pas tenu tel quel (R-840)}
     *
     * @param controller le gouverneur
     * @param subsystem le sous-système
     */
    public static String describe(QualityController controller, QualitySubsystem subsystem) {
        if (!subsystem.delivered()) {
            return subsystem.refusal(QualityLevel.OFF).orElseThrow();
        }
        QualityLevel level = controller.level(subsystem);
        String forced = controller.forced(subsystem).isPresent()
                ? controller.forcingMod(subsystem).map(owner -> ", forcé par le mod " + owner).orElse(", forcé")
                : null;
        StringBuilder line = new StringBuilder(subsystem.token()).append(" : ").append(level.describe());
        if (subsystem == QualitySubsystem.LIGHTING) {
            line.append(forced != null ? forced : ", le backend");
        } else {
            line.append(forced != null ? forced : ", automatique");
            line.append(controller.cpuSkinning()
                    ? ", au CPU sous render.vanilla_max_skinned_vertices"
                    : ", " + controller.skinnedCap() + " instances en palettes GPU au plus");
        }
        controller.constraint(subsystem).ifPresent(constraint -> line.append(" (").append(constraint).append(')'));
        controller.waitingMod(subsystem).ifPresent(owner -> line.append(" ; le mod ").append(owner)
                .append(" le tient, sans effet tant que ")
                .append(controller.pinned(subsystem).map(pin -> pin + " est réglé").orElse("ton niveau reste forcé")));
        return line.toString();
    }

    /**
     * Force un niveau pour la session, ou rend un sous-système au gouverneur.
     *
     * @param controller le gouverneur
     * @param subsystem le sous-système
     * @param word un niveau, ou {@code auto}
     * @return la réponse
     */
    public static Answer set(QualityController controller, QualitySubsystem subsystem, String word) {
        Optional<QualityLevel> level = QualityLevel.parse(word);
        if (level.isEmpty() && !"auto".equals(word)) {
            return refused("niveau inconnu : " + word + " (" + LEVELS + ")");
        }
        Optional<String> refusal = subsystem.refusal(level.orElse(QualityLevel.OFF));
        if (refusal.isPresent()) {
            return refused(refusal.get());
        }
        level.ifPresentOrElse(value -> controller.force(subsystem, value), () -> controller.auto(subsystem));
        List<String> lines = new ArrayList<>();
        // Rendu à l'automatique alors qu'un mod le tient : c'est sa prise qui s'applique de nouveau.
        Optional<String> taker = level.isEmpty() ? controller.forcingMod(subsystem) : Optional.empty();
        if (subsystem == QualitySubsystem.LIGHTING) {
            lines.add("lighting : "
                    + level.map(value -> value.describe() + " demandé")
                            .or(() -> taker.map(owner -> "rendu pour la session ; le mod " + owner + " le tient"))
                            .orElse("rendu au choix du backend")
                    + " ; le backend est choisi de nouveau à la prochaine image, un render.backend explicite prime");
        } else {
            if (level.isEmpty()) {
                lines.add(subsystem.token() + taker.map(owner -> " : rendu pour la session ; le mod " + owner
                        + " le tient").orElse(" : rendu au gouverneur pour la session"));
            }
            lines.add(describe(controller, subsystem));
        }
        if (level.isPresent()) {
            lines.add("pour la session ; l'option quality." + subsystem.token() + " le rend durable");
        }
        return new Answer(true, lines);
    }

    private static Answer refused(String why) {
        return new Answer(false, List.of(why));
    }
}
