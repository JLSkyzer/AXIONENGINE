package dev.axion.api.vehicle;

import dev.axion.api.Experimental;

/**
 * L'équilibre d'un deux-roues au début d'un tick (ADR-215 D7) : les mêmes valeurs que les sources {@code balance.fallen}
 * et {@code balance.lean_target}, typées.
 *
 * @param fallen l'équilibre a lâché : le véhicule est tombé ; un conducteur qui monte à l'arrêt le relève
 * @param leanTarget l'inclinaison que l'équilibre tient, en radians, positive quand le côté droit descend (comme
 *     {@link BodyView#roll()}) ; 0 à l'arrêt, ou quand il lâche
 */
@Experimental
public record BalanceView(boolean fallen, double leanTarget) {
}
