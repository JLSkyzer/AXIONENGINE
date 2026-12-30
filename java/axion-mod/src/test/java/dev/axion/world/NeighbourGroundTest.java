package dev.axion.world;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** T-1612 : le sol qu'un client estime pour une colonne sans chunk, d'après ses voisines chargées (A414, R-647 cas 3). */
class NeighbourGroundTest {

    private final Map<Long, Integer> chargees = new HashMap<>();

    private int sol(int x, int z, int portee) {
        return NeighbourGround.estimate(
                (cx, cz) -> chargees.getOrDefault(((long) cx << 32) ^ (cz & 0xFFFFFFFFL), UnloadedSections.NO_GROUND),
                x, z, portee);
    }

    private void charge(int x, int z, int haut) {
        chargees.put(((long) x << 32) ^ (z & 0xFFFFFFFFL), haut);
    }

    @Test
    void sansVoisineChargeeAucunSolNeSEstime() {
        assertEquals(UnloadedSections.NO_GROUND, sol(0, 0, 4));
        charge(5, 0, 80);
        assertEquals(UnloadedSections.NO_GROUND, sol(0, 0, 4), "au-delà de la portée");
        assertEquals(80, sol(1, 0, 4), "au bord de la portée");
    }

    @Test
    void lePlusHautDuPremierAnneauQuiEnAUne() {
        charge(1, 0, 70);
        charge(-1, -1, 95);
        charge(2, 0, 200);
        assertEquals(95, sol(0, 0, 4), "le plus haut des plus proches, coins compris ; l'anneau d'après ne compte pas");
        chargees.clear();
        charge(0, -3, 64);
        charge(3, 3, 61);
        charge(-4, 0, 180);
        assertEquals(64, sol(0, 0, 4));
    }

    /** Une colonne chargée et vide a un sol sous le monde : elle compte, et n'est pas une colonne absente. */
    @Test
    void uneVoisineVideCompte() {
        charge(0, 1, -65);
        assertEquals(-65, sol(0, 0, 4));
    }

    @Test
    void laColonneElleMemeNeCompteJamais() {
        charge(0, 0, 300);
        assertEquals(UnloadedSections.NO_GROUND, sol(0, 0, 4), "elle n'a pas son chunk : rien à y lire");
    }
}
