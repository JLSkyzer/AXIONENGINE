package dev.axion.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import dev.axion.definition.Seating;
import dev.axion.definition.Variables;
import dev.axion.seat.InputQueue;
import dev.axion.seat.VehicleInput;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * ADR-208 D2, tranche 3 (T-449) : le client qui prédit fait avancer les axes du conducteur d'un pas par séquence
 * d'entrée, rend à l'entrée les contrôles qu'ils mènent, et les rejoue depuis l'état du serveur.
 */
class PredictedAxesTest {

    /** Une manette des gaz à crans, une barre à rappel, une flèche (variable) et un volet par siège. */
    private static final Variables DECLAREES = Variables.of(JsonParser.parseString("""
            { "variables": { "fleche": { "type": "float", "min": -1, "max": 1, "write": "seat" },
                             "volet": { "type": "float", "min": 0, "max": 1, "write": "seat", "scope": "seat" },
                             "phare": { "type": "bool" } },
              "seats": [ { "axes": [
                  { "name": "gaz", "target": "throttle", "mode": "progressive", "rate": 2 },
                  { "name": "barre", "target": "steer", "mode": "return", "rate": 4, "return_rate": 2 } ] } ] }
            """).getAsJsonObject());

    private static final int FLECHE = DECLAREES.indexOf("fleche");
    private static final int VOLET = DECLAREES.indexOf("volet");
    private static final int PHARE = DECLAREES.indexOf("phare");
    private static final int GAZ = DECLAREES.indexOf("gaz");
    private static final int BARRE = DECLAREES.indexOf("barre");

    private static final int PLUS = 1;
    private static final int MOINS = 1 << 1;
    private static final int DROITE = 1 << 2;
    private static final int TREUIL = 1 << 3;
    private static final int LUMIERE = 1 << 4;
    private static final int VOLETS = 1 << 5;

    private static final Seating.Seat SIEGE = new Seating.Seat("pilote", 0, true, List.of(),
            Seating.Control.HANDBRAKE.bit(),
            List.of(new Seating.Binding(5, "phare", PHARE, Seating.Mode.TOGGLE, new double[] {0, 1})), null,
            List.of(new Seating.Axis("gaz", Seating.Control.THROTTLE, GAZ, Seating.AxisMode.PROGRESSIVE, 0, 1, 0, 2, 0,
                            new double[] {0.5}, 1, 2),
                    new Seating.Axis("barre", Seating.Control.STEER, BARRE, Seating.AxisMode.RETURN, -1, 1, 0, 4, 2,
                            new double[0], 3, 0),
                    new Seating.Axis("treuil", null, FLECHE, Seating.AxisMode.PROGRESSIVE, -1, 1, 0, 1, 0,
                            new double[0], 4, 0),
                    new Seating.Axis("volets", null, VOLET, Seating.AxisMode.PROGRESSIVE, 0, 1, 0, 1, 0,
                            new double[0], 6, 0)));

    private static final long TOUTES = (1L << DECLAREES.size()) - 1;

    private static PredictedVariables client() {
        return new PredictedVariables(DECLAREES, new double[DECLAREES.size()], TOUTES);
    }

    private static VehicleInput touches(int commandes) {
        return new VehicleInput(0f, 0f, 0f, 0f, 1f, (byte) 0, commandes);
    }

    /** Le serveur tel que {@code AxionEntity} le déroule : ses entrées, ses axes, puis ses variables. */
    private static final class Serveur {
        private final AssemblyVariables variables = new AssemblyVariables(DECLAREES, List.of("pilote"));
        private final InputQueue<VehicleInput> file = new InputQueue<>();
        private int sautees;

        /** Un tick ; {@code null} sur une file vide, sinon l'entrée que le véhicule reçoit et sa séquence. */
        private InputQueue.Step<VehicleInput> tick() {
            InputQueue.Step<VehicleInput> pas = file.next();
            if (pas != null) {
                for (VehicleInput sautee : pas.skipped()) {
                    variables.input(0, SIEGE.bindings(), SIEGE.axes(), sautee.flags(), "siège");
                    sautees++;
                }
                variables.input(0, SIEGE.bindings(), SIEGE.axes(), pas.applied().flags(), "siège");
            }
            VehicleInput menee = pas == null ? null
                    : pas.applied().withAxes(SIEGE.axes(), axe -> variables.get(axe.variable(), 0));
            variables.tick();
            return pas == null ? null : new InputQueue.Step<>(pas.skipped(), pas.sequence(), menee);
        }

        private double[] valeurs() {
            return variables.values();
        }
    }

    private static int[] conduite() {
        List<Integer> masques = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            masques.add(PLUS | (i < 4 ? DROITE : 0) | TREUIL | (i == 2 ? LUMIERE : 0));
        }
        for (int i = 0; i < 5; i++) {
            masques.add(0);
        }
        for (int i = 0; i < 8; i++) {
            masques.add(i < 3 ? MOINS : PLUS);
        }
        return masques.stream().mapToInt(Integer::intValue).toArray();
    }

    @Test
    @DisplayName("T-449 : l'entrée prédite prend au pas même la position de chaque axe qui mène un contrôle")
    void entreePredite() {
        PredictedVariables p = client();
        VehicleInput premiere = p.drive(0, 0, SIEGE, touches(PLUS | DROITE | TREUIL));
        assertEquals(0.1f, premiere.throttle());
        assertEquals(0.2f, premiere.steer());
        assertEquals(1f, premiere.handbrake(), "les contrôles du siège restent ceux des touches");
        assertEquals(0.05, p.values()[FLECHE], 1e-12, "un axe sur une variable avance aussi");
        VehicleInput relachee = p.drive(1, 0, SIEGE, touches(0));
        assertEquals(0.1f, relachee.throttle(), "la manette reste");
        assertEquals(0.1f, relachee.steer(), "la barre revient");
        VehicleInput nue = touches(0);
        assertSame(nue, p.drive(2, 0,
                new Seating.Seat("passager", 1, false, List.of(), 0), nue), "sans axe, la même entrée");
    }

    @Test
    @DisplayName("T-449 : sous des entrées sautées et une file vide, chaque pas prédit vaut le serveur au bit près —"
            + " aucune correction à monter ni à lâcher un levier")
    void sansCorrection() {
        int[] masques = conduite();
        PredictedVariables p = client();
        VehicleInput[] predites = new VehicleInput[masques.length];
        double[][] valeurs = new double[masques.length][];
        for (int sequence = 0; sequence < masques.length; sequence++) {
            predites[sequence] = p.drive(sequence, 0, SIEGE, touches(masques[sequence]));
            valeurs[sequence] = p.values();
        }
        Serveur serveur = new Serveur();
        int envoyee = 0;
        int comparees = 0;
        for (int groupe : new int[] {1, 6, 0, 0, 0, 0, 0, 0, 7, 0, 1, 1, 1, 8, 0, 0}) {
            for (int i = 0; i < groupe && envoyee < masques.length; i++) {
                serveur.file.offer(envoyee, touches(masques[envoyee]));
                envoyee++;
            }
            InputQueue.Step<VehicleInput> pas = serveur.tick();
            if (pas == null) {
                continue;
            }
            int sequence = (int) pas.sequence();
            assertEquals(predites[sequence], pas.applied(), "entrée du véhicule à la séquence " + sequence);
            p.correction(serveur.valeurs(), TOUTES);
            assertTrue(p.agrees(sequence), "variables à la séquence " + sequence);
            comparees++;
        }
        assertEquals(masques.length, envoyee);
        assertTrue(serveur.sautees > 0, "le scénario saute des entrées");
        assertTrue(comparees >= 10, comparees + " séquences comparées");
    }

    @Test
    @DisplayName("T-449 : une correction au milieu — entrées en vol à l'ouverture — se rejoue jusqu'à la position du"
            + " serveur")
    void correctionAuMilieu() {
        int[] masques = conduite();
        Serveur serveur = new Serveur();
        double[][] auServeur = new double[masques.length][];
        VehicleInput[] recues = new VehicleInput[masques.length];
        for (int sequence = 0; sequence < masques.length; sequence++) {
            serveur.file.offer(sequence, touches(masques[sequence]));
            recues[sequence] = serveur.tick().applied();
            auServeur[sequence] = serveur.valeurs();
        }
        // Le monde prédit s'ouvre à la séquence 4 : il n'a pas joué les entrées 0 à 3, et part de retard.
        PredictedVariables p = client();
        for (int sequence = 4; sequence <= 8; sequence++) {
            p.drive(sequence, 0, SIEGE, touches(masques[sequence]));
        }
        p.correction(auServeur[5], TOUTES);
        assertTrue(!p.agrees(5), "quatre pas manquent");
        p.restore(5);
        assertEquals(1, p.disagreements());
        for (int sequence = 6; sequence < masques.length; sequence++) {
            VehicleInput menee = p.drive(sequence, 0, SIEGE, touches(masques[sequence]));
            assertEquals(recues[sequence], menee, "rejouée, séquence " + sequence);
            for (int i = 0; i < DECLAREES.size(); i++) {
                if (i != VOLET) {
                    assertEquals(Double.doubleToLongBits(auServeur[sequence][i]), Double.doubleToLongBits(p.values()[i]),
                            DECLAREES.get(i).name() + " à la séquence " + sequence);
                }
            }
        }
        p.correction(auServeur[masques.length - 1], TOUTES);
        p.restore(masques.length - 1);
        assertEquals(1, p.disagreements(), "une reprise d'accord ne compte pas");
    }

    @Test
    @DisplayName("T-449 : le rejeu repart de la commande tenue à la séquence acquittée — un cran reste un cran")
    void rejeuSurUnCran() {
        PredictedVariables p = client();
        double[] acquittees = null;
        for (int sequence = 0; sequence < 7; sequence++) {
            p.drive(sequence, 0, SIEGE, touches(PLUS));
            if (sequence == 5) {
                acquittees = p.values();
            }
        }
        // Relâchée après : le dernier état du client ne tient plus la commande, celui de la séquence 5 la tient.
        p.drive(7, 0, SIEGE, touches(0));
        assertEquals(0.5, acquittees[GAZ], "arrêtée sur le cran");
        p.correction(acquittees, TOUTES);
        p.restore(5);
        VehicleInput rejouee = p.drive(6, 0, SIEGE, touches(PLUS));
        assertEquals(0.5f, rejouee.throttle(), "tenue à la séquence acquittée, elle ne passe pas le cran au rejeu");
    }

    @Test
    @DisplayName("T-449, ADR-174 D2 : un axe sur une variable par siège ne se prédit pas")
    void parSiege() {
        PredictedVariables p = client();
        p.drive(0, 0, SIEGE, touches(VOLETS));
        assertEquals(0.0, p.values()[VOLET]);
    }
}
