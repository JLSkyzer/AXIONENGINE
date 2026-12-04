package dev.axion.api.physics;

import dev.axion.api.Experimental;

/** Ce qu'un rayon traverse quand il exclut une assembly (ADR-193 D2). */
@Experimental
public enum RayExclusion {

    /** L'assembly exclue seule. */
    ASSEMBLY,

    /**
     * L'assembly exclue et son ensemble : toutes celles que des attaches lui relient, de proche en proche, dans les deux
     * sens. Un ancrage au monde n'y relie rien, et une assembly posée sans attache n'en est pas.
     */
    ENSEMBLE
}
