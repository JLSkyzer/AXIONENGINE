package dev.axion.api.assembly;

import dev.axion.api.Experimental;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;

/**
 * Un joint d'une assembly à un instant (CAP-77, ADR-216 D2). Une grandeur que ce côté ne connaît pas vaut {@code NaN}.
 *
 * @param name son nom dans {@code joints} de la definition
 * @param type son type
 * @param position angle en radians d'une rotation, abscisse en blocs d'une coulisse (ADR-204 D5)
 * @param velocity sa vitesse, en rad/s ou en blocs/s
 * @param force la force qu'il transmet, en newtons
 * @param torque le couple qu'il transmet, en newtons-mètres
 * @param broken il est rompu
 * @param jammed il est grippé
 * @param setpoint la consigne que son moteur applique ; vide pour un joint sans moteur commandé, ou rompu, ou que ce
 *     côté ne connaît pas : le serveur et le conducteur qui prédit la connaissent
 */
@Experimental
public record JointView(String name, Type type, double position, double velocity, double force, double torque,
        boolean broken, boolean jammed, Optional<Setpoint> setpoint) {

    /** Les types de joint d'une definition. */
    public enum Type {
        /** Soude ses deux corps. */
        FIXED,
        /** Rotation autour d'un axe. */
        REVOLUTE,
        /** Coulisse le long d'un axe. */
        PRISMATIC,
        /** Rotule. */
        SPHERICAL,
        /** Axes libres, bloqués ou limités un à un. */
        GENERIC,
        /** Corde. */
        ROPE,
        /** Ressort. */
        SPRING
    }

    /**
     * La consigne appliquée par le moteur, après priorités et bornes.
     *
     * @param target cible d'un servo, en radians ou en blocs ; vide pour un moteur en vitesse
     * @param speed vitesse commandée, ou vitesse de la rampe d'un servo
     * @param maxForce couple ou force maximale
     */
    public record Setpoint(OptionalDouble target, double speed, double maxForce) {

        /**
         * Refuse une cible absente passée en {@code null}.
         *
         * @param target la cible, ou vide
         * @param speed la vitesse
         * @param maxForce la force maximale
         * @throws NullPointerException si la cible est {@code null}
         */
        public Setpoint {
            Objects.requireNonNull(target, "target");
        }
    }

    /**
     * Refuse un nom, un type ou une consigne {@code null}.
     *
     * @param name le nom
     * @param type le type
     * @param position la position
     * @param velocity la vitesse
     * @param force la force
     * @param torque le couple
     * @param broken rompu
     * @param jammed grippé
     * @param setpoint la consigne, ou vide
     * @throws NullPointerException si le nom, le type ou la consigne est {@code null}
     */
    public JointView {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(setpoint, "setpoint");
    }
}
