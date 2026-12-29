package dev.axion.api.input;

import dev.axion.api.Experimental;
import java.util.Optional;
import net.minecraft.network.chat.Component;

/**
 * Une source d'entrées pour les véhicules : ce qu'un mod rapporte à AXION de ce que le joueur assis commande.
 *
 * <p><strong>AXION ne fournit aucune touche.</strong> Un mod ajoute ses propres {@code KeyMapping}, comme dans tout mod
 * Minecraft — c'est lui qui choisit leurs touches, leur catégorie et leurs libellés —, et les lie au moteur par un
 * fournisseur : à chaque tick du client, le moteur le questionne, et il remplit la trame ({@link InputFrame}) de ce que
 * ses touches (ou sa manette, ou un script) commandent. Le jeu de base ne livre ainsi aucune touche de véhicule :
 * sans fournisseur, un siège ne reçoit que les touches de déplacement du joueur.
 *
 * <p>Un mod l'enregistre pendant sa phase d'enregistrement
 * ({@link dev.axion.api.content.ContentRegistrar#registerInputProvider}). Un mod peut en enregistrer plusieurs ; tous
 * ceux de tous les mods sont questionnés, dans l'ordre de leur identifiant, et leurs trames se fusionnent
 * ({@link InputFrame#merge}). Un serveur dédié ne les appelle jamais : seul le client commande.
 *
 * <p><strong>Thread :</strong> le thread du client, une fois par tick, en fin de tick, que le joueur soit assis ou non
 * — de sorte qu'un appui compté par une touche ne s'accumule pas hors d'un siège. <strong>Coût :</strong> à tenir en
 * quelques microsecondes ; il est appelé vingt fois par seconde, sur le thread du jeu. <strong>Échec :</strong> une
 * exception lève une faute : la trame de ce tick est ignorée, l'exception est consignée avec le nom du mod, et
 * {@code content.listener_strikes} fautes de suite (20 par défaut) désactivent le fournisseur pour la session
 * ({@code E-1012}) ; un rechargement du contenu ({@code /axion dev reload}) le rend. Le moteur ne retient rien d'un
 * fournisseur que le contenu rechargé n'enregistre plus.
 *
 * <p><strong>Les appuis ne se comptent qu'une fois.</strong> Un fournisseur rapporte les appuis survenus depuis son appel
 * précédent, pas l'état d'une touche : avec un {@code KeyMapping}, une boucle sur {@code consumeClick()} les compte et
 * les consomme. Une touche tenue, elle, se rapporte à chaque tick où elle l'est.
 */
@Experimental
@FunctionalInterface
public interface InputProvider {

    /**
     * Remplit la trame de ce tick avec ce que le joueur commande.
     *
     * <p>La trame arrive neutre ; le fournisseur n'y écrit que ce qui ne l'est pas. Il ne la garde pas : elle sert à
     * d'autres fournisseurs, et le moteur la relit après leur retour.
     *
     * @param frame la trame de ce tick, neutre à l'appel
     */
    void read(InputFrame frame);

    /**
     * {@return le nom lisible de la touche qui tient une commande générique, pour la ligne d'aide qu'un siège affiche en
     * s'asseyant : « G : Contact » — le libellé vient de la definition, le nom de la touche du mod} Vide si ce fournisseur
     * n'a pas de touche pour elle : le moteur interroge alors le suivant, puis écrit le numéro de la commande.
     *
     * <p>Thread : celui du client. Coût : négligeable ; appelé à chaque siège pris.
     *
     * @param command le numéro de la commande, de 1 à {@value InputFrame#COMMANDS}
     */
    default Optional<Component> commandKey(int command) {
        return Optional.empty();
    }

    /**
     * {@return le nom lisible de la touche d'une action à appui} Vide s'il n'en a pas : le moteur interroge alors le
     * fournisseur suivant, et n'écrit rien de cette touche si aucun n'en a. Un siège dont la souris propose plusieurs
     * modes la montre dans sa ligne d'aide.
     *
     * <p>Thread : celui du client. Coût : négligeable.
     *
     * @param action l'action
     */
    default Optional<Component> actionKey(InputAction action) {
        return Optional.empty();
    }

    /**
     * {@return le nom lisible de la touche du regard libre} Vide s'il n'en a pas : le moteur interroge alors le
     * fournisseur suivant. Un siège à la souris la montre dans sa ligne d'aide.
     *
     * <p>Thread : celui du client. Coût : négligeable.
     */
    default Optional<Component> freeLookKey() {
        return Optional.empty();
    }
}
