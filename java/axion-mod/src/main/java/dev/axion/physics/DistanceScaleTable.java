package dev.axion.physics;

import dev.axion.api.physics.DistanceScale;
import dev.axion.api.physics.DistanceScaleSetting;
import dev.axion.api.physics.DistanceScaleSetting.Source;
import dev.axion.world.DimensionId;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Les échelles des distances de chaque dimension, de leurs trois sources (ADR-207 D5, CAP-113), et ce que le natif en
 * a reçu.
 *
 * <p>Le fichier de surcharges du serveur l'emporte, puis l'API d'un mod, puis le contenu qu'un mod enregistre (Q3) : une
 * source qui ne dit rien d'une dimension laisse la suivante parler. Un réglage dont l'échelle vaut 1 est une source qui
 * ne dit rien. Le natif garde le réglage de chaque dimension d'un tick à l'autre : {@link #encodeChanges} n'écrit que ce
 * qui a changé depuis le dernier envoi, et {@link #markChanged} fait tout renvoyer — une session native neuve n'a rien reçu.
 *
 * <p>Thread : les mêmes que les autres tables du runtime ; les méthodes sont synchronisées par prudence.
 */
public final class DistanceScaleTable {

    /** Les sources, de la plus forte à la plus faible. */
    private static final Source[] BY_PRIORITY = {Source.SERVER, Source.API, Source.CONTENT};

    private final Map<String, EnumMap<Source, DistanceScale>> layers = new TreeMap<>();
    private final Map<String, DistanceScale> sent = new TreeMap<>();
    private Set<String> assemblyScaled = Set.of();
    private long version;

    /**
     * Remplace tout ce qu'une source dit, par dimension {@code <ns>:<chemin>} : le fichier de surcharges relu, le contenu
     * rechargé.
     *
     * @param source la source, {@link Source#SERVER} ou {@link Source#CONTENT}
     * @param scales ce qu'elle dit désormais
     */
    public synchronized void replace(Source source, Map<String, DistanceScale> scales) {
        Objects.requireNonNull(source, "source");
        if (source == Source.NONE) {
            throw new IllegalArgumentException("source : NONE ne dit rien");
        }
        boolean changed = false;
        for (Map.Entry<String, EnumMap<Source, DistanceScale>> entry : layers.entrySet()) {
            changed |= !scales.containsKey(entry.getKey()) && entry.getValue().remove(source) != null;
        }
        for (Map.Entry<String, DistanceScale> entry : scales.entrySet()) {
            DistanceScale previous = layers.computeIfAbsent(entry.getKey(), id -> new EnumMap<>(Source.class))
                    .put(source, entry.getValue());
            changed |= !entry.getValue().equals(previous);
        }
        layers.values().removeIf(EnumMap::isEmpty);
        if (changed) {
            version++;
        }
    }

    /**
     * Règle une dimension au nom d'un mod : la source « API ». {@link DistanceScale#NONE} retire ce que l'API avait posé.
     *
     * @param dimension la dimension, {@code <ns>:<chemin>}
     * @param scale le réglage
     */
    public synchronized void setApi(String dimension, DistanceScale scale) {
        Objects.requireNonNull(dimension, "dimension");
        Objects.requireNonNull(scale, "scale");
        EnumMap<Source, DistanceScale> layer = layers.computeIfAbsent(dimension, id -> new EnumMap<>(Source.class));
        DistanceScale previous = scale.isNone() ? layer.remove(Source.API) : layer.put(Source.API, scale);
        if (layer.isEmpty()) {
            layers.remove(dimension);
        }
        if (scale.isNone() ? previous != null : !scale.equals(previous)) {
            version++;
        }
    }

    /**
     * {@return le réglage en vigueur dans une dimension, et la source qui l'a posé}
     *
     * @param dimension la dimension, {@code <ns>:<chemin>}
     */
    public synchronized DistanceScaleSetting setting(String dimension) {
        EnumMap<Source, DistanceScale> layer = layers.get(dimension);
        if (layer != null) {
            for (Source source : BY_PRIORITY) {
                DistanceScale scale = layer.get(source);
                if (scale != null && !scale.isNone()) {
                    return new DistanceScaleSetting(scale, source);
                }
            }
        }
        return new DistanceScaleSetting(DistanceScale.NONE, Source.NONE);
    }

    /**
     * {@return ce que chaque source dit d'une dimension, de la plus forte à la plus faible} Pour {@code /axion dimension}.
     *
     * @param dimension la dimension, {@code <ns>:<chemin>}
     */
    public synchronized Map<Source, DistanceScale> layersOf(String dimension) {
        Map<Source, DistanceScale> out = new EnumMap<>(Source.class);
        EnumMap<Source, DistanceScale> layer = layers.get(dimension);
        if (layer != null) {
            for (Source source : BY_PRIORITY) {
                if (layer.containsKey(source)) {
                    out.put(source, layer.get(source));
                }
            }
        }
        return out;
    }

    /** {@return le réglage en vigueur de chaque dimension que l'une des sources règle, triées} */
    public synchronized Map<String, DistanceScaleSetting> settings() {
        Map<String, DistanceScaleSetting> out = new TreeMap<>();
        for (String dimension : layers.keySet()) {
            DistanceScaleSetting setting = setting(dimension);
            if (setting.source() != Source.NONE) {
                out.put(dimension, setting);
            }
        }
        return out;
    }

    /**
     * Retient les dimensions où au moins une assembly porte sa propre échelle, plus grande que 1 (A181) : leur relief
     * part au natif comme celui d'une dimension à l'échelle.
     *
     * @param dimensions les dimensions, {@code <ns>:<chemin>}
     */
    public synchronized void assemblyScaled(Set<String> dimensions) {
        assemblyScaled = Set.copyOf(dimensions);
    }

    /**
     * {@return les dimensions dont le relief compte pour l'échelle des distances : celles dont une échelle est en vigueur,
     * et celles où une assembly porte la sienne (A181)}
     */
    public synchronized Set<String> scaledDimensions() {
        Set<String> out = new TreeSet<>(assemblyScaled);
        settings().forEach((dimension, setting) -> {
            if (!setting.scale().isNone()) {
                out.add(dimension);
            }
        });
        return out;
    }

    /** {@return un numéro qui change chaque fois qu'une source change ce qu'elle dit} */
    public synchronized long version() {
        return version;
    }

    /** {@return vrai si le natif n'a pas reçu le réglage en vigueur d'une dimension : le cycle ne peut pas se sauter} */
    public synchronized boolean pending() {
        TreeSet<String> dimensions = new TreeSet<>(layers.keySet());
        dimensions.addAll(sent.keySet());
        for (String dimension : dimensions) {
            DistanceScale now = setting(dimension).scale();
            DistanceScale before = sent.getOrDefault(dimension, DistanceScale.NONE);
            if (!now.equals(before) && !(now.isNone() && before.isNone())) {
                return true;
            }
        }
        return false;
    }

    /** Une session native neuve n'a rien reçu : tout se renvoie au prochain tick. */
    public synchronized void markChanged() {
        sent.clear();
    }

    /**
     * Écrit, pour chaque dimension dont le réglage en vigueur n'est plus celui que le natif a reçu, un
     * {@code SET_DISTANCE_SCALE} ; un réglage retiré part avec l'échelle 1.
     *
     * @param stream les commandes du tick
     */
    public synchronized void encodeChanges(SimCommandStream stream) {
        TreeSet<String> dimensions = new TreeSet<>(layers.keySet());
        dimensions.addAll(sent.keySet());
        for (String dimension : dimensions) {
            DistanceScale now = setting(dimension).scale();
            DistanceScale before = sent.getOrDefault(dimension, DistanceScale.NONE);
            if (now.equals(before) || (now.isNone() && before.isNone())) {
                continue;
            }
            stream.setDistanceScale(DimensionId.of(dimension), (float) now.scale(), (float) now.near(),
                    (float) now.far(), now.axes() == DistanceScale.Axes.ALL);
            if (now.isNone()) {
                sent.remove(dimension);
            } else {
                sent.put(dimension, now);
            }
        }
    }
}
