package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** R-1730, R-280, ADR-153 D4, ADR-192 D9 : la file des créations avance sous budgets, jamais sous son plancher. */
class LoadQueueTest {

    /** Une horloge que chaque création avance de {@code prep} nanosecondes. */
    private static final class Horloge {
        long maintenant;
    }

    private static LoadQueue<String> file(Horloge horloge, String... elements) {
        LoadQueue<String> file = new LoadQueue<>(() -> horloge.maintenant);
        for (String element : elements) {
            file.offer(element);
        }
        return file;
    }

    /** Des noms distincts, pour remplir une file. */
    private static String[] elements(String prefixe, int combien) {
        String[] noms = new String[combien];
        for (int i = 0; i < combien; i++) {
            noms[i] = prefixe + i;
        }
        return noms;
    }

    @Test
    @DisplayName("R-1730 : au-delà du plancher, la file s'arrête avant que l'élément suivant dépasse le budget")
    void budgetRespecte() {
        Horloge horloge = new Horloge();
        LoadQueue<String> file = file(horloge, "a", "b", "c", "d", "e", "f", "g", "h");
        List<String> crees = new ArrayList<>();
        int n = file.drain(650, 0, element -> {
            horloge.maintenant += 100;
            crees.add(element);
            return true;
        });
        // Six à 100 ; la septième en coûterait 100 de plus, au-delà de 650.
        assertEquals(6, n);
        assertEquals(List.of("a", "b", "c", "d", "e", "f"), crees);
        assertEquals(2, file.size(), "l'excédent attend le tick suivant");
    }

    @Test
    @DisplayName("R-1730 : quatre créations au moins par tick, même quand les deux budgets sont dépassés")
    void plancher() {
        Horloge horloge = new Horloge();
        LoadQueue<String> file = file(horloge, elements("a", 4));
        assertEquals(4, file.drain(10, 200_000, element -> true));
        // 500 000 par création : une seule dépasse déjà les deux budgets.
        file.submitted(2_000_000);
        for (String element : elements("b", 10)) {
            file.offer(element);
        }
        int n = file.drain(10, 200_000, element -> {
            horloge.maintenant += 1_000;
            return true;
        });
        assertEquals(4, n);
        assertEquals(6, file.size());
        assertEquals(4, file.drain(10, 200_000, element -> true), "le tick suivant reprend");
        assertEquals(2, file.drain(10, 200_000, element -> true), "ce qui reste");
    }

    @Test
    @DisplayName("R-1730 : ce qui ne se crée pas n'entre pas au plancher et reste sous le budget du chargement")
    void echecsSousBudget() {
        Horloge horloge = new Horloge();
        LoadQueue<String> file = file(horloge, elements("retire", 10));
        int n = file.drain(10, 0, element -> {
            horloge.maintenant += 1_000;
            return false;
        });
        assertEquals(0, n);
        assertEquals(6, file.size(), "quatre écartés, puis le budget arrête la file");
    }

    @Test
    @DisplayName("ADR-153 D4 : le coût natif d'une création est la soumission mesurée, rapportée à ses créations")
    void coutNatifMesure() {
        LoadQueue<String> file = file(new Horloge(), elements("a", 6));
        // Premier tick : préparations nulles, aucune estimation native encore — tout passe.
        assertEquals(6, file.drain(1_000, 0, element -> true));
        // La soumission qui portait ces six créations a pris 600 ns : 100 ns chacune.
        file.submitted(600);
        for (String element : elements("b", 8)) {
            file.offer(element);
        }
        // 100 par création sous un budget de 550 : cinq passent, la sixième dépasserait.
        assertEquals(5, file.drain(550, 0, element -> true));
        assertEquals(3, file.size());
    }

    @Test
    @DisplayName("ADR-153 D4 : ce qui ne se crée pas ne coûte rien au natif et ne compte pas")
    void echecSansCoutNatif() {
        LoadQueue<String> file = file(new Horloge(), "a", "b");
        assertEquals(2, file.drain(1_000, 0, element -> true));
        file.submitted(200);
        for (String element : new String[] {"c", "d", "e", "f", "retire", "g", "h"}) {
            file.offer(element);
        }
        // 100 par création : après quatre créations et « retire », qui ne coûte rien, g tient encore sous 550.
        assertEquals(5, file.drain(550, 0, element -> !element.equals("retire")));
        assertEquals(1, file.size());
    }

    @Test
    @DisplayName("R-280 : au-delà du plancher, la part native reste sous budgets.submit_ns ; 0 : sans limite")
    void budgetDeSoumission() {
        LoadQueue<String> file = file(new Horloge(), elements("a", 4));
        assertEquals(4, file.drain(Long.MAX_VALUE, 600_000, element -> true), "rien de mesuré encore");
        file.submitted(400_000);
        for (String element : elements("b", 15)) {
            file.offer(element);
        }
        // 100 000 par création sous un budget de soumission de 600 000 : six par tick.
        assertEquals(6, file.drain(Long.MAX_VALUE, 600_000, element -> true));
        assertEquals(9, file.drain(Long.MAX_VALUE, 0, element -> true));
    }

    @Test
    @DisplayName("C-38 : ce qui attend son sol garde son tour, l'appui naît avant ce qui est posé dessus")
    void lAttenteGardeSonTour() {
        LoadQueue<String> file = file(new Horloge(), "m0");
        assertEquals(1, file.drain(10, 0, element -> true));
        // Une soumission chargée de tuiles : le coût prévu d'une création dépasse à lui seul le budget.
        file.submitted(2_000_000);
        for (String element : new String[] {"a0", "a1", "a2", "appui", "dessus", "z0", "z1"}) {
            file.offer(element);
        }
        List<String> attentes = new ArrayList<>();
        assertEquals(0, file.drain(10, 0, element -> {
            attentes.add(element);
            return false;
        }));
        file.requeue(attentes);

        List<String> crees = new ArrayList<>();
        while (file.size() > 0) {
            file.drain(10, 0, crees::add);
        }
        assertEquals(List.of("a0", "a1", "a2", "appui", "dessus", "z0", "z1"), crees);
    }

    @Test
    @DisplayName("C-38 : après des créations au même tick, ce qui attend repasse devant ce qui n'a pas été vu")
    void lAttenteRepasseDevant() {
        LoadQueue<String> file = file(new Horloge(), "m0");
        assertEquals(1, file.drain(10, 0, element -> true));
        file.submitted(2_000_000);
        for (String element : new String[] {"appui", "c0", "c1", "c2", "c3", "dessus"}) {
            file.offer(element);
        }
        List<String> attentes = new ArrayList<>();
        assertEquals(4, file.drain(10, 0, element -> {
            if (element.equals("appui")) {
                attentes.add(element);
                return false;
            }
            return true;
        }));
        file.requeue(attentes);

        List<String> crees = new ArrayList<>();
        file.drain(10, 0, crees::add);
        assertEquals(List.of("appui", "dessus"), crees);
    }

    @Test
    @DisplayName("Des attentes plus longues à revoir que le budget cèdent leur tour : la suite passe")
    void lesAttentesNAffamentPas() {
        Horloge horloge = new Horloge();
        LoadQueue<String> file = file(horloge, "w0", "w1", "w2", "w3", "w4", "w5", "pret");
        List<String> crees = new ArrayList<>();
        for (int tick = 0; tick < 4 && crees.isEmpty(); tick++) {
            List<String> attentes = new ArrayList<>();
            file.drain(2_500, 0, element -> {
                horloge.maintenant += 1_000;
                if (element.equals("pret")) {
                    return crees.add(element);
                }
                attentes.add(element);
                return false;
            });
            file.requeue(attentes);
        }
        assertEquals(List.of("pret"), crees);
        assertEquals(6, file.size());
    }

    @Test
    @DisplayName("Une entrée déjà en file n'y entre pas deux fois")
    void sansDoublon() {
        LoadQueue<String> file = file(new Horloge(), "a", "a", "b");
        assertEquals(2, file.size());
        file.drain(Long.MAX_VALUE, 0, element -> true);
        file.offer("a");
        assertEquals(1, file.size(), "sortie de la file, elle peut y revenir");
    }

    @Test
    @DisplayName("Un monde qui se ferme retire ses assemblies de la file, et elles y rentrent si elles reviennent")
    void unMondeQuiSeFermeQuitteLaFile() {
        LoadQueue<String> file = file(new Horloge(), "ici-1", "autre", "ici-2");

        file.forget(element -> element.startsWith("ici"));

        assertEquals(1, file.size());
        List<String> crees = new ArrayList<>();
        file.drain(Long.MAX_VALUE, 0, element -> crees.add(element));
        assertEquals(List.of("autre"), crees);
        file.offer("ici-1");
        assertEquals(1, file.size(), "oubliée, elle peut revenir");
    }
}
