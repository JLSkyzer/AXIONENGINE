package dev.axion.quality;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.diag.Texts;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-192 D8 : ce que {@code /axion render quality} lit et change, et les options {@code quality.*}. */
class QualityCommandsTest {

    private static QualityController natif() {
        QualityController controller = new QualityController();
        controller.configure(Map.of(), 128, 2_000_000L);
        controller.backend(true);
        return controller;
    }

    private static String joined(List<String> lines) {
        return String.join("\n", lines);
    }

    @Test
    @DisplayName("L'état dit chaque sous-système livré, et le jalon de ceux qui ne le sont pas")
    void etat() {
        String report = joined(QualityCommands.report(natif()));

        assertTrue(report.contains("lighting : Q-1 (low), le backend"), report);
        assertTrue(report.contains("skinning : Q-2 (medium), automatique, 32 instances en palettes GPU au plus"),
                report);
        assertTrue(report.contains("deformation : Q-4 (ultra), automatique, tout, vibrations comprises"), report);
        assertTrue(report.contains(
                "collider_refit se règle au serveur, pour tous : deformation.collider_refit_threshold"), report);
        assertTrue(report.contains("particles arrive en M8"), report);
        assertFalse(report.contains("M6"), report);
    }

    @Test
    @DisplayName("T-1634 : forcer la déformation se dit, niveau par niveau ; le refit de collision renvoie au serveur (R-1812)")
    void laDeformation() {
        QualityController controller = natif();
        Map<String, String> said = Map.of("off", "Q-0 (off), forcé, variantes de mesh seules",
                "low", "Q-1 (low), forcé, bosses seules", "medium", "Q-2 (medium), forcé, bosses et retour élastique",
                "high", "Q-3 (high), forcé, plis fins et déchirures", "ultra", "Q-4 (ultra), forcé, tout");
        said.forEach((word, expected) -> {
            QualityCommands.Answer answer =
                    QualityCommands.set(controller, QualitySubsystem.DEFORMATION, word, Texts.FRENCH);
            assertTrue(answer.applied(), word);
            assertTrue(joined(answer.lines()).contains(expected), joined(answer.lines()));
            assertTrue(joined(answer.lines()).contains("quality.deformation"), "comment le rendre durable");
        });
        QualityCommands.Answer refit =
                QualityCommands.set(controller, QualitySubsystem.COLLIDER_REFIT, "high", Texts.FRENCH);
        assertFalse(refit.applied());
        assertTrue(joined(refit.lines()).contains("se règle au serveur"), joined(refit.lines()));
    }

    @Test
    @DisplayName("ADR-192 D3 : l'état dit les crans de dégradation du rendu et le dernier pris, avec sa cause")
    void crans() {
        QualityController controller = natif();
        controller.renderLimits(128, 512);
        assertTrue(joined(QualityCommands.report(controller))
                        .contains("rendu (19.12) : aucun cran pris sur 13 — biais de LOD +0, distance 128 blocs, "
                                + "nodes de détail montrés, plafond d'instances 512"),
                joined(QualityCommands.report(controller)));

        Frames frames = new Frames();
        for (int window = 0; window < 10; window++) {
            frames.window(3_000_000L, (nanos, now) -> controller.observe(nanos, 0, now));
        }
        String report = joined(QualityCommands.report(controller));
        assertTrue(report.contains("rendu (19.12) : 2 crans pris sur 13 — biais de LOD +2, distance 128 blocs"),
                report);
        assertTrue(report.contains("dernier cran : qualité rendu, biais de LOD +1 → +2 : "
                + "préparation de rendu au-dessus du budget"), report);
    }

    @Test
    @DisplayName("T-982 : forcer un niveau le tient, le rendre au gouverneur aussi")
    void forcerEtRendre() {
        QualityController controller = natif();

        QualityCommands.Answer forced = QualityCommands.set(controller, QualitySubsystem.SKINNING, "ultra", Texts.FRENCH);

        assertTrue(forced.applied());
        assertTrue(joined(forced.lines()).contains("skinning : Q-4 (ultra), forcé"), joined(forced.lines()));
        assertTrue(joined(forced.lines()).contains("quality.skinning"), "comment le rendre durable");
        assertEquals(QualityLevel.ULTRA, controller.level(QualitySubsystem.SKINNING));

        QualityCommands.Answer given = QualityCommands.set(controller, QualitySubsystem.SKINNING, "auto", Texts.FRENCH);

        assertTrue(given.applied());
        assertEquals(Optional.empty(), controller.forced(QualitySubsystem.SKINNING));
        assertTrue(joined(given.lines()).contains("automatique"), joined(given.lines()));
    }

    @Test
    @DisplayName("Q-0 forcé sous le backend natif : le skinning CPU, dit comme tel")
    void skinningCpu() {
        QualityController controller = natif();

        String answer = joined(QualityCommands.set(controller, QualitySubsystem.SKINNING, "off", Texts.FRENCH).lines());

        assertTrue(answer.contains("Q-0 (off), forcé, au CPU sous render.vanilla_max_skinned_vertices"), answer);
        assertTrue(controller.cpuSkinning());
    }

    @Test
    @DisplayName("R-1810 : un niveau ou un sous-système pas encore livré se refuse en nommant son jalon")
    void refus() {
        QualityController controller = natif();
        for (String level : new String[] {"high", "auto"}) {
            QualityCommands.Answer answer = QualityCommands.set(controller, QualitySubsystem.PARTICLES, level, Texts.FRENCH);
            assertFalse(answer.applied(), level);
            assertTrue(joined(answer.lines()).contains("particles arrive en M8"), joined(answer.lines()));
        }
        QualityCommands.Answer above = QualityCommands.set(controller, QualitySubsystem.LIGHTING, "ultra", Texts.FRENCH);
        assertFalse(above.applied());
        assertTrue(joined(above.lines()).contains("M9"), joined(above.lines()));
        QualityCommands.Answer unknown = QualityCommands.set(controller, QualitySubsystem.SKINNING, "max", Texts.FRENCH);
        assertFalse(unknown.applied());
        assertTrue(joined(unknown.lines()).contains("off, low, medium, high, ultra, auto"), joined(unknown.lines()));
    }

    @Test
    @DisplayName("Un niveau forcé qui ne peut pas être tenu tel quel le dit (R-840)")
    void contrainte() {
        QualityController vanilla = new QualityController();
        vanilla.backend(false);

        String answer = joined(QualityCommands.set(vanilla, QualitySubsystem.SKINNING, "high", Texts.FRENCH).lines());

        assertTrue(answer.contains("le backend vanilla ne skinne qu'au CPU (Q-0)"), answer);
    }

    @Test
    @DisplayName("Forcer l'éclairage choisit le backend à la prochaine image")
    void eclairage() {
        QualityController controller = natif();

        String answer = joined(QualityCommands.set(controller, QualitySubsystem.LIGHTING, "off", Texts.FRENCH).lines());

        assertTrue(answer.contains("le backend est choisi de nouveau à la prochaine image"), answer);
        assertEquals(Optional.of(false), controller.requestedNative());
    }

    @Test
    @DisplayName("Les options quality.* : les niveaux forcés, sans les auto ; refit sans option")
    void options() {
        Map<String, String> config = new HashMap<>();
        for (QualitySubsystem subsystem : QualitySubsystem.values()) {
            subsystem.option().ifPresent(key -> config.put(key, "auto"));
        }
        config.put("quality.skinning", "high");
        config.put("quality.deformation", "low");

        assertEquals(Map.of(QualitySubsystem.SKINNING, QualityLevel.HIGH, QualitySubsystem.DEFORMATION,
                QualityLevel.LOW), QualityOptions.forced(config::get));
        assertEquals(Optional.empty(), QualitySubsystem.COLLIDER_REFIT.option());
        assertEquals(9, config.size());
    }

    @Test
    @DisplayName("T-1634 : deformation.quality propose le niveau de l'installation, quality.deformation du joueur prime")
    void leNiveauDeLInstallation() {
        Map<String, String> config = new HashMap<>();
        for (QualitySubsystem subsystem : QualitySubsystem.values()) {
            subsystem.option().ifPresent(key -> config.put(key, "auto"));
        }
        assertEquals(Map.of(), QualityOptions.forced(config::get, "auto"));
        assertEquals(Map.of(QualitySubsystem.DEFORMATION, QualityLevel.MEDIUM), QualityOptions.forced(config::get, "medium"));
        config.put("quality.deformation", "high");
        assertEquals(Map.of(QualitySubsystem.DEFORMATION, QualityLevel.HIGH), QualityOptions.forced(config::get, "medium"));
    }

    @Test
    @DisplayName("D7 : les cœurs et la mémoire vidéo, dite inconnue sans extension qui la donne")
    void materiel() {
        assertEquals("cœurs : 16 ; mémoire vidéo : 12288 Mio au total (GL_NVX_gpu_memory_info)",
                new Hardware(16, 12_582_912L, Hardware.Source.NVX).describe());
        assertEquals("cœurs : 8 ; mémoire vidéo : 2048 Mio libres (GL_ATI_meminfo)",
                new Hardware(8, 2_097_152L, Hardware.Source.ATI).describe());
        assertEquals("cœurs : 4 ; mémoire vidéo : inconnue", new Hardware(4, 0, Hardware.Source.UNKNOWN).describe());
    }
}
