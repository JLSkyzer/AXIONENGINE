package dev.axion.api.content;

import dev.axion.api.Experimental;
import java.util.Optional;
import net.minecraft.commands.CommandSourceStack;

/**
 * Dit qui peut lancer les commandes d'AXION (ADR-243 D12) : un mod de rangs ou de permissions, ou un serveur qui a ses propres
 * règles, répond à la place du niveau d'opérateur de Minecraft. Un mod l'enregistre avec {@link
 * ContentRegistrar#registerCommandAuthorizer} ; AXION l'appelle sur le thread autoritatif, à chaque fois qu'un joueur écrit ou
 * complète une commande.
 *
 * <p>Il est <strong>facultatif</strong> : sans autorisateur, ou quand tous répondent « pas d'avis » ({@link Optional#empty()}),
 * c'est le niveau 2 des permissions de Forge qui décide, comme avant. AXION ne dépend d'aucun mod de rangs ; c'est au mod de rangs
 * ou à un petit mod de liaison d'écrire cet adaptateur.
 *
 * <p>Une exception est journalisée en nommant le mod et vaut « pas d'avis » ; {@code content.listener_strikes} exceptions de
 * suite désactivent l'autorisateur pour la session ({@code E-1012}).
 */
@Experimental
@FunctionalInterface
public interface CommandAuthorizer {

    /**
     * Répond pour une commande.
     *
     * @param source ce qui lance la commande : un joueur, la console, un bloc de commande
     * @param command la commande, par son premier mot après {@code /axion} : {@code sim}, {@code damage}, {@code repair},
     *     {@code deform} ; {@code axion} pour toute autre, et pour l'accès à l'arbre lui-même
     * @return {@code true} pour autoriser, {@code false} pour refuser, vide pour laisser les autres et les permissions de Forge
     *     répondre
     */
    Optional<Boolean> allow(CommandSourceStack source, String command);
}
