package dev.axion.quality;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Les niveaux que le client tient : profil initial, gouverneur, niveaux forcés (C-77, ADR-192 D1, D2, D7). */
class QualityControllerTest {

    private static final long BUDGET = 2_000_000;
    private static final long OVER = 3_000_000;
    private static final long CALM = 200_000;

    private final Frames frames = new Frames();

    private static QualityController controller(boolean nativeBackend, int ceiling,
            Map<QualitySubsystem, QualityLevel> configured) {
        QualityController controller = new QualityController();
        controller.configure(configured, ceiling, BUDGET);
        controller.backend(nativeBackend);
        return controller;
    }

    private List<QualityChange> windows(QualityController controller, long nanos, int count) {
        List<QualityChange> changes = new ArrayList<>();
        for (int rank = 0; rank < count; rank++) {
            frames.window(nanos, (sample, now) -> controller.observe(sample, now).ifPresent(changes::add));
        }
        return changes;
    }

    @Test
    void leProfilInitialSuitLeBackend() {
        QualityController natif = controller(true, 128, Map.of());
        assertEquals(QualityLevel.MEDIUM, natif.level(QualitySubsystem.SKINNING));
        assertEquals(QualityLevel.LOW, natif.level(QualitySubsystem.LIGHTING));
        assertEquals(32, natif.skinnedCap());
        assertFalse(natif.cpuSkinning());

        QualityController vanilla = controller(false, 128, Map.of());
        assertEquals(QualityLevel.OFF, vanilla.level(QualitySubsystem.SKINNING));
        assertEquals(QualityLevel.OFF, vanilla.level(QualitySubsystem.LIGHTING));
        assertEquals(128, vanilla.skinnedCap(), "au CPU, seuls l'option et le plafond de sommets bornent");
        assertTrue(vanilla.cpuSkinning());
    }

    @Test
    @DisplayName("T-980 : sous surcharge le niveau baisse, sa cause dite, jamais jusqu'au CPU")
    void sousSurchargeLeNiveauBaisse() {
        QualityController controller = controller(true, 128, Map.of());
        List<QualityChange> changes = windows(controller, OVER, 40);
        assertEquals(1, changes.size(), "un seul cran à descendre : de Q-2 à Q-1");
        QualityChange change = changes.get(0);
        assertEquals(QualitySubsystem.SKINNING, change.subsystem());
        assertEquals(QualityLevel.MEDIUM, change.from());
        assertEquals(QualityLevel.LOW, change.to());
        assertTrue(change.describe().contains("budgets.render_prep_ns"), change.describe());
        assertTrue(change.describe().contains("3000000"), change.describe());
        assertEquals(16, controller.skinnedCap());
        assertEquals(Optional.of(change), controller.lastChange(QualitySubsystem.SKINNING));
    }

    @Test
    @DisplayName("T-981 : au calme le niveau remonte cran par cran jusqu'au plus haut utile")
    void auCalmeLeNiveauRemonte() {
        QualityController controller = controller(true, 128, Map.of());
        assertTrue(windows(controller, CALM, 18).isEmpty(), "pas avant trente secondes");
        List<QualityChange> changes = windows(controller, CALM, 40);
        assertEquals(List.of(QualityLevel.HIGH, QualityLevel.ULTRA), changes.stream().map(QualityChange::to).toList());
        assertEquals(128, controller.skinnedCap());
    }

    @Test
    void lOptionResteUnPlafond() {
        QualityController controller = controller(true, 64, Map.of());
        List<QualityChange> changes = windows(controller, CALM, 60);
        assertEquals(List.of(QualityLevel.HIGH), changes.stream().map(QualityChange::to).toList(),
                "Q-4 ne donnerait rien de plus sous un plafond de 64");
        assertEquals(64, controller.skinnedCap());
    }

    @Test
    @DisplayName("T-982 : un niveau forcé n'est jamais changé par le gouverneur")
    void unNiveauForceEstRespecte() {
        QualityController controller =
                controller(true, 128, Map.of(QualitySubsystem.SKINNING, QualityLevel.HIGH));
        assertTrue(windows(controller, OVER, 40).isEmpty());
        assertTrue(windows(controller, CALM, 40).isEmpty());
        assertEquals(QualityLevel.HIGH, controller.level(QualitySubsystem.SKINNING));
        assertEquals(Optional.of(QualityLevel.HIGH), controller.forced(QualitySubsystem.SKINNING));
        assertEquals(64, controller.skinnedCap());
    }

    @Test
    @DisplayName("T-982 : forcé en route, puis rendu au gouverneur")
    void laCommandeForceEtRend() {
        QualityController controller = controller(true, 128, Map.of());
        controller.force(QualitySubsystem.SKINNING, QualityLevel.ULTRA);
        assertTrue(windows(controller, OVER, 40).isEmpty());
        assertEquals(128, controller.skinnedCap());
        controller.auto(QualitySubsystem.SKINNING);
        assertEquals(Optional.empty(), controller.forced(QualitySubsystem.SKINNING));
        assertEquals(QualityLevel.MEDIUM, controller.level(QualitySubsystem.SKINNING));

        QualityController configured =
                controller(true, 128, Map.of(QualitySubsystem.SKINNING, QualityLevel.LOW));
        configured.auto(QualitySubsystem.SKINNING);
        assertEquals(Optional.empty(), configured.forced(QualitySubsystem.SKINNING), "auto lève aussi l'option");
    }

    @Test
    void forceAuCpuSousLeBackendNatif() {
        QualityController controller = controller(true, 128, Map.of(QualitySubsystem.SKINNING, QualityLevel.OFF));
        assertTrue(controller.cpuSkinning());
        assertEquals(128, controller.skinnedCap());
    }

    @Test
    void unForcageImpossibleSeDit() {
        QualityController vanilla = controller(false, 128, Map.of(QualitySubsystem.SKINNING, QualityLevel.HIGH));
        assertEquals(QualityLevel.OFF, vanilla.level(QualitySubsystem.SKINNING));
        assertTrue(vanilla.constraint(QualitySubsystem.SKINNING).orElseThrow().contains("vanilla"));

        QualityController narrow = controller(true, 20, Map.of(QualitySubsystem.SKINNING, QualityLevel.HIGH));
        assertEquals(20, narrow.skinnedCap());
        assertTrue(narrow.constraint(QualitySubsystem.SKINNING)
                .orElseThrow()
                .contains("render.max_skinned_instances"));
    }

    @Test
    void lEclairageForceChoisitLeBackend() {
        QualityController controller = controller(true, 128, Map.of());
        assertEquals(Optional.empty(), controller.requestedNative());
        controller.force(QualitySubsystem.LIGHTING, QualityLevel.OFF);
        assertEquals(Optional.of(false), controller.requestedNative());
        controller.force(QualitySubsystem.LIGHTING, QualityLevel.LOW);
        assertEquals(Optional.of(true), controller.requestedNative());
    }

    @Test
    void unNiveauNonLivreNeSeForcePas() {
        QualityController controller = controller(true, 128,
                Map.of(QualitySubsystem.LIGHTING, QualityLevel.ULTRA, QualitySubsystem.SHADOWS, QualityLevel.HIGH));
        assertEquals(Optional.of(QualityLevel.LOW), controller.forced(QualitySubsystem.LIGHTING),
                "ramené au plus haut livré");
        assertEquals(Optional.empty(), controller.forced(QualitySubsystem.SHADOWS));
        assertTrue(QualitySubsystem.SHADOWS.refusal(QualityLevel.HIGH).orElseThrow().contains("M9"));
        assertTrue(QualitySubsystem.LIGHTING.refusal(QualityLevel.MEDIUM).orElseThrow().contains("M9"));
        assertEquals(Optional.empty(), QualitySubsystem.SKINNING.refusal(QualityLevel.ULTRA));
    }

    @Test
    void leProfilSuitLOrdreDeDm18() {
        QualityController controller = controller(true, 128, Map.of());
        byte[] expected = new byte[QualityProfile.BYTES];
        expected[5] = 1;
        expected[6] = 2;
        assertArrayEquals(expected, controller.profile().encode());
    }
}
