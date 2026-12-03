package dev.axion.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Optional;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-191 D2 — ce que le journal d'AXION dit d'erreurs entre dans l'historique, le reste non. */
class LogCaptureTest {

    @Test
    @DisplayName("Les erreurs E- des journaux d'AXION sont retenues, avec le mod désigné ; les autres non")
    void capture() {
        ErrorHistory history = new ErrorHistory(8);
        Logger axion = LogManager.getLogger("dev.axion.essai.Capture");
        Logger ailleurs = LogManager.getLogger("garage.Journal");
        LogCapture capture = LogCapture.attach(history);
        try {
            axion.error("AXION : E-1012 la source {} de {} est désactivée", "garage:jauge", "garage");
            try (var ignored = LogCapture.blaming("garage")) {
                axion.error("AXION : E-1012 le canal {} est désactivé", "garage:phare");
            }
            axion.error("AXION : E-1002 ABI incompatible");
            axion.info("AXION : E-1010 cité dans une information");
            axion.error("AXION : sans code");
            ailleurs.error("E-1012 dit par un autre mod");
        } finally {
            capture.detach();
        }
        axion.error("AXION : E-1003 après le détachement");

        List<ErrorHistory.Entry> entries = history.recent();
        assertEquals(List.of("E-1012", "E-1012", "E-1002"),
                entries.stream().map(ErrorHistory.Entry::code).toList(), entries.toString());
        assertEquals("AXION : E-1012 la source garage:jauge de garage est désactivée", entries.get(0).message());
        assertEquals(Optional.empty(), entries.get(0).modId());
        assertEquals(Optional.of("garage"), entries.get(1).modId());
        assertEquals(Optional.empty(), entries.get(2).modId(), "la désignation finit avec son bloc");
    }
}
