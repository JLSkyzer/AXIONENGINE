package dev.axion.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-191 D2 — les erreurs {@code E-xxxx} récentes, bornées, avec le mod en cause. */
class ErrorHistoryTest {

    @Test
    @DisplayName("Le code d'une erreur est le premier E- suivi de quatre chiffres, et rien d'autre")
    void lectureDuCode() {
        assertEquals(Optional.of("E-1012"), ErrorHistory.codeIn("AXION : E-1012 la source x, voir aussi E-1011"));
        assertEquals(Optional.of("E-2000"), ErrorHistory.codeIn("(E-2000)"));
        assertEquals(Optional.empty(), ErrorHistory.codeIn("rien à signaler"));
        assertEquals(Optional.empty(), ErrorHistory.codeIn("E-10123 n'est pas un code, E-12 non plus"));
        assertEquals(Optional.empty(), ErrorHistory.codeIn("NOTE-1012"));
    }

    @Test
    @DisplayName("Un message sans code n'est pas retenu ; un message avec code l'est, avec son heure et son mod")
    void enregistrement() {
        ErrorHistory history = new ErrorHistory(4);
        Instant heure = Instant.ofEpochMilli(1_000);

        history.record(heure, "AXION : simple avertissement", "garage");
        history.record(heure, "AXION : E-1012 le canal est désactivé", "garage");
        history.record(heure, "AXION : E-1002 ABI", null);

        List<ErrorHistory.Entry> entries = history.recent();
        assertEquals(2, entries.size(), entries.toString());
        assertEquals(new ErrorHistory.Entry(heure, "E-1012", "AXION : E-1012 le canal est désactivé",
                Optional.of("garage")), entries.get(0));
        assertEquals(Optional.empty(), entries.get(1).modId());
    }

    @Test
    @DisplayName("Au plus 500 erreurs : les plus anciennes partent d'abord")
    void borne() {
        assertEquals(500, ErrorHistory.CAPACITY);
        ErrorHistory history = new ErrorHistory(ErrorHistory.CAPACITY);
        for (int index = 0; index < 503; index++) {
            history.record(Instant.ofEpochMilli(index), "E-1010 numéro " + index, null);
        }
        List<ErrorHistory.Entry> entries = history.recent();
        assertEquals(500, entries.size());
        assertTrue(entries.get(0).message().endsWith("numéro 3"), entries.get(0).message());
        assertTrue(entries.get(499).message().endsWith("numéro 502"), entries.get(499).message());
    }
}
