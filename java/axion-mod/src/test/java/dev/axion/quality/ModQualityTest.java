package dev.axion.quality;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.quality.QualityForceResult;
import dev.axion.api.quality.QualityForceResult.Status;
import dev.axion.api.quality.QualityHold;
import dev.axion.diag.Texts;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-192 D10, R-848 : un mod force un niveau de qualité sur ce que le joueur laisse en automatique, puis le rend. */
class ModQualityTest {

    private final List<String> journal = new ArrayList<>();

    private static QualityController natif(Map<QualitySubsystem, QualityLevel> options) {
        QualityController controller = new QualityController();
        controller.configure(options, 128, 2_000_000);
        controller.backend(true);
        controller.renderLimits(128, 512);
        return controller;
    }

    private ModQuality mods(QualityController controller) {
        return new ModQuality(controller, () -> {}, journal::add);
    }

    private static QualityHold held(QualityForceResult result) {
        assertEquals(Status.HELD, result.status(), result.message());
        assertTrue(result.granted());
        return result.hold().orElseThrow();
    }

    @Test
    @DisplayName("Sur un sous-système en automatique, le niveau demandé est tenu et le gouverneur n'y touche pas")
    void tenu() {
        QualityController controller = natif(Map.of());

        QualityHold hold = held(mods(controller).force("cinema", "skinning", 4));

        assertEquals("cinema", hold.modId());
        assertEquals("skinning", hold.subsystem());
        assertEquals(4, hold.level());
        assertTrue(hold.active());
        assertFalse(hold.released());
        assertEquals(QualityLevel.ULTRA, controller.level(QualitySubsystem.SKINNING));
        assertTrue(controller.forced(QualitySubsystem.SKINNING).isPresent());
        Frames frames = new Frames();
        for (int window = 0; window < 40; window++) {
            frames.window(3_000_000, (nanos, now) -> controller.observe(nanos, 0, now));
        }
        assertEquals(QualityLevel.ULTRA, controller.level(QualitySubsystem.SKINNING));
        assertTrue(controller.renderDepth() > 0, "les autres crans se prennent toujours");
        assertTrue(QualityCommands.describe(controller, QualitySubsystem.SKINNING, Texts.FRENCH)
                        .startsWith("skinning : Q-4 (ultra), forcé par le mod cinema"),
                QualityCommands.describe(controller, QualitySubsystem.SKINNING, Texts.FRENCH));
        assertEquals(1, journal.size(), journal.toString());
        assertTrue(journal.get(0).contains("cinema") && journal.get(0).contains("skinning"), journal.get(0));
    }

    @Test
    @DisplayName("Rendre la main revient au gouverneur ; le rendre deux fois ne fait rien")
    void rendu() {
        QualityController controller = natif(Map.of());
        QualityHold hold = held(mods(controller).force("cinema", "skinning", 4));

        hold.release();

        assertTrue(hold.released());
        assertFalse(hold.active());
        assertEquals(Optional.empty(), controller.forced(QualitySubsystem.SKINNING));
        assertEquals(QualityLevel.MEDIUM, controller.level(QualitySubsystem.SKINNING));
        assertEquals(2, journal.size(), journal.toString());

        hold.release();

        assertEquals(2, journal.size(), journal.toString());
    }

    @Test
    @DisplayName("Ce que le joueur force, par option ou par commande, se refuse en le disant")
    void joueurDevant() {
        QualityController option = natif(Map.of(QualitySubsystem.SKINNING, QualityLevel.HIGH));

        QualityForceResult refused = mods(option).force("cinema", "skinning", 4);

        assertEquals(Status.PLAYER_FORCED, refused.status());
        assertTrue(refused.hold().isEmpty());
        assertTrue(refused.message().contains("high"), refused.message());
        assertEquals(QualityLevel.HIGH, option.level(QualitySubsystem.SKINNING));

        QualityController command = natif(Map.of());
        command.force(QualitySubsystem.SKINNING, QualityLevel.LOW);
        assertEquals(Status.PLAYER_FORCED, mods(command).force("cinema", "skinning", 4).status());
        assertTrue(journal.isEmpty(), journal.toString());
    }

    @Test
    @DisplayName("Le joueur qui force pendant la prise passe devant ; rendu à auto, la prise reprend")
    void joueurPendantLaPrise() {
        QualityController controller = natif(Map.of());
        QualityHold hold = held(mods(controller).force("cinema", "skinning", 4));

        QualityCommands.set(controller, QualitySubsystem.SKINNING, "low", Texts.FRENCH);

        assertEquals(QualityLevel.LOW, controller.level(QualitySubsystem.SKINNING));
        assertFalse(hold.active());
        assertFalse(hold.released());
        String forced = QualityCommands.describe(controller, QualitySubsystem.SKINNING, Texts.FRENCH);
        assertTrue(forced.contains("Q-1 (low), forcé") && forced.contains("le mod cinema"), forced);

        QualityCommands.set(controller, QualitySubsystem.SKINNING, "auto", Texts.FRENCH);

        assertTrue(hold.active());
        assertEquals(QualityLevel.ULTRA, controller.level(QualitySubsystem.SKINNING));
    }

    @Test
    @DisplayName("Un sous-système déjà tenu se refuse en nommant qui le tient")
    void dejaTenu() {
        QualityController controller = natif(Map.of());
        QualityHold first = held(mods(controller).force("cinema", "skinning", 4));

        QualityForceResult second = mods(controller).force("photo", "skinning", 2);

        assertEquals(Status.ALREADY_HELD, second.status());
        assertTrue(second.message().contains("cinema"), second.message());
        first.release();
        held(mods(controller).force("photo", "skinning", 2));
        assertEquals(QualityLevel.MEDIUM, controller.level(QualitySubsystem.SKINNING));
        first.release();
        assertTrue(controller.forced(QualitySubsystem.SKINNING).isPresent(), "une prise rendue n'en rend pas une autre");
    }

    @Test
    @DisplayName("Un nom inconnu, un niveau pas encore livré et un niveau hors de 0 à 4 se refusent")
    void bornes() {
        QualityController controller = natif(Map.of());
        ModQuality mods = mods(controller);

        assertEquals(Status.UNKNOWN_SUBSYSTEM, mods.force("cinema", "ombres", 1).status());
        QualityForceResult later = mods.force("cinema", "shadows", 1);
        assertEquals(Status.NOT_DELIVERED, later.status());
        assertTrue(later.message().contains("M9"), later.message());
        assertEquals(Status.NOT_DELIVERED, mods.force("cinema", "lighting", 4).status());
        assertThrows(IllegalArgumentException.class, () -> mods.force("cinema", "skinning", 5));
        assertThrows(IllegalArgumentException.class, () -> mods.force("cinema", "skinning", -1));
        assertThrows(IllegalArgumentException.class, () -> mods.force(" ", "skinning", 1));
    }

    @Test
    @DisplayName("Un éclairage tenu demande son backend ; un render.backend explicite du joueur le refuse")
    void eclairage() {
        QualityController controller = natif(Map.of());
        QualityHold hold = held(mods(controller).force("cinema", "lighting", 0));
        assertEquals(Optional.of(false), controller.requestedNative());

        controller.pinLighting(Optional.of("render.backend = native"));

        assertFalse(hold.active());
        assertEquals(Optional.empty(), controller.requestedNative());
        hold.release();
        QualityForceResult refused = mods(controller).force("cinema", "lighting", 0);
        assertEquals(Status.PLAYER_FORCED, refused.status());
        assertTrue(refused.message().contains("render.backend = native"), refused.message());
    }

    @Test
    @DisplayName("Quitter le monde rend toutes les prises")
    void depart() {
        QualityController controller = natif(Map.of());
        QualityHold skinning = held(mods(controller).force("cinema", "skinning", 4));
        QualityHold lighting = held(mods(controller).force("photo", "lighting", 0));

        mods(controller).releaseAll();

        assertTrue(skinning.released() && lighting.released());
        assertEquals(Optional.empty(), controller.forced(QualitySubsystem.SKINNING));
        assertEquals(Optional.empty(), controller.requestedNative());
    }

    @Test
    @DisplayName("Hors de son thread, la demande et le retour se refusent")
    void thread() {
        QualityController controller = natif(Map.of());
        boolean[] elsewhere = {false};
        ModQuality mods = new ModQuality(controller, () -> {
            if (elsewhere[0]) {
                throw new IllegalStateException("thread");
            }
        }, journal::add);
        QualityHold hold = held(mods.force("cinema", "skinning", 4));
        elsewhere[0] = true;

        assertThrows(IllegalStateException.class, () -> mods.force("cinema", "lighting", 0));
        assertThrows(IllegalStateException.class, hold::release);
        assertEquals(QualityLevel.ULTRA, controller.level(QualitySubsystem.SKINNING));
    }
}
