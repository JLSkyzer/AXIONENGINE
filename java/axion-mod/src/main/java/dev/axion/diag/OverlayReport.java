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
     * @param deformed ce que la déformation a coûté
     */
    public record Render(String backend, List<String> capabilities, int drawn, int withAsset, long triangles, int drawCalls,
            long textureBytes, long meshBytes, Deformed deformed) {}

    /**
     * La déformation de la dernière image (C-68).
     *
     * @param assemblies assemblies déformées dessinées
     * @param gpuBytes octets de leur champ sur le GPU
     * @param cpuVertices sommets déformés au CPU, sous le backend vanilla
     * @param cpuRefused sommets que le plafond du CPU a laissés non déformés
     */
    public record Deformed(int assemblies, long gpuBytes, long cpuVertices, long cpuRefused) {

        /** Rien de déformé. */
        public static final Deformed NONE = new Deformed(0, 0, 0, 0);
    }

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
     * @param texts la langue : celle du jeu du joueur (ADR-192 D11)
     */
    public static List<String> lines(Client client, Render render, QualityController quality, Health health,
            String metricsJson, ToLongFunction<String> limits, Texts texts) {
        Map<String, JsonObject> metrics = metrics(metricsJson);
        List<String> lines = new ArrayList<>();
        lines.add(texts.get("axion.diag.overlay.title"));
        lines.add(texts.get("axion.diag.overlay.fps", client.fps(), tps(client, texts)));
        lines.add(render.backend());
        degradations(lines, quality, health, texts);
        lines.add(texts.get("axion.diag.overlay.quality"));
        QualityCommands.state(quality, texts).forEach(line -> lines.add("  " + line));
        lines.add(texts.get("axion.diag.overlay.assemblies", client.assemblies(), client.asleep(),
                bodies(metrics, texts)));
        lines.add(texts.get("axion.diag.overlay.drawing", render.drawn(), render.withAsset(), render.triangles(),
                render.drawCalls() < 0 ? texts.get("axion.diag.overlay.draw_calls_unknown")
                        : texts.get("axion.diag.overlay.draw_calls", render.drawCalls())));
        JsonObject nativeMemory = metrics.get(PREFIX + "native_mem_bytes" + CONSUMED);
        lines.add(texts.get("axion.diag.overlay.memory",
                nativeMemory == null ? texts.get("axion.diag.overlay.memory_unknown")
                        : mebibytes(value(nativeMemory), texts),
                mebibytes(render.textureBytes(), texts), mebibytes(render.meshBytes(), texts)));
        lines.add(texts.get("axion.diag.overlay.deformation", render.deformed().assemblies(),
                mebibytes(render.deformed().gpuBytes(), texts))
                + (render.deformed().cpuVertices() + render.deformed().cpuRefused() == 0 ? ""
                        : texts.get("axion.diag.overlay.deformation_cpu", render.deformed().cpuVertices(),
                                render.deformed().cpuRefused())));
        budgets(lines, metrics, limits, texts);
        lines.addAll(render.capabilities());
        // Le signe de section ouvre un code de couleur dans la police de Minecraft.
        return lines.stream().map(line -> line.replace("\u00a7", "")).toList();
    }

    private static String tps(Client client, Texts texts) {
        if (client.tps().isEmpty()) {
            return texts.get("axion.diag.overlay.tps_unknown");
        }
        String value = String.format(Locale.ROOT, "%.1f", client.tps().getAsDouble());
        return texts.get(client.tpsEstimated() ? "axion.diag.overlay.tps_estimated" : "axion.diag.overlay.tps", value);
    }

    /** R-820 : une ligne lisible par dégradation active, avec sa cause. */
    private static void degradations(List<String> lines, QualityController quality, Health health, Texts texts) {
        List<String> active = new ArrayList<>();
        health.nativeFault().ifPresent(fault -> active.add(texts.get("axion.diag.overlay.native_fault", fault)));
        health.simulation()
                .ifPresent(level -> active.add(texts.get("axion.diag.overlay.simulation_degraded", level)));
        int depth = quality.renderDepth();
        if (depth > 0) {
            String cause = quality.lastRenderDegradation()
                    .map(change -> texts.get("axion.diag.overlay.cause", change.cause(texts)))
                    .orElse("");
            active.add(texts.get(depth == 1 ? "axion.diag.overlay.render_degraded_one"
                    : "axion.diag.overlay.render_degraded_many", depth, cause));
        }
        for (QualitySubsystem subsystem : QualitySubsystem.values()) {
            if (subsystem.delivered()) {
                quality.constraint(subsystem, texts).ifPresent(constraint -> active.add(texts.get(
                        "axion.diag.overlay.constraint", subsystem.token(), quality.level(subsystem).describe(),
                        constraint)));
            }
        }
        health.gpu().ifPresent(level -> active.add(texts.get("axion.diag.overlay.gpu", level)));
        health.disabledHooks().forEach(hook -> active.add(texts.get("axion.diag.overlay.hook", hook)));
        lines.add(texts.get(active.isEmpty() ? "axion.diag.overlay.no_degradation"
                : "axion.diag.overlay.degradations"));
        active.forEach(line -> lines.add("  " + line));
    }

    private static String bodies(Map<String, JsonObject> metrics, Texts texts) {
        JsonObject active = metrics.get(PREFIX + "max_active_bodies" + CONSUMED);
        if (active == null) {
            return texts.get("axion.diag.overlay.bodies_unknown");
        }
        JsonObject all = metrics.get("axion.entity.bodies");
        return all == null ? Long.toString(value(active))
                : texts.get("axion.diag.overlay.bodies_of", value(active), value(all));
    }

    /** Chaque budget consommé de l'export, sa limite et ses dépassements ; les autres, nommés sur une ligne. */
    private static void budgets(List<String> lines, Map<String, JsonObject> metrics, ToLongFunction<String> limits,
            Texts texts) {
        if (metrics.isEmpty()) {
            lines.add(texts.get("axion.diag.overlay.budgets_missing"));
            return;
        }
        lines.add(texts.get("axion.diag.overlay.budgets"));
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
            StringBuilder line = new StringBuilder(
                    texts.get("axion.diag.overlay.budget", budget, amount(value(metric), unit, texts)));
            if (limit > 0) {
                line.append(" / ").append(amount(limit, unit, texts));
            } else if (limit == 0) {
                line.append(texts.get("axion.diag.overlay.budget_no_limit"));
            }
            if (exceeded > 0) {
                line.append(texts.get("axion.diag.overlay.budget_overruns", exceeded));
            }
            lines.add(line.toString());
        });
        if (!unused.isEmpty()) {
            lines.add(texts.get("axion.diag.overlay.budgets_unused", String.join(", ", unused)));
        }
    }

    private static String amount(long value, String unit, Texts texts) {
        return switch (unit) {
            case "ns" -> String.format(Locale.ROOT, "%.2f ms", value / 1.0e6);
            case "bytes" -> mebibytes(value, texts);
            default -> Long.toString(value);
        };
    }

    private static String mebibytes(long bytes, Texts texts) {
        return texts.get("axion.diag.overlay.mebibytes",
                String.format(Locale.ROOT, "%.1f", bytes / (double) (1 << 20)));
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
