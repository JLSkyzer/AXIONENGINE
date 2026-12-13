package dev.axion.forge;

import dev.axion.entity.AssemblySpawns;
import dev.axion.lifecycle.AxionRuntime;
import java.util.Optional;
import net.minecraft.server.level.ServerLevel;

/**
 * Le plafond d'assemblies d'une dimension (R-2130 à R-2132) en jeu : le réglage se lit et la dimension se compte ici
 * seulement, pour {@code /axion spawn}, l'API et l'objet des véhicules. La règle est
 * {@link AssemblySpawns#dimensionRefusal}.
 *
 * <p>Créer passe par là ; relire une assembly sauvegardée, la changer de dimension ou la rendre depuis le journal
 * latéral n'en crée aucune et n'est jamais refusé.
 */
final class AssemblyCeiling {

    private AssemblyCeiling() {}

    /** {@return {@code limits.max_assemblies_per_dimension}} Le runtime doit avoir chargé sa configuration. */
    static long limit(AxionRuntime runtime) {
        return runtime.outcome().config().getInt("limits.max_assemblies_per_dimension");
    }

    /**
     * @param level dimension d'accueil
     * @param requested assemblies que la demande y ajouterait
     * @param limit le plafond
     * @return le motif du refus, vide si la demande tient, sur les assemblies chargées de la dimension
     */
    static Optional<String> refusal(ServerLevel level, long requested, long limit) {
        return AssemblySpawns.dimensionRefusal(
                level.getEntities(AxionEntities.ASSEMBLY.get(), entity -> true).size(), requested, limit);
    }
}
