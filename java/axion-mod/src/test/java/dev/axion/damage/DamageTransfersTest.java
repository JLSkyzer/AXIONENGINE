package dev.axion.damage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-895, T-1507 : l'énergie traverse les attaches qui le déclarent, sans tourner dans une boucle (ADR-243 D11). */
class DamageTransfersTest {

    private static DamageTransfers<String> sur(Map<String, List<DamageTransfers.Edge<String>>> edges, int hops,
            double min) {
        return new DamageTransfers<>(from -> edges.getOrDefault(from, List.of()), hops, min);
    }

    private static DamageTransfers.Edge<String> vers(String to, double fraction) {
        return new DamageTransfers.Edge<>(to, fraction);
    }

    @Test
    @DisplayName("T-895 : un camion et sa remorque — la fraction du socket d'où l'énergie part passe à l'autre bout")
    void remorque() {
        var graphe = sur(Map.of("camion", List.of(vers("remorque", 0.25))), 8, 0);
        var recu = graphe.propagate("camion", 4000.0);
        assertEquals(1, recu.size());
        assertEquals("remorque", recu.get(0).to());
        assertEquals(1000.0, recu.get(0).energy(), 1e-9);
        assertEquals(1, recu.get(0).hops());
    }

    @Test
    @DisplayName("T-1507 : une chaîne atténue à chaque saut, et s'arrête au plus long chemin")
    void chaine() {
        Map<String, List<DamageTransfers.Edge<String>>> chaine = new HashMap<>();
        for (int i = 0; i < 10; i++) {
            chaine.put("w" + i, List.of(vers("w" + (i + 1), 0.5)));
        }
        var recu = sur(chaine, 8, 0).propagate("w0", 1024.0);
        assertEquals(8, recu.size(), "au plus 8 attaches de la source");
        assertEquals("w8", recu.get(7).to());
        assertEquals(1024.0 / 256.0, recu.get(7).energy(), 1e-9);
        assertEquals(8, recu.get(7).hops());
        assertEquals(3, sur(chaine, 3, 0).propagate("w0", 1024.0).size());
        assertTrue(sur(chaine, 0, 0).propagate("w0", 1024.0).isEmpty());
    }

    @Test
    @DisplayName("T-1507 : une boucle d'attaches ne fait pas tourner l'énergie : chaque assembly reçoit au plus une fois")
    void boucle() {
        var graphe = sur(Map.of("a", List.of(vers("b", 1.0)), "b", List.of(vers("c", 1.0)), "c", List.of(vers("a", 1.0))), 8,
                0);
        var recu = graphe.propagate("a", 100.0);
        assertEquals(List.of("b", "c"), recu.stream().map(DamageTransfers.Delivery::to).toList());
        assertTrue(recu.stream().noneMatch(d -> d.to().equals("a")), "la source ne se reçoit pas elle-même");
    }

    @Test
    @DisplayName("T-1507 : un losange ne livre qu'une fois à l'arrivée, par le chemin le plus court")
    void losange() {
        var graphe = sur(Map.of("a", List.of(vers("b", 0.5), vers("c", 0.5)), "b", List.of(vers("d", 1.0)), "c",
                List.of(vers("d", 1.0))), 8, 0);
        var recu = graphe.propagate("a", 100.0);
        assertEquals(3, recu.size());
        assertEquals(1, recu.stream().filter(d -> d.to().equals("d")).count());
        assertEquals(50.0, recu.stream().filter(d -> d.to().equals("d")).findFirst().orElseThrow().energy(), 1e-9);
    }

    @Test
    @DisplayName("T-1507 : en deçà de l'énergie minimale, ou à fraction nulle ou non finie, rien ne passe ; au-delà de 1, 1")
    void bornes() {
        var graphe = sur(Map.of("a", List.of(vers("b", 0.0), vers("c", Double.NaN), vers("d", -1.0), vers("e", 3.0),
                vers("f", 0.001))), 8, 5.0);
        var recu = graphe.propagate("a", 1000.0);
        assertEquals(List.of("e"), recu.stream().map(DamageTransfers.Delivery::to).toList(),
                "f ne reçoit qu'1 J, sous les 5 J minimaux ; e reçoit tout, une fraction ne dépasse pas 1");
        assertEquals(1000.0, recu.get(0).energy(), 1e-9);
        assertTrue(sur(Map.of("a", List.of(vers("b", 1.0))), 8, 0).propagate("a", Double.POSITIVE_INFINITY).isEmpty(),
                "une énergie infinie ne se propage pas");
        assertTrue(sur(Map.of("a", List.of(vers("b", 1.0))), 8, 0).propagate("a", 0.0).isEmpty(),
                "une énergie nulle ne livre rien, même sans minimum");
    }

    @Test
    @DisplayName("T-1507 : le minimum est inclusif : une réception qui l'atteint pile est livrée, une réception en dessous ne l'est pas")
    void minimumInclusif() {
        var graphe = sur(Map.of("a", List.of(vers("b", 0.5))), 8, 50.0);
        assertEquals(1, graphe.propagate("a", 100.0).size(), "50 J reçus pour un minimum de 50 J");
        assertTrue(graphe.propagate("a", 99.0).isEmpty(), "49,5 J reçus : sous le minimum");
    }
}
