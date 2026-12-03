package dev.axion.api.content;

import dev.axion.api.Experimental;
import java.util.Objects;
import java.util.Optional;

/**
 * Une section d'extension d'une definition (ADR-190 D4, CAP-11) : une entrée de {@code custom}, à la racine ou, au
 * schéma 10, dans une pièce.
 *
 * <p>Elle appartient au mod que sa clé nomme : la clé {@code garage}, ou {@code garage:serrure}, est au mod
 * {@code garage}.
 *
 * @param definitionId identifiant de la definition, {@code <ns>:<chemin>}
 * @param part nom de la pièce qui la porte, vide à la racine
 * @param key sa clé dans {@code custom}
 * @param value sa valeur JSON : une {@code Map<String, Object>} dans l'ordre du document, une {@code List<Object>},
 *     un {@code Double}, un {@code String}, un {@code Boolean} ou {@code null} ; non modifiable
 */
@Experimental
public record DefinitionSection(String definitionId, Optional<String> part, String key, Object value) {

    /**
     * Refuse un champ absent ; la valeur {@code null} est le {@code null} de JSON.
     *
     * @param definitionId identifiant de la definition
     * @param part nom de la pièce, vide à la racine
     * @param key la clé dans {@code custom}
     * @param value la valeur JSON
     * @throws NullPointerException si l'identifiant, la pièce ou la clé manquent
     */
    public DefinitionSection {
        Objects.requireNonNull(definitionId, "definitionId");
        Objects.requireNonNull(part, "part");
        Objects.requireNonNull(key, "key");
    }
}
