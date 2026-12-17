package dev.axion.api.assembly;

import dev.axion.api.Experimental;
import java.util.List;
import java.util.Optional;

/**
 * Les joints d'une assembly et la commande de leurs moteurs (CAP-77, ADR-216 D2).
 *
 * <p>Un moteur se commande quand la definition lui déclare {@code max_force} et {@code max_speed}. {@link #drive} tient
 * une commande jusqu'à {@link #release} ; elle est sauvegardée avec l'assembly, par le nom du joint, et réveille
 * l'assembly quand la consigne change. Une grandeur que la commande ne porte pas reste à la source déclarée, sinon à la
 * valeur de la definition ; les sorties d'un contrôleur l'emportent, grandeur par grandeur. Les bornes sont les
 * paramètres {@code joint.<nom>.max_force} et {@code joint.<nom>.max_speed} de l'instance ({@link Parameters}).
 *
 * <p>Thread : autoritatif uniquement, en lecture comme en écriture ; ailleurs, {@link IllegalStateException} (R-1755).
 */
@Experimental
public interface Joints {

    /** Aucun joint : l'assembly d'une definition qui n'en déclare pas. */
    Joints NONE = new Joints() {
        @Override
        public List<String> names() {
            return List.of();
        }

        @Override
        public Optional<JointView> view(String name) {
            return Optional.empty();
        }

        @Override
        public JointResult drive(String name, JointCommand command) {
            return JointResult.UNKNOWN_JOINT;
        }

        @Override
        public JointResult release(String name) {
            return JointResult.UNKNOWN_JOINT;
        }
    };

    /** {@return les noms des joints de la definition, dans son ordre} */
    List<String> names();

    /**
     * {@return ce joint à cet instant ; vide si la definition ne le déclare pas}
     *
     * @param name son nom
     */
    Optional<JointView> view(String name);

    /**
     * Commande le moteur d'un joint. La commande remplace celle que l'API tenait sur ce joint.
     *
     * @param name le nom du joint
     * @param command les grandeurs commandées
     * @return ce qu'elle est devenue ; refusée, rien ne change
     */
    JointResult drive(String name, JointCommand command);

    /**
     * Rend le joint aux sources et à la definition.
     *
     * @param name le nom du joint
     * @return {@link JointResult#RELEASED}, {@link JointResult#NOT_HELD}, ou le refus
     */
    JointResult release(String name);
}
