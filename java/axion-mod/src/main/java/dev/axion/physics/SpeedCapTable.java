package dev.axion.physics;

import dev.axion.api.physics.DimensionSpeedCap;
import dev.axion.api.physics.DistanceScaleSetting.Source;
import dev.axion.api.physics.SpeedLimit;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.TreeMap;

/**
 * Le plafond de vitesse de chaque dimension, de ses trois sources (CAP-107, ADR-211 D5).
 *
 * <p>Comme l'échelle des distances (ADR-207 Q3) : le fichier de surcharges du serveur l'emporte, puis l'API du mod de la
 * dimension, puis le contenu qu'un mod enregistre ; une source qui ne dit rien laisse la suivante parler ; sans aucune,
 * {@value SpeedLimit#DEFAULT_DIMENSION_CAP} m/s. Le plafond n'a pas de commande native : il entre dans la vitesse
 * maximale effective de chaque assembly ({@link SpeedLimits}), que {@code SET_SPEED_LIMIT} porte.
 *
 * <p>Thread : ceux des autres tables du runtime ; les méthodes sont synchronisées par prudence.
 */
public final class SpeedCapTable {

    private static final Source[] BY_PRIORITY = {Source.SERVER, Source.API, Source.CONTENT};

    private final Map<String, EnumMap<Source, Double>> layers = new TreeMap<>();
    private long version;

    /**
     * Remplace tout ce qu'une source dit, par dimension {@code <ns>:<chemin>}.
     *
     * @param source {@link Source#SERVER} ou {@link Source#CONTENT}
     * @param caps ce qu'elle dit désormais, en m/s
     */
    public synchronized void replace(Source source, Map<String, Double> caps) {
        Objects.requireNonNull(source, "source");
        if (source == Source.NONE) {
            throw new IllegalArgumentException("source : NONE ne dit rien");
        }
        boolean changed = false;
        for (Map.Entry<String, EnumMap<Source, Double>> entry : layers.entrySet()) {
            changed |= !caps.containsKey(entry.getKey()) && entry.getValue().remove(source) != null;
        }
        for (Map.Entry<String, Double> entry : caps.entrySet()) {
            Double previous = layers.computeIfAbsent(entry.getKey(), id -> new EnumMap<>(Source.class))
                    .put(source, checked(entry.getValue()));
            changed |= !entry.getValue().equals(previous);
        }
        layers.values().removeIf(EnumMap::isEmpty);
        if (changed) {
            version++;
        }
    }

    /**
     * Règle une dimension au nom d'un mod : la source « API ».
     *
     * @param dimension {@code <ns>:<chemin>}
     * @param metresPerSecond le plafond ; vide : retirer ce que l'API avait posé
     * @throws IllegalArgumentException hors de ]0 ; {@value SpeedLimit#MAX}]
     */
    public synchronized void setApi(String dimension, OptionalDouble metresPerSecond) {
        Objects.requireNonNull(dimension, "dimension");
        EnumMap<Source, Double> layer = layers.computeIfAbsent(dimension, id -> new EnumMap<>(Source.class));
        Double previous = metresPerSecond.isPresent()
                ? layer.put(Source.API, checked(metresPerSecond.getAsDouble()))
                : layer.remove(Source.API);
        if (layer.isEmpty()) {
            layers.remove(dimension);
        }
        boolean changed = metresPerSecond.isPresent()
                ? previous == null || previous != metresPerSecond.getAsDouble()
                : previous != null;
        if (changed) {
            version++;
        }
    }

    /**
     * {@return le plafond en vigueur dans une dimension, et sa source}
     *
     * @param dimension {@code <ns>:<chemin>}
     */
    public synchronized DimensionSpeedCap cap(String dimension) {
        EnumMap<Source, Double> layer = layers.get(dimension);
        if (layer != null) {
            for (Source source : BY_PRIORITY) {
                Double cap = layer.get(source);
                if (cap != null) {
                    return new DimensionSpeedCap(cap, source);
                }
            }
        }
        return DimensionSpeedCap.DEFAULT;
    }

    /**
     * {@return ce que chaque source dit d'une dimension, de la plus forte à la plus faible} Pour {@code /axion dimension}.
     *
     * @param dimension {@code <ns>:<chemin>}
     */
    public synchronized Map<Source, Double> layersOf(String dimension) {
        Map<Source, Double> out = new EnumMap<>(Source.class);
        EnumMap<Source, Double> layer = layers.get(dimension);
        if (layer != null) {
            out.putAll(layer);
        }
        return out;
    }

    /** {@return un numéro qui change chaque fois qu'une source change ce qu'elle dit} */
    public synchronized long version() {
        return version;
    }

    private static double checked(double metresPerSecond) {
        if (!SpeedLimit.admits(metresPerSecond)) {
            throw new IllegalArgumentException("max_speed : " + SpeedLimit.describe(metresPerSecond));
        }
        return metresPerSecond;
    }
}
