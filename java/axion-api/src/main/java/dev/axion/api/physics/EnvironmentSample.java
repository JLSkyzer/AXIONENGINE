package dev.axion.api.physics;

import dev.axion.api.Experimental;
import dev.axion.api.physics.DimensionEnvironment.Vector;
import java.util.Objects;

/**
 * Ce qu'est l'environnement en un point, à un instant (ADR-214 D1 à D3) : celui de la dimension, ses rafales et les zones
 * des mods comprises. Ce qu'un contrôleur lit par {@code VehicleView.environment()} et ce que {@code /axion env}
 * montre ; la physique le calcule de même au natif, en simple précision.
 *
 * @param x position x, en blocs du monde
 * @param y position y
 * @param z position z
 * @param wind le vent, rafales comprises, en m/s
 * @param gravity la gravité, en m/s²
 * @param airDensity la masse volumique de l'air, en kg/m³
 * @param airTemperature la température de l'air, en K
 * @param rain la pluie que les zones donnent, de 0 à 1 (celle de Minecraft s'y ajoute comme une cause de plus)
 * @param wet le mouillé du sol que les zones donnent, de 0 à 1
 * @param grip le facteur d'adhérence du sol que les zones donnent, 1 sans zone
 */
@Experimental
public record EnvironmentSample(double x, double y, double z, Vector wind, Vector gravity, double airDensity,
        double airTemperature, double rain, double wet, double grip) {

    /**
     * Valide.
     *
     * @param x position x
     * @param y position y
     * @param z position z
     * @param wind le vent
     * @param gravity la gravité
     * @param airDensity la densité
     * @param airTemperature la température
     * @param rain la pluie
     * @param wet le mouillé
     * @param grip l'adhérence
     */
    public EnvironmentSample {
        Objects.requireNonNull(wind, "wind");
        Objects.requireNonNull(gravity, "gravity");
    }
}
