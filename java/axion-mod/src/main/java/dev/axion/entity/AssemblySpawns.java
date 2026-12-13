package dev.axion.entity;

import dev.axion.definition.Definition;
import dev.axion.definition.DefinitionRegistry;
import java.util.Optional;

/**
 * Décide si une demande de création d'assembly est recevable (C-50, C-71).
 *
 * <p>Décision séparée de la commande pour être vérifiable sans serveur : la
 * commande ne fait qu'appliquer ce qui est décidé ici. Le plafond par dimension
 * vaut aussi pour l'API et pour l'objet des véhicules (R-2132).
 */
public final class AssemblySpawns {

    private AssemblySpawns() {}

    /**
     * Issue d'une demande.
     *
     * @param definition definition à instancier, ou {@code null} si refusée
     * @param refusal raison du refus, ou {@code null} si acceptée
     */
    public record Decision(Definition definition, String refusal) {

        /** {@return vrai si la demande est acceptée} */
        public boolean accepted() {
            return definition != null;
        }
    }

    /**
     * Le plafond d'assemblies d'une dimension (28.3, R-2130 à R-2132), la même règle pour toutes les voies de création.
     *
     * @param loaded assemblies chargées dans la dimension
     * @param requested assemblies que la demande y ajouterait
     * @param limit {@code limits.max_assemblies_per_dimension}
     * @return le motif du refus, qui nomme la limite ; vide s'il reste la place pour toute la demande
     */
    public static Optional<String> dimensionRefusal(long loaded, long requested, long limit) {
        if (requested <= limit - loaded) {
            return Optional.empty();
        }
        return Optional.of("la dimension compte " + loaded + " assembly(s) et " + requested
                + " de plus dépasserai(en)t limits.max_assemblies_per_dimension (" + limit + ")");
    }

    /**
     * Examine une demande.
     *
     * @param registry definitions chargées
     * @param definitionId identifiant demandé
     * @param requested nombre d'assemblies demandées par la commande
     * @param limit {@code limits.max_spawn_per_command}
     * @return la décision
     */
    public static Decision check(
            DefinitionRegistry registry, String definitionId, int requested, long limit) {
        // R-811 : le plafond s'applique avant tout. Une commande ne crée
        // aujourd'hui qu'une assembly ; un plafond réglé à zéro interdit donc la
        // création par commande, et c'est bien ce qu'il dit.
        if (requested > limit) {
            return new Decision(null, requested + " assembly(s) demandée(s), au-delà de "
                    + "limits.max_spawn_per_command (" + limit + ")");
        }
        return registry.get(definitionId)
                .map(definition -> new Decision(definition, null))
                .orElseGet(() -> new Decision(null, "definition inconnue : " + definitionId
                        + " (" + registry.size() + " chargée(s), " + registry.refusals().size()
                        + " refusée(s))"));
    }
}
