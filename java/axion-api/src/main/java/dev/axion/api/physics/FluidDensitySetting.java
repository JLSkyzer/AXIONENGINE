package dev.axion.api.physics;

import dev.axion.api.Experimental;
import java.util.Objects;

/**
 * La masse volumique en vigueur d'un fluide, et la source qui l'a posée (ADR-213 D3).
 *
 * <p>Une densité nulle ou négative ne porte pas : le fluide ne pousse ni ne freine. Sans aucune source, la densité est
 * celle que le fluide déclare à son type ({@link Source#FLUID_TYPE}) : 1 000 kg/m³ pour l'eau, 3 000 pour la lave.
 *
 * @param density la masse volumique, en kg/m³
 * @param source qui l'a posée
 */
@Experimental
public record FluidDensitySetting(double density, Source source) {

    /** La plus forte masse volumique admise, en kg/m³, au signe près : dix fois celle de l'osmium, au-delà de tout fluide. */
    public static final double MAX_DENSITY = 100_000.0;

    /** Qui a posé une densité. Le serveur l'emporte sur l'API, qui l'emporte sur le contenu d'un mod. */
    public enum Source {
        /** Personne : la densité que le type du fluide déclare. */
        FLUID_TYPE,
        /** Le fichier de surcharges du serveur, {@code axion-server-overrides.toml}, table {@code [fluids."<id>"]}. */
        SERVER,
        /** Un mod, par {@link PhysicsService#setFluidDensity}. */
        API,
        /** Un fichier {@code axion/fluids/<chemin>.json} qu'un mod a enregistré. */
        CONTENT
    }

    /**
     * Valide ses deux champs.
     *
     * @param density la masse volumique, finie, de valeur absolue au plus {@link #MAX_DENSITY}
     * @param source qui l'a posée
     * @throws IllegalArgumentException pour une densité non finie ou hors de ces bornes, nommée {@code density}
     */
    public FluidDensitySetting {
        Objects.requireNonNull(source, "source");
        check(density);
    }

    /**
     * Refuse une masse volumique non finie, ou de valeur absolue au-delà de {@link #MAX_DENSITY}.
     *
     * @param density la masse volumique, en kg/m³
     * @return {@code density}
     * @throws IllegalArgumentException nommant {@code density}
     */
    public static double check(double density) {
        if (!Double.isFinite(density) || Math.abs(density) > MAX_DENSITY) {
            throw new IllegalArgumentException("density : " + density + " kg/m³, une valeur finie de −" + MAX_DENSITY
                    + " à " + MAX_DENSITY + " attendue");
        }
        return density;
    }
}
