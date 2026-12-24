package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.api.assembly.Parameters;
import dev.axion.api.vehicle.DriverInput;
import dev.axion.api.vehicle.LegsView;
import dev.axion.api.vehicle.VehicleController;
import dev.axion.definition.LegCommands;
import dev.axion.definition.VehicleExtensions;
import dev.axion.entity.ControllerRunner;
import dev.axion.entity.VehicleSnapshot;
import dev.axion.net.AssemblyState;
import dev.axion.net.Interpolation;
import dev.axion.net.LegsMessage;
import dev.axion.physics.LegReport;
import java.util.List;
import java.util.Map;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * ADR-219 D9, tranche 7 : les sources {@code leg.<nom>.*} et {@code legs.*}, la vue {@code VehicleView.legs()} et ce
 * qu'un contrôleur demande des pieds et de l'allure.
 */
class LegSourcesTest {

    private static final JsonObject MARCHEUR = JsonParser.parseString("""
            {"schema": 18, "asset": "t:marcheur", "kind": "vehicle",
             "vehicle": {"legs": {
               "list": [
                 {"name": "av_g", "chain": ["h_g", "p_g"], "bend": [0, 0, 1], "stance": [-0.5, 0.25], "step_height": 0.4},
                 {"name": "av_d", "chain": ["h_d", "p_d"], "bend": [0, 0, 1], "stance": [0.5, 0.25], "step_height": 0.4}],
               "gaits": [
                 {"name": "marche", "max_speed": 1.5, "period": 1.2, "duty": 0.7, "lift": 0.1},
                 {"name": "trot", "max_speed": 4, "period": 0.6, "duty": 0.5, "lift": 0.2}],
               "support": {"stiffness": 30, "damping": 11}}}}
            """).getAsJsonObject();

    private static LegsMessage.Leg patte(int rang, boolean pose, float phase, int allure) {
        return new LegsMessage.Leg(rang, pose ? LegReport.ON_GROUND | LegReport.STANCE : 0, phase, allure,
                new float[] {0, 0, 0, 0, -1, 0});
    }

    private static ProceduralTracks.Frame trame(List<LegsMessage.Leg> pattes) {
        Motion motion = new Motion(List.of(new Motion.Body(new double[] {0, 64, 0}, new float[] {0, 0, 0, 1},
                new float[] {3, 0, 4}, new float[3], 0f, 0f, 0f)), List.of(), 0f, 0f).withLegStates(pattes, 2);
        return new ProceduralTracks.Frame(List.of(), new double[0], Interpolation.VehiclePose.NONE,
                AssemblyState.VariableValues.NONE, new boolean[0], 0.0, 0f, 15f, 0f).withMotion(() -> motion, Map.of());
    }

    @Test
    @DisplayName("ADR-219 D9 : leg.<nom>.on_ground et .phase, legs.gait et legs.speed lisent ce que le natif a posé")
    void lecture() {
        SourceReader lecteur = new SourceReader(MARCHEUR);
        ProceduralTracks.Frame trame = trame(List.of(patte(0, true, 0.25f, 1), patte(1, false, 0.75f, 1)));
        assertEquals(1.0, lecteur.read("leg.av_g.on_ground", trame));
        assertEquals(0.0, lecteur.read("leg.av_d.on_ground", trame));
        assertEquals(0.25, lecteur.read("leg.av_g.phase", trame), 1e-7);
        assertEquals(0.75, lecteur.read("leg.av_d.phase", trame), 1e-7);
        assertEquals(1.0, lecteur.read("legs.gait", trame), "le rang de l'allure tenue");
        assertEquals(5.0, lecteur.read("legs.speed", trame), 1e-6, "la vitesse au sol, sans la verticale");
        assertThrows(IllegalArgumentException.class, () -> lecteur.read("leg.fantome.phase", trame));
        // Sans allure déclarée, le natif rapporte 255 : -1, aucune.
        assertEquals(-1.0, lecteur.read("legs.gait", trame(List.of(patte(0, true, 0f, LegsMessage.NO_GAIT)))));
    }

    @Test
    @DisplayName("ADR-219 D9 : un marcheur dont on ne sait rien (pas encore de pas rapporté) n'invente pas de lecture")
    void inconnu() {
        Motion nu = new Motion(List.of(), List.of(), 0f, 0f);
        assertTrue(Double.isNaN(nu.legGait()) && Double.isNaN(nu.legSpeed()));
        assertTrue(Double.isNaN(nu.leg(0, 0)));
        assertSame(nu, nu.withLegStates(List.of(), 2), "rien à dire");
        assertSame(nu, nu.withLegStates(List.of(patte(0, true, 0f, 0)), 0), "sans patte déclarée");
        Motion dit = nu.withLegStates(List.of(patte(1, true, 0.5f, 0)), 2);
        assertEquals(0.0, dit.leg(0, 0), "une patte absente du rapport : en l'air");
        assertEquals(1.0, dit.leg(1, 0));
        assertTrue(Double.isNaN(dit.leg(2, 0)), "hors des pattes déclarées");
        assertTrue(Double.isNaN(dit.legSpeed()), "sans corps, pas de vitesse");
    }

    private static void assertSame(Object attendu, Object lu, String message) {
        org.junit.jupiter.api.Assertions.assertSame(attendu, lu, message);
    }

    @Test
    @DisplayName("ADR-219 D9 : VehicleView.legs() rend l'allure par son nom, la vitesse et chaque patte ; vide sans trame ou"
            + " sans pattes")
    void vue() {
        ProceduralTracks.Frame trame = trame(List.of(patte(0, true, 0.25f, 1), patte(1, false, 0.75f, 1)));
        VehicleSnapshot base = new VehicleSnapshot(0, 0, 0, DriverInput.NONE, List.of(), 0.0, List.of(), new double[0],
                List.of(Parameters.ENGINE_TORQUE), new double[] {0});
        assertTrue(base.legs().isEmpty());
        VehicleSnapshot vue = base.withSources(new SourceReader(MARCHEUR).at(() -> trame))
                .withLegs(List.of("av_g", "av_d"), List.of("marche", "trot"), () -> List.of(
                        new VehicleSnapshot.LegContact(0, new net.minecraft.world.phys.Vec3(1, 2, 3), "demo:boue")));
        LegsView pattes = vue.legs().orElseThrow();
        assertEquals("trot", pattes.gait().orElseThrow());
        assertEquals(5.0, pattes.speed(), 1e-6);
        assertTrue(pattes.leg("av_g").onGround());
        assertFalse(pattes.leg("av_d").onGround());
        assertEquals(0.75, pattes.leg("av_d").phase(), 1e-7);
        assertEquals(new net.minecraft.world.phys.Vec3(1, 2, 3), pattes.leg("av_g").target().orElseThrow());
        assertEquals("demo:boue", pattes.leg("av_g").surface().orElseThrow().toString());
        assertTrue(pattes.leg("av_d").target().isEmpty() && pattes.leg("av_d").surface().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> pattes.leg("fantome"));
        assertTrue(base.withSources(new SourceReader(MARCHEUR).at(() -> trame)).legs().isEmpty(), "sans noms");
        // Un marcheur que ce côté ne connaît pas encore.
        ProceduralTracks.Frame inconnue = new ProceduralTracks.Frame(List.of(), new double[0],
                Interpolation.VehiclePose.NONE, AssemblyState.VariableValues.NONE, new boolean[0], 0.0, 0f, 15f, 0f)
                .withMotion(() -> new Motion(List.of(), List.of(), 0f, 0f), Map.of());
        assertTrue(base.withSources(new SourceReader(MARCHEUR).at(() -> inconnue))
                .withLegs(List.of("av_g", "av_d"), List.of("marche", "trot"), List::of).legs().isEmpty());
    }

    /** Un lanceur neuf : une faute se dit à débit limité, et trois de suite désactivent le contrôleur. */
    private static ControllerRunner neuf() {
        return new ControllerRunner(new ControllerRunner.Limits(1_000_000, 3), () -> 0L);
    }

    private static VehicleExtensions.Controller controleur(VehicleController controller) {
        return new VehicleExtensions.Controller("mod:pas", "mod", controller);
    }

    @Test
    @DisplayName("ADR-219 D9 : un contrôleur impose un pied et une allure ; un nom inconnu lève en citant ce que le véhicule a,"
            + " et le contrôleur est compté en faute")
    void controleurs() {
        VehicleSnapshot vue = new VehicleSnapshot(0, 0, 0, DriverInput.NONE, List.of(), 0.0, List.of(), new double[0],
                List.of(Parameters.ENGINE_TORQUE), new double[] {0});
        LegCommands.Spec spec = LegCommands.of(MARCHEUR);
        ControllerRunner.Outcome sorties = neuf().run(List.of(controleur((v, sortie) -> {
            sortie.foot("av_d", new Vec3(2, 64, 3));
            sortie.gait("trot");
        })), vue, List.of(), dev.axion.definition.JointMotors.Table.EMPTY, spec);
        assertEquals("trot", sorties.legs().gait());
        assertEquals(List.of(2.0, 64.0, 3.0), java.util.stream.DoubleStream.of(sorties.legs().feet().get("av_d")).boxed()
                .toList());
        assertTrue(sorties.journal().isEmpty(), sorties.journal()::toString);

        ControllerRunner.Outcome faute = neuf().run(List.of(controleur((v, sortie) -> sortie.foot("fantome",
                new Vec3(0, 0, 0)))), vue, List.of(), dev.axion.definition.JointMotors.Table.EMPTY, spec);
        assertTrue(faute.legs().isEmpty());
        assertEquals(1, faute.journal().size());
        assertTrue(faute.journal().get(0).contains("fantome") && faute.journal().get(0).contains("av_g"),
                faute.journal().get(0));
        ControllerRunner.Outcome allure = neuf().run(List.of(controleur((v, sortie) -> sortie.gait("galop"))), vue,
                List.of(), dev.axion.definition.JointMotors.Table.EMPTY, spec);
        assertTrue(allure.journal().get(0).contains("galop") && allure.journal().get(0).contains("trot"));
        // Sans pattes, la demande est refusée comme les autres.
        ControllerRunner.Outcome sans = neuf().run(List.of(controleur((v, sortie) -> sortie.gait("marche"))), vue,
                List.of(), dev.axion.definition.JointMotors.Table.EMPTY, LegCommands.Spec.NONE);
        assertTrue(sans.journal().get(0).contains("pas de pattes"));
        // Deux contrôleurs : le dernier l'emporte, pied par pied.
        ControllerRunner.Outcome deux = neuf().run(List.of(
                new VehicleExtensions.Controller("a:un", "a", (v, sortie) -> {
                    sortie.foot("av_g", new Vec3(1, 1, 1));
                    sortie.foot("av_d", new Vec3(2, 2, 2));
                }),
                new VehicleExtensions.Controller("b:deux", "b", (v, sortie) -> sortie.foot("av_g", new Vec3(9, 9, 9)))),
                vue, List.of(), dev.axion.definition.JointMotors.Table.EMPTY, spec);
        assertEquals(9.0, deux.legs().feet().get("av_g")[0]);
        assertEquals(2.0, deux.legs().feet().get("av_d")[0]);
    }
}
