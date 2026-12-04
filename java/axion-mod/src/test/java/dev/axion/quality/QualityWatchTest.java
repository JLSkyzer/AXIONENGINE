package dev.axion.quality;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.axion.api.quality.QualityProfile;
import dev.axion.api.quality.SimulationQuality;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-191 D7 : chaque changement est dit une fois, par rapport au dernier instantané vu. */
class QualityWatchTest {

    private static QualityProfile at(int level) {
        return QualityViews.server(level, 30_000_000, 25_000_000);
    }

    @Test
    @DisplayName("Au serveur, le départ est le nominal : un palier déjà dégradé au premier tick est dit")
    void depuisLeNominal() {
        QualityWatch watch = new QualityWatch(QualityDiff::simulation, at(0));

        assertEquals(true, watch.observe(at(1)).orElseThrow().startsWith("simulation NORMAL → DEGRADED_1"));
        assertEquals(Optional.empty(), watch.observe(at(1)), "dit une seule fois");
        watch.reset();
        assertEquals(true, watch.observe(at(1)).orElseThrow().startsWith("simulation NORMAL → DEGRADED_1"),
                "un serveur neuf repart du nominal");
    }

    @Test
    @DisplayName("Chez un client, le premier instantané est le départ : ce qu'il vaut n'est pas un changement")
    void depuisLePremierInstantane() {
        QualityWatch watch = new QualityWatch(QualityDiff::simulation, null);

        assertEquals(Optional.empty(), watch.observe(at(2)));
        assertEquals(Optional.of("simulation DEGRADED_2 → NORMAL"), watch.observe(at(0)));
    }

    @Test
    @DisplayName("Le profil du serveur ne porte que la simulation")
    void profilDuServeur() {
        assertEquals(new QualityProfile(List.of(), Optional.empty(),
                new SimulationQuality(0, "NORMAL", Optional.empty())), at(0));
    }
}
