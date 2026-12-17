package dev.axion.world;

import dev.axion.api.physics.DimensionTerrain;
import dev.axion.api.physics.DimensionTerrain.Terrain;
import dev.axion.api.physics.DistanceScaleSetting.Source;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Ce que chaque dimension a de terrain, de ses trois sources (CAP-112, ADR-212 D6).
 *
 * <p>Comme le plafond de vitesse (ADR-211 D5) : le fichier de surcharges du serveur l'emporte, puis l'API du mod de la
 * dimension, puis le contenu qu'un mod enregistre ; une source qui ne dit rien laisse la suivante parler ; sans aucune,
 * {@link Terrain#NORMAL}. Logique pure ; méthodes synchronisées, la table se lit au thread du serveur et se recharge
 * avec le contenu.
 */
public final class TerrainTable {

    private static final Source[] BY_PRIORITY = {Source.SERVER, Source.API, Source.CONTENT};

    private final Map<String, EnumMap<Source, Terrain>> layers = new TreeMap<>();
    private long version;

    /**
     * Remplace tout ce qu'une source dit, par dimension {@code <ns>:<chemin>}.
     *
     * @param source {@link Source#SERVER} ou {@link Source#CONTENT}
     * @param terrains ce qu'elle dit désormais
     */
    public synchronized void replace(Source source, Map<String, Terrain> terrains) {
        Objects.requireNonNull(source, "source");
        if (source == Source.NONE) {
            throw new IllegalArgumentException("source : NONE ne dit rien");
        }
        boolean changed = false;
        for (Map.Entry<String, EnumMap<Source, Terrain>> entry : layers.entrySet()) {
            changed |= !terrains.containsKey(entry.getKey()) && entry.getValue().remove(source) != null;
        }
        for (Map.Entry<String, Terrain> entry : terrains.entrySet()) {
            Terrain previous = layers.computeIfAbsent(entry.getKey(), id -> new EnumMap<>(Source.class))
                    .put(source, Objects.requireNonNull(entry.getValue(), "terrain"));
            changed |= entry.getValue() != previous;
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
     * @param terrain le terrain ; {@code null} : retirer ce que l'API avait posé
     */
    public synchronized void setApi(String dimension, Terrain terrain) {
        Objects.requireNonNull(dimension, "dimension");
        EnumMap<Source, Terrain> layer = layers.computeIfAbsent(dimension, id -> new EnumMap<>(Source.class));
        Terrain previous = terrain != null ? layer.put(Source.API, terrain) : layer.remove(Source.API);
        if (layer.isEmpty()) {
            layers.remove(dimension);
        }
        if (previous != terrain) {
            version++;
        }
    }

    /**
     * {@return ce qu'une dimension a de terrain, et la source qui l'a dit}
     *
     * @param dimension {@code <ns>:<chemin>}
     */
    public synchronized DimensionTerrain terrain(String dimension) {
        EnumMap<Source, Terrain> layer = layers.get(dimension);
        if (layer != null) {
            for (Source source : BY_PRIORITY) {
                Terrain terrain = layer.get(source);
                if (terrain != null) {
                    return new DimensionTerrain(terrain, source);
                }
            }
        }
        return DimensionTerrain.DEFAULT;
    }

    /**
     * {@return vrai si la dimension est déclarée sans terrain}
     *
     * @param dimension {@code <ns>:<chemin>}
     */
    public boolean none(String dimension) {
        return terrain(dimension).terrain() == Terrain.NONE;
    }

    /**
     * {@return ce que chaque source dit d'une dimension} Pour {@code /axion dimension}.
     *
     * @param dimension {@code <ns>:<chemin>}
     */
    public synchronized Map<Source, Terrain> layersOf(String dimension) {
        Map<Source, Terrain> out = new EnumMap<>(Source.class);
        EnumMap<Source, Terrain> layer = layers.get(dimension);
        if (layer != null) {
            out.putAll(layer);
        }
        return out;
    }

    /** {@return un numéro qui change chaque fois qu'une source change ce qu'elle dit} */
    public synchronized long version() {
        return version;
    }
}
