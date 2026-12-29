package dev.axion.forge.client;

import dev.axion.definition.SeatMouse;
import dev.axion.definition.Seating;
import dev.axion.api.input.InputAction;
import dev.axion.forge.AxionEntity;
import dev.axion.input.InputProviders;
import java.util.List;
import java.util.function.IntFunction;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/**
 * Ce que font les commandes génériques au siège que le joueur vient de prendre (ADR-163 D2, axe Présentation) : une
 * ligne dans la barre d'action, chaque commande avec la touche que le mod du joueur lui a donnée — AXION n'en fournit
 * aucune : c'est le nom que sa source d'entrées dit, ou le numéro de la commande — et le libellé que la definition
 * déclare — une clé de traduction —, ou son nom générique sans libellé ; puis chaque axe (ADR-208), la touche qui le
 * monte, celle qui le descend et son nom — pour un axe à la souris, la direction de la souris, et en fin de ligne la
 * touche du regard libre (D4), quand une source d'entrées en nomme une. Une fois par siège pris. Client seul, thread du
 * client.
 */
final class SeatCommands {

    private static int shownAssembly = -1;
    private static int shownSeat = -1;

    private SeatCommands() {}

    /** La position de chaque axe du siège au dernier tick, lue pour ses compensations ; vide avant la première lecture. */
    private static double[] trims = new double[0];

    /** Le joueur n'est plus assis : le prochain siège qu'il prendra se montrera. */
    static void forget() {
        trims = new double[0];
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
        trims = new double[0];
        List<Seating.Axis> axes = assembly.seatAxes(seat);
        Seating.Seat declared = assembly.declaredSeat(seat);
        SeatMouse mouse = declared == null ? null : declared.mouse();
        if (!bindings.isEmpty() || !axes.isEmpty() || mouse != null) {
            InputProviders providers = InputProviders.client();
            MutableComponent line = line(bindings, axes,
                    command -> providers.commandKey(command).orElseGet(() -> Component.literal(
                            Integer.toString(command))),
                    providers.freeLookKey().orElse(null));
            if (mouse != null) {
                mouse(line, mouse.modes(), providers.actionKey(InputAction.MOUSE_MODE).orElse(null));
            }
            player.displayClientMessage(line, true);
        }
    }

    /**
     * Montre une compensation dans la barre d'action chaque fois qu'elle bouge : sans jauge déclarée, le pilote devrait
     * sinon deviner son réglage à l'assiette de l'engin.
     *
     * @param player le joueur
     * @param assembly l'assembly où il est assis
     * @param seat le rang de son siège, {@code -1} sans
     */
    static void showTrim(LocalPlayer player, AxionEntity assembly, int seat) {
        List<Seating.Axis> axes = assembly.seatAxes(seat);
        if (axes.stream().noneMatch(axis -> axis.mode() == Seating.AxisMode.TRIM)) {
            return;
        }
        float[] values = assembly.renderPose(1f).variables().values();
        boolean known = trims.length == axes.size();
        double[] next = new double[axes.size()];
        for (int rank = 0; rank < next.length; rank++) {
            Seating.Axis axis = axes.get(rank);
            if (axis.variable() >= values.length) {
                // Avant le premier état reçu.
                return;
            }
            next[rank] = values[axis.variable()];
            if (known && axis.mode() == Seating.AxisMode.TRIM && percent(next[rank]) != percent(trims[rank])) {
                player.displayClientMessage(trim(axis, next[rank]), true);
            }
        }
        trims = next;
    }

    private static long percent(double position) {
        return Math.round(position * 100.0);
    }

    /**
     * {@return « libellé : +12 % », la position d'une compensation en part de la course de l'entrée}
     *
     * @param axis la compensation
     * @param position sa position
     */
    static Component trim(Seating.Axis axis, double position) {
        long percent = percent(position);
        return Component.empty().append(name(axis)).append(" : " + (percent > 0 ? "+" : "") + percent + " %");
    }

    private static Component name(Seating.Axis axis) {
        return axis.label() != null ? Component.translatable(axis.label()) : Component.literal(axis.name());
    }

    /**
     * {@return la ligne du siège : « touche : libellé » par commande, puis « touche / touche : libellé » par axe, ou
     * « souris : libellé » — le nom de l'axe sans libellé —, séparés ; la touche du regard libre suit s'il y a un axe à
     * la souris}
     *
     * @param bindings les commandes liées
     * @param axes les axes
     * @param key le nom de la touche d'une commande, de 1 à 16
     * @param freeLook le nom de la touche du regard libre, {@code null} si aucune source d'entrées n'en nomme
     */
    static MutableComponent line(List<Seating.Binding> bindings, List<Seating.Axis> axes, IntFunction<Component> key,
            Component freeLook) {
        MutableComponent line = Component.empty();
        for (Seating.Binding binding : bindings) {
            separate(line).append(key.apply(binding.command()))
                    .append(" : ")
                    .append(Component.translatable(binding.label() != null
                            ? binding.label()
                            : "axion.seat.command_" + binding.command()));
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
            if (axis.reset() > 0) {
                // La touche qui ramène la compensation au neutre.
                line.append(" (0 = ").append(key.apply(axis.reset())).append(")");
            }
            line.append(" : ").append(name(axis));
        }
        if (mouse && freeLook != null) {
            separate(line).append(freeLook).append(" : ").append(Component.translatable("axion.seat.free_look"));
        }
        return line;
    }

    /**
     * Ajoute à la ligne du siège les modes de la souris que sa touche fait défiler, ou le seul qu'il a.
     *
     * @param line la ligne
     * @param modes les modes du siège
     * @param key le nom de la touche, {@code null} si aucune source d'entrées n'en nomme : les modes se disent seuls
     */
    static void mouse(MutableComponent line, List<SeatMouse.Mode> modes, Component key) {
        separate(line);
        if (modes.size() > 1 && key != null) {
            line.append(key).append(" : ");
        }
        for (int rank = 0; rank < modes.size(); rank++) {
            line.append(rank == 0 ? "" : " / ").append(MousePilot.name(modes.get(rank)));
        }
    }

    private static MutableComponent separate(MutableComponent line) {
        if (!line.getSiblings().isEmpty()) {
            line.append("   ");
        }
        return line;
    }
}
