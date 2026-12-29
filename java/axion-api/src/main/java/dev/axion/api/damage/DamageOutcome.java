package dev.axion.api.damage;

import dev.axion.api.Experimental;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.world.phys.Vec3;

/**
 * Ce qu'un impact a fait (ADR-243 D5, CAP-11) : la matière d'un mod d'armes. Les énergies sont en joules ; {@code
 * energyRemaining} est ce que l'assembly n'a pas retenu ({@code energyIn − energyAbsorbed}), et {@code through} dit que la
 * part touchée a cédé : le projectile du mod peut continuer sa route avec cette énergie, par {@code exitPoint}.
 *
 * @param status comment le dommage a répondu
 * @param energyIn l'énergie qui est entrée au dommage, après les réductions des écouteurs, en joules
 * @param energyAbsorbed l'énergie que les parts ont absorbée, en joules
 * @param energyRemaining l'énergie non absorbée, en joules
 * @param through vrai si au moins une part touchée a été détruite
 * @param exitPoint le point de sortie : le rayon du coup, prolongé à travers l'assembly, ressort de sa boîte englobante
 *     (vide si le coup n'a rien traversé)
 * @param parts les parts touchées, dans l'ordre du natif
 * @param author l'auteur du coup, vide sans
 * @param merged vrai si d'autres coups du même auteur sur la même assembly, dans le même tick, partagent ces parts : le
 *     natif répartit ensemble les impacts d'un tick, et les rapports ne se séparent pas coup par coup
 */
@Experimental
public record DamageOutcome(Status status, float energyIn, float energyAbsorbed, float energyRemaining, boolean through,
        Optional<Vec3> exitPoint, List<PartHit> parts, Optional<UUID> author, boolean merged) {

    /** Comment le dommage a répondu. */
    public enum Status {
        /** Les parts ont encaissé. */
        APPLIED,
        /** Un écouteur a refusé l'impact : rien n'est abîmé. */
        CANCELLED,
        /** L'impact est arrivé, mais aucune part à santé ne l'a retenu (pas de profil de dommage, énergie sous le minimum). */
        MISSED,
        /** L'impact n'a pas pu aboutir : assembly retirée, dommage coupé. */
        LOST
    }

    /**
     * Valide ses composants et copie la liste des parts.
     *
     * @param status comment le dommage a répondu
     * @param energyIn l'énergie entrée, en joules
     * @param energyAbsorbed l'énergie absorbée, en joules
     * @param energyRemaining l'énergie non absorbée, en joules
     * @param through vrai si au moins une part touchée a été détruite
     * @param exitPoint le point de sortie, vide sans traversée
     * @param parts les parts touchées
     * @param author l'auteur du coup, vide sans
     * @param merged vrai si d'autres coups du même auteur, dans le même tick, partagent ces parts
     * @throws NullPointerException si l'état, le point de sortie ou l'auteur est {@code null}
     */
    public DamageOutcome {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(exitPoint, "exitPoint");
        Objects.requireNonNull(author, "author");
        parts = List.copyOf(parts);
    }

    /**
     * {@return un résultat sans part touchée, de cet état}
     *
     * @param status l'état
     * @param energyIn l'énergie entrée
     */
    public static DamageOutcome of(Status status, float energyIn) {
        return new DamageOutcome(status, energyIn, 0f, energyIn, false, Optional.empty(), List.of(), Optional.empty(),
                false);
    }
}
