package dev.axion.api.content;

import dev.axion.api.Experimental;
import java.util.Optional;
import java.util.Set;

/**
 * Ce qu'AXION a fait du contenu enregistré : quelles definitions sont chargées, et pourquoi une autre a été refusée
 * (ADR-166 D2).
 *
 * <p>En lecture seule : chaque méthode lit un instantané du registre des definitions. Thread : quelconque. Coût : une
 * lecture. Échec : aucun ; une definition inconnue n'est ni chargée ni refusée.
 *
 * <p>Un identifiant de definition s'écrit {@code <modId>:<chemin>} : le fichier {@code axion/definitions/crate.json}
 * du mod {@code example_addon} est la definition {@code example_addon:crate}.
 */
@Experimental
public interface ContentQuery {

    /**
     * Le contenu vu d'un fournisseur qui ne le suit pas — un double de {@link dev.axion.api.AxionApi} dans un test :
     * rien de chargé, rien de refusé.
     */
    ContentQuery NONE = new ContentQuery() {
        @Override
        public boolean isLoaded(String definitionId) {
            return false;
        }

        @Override
        public Optional<String> refusal(String definitionId) {
            return Optional.empty();
        }

        @Override
        public Set<String> definitions() {
            return Set.of();
        }
    };

    /**
     * {@return vrai si la definition est chargée et utilisable}
     *
     * @param definitionId identifiant, {@code <modId>:<chemin>}
     */
    boolean isLoaded(String definitionId);

    /**
     * {@return la cause du refus de la definition, telle que le journal du jeu l'écrit, ou vide si elle n'a pas été
     * refusée}
     *
     * @param definitionId identifiant, {@code <modId>:<chemin>}
     */
    Optional<String> refusal(String definitionId);

    /** {@return les identifiants des definitions chargées} */
    Set<String> definitions();

    /**
     * {@return les sections d'extension d'un mod sur une definition chargée (ADR-190 D4) : celles de la racine, puis
     * celles des pièces dans l'ordre déclaré ; vide si la definition n'est pas chargée ou n'en porte pas}
     *
     * @param definitionId identifiant, {@code <modId>:<chemin>}
     * @param modId le mod dont les clés sont lues : {@code <modId>} et {@code <modId>:<nom>}
     */
    default java.util.List<DefinitionSection> sections(String definitionId, String modId) {
        return java.util.List.of();
    }

    /**
     * {@return ce qu'une definition chargée déclare (ADR-191 D3) : genre, modèle et sa présence dans ce processus,
     * pièces, sièges, roues, sockets, variables et événements ; vide si elle n'est pas chargée}
     *
     * @param definitionId identifiant, {@code <modId>:<chemin>}
     */
    default Optional<DefinitionDescription> describe(String definitionId) {
        return Optional.empty();
    }

    /**
     * {@return les matériaux physiques résolus (ADR-191 D4), dans l'ordre des identifiants : parents hérités, défauts
     * du moteur et surcharges de l'administrateur compris}
     */
    default java.util.List<RegistryEntry> materials() {
        return java.util.List.of();
    }

    /** {@return les profils de pneu résolus (ADR-191 D4), dans l'ordre des identifiants, surcharges comprises} */
    default java.util.List<RegistryEntry> tires() {
        return java.util.List.of();
    }

    /** {@return les groupes de collision que les mods déclarent (ADR-191 D4), dans l'ordre de leurs identifiants} */
    default java.util.List<CollisionGroup> collisionGroups() {
        return java.util.List.of();
    }
}
