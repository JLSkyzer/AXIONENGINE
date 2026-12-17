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
                commande -> Component.literal("T" + commande));
        assertEquals("T1 : key.demo.phare   T2 / T3 : gaz   T9 : aile   T16 : frein", ligne.getString());
    }

    @Test
    @DisplayName("un siège sans commande liée annonce ses axes")
    void axesSeuls() {
        Component ligne = SeatCommands.line(List.of(), List.of(axe("gaz", 1, 2)),
                commande -> Component.literal("T" + commande));
        assertEquals("T1 / T2 : gaz", ligne.getString());
    }
}
