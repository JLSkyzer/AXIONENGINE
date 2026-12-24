package dev.axion.api.vehicle;

import dev.axion.api.Experimental;
import java.util.List;
import java.util.Optional;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;

/**
 * Les pattes d'un marcheur au début d'un tick (ADR-219 D9, CAP-64) : les mêmes valeurs que les sources
 * {@code legs.gait}, {@code legs.speed} et {@code leg.<nom>.*}, typées.
 *
 * @param gait le nom de l'allure tenue ; vide si le marcheur n'en déclare pas, ou si le moteur n'en a pas choisi
 * @param speed sa vitesse au sol, en m/s
 * @param legs ses pattes, dans l'ordre de {@code vehicle.legs.list}
 */
@Experimental
public record LegsView(Optional<String> gait, double speed, List<LegView> legs) {

    /**
     * Copie la liste.
     *
     * @param gait le nom de l'allure tenue ; vide sans allure
     * @param speed sa vitesse au sol, en m/s
     * @param legs ses pattes, dans l'ordre de la definition
     */
    public LegsView {
        legs = List.copyOf(legs);
    }

    /**
     * {@return la patte de ce nom}
     *
     * @param name son nom dans {@code vehicle.legs.list}
     * @throws IllegalArgumentException si le véhicule n'a pas de patte de ce nom
     */
    public LegView leg(String name) {
        for (LegView leg : legs) {
            if (leg.name().equals(name)) {
                return leg;
            }
        }
        throw new IllegalArgumentException("patte « " + name + " » inconnue de ce véhicule ; il a : "
                + String.join(", ", legs.stream().map(LegView::name).toList()));
    }

    /**
     * Une patte au début du tick.
     *
     * @param name son nom
     * @param onGround son pied est posé : il porte le marcheur, ou le toucherait
     * @param phase sa phase dans le cycle de l'allure, dans [0, 1)
     * @param target le point du monde où son pied va se poser, ou s'est posé ; vide si ce côté ne le connaît pas
     * @param surface l'identifiant du matériau physique que touche son pied, celui d'AXION ou d'un addon ; vide en l'air,
     *     ou sur un sol qui n'en déclare pas
     */
    @Experimental
    public record LegView(String name, boolean onGround, double phase, Optional<Vec3> target,
            Optional<ResourceLocation> surface) {

        /**
         * Une patte dont ni la cible ni le sol ne sont connus.
         *
         * @param name son nom
         * @param onGround son pied est posé
         * @param phase sa phase dans le cycle de l'allure, dans [0, 1)
         */
        public LegView(String name, boolean onGround, double phase) {
            this(name, onGround, phase, Optional.empty(), Optional.empty());
        }
    }
}
