package dev.axion.diag;

import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Quel mod a appelé AXION (ADR-190, axe Propriété) : le premier de la pile qui n'est ni le jeu, ni Forge, ni AXION.
 * Forge nomme le module de chaque JAR de mod d'après le premier modId qu'il déclare. Logique pure.
 */
public final class CallerMods {

    private static final Set<String> NOT_A_CALLER = Set.of("axion", "minecraft", "forge");

    private CallerMods() {}

    /**
     * {@return le premier module de la pile qui est celui d'un mod, vide sans}
     *
     * @param modules le nom du module de chaque appelant, du plus proche au plus lointain ; {@code null} sans module nommé
     * @param loaded dit si un nom est celui d'un mod chargé
     */
    public static Optional<String> first(Stream<String> modules, Predicate<String> loaded) {
        return modules.filter(Objects::nonNull).filter(name -> !NOT_A_CALLER.contains(name)).filter(loaded).findFirst();
    }
}
