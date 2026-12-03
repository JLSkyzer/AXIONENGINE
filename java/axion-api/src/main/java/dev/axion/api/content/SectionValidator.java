package dev.axion.api.content;

import dev.axion.api.Experimental;
import java.util.Optional;

/**
 * Juge les sections d'extension d'un mod ({@link ContentRegistrar#registerDefinitionSection}, ADR-190 D4).
 *
 * <p>Au chargement d'une definition, chaque section du mod — racine puis pièces — lui est donnée. Un refus refuse la
 * definition entière, avec le chemin de la section, le mod et la cause ; une exception ou une réponse {@code null}
 * la refuse de même, sans arrêter le chargement.
 *
 * <p>Thread : celui qui charge les definitions. Il ne lit que la section qu'on lui donne : il juge de même sur le
 * serveur, chez le client et hors jeu.
 */
@Experimental
@FunctionalInterface
public interface SectionValidator {

    /**
     * {@return la cause du refus de la section, vide si elle est admise}
     *
     * @param section la section à juger
     */
    Optional<String> refusal(DefinitionSection section);
}
