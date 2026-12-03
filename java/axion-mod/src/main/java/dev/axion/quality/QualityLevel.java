package dev.axion.quality;

import java.util.Locale;
import java.util.Optional;

/**
 * Les cinq niveaux de la table 24.2 (DM-18), de Q-0 à Q-4. Les options {@code quality.*} les nomment
 * {@code off}, {@code low}, {@code medium}, {@code high} et {@code ultra} ; {@code auto} n'en est pas un :
 * il laisse le gouverneur choisir.
 */
public enum QualityLevel {
    /** Q-0. */
    OFF,
    /** Q-1. */
    LOW,
    /** Q-2, le défaut de la table 24.2. */
    MEDIUM,
    /** Q-3. */
    HIGH,
    /** Q-4. */
    ULTRA;

    /** {@return la valeur de DM-18, de 0 à 4} */
    public int value() {
        return ordinal();
    }

    /** {@return le nom que les options et les commandes emploient} */
    public String token() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** {@return le niveau dit à l'utilisateur, comme {@code Q-2 (medium)}} */
    public String describe() {
        return "Q-" + ordinal() + " (" + token() + ")";
    }

    /**
     * {@return le niveau nommé, ou vide pour {@code auto} et pour tout autre mot}
     *
     * @param token le mot d'une option ou d'une commande
     */
    public static Optional<QualityLevel> parse(String token) {
        for (QualityLevel level : values()) {
            if (level.token().equals(token)) {
                return Optional.of(level);
            }
        }
        return Optional.empty();
    }
}
