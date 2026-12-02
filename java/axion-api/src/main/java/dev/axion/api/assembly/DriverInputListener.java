package dev.axion.api.assembly;

import dev.axion.api.Experimental;
import dev.axion.api.vehicle.DriverInput;
import net.minecraft.server.level.ServerPlayer;

/**
 * Observe, au serveur, ce que le conducteur d'une assembly commande (ADR-187 D3, CAP-11) : un limiteur, un frein de parc
 * automatique, un journal. Un mod l'enregistre avec
 * {@link dev.axion.api.content.ContentRegistrar#registerDriverInputListener} ; AXION l'appelle sur le thread autoritatif,
 * dans l'ordre des mods puis de leur enregistrement.
 *
 * <p>Il <b>observe</b> : pour agir sur le véhicule, un mod a déjà les contrôleurs et les variables (ADR-167), qui sont
 * prédits chez le conducteur — un écouteur qui modifierait l'entrée ne le serait pas, et le conducteur serait corrigé en
 * boucle. Une exception est journalisée en nommant son mod ; au bout de {@code content.listener_strikes} exceptions de
 * suite, l'écouteur est désactivé pour la session.
 */
@Experimental
public interface DriverInputListener {

    /**
     * L'entrée que le serveur applique au siège du conducteur vient de <b>changer</b> : une entrée identique à la
     * précédente n'est pas redite.
     *
     * @param assembly l'assembly
     * @param driver le joueur au siège conducteur
     * @param input la nouvelle entrée, telle que le serveur l'applique, bornée
     */
    default void driverInput(Assembly assembly, ServerPlayer driver, DriverInput input) {}
}
