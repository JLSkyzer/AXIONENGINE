package dev.axion.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import dev.axion.definition.Seating;
import dev.axion.definition.Variables;
import dev.axion.seat.VehicleInput;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-223 D1, D2 : la compensation d'un axe, et l'axe qu'un périphérique analogique mène en proportion. */
class TrimAndDeviceAxisTest {

    private static final Variables DECLAREES = Variables.of(JsonParser.parseString("""
            { "variables": { "garde": { "type": "bool" } },
              "seats": [ { "axes": [
                  { "name": "gaz", "target": "throttle", "mode": "progressive", "rate": 1 },
                  { "name": "manche", "target": "pitch", "mode": "return", "rate": 4, "return_rate": 2 },
                  { "name": "palonnier", "target": "yaw", "mode": "direct" },
                  { "name": "compensation", "target": "pitch", "mode": "trim", "rate": 0.2, "min": -0.3, "max": 0.4 },
                  { "name": "aileron", "target": "roll", "mode": "trim", "rate": 0.2 } ] } ] }
            """).getAsJsonObject());

    private static final int GAZ = DECLAREES.indexOf("gaz");
    private static final int MANCHE = DECLAREES.indexOf("manche");
    private static final int PALONNIER = DECLAREES.indexOf("palonnier");
    private static final int TRIM = DECLAREES.indexOf("compensation");
    private static final int AILERON = DECLAREES.indexOf("aileron");

    private static final int GAZ_PLUS = 1;
    private static final int GAZ_MOINS = 1 << 1;
    private static final int CABRE = 1 << 2;
    private static final int PIQUE = 1 << 3;
    private static final int TRIM_PLUS = 1 << 8;
    private static final int TRIM_MOINS = 1 << 9;
    private static final int TRIM_ZERO = 1 << 10;

    private static Seating.Axis axe(String nom, Seating.Control cible, int variable, Seating.AxisMode mode, double min,
            double max, double vitesse, double retour, double[] crans, int plus, int moins, int zero) {
        return new Seating.Axis(nom, cible, variable, mode, min, max, 0, vitesse, retour, crans, plus, moins, null, 0,
                null, zero);
    }

    /** Un pilote : manette à cran, manche à rappel compensé, palonnier direct, roulis à la touche, compensé. */
    private static final Seating.Seat SIEGE = new Seating.Seat("pilote", 0, true, List.of(),
            Seating.Control.ROLL.bit(), List.of(), null, List.of(
                    axe("gaz", Seating.Control.THROTTLE, GAZ, Seating.AxisMode.PROGRESSIVE, 0, 1, 1, 0,
                            new double[] {0.5}, 1, 2, 0),
                    axe("manche", Seating.Control.PITCH, MANCHE, Seating.AxisMode.RETURN, -1, 1, 4, 2, new double[0], 3,
                            4, 0),
                    axe("palonnier", Seating.Control.YAW, PALONNIER, Seating.AxisMode.DIRECT, -0.5, 1, 0, 0,
                            new double[0], 5, 6, 0),
                    axe("compensation", Seating.Control.PITCH, TRIM, Seating.AxisMode.TRIM, -0.3, 0.4, 0.2, 0,
                            new double[0], 9, 10, 11),
                    axe("aileron", Seating.Control.ROLL, AILERON, Seating.AxisMode.TRIM, -1, 1, 0.2, 0, new double[0],
                            12, 13, 0)));

    private static VehicleInput entree(int commandes, double gaz, double tangage, double roulis, double lacet) {
        return new VehicleInput((float) gaz, 0f, 0f, 0f, 0f, (byte) 0, commandes, (float) tangage, (float) roulis,
                (float) lacet).sanitized(SIEGE);
    }

    private static VehicleInput touches(int commandes) {
        return entree(commandes, 0, 0, 0, 0);
    }

    /** Applique une entrée comme le serveur et rend celle que le véhicule reçoit. */
    private static VehicleInput pas(AssemblyVariables table, VehicleInput entree) {
        assertTrue(table.input(0, SIEGE.bindings(), SIEGE.axes(), entree, "pilote").isEmpty());
        return entree.withAxes(SIEGE.axes(), axe -> table.get(axe.variable()));
    }

    private static AssemblyVariables table() {
        return new AssemblyVariables(DECLAREES, List.of("pilote"));
    }

    @Test
    @DisplayName("T-1180 : une compensation avance, reste relâchée, s'arrête à sa borne et revient d'un coup au neutre")
    void compensation() {
        AssemblyVariables table = table();
        for (int i = 0; i < 10; i++) {
            pas(table, touches(TRIM_PLUS));
        }
        assertEquals(0.1, table.get(TRIM), 1e-9, "dix entrées à 0,2 par seconde");
        for (int i = 0; i < 40; i++) {
            pas(table, touches(0));
        }
        table.idle(0, SIEGE.axes(), "siège quitté");
        assertEquals(0.1, table.get(TRIM), 1e-9, "relâchée, siège quitté : elle reste");
        for (int i = 0; i < 100; i++) {
            pas(table, touches(TRIM_PLUS));
        }
        assertEquals(0.4, table.get(TRIM));
        pas(table, touches(TRIM_ZERO | TRIM_PLUS));
        assertEquals(0.0, table.get(TRIM), "la remise à zéro passe avant l'avance");
        for (int i = 0; i < 100; i++) {
            pas(table, touches(TRIM_MOINS));
        }
        assertEquals(-0.3, table.get(TRIM));
    }

    @Test
    @DisplayName("T-1180 : elle s'ajoute au manche comme à la touche, dans les bornes du contrôle, et une seule fois")
    void somme() {
        AssemblyVariables table = table();
        table.set(TRIM, 0.25, "essai");
        table.set(AILERON, -0.5, "essai");
        VehicleInput repos = pas(table, touches(0));
        assertEquals(0.25f, repos.pitch(), "manche au neutre : la compensation seule");
        assertEquals(-0.5f, repos.roll());
        assertEquals(0.5f, pas(table, entree(0, 0, 0, 1, 0)).roll(), "la touche de roulis et la compensation");
        assertEquals(-1f, pas(table, entree(0, 0, 0, -1, 0)).roll(), "bornée");
        for (int i = 0; i < 5; i++) {
            pas(table, touches(CABRE));
        }
        assertEquals(1f, pas(table, touches(CABRE)).pitch(), "manche à fond : la borne du contrôle");
        assertEquals(1.0, table.get(MANCHE), "la compensation ne déplace pas le manche");
    }

    @Test
    @DisplayName("T-1181 : un manche analogique mène un axe à rappel à sa fraction, à la vitesse de l'axe, et l'y tient")
    void rappelProportionnel() {
        AssemblyVariables table = table();
        assertEquals(0.2f, pas(table, entree(0, 0, 0.3, 0, 0)).pitch(), 1e-6f, "4 par seconde : 0,2 par entrée");
        assertEquals(0.3f, pas(table, entree(0, 0, 0.3, 0, 0)).pitch(), 1e-6f);
        assertEquals(0.3f, pas(table, entree(0, 0, 0.3, 0, 0)).pitch(), 1e-6f, "il y reste");
        assertEquals(0.1f, pas(table, entree(0, 0, 0.1, 0, 0)).pitch(), 1e-6f, "il redescend avec le manche");
        assertEquals(0.0f, pas(table, touches(0)).pitch(), 1e-6f, "lâché : le retour au neutre de l'axe");
        assertEquals(-0.2f, pas(table, entree(0, 0, -1, 0, 0)).pitch(), 1e-6f);
        assertEquals(0.0f, pas(table, entree(CABRE, 0, -1, 0, 0)).pitch(), 1e-6f, "la touche passe avant le manche");
        assertEquals(0.0f, pas(table, entree(CABRE | PIQUE, 0, -1, 0, 0)).pitch(), 1e-6f,
                "deux touches opposées ne demandent rien, et le manche ne prend pas leur place");
    }

    @Test
    @DisplayName("T-1181 : un axe direct est à la fraction de sa course, de chaque côté du neutre")
    void directProportionnel() {
        AssemblyVariables table = table();
        assertEquals(0.5f, pas(table, entree(0, 0, 0, 0, 0.5)).yaw());
        assertEquals(-0.25f, pas(table, entree(0, 0, 0, 0, -0.5)).yaw(), "la borne basse est à -0,5");
        assertEquals(0f, pas(table, touches(0)).yaw());
        assertEquals(1f, pas(table, touches(1 << 4)).yaw(), "la touche vaut toute la course");
    }

    @Test
    @DisplayName("T-1181 : un levier avance à la fraction de sa vitesse, s'arrête au cran et ne le quitte que repris")
    void levierProportionnel() {
        AssemblyVariables table = table();
        assertEquals(0.02f, pas(table, entree(0, 0.4, 0, 0, 0)).throttle(), 1e-6f);
        assertEquals(0.02f, pas(table, touches(0)).throttle(), 1e-6f, "lâché, il reste");
        table.set(GAZ, 0.49, "essai");
        assertEquals(0.5f, pas(table, entree(0, 1, 0, 0, 0)).throttle(), "le cran");
        assertEquals(0.5f, pas(table, entree(0, 1, 0, 0, 0)).throttle(), "tenu : il y reste");
        pas(table, touches(0));
        assertEquals(0.55f, pas(table, entree(0, 1, 0, 0, 0)).throttle(), 1e-6f, "repris : il le quitte");
        assertEquals(0.5f, pas(table, touches(GAZ_MOINS)).throttle(), 1e-6f);
        assertEquals(0.55f, pas(table, entree(GAZ_PLUS, 0, 0, 0, 0)).throttle(), 1e-6f);
    }

    @Test
    @DisplayName("T-1181 : le clavier d'un contrôle mené par un axe ne part pas ; le périphérique complète les autres")
    void complete() {
        VehicleInput clavier = new VehicleInput(1f, 0f, 0f, 0f, 0f, (byte) 0, 0, 0f, -1f, 0f);
        VehicleInput sans = clavier.withDevice(SIEGE, controle -> 0.0).sanitized(SIEGE);
        assertEquals(0f, sans.throttle(), "l'avance du clavier n'est pas une demande à la manette des gaz");
        assertEquals(-1f, sans.roll());
        VehicleInput avec = clavier.withDevice(SIEGE, controle -> 0.25).sanitized(SIEGE);
        assertEquals(0.25f, avec.throttle());
        assertEquals(-1f, avec.roll(), "la touche tenue passe avant le périphérique");
        assertEquals(0f, avec.steer(), "un contrôle que rien ne mène au siège reste nul");
        assertEquals(0.25f, clavier.withAttitude(0, 0, 0).withDevice(SIEGE, controle -> 0.25).roll());
        assertTrue(SIEGE.analog(Seating.Control.PITCH));
        assertFalse(SIEGE.analog(Seating.Control.ROLL), "une compensation ne suit pas le périphérique");
    }

    @Test
    @DisplayName("T-1182 : le client prédit la même suite que le serveur, compensation et manche compris, et la rejoue")
    void prediction() {
        AssemblyVariables serveur = table();
        PredictedVariables client = new PredictedVariables(DECLAREES, new double[DECLAREES.size()],
                (1L << DECLAREES.size()) - 1);
        VehicleInput[] suite = new VehicleInput[60];
        for (int i = 0; i < suite.length; i++) {
            suite[i] = entree(i % 20 < 8 ? TRIM_PLUS : i == 45 ? TRIM_ZERO : 0, i < 30 ? 0.7 : 0, Math.sin(i / 5.0), 0,
                    Math.cos(i / 7.0));
        }
        double[] acquittees = null;
        for (int i = 0; i < suite.length; i++) {
            VehicleInput menee = pas(serveur, suite[i]);
            serveur.tick();
            assertEquals(menee, client.drive(i, 0, SIEGE, suite[i]), "entrée " + i);
            if (i == 40) {
                acquittees = serveur.values();
            }
        }
        double[] direct = client.values();
        client.correction(acquittees, (1L << DECLAREES.size()) - 1);
        assertTrue(client.agrees(40));
        client.restore(40);
        for (int i = 41; i < suite.length; i++) {
            client.drive(i, 0, SIEGE, suite[i]);
        }
        org.junit.jupiter.api.Assertions.assertArrayEquals(direct, client.values());
    }
}
