package dev.axion.physics;

import dev.axion.api.physics.FluidDensitySetting;
import dev.axion.api.physics.FluidDensitySetting.Source;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Les masses volumiques des fluides, de leurs trois sources (ADR-213 D3).
 *
 * <p>Par type de fluide ({@code <ns>:<chemin>}), la plus forte des sources qui en disent une l'emporte : le fichier du
 * serveur, puis l'API d'un mod, puis le contenu qu'un mod enregistre ; sans aucune, la densité que le type déclare. Aucun
 * nom de fluide n'est écrit ici : le contenu est data-driven.
 *
 * <p>Au serveur, la table garde les trois couches ; au client, la couche {@link Source#SERVER} reçoit ce que le serveur
 * annonce, le résultat de ses trois couches, pour que le monde prédit porte les corps comme le serveur. {@link #version()}
 * change à chaque changement de ce qui est en vigueur : les tuiles de fluide tenues se relisent alors.
 */
public final class FluidDensityTable {

    private final Map<Source, TreeMap<String, Float>> layers = new EnumMap<>(Source.class);
    private final java.util.concurrent.atomic.AtomicInteger version = new java.util.concurrent.atomic.AtomicInteger();

    /** Une table vide : chaque fluide a la densité de son type. */
    public FluidDensityTable() {
        for (Source source : Source.values()) {
            if (source != Source.FLUID_TYPE) {
                layers.put(source, new TreeMap<>());
            }
        }
    }

    /**
     * Remplace tout ce qu'une source dit.
     *
     * @param source {@link Source#SERVER}, {@link Source#API} ou {@link Source#CONTENT}
     * @param densities la densité de chaque type de fluide qu'elle règle, en kg/m³
     * @throws IllegalArgumentException pour {@link Source#FLUID_TYPE}, ou une densité hors des bornes de
     *     {@link FluidDensitySetting#check}
     */
    public synchronized void replace(Source source, Map<String, ? extends Number> densities) {
        TreeMap<String, Float> layer = layer(source);
        TreeMap<String, Float> fresh = new TreeMap<>();
        densities.forEach((id, density) -> fresh.put(Objects.requireNonNull(id, "id"),
                (float) FluidDensitySetting.check(density.doubleValue())));
        Map<String, Float> before = effective();
        layer.clear();
        layer.putAll(fresh);
        bumpIfChanged(before);
    }

    /**
     * Pose ou retire ce qu'une source dit d'un type de fluide.
     *
     * @param source la source
     * @param id le type de fluide, {@code <ns>:<chemin>}
     * @param density la densité, en kg/m³ ; {@code null} retire
     */
    public synchronized void set(Source source, String id, Double density) {
        TreeMap<String, Float> layer = layer(source);
        Objects.requireNonNull(id, "id");
        Map<String, Float> before = effective();
        if (density == null) {
            layer.remove(id);
        } else {
            layer.put(id, (float) FluidDensitySetting.check(density));
        }
        bumpIfChanged(before);
    }

    /**
     * {@return la densité en vigueur d'un type de fluide, et sa source}
     *
     * @param id le type de fluide
     * @param typeDensity la densité que le type déclare, celle qui vaut sans aucune source
     */
    public synchronized FluidDensitySetting setting(String id, double typeDensity) {
        for (Source source : Source.values()) {
            TreeMap<String, Float> layer = layers.get(source);
            if (layer != null && layer.containsKey(id)) {
                return new FluidDensitySetting(layer.get(id), source);
            }
        }
        return new FluidDensitySetting(typeDensity, Source.FLUID_TYPE);
    }

    /**
     * {@return la densité en vigueur d'un type de fluide, en kg/m³, simple précision comme le natif}
     *
     * @param id le type de fluide
     * @param typeDensity la densité que le type déclare
     */
    public synchronized float densityOf(String id, float typeDensity) {
        for (Source source : Source.values()) {
            TreeMap<String, Float> layer = layers.get(source);
            if (layer != null) {
                Float density = layer.get(id);
                if (density != null) {
                    return density;
                }
            }
        }
        return typeDensity;
    }

    /** {@return ce que chaque source dit, et ce qui l'emporte : par type de fluide, la densité en vigueur, triés} */
    public synchronized Map<String, Float> effective() {
        TreeMap<String, Float> effective = new TreeMap<>();
        // Du plus faible au plus fort : la couche la plus forte écrase.
        for (Source source : new Source[] {Source.CONTENT, Source.API, Source.SERVER}) {
            effective.putAll(layers.get(source));
        }
        return Collections.unmodifiableMap(effective);
    }

    /**
     * {@return ce qu'une source dit, par type de fluide, triés}
     *
     * @param source la source
     */
    public synchronized Map<String, Float> layerOf(Source source) {
        return Collections.unmodifiableMap(new TreeMap<>(layer(source)));
    }

    /** {@return un compteur qui change chaque fois que ce qui est en vigueur change} */
    public int version() {
        return version.get();
    }

    private TreeMap<String, Float> layer(Source source) {
        TreeMap<String, Float> layer = layers.get(Objects.requireNonNull(source, "source"));
        if (layer == null) {
            throw new IllegalArgumentException("source " + source + " : seules SERVER, API et CONTENT se règlent");
        }
        return layer;
    }

    private void bumpIfChanged(Map<String, Float> before) {
        if (!before.equals(effective())) {
            version.incrementAndGet();
        }
    }
}
