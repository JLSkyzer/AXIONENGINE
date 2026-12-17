package dev.axion.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonParser;
import dev.axion.definition.Seating;
import dev.axion.definition.Variables;
import dev.axion.seat.Gaze;
import dev.axion.seat.VehicleInput;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-208 D4, T-453 : un axe à la souris avance de ce qu'elle a bougé, au serveur comme en rejeu. */
class MouseAxisTest {

    private static final Variables DECLAREES = Variables.of(JsonParser.parseString("""
            { "variables": { "tourelle": { "type": "float", "min": -1, "max": 1, "write": "seat" },
                             "canon": { "type": "float", "min": -1, "max": 1, "write": "seat" },
                             "levier": { "type": "float", "min": -1, "max": 1, "write": "seat" } } }
            """).getAsJsonObject());

    private static final int TOURELLE = DECLAREES.indexOf("tourelle");
    private static final int CANON = DECLAREES.indexOf("canon");
    private static final int LEVIER = DECLAREES.indexOf("levier");

    /** Une tourelle à 0,01 par degré, un canon inversé qui revient, un levier à cran à la touche. */
    private static final Seating.Seat SIEGE = new Seating.Seat("tireur", 0, true, List.of(), 0, List.of(), null,
            List.of(new Seating.Axis("lacet", null, TOURELLE, Seating.AxisMode.PROGRESSIVE, -1, 1, 0, 0, 0,
                            new double[] {0.5}, 0, 0, Seating.Mouse.X, 0.01),
                    new Seating.Axis("site", null, CANON, Seating.AxisMode.RETURN, -1, 1, 0, 0, 2,
                            new double[0], 0, 0, Seating.Mouse.Y, -0.02),
                    new Seating.Axis("frein", null, LEVIER, Seating.AxisMode.PROGRESSIVE, -1, 1, 0, 1, 0,
                            new double[0], 1, 0)));

    private static VehicleInput souris(double droite, double haut) {
        return new VehicleInput(0f, 0f, 0f, 0f, 0f, (byte) 0, 0).withGaze(Gaze.NONE.withMouse(droite, haut));
    }

    private static void appliquer(AssemblyVariables variables, VehicleInput entree) {
        variables.input(0, SIEGE.bindings(), SIEGE.axes(), entree.flags(), entree.gaze(), "siège");
        variables.tick();
    }

    private static AssemblyVariables serveur() {
        return new AssemblyVariables(DECLAREES, List.of("tireur"));
    }

    @Test
    @DisplayName("la position avance des degrés bougés fois la sensibilité, bornée ; négative, elle inverse")
    void avance() {
        AssemblyVariables variables = serveur();
        appliquer(variables, souris(10, 5));
        assertEquals(0.1, variables.get(TOURELLE), 1e-9);
        assertEquals(-0.1, variables.get(CANON), 1e-9);
        assertEquals(0.0, variables.get(LEVIER), "le levier à la touche ignore la souris");
        appliquer(variables, souris(-30, -5));
        assertEquals(-0.2, variables.get(TOURELLE), 1e-9);
        assertEquals(0.0, variables.get(CANON), 1e-9, "revenu de -0,1 par la souris, pas par le rappel");
        appliquer(variables, souris(-250, 0));
        assertEquals(-1.0, variables.get(TOURELLE));
    }

    @Test
    @DisplayName("un axe « progressive » reste quand la souris s'arrête ; un axe « return » revient à sa vitesse")
    void arret() {
        AssemblyVariables variables = serveur();
        appliquer(variables, souris(20, -20));
        appliquer(variables, souris(0, 0));
        assertEquals(0.2, variables.get(TOURELLE), 1e-9);
        assertEquals(0.3, variables.get(CANON), 1e-9, "0,4 puis un pas de retour de 2 par seconde");
        variables.idle(0, SIEGE.axes(), "libre");
        assertEquals(0.2, variables.get(TOURELLE), 1e-9);
        assertEquals(0.2, variables.get(CANON), 1e-9);
    }

    @Test
    @DisplayName("un cran arrête la souris qui l'atteint ; il faut l'arrêter un tick pour le quitter")
    void cran() {
        AssemblyVariables variables = serveur();
        appliquer(variables, souris(80, 0));
        assertEquals(0.5, variables.get(TOURELLE), "arrêté au cran");
        appliquer(variables, souris(20, 0));
        assertEquals(0.5, variables.get(TOURELLE), "la souris bouge toujours : tenu");
        appliquer(variables, souris(0, 0));
        appliquer(variables, souris(20, 0));
        assertEquals(0.7, variables.get(TOURELLE), 1e-9);
        appliquer(variables, souris(-80, 0));
        assertEquals(0.5, variables.get(TOURELLE), "arrêté au cran au retour, le sens étant neuf");
    }

    @Test
    @DisplayName("le client qui prédit et rejoue depuis une entrée retrouve les positions du serveur au bit près")
    void rejeu() {
        AssemblyVariables variables = serveur();
        PredictedVariables client = new PredictedVariables(DECLAREES, new double[DECLAREES.size()], 0b111L);
        double[][] mouvements = {{40, 3}, {20, 0}, {0, 0}, {13.37, -8}, {0, 0}, {-55, 2}, {-0.01, 0}, {70, 70}};
        for (int i = 0; i < mouvements.length; i++) {
            VehicleInput entree = souris(mouvements[i][0], mouvements[i][1]);
            appliquer(variables, entree);
            client.drive(i, 0, SIEGE, entree);
            assertEquals(variables.get(TOURELLE), client.values()[TOURELLE], "tourelle au pas " + i);
            assertEquals(variables.get(CANON), client.values()[CANON], "canon au pas " + i);
        }
        double[] finales = client.values();
        // Le serveur acquitte la troisième entrée ; le client reprend de là et rejoue la suite.
        AssemblyVariables acquitte = serveur();
        for (int i = 0; i <= 2; i++) {
            appliquer(acquitte, souris(mouvements[i][0], mouvements[i][1]));
        }
        client.correction(acquitte.values(), 0b111L);
        client.restore(2);
        for (int i = 3; i < mouvements.length; i++) {
            client.drive(i, 0, SIEGE, souris(mouvements[i][0], mouvements[i][1]));
        }
        assertEquals(finales[TOURELLE], client.values()[TOURELLE]);
        assertEquals(finales[CANON], client.values()[CANON]);
        assertEquals(0, client.disagreements());
    }
}
