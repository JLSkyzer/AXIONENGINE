package dev.axion.entity;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import dev.axion.definition.Seating;
import dev.axion.definition.Variables;
import dev.axion.seat.InputQueue;
import dev.axion.seat.VehicleInput;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-208 D2 : un axe avance d'un pas de 1/20 s par entrée appliquée ; sans entrée, il reste, revient ou retombe. */
class SeatAxisIntegrationTest {

    private static final Variables DECLAREES = Variables.of(JsonParser.parseString("""
            { "variables": { "gaz": { "type": "float", "min": -1, "max": 1 },
                             "volet": { "type": "float", "min": 0, "max": 1, "scope": "seat" } } }
            """).getAsJsonObject());

    private static final List<String> SIEGES = List.of("pilote", "second");

    private static final int HAUT = 0b01;
    private static final int BAS = 0b10;

    private static Seating.Axis axe(Seating.AxisMode mode, int variable, double min, double max, double neutre,
            double vitesse, double retour, double... crans) {
        return new Seating.Axis("axe", null, variable, mode, min, max, neutre, vitesse, retour, crans, 1, 2);
    }

    private static List<Seating.Axis> progressif(double vitesse, double... crans) {
        return List.of(axe(Seating.AxisMode.PROGRESSIVE, 0, -1.0, 1.0, 0.0, vitesse, 0.0, crans));
    }

    private static AssemblyVariables table() {
        return new AssemblyVariables(DECLAREES, SIEGES);
    }

    private static double entree(AssemblyVariables table, List<Seating.Axis> axes, int masque) {
        assertTrue(table.input(0, List.of(), axes, masque, "essai").isEmpty());
        return table.get(axes.get(0).variable(), 0);
    }

    private static double silence(AssemblyVariables table, List<Seating.Axis> axes) {
        table.idle(0, axes, "essai");
        return table.get(axes.get(0).variable(), 0);
    }

    @Test
    @DisplayName("T-447 : direct — la commande pose la borne, relâchée le neutre ; les deux à la fois : le neutre")
    void direct() {
        AssemblyVariables table = table();
        List<Seating.Axis> axes = List.of(axe(Seating.AxisMode.DIRECT, 0, -0.5, 0.75, 0.25, 0, 0));
        assertEquals(0.75, entree(table, axes, HAUT));
        assertEquals(0.75, entree(table, axes, HAUT), "tenue, elle ne s'accumule pas");
        assertEquals(-0.5, entree(table, axes, BAS));
        assertEquals(0.25, entree(table, axes, HAUT | BAS));
        entree(table, axes, HAUT);
        assertEquals(0.25, entree(table, axes, 0));
        entree(table, axes, HAUT);
        assertEquals(0.25, silence(table, axes), "sans entrée, il retombe au neutre");
    }

    @Test
    @DisplayName("T-447 : progressif — un pas de vitesse/20 par entrée, borné ; relâché et sans entrée, il reste")
    void progressive() {
        AssemblyVariables table = table();
        List<Seating.Axis> axes = progressif(2.0);
        assertEquals(0.1, entree(table, axes, HAUT), 1e-12);
        assertEquals(0.2, entree(table, axes, HAUT), 1e-12);
        double tenu = table.get(0);
        assertEquals(tenu, entree(table, axes, 0), "relâché");
        assertEquals(tenu, entree(table, axes, HAUT | BAS), "les deux s'annulent");
        assertEquals(tenu, silence(table, axes), "sans entrée");
        assertEquals(0.1, entree(table, axes, BAS), 1e-12);
        for (int i = 0; i < 40; i++) {
            entree(table, axes, HAUT);
        }
        assertEquals(1.0, table.get(0), "borné, au bit près");
        for (int i = 0; i < 40; i++) {
            entree(table, axes, BAS);
        }
        assertEquals(-1.0, table.get(0));
    }

    @Test
    @DisplayName("T-447 : à retour — il revient au neutre à return_rate, sans le dépasser, avec ou sans entrée")
    void retour() {
        AssemblyVariables table = table();
        List<Seating.Axis> axes = List.of(axe(Seating.AxisMode.RETURN, 0, -1.0, 1.0, 0.25, 4.0, 1.0));
        table.set(0, 0.25, "essai");
        assertEquals(0.45, entree(table, axes, HAUT), 1e-12);
        assertEquals(0.65, entree(table, axes, HAUT), 1e-12);
        assertEquals(0.60, entree(table, axes, 0), 1e-12);
        assertEquals(0.55, silence(table, axes), 1e-12);
        for (int i = 0; i < 20; i++) {
            silence(table, axes);
        }
        assertEquals(0.25, table.get(0), "arrivé au neutre, il n'en bouge plus");
        entree(table, axes, BAS);
        assertEquals(0.05, table.get(0), 1e-12);
        assertEquals(0.10, entree(table, axes, 0), 1e-12, "d'en dessous, il remonte");
        for (int i = 0; i < 20; i++) {
            entree(table, axes, 0);
        }
        assertEquals(0.25, table.get(0));
        table.set(0, 0.27, "essai");
        assertEquals(0.25, silence(table, axes), "un pas plus long que le reste s'arrête au neutre");
        table.set(0, 0.23, "essai");
        assertEquals(0.25, silence(table, axes), "d'en dessous aussi");
    }

    @Test
    @DisplayName("T-447 : un cran arrête la commande tenue ; relâchée puis reprise, elle le passe, dans les deux sens")
    void crans() {
        AssemblyVariables table = table();
        List<Seating.Axis> axes = progressif(6.0, -0.5, 0.0, 0.5);
        // Parti du neutre, qui est un cran : une commande neuve le quitte.
        assertEquals(0.3, entree(table, axes, HAUT), 1e-12);
        assertEquals(0.5, entree(table, axes, HAUT), "le cran arrête le pas qui le dépassait");
        assertEquals(0.5, entree(table, axes, HAUT), "tenue, elle n'en repart pas");
        assertEquals(0.5, entree(table, axes, HAUT));
        assertEquals(0.5, entree(table, axes, 0), "relâchée, il reste");
        assertEquals(0.8, entree(table, axes, HAUT), 1e-12, "reprise, elle le passe");
        assertEquals(1.0, entree(table, axes, HAUT));
        entree(table, axes, 0);
        assertEquals(0.7, entree(table, axes, BAS), 1e-12);
        assertEquals(0.5, entree(table, axes, BAS), "le même cran en descendant");
        assertEquals(0.5, entree(table, axes, BAS));
        assertEquals(0.8, entree(table, axes, HAUT), 1e-12, "l'autre sens est une commande neuve");
        assertEquals(0.5, entree(table, axes, BAS));
        assertEquals(0.5, silence(table, axes));
        assertEquals(0.2, entree(table, axes, BAS), 1e-12, "après un silence, la commande est neuve");
    }

    @Test
    @DisplayName("T-447 : un cran atteint au bit près arrête aussi ; l'arrondi ne coûte pas un pas")
    void cranExact() {
        AssemblyVariables table = table();
        List<Seating.Axis> axes = progressif(2.0, 0.3);
        entree(table, axes, HAUT);
        entree(table, axes, HAUT);
        assertEquals(0.3, entree(table, axes, HAUT), "0,1 + 0,1 + 0,1 donne le cran, exactement");
        assertEquals(0.3, entree(table, axes, HAUT));
        entree(table, axes, 0);
        assertEquals(0.4, entree(table, axes, HAUT), 1e-12);
        // Huit pas de 0,1 font 0,7999999999999999 : sans tolérance, le cran 0,8 serait sauté.
        AssemblyVariables court = table();
        List<Seating.Axis> huit = progressif(2.0, 0.8);
        for (int i = 0; i < 7; i++) {
            entree(court, huit, HAUT);
        }
        assertEquals(0.8, entree(court, huit, HAUT), "le cran, au bit près");
        assertEquals(0.8, entree(court, huit, HAUT), "tenue, elle n'en repart pas");
    }

    @Test
    @DisplayName("T-448 : les entrées sautées avancent l'axe ; le rejeu une à une donne la même position au bit près")
    void entreesSautees() {
        List<Seating.Axis> axes = progressif(3.0, 0.5);
        int[] masques = {HAUT, HAUT, HAUT, HAUT, 0, HAUT, HAUT, BAS, 0, HAUT, HAUT, HAUT, HAUT, HAUT};
        AssemblyVariables rejeu = table();
        for (int masque : masques) {
            entree(rejeu, axes, masque);
        }
        AssemblyVariables serveur = table();
        InputQueue<Integer> file = new InputQueue<>();
        int sautees = 0;
        int sequence = 0;
        // Des paquets groupés : la file déborde et rattrape, puis reste vide.
        for (int groupe : new int[] {1, 5, 0, 0, 6, 0, 2, 0, 0}) {
            for (int i = 0; i < groupe; i++) {
                file.offer(sequence, masques[sequence]);
                sequence++;
            }
            InputQueue.Step<Integer> pas = file.next();
            if (pas != null) {
                for (int sautee : pas.skipped()) {
                    entree(serveur, axes, sautee);
                    sautees++;
                }
                entree(serveur, axes, pas.applied());
            }
        }
        while (file.size() > 0) {
            entree(serveur, axes, file.next().applied());
        }
        assertEquals(masques.length, sequence);
        assertTrue(sautees > 0, "le scénario saute des entrées");
        assertEquals(Double.doubleToLongBits(rejeu.get(0)), Double.doubleToLongBits(serveur.get(0)));
    }

    @Test
    @DisplayName("T-448 : reprendre un état gardé puis rejouer retrouve la position, cran compris")
    void rejeuDepuisUnEtat() {
        AssemblyVariables table = table();
        List<Seating.Axis> axes = progressif(6.0, 0.5);
        entree(table, axes, HAUT);
        AssemblyVariables.State etat = table.state();
        double apres = 0;
        for (int i = 0; i < 4; i++) {
            apres = entree(table, axes, HAUT);
        }
        assertEquals(0.5, apres);
        table.resume(etat);
        for (int i = 0; i < 4; i++) {
            apres = entree(table, axes, HAUT);
        }
        assertEquals(0.5, apres, "la commande tenue avant l'état l'est encore après");
    }

    @Test
    @DisplayName("ADR-208 D1 : la position est une variable — l'API la pose et l'axe repart d'elle ; chaque siège a la sienne")
    void positionPoseeEtParSiege() {
        AssemblyVariables table = table();
        List<Seating.Axis> axes = progressif(2.0);
        table.set(0, 0.5, "mod");
        assertEquals(0.6, entree(table, axes, HAUT), 1e-12);
        List<Seating.Axis> volet = List.of(axe(Seating.AxisMode.PROGRESSIVE, 1, 0.0, 1.0, 0.0, 2.0, 0.0));
        table.input(1, List.of(), volet, HAUT, "second");
        assertEquals(0.1, table.get(1, 1), 1e-12);
        assertEquals(0.0, table.get(1, 0), "le siège du pilote n'a pas bougé");
    }

    @Test
    @DisplayName("ADR-208 : une position hors des bornes de l'axe y revient à la première commande")
    void positionHorsBornes() {
        AssemblyVariables table = table();
        List<Seating.Axis> axes = List.of(axe(Seating.AxisMode.PROGRESSIVE, 0, -0.5, 0.5, 0.0, 2.0, 0.0));
        table.set(0, 0.9, "mod");
        assertEquals(0.9, entree(table, axes, 0));
        assertEquals(0.5, entree(table, axes, HAUT), "bornée à la plage de l'axe");
        table.set(0, 0.9, "mod");
        assertEquals(0.4, entree(table, axes, BAS), 1e-12, "le pas part de la borne, pas de la position posée");
    }

    @Test
    @DisplayName("ADR-167 D4 : une commande que le garde refuse ne bouge pas l'axe ; le retour passe toujours")
    void garde() {
        AssemblyVariables table = table();
        List<Seating.Axis> axes = List.of(axe(Seating.AxisMode.RETURN, 0, -1.0, 1.0, 0.0, 2.0, 2.0));
        entree(table, axes, HAUT);
        entree(table, axes, HAUT);
        table.guard((index, next) -> "refus d'essai");
        List<String> refus = table.input(0, List.of(), axes, HAUT, "pilote");
        assertEquals(1, refus.size(), refus.toString());
        assertTrue(refus.get(0).contains("refus d'essai") && refus.get(0).contains("axe"), refus.get(0));
        assertEquals(0.2, table.get(0), 1e-12);
        assertTrue(table.input(0, List.of(), axes, 0, "pilote").isEmpty());
        assertEquals(0.1, table.get(0), 1e-12);
    }

    @Test
    @DisplayName("ADR-208 : un axe au repos n'écrit rien — ni version, ni écrivain")
    void reposSansEcriture() {
        AssemblyVariables table = table();
        List<Seating.Axis> axes = progressif(2.0);
        table.set(0, 0.5, "mod");
        long version = table.version();
        entree(table, axes, 0);
        silence(table, axes);
        assertEquals(version, table.version());
        assertEquals("mod", table.writer(0));
    }

    @Test
    @DisplayName("ADR-208 : sans axe, l'entrée d'un siège se comporte comme avant")
    void sansAxe() {
        AssemblyVariables table = table();
        table.set(0, 0.5, "mod");
        long version = table.version();
        assertTrue(table.input(0, List.of(), List.of(), HAUT | BAS, "pilote").isEmpty());
        assertTrue(table.input(0, List.of(), HAUT, "pilote").isEmpty());
        table.idle(0, List.of(), "pilote");
        assertEquals(version, table.version());
    }

    @Test
    @DisplayName("ADR-208 D1 : l'entrée du véhicule prend la position de chaque axe qui en vise une, bornée")
    void entreeComposee() {
        Seating.Axis gaz = new Seating.Axis("gaz", Seating.Control.THROTTLE, 0, Seating.AxisMode.PROGRESSIVE, 0, 1, 0,
                1, 0, new double[0], 1, 2);
        Seating.Axis barre = new Seating.Axis("barre", Seating.Control.STEER, 1, Seating.AxisMode.RETURN, -1, 1, 0, 1,
                1, new double[0], 3, 4);
        Seating.Axis frein = new Seating.Axis("frein", Seating.Control.BRAKE, 2, Seating.AxisMode.DIRECT, 0, 1, 0, 0,
                0, new double[0], 5, 0);
        Seating.Axis embrayage = new Seating.Axis("embrayage", Seating.Control.CLUTCH, 3, Seating.AxisMode.DIRECT, 0, 1,
                0, 0, 0, new double[0], 6, 0);
        Seating.Axis main = new Seating.Axis("main", Seating.Control.HANDBRAKE, 4, Seating.AxisMode.DIRECT, 0, 1, 0, 0,
                0, new double[0], 7, 0);
        Seating.Axis fleche = new Seating.Axis("fleche", null, 5, Seating.AxisMode.PROGRESSIVE, -1, 1, 0, 1, 0,
                new double[0], 8, 0);
        double[] positions = {0.25, -0.5, 0.75, 7.0, Double.NaN, 1.0};
        VehicleInput recue = new VehicleInput(0f, 0f, 0f, 0f, 0.5f, (byte) 3, 0b101);
        VehicleInput composee = recue.withAxes(List.of(gaz, barre, frein, embrayage, main, fleche),
                axis -> positions[axis.variable()]);
        assertEquals(new VehicleInput(0.25f, 0.75f, -0.5f, 1f, 0f, (byte) 3, 0b101), composee);
        VehicleInput partielle = recue.withAxes(List.of(gaz, fleche), axis -> positions[axis.variable()]);
        assertArrayEquals(new float[] {0.25f, 0f, 0.5f}, new float[] {partielle.throttle(), partielle.steer(),
                partielle.handbrake()}, "les autres contrôles restent ceux du siège");
        assertSame(recue, recue.withAxes(List.of(), axis -> 0), "sans axe, la même entrée");
        assertSame(recue, recue.withAxes(List.of(fleche), axis -> 0));
    }
}
