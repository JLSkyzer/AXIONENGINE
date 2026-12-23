package dev.axion.api.vehicle;

import dev.axion.api.Experimental;
import java.util.Map;

/**
 * Une chenille d'un véhicule au début d'un tick (ADR-217 D6, CAP-61) : les mêmes valeurs que les sources
 * {@code track.<nom>.*} et {@code road_wheel.<node>.compression}. Un instantané.
 *
 * @param name son nom dans {@code vehicle.tracks.list}
 * @param speed la vitesse de sa bande, en m/s, positive vers l'avant
 * @param travel le chemin que sa bande a parcouru depuis la pose du véhicule, en mètres, positif vers l'avant
 * @param onGround vrai si un échantillon de contact au moins la porte sur le sol
 * @param slip son glissement longitudinal, sans unité : 0 quand la bande roule sans patiner
 * @param slipLateral son glissement latéral, en radians
 * @param load la charge que le sol porte sur elle, en newtons
 * @param compression la compression de chacun de ses galets, en fraction de leur débattement, par le node du galet
 */
@Experimental
public record TrackView(String name, double speed, double travel, boolean onGround, double slip, double slipLateral,
        double load, Map<String, Double> compression) {

    /**
     * Copie la table des compressions : l'instantané ne bouge plus.
     *
     * @param name son nom
     * @param speed la vitesse de sa bande
     * @param travel le chemin de sa bande
     * @param onGround vrai si le sol la porte
     * @param slip son glissement longitudinal
     * @param slipLateral son glissement latéral
     * @param load la charge que le sol porte sur elle
     * @param compression la compression de ses galets, par node
     */
    public TrackView {
        compression = Map.copyOf(compression);
    }
}
