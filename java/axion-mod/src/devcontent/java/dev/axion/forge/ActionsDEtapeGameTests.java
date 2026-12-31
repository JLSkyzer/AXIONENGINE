package dev.axion.forge;

import dev.axion.api.assembly.ContentEventListener;
import dev.axion.definition.Damage;
import dev.axion.net.NodeStates;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * T-845 (13.4, R-1170, ADR-236 D12) : {@code AxionEntity} applique les actions de {@code on_part_stage} quand une part entre
 * dans une étape — chacune de la liste fermée de M6 se constate sur l'entité. {@code break_joint}, {@code detach_part} et
 * {@code spawn_debris} sont à M7 et ne se jouent pas ici.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class ActionsDEtapeGameTests {

    private static final double DESSUS_DALLE = 2.0;

    private static final float[] IDENTITE = {0f, 0f, 0f, 1f};

    private ActionsDEtapeGameTests() {}

    /** Un coup de {@code energie} joules au milieu de l'assembly : l'acier en absorbe la moitié, 5 000 J par point de vie. */
    private static void frapper(AxionEntity assembly, float energie) {
        assembly.queueHit(new DamageIntake.Hit(false,
                new double[] {assembly.getX(), assembly.getY() + 0.5, assembly.getZ()}, new float[] {0f, 1f, 0f},
                energie, 0f, dev.axion.physics.SimCommandStream.NO_SOURCE, 4 /* api */, 2 /* BLUNT */, 0, "axion:api"));
    }

    private static int node(AxionEntity assembly, String nom) {
        int node = assembly.assetNodeNames().indexOf(nom);
        if (node < 0) {
            throw new net.minecraft.gametest.framework.GameTestAssertException(
                    "node " + nom + " absent : " + assembly.assetNodeNames());
        }
        return node;
    }

    /**
     * Une étape {@code SCRATCHED} cache un node ; l'étape {@code DAMAGED} le remontre, pose une variable, émet un événement,
     * échange un maillage, règle l'émission d'un matériau, condamne un siège et joue une animation.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 300)
    public static void t845_LesActionsDEtapeSAppliquent(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity assembly = AssembliesDeTest.poser(helper, "axion:test/anime/actions_etape",
                new Vec3(4.5, DESSUS_DALLE, 4.5), IDENTITE);
        List<String> recus = new ArrayList<>();
        ContentEventListener ecoute = new ContentEventListener() {
            @Override
            public void onEvent(dev.axion.api.assembly.Assembly a, String evenement, double valeur) {
                if (a.entity() == assembly) {
                    recus.add(evenement + "=" + valeur);
                }
            }
        };
        EcouteursDeTest.EVENEMENTS.ajouter(ecoute);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée"))
                .thenIdle(10)
                .thenExecute(() -> {
                    helper.assertTrue(assembly.partStage(0) == 0, "intacte avant le coup");
                    helper.assertTrue(assembly.nodeStates().of(node(assembly, "socle_vue")) == null
                            && assembly.variables().get(0) == 0.0 && !assembly.seatDisabled(0) && recus.isEmpty()
                            && !assembly.animation().state().layer(1).playing(), "rien n'est joué à l'état intact");
                    // 100 kJ : 10 points de vie sur 100.
                    frapper(assembly, 1.0e5f);
                })
                .thenWaitUntil(() -> helper.assertTrue(assembly.partStage(0) >= 1, "la part sort d'intacte"))
                .thenExecute(() -> {
                    helper.assertTrue(assembly.partStage(0) == Damage.STAGES.indexOf("SCRATCHED"),
                            "éraflée : étape " + assembly.partStage(0));
                    NodeStates.State vue = assembly.nodeStates().of(node(assembly, "socle_vue"));
                    helper.assertTrue(vue != null && vue.hidden(), "hide_node : " + vue);
                    helper.assertTrue(assembly.variables().get(0) == 0.0 && !assembly.seatDisabled(0) && recus.isEmpty(),
                            "les actions de DAMAGED ne sont pas encore jouées");
                    // 300 kJ de plus : 40 points sur 100 en tout.
                    frapper(assembly, 3.0e5f);
                })
                .thenWaitUntil(() -> helper.assertTrue(assembly.partStage(0) >= Damage.STAGES.indexOf("DAMAGED"),
                        "la part est abîmée : étape " + assembly.partStage(0)))
                .thenIdle(2)
                .thenExecute(() -> {
                    EcouteursDeTest.EVENEMENTS.retirer(ecoute);
                    NodeStates etat = assembly.nodeStates();
                    NodeStates.State vue = etat.of(node(assembly, "socle_vue"));
                    helper.assertTrue(vue != null && !vue.hidden(), "show_node : " + vue);
                    helper.assertTrue(vue != null && vue.emissive() == 2.5f, "set_material_param : " + vue);
                    helper.assertTrue(assembly.variables().get(0) == 3.0,
                            "set_variable : " + Arrays.toString(assembly.variables().values()));
                    helper.assertTrue(recus.equals(List.of("cabosse=1.0")), "emit_event : " + recus);
                    NodeStates.State echange = etat.of(node(assembly, "coulisseau_vue"));
                    helper.assertTrue(echange != null && echange.hidden()
                            && echange.swapped() == node(assembly, "socle_collideur"), "swap_mesh : " + echange);
                    helper.assertTrue(assembly.seatDisabled(0), "disable_seat");
                    helper.assertTrue(assembly.animation().state().layer(1).playing(), "play_animation");
                })
                .thenSucceed();
    }

    /** {@code jam_joint} : l'étape grippe le joint nommé, au désalignement de 13.4, et lui seul l'apprend au natif. */
    @GameTest(template = "test/plancher", timeoutTicks = 300)
    public static void t845_UneEtapeGrippeSonJoint(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity assembly = AssembliesDeTest.poser(helper, "axion:test/joints/porte_grippee",
                new Vec3(3.5, DESSUS_DALLE + 0.05, 4.0), IDENTITE);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée"))
                .thenIdle(10)
                .thenExecute(() -> {
                    helper.assertTrue(assembly.persistedState().joints().get(0).misalignment() == 0f, "libre avant le coup");
                    frapper(assembly, 4.0e5f);
                })
                .thenWaitUntil(() -> helper.assertTrue(assembly.persistedState().joints().get(0).misalignment()
                        == dev.axion.definition.PartStageActions.JAM_MISALIGNMENT,
                        "jam_joint : étape " + assembly.partStage(0) + ", désalignement "
                                + assembly.persistedState().joints().get(0).misalignment()))
                .thenSucceed();
    }
}
