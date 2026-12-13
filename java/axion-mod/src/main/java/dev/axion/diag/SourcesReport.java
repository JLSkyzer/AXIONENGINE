package dev.axion.diag;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.ToDoubleFunction;

/**
 * Le rapport de {@code /axion sources} (C-71, ADR-204 D10) : chaque source de l'ANNEXE A.4 que la definition d'une
 * assembly sait lire, et sa valeur au serveur, celle qu'{@code Assembly.source} rend. Composé hors de toute API de
 * plateforme : des lignes, vérifiables sans démarrer le jeu.
 */
public final class SourcesReport {

    /** Le nombre maximal de lignes de sources qu'une commande affiche dans le chat ; un préfixe resserre. */
    static final int MAX_LINES = 96;

    private SourcesReport() {
        throw new AssertionError("classe utilitaire, non instanciable");
    }

    /**
     * Compose le rapport.
     *
     * @param definition l'identifiant de la definition de l'assembly
     * @param names les sources qu'elle sait lire, dans leur ordre
     * @param prefix ne garder que les sources qui commencent ainsi ; {@code null} pour toutes
     * @param read lit une source à cet instant ; une source sans état rend {@code NaN}
     * @return les lignes du rapport
     */
    public static List<String> lines(String definition, List<String> names, String prefix,
            ToDoubleFunction<String> read) {
        List<String> kept = names.stream().filter(name -> prefix == null || name.startsWith(prefix)).toList();
        List<String> lines = new ArrayList<>();
        lines.add("AXION : sources de " + definition + (prefix == null ? "" : " commençant par « " + prefix + " »")
                + " — " + kept.size());
        for (int rank = 0; rank < kept.size() && rank < MAX_LINES; rank++) {
            String name = kept.get(rank);
            String value;
            try {
                double got = read.applyAsDouble(name);
                value = Double.isNaN(got) ? "sans état" : String.format(Locale.ROOT, "%.4f", got);
            } catch (RuntimeException refused) {
                value = "illisible : " + refused.getMessage();
            }
            lines.add("  " + name + " = " + value);
        }
        if (kept.size() > MAX_LINES) {
            lines.add("  … " + (kept.size() - MAX_LINES) + " de plus ; un préfixe les resserre");
        }
        return lines;
    }
}
