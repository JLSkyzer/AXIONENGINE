package dev.axion.api.content;

import dev.axion.api.Experimental;
import java.util.Map;
import java.util.Objects;

/**
 * Une entrée résolue d'un registre de contenu (ADR-191 D4, CAP-11) : un matériau physique ou un pneu, avec les valeurs
 * qu'AXION applique — parents hérités, valeurs par défaut et surcharges de l'administrateur comprises.
 *
 * @param id identifiant, tel qu'une definition le nomme
 * @param values ses valeurs sous les clés de son fichier : un {@code Double}, un {@code String}, une {@code List<String>}
 *     ou une {@code Map<String, Object>} ; non modifiable
 */
@Experimental
public record RegistryEntry(String id, Map<String, Object> values) {

    /**
     * Refuse un champ absent.
     *
     * @param id voir le composant
     * @param values voir le composant
     * @throws NullPointerException si un champ ou un élément manque
     */
    public RegistryEntry {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(values, "values");
    }
}
