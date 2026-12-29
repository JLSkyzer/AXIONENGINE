package dev.axion.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import dev.axion.definition.SeatAiming;
import dev.axion.definition.SeatMouse;
import dev.axion.definition.Seating;
import dev.axion.definition.Variables;
import dev.axion.seat.AimRegulator;
import dev.axion.seat.StickCursor;
import dev.axion.seat.VehicleInput;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** CAP-122 (ADR-230 D2) : ce que la souris ajoute à l'entrée, l'axe qu'elle mène, et le rejeu de l'un et de l'autre. */
class MouseInputTest {

    private static final Variables DECLAREES = Variables.of(JsonParser.parseString("""
            { "seats": [ { "axes": [ { "name": "manche_y", "target": "pitch", "mode": "return", "rate": 3,
                "return_rate": 5, "up": 1, "down": 2 } ] } ] }
            """).getAsJsonObject());

    private static final int TANGAGE = DECLAREES.indexOf("manche_y");

    private static final SeatAiming.Loop BOUCLE = new SeatAiming.Loop(0.05, 0.02, Double.POSITIVE_INFINITY, 1);

    private static final Seating.Seat SIEGE = new Seating.Seat("pilote", 0, true, List.of(),
            Seating.Control.YAW.bit() | Seating.Control.ROLL.bit() | Seating.Control.THROTTLE.bit(), List.of(), null,
            List.of(new Seating.Axis("manche_y", Seating.Control.PITCH, TANGAGE, Seating.AxisMode.RETURN, -1, 1, 0, 3, 5,
                    new double[0], 1, 2, null, 0, null, 0)),
            false, new SeatMouse(new SeatAiming(BOUCLE, BOUCLE, new SeatAiming.Bank(BOUCLE, 50, 1), null, 0, -1),
                    new SeatMouse.Stick(Seating.Control.ROLL, Seating.Control.PITCH, 0.025, 0), true,
                    List.of(SeatMouse.Mode.AIM, SeatMouse.Mode.STICK)));

    private static VehicleInput touches(double tangage, double roulis, double lacet) {
        return new VehicleInput(1f, 0f, 0f, 0f, 0f, (byte) 0, 0, (float) tangage, (float) roulis, (float) lacet);
    }

    private static VehicleInput libre(VehicleInput entree, AimRegulator.Command commande) {
        return entree.withMouse(c -> SIEGE.mouse().drives(SeatMouse.Mode.AIM, c), commande::value).sanitized(SIEGE);
    }

    private static VehicleInput cercle(VehicleInput entree, StickCursor.Position manche) {
        return entree.withMouse(c -> SIEGE.mouse().drives(SeatMouse.Mode.STICK, c),
                c -> c == SIEGE.mouse().stick().x() ? manche.x() : manche.y()).sanitized(SIEGE);
    }

    private static VehicleInput pas(AssemblyVariables table, VehicleInput entree) {
        assertTrue(table.input(0, SIEGE.bindings(), SIEGE.axes(), entree, "pilote").isEmpty());
        return entree.withAxes(SIEGE.axes(), axe -> table.get(axe.variable()));
    }

    @Test
    @DisplayName("T-1301 : la touche passe avant le périphérique, le périphérique avant la souris, qui se borne")
    void priorite() {
        VehicleInput entree = touches(0, -1, 0).withDevice(SIEGE, c -> c == Seating.Control.YAW ? 0.6 : 0);
        VehicleInput visee = libre(entree, new AimRegulator.Command(0.3f, 0.3f, 0.3f, 0.3f));
        assertEquals(-1f, visee.roll(), "la touche");
        assertEquals(0.6f, visee.yaw(), "le périphérique");
        assertEquals(0.3f, visee.pitch(), "la souris");
        assertEquals(1f, visee.throttle(), "elle ne touche pas à ce qu'elle ne mène pas");
        assertEquals(0f, visee.steer());
        VehicleInput manche = cercle(touches(0, 0, 0), new StickCursor.Position(7, -0.5));
        assertEquals(1f, manche.roll(), "bornée comme une entrée");
        assertEquals(-0.5f, manche.pitch());
        assertEquals(0f, manche.yaw(), "le cercle ne mène que ses deux contrôles");
    }

    @Test
    @DisplayName("T-1301 : un axe « return » va où la souris le demande et y reste ; sa touche passe avant")
    void axe() {
        AssemblyVariables table = new AssemblyVariables(DECLAREES, List.of("pilote"));
        VehicleInput demi = cercle(touches(0, 0, 0), new StickCursor.Position(0, 0.5));
        VehicleInput recue = demi;
        for (int i = 0; i < 10; i++) {
            recue = pas(table, demi);
        }
        assertEquals(0.5f, recue.pitch(), 1e-6f);
        VehicleInput touche = new VehicleInput(1f, 0f, 0f, 0f, 0f, (byte) 0, 0b10);
        recue = pas(table, cercle(touche, new StickCursor.Position(0, 0.5)));
        assertTrue(recue.pitch() < 0.5f, "la commande 2 descend : " + recue.pitch());
    }

    @Test
    @DisplayName("T-1299 : rejouées depuis un acquittement, les entrées de la souris redonnent l'axe au bit près")
    void rejeu() {
        AimRegulator regulateur = new AimRegulator();
        StickCursor curseur = new StickCursor();
        VehicleInput[] suite = new VehicleInput[40];
        for (int i = 0; i < suite.length; i++) {
            double angle = Math.toRadians(3.0 * i);
            float[] pose = {(float) Math.sin(angle / 4), 0f, 0f, (float) Math.cos(angle / 4)};
            AimRegulator.Command c = regulateur.step(SIEGE.mouse().aim(), pose,
                    new double[] {Math.sin(angle), 0.0, -Math.cos(angle)}, new double[] {0, 0, -30});
            curseur.move(0.13 * Math.sin(i), 0.17 * Math.cos(i * 0.4));
            // Un passage par le cercle au milieu : les deux souris se suivent sur le même axe.
            suite[i] = i >= 15 && i < 25 ? cercle(touches(0, 0, 0), curseur.stick(0.05)) : libre(touches(0, 0, 0), c);
        }
        AssemblyVariables serveur = new AssemblyVariables(DECLAREES, List.of("pilote"));
        PredictedVariables client = new PredictedVariables(DECLAREES, new double[DECLAREES.size()], 0b1L);
        AssemblyVariables acquitte = new AssemblyVariables(DECLAREES, List.of("pilote"));
        for (int i = 0; i < suite.length; i++) {
            pas(serveur, suite[i]);
            if (i <= 12) {
                pas(acquitte, suite[i]);
            }
            client.drive(i, 0, SIEGE, suite[i]);
            assertEquals(serveur.get(TANGAGE), client.values()[TANGAGE], "au pas " + i);
        }
        double finale = client.values()[TANGAGE];
        client.correction(acquitte.values(), 0b1L);
        client.restore(12);
        for (int i = 13; i < suite.length; i++) {
            client.drive(i, 0, SIEGE, suite[i]);
        }
        assertEquals(finale, client.values()[TANGAGE]);
        assertEquals(0, client.disagreements());
    }
}
