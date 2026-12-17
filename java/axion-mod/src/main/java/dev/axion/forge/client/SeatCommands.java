package dev.axion.forge.client;

import dev.axion.definition.Seating;
import dev.axion.forge.AxionEntity;
import java.util.List;
import java.util.function.IntFunction;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/**
 * Ce que font les commandes génériques au siège que le joueur vient de prendre (ADR-163 D2, axe Présentation) : une
 * ligne dans la barre d'action, chaque commande avec la touche que le joueur lui a donnée et le libellé que la
 * definition déclare — une clé de traduction —, ou son nom générique sans libellé ; puis chaque axe (ADR-208), la
 * touche qui le monte, celle qui le descend et son nom — pour un axe à la souris, la direction de la souris, et en fin
 * de ligne la touche du regard libre (D4). Une fois par siège pris. Client seul, thread du client.
 */
final class SeatCommands {

    private static int shownAssembly = -1;
    private static int shownSeat = -1;

    private SeatCommands() {}

    /** Le joueur n'est plus assis : le prochain siège qu'il prendra se montrera. */
    static void forget() {
        shownAssembly = -1;
        shownSeat = -1;
    }

    /**
     * Montre les commandes du siège, s'il vient d'être pris.
     *
     * @param player le joueur
     * @param assembly l'assembly où il est assis
     * @param seat le rang de son siège, {@code -1} sans
     */
    static void show(LocalPlayer player, AxionEntity assembly, int seat) {
        if (seat < 0 || (assembly.getId() == shownAssembly && seat == shownSeat)) {
            return;
        }
        List<Seating.Binding> bindings = assembly.seatBindings(seat);
        shownAssembly = assembly.getId();
        shownSeat = seat;
        List<Seating.Axis> axes = assembly.seatAxes(seat);
        if (!bindings.isEmpty() || !axes.isEmpty()) {
            player.displayClientMessage(line(bindings, axes,
                    command -> VehicleKeys.COMMANDS.get(command - 1).getTranslatedKeyMessage(),
                    VehicleKeys.FREE_LOOK.getTranslatedKeyMessage()), true);
        }
    }

    /**
     * {@return la ligne du siège : « touche : libellé » par commande, puis « touche / touche : libellé » par axe, ou
     * « souris : libellé » — le nom de l'axe sans libellé —, séparés ; la touche du regard libre suit s'il y a un axe à
     * la souris}
     *
     * @param bindings les commandes liées
     * @param axes les axes
     * @param key le nom de la touche d'une commande, de 1 à 16
     * @param freeLook le nom de la touche du regard libre
     */
    static Component line(List<Seating.Binding> bindings, List<Seating.Axis> axes, IntFunction<Component> key,
            Component freeLook) {
        MutableComponent line = Component.empty();
        for (Seating.Binding binding : bindings) {
            separate(line).append(key.apply(binding.command()))
                    .append(" : ")
                    .append(Component.translatable(binding.label() != null
                            ? binding.label()
                            : "key.axion.command_" + binding.command()));
        }
        boolean mouse = false;
        for (Seating.Axis axis : axes) {
            separate(line);
            if (axis.source() != null) {
                mouse = true;
                line.append(Component.translatable("axion.seat." + axis.source().key()));
            }
            if (axis.up() > 0) {
                line.append(key.apply(axis.up()));
            }
            if (axis.up() > 0 && axis.down() > 0) {
                line.append(" / ");
            }
            if (axis.down() > 0) {
                line.append(key.apply(axis.down()));
            }
            line.append(" : ").append(axis.label() != null
                    ? Component.translatable(axis.label())
                    : Component.literal(axis.name()));
        }
        if (mouse) {
            separate(line).append(freeLook).append(" : ").append(Component.translatable("key.axion.free_look"));
        }
        return line;
    }

    private static MutableComponent separate(MutableComponent line) {
        if (!line.getSiblings().isEmpty()) {
            line.append("   ");
        }
        return line;
    }
}
