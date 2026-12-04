package dev.axion.diag;

import dev.axion.config.AxionConfig;
import dev.axion.lifecycle.AxionRuntime;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

/**
 * Le contenu de l'archive de {@code /axion diag dump} (R-442) — logique pure, sans Forge : l'installation et l'état du
 * moteur, aucune donnée de monde, de chat ou de joueur. Ce que seul un client connaît, il l'ajoute à ces sections.
 */
public final class DiagReport {

    private DiagReport() {}

    /**
     * {@return les sections communes au serveur et au client}
     *
     * @param runtime le cycle de vie à décrire
     * @param versions les versions que la plateforme connaît, une par ligne
     * @param mods les mods installés, identifiant et version, un par ligne
     * @param errors les erreurs récentes, les plus anciennes d'abord
     */
    public static List<DiagDump.Section> sections(AxionRuntime runtime, List<String> versions, List<String> mods,
            List<ErrorHistory.Entry> errors) {
        List<String> built = new ArrayList<>();
        built.add("commit d'AXION : " + BuildInfo.commit());
        built.addAll(versions);
        built.add("java : " + System.getProperty("java.version") + " (" + System.getProperty("java.vendor") + ")");
        built.add("système : " + System.getProperty("os.name") + " " + System.getProperty("os.version") + " "
                + System.getProperty("os.arch"));

        Runtime machine = Runtime.getRuntime();
        List<String> hardware = List.of(
                "cœurs : " + machine.availableProcessors(),
                "mémoire maximale de la JVM : " + machine.maxMemory() / (1024 * 1024) + " Mio");

        String metrics = runtime.metricsJson();
        return List.of(
                new DiagDump.Section("versions.txt", built),
                new DiagDump.Section("etat.txt", StatusReport.of(runtime)),
                new DiagDump.Section("materiel.txt", hardware),
                new DiagDump.Section("configuration.txt", runtime.outcome() == null || runtime.outcome().config() == null
                        ? List.of("pas de configuration : AXION n'a pas démarré")
                        : configuration(runtime.outcome().config())),
                new DiagDump.Section("metriques.json", List.of(metrics == null ? "{}" : metrics)),
                new DiagDump.Section("erreurs.txt", errors(errors)),
                new DiagDump.Section("assets.txt", assets(runtime)),
                new DiagDump.Section("mods.txt", mods));
    }

    /**
     * {@return une configuration, option par option, dans l'ordre des noms}
     *
     * @param config la configuration effective
     */
    public static List<String> configuration(AxionConfig config) {
        List<String> lines = new ArrayList<>();
        new TreeMap<>(config.values()).forEach((path, value) -> lines.add(path + " = " + value));
        config.issues().forEach(issue -> lines.add("# " + issue.path() + " : " + issue.message()));
        return lines;
    }

    private static List<String> errors(List<ErrorHistory.Entry> errors) {
        if (errors.isEmpty()) {
            return List.of("aucune erreur journalisée");
        }
        return errors.stream()
                .map(error -> error.time() + " " + error.code()
                        + error.modId().map(mod -> " [" + mod + "]").orElse("") + " " + error.message())
                .toList();
    }

    private static List<String> assets(AxionRuntime runtime) {
        List<String> lines = new ArrayList<>(AssetsReport.list(runtime.assets()));
        if (runtime.assets() != null) {
            runtime.assets().entries().stream()
                    .map(entry -> entry.path() + " : " + entry.state())
                    .sorted()
                    .forEach(lines::add);
        }
        return lines;
    }
}
