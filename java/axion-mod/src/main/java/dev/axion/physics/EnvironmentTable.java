package dev.axion.physics;

import dev.axion.api.physics.DimensionEnvironment;
import dev.axion.api.physics.DimensionEnvironment.Air;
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
     */
    public record Resolved(Vector gravity, Vector wind, Air air) {

        /**
         * Valide.
         *
         * @param gravity la gravité
         * @param wind le vent
         * @param air l'air, ou {@code null}
         */
        public Resolved {
            Objects.requireNonNull(gravity, "gravity");
            Objects.requireNonNull(wind, "wind");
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
            if (air == null) {
                return stream.setDimensionEnv(nativeDimension, g, w, 0f, 0f, false);
            }
            return stream.setDimensionEnv(nativeDimension, g, w, 0f, 0f, false, (float) air.density(),
                    (float) air.referenceY(), (float) air.scaleHeight(), (float) air.temperature());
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
        Source gravitySource = Source.NONE;
        Source windSource = Source.NONE;
        Source airSource = Source.NONE;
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
        }
        return new DimensionEnvironmentSetting(new DimensionEnvironment(gravity, wind, air), gravitySource, windSource,
                airSource);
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
                said.wind() != null ? said.wind() : standard.wind(), said.air());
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
