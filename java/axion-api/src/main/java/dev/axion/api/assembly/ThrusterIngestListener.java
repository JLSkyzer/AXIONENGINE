package dev.axion.api.assembly;

import dev.axion.api.Experimental;
import net.minecraft.world.entity.Entity;

/**
 * Suit, au serveur, ce que l'aspiration d'un propulseur avale (ADR-214 D9, CAP-92) : une entité ou un item que le cône
 * d'{@code intake} a tiré jusqu'au disque d'entrée. Un mod l'enregistre avec
 * {@link dev.axion.api.content.ContentRegistrar#registerThrusterIngestListener} ; AXION l'appelle sur le thread
 * autoritatif, dans l'ordre des mods puis de leur enregistrement.
 *
 * <p>Avant les dégâts d'AXION (CAP-94, jalon M7), rien n'est détruit : un item avalé traverse et ressort derrière, à la
 * vitesse du jet ({@code intake.exhaust_speed}) ; un être vivant avalé est retenu à l'entrée, sans dommage. Un écouteur
 * qui refuse l'avalement ({@link #ingesting}) laisse l'entité tirée mais non avalée : un mod qui décide de blesser, de
 * détruire ou de rendre autre chose le fait ici, et refuse. Ce n'est pas prédit : ce sont des entités de Minecraft.
 *
 * <p>Une exception est journalisée en nommant son mod ; au bout de {@code content.listener_strikes} exceptions de suite,
 * l'écouteur est désactivé pour la session.
 */
@Experimental
public interface ThrusterIngestListener {

    /**
     * Une entité atteint l'entrée d'un propulseur qui aspire.
     *
     * @param assembly l'assembly dont le propulseur aspire
     * @param thruster le nom du propulseur, celui de {@code propulsion.thrusters}
     * @param entity l'entité, ou l'item, que le cône a tirée
     * @return vrai pour refuser l'avalement : l'entité reste tirée, sans traverser ; faux par défaut
     */
    default boolean ingesting(Assembly assembly, String thruster, Entity entity) {
        return false;
    }
}
