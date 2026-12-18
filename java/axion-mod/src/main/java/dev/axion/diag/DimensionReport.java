package dev.axion.diag;

import dev.axion.api.physics.DimensionEnvironment;
import dev.axion.api.physics.DimensionEnvironmentSetting;
import dev.axion.api.physics.DistanceScale;
import dev.axion.api.physics.DistanceScaleSetting;
import dev.axion.api.physics.DimensionSpeedCap;
import dev.axion.api.physics.SpeedLimit;
import dev.axion.bridge.SimClusters;
import dev.axion.physics.SpeedLimits;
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

    /**
     * Compose ce que {@code /axion info} dit de l'échelle des distances propre d'une assembly (A181) : celle qui
     * l'emporte, puis ce que chaque cause pose.
     *
     * @param causes le réglage de chaque cause, triées
     * @param inForce celui qui l'emporte, vide sans cause
     * @return les lignes
     */
    public static List<String> ownScale(Map<String, DistanceScale> causes, Optional<DistanceScale> inForce) {
        if (inForce.isEmpty()) {
            return List.of("  échelle propre : aucune, elle suit celle de sa dimension");
        }
        List<String> lines = new ArrayList<>();
        lines.add("  échelle propre : " + describe(inForce.get()) + " — remplace celle de sa dimension");
        new java.util.TreeMap<>(causes).forEach((cause, scale) -> lines.add("    " + cause + " : " + describe(scale)));
        return lines;
    }

    /**
     * Compose ce que {@code /axion dimension} dit du plafond de vitesse (ADR-211 D5, D8) : le plafond en vigueur, sa
     * source, et ce que chaque source en dit.
     *
     * @param effective le plafond en vigueur
     * @param layers ce que chaque source dit de cette dimension, en m/s
     * @return les lignes
     */
    public static List<String> speedCap(DimensionSpeedCap effective, Map<DistanceScaleSetting.Source, Double> layers) {
        List<String> lines = new ArrayList<>();
        lines.add("  plafond de vitesse : " + number(effective.metresPerSecond()) + " m/s — source : "
                + (effective.source() == DistanceScaleSetting.Source.NONE ? "défaut d'AXION" : name(effective.source())));
        for (DistanceScaleSetting.Source source : List.of(DistanceScaleSetting.Source.SERVER,
                DistanceScaleSetting.Source.API, DistanceScaleSetting.Source.CONTENT)) {
            Double said = layers.get(source);
            if (said != null) {
                lines.add("    " + name(source) + " : " + number(said) + " m/s"
                        + (source != effective.source() ? " (recouvert)" : ""));
            }
        }
        return lines;
    }

    /**
     * Compose ce que {@code /axion info} dit du chargement de la trajectoire d'une assembly (ADR-212 D8).
     *
     * @param report ce qu'elle a obtenu au dernier tick, {@code null} si elle n'y avait pas droit
     * @param applied les bornes appliquées au dernier tick, palier compris
     * @param level le palier de la dégradation de la simulation, 0 à 4
     * @return les lignes
     */
    public static List<String> trajectory(dev.axion.world.TrajectoryPlanner.Report report,
            dev.axion.world.TrajectoryPlanner.Limits applied, int level) {
        List<String> lines = new ArrayList<>();
        if (applied.off()) {
            lines.add("  trajectoire : chargement coupé par le serveur (world.trajectory.*)");
            return lines;
        }
        if (report == null) {
            lines.add("  trajectoire : pas de chargement (ni conducteur au siège driver, ni demande d'un mod)");
            return lines;
        }
        lines.add("  trajectoire : horizon " + number(applied.horizonSeconds()) + " s au palier " + level + ", "
                + report.held() + " colonne(s) tenue(s) dont " + report.ready() + " prête(s), " + report.voided()
                + " laissée(s) vide(s)");
        return lines;
    }

    /**
     * Compose ce que {@code /axion dimension} dit du terrain (ADR-212 D6, D8) : le terrain en vigueur, sa source, et ce
     * que chaque source en dit.
     *
     * @param effective le terrain en vigueur
     * @param layers ce que chaque source dit de cette dimension
     * @return les lignes
     */
    public static List<String> terrain(dev.axion.api.physics.DimensionTerrain effective,
            Map<DistanceScaleSetting.Source, dev.axion.api.physics.DimensionTerrain.Terrain> layers) {
        List<String> lines = new ArrayList<>();
        lines.add("  terrain : " + terrainName(effective.terrain()) + " — source : "
                + (effective.source() == DistanceScaleSetting.Source.NONE ? "défaut d'AXION" : name(effective.source())));
        for (DistanceScaleSetting.Source source : List.of(DistanceScaleSetting.Source.SERVER,
                DistanceScaleSetting.Source.API, DistanceScaleSetting.Source.CONTENT)) {
            dev.axion.api.physics.DimensionTerrain.Terrain said = layers.get(source);
            if (said != null) {
                lines.add("    " + name(source) + " : " + terrainName(said)
                        + (source != effective.source() ? " (recouvert)" : ""));
            }
        }
        return lines;
    }

    private static String terrainName(dev.axion.api.physics.DimensionTerrain.Terrain terrain) {
        return terrain == dev.axion.api.physics.DimensionTerrain.Terrain.NONE
                ? "aucun (sections non chargées vides)" : "normal";
    }

    /**
     * Compose ce que {@code /axion info} dit de la vitesse maximale d'une assembly (ADR-211 D1, D8).
     *
     * @param limit sa vitesse maximale effective, sa source et ses causes
     * @param category son type et son sous-type, ou {@code null}
     * @return les lignes
     */
    public static List<String> speed(SpeedLimit limit, SpeedLimits.Category category) {
        List<String> lines = new ArrayList<>();
        lines.add("  vitesse maximale : " + number(limit.metresPerSecond()) + " m/s — source : "
                + switch (limit.source()) {
                    case DEFAULT -> "défaut de R-180";
                    case DEFINITION -> "sa definition (physics.max_speed)";
                    case CONFIG_TYPE -> "fichier de surcharges, type « " + category.type() + " »";
                    case CONFIG_SUBTYPE -> "fichier de surcharges, sous-type « " + category.subtypeKey() + " »";
                    case API -> "API d'un mod";
                    case DIMENSION -> "plafond de sa dimension";
                });
        lines.add("    catégorie : " + (category == null ? "aucune" : category.toString()));
        limit.causes().forEach((cause, value) -> lines.add("    cause " + cause + " : " + number(value) + " m/s"));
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
        lines.add("  rafales : " + (said.gusts() == null ? "aucune" : gusts(said.gusts()) + " — source : "
                + name(effective.gusts())));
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
        if (environment.gusts() != null) {
            parts.add("rafales " + gusts(environment.gusts()));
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

    /**
     * Compose le rapport de {@code /axion env} (ADR-214 D3) : l'environnement en un point, puis chaque zone qui le couvre,
     * dans l'ordre où elle s'applique, avec son mod, son poids et ce qu'elle change : les causes et leurs origines.
     *
     * @param dimension la dimension, {@code <ns>:<chemin>}
     * @param environment son environnement résolu, zones comprises
     * @param x position x, en blocs du monde
     * @param y position y
     * @param z position z
     * @param tick le tick du serveur
     * @return les lignes
     */
    public static List<String> environmentAt(String dimension, dev.axion.physics.EnvironmentTable.Resolved environment,
            double x, double y, double z, long tick) {
        List<String> lines = new ArrayList<>();
        dev.axion.api.physics.EnvironmentSample sample = environment.sample(x, y, z, tick);
        lines.add("AXION : environnement de " + dimension + " en " + vector(new DimensionEnvironment.Vector(x, y, z)));
        lines.add("  vent : " + vector(sample.wind()) + " m/s, gravité : " + vector(sample.gravity()) + " m/s²");
        lines.add("  air : " + String.format(Locale.ROOT, "%.4f", sample.airDensity()) + " kg/m³, "
                + number(sample.airTemperature()) + " K ; pluie " + number(sample.rain()) + ", mouillé "
                + number(sample.wet()) + ", adhérence " + number(sample.grip()));
        int covering = 0;
        for (dev.axion.api.physics.EnvironmentZone zone : environment.zones()) {
            double weight = zone.weight(x, y, z);
            if (weight <= 0) {
                continue;
            }
            covering++;
            List<String> effects = new ArrayList<>();
            if (zone.wind() != null) {
                effects.add("vent " + effect(zone.wind().operation()) + " " + vector(zone.wind().value()));
            }
            if (zone.gravity() != null) {
                effects.add("gravité " + effect(zone.gravity().operation()) + " " + vector(zone.gravity().value()));
            }
            if (zone.airDensity() != null) {
                effects.add("densité " + effect(zone.airDensity().operation()) + " " + number(zone.airDensity().value()));
            }
            if (zone.airTemperature() != null) {
                effects.add("température " + effect(zone.airTemperature().operation()) + " "
                        + number(zone.airTemperature().value()));
            }
            if (zone.grip() != null) {
                effects.add("adhérence " + effect(zone.grip().operation()) + " " + number(zone.grip().value()));
            }
            if (zone.gusts() != null) {
                effects.add("rafales " + gusts(zone.gusts()));
            }
            if (zone.rain() != null) {
                effects.add("pluie " + number(zone.rain()));
            }
            if (zone.wet() != null) {
                effects.add("mouillé " + number(zone.wet()));
            }
            lines.add("    zone " + zone.id() + " (mod " + zone.mod() + ", priorité " + zone.priority() + ", poids "
                    + String.format(Locale.ROOT, "%.2f", weight) + ") : "
                    + (effects.isEmpty() ? "rien" : String.join(", ", effects)));
        }
        lines.add("  zones qui couvrent ce point : " + covering + " sur " + environment.zones().size());
        return lines;
    }

    private static String effect(dev.axion.api.physics.EnvironmentZone.Operation operation) {
        return switch (operation) {
            case REPLACE -> "=";
            case ADD -> "+";
            case MULTIPLY -> "×";
        };
    }

    private static String gusts(DimensionEnvironment.Gusts gusts) {
        return "jusqu'à " + number(gusts.amplitude()) + " m/s, pas de " + number(gusts.length()) + " blocs et "
                + number(gusts.period()) + " s, part verticale " + number(gusts.vertical()) + ", graine "
                + Integer.toUnsignedString(gusts.seed());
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
