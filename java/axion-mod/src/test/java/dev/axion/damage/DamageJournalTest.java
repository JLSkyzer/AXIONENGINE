package dev.axion.damage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.damage.DamageRecord;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-1505 : le journal des gros dégâts, un anneau borné, du plus récent au plus ancien (ADR-243 D7). */
class DamageJournalTest {

    private static DamageRecord ligne(long tick) {
        return new DamageRecord(tick, "minecraft:overworld", new UUID(0, tick), "ns:car", "capot", 1000f * tick, 0, 2, 0.5f,
                Optional.empty());
    }

    @Test
    @DisplayName("T-1505 : le seuil est inclusif, et zéro ne note jamais une énergie nulle")
    void leSeuil() {
        DamageJournal journal = new DamageJournal(8, 100f);
        assertFalse(journal.heavy(99.99f));
        assertTrue(journal.heavy(100f));
        assertTrue(journal.heavy(5000f));
        DamageJournal tout = new DamageJournal(8, 0f);
        assertTrue(tout.heavy(0.001f), "un seuil nul note tout ce qui a absorbé quelque chose");
        assertFalse(tout.heavy(0f), "mais pas ce qui n'a rien absorbé");
        assertEquals(100f, journal.threshold());
    }

    @Test
    @DisplayName("T-1505 : l'anneau perd les plus anciennes, rend la plus récente d'abord, et compte tout")
    void l_anneau() {
        DamageJournal journal = new DamageJournal(3, 0f);
        for (long tick = 1; tick <= 5; tick++) {
            journal.add(ligne(tick));
        }
        List<DamageRecord> recent = journal.recent(10);
        assertEquals(List.of(5L, 4L, 3L), recent.stream().map(DamageRecord::tick).toList());
        assertEquals(List.of(5L, 4L), journal.recent(2).stream().map(DamageRecord::tick).toList());
        assertTrue(journal.recent(0).isEmpty());
        assertEquals(5, journal.total(), "le total compte aussi les lignes qui ont cédé");
    }

    @Test
    @DisplayName("T-1505 : réduire l'anneau rejette les plus anciennes ; vider garde le total")
    void reglerEtVider() {
        DamageJournal journal = new DamageJournal(4, 0f);
        for (long tick = 1; tick <= 4; tick++) {
            journal.add(ligne(tick));
        }
        journal.configure(2, 50f);
        assertEquals(List.of(4L, 3L), journal.recent(10).stream().map(DamageRecord::tick).toList());
        assertEquals(50f, journal.threshold());
        journal.configure(0, 50f);
        journal.add(ligne(9));
        assertEquals(1, journal.recent(10).size(), "un anneau de zéro vaut un");
        journal.clear();
        assertTrue(journal.recent(10).isEmpty());
        assertEquals(5, journal.total());
    }
}
