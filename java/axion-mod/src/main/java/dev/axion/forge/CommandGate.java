package dev.axion.forge;

import dev.axion.content.ContentRegistry.ListenerEntry;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import net.minecraft.commands.CommandSourceStack;

/**
 * Qui peut lancer les commandes d'AXION (ADR-243 D12). Les autorisateurs que les mods ont enregistrés répondent d'abord, dans
 * l'ordre ; le premier avis l'emporte. Sans avis, le niveau 2 des permissions de Forge décide. L'accès à l'arbre ({@code
 * axion}) se juge de la même façon que ses branches : un mod de rangs qui donne {@code sim} à un joueur lui donne aussi
 * l'entrée.
 */
final class CommandGate {

    /** Le niveau de permission des opérateurs, celui qui décide quand aucun autorisateur n'a d'avis. */
    static final int OPERATOR = 2;

    private CommandGate() {}

    /**
     * {@return vrai si cette source peut lancer cette commande}
     *
     * @param source ce qui lance la commande
     * @param command la commande, par son premier mot après {@code /axion}, ou {@code axion} pour l'arbre
     */
    static boolean allowed(CommandSourceStack source, String command) {
        List<Supplier<Optional<Boolean>>> opinions = new ArrayList<>();
        for (ListenerEntry<dev.axion.api.content.CommandAuthorizer> entry : ContentListeners.commandAuthorizers()) {
            opinions.add(() -> ContentListeners.call(entry.listener(), entry.modId(),
                    "l'autorisation de la commande « " + command + " »", () -> entry.listener().allow(source, command),
                    Optional.empty()));
        }
        return decide(opinions, () -> source.hasPermission(OPERATOR));
    }

    /**
     * La règle, sans Minecraft : le premier avis, dans l'ordre ; sans avis, ce que décident les permissions de Forge. Les avis
     * qui suivent le premier ne sont pas demandés.
     *
     * @param opinions les avis des autorisateurs, dans l'ordre ; un avis {@code null} ou vide est « pas d'avis »
     * @param fallback ce que décident les permissions de Forge, demandé seulement sans avis
     * @return vrai si la commande est permise
     */
    static boolean decide(List<Supplier<Optional<Boolean>>> opinions, Supplier<Boolean> fallback) {
        for (Supplier<Optional<Boolean>> opinion : opinions) {
            Optional<Boolean> answer = opinion.get();
            if (answer != null && answer.isPresent()) {
                return answer.get();
            }
        }
        return fallback.get();
    }
}
