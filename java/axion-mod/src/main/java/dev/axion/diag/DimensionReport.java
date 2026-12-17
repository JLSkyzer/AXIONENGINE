package dev.axion.diag;

import dev.axion.api.physics.DimensionEnvironment;
import dev.axion.api.physics.DimensionEnvironmentSetting;
import dev.axion.api.physics.DistanceScale;
import dev.axion.api.physics.DistanceScaleSetting;
import dev.axion.bridge.SimClusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Les rapports de {@code /axion dimension} et de {@code /axion info} (C-71, ADR-207 D6) : l'échelle des distances d'une
 * dimension et ce que chacune de ses trois sources en dit, ses grappes de simulation, et pour une assembly sa grappe
 * et l'échelle effective de son ensemble. Composés hors de toute API de plateforme : des lignes, vérifiables sans
 * démarrer le jeu.
 */
public final class DimensionReport {

    /** Le nombre maximal de grappes qu'une commande détaille dans le chat. */
    static final int MAX_CLUSTERS = 32;

    private DimensionReport() {
        throw new AssertionError("classe utilitaire, non instanciable");
    }

    /**
     * Compose le rapport d'une dimension.
     *
     * @param dimension la dimension, {@code <ns>:<chemin>}
     * @param effective le réglage en vigueur, et la source qui l'emporte
     * @param layers ce que chaque source dit de cette dimension, même ce qu'une plus forte recouvre
     * @param clusters les grappes de simulation de la dimension
     * @return les lignes du rapport
     */
    public static List<String> lines(String dimension, DistanceScaleSetting effective,
            Map<DistanceScaleSetting.Source, DistanceScale> layers, SimClusters clusters) {
        List<String> lines = new ArrayList<>();
        lines.add("AXION : dimension " + dimension);
        if (effective.scale().isNone()) {
            lines.add("  échelle des distances : aucune, 1 bloc = 1 mètre partout");
        } else {
            lines.add("  échelle des distances : " + describe(effective.scale()) + " — source : "
                    + name(effective.source()));
        }
        for (DistanceScaleSetting.Source source : List.of(DistanceScaleSetting.Source.SERVER,
                DistanceScaleSetting.Source.API, DistanceScaleSetting.Source.CONTENT)) {
            DistanceScale said = layers.get(source);
            if (said == null) {
                continue;
            }
            String shadowed = !said.isNone() && source != effective.source() ? " (recouverte)" : "";
            lines.add("    " + name(source) + " : " + (said.isNone() ? "rien" : describe(said)) + shadowed);
        }
        lines.add("  grappes de simulation : " + clusters.clusters().size() + ", assemblies : "
                + clusters.members().size());
        List<SimClusters.Cluster> list = clusters.clusters();
        for (int rank = 0; rank < list.size() && rank < MAX_CLUSTERS; rank++) {
            lines.add("    " + cluster(list.get(rank)));
        }
        if (list.size() > MAX_CLUSTERS) {
            lines.add("    … " + (list.size() - MAX_CLUSTERS) + " de plus");
        }
        return lines;
    }

    /**
     * Compose le rapport d'une assembly.
     *
     * @param definition l'identifiant de sa definition
     * @param dimension sa dimension, {@code <ns>:<chemin>}
     * @param scale l'échelle effective de son ensemble au dernier tick
     * @param setting le réglage de sa dimension
     * @param cluster sa grappe de simulation, si le natif la connaît
     * @return les lignes du rapport
     */
    public static List<String> info(String definition, String dimension, double scale, DistanceScaleSetting setting,
            Optional<SimClusters.Cluster> cluster) {
        List<String> lines = new ArrayList<>();
        lines.add("AXION : assembly " + definition + " dans " + dimension);
        lines.add("  échelle effective de son ensemble : " + number(scale)
                + (setting.scale().isNone() ? " (sa dimension n'en a pas)"
                        : " sur " + number(setting.scale().scale()) + " (fondu de " + number(setting.scale().near())
                                + " à " + number(setting.scale().far()) + " blocs de tout collider)"));
        lines.add("  grappe : " + cluster.map(DimensionReport::cluster).orElse("inconnue du natif"));
        return lines;
    }

    private static String cluster(SimClusters.Cluster cluster) {
        return "grappe " + cluster.cluster() + " : origine (" + number(cluster.originX()) + ", "
                + number(cluster.originY()) + ", " + number(cluster.originZ()) + "), " + cluster.bodies()
                + " corps, étendue " + number(cluster.reach()) + " blocs, pas du f32 au pire "
                + String.format(Locale.ROOT, "%.2e", cluster.worstStep()) + " bloc";
    }

    /**
     * Compose les lignes de l'environnement d'une dimension (ADR-214 D1) : chaque champ en vigueur avec sa source, puis
     * ce que dit chaque source, même ce qu'une plus forte recouvre.
     *
     * @param effective l'environnement en vigueur, champ par champ, et la source de chacun
     * @param layers ce que chaque source dit de cette dimension
     * @param defaultGravity {@code physics.gravity}, en m/s² : la gravité que personne ne règle
     * @return les lignes
     */
    public static List<String> environment(DimensionEnvironmentSetting effective,
            Map<DistanceScaleSetting.Source, DimensionEnvironment> layers, double defaultGravity) {
        List<String> lines = new ArrayList<>();
        DimensionEnvironment said = effective.environment();
        String gravity = said.gravity() == null
                ? vector(new DimensionEnvironment.Vector(0, defaultGravity, 0)) + " m/s² — physics.gravity"
                : vector(said.gravity()) + " m/s² — source : " + name(effective.gravity());
        lines.add("  gravité : " + gravity);
        lines.add("  vent : " + (said.wind() == null ? "aucun" : vector(said.wind()) + " m/s — source : "
                + name(effective.wind())));
        lines.add("  air : " + (said.air() == null ? "standard, " + number(DimensionEnvironment.Air.STANDARD_DENSITY)
                + " kg/m³ à toute altitude" : air(said.air()) + " — source : " + name(effective.air())));
        for (DistanceScaleSetting.Source source : List.of(DistanceScaleSetting.Source.SERVER,
                DistanceScaleSetting.Source.API, DistanceScaleSetting.Source.CONTENT)) {
            DimensionEnvironment layer = layers.get(source);
            if (layer != null) {
                lines.add("    " + name(source) + " : " + describe(layer));
            }
        }
        return lines;
    }

    /**
     * {@return ce que dit un environnement, champ par champ, en une ligne}
     *
     * @param environment l'environnement
     */
    public static String describe(DimensionEnvironment environment) {
        List<String> parts = new ArrayList<>();
        if (environment.gravity() != null) {
            parts.add("gravité " + vector(environment.gravity()) + " m/s²");
        }
        if (environment.wind() != null) {
            parts.add("vent " + vector(environment.wind()) + " m/s");
        }
        if (environment.air() != null) {
            parts.add("air " + air(environment.air()));
        }
        return parts.isEmpty() ? "rien" : String.join(", ", parts);
    }

    private static String vector(DimensionEnvironment.Vector vector) {
        return "(" + number(vector.x()) + ", " + number(vector.y()) + ", " + number(vector.z()) + ")";
    }

    private static String air(DimensionEnvironment.Air air) {
        return number(air.density()) + " kg/m³ à y = " + number(air.referenceY()) + ", hauteur d'échelle "
                + number(air.scaleHeight()) + " blocs, " + number(air.temperature()) + " K";
    }

    private static String describe(DistanceScale scale) {
        return number(scale.scale()) + ", axes " + (scale.axes() == DistanceScale.Axes.ALL ? "tous" : "horizontaux")
                + ", fondu de " + number(scale.near()) + " à " + number(scale.far()) + " blocs";
    }

    private static String name(DistanceScaleSetting.Source source) {
        return switch (source) {
            case SERVER -> "fichier de surcharges du serveur";
            case API -> "API d'un mod";
            case CONTENT -> "contenu enregistré par un mod";
            case NONE -> "aucune";
        };
    }

    private static String number(double value) {
        return value == Math.rint(value) && Math.abs(value) < 1e15
                ? String.format(Locale.ROOT, "%.0f", value)
                : String.format(Locale.ROOT, "%.2f", value);
    }
}
