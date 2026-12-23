package dev.axion.api.assembly;

import dev.axion.api.Experimental;
import net.minecraft.world.phys.Vec3;

/**
 * Le contact d'un corps d'assembly avec un fluide, tel que le serveur le rapporte à ses écouteurs
 * ({@link AssemblyListener#fluidContact}) : le moment où une coque touche l'eau, ou la quitte. C'est le **déclencheur**
 * d'un effet — une gerbe, un embrun, un son — et rien de plus : le visuel, lui, se simule chez le client (ADR-205,
 * CAP-84).
 *
 * @param kind l'entrée dans le fluide ou la sortie
 * @param node le node du corps qui touche : le node racine de ce corps, tel que le moteur le tient
 * @param point l'origine du corps, dans le monde, à ce tick
 * @param speed la vitesse du corps, en m/s, à ce tick
 * @param verticalSpeed sa composante verticale, en m/s (négative en tombant vers l'eau)
 * @param immersion la part immergée du corps après le contact, de 0 à 1 ; 0 à la sortie
 * @param density la masse volumique du fluide au point du corps, en kg/m³ ; 0 hors de tout fluide à ce point
 */
@Experimental
public record FluidContact(Kind kind, int node, Vec3 point, double speed, double verticalSpeed, double immersion,
        double density) {

    /** Ce que le corps fait du fluide. */
    public enum Kind {
        /** Le corps touche le fluide : sa part immergée passe de 0 à plus de 0. */
        ENTERED,
        /** Le corps quitte le fluide : sa part immergée retombe à 0. */
        LEFT
    }
}
