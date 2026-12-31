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
    private static final long TRIANGLE_BUDGET = 3_000_000;

    private final Frames frames = new Frames();

    private static QualityController controller(boolean nativeBackend, int ceiling,
            Map<QualitySubsystem, QualityLevel> configured) {
        QualityController controller = new QualityController();
        controller.configure(configured, ceiling, BUDGET);
        controller.backend(nativeBackend);
        return controller;
    }

    private List<QualityChange> windows(QualityController controller, long nanos, int count) {
        return windows(controller, nanos, 0, count);
    }

    private List<QualityChange> windows(QualityController controller, long nanos, long drawn, int count) {
        List<QualityChange> changes = new ArrayList<>();
        for (int rank = 0; rank < count; rank++) {
            frames.window(nanos, (sample, now) -> controller.observe(sample, drawn, now).ifPresent(changes::add));
        }
        return changes;
    }

    @Test
    @DisplayName("R-1850 : trop de triangles seuls font avancer la chaîne, sans le skinning qui n'en retire aucun")
    void tropDeTrianglesAvanceLaChaine() {
        QualityController controller = chaine(true, Map.of());
        controller.triangleBudget(TRIANGLE_BUDGET);
        List<QualityChange> changes = windows(controller, CALM, 4_000_000, 120);

        assertEquals(NATIVE_LADDER.stream().filter(step -> !step.startsWith("SKINNING")).toList(), steps(changes));
        assertTrue(changes.stream().allMatch(QualityChange::degrades));
        assertEquals(QualityLevel.MEDIUM, controller.level(QualitySubsystem.SKINNING));
        String first = changes.get(0).describe();
        assertTrue(first.contains("triangles par image au-dessus du budget"), first);
        assertTrue(first.contains("p95 4000000 triangles"), first);
        assertTrue(first.contains("budgets.max_triangles_frame = 3000000"), first);
    }

    @Test
    @DisplayName("R-1850 : un cran ne se rend que préparation et triangles au calme ensemble")
    void unCranNeSeRendQuAuCalmeDesDeux() {
        QualityController controller = chaine(true, Map.of());
        controller.triangleBudget(TRIANGLE_BUDGET);
        windows(controller, OVER, 0, 3);
        assertEquals(1, controller.renderDepth());

        assertEquals(List.of(), steps(windows(controller, CALM, 2_000_000, 60)), "66 % des triangles : pas au calme");
        assertEquals("LOD 1>0", steps(windows(controller, CALM, 1_000_000, 40)).get(0));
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

    private static QualityController chaine(boolean nativeBackend, Map<QualitySubsystem, QualityLevel> configured) {
        QualityController controller = controller(nativeBackend, 128, configured);
        controller.renderLimits(128, 512);
        return controller;
    }

    private static List<String> steps(List<QualityChange> changes) {
        return changes.stream().map(change -> change.step() + " " + change.from() + ">" + change.to()).toList();
    }

    private static final List<String> NATIVE_LADDER = List.of(
            "LOD 0>1", "LOD 1>2",
            "DISTANCE 128>112", "DISTANCE 112>96", "DISTANCE 96>80", "DISTANCE 80>64", "DISTANCE 64>48",
            "DISTANCE 48>32",
            "DETAILS 0>1",
            "SKINNING 2>1",
            "INSTANCES 512>256", "INSTANCES 256>128", "INSTANCES 128>64");

    @Test
    @DisplayName("T-640, T-980 : sous surcharge les crans du rendu avancent dans l'ordre de 19.12, jusqu'au dernier")
    void sousSurchargeLesCransAvancentDansLOrdre() {
        QualityController controller = chaine(true, Map.of());
        List<QualityChange> changes = windows(controller, OVER, 120);

        assertEquals(NATIVE_LADDER, steps(changes));
        assertTrue(changes.stream().allMatch(QualityChange::degrades));
        assertEquals(13, controller.renderDepth());
        assertEquals(2, controller.lodBias());
        assertEquals(32.0, controller.renderDistance());
        assertTrue(controller.detailsHidden());
        assertEquals(QualityLevel.LOW, controller.level(QualitySubsystem.SKINNING), "jamais jusqu'au CPU");
        assertEquals(16, controller.skinnedCap());
        assertEquals(64, controller.instanceCap());
        QualityChange first = changes.get(0);
        assertTrue(first.describe().contains("biais de LOD +0 → +1"), first.describe());
        assertTrue(first.describe().contains("budgets.render_prep_ns"), first.describe());
        assertTrue(first.describe().contains("3000000"), first.describe());
        assertEquals(Optional.of(changes.get(9)), controller.lastChange(QualitySubsystem.SKINNING));
        assertEquals(Optional.of(changes.get(12)), controller.lastRenderChange());
    }

    @Test
    @DisplayName("T-641 : au calme les crans reculent dans l'ordre inverse, un par dix secondes au plus, puis le skinning monte")
    void auCalmeLesCransReculentDansLOrdreInverse() {
        QualityController controller = chaine(true, Map.of());
        windows(controller, OVER, 120);

        assertTrue(windows(controller, CALM, 18).isEmpty(), "pas avant trente secondes");
        List<QualityChange> changes = windows(controller, CALM, 140);

        assertEquals(List.of(
                "INSTANCES 64>128", "INSTANCES 128>256", "INSTANCES 256>512",
                "SKINNING 1>2",
                "DETAILS 1>0",
                "DISTANCE 32>48", "DISTANCE 48>64", "DISTANCE 64>80", "DISTANCE 80>96", "DISTANCE 96>112",
                "DISTANCE 112>128",
                "LOD 2>1", "LOD 1>0",
                "SKINNING 2>3", "SKINNING 3>4"), steps(changes));
        assertTrue(changes.stream().noneMatch(QualityChange::degrades));
        assertEquals(0, controller.renderDepth());
        assertEquals(128.0, controller.renderDistance());
        assertEquals(512, controller.instanceCap());
        assertFalse(controller.detailsHidden());
    }

    @Test
    @DisplayName("T-641 : une charge qui oscille autour du budget ne fait rien osciller")
    void pasDOscillation() {
        QualityController controller = chaine(true, Map.of());
        windows(controller, OVER, 3);
        assertEquals(1, controller.renderDepth());

        List<QualityChange> changes = new ArrayList<>();
        for (int round = 0; round < 30; round++) {
            changes.addAll(windows(controller, OVER, 2));
            changes.addAll(windows(controller, 1_500_000, 1));
            changes.addAll(windows(controller, CALM, 10));
        }
        assertEquals(List.of(), steps(changes), "ni trois fenêtres au-dessus ni trente secondes de calme");
    }

    @Test
    @DisplayName("T-981 : sans dégradation, le calme fait monter le skinning jusqu'au plus haut utile")
    void auCalmeLeNiveauRemonte() {
        QualityController controller = chaine(true, Map.of());
        assertTrue(windows(controller, CALM, 18).isEmpty(), "pas avant trente secondes");
        List<QualityChange> changes = windows(controller, CALM, 40);
        assertEquals(List.of("SKINNING 2>3", "SKINNING 3>4"), steps(changes));
        assertEquals(128, controller.skinnedCap());
    }

    @Test
    void lOptionResteUnPlafond() {
        QualityController controller = controller(true, 64, Map.of());
        List<QualityChange> changes = windows(controller, CALM, 60);
        assertEquals(List.of("SKINNING 2>3"), steps(changes), "Q-4 ne donnerait rien de plus sous un plafond de 64");
        assertEquals(64, controller.skinnedCap());
    }

    @Test
    @DisplayName("T-982 : un niveau forcé n'est jamais changé par le gouverneur, qui passe ses crans")
    void unNiveauForceEstRespecte() {
        QualityController controller = chaine(true, Map.of(QualitySubsystem.SKINNING, QualityLevel.HIGH));
        List<String> over = steps(windows(controller, OVER, 120));
        assertEquals(NATIVE_LADDER.stream().filter(step -> !step.startsWith("SKINNING")).toList(), over);
        assertTrue(windows(controller, CALM, 160).stream().noneMatch(change -> change.step() == RenderStep.SKINNING));
        assertEquals(QualityLevel.HIGH, controller.level(QualitySubsystem.SKINNING));
        assertEquals(Optional.of(QualityLevel.HIGH), controller.forced(QualitySubsystem.SKINNING));
        assertEquals(64, controller.skinnedCap());
    }

    @Test
    @DisplayName("T-982 : forcé en route, puis rendu au gouverneur")
    void laCommandeForceEtRend() {
        QualityController controller = controller(true, 128, Map.of());
        controller.force(QualitySubsystem.SKINNING, QualityLevel.ULTRA);
        assertTrue(windows(controller, OVER, 40).stream().noneMatch(change -> change.step() == RenderStep.SKINNING));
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
    @DisplayName("Le backend vanilla dégrade aussi le rendu, sans cran de skinning ; en changer repart du profil")
    void leBackendVanillaDegradeAussiLeRendu() {
        QualityController controller = chaine(false, Map.of());
        List<String> over = steps(windows(controller, OVER, 120));
        assertEquals(NATIVE_LADDER.stream().filter(step -> !step.startsWith("SKINNING")).toList(), over);

        controller.backend(true);
        assertEquals(0, controller.renderDepth());
        assertEquals(Optional.empty(), controller.lastRenderChange());
    }

    @Test
    @DisplayName("Un rendu tenu ne prend aucun cran, et rend ceux qu'il avait")
    void unRenduTenuNePrendAucunCran() {
        QualityController controller = chaine(true, Map.of());
        windows(controller, OVER, 3);
        controller.holdRender(true);

        assertTrue(windows(controller, OVER, 40).isEmpty());
        assertEquals(1, controller.renderDepth());
        assertEquals(List.of("LOD 1>0"), steps(windows(controller, CALM, 20)));

        controller.holdRender(false);
        assertEquals(List.of("LOD 0>1"), steps(windows(controller, OVER, 8)), "dix secondes après le cran rendu");
    }

    @Test
    @DisplayName("Une distance de 32 blocs ou moins et un plafond de 64 instances ou moins ne se réduisent pas")
    void lesPlanchers() {
        QualityController controller = controller(true, 128, Map.of());
        controller.renderLimits(24, 40);
        assertEquals(List.of("LOD 0>1", "LOD 1>2", "DETAILS 0>1", "SKINNING 2>1"),
                steps(windows(controller, OVER, 80)));
        assertEquals(24.0, controller.renderDistance());
        assertEquals(40, controller.instanceCap());

        QualityController uneven = controller(true, 128, Map.of());
        uneven.renderLimits(40, 100);
        assertEquals(List.of("LOD 0>1", "LOD 1>2", "DISTANCE 40>32", "DETAILS 0>1", "SKINNING 2>1",
                "INSTANCES 100>64"), steps(windows(uneven, OVER, 80)));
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
    @DisplayName("T-1634 : la déformation part de Q-4, un niveau forcé la tient, et rien d'autre n'y touche (R-840)")
    void laDeformationSeForce() {
        QualityController controller = chaine(true, Map.of());
        assertEquals(QualityLevel.ULTRA, controller.level(QualitySubsystem.DEFORMATION));
        controller.deformationShown(true);
        controller.force(QualitySubsystem.DEFORMATION, QualityLevel.HIGH);
        List<QualityChange> changes = windows(controller, OVER, 30);
        assertEquals("LOD 0>1", steps(changes).get(0), "le cran d'un niveau forcé se passe");
        controller.squeezeDeformation(true);
        assertEquals(QualityLevel.HIGH, controller.level(QualitySubsystem.DEFORMATION));

        controller.force(QualitySubsystem.DEFORMATION, QualityLevel.OFF);
        assertEquals(QualityLevel.OFF, controller.level(QualitySubsystem.DEFORMATION));
        controller.auto(QualitySubsystem.DEFORMATION);
        assertEquals(QualityLevel.LOW, controller.level(QualitySubsystem.DEFORMATION), "le budget GPU la tient encore");
        controller.squeezeDeformation(false);
        assertEquals(QualityLevel.ULTRA, controller.level(QualitySubsystem.DEFORMATION));
    }

    @Test
    @DisplayName("T-1634 : une déformation à l'image cède ses crans d'abord (19.12, étape 6), et les reprend en dernier")
    void laDeformationCedeDAbord() {
        QualityController controller = chaine(true, Map.of());
        controller.deformationShown(true);
        assertEquals(16, controller.renderSteps());
        List<QualityChange> down = windows(controller, OVER, 160);
        List<String> ladder = new ArrayList<>(List.of("DEFORMATION 4>3", "DEFORMATION 3>2", "DEFORMATION 2>1"));
        ladder.addAll(NATIVE_LADDER);
        assertEquals(ladder, steps(down));
        assertEquals(QualityLevel.LOW, controller.level(QualitySubsystem.DEFORMATION), "jamais jusqu'aux variantes");
        assertEquals(Optional.of(down.get(2)), controller.lastChange(QualitySubsystem.DEFORMATION));
        assertTrue(down.get(0).describe().contains("qualité déformation Q-4 (ultra) → Q-3 (high)"), down.get(0).describe());

        // Le champ sorti de l'image, les crans pris restent, et se rendent les derniers.
        controller.deformationShown(false);
        assertEquals(16, controller.renderDepth());
        List<String> up = steps(windows(controller, CALM, 400)).stream().filter(step -> !step.startsWith("SKINNING")).toList();
        assertEquals(List.of("DEFORMATION 1>2", "DEFORMATION 2>3", "DEFORMATION 3>4"), up.subList(up.size() - 3, up.size()));
        assertEquals(QualityLevel.ULTRA, controller.level(QualitySubsystem.DEFORMATION));
    }

    @Test
    @DisplayName("T-1634 : rien de déformé à l'image, ou trop de triangles : le cran ne rendrait rien, il se passe (R-847)")
    void leCranDeDeformationSePasse() {
        QualityController nothing = chaine(true, Map.of());
        assertEquals("LOD 0>1", steps(windows(nothing, OVER, 3)).get(0));
        assertEquals(QualityLevel.ULTRA, nothing.level(QualitySubsystem.DEFORMATION));

        QualityController triangles = chaine(true, Map.of());
        triangles.deformationShown(true);
        triangles.triangleBudget(TRIANGLE_BUDGET);
        assertEquals("LOD 0>1", steps(windows(triangles, CALM, 4_000_000, 3)).get(0));
    }

    @Test
    void leProfilSuitLOrdreDeDm18() {
        QualityController controller = controller(true, 128, Map.of());
        byte[] expected = new byte[QualityProfile.BYTES];
        expected[5] = 1;
        expected[6] = 2;
        assertArrayEquals(expected, controller.profile().encode());
        // A418 : le niveau de la déformation part assembly par assembly ; ce que personne ne regarde n'écrit rien.
        controller.force(QualitySubsystem.DEFORMATION, QualityLevel.HIGH);
        assertArrayEquals(expected, controller.profile().encode());
    }
}
