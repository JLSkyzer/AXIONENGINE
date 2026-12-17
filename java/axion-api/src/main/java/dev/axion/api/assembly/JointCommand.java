package dev.axion.api.assembly;

import dev.axion.api.Experimental;
import java.util.Objects;
import java.util.OptionalDouble;

/**
 * Une commande d'un moteur de joint (CAP-77, ADR-216 D2). Chaque grandeur présente est commandée ; une grandeur absente
 * reste à ce qui la commande sous elle — source déclarée, sinon valeur de la definition. La priorité se juge grandeur
 * par grandeur : contrôleur, puis API, puis source, puis valeur déclarée.
 *
 * @param target cible d'un servo, en radians pour une rotation, en blocs pour une coulisse ; absente pour un moteur en
 *     vitesse
 * @param speed vitesse d'un moteur en vitesse, ou de la rampe d'un servo, en rad/s ou en blocs/s
 * @param maxForce couple maximal en N·m pour une rotation, force maximale en N pour une coulisse
 */
@Experimental
public record JointCommand(OptionalDouble target, OptionalDouble speed, OptionalDouble maxForce) {

    /**
     * Au moins une grandeur.
     *
     * @param target la cible, ou vide
     * @param speed la vitesse, ou vide
     * @param maxForce la force maximale, ou vide
     * @throws IllegalArgumentException si les trois sont vides
     * @throws NullPointerException si l'une est {@code null}
     */
    public JointCommand {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(speed, "speed");
        Objects.requireNonNull(maxForce, "maxForce");
        if (target.isEmpty() && speed.isEmpty() && maxForce.isEmpty()) {
            throw new IllegalArgumentException("une commande de joint commande au moins une grandeur");
        }
    }

    /**
     * {@return une commande de la seule cible d'un servo}
     *
     * @param value en radians ou en blocs
     */
    public static JointCommand target(double value) {
        return new JointCommand(OptionalDouble.of(value), OptionalDouble.empty(), OptionalDouble.empty());
    }

    /**
     * {@return une commande de la seule vitesse}
     *
     * @param value en rad/s ou en blocs/s
     */
    public static JointCommand speed(double value) {
        return new JointCommand(OptionalDouble.empty(), OptionalDouble.of(value), OptionalDouble.empty());
    }

    /**
     * {@return une commande de la seule force maximale}
     *
     * @param value en N·m ou en N
     */
    public static JointCommand maxForce(double value) {
        return new JointCommand(OptionalDouble.empty(), OptionalDouble.empty(), OptionalDouble.of(value));
    }

    /**
     * {@return cette commande, avec cette cible}
     *
     * @param value en radians ou en blocs
     */
    public JointCommand withTarget(double value) {
        return new JointCommand(OptionalDouble.of(value), speed, maxForce);
    }

    /**
     * {@return cette commande, avec cette vitesse}
     *
     * @param value en rad/s ou en blocs/s
     */
    public JointCommand withSpeed(double value) {
        return new JointCommand(target, OptionalDouble.of(value), maxForce);
    }

    /**
     * {@return cette commande, avec cette force maximale}
     *
     * @param value en N·m ou en N
     */
    public JointCommand withMaxForce(double value) {
        return new JointCommand(target, speed, OptionalDouble.of(value));
    }
}
