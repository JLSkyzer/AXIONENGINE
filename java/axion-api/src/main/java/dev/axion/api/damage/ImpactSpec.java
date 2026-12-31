package dev.axion.api.damage;

import dev.axion.api.Stable;

import net.minecraft.world.phys.Vec3;

/**
 * Description d'un impact physique (§23.2).
 *
 * <p>Un {@code ImpactSpec} se construit par son {@link Builder}, dont {@link
 * Builder#build()} <strong>valide et borne</strong> toutes les valeurs (R-1762) :
 * un mod tiers ne peut pas injecter une énergie aberrante.
 */
@Stable
public interface ImpactSpec {

    /**
     * {@return un constructeur d'impact vierge}
     *
     * <p>Effet : alloue un constructeur. Thread : quelconque. Coût : négligeable.
     * Échec : lève {@link IllegalStateException} si AXION est indisponible.
     */
    static Builder builder() {
        return ImpactSpecProvider.newBuilder();
    }

    /**
     * {@return l'entité auteur de l'impact, vide sans} Elle voyage jusqu'aux clients, au journal des gros dégâts et à
     * {@link DamageEvent#author()} : c'est elle qu'un mod d'armes ou de rangs tient pour responsable.
     */
    default java.util.Optional<net.minecraft.world.entity.Entity> author() {
        return java.util.Optional.empty();
    }

    /**
     * Constructeur d'un {@link ImpactSpec}.
     *
     * <p>Chaque méthode rend le constructeur pour l'enchaînement. Thread :
     * quelconque jusqu'à {@link #build()}. Coût : négligeable.
     */
    interface Builder {

        /**
         * @param worldPoint point d'impact monde
         * @return ce constructeur
         */
        Builder point(Vec3 worldPoint);

        /**
         * @param worldNormal normale de contact monde
         * @return ce constructeur
         */
        Builder normal(Vec3 worldNormal);

        /**
         * @param joules énergie de l'impact, en joules
         * @return ce constructeur
         */
        Builder energy(float joules);

        /**
         * Facultative : sans elle, le moteur la déduit du creux.
         *
         * @param squareMeters aire de contact, en mètres carrés
         * @return ce constructeur
         */
        Builder area(float squareMeters);

        /**
         * Facultative.
         *
         * @param kg masse effective, en kilogrammes
         * @return ce constructeur
         */
        Builder effectiveMass(float kg);

        /**
         * @param flags nature de l'impact
         * @return ce constructeur
         */
        Builder flags(ImpactFlag... flags);

        /**
         * Facultative.
         *
         * @param src origine de l'impact
         * @return ce constructeur
         */
        Builder source(ImpactSource src);

        /**
         * @param author l'entité auteur de l'impact, ou {@code null} sans auteur
         * @return ce constructeur
         */
        default Builder author(net.minecraft.world.entity.Entity author) {
            throw new UnsupportedOperationException("author : ce constructeur ne retient pas d'auteur");
        }

        /**
         * {@return l'impact construit, validé et borné}
         *
         * <p>Effet : fige l'impact. Thread : quelconque. Coût : négligeable.
         * Échec : lève {@link IllegalArgumentException} si le point, la normale ou
         * l'énergie manque, ou si une valeur est hors bornes (R-1762).
         */
        ImpactSpec build();
    }
}
