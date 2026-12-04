package dev.axion.diag;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.quality.QualityCommands;
import dev.axion.quality.QualityController;
import dev.axion.quality.QualitySubsystem;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.ToLongFunction;

/**
 * Ce que l'overlay de diagnostic écrit (C-73, fiche 5.60, ADR-192 D8) : l'image et le serveur, le backend, chaque
 * dégradation active avec sa cause en une ligne (R-820), la qualité, les corps, le dessin, la mémoire, les budgets de
 * l'export des métriques et, en dernier, les capacités du backend. Logique pure.
 */
public final class OverlayReport {

    private static final String PREFIX = "axion.budget.";
    private static final String CONSUMED = ".consumed";

    private OverlayReport() {}

    /**
     * Ce que le client compte.
     *
     * @param fps images par seconde
     * @param tps ticks du serveur par seconde, ou vide sans relevé
     * @param tpsEstimated vrai si le serveur est distant et son TPS estimé
     * @param assemblies assemblies que ce client connaît
     * @param asleep celles que la physique a endormies
     */
    public record Client(int fps, OptionalDouble tps, boolean tpsEstimated, int assemblies, int asleep) {}

    /**
     * Ce que la dernière image a dessiné.
     *
     * @param backend le backend et la raison de son choix, tels que {@code /axion status} les dit
     * @param capabilities ses capacités nommées par état
     * @param drawn assemblies dessinées
     * @param withAsset celles dont l'asset était prêt
     * @param triangles leurs triangles
     * @param drawCalls appels de dessin du backend natif, ou -1 sous un autre
     * @param textureBytes octets des textures d'AXION sur le GPU
     * @param meshBytes octets de ses maillages
     */
    public record Render(String backend, List<String> capabilities, int drawn, int withAsset, long triangles, int drawCalls,
            long textureBytes, long meshBytes) {}

    /**
     * Ce qui ne va pas, hors de la qualité du rendu.
     *
     * @param nativeFault la faute du contexte natif
     * @param disabledHooks les hooks désactivés (E-1010)
     * @param simulation le palier de la simulation hors du nominal, avec sa cause
     * @param gpu le palier du budget GPU hors du nominal, avec sa cause
     */
    public record Health(Optional<String> nativeFault, List<String> disabledHooks, Optional<String> simulation,
            Optional<String> gpu) {}

    /**
     * {@return les lignes de l'overlay, dans l'ordre d'affichage}
     *
     * @param client ce que le client compte
     * @param render la dernière image
     * @param quality le gouverneur ; fil de rendu
     * @param health les fautes et les paliers
     * @param metricsJson l'export des métriques (R-502), ou {@code null}
     * @param limits la valeur d'une option de budget, ou -1 si elle n'existe pas
     */
    public static List<String> lines(Client client, Render render, QualityController quality, Health health,
            String metricsJson, ToLongFunction<String> limits) {
        Map<String, JsonObject> metrics = metrics(metricsJson);
        List<String> lines = new ArrayList<>();
        lines.add("AXION ENGINE — diagnostic");
        lines.add("FPS " + client.fps() + " — " + tps(client));
        lines.add(render.backend());
        degradations(lines, quality, health);
        lines.add("qualité :");
        QualityCommands.report(quality).stream()
                .filter(line -> !line.startsWith("pas encore livrés") && !line.startsWith("  dernier"))
                .forEach(line -> lines.add("  " + line));
        lines.add("assemblies : " + client.assemblies() + " connues du client, dont " + client.asleep()
                + " endormies ; corps actifs : " + bodies(metrics));
        lines.add("dessin : " + render.drawn() + " assemblies (" + render.withAsset() + " avec leur asset), "
                + render.triangles() + " triangles, "
                + (render.drawCalls() < 0 ? "appels de dessin inconnus sous ce backend"
                        : render.drawCalls() + " appels de dessin"));
        JsonObject nativeMemory = metrics.get(PREFIX + "native_mem_bytes" + CONSUMED);
        lines.add("mémoire : native " + (nativeMemory == null ? "inconnue" : mebibytes(value(nativeMemory)))
                + " ; GPU : textures " + mebibytes(render.textureBytes()) + ", maillages "
                + mebibytes(render.meshBytes()));
        lines.add("déformation (assemblies déformées, mémoire) : avec la M6");
        budgets(lines, metrics, limits);
        lines.addAll(render.capabilities());
        // Le signe de section ouvre un code de couleur dans la police de Minecraft.
        return lines.stream().map(line -> line.replace("\u00a7", "")).toList();
    }

    private static String tps(Client client) {
        if (client.tps().isEmpty()) {
            return "TPS inconnu";
        }
        String value = String.format(Locale.ROOT, "%.1f", client.tps().getAsDouble());
        return client.tpsEstimated() ? "TPS ~" + value + " (estimé)" : "TPS " + value;
    }

    /** R-820 : une ligne lisible par dégradation active, avec sa cause. */
    private static void degradations(List<String> lines, QualityController quality, Health health) {
        List<String> active = new ArrayList<>();
        health.nativeFault().ifPresent(fault -> active.add("contexte natif en faute : " + fault));
        health.simulation().ifPresent(level -> active.add("simulation dégradée : " + level));
        int depth = quality.renderDepth();
        if (depth > 0) {
            active.add("rendu dégradé, " + depth + (depth == 1 ? " cran" : " crans")
                    + quality.lastRenderDegradation().map(change -> " : " + change.cause()).orElse(""));
        }
        for (QualitySubsystem subsystem : QualitySubsystem.values()) {
            if (subsystem.delivered()) {
                quality.constraint(subsystem).ifPresent(constraint -> active.add("qualité " + subsystem.token() + " : "
                        + quality.level(subsystem).describe() + " — " + constraint));
            }
        }
        health.gpu().ifPresent(level -> active.add("mémoire GPU : " + level));
        health.disabledHooks().forEach(hook -> active.add("hook désactivé (E-1010) : " + hook));
        lines.add(active.isEmpty() ? "dégradations actives : aucune" : "dégradations actives :");
        active.forEach(line -> lines.add("  " + line));
    }

    private static String bodies(Map<String, JsonObject> metrics) {
        JsonObject active = metrics.get(PREFIX + "max_active_bodies" + CONSUMED);
        if (active == null) {
            return "inconnus";
        }
        JsonObject all = metrics.get("axion.entity.bodies");
        return value(active) + (all == null ? "" : " sur " + value(all));
    }

    /** Chaque budget consommé de l'export, sa limite et ses dépassements ; les autres, nommés sur une ligne. */
    private static void budgets(List<String> lines, Map<String, JsonObject> metrics, ToLongFunction<String> limits) {
        if (metrics.isEmpty()) {
            lines.add("budgets : export natif absent");
            return;
        }
        lines.add("budgets (consommé / limite) :");
        List<String> unused = new ArrayList<>();
        metrics.forEach((name, metric) -> {
            if (!name.startsWith(PREFIX) || !name.endsWith(CONSUMED)) {
                return;
            }
            String budget = name.substring(PREFIX.length(), name.length() - CONSUMED.length());
            JsonObject overruns = metrics.get(PREFIX + budget + ".overruns");
            long exceeded = overruns == null ? 0 : value(overruns);
            if (value(metric) == 0 && exceeded == 0) {
                unused.add(budget);
                return;
            }
            long limit = limits.applyAsLong(budget.indexOf('.') < 0 ? "budgets." + budget : budget);
            String unit = metric.has("unit") ? metric.get("unit").getAsString() : "";
            StringBuilder line = new StringBuilder("  ").append(budget).append(" : ")
                    .append(amount(value(metric), unit));
            if (limit > 0) {
                line.append(" / ").append(amount(limit, unit));
            } else if (limit == 0) {
                line.append(", sans limite");
            }
            if (exceeded > 0) {
                line.append(", ").append(exceeded).append(" dépassement(s)");
            }
            lines.add(line.toString());
        });
        if (!unused.isEmpty()) {
            lines.add("budgets sans consommation : " + String.join(", ", unused));
        }
    }

    private static String amount(long value, String unit) {
        return switch (unit) {
            case "ns" -> String.format(Locale.ROOT, "%.2f ms", value / 1.0e6);
            case "bytes" -> mebibytes(value);
            default -> Long.toString(value);
        };
    }

    private static String mebibytes(long bytes) {
        return String.format(Locale.ROOT, "%.1f Mio", bytes / (double) (1 << 20));
    }

    private static long value(JsonObject metric) {
        return metric.get("value").getAsLong();
    }

    /** {@return les métriques de l'export par nom, dans son ordre ; vide s'il manque ou ne se lit pas} */
    private static Map<String, JsonObject> metrics(String json) {
        Map<String, JsonObject> byName = new LinkedHashMap<>();
        if (json == null) {
            return byName;
        }
        try {
            for (JsonElement element : JsonParser.parseString(json).getAsJsonObject().getAsJsonArray("metrics")) {
                JsonObject metric = element.getAsJsonObject();
                byName.put(metric.get("name").getAsString(), metric);
            }
        } catch (RuntimeException unreadable) {
            byName.clear();
        }
        return byName;
    }
}
