package dev.axion.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** L'échauffement de la prédiction (ADR-195 D2), sans Minecraft ni natif. */
class PredictionWarmupTest {

    /** Une classe dont l'initialisation échoue. */
    static final class Abimee {
        static final int VALEUR = refuser();

        private static int refuser() {
            throw new IllegalStateException("abîmée");
        }
    }

    @Test
    @DisplayName("ADR-195 D2 : chaque classe désignée, et ses imbriquées, est initialisée ; la logique pure se répète à blanc")
    void laRepetitionABlancJoueLeChemin() {
        PredictionWarmup.Report report = PredictionWarmup.run(List.of(), 3);

        assertEquals(List.of(), report.failures());
        for (Class<?> designated : PredictionWarmup.PURE) {
            assertTrue(report.classes().contains(designated.getName()), designated.getName());
            for (Class<?> member : designated.getNestMembers()) {
                assertTrue(report.classes().contains(member.getName()), member.getName());
            }
        }
        assertTrue(report.tiles() > 0, "des tuiles ont été posées puis retirées : " + report.tiles());
        assertTrue(report.commands() > 0, "des commandes ont été encodées : " + report.commands());
        assertEquals(3, report.replays(), "une correction démentie par tour");
        assertEquals(3, report.poses(), "une pose dessinée par tour");
    }

    @Test
    @DisplayName("ADR-195 D2 : une classe qui ne s'initialise pas se dit et n'arrête rien")
    void uneFauteNArreteRien() {
        PredictionWarmup.Report report = PredictionWarmup.run(List.of(Abimee.class), 1);

        assertEquals(1, report.failures().size(), report.failures()::toString);
        assertTrue(report.failures().get(0).startsWith(Abimee.class.getName()), report.failures().get(0));
        assertEquals(1, report.replays());
    }
}
