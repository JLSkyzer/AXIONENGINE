package dev.axion.api.damage;

import dev.axion.api.Experimental;

/**
 * L'état d'une part d'assembly (ADR-243 D6) : son nom dans la definition, sa santé, son étape.
 *
 * @param name le nom de la part
 * @param rank son rang dans la section {@code damage} de la definition
 * @param health sa santé, de 0 (détruite) à 1 (intacte)
 * @param stage son étape : 0 intacte, 1 éraflée, 2 abîmée, 3 lourde, 4 détruite, 5 détachée
 */
@Experimental
public record PartView(String name, int rank, float health, int stage) {}
