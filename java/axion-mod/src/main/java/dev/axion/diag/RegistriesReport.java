package dev.axion.diag;

import dev.axion.api.content.CollisionGroup;
import dev.axion.api.content.RegistryEntry;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Ce que {@code /axion registry} écrit (ADR-193 D1, R-1773) : les entrées résolues d'un registre de contenu, telles que
 * {@code ContentQuery} les rend aux mods. Logique pure.
 */
public final class RegistriesReport {

    /** Entrées montrées sans identifiant demandé : au-delà, le chat ne se relit plus. */
    static final int MAX_LINES = 50;

    private RegistriesReport() {}

    /**
     * {@return les matériaux ou les pneus résolus, une ligne chacun}
     *
     * @param title le nom du registre
     * @param entries ses entrées, dans leur ordre
     * @param asked l'identifiant demandé, ou vide pour tout montrer
     */
    public static List<String> entries(String title, List<RegistryEntry> entries, Optional<String> asked) {
        return report(title, entries, asked, RegistryEntry::id, entry -> entry.values().entrySet().stream()
                .map(value -> value.getKey() + "=" + value.getValue())
                .collect(Collectors.joining(", ")));
    }

    /**
     * {@return les groupes de collision résolus, une ligne chacun}
     *
     * @param groups les groupes, dans leur ordre
     * @param asked l'identifiant demandé, ou vide pour tout montrer
     */
    public static List<String> groups(List<CollisionGroup> groups, Optional<String> asked) {
        return report("groupes de collision", groups, asked, CollisionGroup::id, group -> group.collidesWith()
                .map(others -> "heurte " + String.join(", ", others))
                .orElse("aucun défaut, heurte tout"));
    }

    private static <T> List<String> report(String title, List<T> entries, Optional<String> asked,
            Function<T, String> id, Function<T, String> detail) {
        List<String> lines = new ArrayList<>();
        lines.add("AXION ENGINE — " + title + " : " + entries.size() + " résolu(s)");
        Function<T, String> line = entry -> "  " + id.apply(entry) + " : " + detail.apply(entry);
        if (asked.isPresent()) {
            lines.add(entries.stream()
                    .filter(entry -> id.apply(entry).equals(asked.get()))
                    .findFirst()
                    .map(line)
                    .orElse("  « " + asked.get() + " » : inconnu"));
        } else {
            entries.stream().limit(MAX_LINES).map(line).forEach(lines::add);
            if (entries.size() > MAX_LINES) {
                lines.add("  … et " + (entries.size() - MAX_LINES) + " autre(s) : demander par identifiant");
            }
        }
        return List.copyOf(lines);
    }
}
