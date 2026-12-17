package dev.axion.physics;

import dev.axion.api.physics.DimensionEnvironment;
import dev.axion.api.physics.DimensionEnvironment.Air;
import dev.axion.api.physics.DimensionEnvironment.Gusts;
import dev.axion.api.physics.DimensionEnvironment.Vector;
import dev.axion.api.physics.DimensionEnvironmentSetting;
import dev.axion.api.physics.DistanceScaleSetting.Source;
import dev.axion.world.DimensionId;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * L'environnement de chaque dimension, de ses trois sources (ADR-214 D1, CAP-83), et ce que le natif en a reçu.
 *
 * <p>Les sources sont celles de l'échelle des distances ({@link DistanceScaleTable}), dans le même ordre : le fichier
 * de surcharges du serveur, puis l'API d'un mod, puis le contenu qu'un mod enregistre. Elles se composent <b>champ par
 * champ</b> : le serveur peut régler le vent d'une dimension dont un mod déclare l'air. Le natif garde l'environnement
 * de chaque dimension d'un tick à l'autre : {@link #encodeChanges} n'écrit un {@code SET_DIMENSION_ENV} que pour ce
 * qui a changé, et {@link #markChanged} fait tout renvoyer — une session native neuve n'a rien reçu.
 *
 * <p>Thread : les mêmes que les autres tables du runtime ; les méthodes sont synchronisées par prudence.
 */
public final class EnvironmentTable {

    /** Les sources, de la plus forte à la plus faible. */
    private static final Source[] BY_PRIORITY = {Source.SERVER, Source.API, Source.CONTENT};

    private final Map<String, EnumMap<Source, DimensionEnvironment>> layers = new TreeMap<>();
    /** Ce que le natif a reçu de chaque dimension : l'environnement résolu, gravité par défaut comprise. */
    private final Map<String, Resolved> sent = new TreeMap<>();
    private long version;

    /**
     * L'environnement d'une dimension tel que la physique l'emploie, chaque champ résolu.
     *
     * @param gravity la gravité, en m/s²
     * @param wind le vent, en m/s
     * @param air l'air déclaré, ou {@code null} : l'air standard à toute altitude
     * @param gusts les rafales (ADR-214 D2), ou {@code null} : aucune
     * @param zones les zones d'environnement des mods (ADR-214 D3), dans l'ordre où elles s'appliquent
     */
    public record Resolved(Vector gravity, Vector wind, Air air, Gusts gusts,
            java.util.List<dev.axion.api.physics.EnvironmentZone> zones) {

        /** La durée d'un tick du serveur, en secondes : l'horloge des rafales (ADR-214 D2). */
        public static final double TICK_SECONDS = 1.0 / 20.0;

        /**
         * Valide.
         *
         * @param gravity la gravité
         * @param wind le vent
         * @param air l'air, ou {@code null}
         * @param gusts les rafales, ou {@code null}
         * @param zones les zones, dans leur ordre
         */
        public Resolved {
            Objects.requireNonNull(gravity, "gravity");
            Objects.requireNonNull(wind, "wind");
            zones = java.util.List.copyOf(zones);
        }

        /**
         * Un environnement sans zone.
         *
         * @param gravity la gravité
         * @param wind le vent
         * @param air l'air, ou {@code null}
         * @param gusts les rafales, ou {@code null}
         */
        public Resolved(Vector gravity, Vector wind, Air air, Gusts gusts) {
            this(gravity, wind, air, gusts, java.util.List.of());
        }

        /**
         * {@return cet environnement, ces zones par-dessus}
         *
         * @param value les zones, dans leur ordre
         */
        public Resolved withZones(java.util.List<dev.axion.api.physics.EnvironmentZone> value) {
            return new Resolved(gravity, wind, air, gusts, value);
        }

        /**
         * {@return l'environnement en un point à un tick du serveur, rafales et zones comprises (ADR-214 D1 à D3)} Le
         * calcul du natif, en {@code double} ; la pluie et le mouillé sont le plus fort que les zones donnent, pondéré.
         *
         * @param x position x, en blocs du monde
         * @param y position y
         * @param z position z
         * @param tick le tick du serveur ; négatif, les rafales n'y comptent pas
         */
        public dev.axion.api.physics.EnvironmentSample sample(double x, double y, double z, long tick) {
            double time = tick * TICK_SECONDS;
            Vector base = wind;
            Vector gust = gusts == null || tick < 0 ? Vector.ZERO : gusts.sample(x, y, z, time);
            Vector g = gravity;
            double density = airDensityAt(y);
            double temperature = airTemperature();
            double grip = 1;
            double rain = 0;
            double wet = 0;
            for (dev.axion.api.physics.EnvironmentZone zone : zones) {
                double w = zone.weight(x, y, z);
                if (w <= 0) {
                    continue;
                }
                if (zone.wind() != null) {
                    base = apply(zone.wind(), base, w);
                }
                if (zone.gusts() != null && tick >= 0) {
                    Vector z2 = zone.gusts().sample(x, y, z, time);
                    gust = new Vector(gust.x() + (z2.x() - gust.x()) * w, gust.y() + (z2.y() - gust.y()) * w,
                            gust.z() + (z2.z() - gust.z()) * w);
                }
                if (zone.gravity() != null) {
                    g = apply(zone.gravity(), g, w);
                }
                if (zone.airDensity() != null) {
                    density = Math.max(0, dev.axion.api.physics.EnvironmentZone.apply(zone.airDensity().operation(),
                            density, zone.airDensity().value(), w));
                }
                if (zone.airTemperature() != null) {
                    temperature = dev.axion.api.physics.EnvironmentZone.apply(zone.airTemperature().operation(),
                            temperature, zone.airTemperature().value(), w);
                }
                if (zone.grip() != null) {
                    grip = Math.max(0, Math.min(dev.axion.api.physics.EnvironmentZone.MAX_GRIP,
                            dev.axion.api.physics.EnvironmentZone.apply(zone.grip().operation(), grip,
                                    zone.grip().value(), w)));
                }
                if (zone.rain() != null) {
                    rain = Math.max(rain, zone.rain() * w);
                }
                if (zone.wet() != null) {
                    wet = Math.max(wet, zone.wet() * w);
                }
            }
            Vector total = new Vector(base.x() + gust.x(), base.y() + gust.y(), base.z() + gust.z());
            return new dev.axion.api.physics.EnvironmentSample(x, y, z, total, g, density, temperature, rain, wet, grip);
        }

        private static Vector apply(dev.axion.api.physics.EnvironmentZone.VectorEffect effect, Vector value,
                double weight) {
            dev.axion.api.physics.EnvironmentZone.Operation op = effect.operation();
            Vector zone = effect.value();
            return new Vector(dev.axion.api.physics.EnvironmentZone.apply(op, value.x(), zone.x(), weight),
                    dev.axion.api.physics.EnvironmentZone.apply(op, value.y(), zone.y(), weight),
                    dev.axion.api.physics.EnvironmentZone.apply(op, value.z(), zone.z(), weight));
        }

        /**
         * Un environnement sans rafales.
         *
         * @param gravity la gravité
         * @param wind le vent
         * @param air l'air, ou {@code null}
         */
        public Resolved(Vector gravity, Vector wind, Air air) {
            this(gravity, wind, air, null);
        }

        /**
         * {@return le vent en un point à un tick du serveur, rafale comprise, en m/s}
         *
         * @param x position x, en blocs du monde
         * @param y position y
         * @param z position z
         * @param tick le tick du serveur
         */
        public Vector windAt(double x, double y, double z, long tick) {
            if (!zones.isEmpty()) {
                return sample(x, y, z, tick).wind();
            }
            if (gusts == null || tick < 0) {
                return wind;
            }
            Vector gust = gusts.sample(x, y, z, tick * TICK_SECONDS);
            return new Vector(wind.x() + gust.x(), wind.y() + gust.y(), wind.z() + gust.z());
        }

        /**
         * {@return l'environnement résolu d'une dimension où personne ne dit rien}
         *
         * @param defaultGravity {@code physics.gravity}, en m/s², sur l'axe y
         */
        public static Resolved standard(double defaultGravity) {
            return new Resolved(new Vector(0, defaultGravity, 0), Vector.ZERO, null);
        }

        /** {@return la masse volumique de l'air à une altitude, en kg/m³} @param y l'altitude, en blocs du monde */
        public double airDensityAt(double y) {
            return air == null ? Air.STANDARD_DENSITY : air.densityAt(y);
        }

        /** {@return la température de l'air, en K : celle de l'air déclaré, sinon 288,15 K} */
        public double airTemperature() {
            return air == null ? Air.DEFAULT_TEMPERATURE : air.temperature();
        }

        /**
         * Ajoute la commande qui règle ce monde au natif.
         *
         * @param stream les commandes
         * @param nativeDimension la clé de la dimension pour le natif
         * @return {@code stream}
         */
        public SimCommandStream encode(SimCommandStream stream, long nativeDimension) {
            float[] g = {(float) gravity.x(), (float) gravity.y(), (float) gravity.z()};
            float[] w = {(float) wind.x(), (float) wind.y(), (float) wind.z()};
            float[] a = air == null ? null : new float[] {(float) air.density(), (float) air.referenceY(),
                (float) air.scaleHeight(), (float) air.temperature()};
            float[] r = gusts == null ? null : new float[] {(float) gusts.amplitude(), (float) gusts.length(),
                (float) gusts.period(), (float) gusts.vertical()};
            return stream.setDimensionEnv(nativeDimension, g, w, a, r, gusts == null ? 0 : gusts.seed());
        }
    }

    /**
     * Remplace tout ce qu'une source dit, par dimension {@code <ns>:<chemin>} : le fichier de surcharges relu, le contenu
     * rechargé.
     *
     * @param source la source, {@link Source#SERVER} ou {@link Source#CONTENT}
     * @param environments ce qu'elle dit désormais
     */
    public synchronized void replace(Source source, Map<String, DimensionEnvironment> environments) {
        Objects.requireNonNull(source, "source");
        if (source == Source.NONE) {
            throw new IllegalArgumentException("source : NONE ne dit rien");
        }
        boolean changed = false;
        for (Map.Entry<String, EnumMap<Source, DimensionEnvironment>> entry : layers.entrySet()) {
            changed |= !environments.containsKey(entry.getKey()) && entry.getValue().remove(source) != null;
        }
        for (Map.Entry<String, DimensionEnvironment> entry : environments.entrySet()) {
            if (entry.getValue().isNone()) {
                EnumMap<Source, DimensionEnvironment> layer = layers.get(entry.getKey());
                changed |= layer != null && layer.remove(source) != null;
                continue;
            }
            DimensionEnvironment previous = layers.computeIfAbsent(entry.getKey(), id -> new EnumMap<>(Source.class))
                    .put(source, entry.getValue());
            changed |= !entry.getValue().equals(previous);
        }
        layers.values().removeIf(EnumMap::isEmpty);
        if (changed) {
            version++;
        }
    }

    /**
     * Règle une dimension au nom d'un mod : la source « API ». {@link DimensionEnvironment#NONE} retire ce que l'API
     * avait posé.
     *
     * @param dimension la dimension, {@code <ns>:<chemin>}
     * @param environment le réglage
     */
    public synchronized void setApi(String dimension, DimensionEnvironment environment) {
        Objects.requireNonNull(dimension, "dimension");
        Objects.requireNonNull(environment, "environment");
        EnumMap<Source, DimensionEnvironment> layer = layers.computeIfAbsent(dimension, id -> new EnumMap<>(Source.class));
        DimensionEnvironment previous = environment.isNone() ? layer.remove(Source.API)
                : layer.put(Source.API, environment);
        if (layer.isEmpty()) {
            layers.remove(dimension);
        }
        if (environment.isNone() ? previous != null : !environment.equals(previous)) {
            version++;
        }
    }

    /**
     * {@return l'environnement en vigueur dans une dimension, champ par champ, et la source de chacun}
     *
     * @param dimension la dimension, {@code <ns>:<chemin>}
     */
    public synchronized DimensionEnvironmentSetting setting(String dimension) {
        EnumMap<Source, DimensionEnvironment> layer = layers.get(dimension);
        if (layer == null) {
            return DimensionEnvironmentSetting.NONE;
        }
        Vector gravity = null;
        Vector wind = null;
        Air air = null;
        Gusts gusts = null;
        Source gravitySource = Source.NONE;
        Source windSource = Source.NONE;
        Source airSource = Source.NONE;
        Source gustsSource = Source.NONE;
        for (Source source : BY_PRIORITY) {
            DimensionEnvironment said = layer.get(source);
            if (said == null) {
                continue;
            }
            if (gravity == null && said.gravity() != null) {
                gravity = said.gravity();
                gravitySource = source;
            }
            if (wind == null && said.wind() != null) {
                wind = said.wind();
                windSource = source;
            }
            if (air == null && said.air() != null) {
                air = said.air();
                airSource = source;
            }
            if (gusts == null && said.gusts() != null) {
                gusts = said.gusts();
                gustsSource = source;
            }
        }
        return new DimensionEnvironmentSetting(new DimensionEnvironment(gravity, wind, air, gusts), gravitySource,
                windSource, airSource, gustsSource);
    }

    /**
     * {@return l'environnement résolu d'une dimension : ce que disent ses sources, le reste par défaut}
     *
     * @param dimension la dimension, {@code <ns>:<chemin>}
     * @param defaultGravity {@code physics.gravity}, en m/s², sur l'axe y
     */
    public synchronized Resolved resolved(String dimension, double defaultGravity) {
        DimensionEnvironment said = setting(dimension).environment();
        Resolved standard = Resolved.standard(defaultGravity);
        return new Resolved(said.gravity() != null ? said.gravity() : standard.gravity(),
                said.wind() != null ? said.wind() : standard.wind(), said.air(), said.gusts());
    }

    /**
     * {@return ce que chaque source dit d'une dimension, de la plus forte à la plus faible} Pour {@code /axion dimension}.
     *
     * @param dimension la dimension, {@code <ns>:<chemin>}
     */
    public synchronized Map<Source, DimensionEnvironment> layersOf(String dimension) {
        Map<Source, DimensionEnvironment> out = new EnumMap<>(Source.class);
        EnumMap<Source, DimensionEnvironment> layer = layers.get(dimension);
        if (layer != null) {
            for (Source source : BY_PRIORITY) {
                if (layer.containsKey(source)) {
                    out.put(source, layer.get(source));
                }
            }
        }
        return out;
    }

    /** {@return un numéro qui change chaque fois qu'une source change ce qu'elle dit} */
    public synchronized long version() {
        return version;
    }

    /**
     * {@return vrai si le natif n'a pas reçu l'environnement en vigueur d'une dimension : le cycle ne peut pas se
     * sauter}
     *
     * @param defaultGravity {@code physics.gravity}, en m/s²
     */
    public synchronized boolean pending(double defaultGravity) {
        return !changes(defaultGravity).isEmpty();
    }

    /** Une session native neuve n'a rien reçu : tout se renvoie au prochain tick. */
    public synchronized void markChanged() {
        sent.clear();
    }

    /**
     * Écrit, pour chaque dimension dont l'environnement résolu n'est plus celui que le natif a reçu, un
     * {@code SET_DIMENSION_ENV} ; un environnement retiré part une fois avec les valeurs par défaut, puis s'oublie.
     *
     * @param stream les commandes du tick
     * @param defaultGravity {@code physics.gravity}, en m/s²
     */
    public synchronized void encodeChanges(SimCommandStream stream, double defaultGravity) {
        for (Map.Entry<String, Resolved> change : changes(defaultGravity).entrySet()) {
            change.getValue().encode(stream, DimensionId.of(change.getKey()));
            if (layers.containsKey(change.getKey())) {
                sent.put(change.getKey(), change.getValue());
            } else {
                sent.remove(change.getKey());
            }
        }
    }

    /**
     * Écrit, pour chaque dimension dont l'environnement résolu porte des rafales, un {@code SET_ENV_CLOCK} au tick du
     * serveur (ADR-214 D2) : le natif recale leur horloge à chaque tick, et un monde prédit fera de même au tick que
     * chacun de ses pas représente.
     *
     * @param stream les commandes du tick
     * @param tick le tick du serveur
     * @param defaultGravity {@code physics.gravity}, en m/s²
     * @return les dimensions servies
     */
    public synchronized java.util.Set<String> encodeClock(SimCommandStream stream, long tick, double defaultGravity) {
        java.util.Set<String> served = new java.util.TreeSet<>();
        for (String dimension : layers.keySet()) {
            if (resolved(dimension, defaultGravity).gusts() != null) {
                stream.setEnvClock(DimensionId.of(dimension), tick);
                served.add(dimension);
            }
        }
        return served;
    }

    /** Ce qui doit partir : l'environnement résolu de chaque dimension où il diffère de ce que le natif a reçu. */
    private Map<String, Resolved> changes(double defaultGravity) {
        Map<String, Resolved> out = new TreeMap<>();
        TreeSet<String> dimensions = new TreeSet<>(layers.keySet());
        dimensions.addAll(sent.keySet());
        for (String dimension : dimensions) {
            Resolved now = resolved(dimension, defaultGravity);
            // Une dimension réglée que le natif a reçue telle quelle n'a rien à renvoyer ; une dimension dont tout réglage
            // est retiré repart une fois, aux valeurs par défaut.
            if (layers.containsKey(dimension) && now.equals(sent.get(dimension))) {
                continue;
            }
            out.put(dimension, now);
        }
        return out;
    }
}
