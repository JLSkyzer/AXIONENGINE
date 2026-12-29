package dev.axion.api.damage;

import dev.axion.api.Experimental;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Une ligne du journal des gros dégâts (ADR-243 D7) : une part qui a absorbé plus que {@code damage.log_threshold_energy}. Le
 * journal du serveur, {@code /axion damage log} et {@link DamageListener#heavyDamage} disent la même chose.
 *
 * @param tick le tick du serveur
 * @param dimension la dimension de l'assembly
 * @param assembly l'identifiant de l'assembly
 * @param definition l'identifiant de sa definition
 * @param part le nom de la part
 * @param energy l'énergie absorbée par la part à ce tick, en joules
 * @param stageFrom l'étape avant
 * @param stageTo l'étape après
 * @param health la santé après, de 0 à 1
 * @param author l'entité auteur du coup, vide sans
 */
@Experimental
public record DamageRecord(long tick, String dimension, UUID assembly, String definition, String part, float energy,
        int stageFrom, int stageTo, float health, Optional<UUID> author) {

    /**
     * Valide ses composants.
     *
     * @param tick le tick du serveur
     * @param dimension la dimension de l'assembly
     * @param assembly l'identifiant de l'assembly
     * @param definition l'identifiant de sa definition
     * @param part le nom de la part
     * @param energy l'énergie absorbée par la part à ce tick, en joules
     * @param stageFrom l'étape avant
     * @param stageTo l'étape après
     * @param health la santé après, de 0 à 1
     * @param author l'entité auteur du coup, vide sans
     * @throws NullPointerException si un texte, l'identifiant ou l'auteur est {@code null}
     */
    public DamageRecord {
        Objects.requireNonNull(dimension, "dimension");
        Objects.requireNonNull(assembly, "assembly");
        Objects.requireNonNull(definition, "definition");
        Objects.requireNonNull(part, "part");
        Objects.requireNonNull(author, "author");
    }
}
