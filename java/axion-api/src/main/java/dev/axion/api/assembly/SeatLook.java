package dev.axion.api.assembly;

import dev.axion.api.Experimental;

/**
 * Le regard de l'occupant d'un siège, dans le repère du siège (ADR-208 D4), à la précision de seize bits où il part
 * sur le réseau.
 *
 * @param yaw lacet, en radians, de [−π, π[, positif à droite
 * @param pitch tangage, en radians, de [−π/2, π/2], positif vers le haut
 */
@Experimental
public record SeatLook(double yaw, double pitch) {}
