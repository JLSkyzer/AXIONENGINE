package dev.axion.forge.client;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.axion.definition.Seating;
import java.util.List;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-208, tranche 3 : la montée dans un siège annonce les touches de ses commandes et de ses axes. */
class SeatCommandsTest {

    private static Seating.Axis axe(String nom, int monte, int descend) {
        return new Seating.Axis(nom, null, 0, Seating.AxisMode.PROGRESSIVE, -1, 1, 0, 1, 0, new double[0], monte,
                descend);
    }

    @Test
    @DisplayName("les commandes liées, puis chaque axe avec la touche qui le monte et celle qui le descend")
    void ligne() {
        Component ligne = SeatCommands.line(
                List.of(new Seating.Binding(1, "key.demo.phare", 0, Seating.Mode.TOGGLE, new double[] {0, 1})),
                List.of(axe("gaz", 2, 3), axe("aile", 9, 0), axe("frein", 0, 16)),
                commande -> Component.literal("T" + commande), Component.literal("Alt"));
        assertEquals("T1 : key.demo.phare   T2 / T3 : gaz   T9 : aile   T16 : frein", ligne.getString());
    }

    @Test
    @DisplayName("ADR-208, clôture : un axe qui a un libellé se dit dans la langue du joueur, pas par son nom")
    void libelle() {
        Seating.Axis gaz = new Seating.Axis("gaz", null, 0, Seating.AxisMode.PROGRESSIVE, -1, 1, 0, 1, 0,
                new double[0], 1, 2, null, 0.0, "demo.axe.gaz");
        Component ligne = SeatCommands.line(List.of(), List.of(gaz), commande -> Component.literal("T" + commande),
                Component.literal("Alt"));
        assertEquals("T1 / T2 : demo.axe.gaz", ligne.getString());
    }

    @Test
    @DisplayName("T-1184 : une compensation dit sa touche de remise à zéro, puis sa valeur en pour cent et avec son signe")
    void compensation() {
        Seating.Axis trim = new Seating.Axis("trim", Seating.Control.PITCH, 0, Seating.AxisMode.TRIM, -1, 1, 0, 1, 0,
                new double[0], 9, 10, null, 0.0, "demo.axe.trim", 11);
        Component ligne = SeatCommands.line(List.of(), List.of(trim), commande -> Component.literal("T" + commande),
                Component.literal("Alt"));
        assertEquals("T9 / T10 (0 = T11) : demo.axe.trim", ligne.getString());
        assertEquals("demo.axe.trim : +13 %", SeatCommands.trim(trim, 0.125).getString());
        assertEquals("demo.axe.trim : 0 %", SeatCommands.trim(trim, -0.001).getString());
        assertEquals("demo.axe.trim : -30 %", SeatCommands.trim(trim, -0.3).getString());
    }

    @Test
    @DisplayName("un siège sans commande liée annonce ses axes")
    void axesSeuls() {
        Component ligne = SeatCommands.line(List.of(), List.of(axe("gaz", 1, 2)),
                commande -> Component.literal("T" + commande), Component.literal("Alt"));
        assertEquals("T1 / T2 : gaz", ligne.getString(), "sans axe à la souris, pas de regard libre");
    }

    @Test
    @DisplayName("ADR-208 D4 : un axe à la souris dit sa direction, et la ligne finit par la touche du regard libre")
    void souris() {
        Seating.Axis lacet = new Seating.Axis("lacet", null, 0, Seating.AxisMode.PROGRESSIVE, -1, 1, 0, 0, 0,
                new double[0], 0, 0, Seating.Mouse.X, 0.01);
        Seating.Axis site = new Seating.Axis("site", null, 1, Seating.AxisMode.PROGRESSIVE, -1, 1, 0, 0, 0,
                new double[0], 0, 0, Seating.Mouse.Y, 0.01);
        Component ligne = SeatCommands.line(List.of(), List.of(lacet, site),
                commande -> Component.literal("T" + commande), Component.literal("Alt"));
        assertEquals("axion.seat.mouse_x : lacet   axion.seat.mouse_y : site   Alt : axion.seat.free_look",
                ligne.getString());
    }

    @Test
    @DisplayName("sans nom de touche pour le regard libre, la ligne ne l'annonce pas ; sans nom pour le mode de la souris, "
            + "les modes se disent seuls")
    void sansNomDeTouche() {
        Seating.Axis lacet = new Seating.Axis("lacet", null, 0, Seating.AxisMode.PROGRESSIVE, -1, 1, 0, 0, 0,
                new double[0], 0, 0, Seating.Mouse.X, 0.01);
        net.minecraft.network.chat.MutableComponent ligne = SeatCommands.line(List.of(), List.of(lacet),
                commande -> Component.literal("T" + commande), null);
        assertEquals("axion.seat.mouse_x : lacet", ligne.getString());
        SeatCommands.mouse(ligne, List.of(dev.axion.definition.SeatMouse.Mode.AIM, dev.axion.definition.SeatMouse.Mode.STICK), null);
        assertEquals("axion.seat.mouse_x : lacet   axion.seat.mode.aim / axion.seat.mode.stick", ligne.getString());
        SeatCommands.mouse(ligne, List.of(dev.axion.definition.SeatMouse.Mode.AIM, dev.axion.definition.SeatMouse.Mode.STICK),
                Component.literal("Z"));
        assertEquals("axion.seat.mouse_x : lacet   axion.seat.mode.aim / axion.seat.mode.stick"
                + "   Z : axion.seat.mode.aim / axion.seat.mode.stick", ligne.getString());
    }
}
